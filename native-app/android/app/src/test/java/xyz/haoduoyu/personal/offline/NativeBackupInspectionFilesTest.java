package xyz.haoduoyu.personal.offline;

import org.junit.Test;
import org.junit.Rule;
import org.junit.rules.TemporaryFolder;
import java.io.*;
import java.nio.file.Files;
import java.util.*;
import static org.junit.Assert.*;
import static xyz.haoduoyu.personal.offline.NativeBackupInspectionTest.*;

/** App-private cache simulation, using only fresh temporary synthetic files. */
public class NativeBackupInspectionFilesTest {
    @Rule public TemporaryFolder temporary=new TemporaryFolder();
    private File dir()throws IOException{return temporary.newFolder();}
    private File file(File directory,String token,String suffix){return new File(directory,token+suffix);}
    private String staged(File directory)throws Exception{String token=NativeBackupInspectionFiles.request(directory);NativeBackupInspectionFiles.stage(directory,token,bytes(BASE));return token;}
    private void setTime(File f,long time,boolean copy)throws Exception{try(RandomAccessFile out=new RandomAccessFile(f,"rw")){out.seek(copy?4:0);out.writeLong(time);}}
    @Test public void requestStageReadDiscardLifecycle()throws Exception{
        File directory=new File(dir(),"nested/cache");String token=NativeBackupInspectionFiles.request(directory);
        assertTrue(NativeBackupInspectionFiles.validToken(token));assertTrue(NativeBackupInspectionFiles.pending(directory,token));assertFalse(NativeBackupInspectionFiles.fresh(directory,token));
        byte[] data=bytes(BASE+" \n");NativeBackupInspectionFiles.stage(directory,token,data);
        assertFalse(NativeBackupInspectionFiles.pending(directory,token));assertTrue(NativeBackupInspectionFiles.fresh(directory,token));assertEquals(digest(data),NativeBackupInspectionFiles.read(directory,token).sha256());
        assertArrayEquals(new String[]{token+".copy"},directory.list());
        NativeBackupInspectionFiles.discard(directory,token);NativeBackupInspectionFiles.discard(directory,token);
        assertFalse(NativeBackupInspectionFiles.fresh(directory,token));assertFalse(NativeBackupInspectionFiles.pending(directory,token));assertEquals(0,directory.list().length);rejected(()->NativeBackupInspectionFiles.read(directory,token));
    }
    @Test public void tokensAreRandomStrictAndCannotEscapeDirectory()throws Exception{
        File directory=dir();Set<String> ids=new HashSet<>();for(int i=0;i<50;i++){String id=NativeBackupInspectionFiles.request(directory);assertTrue(ids.add(id));assertTrue(NativeBackupInspectionFiles.validToken(id));}
        File sentinel=temporary.newFile("sentinel");Files.write(sentinel.toPath(),bytes("untouched"));
        for(String bad:new String[]{null,"","../sentinel","../../sentinel","/tmp/escape","00000000-0000-0000-0000-00000000000G","AAAAAAAA-AAAA-AAAA-AAAA-AAAAAAAAAAAA","00000000-0000-0000-0000-000000000000.copy"}){
            assertFalse(NativeBackupInspectionFiles.validToken(bad));rejected(()->NativeBackupInspectionFiles.pending(directory,bad));rejected(()->NativeBackupInspectionFiles.read(directory,bad));rejected(()->NativeBackupInspectionFiles.stage(directory,bad,bytes(BASE)));assertFalse(NativeBackupInspectionFiles.fresh(directory,bad));NativeBackupInspectionFiles.discard(directory,bad);
        }
        assertEquals("untouched",new String(Files.readAllBytes(sentinel.toPath()),java.nio.charset.StandardCharsets.UTF_8));
    }
    @Test public void canonicalPathRejectsSymlinkEscape()throws Exception{
        File directory=dir();String token=NativeBackupInspectionFiles.request(directory);File outside=temporary.newFile();Files.write(outside.toPath(),bytes("outside"));Files.createSymbolicLink(file(directory,token,".copy").toPath(),outside.toPath());
        rejected(()->NativeBackupInspectionFiles.read(directory,token));assertFalse(NativeBackupInspectionFiles.fresh(directory,token));NativeBackupInspectionFiles.discard(directory,token);assertEquals("outside",new String(Files.readAllBytes(outside.toPath()),java.nio.charset.StandardCharsets.UTF_8));
    }
    @Test public void expiredFutureAndMalformedMarkersAreRejected()throws Exception{
        File directory=dir();for(long time:new long[]{0,System.currentTimeMillis()-NativeBackupInspectionFiles.TTL_MILLIS-5000,System.currentTimeMillis()+60000}){String token=NativeBackupInspectionFiles.request(directory);setTime(file(directory,token,".pending"),time,false);rejected(()->NativeBackupInspectionFiles.pending(directory,token));NativeBackupInspectionFiles.discard(directory,token);}
        String token=NativeBackupInspectionFiles.request(directory);try(FileOutputStream out=new FileOutputStream(file(directory,token,".pending"),true)){out.write(1);}rejected(()->NativeBackupInspectionFiles.pending(directory,token));Files.write(file(directory,token,".pending").toPath(),new byte[]{0});rejected(()->NativeBackupInspectionFiles.pending(directory,token));
    }
    @Test public void copiesExpireAndRequestCleansOnlyRecognizedExpiredFiles()throws Exception{
        File directory=dir();String token=staged(directory);setTime(file(directory,token,".copy"),System.currentTimeMillis()-NativeBackupInspectionFiles.TTL_MILLIS-5000,true);assertFalse(NativeBackupInspectionFiles.fresh(directory,token));rejected(()->NativeBackupInspectionFiles.read(directory,token));
        String pending=NativeBackupInspectionFiles.request(directory);File temp=new File(directory,"checking-orphan.tmp"),unrelated=new File(directory,"keep.txt");Files.write(temp.toPath(),bytes("orphan"));Files.write(unrelated.toPath(),bytes("keep"));
        for(File f:new File[]{file(directory,token,".copy"),file(directory,pending,".pending"),temp,unrelated})assertTrue(f.setLastModified(System.currentTimeMillis()-NativeBackupInspectionFiles.TTL_MILLIS-10000));
        String current=NativeBackupInspectionFiles.request(directory);assertFalse(file(directory,token,".copy").exists());assertFalse(file(directory,pending,".pending").exists());assertFalse(temp.exists());assertTrue(unrelated.exists());assertTrue(NativeBackupInspectionFiles.pending(directory,current));
    }
    @Test public void corruptTruncatedAppendedOrLengthTamperedCopiesFailClosed()throws Exception{
        File directory=dir();String template=staged(directory);byte[] pristine=Files.readAllBytes(file(directory,template,".copy").toPath());
        for(int length:new int[]{0,3,11,15,30,pristine.length-1}){Files.write(file(directory,template,".copy").toPath(),Arrays.copyOf(pristine,length));rejected(()->NativeBackupInspectionFiles.read(directory,template));}
        byte[] appended=Arrays.copyOf(pristine,pristine.length+1);Files.write(file(directory,template,".copy").toPath(),appended);rejected(()->NativeBackupInspectionFiles.read(directory,template));
        for(int offset:new int[]{0,12,18,pristine.length-3}){byte[] altered=pristine.clone();altered[offset]^=1;Files.write(file(directory,template,".copy").toPath(),altered);rejected(()->NativeBackupInspectionFiles.read(directory,template));}
        Files.write(file(directory,template,".copy").toPath(),pristine);setTime(file(directory,template,".copy"),System.currentTimeMillis()+60000,true);assertFalse(NativeBackupInspectionFiles.fresh(directory,template));rejected(()->NativeBackupInspectionFiles.read(directory,template));
    }
    @Test public void interruptedOrInvalidStageLeavesNoTemporaryCopyAndCancelCleansMarker()throws Exception{
        File directory=dir();String token=NativeBackupInspectionFiles.request(directory);
        for(byte[] bad:new byte[][]{null,new byte[0],new byte[NativeBackupInspection.MAX_BYTES+1]})rejected(()->NativeBackupInspectionFiles.stage(directory,token,bad));
        Thread.currentThread().interrupt();try{rejected(()->NativeBackupInspectionFiles.stage(directory,token,bytes(BASE)));assertTrue(Thread.currentThread().isInterrupted());}finally{Thread.interrupted();}
        assertArrayEquals(new String[]{token+".pending"},directory.list());NativeBackupInspectionFiles.discard(directory,token);assertEquals(0,directory.list().length);
    }
    @Test public void existingCopyCannotBeOverwrittenAndNoTempLeaks()throws Exception{
        File directory=dir();String token=staged(directory);String original=NativeBackupInspectionFiles.read(directory,token).sha256();rejected(()->NativeBackupInspectionFiles.stage(directory,token,bytes(BASE+" ")));assertEquals(original,NativeBackupInspectionFiles.read(directory,token).sha256());assertArrayEquals(new String[]{token+".copy"},directory.list());
    }
    @Test public void sixteenMiBFileRoundTripsWithoutTruncation()throws Exception{
        File directory=dir();String token=NativeBackupInspectionFiles.request(directory);byte[] data=new byte[16*1024*1024];Arrays.fill(data,(byte)' ');byte[] base=bytes(BASE);System.arraycopy(base,0,data,0,base.length);NativeBackupInspectionFiles.stage(directory,token,data);assertEquals(digest(data),NativeBackupInspectionFiles.read(directory,token).sha256());
    }
}
