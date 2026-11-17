package xyz.haoduoyu.personal.modules;

import android.app.Application;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.UUID;
import org.json.JSONObject;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(manifest=Config.NONE,sdk=28,application=LocalAiReportsStoreTest.TestApplication.class)
public final class LocalAiReportsStoreTest {
    public static final class TestApplication extends Application{
        private File directory;
        @Override public File getNoBackupFilesDir(){if(directory==null)directory=new File(System.getProperty("java.io.tmpdir"),"local-ai-reports-"+UUID.randomUUID());if(!directory.isDirectory()&&!directory.mkdirs())throw new IllegalStateException("Synthetic storage unavailable");return directory;}
    }
    private ModuleData data(String text)throws Exception{return AiDailyPresentationTest.collection(AiDailyPresentationTest.row("one","GPT","2026-10-27\n"+text,"2026-10-28T01:00:00Z"));}
    @Test public void noDeviceCollectionDoesNotReadOrAdoptAnOldRemoteIdentity()throws Exception{
        new ModuleCache(RuntimeEnvironment.getApplication()).write("foreign-owner","ai-reports-all",data("不得自动采用"),100);
        assertNull(new LocalAiReportsStore(RuntimeEnvironment.getApplication()).read());
    }
    @Test public void completeImportRoundTripsOriginalPayloadScopeAndExplicitProvenance()throws Exception{
        LocalAiReportsStore store=new LocalAiReportsStore(RuntimeEnvironment.getApplication());ModuleData exact=data("  全文😀\n尾部  \n");
        store.importComplete(exact,100,LocalRemindersStore.Origin.VERIFIED_ONLINE,"verified-synthetic-scope");
        LocalAiReportsStore.Entry entry=new LocalAiReportsStore(RuntimeEnvironment.getApplication()).read();assertEquals(100,entry.importedAt);assertEquals("verified-synthetic-scope",entry.sourceScope);assertEquals(exact.payload.toString(),entry.data.payload.toString());
        store.importComplete(exact,200,LocalRemindersStore.Origin.EXPLICIT_OFFLINE_CHOICE,"old-unverified-scope");assertEquals(LocalRemindersStore.Origin.EXPLICIT_OFFLINE_CHOICE,store.read().origin);
    }
    @Test public void partialAndUnscopedOnlineImportsNeverReplaceTheExistingCollection()throws Exception{
        LocalAiReportsStore store=new LocalAiReportsStore(RuntimeEnvironment.getApplication());store.importComplete(data("原文"),100,LocalRemindersStore.Origin.VERIFIED_ONLINE,"scope");
        try{store.importComplete(new ModuleData(data("不得替换").payload,false,"partial"),200,LocalRemindersStore.Origin.VERIFIED_ONLINE,"scope");fail();}catch(IOException expected){}
        try{store.importComplete(data("不得替换"),200,LocalRemindersStore.Origin.VERIFIED_ONLINE,"");fail();}catch(IOException expected){}
        assertEquals("原文",AiDailyPresentation.groups(store.read().data,"2026-10-28").get("GPT").get(0).body);
    }
    @Test public void corruptedChecksumAndTrailingDataRemainErrorsAndKeepOriginalBytes()throws Exception{
        LocalAiReportsStore store=new LocalAiReportsStore(RuntimeEnvironment.getApplication());store.importComplete(data("完整原文"),100,LocalRemindersStore.Origin.VERIFIED_ONLINE,"scope");
        File file=new File(RuntimeEnvironment.getApplication().getNoBackupFilesDir(),"native-local-ai-reports-v1.json");byte[] original=Files.readAllBytes(file.toPath());
        for(byte[] broken:new byte[][]{(new String(original,StandardCharsets.UTF_8)+" junk").getBytes(StandardCharsets.UTF_8),new String(original,StandardCharsets.UTF_8).replace("完整原文","被改原文").getBytes(StandardCharsets.UTF_8),new byte[]{(byte)0xc3,(byte)0x28}}){Files.write(file.toPath(),broken);try{store.read();fail();}catch(IOException expected){}assertArrayEquals(broken,Files.readAllBytes(file.toPath()));}
    }
    @Test public void validEmptyUnknownDatesAndInterruptedWritesStayDistinct()throws Exception{
        LocalAiReportsStore store=new LocalAiReportsStore(RuntimeEnvironment.getApplication());store.importComplete(AiDailyPresentationTest.collection(),100,LocalRemindersStore.Origin.VERIFIED_ONLINE,"scope");assertNotNull(store.read());assertEquals(0,store.read().data.payload.getJSONArray("items").length());
        store.importComplete(AiDailyPresentationTest.collection(AiDailyPresentationTest.row("u","other","保留未知日期原文","invalid")),200,LocalRemindersStore.Origin.VERIFIED_ONLINE,"scope");assertEquals(1,AiDailyPresentation.unknownDates(store.read().data));
        try{Thread.currentThread().interrupt();store.importComplete(data("不能覆盖"),300,LocalRemindersStore.Origin.VERIFIED_ONLINE,"scope");fail();}catch(IOException expected){}finally{Thread.interrupted();}assertEquals(1,AiDailyPresentation.unknownDates(store.read().data));
    }
}
