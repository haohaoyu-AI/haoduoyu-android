package xyz.haoduoyu.personal.offline;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardOpenOption;
import java.security.DigestOutputStream;
import java.security.MessageDigest;
import java.util.Arrays;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import static org.junit.Assert.*;

/** Synthetic private files and in-memory repositories only, no Android runtime or wire execution. */
public class NativeBackupArchiveStoreTest {
    @Rule public TemporaryFolder temporary=new TemporaryFolder();
    private File saved(){return new File(temporary.getRoot(),NativeBackupArchiveStore.DIRECTORY_NAME);}
    private File preparing(){return new File(temporary.getRoot(),NativeBackupArchiveStore.PREPARATION_DIRECTORY_NAME);}
    private static byte[] source(int seed){return NativeBackupArchiveScannerTest.bytes(NativeBackupArchiveScannerTest.source(",\"future\":{\"seed\":"+seed+",\"huge\":1234567890123456789012345678901234567890,\"wire\":{\"path\":\"/synthetic-never-called\"},\"old_consent\":true}"));}
    private NativeBackupArchiveStore.Prepared prepare(byte[] bytes)throws IOException{return NativeBackupArchiveStore.prepare(preparing(),NativeBackupArchiveStore.newActionId(),new ByteArrayInputStream(bytes));}
    interface Checked{void run()throws Exception;}
    private static IOException fails(Checked action)throws Exception{try{action.run();fail("Expected failure");return null;}catch(IOException expected){return expected;}}
    private static void assertNoLeak(IOException failure){assertFalse(failure.getMessage().contains("DO_NOT_LEAK"));assertFalse(failure.getMessage().contains("/synthetic-never-called"));}
    @Test public void preservesExactBytesWhitespaceUnknownBigNumbersAndControlledMetadata()throws Exception {
        byte[] bytes=source(1);String id=NativeBackupArchiveStore.newActionId();long before=System.currentTimeMillis();
        NativeBackupArchive saved;
        try(NativeBackupArchiveStore.Prepared p=prepare(bytes)){
            assertEquals(0,p.metadata().savedAtMillis());assertTrue(p.preparedAtMillis()>=before);assertTrue(p.metadata().summary().contains("64 层"));
            saved=NativeBackupArchiveStore.save(saved(),id,p);assertEquals(id,saved.id());assertTrue(saved.savedAtMillis()>=p.preparedAtMillis());
            assertEquals(bytes.length,saved.sourceLength());assertFalse(saved.summary().contains("synthetic-never-called"));assertTrue(saved.summary().contains("不认证来源"));
            assertArrayEquals(bytes,NativeBackupArchiveStore.readOriginal(saved(),id));ByteArrayOutputStream exported=new ByteArrayOutputStream();NativeBackupArchiveStore.exportOriginal(saved(),id,exported);assertArrayEquals(bytes,exported.toByteArray());
        }
        assertTrue(NativeBackupArchiveStore.listPrepared(preparing()).entries().isEmpty());assertEquals(1,NativeBackupArchiveStore.list(saved()).entries().size());assertEquals(saved.sourceSha256(),NativeBackupArchiveStore.read(saved(),id).sourceSha256());
    }
    @Test public void reopenUsesTokenAndSaveTimeIsSeparateFromPreparation()throws Exception {
        NativeBackupArchiveStore.Prepared p=prepare(source(1));String token=p.id();Thread.sleep(5);
        NativeBackupArchiveStore.Prepared reopened=NativeBackupArchiveStore.reopenPrepared(preparing(),token);assertEquals(p.preparedAtMillis(),reopened.preparedAtMillis());assertArrayEquals(source(1),NativeBackupArchiveStore.readPreparedOriginal(preparing(),token));
        NativeBackupArchive a=NativeBackupArchiveStore.save(saved(),NativeBackupArchiveStore.newActionId(),reopened);assertTrue(a.savedAtMillis()>reopened.preparedAtMillis());reopened.close();assertEquals(1,NativeBackupArchiveStore.list(saved()).entries().size());
    }
    @Test public void sameActionIsIdempotentAndSameBytesAcrossActionsDeduplicate()throws Exception {
        String id=NativeBackupArchiveStore.newActionId();NativeBackupArchive first;
        try(NativeBackupArchiveStore.Prepared p=prepare(source(1))){first=NativeBackupArchiveStore.save(saved(),id,p);assertEquals(first.savedAtMillis(),NativeBackupArchiveStore.save(saved(),id,p).savedAtMillis());}
        try(NativeBackupArchiveStore.Prepared p=prepare(source(1))){NativeBackupArchive second=NativeBackupArchiveStore.save(saved(),NativeBackupArchiveStore.newActionId(),p);assertEquals(id,second.id());assertEquals(first.savedAtMillis(),second.savedAtMillis());}
        assertEquals(1,NativeBackupArchiveStore.list(saved()).entries().size());
    }
    @Test public void sameActionDifferentSourceAndCorruptTargetNeverOverwrite()throws Exception {
        String id=NativeBackupArchiveStore.newActionId();try(NativeBackupArchiveStore.Prepared p=prepare(source(1))){NativeBackupArchiveStore.save(saved(),id,p);}
        try(NativeBackupArchiveStore.Prepared p=prepare(source(2))){fails(()->NativeBackupArchiveStore.save(saved(),id,p));}assertArrayEquals(source(1),NativeBackupArchiveStore.readOriginal(saved(),id));
        File file=new File(saved(),id+".hdbarchive");byte[] damaged=Files.readAllBytes(file.toPath());damaged[damaged.length-5]^=1;Files.write(file.toPath(),damaged);
        try(NativeBackupArchiveStore.Prepared p=prepare(source(1))){fails(()->NativeBackupArchiveStore.save(saved(),id,p));}assertArrayEquals(damaged,Files.readAllBytes(file.toPath()));
    }
    @Test public void partialWriteRemainsAccountedAndUnknownAfterRenameCanOnlyBeRead()throws Exception {
        for(String point:new String[]{"after-header","after-force","before-rename","after-rename","after-readback"}){
            File base=temporary.newFolder();File dir=new File(base,NativeBackupArchiveStore.DIRECTORY_NAME);String id=NativeBackupArchiveStore.newActionId();
            try(NativeBackupArchiveStore.Prepared p=prepare(source(point.hashCode()))){
                fails(()->NativeBackupArchiveStore.save(dir,id,p,here->{if(point.equals(here))throw new IOException("synthetic fault");}));
                if(point.equals("after-rename")||point.equals("after-readback")){assertArrayEquals(source(point.hashCode()),NativeBackupArchiveStore.readOriginal(dir,id));assertEquals(id,NativeBackupArchiveStore.save(dir,id,p).id());}
                else{fails(()->NativeBackupArchiveStore.read(dir,id));fails(()->NativeBackupArchiveStore.save(dir,id,p));assertTrue(new File(dir,"."+id+".pending").isFile());assertFalse(NativeBackupArchiveStore.list(dir).problems().isEmpty());}
            }
        }
    }
    @Test public void failedPreparationCanBeExplicitlyCancelledWithoutTouchingSavedArchives()throws Exception {
        String savedId=NativeBackupArchiveStore.newActionId();try(NativeBackupArchiveStore.Prepared p=prepare(source(1))){NativeBackupArchiveStore.save(saved(),savedId,p);}
        String token=NativeBackupArchiveStore.newActionId();InputStream broken=new InputStream(){int n;@Override public int read()throws IOException{if(n++>10)throw new IOException("DO_NOT_LEAK");return 'a';}};
        assertNoLeak(fails(()->NativeBackupArchiveStore.prepare(preparing(),token,broken)));assertTrue(new File(preparing(),"."+token+".pending").exists());
        fails(()->prepare(source(2)));NativeBackupArchiveStore.discardPrepared(preparing(),token);try(NativeBackupArchiveStore.Prepared p=prepare(source(2))){assertArrayEquals(source(2),NativeBackupArchiveStore.readPreparedOriginal(preparing(),p.id()));}
        assertArrayEquals(source(1),NativeBackupArchiveStore.readOriginal(saved(),savedId));fails(()->NativeBackupArchiveStore.discardPrepared(saved(),savedId));
    }
    @Test public void malformedPreparationIsRetainedOnlyUntilExplicitCancellation()throws Exception {
        String token=NativeBackupArchiveStore.newActionId();fails(()->NativeBackupArchiveStore.prepare(preparing(),token,new ByteArrayInputStream(NativeBackupArchiveScannerTest.bytes("{\"secret\":\"DO_NOT_LEAK\"}"))));
        assertEquals(0,NativeBackupArchiveStore.listPrepared(preparing()).entries().size());assertFalse(NativeBackupArchiveStore.listPrepared(preparing()).problems().isEmpty());NativeBackupArchiveStore.discardPrepared(preparing(),token);
    }
    @Test public void badSiblingsAndPendingFilesDoNotHideValidCopies()throws Exception {
        String id=NativeBackupArchiveStore.newActionId();try(NativeBackupArchiveStore.Prepared p=prepare(source(1))){NativeBackupArchiveStore.save(saved(),id,p);}
        String badId=NativeBackupArchiveStore.newActionId();Files.write(new File(saved(),badId+".hdbarchive").toPath(),new byte[]{1,2,3});Files.write(new File(saved(),"DO_NOT_LEAK").toPath(),new byte[]{4});
        Files.createDirectory(new File(saved(),"private-subdirectory").toPath());NativeBackupArchiveStore.Listing listing=NativeBackupArchiveStore.list(saved());assertEquals(1,listing.entries().size());assertEquals(id,listing.entries().get(0).id());assertEquals(3,listing.problems().size());
        for(NativeBackupArchiveStore.Problem problem:listing.problems())assertFalse(problem.message().contains("DO_NOT_LEAK"));
    }
    @Test public void countCapacityIncludesUnknownAndPendingNoEviction()throws Exception {
        for(int i=0;i<8;i++){try(NativeBackupArchiveStore.Prepared p=prepare(source(i))){NativeBackupArchiveStore.save(saved(),NativeBackupArchiveStore.newActionId(),p);}}
        try(NativeBackupArchiveStore.Prepared p=prepare(source(99))){fails(()->NativeBackupArchiveStore.save(saved(),NativeBackupArchiveStore.newActionId(),p));}assertEquals(8,NativeBackupArchiveStore.list(saved()).entries().size());
        // Even at capacity, an exact previously committed action remains an idempotent read.
        NativeBackupArchive old=NativeBackupArchiveStore.list(saved()).entries().get(0);byte[] oldBytes=NativeBackupArchiveStore.readOriginal(saved(),old.id());
        try(NativeBackupArchiveStore.Prepared p=prepare(oldBytes)){assertEquals(old.id(),NativeBackupArchiveStore.save(saved(),old.id(),p).id());}
    }
    @Test public void byteCapacityAccountsForCorruptSparseFilesAndHeaders()throws Exception {
        assertTrue(saved().mkdir());File filler=new File(saved(),"bad-private-file");
        try(FileChannel out=FileChannel.open(filler.toPath(),StandardOpenOption.CREATE_NEW,StandardOpenOption.WRITE)){out.position(NativeBackupArchiveStore.MAX_TOTAL_BYTES-1);out.write(ByteBuffer.wrap(new byte[]{0}));}
        try(NativeBackupArchiveStore.Prepared p=prepare(source(1))){fails(()->NativeBackupArchiveStore.save(saved(),NativeBackupArchiveStore.newActionId(),p));}
        assertEquals(NativeBackupArchiveStore.MAX_TOTAL_BYTES,filler.length());assertFalse(NativeBackupArchiveStore.list(saved()).problems().isEmpty());
    }
    @Test public void invalidPathsSymlinksHardlinksAndNestedDirectoriesAreNeverFollowed()throws Exception {
        String id=NativeBackupArchiveStore.newActionId();fails(()->NativeBackupArchiveStore.read(saved(),"../DO_NOT_LEAK"));
        try(NativeBackupArchiveStore.Prepared p=prepare(source(1))){
            File elsewhere=temporary.newFolder();Files.createSymbolicLink(saved().toPath(),elsewhere.toPath());fails(()->NativeBackupArchiveStore.save(saved(),id,p));assertEquals(0,elsewhere.list().length);Files.delete(saved().toPath());
            assertTrue(saved().mkdir());File target=new File(temporary.getRoot(),"DO_NOT_LEAK");Files.write(target.toPath(),source(99));Files.createSymbolicLink(new File(saved(),id+".hdbarchive").toPath(),target.toPath());
            fails(()->NativeBackupArchiveStore.read(saved(),id));fails(()->NativeBackupArchiveStore.save(saved(),id,p));assertArrayEquals(source(99),Files.readAllBytes(target.toPath()));Files.delete(new File(saved(),id+".hdbarchive").toPath());
            Files.createLink(new File(saved(),"hard-link").toPath(),target.toPath());fails(()->NativeBackupArchiveStore.save(saved(),id,p));assertArrayEquals(source(99),Files.readAllBytes(target.toPath()));
        }
    }
    @Test public void tamperRejectsExportBeforeDestinationReceivesAnyByte()throws Exception {
        String id=NativeBackupArchiveStore.newActionId();try(NativeBackupArchiveStore.Prepared p=prepare(source(1))){NativeBackupArchiveStore.save(saved(),id,p);}
        File path=new File(saved(),id+".hdbarchive");byte[] bytes=Files.readAllBytes(path.toPath());bytes[bytes.length-2]=' ';Files.write(path.toPath(),bytes);
        final int[] writes={0};OutputStream destination=new OutputStream(){@Override public void write(int value){writes[0]++;}@Override public void write(byte[] b,int off,int length){writes[0]+=length;}};
        fails(()->NativeBackupArchiveStore.exportOriginal(saved(),id,destination));assertEquals(0,writes[0]);fails(()->NativeBackupArchiveStore.readOriginal(saved(),id));
    }
    @Test public void actualRepositorySnapshotExportArchiveNeverMutatesActiveRepositoryOrConsent()throws Exception {
        final String[] disk={null};final int[] writes={0};LocalRepository repository=new LocalRepository(new LocalRepository.Store(){public JSONObject read()throws Exception{return disk[0]==null?null:new JSONObject(disk[0]);}public void write(JSONObject state){disk[0]=state.toString();writes[0]++;}});
        repository.discoverPublicTarget("https://synthetic.example","synthetic-scope");repository.consentPublicUpload("https://synthetic.example","synthetic-scope");
        repository.create("todo",null,"2026-11-08",new JSONObject().put("text","完整合成正文😀\n"));JSONObject op=repository.nextOperation();repository.freezeOperation(op.getString("op_id"),new JSONObject().put("method","POST").put("path","/synthetic-never-called").put("identity_mode","public").put("origin","https://synthetic.example").put("scope_id","synthetic-scope").put("account_id",repository.workspace().getString("account_id")).put("body",new JSONObject().put("text","完整合成正文😀\n")));
        repository.create("note_entry","life","2026-11-08",new JSONObject().put("text","冲突本机"));JSONObject state=repository.snapshot(),conflicted=state.getJSONArray("operations").getJSONObject(1),local=state.getJSONObject("entities").getJSONObject(conflicted.getString("entity_id")).getJSONObject("local");JSONObject remote=new JSONObject(local.toString()).put("text","冲突远端").put("version",7);repository.markConflict(conflicted.getString("op_id"),remote,"synthetic");
        repository.setDraft("synthetic-empty","");repository.setDraft("synthetic-whitespace","  原文\r\n😀\t  ");
        repository.mutateLabelState(s->s.put("pending",new JSONArray().put(new JSONObject().put("status","queued"))));repository.mutateTodoFeatures(s->s.put("view_mode","strike"));repository.staging(new JSONObject().put("complete",false));
        String before=disk[0];int count=writes[0];JSONObject snapshot=repository.snapshot();File export=temporary.newFolder();String exportId=NativeBackupExportFile.stage(export,snapshot,"2026-11-08T12:34:56Z");byte[] original=NativeBackupExportFile.read(export,exportId);
        String id=NativeBackupArchiveStore.newActionId();try(NativeBackupArchiveStore.Prepared p=prepare(original)){NativeBackupArchive a=NativeBackupArchiveStore.save(saved(),id,p);assertEquals(2,a.statistics().entityCount());assertEquals(2,a.statistics().operationCount());assertEquals(1,a.statistics().conflictCount());assertEquals(2,a.statistics().draftCount());}
        assertArrayEquals(original,NativeBackupArchiveStore.readOriginal(saved(),id));assertEquals(before,disk[0]);assertEquals(count,writes[0]);assertTrue(JsonUtil.equal(snapshot,repository.snapshot()));assertTrue(repository.workspace().getBoolean("upload_consented"));assertEquals("frozen",repository.snapshot().getJSONArray("operations").getJSONObject(0).getString("status"));
    }
    @Test public void exactFortyMiBWholeFileSurvivesBeyondLegacyDisplayBudget()throws Exception {
        String base=NativeBackupArchiveScannerTest.source("");String prefix=base.substring(0,base.indexOf("\"drafts\":{}"))+"\"drafts\":{\"huge\":\"";String suffix="\"}"+base.substring(base.indexOf("\"drafts\":{}")+"\"drafts\":{}".length());
        byte[] head=prefix.getBytes(StandardCharsets.UTF_8),tail=suffix.getBytes(StandardCharsets.UTF_8);int repeat=NativeBackupArchiveStore.MAX_SOURCE_BYTES-head.length-tail.length;
        String token=NativeBackupArchiveStore.newActionId(),id=NativeBackupArchiveStore.newActionId();
        try(NativeBackupArchiveStore.Prepared p=NativeBackupArchiveStore.prepare(preparing(),token,new Repeated(head,repeat,tail))){assertEquals(NativeBackupArchiveStore.MAX_SOURCE_BYTES,p.metadata().sourceLength());NativeBackupArchive a=NativeBackupArchiveStore.save(saved(),id,p);byte[] exact=NativeBackupArchiveStore.readOriginal(saved(),id);assertEquals(NativeBackupArchiveStore.MAX_SOURCE_BYTES,exact.length);assertEquals('a',exact[head.length+repeat-1]);assertEquals(1,a.statistics().draftCount());
            fails(()->NativeBackupInspection.inspect(exact));MessageDigest sha=MessageDigest.getInstance("SHA-256");NativeBackupArchiveStore.exportOriginal(saved(),id,new DigestOutputStream(new OutputStream(){public void write(int b){}public void write(byte[] b,int off,int count){}},sha));assertArrayEquals(MessageDigest.getInstance("SHA-256").digest(exact),sha.digest());
        }
    }
    @Test public void byteLimitRejectsOneExtraByteAndCancellationKeepsSavedFiles()throws Exception {
        String token=NativeBackupArchiveStore.newActionId();fails(()->NativeBackupArchiveStore.prepare(preparing(),token,new Repeated(new byte[0],NativeBackupArchiveStore.MAX_SOURCE_BYTES+1,new byte[0])));NativeBackupArchiveStore.discardPrepared(preparing(),token);
        Thread.currentThread().interrupt();try{fails(()->prepare(source(1)));}finally{Thread.interrupted();}
    }
    @Test public void expiredPreparationRequiresExplicitCancellationAndNeverDeletesPermanentCopy()throws Exception {
        String savedId=NativeBackupArchiveStore.newActionId(),token;try(NativeBackupArchiveStore.Prepared p=prepare(source(1))){token=p.id();NativeBackupArchiveStore.save(saved(),savedId,p);
            File staged=new File(preparing(),token+".hdbprepare");byte[] bytes=Files.readAllBytes(staged.toPath());ByteBuffer.wrap(bytes).putLong(48,System.currentTimeMillis()-NativeBackupArchiveStore.PREPARATION_TTL_MILLIS-1000);
            byte[] sha=MessageDigest.getInstance("SHA-256").digest(Arrays.copyOf(bytes,96));System.arraycopy(sha,0,bytes,96,32);Files.write(staged.toPath(),bytes);
            fails(()->NativeBackupArchiveStore.reopenPrepared(preparing(),token));fails(()->NativeBackupArchiveStore.save(saved(),savedId,p));assertTrue(staged.isFile());assertFalse(NativeBackupArchiveStore.listPrepared(preparing()).problems().isEmpty());
        }assertArrayEquals(source(1),NativeBackupArchiveStore.readOriginal(saved(),savedId));assertTrue(NativeBackupArchiveStore.listPrepared(preparing()).problems().isEmpty());
    }
    @Test public void sourceMutationDuringSaveRefusesCommitAndRetainsPending()throws Exception {
        String id=NativeBackupArchiveStore.newActionId();try(NativeBackupArchiveStore.Prepared p=prepare(source(1))){
            fails(()->NativeBackupArchiveStore.save(saved(),id,p,point->{if("before-create".equals(point)){File f=new File(preparing(),p.id()+".hdbprepare");byte[] bytes=Files.readAllBytes(f.toPath());bytes[bytes.length-2]=' ';Files.write(f.toPath(),bytes);}}));
            fails(()->NativeBackupArchiveStore.read(saved(),id));assertTrue(new File(saved(),"."+id+".pending").isFile());
        }
    }
    @Test public void aggregateTextBeyondFourMiBIsSavedWithoutDependingOnLegacyProjection()throws Exception {
        char[] chars=new char[900000];Arrays.fill(chars,'x');String text=new String(chars),base=NativeBackupArchiveScannerTest.source("");StringBuilder drafts=new StringBuilder("\"drafts\":{");
        for(int i=0;i<5;i++){if(i>0)drafts.append(',');drafts.append('"').append(i).append("\":\"").append(text).append('"');}drafts.append('}');
        byte[] bytes=(base.replace("\"drafts\":{}",drafts.toString())).getBytes(StandardCharsets.UTF_8);assertTrue(bytes.length>NativeBackupInspection.MAX_TEXT_CHARS);String id=NativeBackupArchiveStore.newActionId();
        try(NativeBackupArchiveStore.Prepared p=prepare(bytes)){assertEquals(5,p.metadata().statistics().draftCount());NativeBackupArchiveStore.save(saved(),id,p);}
        assertArrayEquals(bytes,NativeBackupArchiveStore.readOriginal(saved(),id));fails(()->NativeBackupInspection.inspect(bytes));
    }
    @Test public void preparationDoesNotCloseCallerStreamAndNeverReopensConsumedInput()throws Exception {
        final boolean[] closed={false};String token=NativeBackupArchiveStore.newActionId();ByteArrayInputStream input=new ByteArrayInputStream(source(1)){@Override public void close(){closed[0]=true;}};
        try(NativeBackupArchiveStore.Prepared p=NativeBackupArchiveStore.prepare(preparing(),token,input)){
            assertFalse(closed[0]);assertEquals(-1,input.read());fails(()->NativeBackupArchiveStore.prepare(preparing(),token,new InputStream(){public int read(){throw new AssertionError("Existing token must not read its new input");}}));
            assertArrayEquals(source(1),NativeBackupArchiveStore.readPreparedOriginal(preparing(),token));
        }assertFalse(closed[0]);
    }
    @Test public void freshJvmReopensSavedArchiveWithoutAnyInMemoryState()throws Exception {
        String id=NativeBackupArchiveStore.newActionId(),sha;try(NativeBackupArchiveStore.Prepared p=prepare(source(12))){sha=NativeBackupArchiveStore.save(saved(),id,p).sourceSha256();}
        Process process=new ProcessBuilder(new File(System.getProperty("java.home"),"bin/java").getAbsolutePath(),"-Xmx128m","-XX:ActiveProcessorCount=2","-cp",System.getProperty("java.class.path"),getClass().getName(),saved().getAbsolutePath(),id,sha).redirectErrorStream(true).start();ByteArrayOutputStream output=new ByteArrayOutputStream();byte[] b=new byte[1024];int n;while((n=process.getInputStream().read(b))!=-1)output.write(b,0,n);assertEquals(output.toString("UTF-8"),0,process.waitFor());assertTrue(output.toString("UTF-8").contains("REOPENED"));
    }
    public static void main(String[] args)throws Exception{NativeBackupArchive a=NativeBackupArchiveStore.read(new File(args[0]),args[1]);if(!args[2].equals(a.sourceSha256()))throw new AssertionError();if(NativeBackupArchiveStore.readOriginal(new File(args[0]),args[1]).length!=a.sourceLength())throw new AssertionError();System.out.println("REOPENED");}
    private static final class Repeated extends InputStream {
        final byte[] head,tail;final int repeat;long offset;Repeated(byte[] head,int repeat,byte[] tail){this.head=head;this.repeat=repeat;this.tail=tail;}
        @Override public int read(){long p=offset++;if(p<head.length)return head[(int)p]&255;p-=head.length;if(p<repeat)return 'a';p-=repeat;if(p<tail.length)return tail[(int)p]&255;offset--;return -1;}
        @Override public int read(byte[] bytes,int off,int len){int n=0;while(n<len){int value=read();if(value<0)break;bytes[off+n++]=(byte)value;}return n==0?-1:n;}
    }
}
