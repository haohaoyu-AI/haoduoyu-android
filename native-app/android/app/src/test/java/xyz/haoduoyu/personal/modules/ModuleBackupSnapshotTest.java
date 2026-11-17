package xyz.haoduoyu.personal.modules;

import android.content.Context;
import android.database.sqlite.SQLiteDatabase;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.*;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.SQLiteMode;
import xyz.haoduoyu.personal.offline.*;
import static org.junit.Assert.*;
import static xyz.haoduoyu.personal.modules.DiagnosisReaderTest.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=28, manifest=Config.NONE, application=ContentReviewLocalStoreTest.SyntheticApplication.class)
@SQLiteMode(SQLiteMode.Mode.NATIVE)
public final class ModuleBackupSnapshotTest {
    private Context context;
    @Before public void open() { context=RuntimeEnvironment.getApplication(); context.deleteDatabase(LocalDiagnosisStore.DATABASE); }
    private File root() { return context.getNoBackupFilesDir(); }
    private File report() { return new File(root(),"native-local-ai-reports-v1.json"); }
    private JSONObject capture() throws Exception { return ModuleBackupSnapshot.capture(context); }
    private static JSONObject state() throws Exception {
        return new JSONObject().put("schema",1).put("account_id","").put("scope_id","")
                .put("entities",new JSONObject()).put("drafts",new JSONObject().put("composer","本机原草稿"))
                .put("conflicts",new JSONArray()).put("operations",new JSONArray())
                .put("ui",new JSONObject()).put("manifest",new JSONObject()).put("status",new JSONObject());
    }
    private void reports(String body) throws Exception {
        new LocalAiReportsStore(context).importComplete(AiDailyPresentationTest.collection(
                AiDailyPresentationTest.row("one","GPT",body,"2026-11-09T01:00:00Z")),12,LocalRemindersStore.Origin.VERIFIED_ONLINE,"synthetic-scope");
    }
    private void reminder(String day, String body) throws Exception {
        new LocalRemindersStore(context).importCompleteDay(day,ModuleData.complete(ReminderPresentationTest.day(day,body)),13,
                LocalRemindersStore.Origin.EXPLICIT_OFFLINE_CHOICE,"old-scope");
    }
    private void review(String account) throws Exception {
        JSONObject payload = new JSONObject().put("account",account).put("read_revision",2);
        for(String key:ContentReviewLocalStore.KEYS) payload.put(key,new JSONArray());
        payload.getJSONArray("notes").put(new JSONObject().put("id",id(8)).put("account",account).put("content_hash",SCOPE_A)
                .put("content","复盘原文😀\r\n尾部  ").put("unknown_original",new JSONObject().put("future","keep")));
        new ContentReviewLocalStore(context).save(account,ModuleData.complete(payload),14,"user_import");
    }
    private void diagnosis() throws Exception {
        try(LocalDiagnosisStore store=new LocalDiagnosisStore(context)) {
            store.importVerified(SCOPE_A,data(row(1,"诊断旧修订")),20);
            store.importVerified(SCOPE_A,data(row(1,"诊断新修订")),21);
            store.importVerified(SCOPE_B,data(row(2,"第二来源")),22);
        }
    }
    private interface Checked { void run() throws Exception; }
    private static void rejects(Checked action) throws Exception {
        try { action.run(); fail("Expected whole backup to fail"); } catch(Exception expected) { assertFalse(expected.getMessage()==null); }
    }
    @Test public void absentModulesNeverInitializeFilesDatabaseOrAdoptRemoteCache() throws Exception {
        new ModuleCache(context).write("remote","ai-reports-all",AiDailyPresentationTest.collection(),1);
        JSONObject result=capture();
        for(String key:new String[]{"review","ai_reports","reminders","diagnosis"}) {
            assertEquals("absent",result.getJSONObject(key).getString("status"));
            assertEquals(0,result.getJSONObject(key).getJSONArray("entries").length());
        }
        assertFalse(report().exists()); assertFalse(context.getDatabasePath(LocalDiagnosisStore.DATABASE).exists());
        assertFalse(new File(root(),"native-content-review-v1").exists());assertFalse(new File(root(),"native-local-reminders-v1").exists());
    }
    @Test public void exportsEveryAccountDaySourceAndHistoricalRevisionWithoutChangingSources() throws Exception {
        review("V字");review("界面之外第三账号");reports("报告原文\r\n😀  ");reminder("2025-01-01","旧提醒");reminder("2026-11-09","新提醒");diagnosis();
        Map<String,byte[]> before=files(root()); byte[] database=Files.readAllBytes(context.getDatabasePath(LocalDiagnosisStore.DATABASE).toPath());
        JSONObject result=capture();
        assertEquals(2,result.getJSONObject("review").getJSONArray("entries").length());
        assertEquals(2,result.getJSONObject("reminders").getJSONArray("entries").length());
        assertEquals("2025-01-01",result.getJSONObject("reminders").getJSONArray("entries").getJSONObject(0).getString("identity"));
        assertEquals("报告原文\r\n😀  ",result.getJSONObject("ai_reports").getJSONArray("entries").getJSONObject(0).getJSONObject("data").getJSONArray("items").getJSONObject(0).getString("content"));
        JSONObject diagnostic=result.getJSONObject("diagnosis"); assertEquals(SCOPE_B,diagnostic.getString("selected_scope"));
        JSONArray entries=diagnostic.getJSONArray("entries"); assertEquals(2,entries.length());
        assertEquals(2,entries.getJSONObject(0).getJSONObject("data").getJSONArray("revisions").length());
        assertEquals("诊断新修订",entries.getJSONObject(0).getJSONObject("data").getJSONArray("items").getJSONObject(0).getString("report_markdown"));
        assertEquals(before.keySet(),files(root()).keySet());for(String key:before.keySet())assertArrayEquals(before.get(key),files(root()).get(key));
        assertArrayEquals(database,Files.readAllBytes(context.getDatabasePath(LocalDiagnosisStore.DATABASE).toPath()));
    }
    @Test public void completeEmptyCollectionsAreDifferentFromAbsent() throws Exception {
        new LocalAiReportsStore(context).importComplete(AiDailyPresentationTest.collection(),1,LocalRemindersStore.Origin.EXPLICIT_OFFLINE_CHOICE,"");
        try(LocalDiagnosisStore store=new LocalDiagnosisStore(context)){store.importVerified(SCOPE_A,data(),1);}
        JSONObject result=capture();assertEquals("present",result.getJSONObject("ai_reports").getString("status"));
        assertEquals(1,result.getJSONObject("diagnosis").getJSONArray("entries").length());
        assertEquals(0,result.getJSONObject("ai_reports").getJSONArray("entries").getJSONObject(0).getJSONObject("data").getJSONArray("items").length());
    }
    @Test public void corruptedModuleNeverBecomesMissingAndCoreFallbackStillWorks() throws Exception {
        reports("原报告");Files.write(report().toPath(),"broken".getBytes(StandardCharsets.UTF_8));byte[] before=Files.readAllBytes(report().toPath());
        rejects(()->capture());assertArrayEquals(before,Files.readAllBytes(report().toPath()));
        File directory=new File(context.getCacheDir(),"test-core-fallback");String token=NativeBackupExportFile.stage(directory,state(),"2026-11-09T00:00:00Z");
        JSONObject backup=new JSONObject(new String(NativeBackupExportFile.read(directory,token),StandardCharsets.UTF_8));assertFalse(backup.has("independent_modules"));
    }
    @Test public void unfinishedAtomicFilesNeverGetRecoveredReplacedOrDeletedByBackup() throws Exception {
        reports("base");byte[] original=Files.readAllBytes(report().toPath());
        for(String suffix:new String[]{".bak",".new"}) {
            File side=new File(report().getPath()+suffix);byte[] sideBytes="unfinished must remain".getBytes(StandardCharsets.UTF_8);Files.write(side.toPath(),sideBytes);
            rejects(()->capture());assertArrayEquals(original,Files.readAllBytes(report().toPath()));assertArrayEquals(sideBytes,Files.readAllBytes(side.toPath()));assertTrue(side.delete());
        }
        review("V字");File dir=new File(root(),"native-content-review-v1");File unknown=new File(dir,"unfinished.json.new");Files.write(unknown.toPath(),new byte[]{1});
        rejects(()->capture());assertTrue(unknown.exists());
    }
    @Test public void unknownPathsSymlinksAndMismatchedReviewNamesAreNotSkipped() throws Exception {
        review("V字");File dir=new File(root(),"native-content-review-v1"),saved=dir.listFiles()[0],wrong=new File(dir,"wrong.json");
        assertTrue(saved.renameTo(wrong));rejects(()->capture());assertTrue(wrong.renameTo(saved));
        File outside=new File(root(),"outside.json");Files.write(outside.toPath(),Files.readAllBytes(saved.toPath()));File link=new File(dir,"link.json");Files.createSymbolicLink(link.toPath(),outside.toPath());
        rejects(()->capture());assertTrue(Files.isSymbolicLink(link.toPath()));assertTrue(outside.exists());
    }
    @Test public void invalidReminderFileStopsWholeSnapshotWithoutDroppingIt() throws Exception {
        reminder("2026-11-09","good");File dir=new File(root(),"native-local-reminders-v1"),bad=new File(dir,"not-a-date.json");Files.write(bad.toPath(),new byte[]{1});
        rejects(()->capture());assertTrue(bad.exists());
    }
    @Test public void corruptHistoricalRevisionAndDanglingScopeAreNeverSilentlyOmitted() throws Exception {
        diagnosis();try(LocalDiagnosisStore store=new LocalDiagnosisStore(context)) {
            SQLiteDatabase db=store.getWritableDatabase();db.execSQL("UPDATE diagnosis_revisions SET sha256=? WHERE scope=? AND imported_at=20",new Object[]{SCOPE_B,SCOPE_A});
            rejects(()->capture());assertEquals("诊断新修订",store.selectSource(SCOPE_A).payload.getJSONArray("items").getJSONObject(0).getString("report_markdown"));
        }
    }
    @Test public void orphanRevisionsAndInvalidSelectionsFailClosed() throws Exception {
        diagnosis();try(LocalDiagnosisStore store=new LocalDiagnosisStore(context)) {
            SQLiteDatabase db=store.getWritableDatabase();db.execSQL("UPDATE diagnosis_revisions SET scope=? WHERE scope=?",new Object[]{"cccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccc",SCOPE_B});
            rejects(()->capture());
        }
    }
    @Test public void unsupportedEmptyAndPhysicallyCorruptDatabaseAreNotReinitialized() throws Exception {
        File db=context.getDatabasePath(LocalDiagnosisStore.DATABASE);assertTrue(db.getParentFile().isDirectory()||db.getParentFile().mkdirs());
        for(byte[] broken:new byte[][]{new byte[0],new byte[500]}){Files.write(db.toPath(),broken);rejects(()->capture());assertArrayEquals(broken,Files.readAllBytes(db.toPath()));}
        assertTrue(db.delete());diagnosis();try(LocalDiagnosisStore store=new LocalDiagnosisStore(context)){store.getWritableDatabase().setVersion(999);}
        byte[] before=Files.readAllBytes(db.toPath());rejects(()->capture());assertArrayEquals(before,Files.readAllBytes(db.toPath()));
    }
    @Test public void missingDatabaseWithOrphanWalDoesNotBecomeEmpty() throws Exception {
        File db=context.getDatabasePath(LocalDiagnosisStore.DATABASE);assertTrue(db.getParentFile().isDirectory()||db.getParentFile().mkdirs());File wal=new File(db.getPath()+"-wal");Files.write(wal.toPath(),new byte[]{1,2});
        rejects(()->capture());assertFalse(db.exists());assertArrayEquals(new byte[]{1,2},Files.readAllBytes(wal.toPath()));
    }
    @Test public void joinedBackupCanBeRetainedReopenedInspectedAndReexportedByteForByte() throws Exception {
        review("第三账号");reports("报告完整原文");reminder("2025-01-01","提醒完整原文");diagnosis();
        JSONObject modules=capture(),core=state();String before=core.toString();File cache=new File(context.getCacheDir(),"combined");
        String token=NativeBackupExportFile.stage(cache,core,"2026-11-09T00:00:00Z",modules);byte[] bytes=NativeBackupExportFile.read(cache,token);
        NativeBackupInspection inspection=NativeBackupInspection.inspect(bytes);assertTrue(inspection.summary().contains("独立模块 v1"));
        List<String> bodies=new ArrayList<>();for(NativeBackupInspection.Entry entry:inspection.entries())bodies.add(entry.body());
        for(String body:new String[]{"报告完整原文","提醒完整原文","诊断旧修订","诊断新修订","第二来源"})assertTrue(body,bodies.contains(body));
        assertEquals(before,core.toString());File prepared=new File(context.getCacheDir(),NativeBackupArchiveStore.PREPARATION_DIRECTORY_NAME),saved=new File(root(),NativeBackupArchiveStore.DIRECTORY_NAME);
        try(NativeBackupArchiveStore.Prepared p=NativeBackupArchiveStore.prepare(prepared,NativeBackupArchiveStore.newActionId(),new ByteArrayInputStream(bytes))) {
            NativeBackupArchive archive=NativeBackupArchiveStore.save(saved,NativeBackupArchiveStore.newActionId(),p);
            ByteArrayOutputStream exported=new ByteArrayOutputStream();NativeBackupArchiveStore.exportOriginal(saved,archive.id(),exported);assertArrayEquals(bytes,exported.toByteArray());
            assertEquals(inspection.sha256(),NativeBackupInspection.inspect(NativeBackupArchiveStore.readOriginal(saved,archive.id())).sha256());
        }
    }
    @Test public void newModuleCredentialFieldsFailBeforeOfferingFileAndProseIsNotFiltered() throws Exception {
        reports("普通正文讨论 password 和 Cookie");JSONObject modules=capture();
        modules.getJSONObject("ai_reports").getJSONArray("entries").getJSONObject(0).getJSONObject("data").put("access_token","synthetic-never-export");
        File cache=new File(context.getCacheDir(),"credential-reject");
        try{NativeBackupExportFile.stage(cache,state(),"2026-11-09T00:00:00Z",modules);fail();}catch(NativeBackupExportFile.Credentials expected){}
        assertEquals(0,cache.list().length);
    }
    @Test public void snapshotBudgetAndCancellationNeverReturnPartialData() throws Exception {
        ModuleBackupSnapshot.Budget budget=new ModuleBackupSnapshot.Budget();char[] body=new char[1024*1024];Arrays.fill(body,'x');JSONObject row=new JSONObject().put("content",new String(body));
        for(int i=0;i<39;i++)budget.add(row);rejects(()->budget.add(row));
        try{Thread.currentThread().interrupt();rejects(()->capture());}finally{Thread.interrupted();}
    }
    @Test public void inspectorRejectsUnknownVersionAndDistinguishesOldCoreFromAbsentModules() throws Exception {
        File cache=new File(context.getCacheDir(),"inspect");String time="2026-11-09T00:00:00Z";
        String old=NativeBackupExportFile.stage(cache,state(),time);assertTrue(NativeBackupInspection.inspect(NativeBackupExportFile.read(cache,old)).summary().contains("未包含"));
        JSONObject modules=capture();String joined=NativeBackupExportFile.stage(cache,state(),time,modules);assertTrue(NativeBackupInspection.inspect(NativeBackupExportFile.read(cache,joined)).summary().contains("冻结时没有"));
        modules.put("version",2);String future=NativeBackupExportFile.stage(cache,state(),time,modules);rejects(()->NativeBackupInspection.inspect(NativeBackupExportFile.read(cache,future)));
    }
    @Test public void realReviewContractMarkdownFieldsRemainInspectable() throws Exception {
        ModuleData golden=ContentReviewLocalStoreTest.dataset();new ContentReviewLocalStore(context).save("V字",golden,1,"user_import");
        File cache=new File(context.getCacheDir(),"golden-review");String token=NativeBackupExportFile.stage(cache,state(),"2026-11-09T00:00:00Z",capture());
        List<String> bodies=new ArrayList<>();for(NativeBackupInspection.Entry entry:NativeBackupInspection.inspect(NativeBackupExportFile.read(cache,token)).entries())bodies.add(entry.body());
        for(String[] pair:new String[][]{{"reports","summary_md"},{"playbooks","content_md"},{"playbooks","changelog_md"},{"notes","body_md"}}) {
            JSONArray rows=golden.payload.getJSONArray(pair[0]);assertTrue(rows.length()>0);
            for(int i=0;i<rows.length();i++) if(rows.getJSONObject(i).opt(pair[1]) instanceof String)
                assertTrue(pair[0]+"."+pair[1],bodies.contains(rows.getJSONObject(i).getString(pair[1])));
        }
    }
    @Test public void activeWalDatabaseKeepsCommittedCurrentAndHistoricalRowsAndSelection() throws Exception {
        try(LocalDiagnosisStore store=new LocalDiagnosisStore(context)) {
            assertTrue(store.getWritableDatabase().enableWriteAheadLogging());
            store.importVerified(SCOPE_A,data(row(1,"WAL旧版")),1);store.importVerified(SCOPE_A,data(row(1,"WAL新版")),2);
            String before=store.readSelected().payload.toString();JSONObject snapshot=capture().getJSONObject("diagnosis");
            assertEquals(2,snapshot.getJSONArray("entries").getJSONObject(0).getJSONObject("data").getJSONArray("revisions").length());
            assertEquals(before,store.readSelected().payload.toString());
        }
    }
    @Test public void invalidSelectionAndOrphanRevisionIdAreRejected() throws Exception {
        diagnosis();try(LocalDiagnosisStore store=new LocalDiagnosisStore(context)) {
            SQLiteDatabase db=store.getWritableDatabase();db.execSQL("UPDATE diagnosis_selection SET scope=?",new Object[]{"unknown"});rejects(()->capture());
            db.execSQL("UPDATE diagnosis_selection SET scope=?",new Object[]{SCOPE_B});
            JSONObject orphan=row(9,"孤儿修订必须保留并报告");db.execSQL("INSERT INTO diagnosis_revisions(scope,run_id,sha256,payload,imported_at) VALUES(?,?,?,?,?)",new Object[]{SCOPE_B,id(9),JsonUtil.sha256(orphan),orphan.toString(),9});
            rejects(()->capture());
        }
    }
    @Test public void moduleTextCanBePreservedReopenedWithoutAdoptingIdentityOrData() throws Exception {
        reports("整段模块原文😀  ");File cache=new File(context.getCacheDir(),"module-text");String token=NativeBackupExportFile.stage(cache,state(),"2026-11-09T00:00:00Z",capture());
        NativeBackupInspection inspection=NativeBackupInspection.inspect(NativeBackupExportFile.read(cache,token));int index=-1;
        for(int i=0;i<inspection.entries().size();i++)if("模块正文".equals(inspection.entries().get(i).kind())){index=i;break;}
        assertTrue(index>=0);String action=NativeRecoveredTextStore.newActionId();File copies=new File(root(),"recovered-native-texts");
        NativeRecoveredText saved=NativeRecoveredTextStore.save(copies,action,inspection,index);
        assertEquals(NativeRecoveredText.Kind.MODULE,saved.kind());assertEquals("整段模块原文😀  ",saved.body());assertTrue(saved.label().startsWith("模块正文"));
        NativeRecoveredText read=NativeRecoveredTextStore.read(copies,action);assertEquals(saved.body(),read.body());assertEquals(saved.kind(),read.kind());
        assertFalse(read.label().contains("synthetic-scope"));assertEquals("整段模块原文😀  ",new LocalAiReportsStore(context).read().data.payload.getJSONArray("items").getJSONObject(0).getString("content"));
    }
    @Test public void fractionalDatabaseMetadataAndUnexpectedColumnsFailWithoutCoercion() throws Exception {
        diagnosis();try(LocalDiagnosisStore store=new LocalDiagnosisStore(context)) {
            SQLiteDatabase db=store.getWritableDatabase();db.execSQL("UPDATE diagnosis_sources SET imported_at=1.5 WHERE scope=?",new Object[]{SCOPE_A});rejects(()->capture());
            db.execSQL("UPDATE diagnosis_sources SET imported_at=20 WHERE scope=?",new Object[]{SCOPE_A});
            db.execSQL("UPDATE diagnosis_sources SET imported_count=4294967297 WHERE scope=?",new Object[]{SCOPE_A});
            rejects(()->capture());
            try(android.database.Cursor row=db.rawQuery("SELECT imported_count FROM diagnosis_sources WHERE scope=?",new String[]{SCOPE_A})){assertTrue(row.moveToFirst());assertEquals(4294967297L,row.getLong(0));}
            db.execSQL("UPDATE diagnosis_sources SET imported_count=1 WHERE scope=?",new Object[]{SCOPE_A});
            db.execSQL("ALTER TABLE diagnosis_sources ADD COLUMN future_data TEXT");rejects(()->capture());
        }
    }
    @Test public void competingWalWriterCannotSplitCurrentRowsFromTheirRevisions() throws Exception {
        try(LocalDiagnosisStore store=new LocalDiagnosisStore(context)) {
            assertTrue(store.getWritableDatabase().enableWriteAheadLogging());store.importVerified(SCOPE_A,data(row(1,"initial")),1);
            java.util.concurrent.CountDownLatch started=new java.util.concurrent.CountDownLatch(1);
            java.util.concurrent.ExecutorService worker=java.util.concurrent.Executors.newSingleThreadExecutor();
            try {
                java.util.concurrent.Future<?> writes=worker.submit(()->{
                    try(LocalDiagnosisStore other=new LocalDiagnosisStore(context)){started.countDown();for(int i=0;i<12;i++)other.importVerified(SCOPE_A,data(row(1,"revision-"+i)),10+i);}
                    catch(Exception failure){throw new RuntimeException(failure);}
                });assertTrue(started.await(5,java.util.concurrent.TimeUnit.SECONDS));
                for(int i=0;i<8;i++) {
                    JSONObject copy=capture().getJSONObject("diagnosis").getJSONArray("entries").getJSONObject(0).getJSONObject("data");
                    String current=JsonUtil.sha256(copy.getJSONArray("items").getJSONObject(0));boolean found=false;
                    JSONArray revisions=copy.getJSONArray("revisions");for(int j=0;j<revisions.length();j++)found|=current.equals(revisions.getJSONObject(j).getString("sha256"));assertTrue(found);
                }
                writes.get(15,java.util.concurrent.TimeUnit.SECONDS);assertEquals("revision-11",store.readSelected().payload.getJSONArray("items").getJSONObject(0).getString("report_markdown"));
            } finally { worker.shutdownNow(); }
        }
    }
    private static Map<String,byte[]> files(File directory)throws Exception {
        Map<String,byte[]> result=new TreeMap<>();File[] list=directory.listFiles();if(list!=null)for(File file:list) {
            if(file.isDirectory())for(Map.Entry<String,byte[]> child:files(file).entrySet())result.put(file.getName()+"/"+child.getKey(),child.getValue());
            else result.put(file.getName(),Files.readAllBytes(file.toPath()));
        }return result;
    }
}
