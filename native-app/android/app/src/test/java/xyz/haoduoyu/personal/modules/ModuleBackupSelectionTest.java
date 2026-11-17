package xyz.haoduoyu.personal.modules;

import android.content.Context;
import android.database.sqlite.SQLiteDatabase;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.*;
import org.json.*;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.annotation.*;
import xyz.haoduoyu.personal.offline.*;
import static org.junit.Assert.*;
import static xyz.haoduoyu.personal.modules.DiagnosisReaderTest.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=28,manifest=Config.NONE,application=ContentReviewLocalStoreTest.SyntheticApplication.class)
@SQLiteMode(SQLiteMode.Mode.NATIVE)
public final class ModuleBackupSelectionTest {
    Context app;
    @Before public void before(){app=RuntimeEnvironment.getApplication();app.deleteDatabase(LocalDiagnosisStore.DATABASE);ModuleRuntime.resetForTests();ModuleRuntime.factory=authenticated->{throw new AssertionError("No remote identity during selected backup");};}
    @After public void after(){ModuleRuntime.resetForTests();assertFalse(app.getDatabasePath("haoduoyu-offline.db").exists());}
    private File owner(){return app.getNoBackupFilesDir();}
    private File report(){return new File(owner(),"native-local-ai-reports-v1.json");}
    private void reviews(String account,String content)throws Exception{
        JSONObject payload=new JSONObject().put("account",account).put("read_revision",1);
        for(String key:ContentReviewLocalStore.KEYS)payload.put(key,new JSONArray());
        payload.getJSONArray("notes").put(new JSONObject().put("id",id(8)).put("account",account).put("content_hash",SCOPE_A).put("body_md",content).put("future",new JSONObject().put("value","unchanged")));
        new ContentReviewLocalStore(app).save(account,ModuleData.complete(payload),14,"user_import");
    }
    private void reports(String content)throws Exception{new LocalAiReportsStore(app).importComplete(AiDailyPresentationTest.collection(AiDailyPresentationTest.row("one","GPT",content,"2026-11-09T01:00:00Z")),10,LocalRemindersStore.Origin.EXPLICIT_OFFLINE_CHOICE,"");}
    private void reminder(String day,String content)throws Exception{new LocalRemindersStore(app).importCompleteDay(day,ModuleData.complete(ReminderPresentationTest.day(day,content)),11,LocalRemindersStore.Origin.EXPLICIT_OFFLINE_CHOICE,"");}
    private void diagnoses()throws Exception{try(LocalDiagnosisStore store=new LocalDiagnosisStore(app)){store.importVerified(SCOPE_A,data(row(1,"old")),1);store.importVerified(SCOPE_A,data(row(1,"new")),2);store.importVerified(SCOPE_B,data(row(2,"other")),3);}}
    private ModuleBackupSelection.Choice choice(String module,String identity){return new ModuleBackupSelection.Choice(module,identity,"synthetic choice");}
    private JSONObject capture(String module,String identity)throws Exception{return ModuleBackupSelection.capture(app,choice(module,identity));}
    private JSONObject section(JSONObject doc)throws Exception{return doc.getJSONObject("module_copy");}
    private JSONObject payload(JSONObject doc)throws Exception{return section(doc).getJSONArray("entries").getJSONObject(0).getJSONObject("data");}
    interface Checked {void run()throws Exception;}
    private void rejects(Checked action)throws Exception{try{action.run();fail("Expected complete-unit refusal");}catch(Exception expected){assertNotNull(expected.getMessage());}}
    private static Map<String,byte[]> files(File root)throws Exception{Map<String,byte[]> out=new TreeMap<>();walk(root,root,out);return out;}
    private static void walk(File root,File current,Map<String,byte[]> out)throws Exception{if(!current.exists())return;if(current.isDirectory()){for(File child:current.listFiles())walk(root,child,out);}else out.put(root.toPath().relativize(current.toPath()).toString(),Files.readAllBytes(current.toPath()));}
    private static void unchanged(Map<String,byte[]> a,Map<String,byte[]> b){assertEquals(a.keySet(),b.keySet());for(String k:a.keySet())assertArrayEquals(k,a.get(k),b.get(k));}
    @Test public void freshEnumerationNeverInitializesStoresOrAdoptsNetworkCaches()throws Exception{
        new ModuleCache(app).write("remote","ai-reports-all",AiDailyPresentationTest.collection(),1);
        ModuleBackupSelection.Listing list=ModuleBackupSelection.list(app);assertTrue(list.choices.isEmpty());assertFalse(report().exists());assertFalse(app.getDatabasePath(LocalDiagnosisStore.DATABASE).exists());assertTrue(list.summary.contains("未保存"));
    }
    @Test public void inventoryOffersEveryAccountDateCollectionAndSourceWithoutChangingStores()throws Exception{
        reviews("V字","first");reviews("隐藏的另一个账号","second");reports("report");reminder("2025-01-01","old");reminder("2026-11-09","new");diagnoses();
        Map<String,byte[]> original=files(owner());byte[] database=Files.readAllBytes(app.getDatabasePath(LocalDiagnosisStore.DATABASE).toPath());
        ModuleBackupSelection.Listing list=ModuleBackupSelection.list(app);assertEquals(7,list.choices.size());Set<String> keys=new HashSet<>();for(ModuleBackupSelection.Choice c:list.choices)assertTrue(keys.add(c.module+":"+c.identity));
        assertTrue(keys.contains("review:隐藏的另一个账号"));assertTrue(keys.contains("reminders:2025-01-01"));assertTrue(keys.contains("diagnosis:"+SCOPE_A));
        unchanged(original,files(owner()));assertArrayEquals(database,Files.readAllBytes(app.getDatabasePath(LocalDiagnosisStore.DATABASE).toPath()));
    }
    @Test public void selectedReviewContainsAllEightCollectionsAndOnlyTheExactAccount()throws Exception{
        reviews("V字","A\r\n🐟  ");reviews("另一个账号","DO_NOT_INCLUDE");Map<String,byte[]> original=files(owner());JSONObject doc=capture("review","V字");
        assertEquals(SelectedModuleBackup.FORMAT,doc.getString("format"));assertFalse(doc.has("state"));assertEquals("not_included",doc.getJSONObject("coverage").getString("core"));
        assertEquals(1,section(doc).getJSONArray("entries").length());JSONObject data=payload(doc);for(String key:ContentReviewLocalStore.KEYS)assertTrue(data.get(key) instanceof JSONArray);
        assertEquals("A\r\n🐟  ",data.getJSONArray("notes").getJSONObject(0).getString("body_md"));assertFalse(doc.toString().contains("DO_NOT_INCLUDE"));unchanged(original,files(owner()));
    }
    @Test public void selectedReminderKeepsOneDateAndItsCompleteOriginalText()throws Exception{
        reminder("2025-01-01","旧日\r\n🐟  ");reminder("2026-11-09","OTHER_DATE");JSONObject doc=capture("reminders","2025-01-01");assertEquals(1,section(doc).getJSONArray("entries").length());assertEquals("旧日\r\n🐟  ",payload(doc).getJSONArray("items").getJSONObject(0).getString("summary"));assertFalse(doc.toString().contains("OTHER_DATE"));
    }
    @Test public void diagnosisExportsAllSelectedHistoryAndPreservesActualOtherSelectedScope()throws Exception{
        diagnoses();byte[] before=Files.readAllBytes(app.getDatabasePath(LocalDiagnosisStore.DATABASE).toPath());JSONObject doc=capture("diagnosis",SCOPE_A);JSONObject section=section(doc);
        assertEquals(SCOPE_B,section.getString("selected_scope"));assertFalse(section.getBoolean("selected_scope_included"));assertEquals(2,payload(doc).getJSONArray("revisions").length());assertEquals("new",payload(doc).getJSONArray("items").getJSONObject(0).getString("report_markdown"));assertEquals(1,section.getJSONArray("entries").length());
        assertArrayEquals(before,Files.readAllBytes(app.getDatabasePath(LocalDiagnosisStore.DATABASE).toPath()));try(LocalDiagnosisStore store=new LocalDiagnosisStore(app)){assertEquals(SCOPE_B,store.readSelected().payload.getString("scope"));}
        assertTrue(section(capture("diagnosis",SCOPE_B)).getBoolean("selected_scope_included"));
    }
    @Test public void missingSelectedUnitsNeverBecomeAbsentOrEmptyExports()throws Exception{
        for(ModuleBackupSelection.Choice c:Arrays.asList(choice("review","missing"),choice("ai_reports","ai_reports"),choice("reminders","2026-11-09"),choice("diagnosis",SCOPE_A)))rejects(()->ModuleBackupSelection.capture(app,c));assertFalse(app.getDatabasePath(LocalDiagnosisStore.DATABASE).exists());
    }
    @Test public void genuinelySavedEmptyCollectionRemainsPresentAndExportable()throws Exception{
        new LocalAiReportsStore(app).importComplete(AiDailyPresentationTest.collection(),1,LocalRemindersStore.Origin.EXPLICIT_OFFLINE_CHOICE,"");JSONObject doc=capture("ai_reports","ai_reports");assertEquals("present",section(doc).getString("status"));assertEquals(1,section(doc).getJSONArray("entries").length());assertEquals(0,payload(doc).getJSONArray("items").length());
    }
    @Test public void corruptedUnselectedModuleDoesNotBlockHealthySelectedModule()throws Exception{
        reviews("V字","healthy");Files.write(report().toPath(),"SYNTHETIC_CORRUPT".getBytes(StandardCharsets.UTF_8));byte[] original=Files.readAllBytes(report().toPath());JSONObject doc=capture("review","V字");assertEquals("healthy",payload(doc).getJSONArray("notes").getJSONObject(0).getString("body_md"));assertArrayEquals(original,Files.readAllBytes(report().toPath()));rejects(()->capture("ai_reports","ai_reports"));
    }
    @Test public void incompleteAtomicSidecarsAreNeverRecoveredOrRemoved()throws Exception{
        reports("original");byte[] original=Files.readAllBytes(report().toPath());for(String suffix:new String[]{".bak",".new"}){File side=new File(report().getPath()+suffix);Files.write(side.toPath(),new byte[]{1,2});rejects(()->capture("ai_reports","ai_reports"));assertArrayEquals(original,Files.readAllBytes(report().toPath()));assertTrue(side.exists());assertTrue(side.delete());}
        reminder("2026-11-09","day");File side=new File(owner(),"native-local-reminders-v1/2026-11-09.json.new");Files.write(side.toPath(),new byte[]{1});rejects(()->capture("reminders","2026-11-09"));assertTrue(side.exists());
    }
    @Test public void wrongNamesAndSymlinkPathsFailEnumerationWithoutDeletingAnything()throws Exception{
        reviews("V字","safe");File dir=new File(owner(),"native-content-review-v1"),file=dir.listFiles()[0],wrong=new File(dir,"wrong.json");assertTrue(file.renameTo(wrong));ModuleBackupSelection.Listing list=ModuleBackupSelection.list(app);assertTrue(list.choices.isEmpty());assertTrue(list.summary.contains("无法核对"));assertTrue(wrong.renameTo(file));
        File target=new File(owner(),"outside-synthetic");Files.write(target.toPath(),Files.readAllBytes(file.toPath()));File link=new File(dir,"link.json");Files.createSymbolicLink(link.toPath(),target.toPath());assertTrue(ModuleBackupSelection.list(app).choices.isEmpty());assertTrue(Files.isSymbolicLink(link.toPath()));
    }
    @Test public void selectedRevisionCorruptionNeverProducesTruncatedHistory()throws Exception{
        diagnoses();try(LocalDiagnosisStore store=new LocalDiagnosisStore(app)){store.getWritableDatabase().execSQL("UPDATE diagnosis_revisions SET sha256=? WHERE scope=? AND imported_at=1",new Object[]{SCOPE_B,SCOPE_A});}rejects(()->capture("diagnosis",SCOPE_A));assertNotNull(capture("diagnosis",SCOPE_B));
    }
    @Test public void unselectedBodyCorruptionIsNotParsedOrSilentlyReportedAsChecked()throws Exception{
        diagnoses();try(LocalDiagnosisStore store=new LocalDiagnosisStore(app)){store.getWritableDatabase().execSQL("UPDATE diagnosis_revisions SET payload='broken' WHERE scope=?",new Object[]{SCOPE_B});}
        JSONObject doc=capture("diagnosis",SCOPE_A);assertEquals("not_included_not_checked",doc.getJSONObject("coverage").getString("other_units"));assertEquals(2,payload(doc).getJSONArray("revisions").length());rejects(()->capture("diagnosis",SCOPE_B));
    }
    @Test public void missingDatabaseWithRecoverySidecarIsNeverInitialized()throws Exception{
        File db=app.getDatabasePath(LocalDiagnosisStore.DATABASE);db.getParentFile().mkdirs();File wal=new File(db.getPath()+"-wal");Files.write(wal.toPath(),new byte[]{1});rejects(()->capture("diagnosis",SCOPE_A));assertTrue(wal.exists());assertFalse(db.exists());assertTrue(ModuleBackupSelection.list(app).summary.contains("诊断清单无法核对"));
    }
    @Test public void corruptDatabaseVersionIsNotResetByEnumerationOrCapture()throws Exception{
        diagnoses();try(LocalDiagnosisStore store=new LocalDiagnosisStore(app)){store.getWritableDatabase().setVersion(999);}byte[] before=Files.readAllBytes(app.getDatabasePath(LocalDiagnosisStore.DATABASE).toPath());assertTrue(ModuleBackupSelection.list(app).summary.contains("诊断清单无法核对"));rejects(()->capture("diagnosis",SCOPE_A));assertArrayEquals(before,Files.readAllBytes(app.getDatabasePath(LocalDiagnosisStore.DATABASE).toPath()));
    }
    @Test public void selectedModuleStagingRetainsExactlyItsScopeAndArchiveIsReexportable()throws Exception{
        reports("whole text🐟\r\n  ");JSONObject document=capture("ai_reports","ai_reports");File cache=ModuleBackupExportActions.directory(app);String token=NativeBackupExportFile.stageModule(cache,document);byte[] bytes=NativeBackupExportFile.read(cache,token);JSONObject emitted=new JSONObject(new String(bytes,StandardCharsets.UTF_8));assertEquals(JsonUtil.sha256(document),JsonUtil.sha256(emitted));
        File archive=IndependentBackupActions.directory(app);String id=RecoveredModulesCatalogTest.saveArchive(archive,bytes);NativeBackupArchive retained=NativeBackupArchiveStore.read(archive,id);assertFalse(retained.statistics().hasCore());assertFalse(retained.summary().contains("实体 0"));assertEquals(1,RecoveredModulesCatalog.read(archive,id).groups.size());assertArrayEquals(bytes,NativeBackupArchiveStore.readOriginal(archive,id));
    }
    @Test public void sourceMutationAfterStagingDoesNotSubstituteNewLiveData()throws Exception{
        reports("original");String token=NativeBackupExportFile.stageModule(ModuleBackupExportActions.directory(app),capture("ai_reports","ai_reports"));reports("changed later");JSONObject frozen=new JSONObject(new String(NativeBackupExportFile.read(ModuleBackupExportActions.directory(app),token),StandardCharsets.UTF_8));assertEquals("original",payload(frozen).getJSONArray("items").getJSONObject(0).getString("content"));
    }
    @Test public void interruptedCaptureAndUnknownModuleCannotReturnPartialOutput()throws Exception{
        reports("safe");Thread.currentThread().interrupt();try{rejects(()->capture("ai_reports","ai_reports"));}finally{Thread.interrupted();}rejects(()->capture("unknown","identity"));rejects(()->capture("ai_reports","wrong"));
    }
    @Test public void credentialKeysCannotEscapeTheSelectedModuleWriter()throws Exception{
        reports("safe");JSONObject doc=capture("ai_reports","ai_reports");section(doc).getJSONArray("entries").getJSONObject(0).getJSONObject("provenance").put("access_token","SYNTHETIC_NEVER_EXPORTED");File cache=ModuleBackupExportActions.directory(app);try{NativeBackupExportFile.stageModule(cache,doc);fail();}catch(NativeBackupExportFile.Credentials expected){}assertEquals(0,cache.listFiles().length);
    }
}
