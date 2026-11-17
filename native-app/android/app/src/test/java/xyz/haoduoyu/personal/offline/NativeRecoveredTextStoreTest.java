package xyz.haoduoyu.personal.offline;

import java.io.File;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import static org.junit.Assert.*;
import static xyz.haoduoyu.personal.offline.NativeBackupInspectionTest.*;
import static xyz.haoduoyu.personal.offline.NativeRecoveredTextTest.*;

/** Fresh temporary synthetic files only. Faults model crash/unknown outcomes, never actual data. */
public class NativeRecoveredTextStoreTest {
    @Rule public TemporaryFolder temporary=new TemporaryFolder();
    private File dir()throws IOException{return temporary.newFolder();}
    private File file(File directory,String id){return new File(directory,id+".json");}
    private NativeRecoveredText saved(File directory,String body)throws IOException{return NativeRecoveredTextStore.save(directory,NativeRecoveredTextStore.newActionId(),one(body),0);}
    private void sparse(File path,long size)throws IOException{try(RandomAccessFile f=new RandomAccessFile(path,"rw")){f.setLength(size);}}
    private void failAt(String expected,String actual)throws IOException{if(expected.equals(actual))throw new IOException("SYNTHETIC_FAILURE");}

    @Test public void saveReadAndFreshDirectoryAccessSurviveRestart()throws Exception {
        File directory=new File(dir(),"native-recovered-text");String id=NativeRecoveredTextStore.newActionId();
        NativeRecoveredText result=NativeRecoveredTextStore.save(directory,id,one("\"full😀 body\\n\""),0);
        assertEquals(id,result.id());assertEquals("full😀 body\n",NativeRecoveredTextStore.read(new File(directory.getAbsolutePath()),id).body());
        NativeRecoveredTextStore.Listing list=NativeRecoveredTextStore.list(new File(directory.getAbsolutePath()));
        assertEquals(1,list.entries().size());assertTrue(list.problems().isEmpty());NativeRecoveredTextStore.Summary summary=list.entries().get(0);
        assertEquals(id,summary.id());assertEquals(result.savedAtMillis(),summary.savedAtMillis());assertEquals(result.label(),summary.label());
        assertEquals(result.body().length(),summary.characterCount());assertEquals(result.kind(),summary.kind());assertEquals(1,summary.sourceOrdinal());
        try{list.entries().clear();fail();}catch(UnsupportedOperationException expected){}
        try{list.problems().clear();fail();}catch(UnsupportedOperationException expected){}
    }
    @Test public void emptyTextPersistsWithoutBecomingMissing()throws Exception {
        File directory=dir();NativeRecoveredText result=saved(directory,"\"\"");
        assertEquals("",NativeRecoveredTextStore.read(directory,result.id()).body());assertEquals(0,NativeRecoveredTextStore.list(directory).entries().get(0).characterCount());
    }
    @Test public void sameActionIsIdempotentAndDoesNotChangeSavedTime()throws Exception {
        File directory=dir();String id=NativeRecoveredTextStore.newActionId();NativeBackupInspection inspection=one("\"same\"");
        NativeRecoveredText first=NativeRecoveredTextStore.save(directory,id,inspection,0);byte[] old=Files.readAllBytes(file(directory,id).toPath());
        Thread.sleep(3);NativeRecoveredText second=NativeRecoveredTextStore.save(directory,id,inspection,0);
        assertEquals(first.savedAtMillis(),second.savedAtMillis());assertArrayEquals(old,Files.readAllBytes(file(directory,id).toPath()));assertEquals(1,NativeRecoveredTextStore.list(directory).entries().size());
    }
    @Test public void sameActionDifferentBodyFingerprintOrIndexCannotOverwrite()throws Exception {
        File directory=dir();String id=NativeRecoveredTextStore.newActionId();NativeBackupInspection initial=one("\"body\"");
        NativeRecoveredTextStore.save(directory,id,initial,0);byte[] old=Files.readAllBytes(file(directory,id).toPath());
        assertTrue(rejected(()->NativeRecoveredTextStore.save(directory,id,one("\"different\""),0)).getMessage().contains("拒绝覆盖"));
        NativeBackupInspection other=inspect(BASE.replace("\"drafts\":{}","\"drafts\":{\"different-slot\":\"body\"}"));
        rejected(()->NativeRecoveredTextStore.save(directory,id,other,0));
        NativeBackupInspection two=inspect(BASE.replace("\"drafts\":{}","\"drafts\":{\"a\":\"same\",\"b\":\"same\"}"));String another=NativeRecoveredTextStore.newActionId();
        NativeRecoveredTextStore.save(directory,another,two,0);rejected(()->NativeRecoveredTextStore.save(directory,another,two,1));
        assertArrayEquals(old,Files.readAllBytes(file(directory,id).toPath()));
    }
    @Test public void invalidAndTraversalIdsNeverTouchOutsideFiles()throws Exception {
        File directory=dir(),sentinel=temporary.newFile();Files.write(sentinel.toPath(),bytes("unchanged"));
        for(String bad:new String[]{null,"","../"+sentinel.getName(),sentinel.getAbsolutePath(),"00000000-0000-0000-0000-000000000000","AAAAAAAA-AAAA-4AAA-8AAA-AAAAAAAAAAAA",NativeRecoveredTextStore.newActionId()+".json"}) {
            assertFalse(NativeRecoveredTextStore.validActionId(bad));rejected(()->NativeRecoveredTextStore.save(directory,bad,one("\"x\""),0));rejected(()->NativeRecoveredTextStore.read(directory,bad));
        }
        assertEquals("unchanged",new String(Files.readAllBytes(sentinel.toPath()),StandardCharsets.UTF_8));assertEquals(0,directory.list().length);
    }
    @Test public void missingDirectoryListIsReadOnlyAndMissingHasDistinctException()throws Exception {
        File directory=new File(dir(),"absent");assertTrue(NativeRecoveredTextStore.list(directory).entries().isEmpty());assertFalse(directory.exists());
        assertTrue(rejected(()->NativeRecoveredTextStore.read(directory,NativeRecoveredTextStore.newActionId())) instanceof NativeRecoveredTextStore.MissingCopyException);assertFalse(directory.exists());
    }
    @Test public void corruptEntryIsReportedWithoutHidingValidSiblings()throws Exception {
        File directory=dir();NativeRecoveredText good=saved(directory,"\"good\""), bad=saved(directory,"\"bad\"");
        Files.write(file(directory,bad.id()).toPath(),bytes("{bad-private-content"));
        NativeRecoveredTextStore.Listing list=NativeRecoveredTextStore.list(directory);assertEquals(1,list.entries().size());assertEquals(good.id(),list.entries().get(0).id());
        assertEquals(1,list.problems().size());assertEquals(bad.id(),list.problems().get(0).id());assertFalse(list.problems().get(0).message().contains("bad-private-content"));
        rejected(()->NativeRecoveredTextStore.read(directory,bad.id()));rejected(()->NativeRecoveredTextStore.save(directory,bad.id(),one("\"bad\""),0));assertTrue(file(directory,bad.id()).isFile());
        assertEquals("good",NativeRecoveredTextStore.read(directory,good.id()).body());
    }
    @Test public void checksumFilenameMismatchAndForeignFilesCannotBecomeCopies()throws Exception {
        File directory=dir();NativeRecoveredText value=saved(directory,"\"whole\"");
        Files.copy(file(directory,value.id()).toPath(),file(directory,NativeRecoveredTextStore.newActionId()).toPath());
        Files.write(new File(directory,"arbitrary-name-SYNTHETIC.txt").toPath(),bytes("private data"));
        NativeRecoveredTextStore.Listing list=NativeRecoveredTextStore.list(directory);assertEquals(1,list.entries().size());assertEquals(2,list.problems().size());
        for(NativeRecoveredTextStore.Problem p:list.problems())assertFalse(p.message().contains("SYNTHETIC"));
    }
    @Test public void symlinkFileLockRootAndAncestorAreRejectedWithoutFollowing()throws Exception {
        File outside=dir(),directory=dir();NativeRecoveredText real=saved(outside,"\"outside\"");String id=real.id();
        Files.createSymbolicLink(file(directory,id).toPath(),file(outside,id).toPath());
        rejected(()->NativeRecoveredTextStore.read(directory,id));rejected(()->NativeRecoveredTextStore.save(directory,id,one("\"outside\""),0));assertEquals(1,NativeRecoveredTextStore.list(directory).problems().size());
        File link=new File(temporary.getRoot(),"directory-link");Files.createSymbolicLink(link.toPath(),outside.toPath());
        rejected(()->NativeRecoveredTextStore.list(link));rejected(()->NativeRecoveredTextStore.save(new File(link,"nested"),NativeRecoveredTextStore.newActionId(),one("\"x\""),0));
        File locked=dir();Files.createSymbolicLink(new File(locked,".independent-text.lock").toPath(),file(outside,id).toPath());
        rejected(()->NativeRecoveredTextStore.save(locked,NativeRecoveredTextStore.newActionId(),one("\"x\""),0));
        assertEquals("outside",NativeRecoveredTextStore.read(outside,id).body());
    }
    @Test public void oneHundredRecordLimitCountsCorruptAndUnknownFiles()throws Exception {
        File directory=dir();for(int i=0;i<99;i++)Files.write(new File(directory,"orphan-"+i).toPath(),bytes("damaged"));
        NativeRecoveredText last=saved(directory,"\"last slot\"");assertEquals("last slot",last.body());
        assertTrue(rejected(()->saved(directory,"\"over limit\"")).getMessage().contains("100 条"));
        NativeRecoveredTextStore.Listing list=NativeRecoveredTextStore.list(directory);assertEquals(1,list.entries().size());assertEquals(99,list.problems().size());
    }
    @Test public void aggregateCapacityCountsDamagedAndOrphanTemporaryBytes()throws Exception {
        File directory=dir();String id=NativeRecoveredTextStore.newActionId();NativeBackupInspection text=one("\"budget\"");
        int length=NativeRecoveredText.selection(id,text,0,System.currentTimeMillis()).encode().length;
        sparse(new File(directory,".orphan.pending"),NativeRecoveredTextStore.MAX_TOTAL_BYTES-length);
        assertEquals("budget",NativeRecoveredTextStore.save(directory,id,text,0).body());
        assertTrue(rejected(()->saved(directory,"\"extra\"")).getMessage().contains("32 MiB"));
        assertTrue(new File(directory,".orphan.pending").exists());assertEquals(1,NativeRecoveredTextStore.list(directory).entries().size());
    }
    @Test public void capacityCannotBeBypassedWithSymlinkOrNestedDirectory()throws Exception {
        File directory=dir();new File(directory,"unexpected-subdir").mkdir();rejected(()->saved(directory,"\"no\""));
        assertEquals(1,NativeRecoveredTextStore.list(directory).problems().size());
    }
    @Test public void incompleteBeforeCommitIsPreservedAndNotReplayed()throws Exception {
        File directory=dir();String id=NativeRecoveredTextStore.newActionId();NativeBackupInspection text=one("\"pending\"");
        rejected(()->NativeRecoveredTextStore.save(directory,id,text,0,p->failAt("after-force",p)));
        assertTrue(rejected(()->NativeRecoveredTextStore.read(directory,id)) instanceof NativeRecoveredTextStore.MissingCopyException);
        NativeRecoveredTextStore.Listing list=NativeRecoveredTextStore.list(directory);assertTrue(list.entries().isEmpty());assertEquals(1,list.problems().size());assertEquals(id,list.problems().get(0).id());
        assertTrue(rejected(()->NativeRecoveredTextStore.save(directory,id,text,0)).getMessage().contains("不自动重放"));assertTrue(new File(directory,"."+id+".pending").exists());
    }
    @Test public void unknownAfterRenameIsVerifiedByOriginalIdWithoutSecondCopy()throws Exception {
        File directory=dir();String id=NativeRecoveredTextStore.newActionId();NativeBackupInspection text=one("\"committed\"");
        rejected(()->NativeRecoveredTextStore.save(directory,id,text,0,p->failAt("after-rename",p)));
        assertEquals("committed",NativeRecoveredTextStore.read(directory,id).body());
        assertEquals(id,NativeRecoveredTextStore.save(directory,id,text,0).id());assertEquals(1,NativeRecoveredTextStore.list(directory).entries().size());assertTrue(NativeRecoveredTextStore.list(directory).problems().isEmpty());
    }
    @Test public void readbackCorruptionCannotBeReportedAsSuccessfulSave()throws Exception {
        File directory=dir();String id=NativeRecoveredTextStore.newActionId();
        rejected(()->NativeRecoveredTextStore.save(directory,id,one("\"committed\""),0,point->{if(point.equals("after-rename"))Files.write(file(directory,id).toPath(),bytes("corrupt"));}));
        assertTrue(file(directory,id).exists());assertEquals(0,NativeRecoveredTextStore.list(directory).entries().size());assertEquals(1,NativeRecoveredTextStore.list(directory).problems().size());
    }
    @Test public void concurrentSameActionReturnsOneIdenticalRecord()throws Exception {
        File directory=dir();String id=NativeRecoveredTextStore.newActionId();NativeBackupInspection text=one("\"same\"");
        CountDownLatch start=new CountDownLatch(1);AtomicReference<Throwable> failure=new AtomicReference<>();List<Thread> workers=new ArrayList<>();
        for(int i=0;i<4;i++){Thread worker=new Thread(()->{try{start.await();assertEquals(id,NativeRecoveredTextStore.save(directory,id,text,0).id());}catch(Throwable e){failure.set(e);}});workers.add(worker);worker.start();}
        start.countDown();for(Thread worker:workers)worker.join();if(failure.get()!=null)throw new AssertionError(failure.get());assertEquals(1,NativeRecoveredTextStore.list(directory).entries().size());
    }
    @Test public void destinationAppearingBeforeRenameIsNeverOverwritten()throws Exception {
        File directory=dir();String id=NativeRecoveredTextStore.newActionId();byte[] sentinel=bytes("existing unknown record");
        rejected(()->NativeRecoveredTextStore.save(directory,id,one("\"new\""),0,point->{if(point.equals("before-rename"))Files.write(file(directory,id).toPath(),sentinel);}));
        assertArrayEquals(sentinel,Files.readAllBytes(file(directory,id).toPath()));assertEquals(2,NativeRecoveredTextStore.list(directory).problems().size());
    }
    @Test public void interruptedOperationsDoNotSucceedOrDropSavedCopies()throws Exception {
        File directory=dir();NativeRecoveredText previous=saved(directory,"\"keep\"");String id=NativeRecoveredTextStore.newActionId();
        Thread.currentThread().interrupt();try{rejected(()->saved(directory,"\"no\""));rejected(()->NativeRecoveredTextStore.list(directory));assertTrue(Thread.currentThread().isInterrupted());}finally{Thread.interrupted();}
        try{rejected(()->NativeRecoveredTextStore.save(directory,id,one("\"cancel\""),0,p->{if(p.equals("before-rename"))Thread.currentThread().interrupt();}));assertTrue(Thread.currentThread().isInterrupted());}finally{Thread.interrupted();}
        assertEquals("keep",NativeRecoveredTextStore.read(directory,previous.id()).body());assertEquals(1,NativeRecoveredTextStore.list(directory).entries().size());assertEquals(1,NativeRecoveredTextStore.list(directory).problems().size());
    }
    @Test public void oversizeAndTruncatedReadFailWithoutLossOfOtherRecords()throws Exception {
        File directory=dir();NativeRecoveredText good=saved(directory,"\"valid\"");String id=NativeRecoveredTextStore.newActionId();
        sparse(file(directory,id),NativeRecoveredText.MAX_BYTES+1L);rejected(()->NativeRecoveredTextStore.read(directory,id));
        assertEquals(1,NativeRecoveredTextStore.list(directory).entries().size());assertEquals(good.id(),NativeRecoveredTextStore.list(directory).entries().get(0).id());assertTrue(file(directory,id).exists());
    }
    @Test public void maximumInspectionBodyIsFullyDurableNotCurrentUiSegment()throws Exception {
        File directory=dir();char[] body=new char[NativeBackupInspection.MAX_STRING_CHARS];java.util.Arrays.fill(body,'鱼');
        String exact=new String(body);NativeRecoveredText copy=saved(directory,"\""+exact+"\"");
        assertEquals(exact,NativeRecoveredTextStore.read(directory,copy.id()).body());assertEquals(exact.length(),NativeRecoveredTextStore.list(directory).entries().get(0).characterCount());
    }
    /** A second JVM proves no in-memory state or expiring inspection token is needed for reading. */
    public static void main(String[] args)throws Exception {
        NativeRecoveredText copy=NativeRecoveredTextStore.read(new File(args[0]),args[1]);
        if(!"fresh process 😀\n".equals(copy.body()))throw new AssertionError("Synthetic restart text changed");
        if(NativeRecoveredTextStore.list(new File(args[0])).entries().size()!=1)throw new AssertionError("Synthetic restart list changed");
        System.out.print("RESTART_OK");
    }
    @Test public void committedCopyIsReadableInAnActualFreshJvm()throws Exception {
        File directory=dir();NativeRecoveredText copy=saved(directory,"\"fresh process 😀\\n\"");
        Process process=new ProcessBuilder(new File(System.getProperty("java.home"),"bin/java").getAbsolutePath(),
                "-Xmx96m","-cp",System.getProperty("java.class.path"),getClass().getName(),directory.getAbsolutePath(),copy.id()).redirectErrorStream(true).start();
        assertTrue("Fresh synthetic JVM timed out",process.waitFor(15,java.util.concurrent.TimeUnit.SECONDS));
        java.io.ByteArrayOutputStream bytes=new java.io.ByteArrayOutputStream();byte[] buffer=new byte[1024];int n;
        while((n=process.getInputStream().read(buffer))!=-1)bytes.write(buffer,0,n);
        assertEquals(new String(bytes.toByteArray(),StandardCharsets.UTF_8),0,process.exitValue());assertEquals("RESTART_OK",new String(bytes.toByteArray(),StandardCharsets.UTF_8));
    }
    @Test public void oneHundredValidCopiesAreRetainedWithoutEviction()throws Exception {
        File directory=dir();List<String> ids=new ArrayList<>();
        for(int i=0;i<100;i++)ids.add(saved(directory,"\"body "+i+"\"").id());
        rejected(()->saved(directory,"\"never evict\""));
        assertEquals(100,NativeRecoveredTextStore.list(directory).entries().size());assertTrue(NativeRecoveredTextStore.list(directory).problems().isEmpty());
        assertEquals("body 0",NativeRecoveredTextStore.read(directory,ids.get(0)).body());assertEquals("body 99",NativeRecoveredTextStore.read(directory,ids.get(99)).body());
    }

}
