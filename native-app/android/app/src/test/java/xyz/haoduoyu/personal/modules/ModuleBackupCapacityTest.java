package xyz.haoduoyu.personal.modules;

import android.content.Context;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.time.LocalDate;
import java.util.Arrays;
import org.json.JSONObject;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.annotation.*;
import xyz.haoduoyu.personal.offline.NativeBackupExportFile;
import static org.junit.Assert.*;
import static xyz.haoduoyu.personal.modules.DiagnosisReaderTest.*;

/** Deliberately large but wholly synthetic stores. Checks actual bytes, never production data. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk=28,manifest=Config.NONE,application=ContentReviewLocalStoreTest.SyntheticApplication.class)
@SQLiteMode(SQLiteMode.Mode.NATIVE)
public final class ModuleBackupCapacityTest {
    private Context app;
    @Before public void before(){app=RuntimeEnvironment.getApplication();app.deleteDatabase(LocalDiagnosisStore.DATABASE);}
    private static String repeated(char value,int count){char[] chars=new char[count];Arrays.fill(chars,value);return new String(chars);}
    private static JSONObject largeDay(String day,String text)throws Exception {
        JSONObject doc=ReminderPresentationTest.day(day,text),base=doc.getJSONArray("items").getJSONObject(0);org.json.JSONArray rows=new org.json.JSONArray();
        for(int i=0;i<65;i++)rows.put(new JSONObject(base.toString()).put("id",id(i+1)).put("source_key","synthetic:"+i));return doc.put("items",rows);
    }
    @Test public void validAggregateAbove40MiBStillExportsOneCompleteSmallDate()throws Exception{
        String large=repeated('x',16300);LocalRemindersStore store=new LocalRemindersStore(app);
        for(int i=0;i<41;i++){String day=LocalDate.of(2025,1,1).plusDays(i).toString();store.importCompleteDay(day,ModuleData.complete(largeDay(day,large)),i+1,LocalRemindersStore.Origin.EXPLICIT_OFFLINE_CHOICE,"");}
        String chosen="2026-11-09",body="小范围完整原文\r\n🐟  ";store.importCompleteDay(chosen,ModuleData.complete(ReminderPresentationTest.day(chosen,body)),100,LocalRemindersStore.Origin.EXPLICIT_OFFLINE_CHOICE,"");
        assertEquals(42,store.backupDays().size());File file=new File(app.getNoBackupFilesDir(),"native-local-reminders-v1/"+chosen+".json");byte[] original=Files.readAllBytes(file.toPath());
        try{ModuleBackupSnapshot.capture(app);fail("Combined snapshot must exceed its aggregate budget");}catch(java.io.IOException expected){}
        JSONObject selected=ModuleBackupSelection.capture(app,new ModuleBackupSelection.Choice("reminders",chosen,"synthetic"));
        String token=NativeBackupExportFile.stageModule(ModuleBackupExportActions.directory(app),selected);byte[] bytes=NativeBackupExportFile.read(ModuleBackupExportActions.directory(app),token);assertTrue(bytes.length<10000);
        JSONObject content=new JSONObject(new String(bytes,StandardCharsets.UTF_8));assertEquals(body,content.getJSONObject("module_copy").getJSONArray("entries").getJSONObject(0).getJSONObject("data").getJSONArray("items").getJSONObject(0).getString("summary"));assertArrayEquals(original,Files.readAllBytes(file.toPath()));
    }
    @Test public void finalControlEscapeExpansionRefusesBeforeAnyDestinationInsteadOfTruncating()throws Exception{
        String body=repeated('\n',7*1024*1024);new LocalAiReportsStore(app).importComplete(AiDailyPresentationTest.collection(AiDailyPresentationTest.row("synthetic-large","GPT",body,"2026-11-09T00:00:00Z")),1,LocalRemindersStore.Origin.EXPLICIT_OFFLINE_CHOICE,"");
        File original=new File(app.getNoBackupFilesDir(),"native-local-ai-reports-v1.json");long originalSize=original.length();assertTrue(originalSize<LocalAiReportsStore.MAX_BYTES);
        JSONObject selected=ModuleBackupSelection.capture(app,new ModuleBackupSelection.Choice("ai_reports","ai_reports","synthetic"));File staging=ModuleBackupExportActions.directory(app);
        try{NativeBackupExportFile.stageModule(staging,selected);fail("Final serialized bytes exceed40MiB even though the stored source fits20MiB");}catch(NativeBackupExportFile.TooLarge expected){}
        assertEquals(originalSize,original.length());assertEquals(0,staging.listFiles().length);assertEquals(body,new LocalAiReportsStore(app).read().data.payload.getJSONArray("items").getJSONObject(0).getString("content"));
    }
    @Test public void oneLargeDiagnosisHistoryIsRefusedWholeWhileAnotherSourceStillExports()throws Exception{
        String body=repeated('x',1536*1024);try(LocalDiagnosisStore store=new LocalDiagnosisStore(app)){
            for(int i=0;i<29;i++)store.importVerified(SCOPE_A,data(row(1,i+":"+body)),i+1);
            store.importVerified(SCOPE_B,data(row(2,"other complete source")),50);
        }
        try(LocalDiagnosisStore store=new LocalDiagnosisStore(app)){assertEquals(2,store.backupSources().length());}
        try{ModuleBackupSelection.capture(app,new ModuleBackupSelection.Choice("diagnosis",SCOPE_A,"large history"));fail("Must not omit old revisions to fit40MiB");}catch(java.io.IOException expected){}
        JSONObject doc=ModuleBackupSelection.capture(app,new ModuleBackupSelection.Choice("diagnosis",SCOPE_B,"small source"));assertEquals(1,doc.getJSONObject("module_copy").getJSONArray("entries").getJSONObject(0).getJSONObject("data").getJSONArray("revisions").length());
        try(LocalDiagnosisStore store=new LocalDiagnosisStore(app)){
            try(android.database.Cursor cursor=store.getReadableDatabase().rawQuery("SELECT count(*) FROM diagnosis_revisions WHERE scope=?",new String[]{SCOPE_A})){assertTrue(cursor.moveToFirst());assertEquals(29,cursor.getInt(0));}
            assertEquals(SCOPE_B,store.readSelected().payload.getString("scope"));
        }
    }
}
