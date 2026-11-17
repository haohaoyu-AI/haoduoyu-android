package xyz.haoduoyu.personal.modules;

import android.app.Application;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.UUID;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(manifest=Config.NONE, sdk=28, application=LocalRemindersStoreTest.TestApplication.class)
public final class LocalRemindersStoreTest {
    public static final class TestApplication extends Application {
        private File directory;
        @Override public File getNoBackupFilesDir(){
            if(directory==null)directory=new File(System.getProperty("java.io.tmpdir"),"local-reminders-"+UUID.randomUUID());
            if(!directory.isDirectory()&&!directory.mkdirs())throw new IllegalStateException("Synthetic directory unavailable");return directory;
        }
    }
    @Test public void missingLocalDayIsNullAndNeverConsultsRemoteCaches() throws Exception {
        LocalRemindersStore store=new LocalRemindersStore(RuntimeEnvironment.getApplication());
        new ModuleCache(RuntimeEnvironment.getApplication()).write("other-remote-identity","work-reminders:"+ReminderPresentationTest.DAY,
                ModuleData.complete(ReminderPresentationTest.day(ReminderPresentationTest.DAY,"不得自动采用")),1);
        assertNull(store.readDay(ReminderPresentationTest.DAY));
        assertFalse(new File(RuntimeEnvironment.getApplication().getNoBackupFilesDir(),"native-local-reminders-v1").exists());
    }
    @Test public void explicitImportsRoundTripAllTextAndProvenanceIndependentlyByDate() throws Exception {
        LocalRemindersStore store=new LocalRemindersStore(RuntimeEnvironment.getApplication());
        String text="  原文\n<b>不作 HTML 解释</b>😀  \n"; long at=1793140000000L;
        store.importCompleteDay(ReminderPresentationTest.DAY,ModuleData.complete(ReminderPresentationTest.day(ReminderPresentationTest.DAY,text)),at,LocalRemindersStore.Origin.VERIFIED_ONLINE);
        LocalRemindersStore.Entry entry=new LocalRemindersStore(RuntimeEnvironment.getApplication()).readDay(ReminderPresentationTest.DAY);
        assertEquals(at,entry.importedAt);assertEquals(LocalRemindersStore.Origin.VERIFIED_ONLINE,entry.origin);
        assertEquals(text,ReminderPresentation.cards(entry.data,ReminderPresentationTest.DAY).get(0).summary);
        assertNull(store.readDay("2026-10-27"));
        store.importCompleteDay("2026-10-27",ModuleData.complete(ReminderPresentationTest.day("2026-10-27","另一天")),at+1,LocalRemindersStore.Origin.EXPLICIT_OFFLINE_CHOICE);
        assertEquals(LocalRemindersStore.Origin.EXPLICIT_OFFLINE_CHOICE,store.readDay("2026-10-27").origin);
        assertEquals(text,ReminderPresentation.cards(store.readDay(ReminderPresentationTest.DAY).data,ReminderPresentationTest.DAY).get(0).summary);
    }
    @Test public void incompleteInvalidAndWrongDateImportsPreserveThePreviousCompleteCopy() throws Exception {
        LocalRemindersStore store=new LocalRemindersStore(RuntimeEnvironment.getApplication());
        JSONObject good=ReminderPresentationTest.day(ReminderPresentationTest.DAY,"原本机记录");
        store.importCompleteDay(ReminderPresentationTest.DAY,ModuleData.complete(good),100,LocalRemindersStore.Origin.VERIFIED_ONLINE);
        JSONObject invalid=new JSONObject(good.toString());invalid.getJSONArray("items").getJSONObject(0).remove("updated_at");
        for(ModuleData data:new ModuleData[]{new ModuleData(good,false,"partial"),ModuleData.complete(invalid),ModuleData.complete(ReminderPresentationTest.day("2026-10-27","错日"))}){
            try{store.importCompleteDay(ReminderPresentationTest.DAY,data,200,LocalRemindersStore.Origin.VERIFIED_ONLINE);fail();}catch(IOException expected){}
            assertEquals("原本机记录",ReminderPresentation.cards(store.readDay(ReminderPresentationTest.DAY).data,ReminderPresentationTest.DAY).get(0).summary);
        }
    }
    @Test public void corruptionTrailingBytesAndChecksumMismatchAreErrorsNotEmptyDays() throws Exception {
        LocalRemindersStore store=new LocalRemindersStore(RuntimeEnvironment.getApplication());
        store.importCompleteDay(ReminderPresentationTest.DAY,ModuleData.complete(ReminderPresentationTest.day(ReminderPresentationTest.DAY,"保留原文")),100,LocalRemindersStore.Origin.VERIFIED_ONLINE);
        File file=new File(RuntimeEnvironment.getApplication().getNoBackupFilesDir(),"native-local-reminders-v1/"+ReminderPresentationTest.DAY+".json");
        byte[] original=Files.readAllBytes(file.toPath());
        for(byte[] damaged:new byte[][]{"{".getBytes(StandardCharsets.UTF_8),(new String(original,StandardCharsets.UTF_8)+" garbage").getBytes(StandardCharsets.UTF_8),new String(original,StandardCharsets.UTF_8).replace("保留原文","意外更改").getBytes(StandardCharsets.UTF_8),new byte[]{(byte)0xc3,(byte)0x28}}){
            Files.write(file.toPath(),damaged);try{store.readDay(ReminderPresentationTest.DAY);fail();}catch(IOException expected){}
            assertArrayEquals(damaged,Files.readAllBytes(file.toPath()));
        }
        Files.write(file.toPath(),original);assertNotNull(store.readDay(ReminderPresentationTest.DAY));
    }
    @Test public void interruptedImportDoesNotReplaceAnExistingCopy() throws Exception {
        LocalRemindersStore store=new LocalRemindersStore(RuntimeEnvironment.getApplication());
        store.importCompleteDay(ReminderPresentationTest.DAY,ModuleData.complete(ReminderPresentationTest.day(ReminderPresentationTest.DAY,"原副本")),100,LocalRemindersStore.Origin.VERIFIED_ONLINE);
        try{Thread.currentThread().interrupt();store.importCompleteDay(ReminderPresentationTest.DAY,ModuleData.complete(ReminderPresentationTest.day(ReminderPresentationTest.DAY,"不得覆盖")),200,LocalRemindersStore.Origin.VERIFIED_ONLINE);fail();}
        catch(IOException expected){}finally{Thread.interrupted();}
        assertEquals("原副本",ReminderPresentation.cards(store.readDay(ReminderPresentationTest.DAY).data,ReminderPresentationTest.DAY).get(0).summary);
    }
    @Test public void validatedEmptyImportIsARealLocalDayRatherThanMissingOrCorrupt() throws Exception {
        LocalRemindersStore store=new LocalRemindersStore(RuntimeEnvironment.getApplication());
        JSONObject empty=ReminderPresentationTest.day(ReminderPresentationTest.DAY,"").put("items",new JSONArray());
        store.importCompleteDay(ReminderPresentationTest.DAY,ModuleData.complete(empty),100,LocalRemindersStore.Origin.VERIFIED_ONLINE);
        assertNotNull(store.readDay(ReminderPresentationTest.DAY));assertTrue(ReminderPresentation.cards(store.readDay(ReminderPresentationTest.DAY).data,ReminderPresentationTest.DAY).isEmpty());
    }
    @Test public void dayTraversalAndNullOriginCannotWriteAFile() throws Exception {
        LocalRemindersStore store=new LocalRemindersStore(RuntimeEnvironment.getApplication());
        try{store.readDay("../../data");fail();}catch(IllegalArgumentException expected){}
        try{store.importCompleteDay(ReminderPresentationTest.DAY,ModuleData.complete(ReminderPresentationTest.day(ReminderPresentationTest.DAY,"合成")),100,null);fail();}catch(IllegalArgumentException expected){}
    }
}
