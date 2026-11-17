package xyz.haoduoyu.personal.modules;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.ContentProvider;
import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.database.Cursor;
import android.net.Uri;
import android.os.Bundle;
import android.os.CancellationSignal;
import android.os.Looper;
import android.os.ParcelFileDescriptor;
import android.view.View;
import android.view.ViewGroup;
import android.webkit.WebView;
import android.widget.Button;
import android.widget.TextView;
import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import org.json.JSONObject;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.Shadows;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.android.controller.ContentProviderController;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.LooperMode;
import org.robolectric.annotation.SQLiteMode;
import org.robolectric.shadows.ShadowActivity;
import org.robolectric.shadows.ShadowAlertDialog;
import xyz.haoduoyu.personal.offline.JsonUtil;
import xyz.haoduoyu.personal.offline.LocalRepository;
import xyz.haoduoyu.personal.offline.NativeBackupArchive;
import xyz.haoduoyu.personal.offline.NativeBackupArchiveStore;
import xyz.haoduoyu.personal.offline.NativeBackupInspection;
import xyz.haoduoyu.personal.offline.SqliteStateStore;
import static org.junit.Assert.*;

/** Only synthetic SAF files, isolated app-private storage and an actual SQLite sentinel.
 * No production credentials, devices, accounts, browser, transport or OfflineRuntime. */
@RunWith(RobolectricTestRunner.class) @Config(sdk=28) @LooperMode(LooperMode.Mode.PAUSED) @SQLiteMode(SQLiteMode.Mode.NATIVE)
public final class IndependentBackupsActivityTest {
    private ActivityController<IndependentBackupsActivity> controller;
    private IndependentBackupsActivity activity;
    private ContentProviderController<SyntheticProvider> provider;
    private IndependentBackupsActivity.Source previousSource;
    private IndependentBackupActions.Storage previousStorage;
    private IndependentBackupActions.Destination previousDestination;
    private final CountDownLatch release=new CountDownLatch(1);
    private Context app;
    private static final Uri SOURCE=Uri.parse("content://synthetic-independent/source"),DESTINATION=Uri.parse("content://synthetic-independent/export");
    @Before public void before()throws Exception{
        app=RuntimeEnvironment.getApplication();previousSource=IndependentBackupsActivity.source;previousStorage=IndependentBackupActions.storage;previousDestination=IndependentBackupActions.destination;
        IndependentBackupActions.worker.submit(()->{}).get(10,TimeUnit.SECONDS);IndependentBackupActions.save=null;IndependentBackupActions.prefs(app).edit().clear().commit();remove(permanent());remove(temporary());
        SyntheticProvider.source=File.createTempFile("synthetic-source-",".json",app.getCacheDir());SyntheticProvider.target=File.createTempFile("synthetic-target-",".json",app.getCacheDir());SyntheticProvider.reads.set(0);SyntheticProvider.writes.set(0);SyntheticProvider.denyRead=false;SyntheticProvider.denyWrite=false;writeSource(fixture("合成正文🐟"));
        provider=Robolectric.buildContentProvider(SyntheticProvider.class).create("synthetic-independent");
    }
    @After public void after()throws Exception{
        release.countDown();if(controller!=null){ExecutorService executor=field("reader",ExecutorService.class);controller.pause().stop().destroy();executor.awaitTermination(15,TimeUnit.SECONDS);}
        IndependentBackupActions.worker.submit(()->{}).get(15,TimeUnit.SECONDS);IndependentBackupsActivity.source=previousSource;IndependentBackupActions.storage=previousStorage;IndependentBackupActions.destination=previousDestination;IndependentBackupActions.save=null;provider.shutdown();idle();
    }
    public static final class SyntheticProvider extends ContentProvider {
        static File source,target;static final AtomicInteger reads=new AtomicInteger(),writes=new AtomicInteger();static boolean denyRead,denyWrite;
        @Override public boolean onCreate(){return true;}
        @Override public ParcelFileDescriptor openFile(Uri uri,String mode)throws FileNotFoundException{
            if("/source".equals(uri.getPath())){assertEquals("r",mode);reads.incrementAndGet();if(denyRead)throw new FileNotFoundException("PRIVATE_PERMISSION");return ParcelFileDescriptor.open(source,ParcelFileDescriptor.MODE_READ_ONLY);}
            assertEquals("/export",uri.getPath());assertEquals("wt",mode);writes.incrementAndGet();if(denyWrite)throw new FileNotFoundException("PRIVATE_DESTINATION");return ParcelFileDescriptor.open(target,ParcelFileDescriptor.MODE_WRITE_ONLY|ParcelFileDescriptor.MODE_TRUNCATE|ParcelFileDescriptor.MODE_CREATE);
        }
        @Override public String getType(Uri uri){return "application/json";}
        @Override public Cursor query(Uri uri,String[] columns,String selection,String[] args,String order){return null;}
        @Override public Uri insert(Uri uri,ContentValues values){throw new AssertionError("No provider insert");}
        @Override public int update(Uri uri,ContentValues values,String selection,String[] args){throw new AssertionError("No provider update");}
        @Override public int delete(Uri uri,String selection,String[] args){throw new AssertionError("No provider delete");}
    }
    private static byte[] fixture(String body)throws Exception{
        JSONObject state=new JSONObject().put("schema",1).put("account_id","PRIVATE_SOURCE_ACCOUNT").put("scope_id","PRIVATE_SOURCE_SCOPE")
            .put("entities",new JSONObject()).put("drafts",new JSONObject().put("synthetic",body)).put("conflicts",new org.json.JSONArray()).put("operations",new org.json.JSONArray())
            .put("ui",new JSONObject()).put("manifest",new JSONObject()).put("status",new JSONObject()).put("workspace",new JSONObject().put("upload_consented",true).put("mode","private").put("origin","https://synthetic.invalid").put("account_id","PRIVATE_SOURCE_ACCOUNT").put("scope_id","PRIVATE_SOURCE_SCOPE"))
            .put("future_extension",new JSONObject().put("queue",new org.json.JSONArray().put(new JSONObject().put("status","queued").put("wire","SYNTHETIC_UNKNOWN_WIRE"))));
        return (" {\n\"format\":\"haoduoyu-native-backup\",\"version\":1,\"exported_at\":\"2020-01-02T03:04:05Z\",\"unknown_number\":900719925474099312345,\"state\":"+state+"}\n").getBytes(StandardCharsets.UTF_8);
    }
    private File permanent()throws IOException{return IndependentBackupActions.directory(app);}
    private File temporary()throws IOException{return IndependentBackupActions.temporary(app);}
    private static void remove(File file)throws IOException{if(!file.exists())return;if(file.isDirectory())for(File child:file.listFiles())remove(child);if(!file.delete())throw new IOException("synthetic cleanup");}
    private void writeSource(byte[] value)throws IOException{Files.write(SyntheticProvider.source.toPath(),value);}
    private void launch()throws Exception{controller=Robolectric.buildActivity(IndependentBackupsActivity.class).setup();activity=controller.get();ready();}
    private void ready()throws Exception{await(()->button("刷新整份副本列表").isEnabled());}
    private ShadowActivity.IntentForResult pick(String button){click(button);ShadowActivity.IntentForResult result=Shadows.shadowOf(activity).getNextStartedActivityForResult();assertNotNull(result);return result;}
    private void deliver(ShadowActivity.IntentForResult request,Uri uri){activity.onActivityResult(request.requestCode,Activity.RESULT_OK,new Intent().setData(uri));idle();}
    private void prepare()throws Exception{ShadowActivity.IntentForResult request=pick("选择本机备份文件");assertEquals(Intent.ACTION_OPEN_DOCUMENT,request.intent.getAction());assertFalse(request.intent.getBooleanExtra(Intent.EXTRA_ALLOW_MULTIPLE,true));deliver(request,SOURCE);ready();}
    private String savePrepared()throws Exception{click("保留整份独立副本");positive();await(()->IndependentBackupActions.save!=null&&IndependentBackupActions.save.done);idle();assertTrue(all(),IndependentBackupActions.save.verified);return IndependentBackupActions.save.archiveId;}
    private String saveSource(byte[] value)throws Exception{writeSource(value);prepare();return savePrepared();}
    private void refresh()throws Exception{click("刷新整份副本列表");ready();}
    private void selectArchive(int index)throws Exception{click("打开已保留整份副本");selectDialog(index);ready();}
    private void selectBody(int index){click("选择受支持正文");selectDialog(index);}
    private void selectDialog(int index){AlertDialog dialog=ShadowAlertDialog.getLatestAlertDialog();assertNotNull(dialog);dialog.getListView().performItemClick(null,index,index);idle();}
    private void positive(){AlertDialog dialog=ShadowAlertDialog.getLatestAlertDialog();assertNotNull(dialog);dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick();idle();}
    private Bundle rotate()throws Exception{Bundle state=new Bundle();controller.pause().saveInstanceState(state).stop().destroy();controller=Robolectric.buildActivity(IndependentBackupsActivity.class).create(state).start().restoreInstanceState(state).resume().visible();activity=controller.get();if(!IndependentBackupActions.pending(app,state.getString("independent_import",""),"import")&&!IndependentBackupActions.pending(app,state.getString("independent_export",""),"export"))ready();return state;}
    private void exportSelected()throws Exception{ShadowActivity.IntentForResult request=pick("导出整份原始文件");assertEquals(Intent.ACTION_CREATE_DOCUMENT,request.intent.getAction());deliver(request,DESTINATION);IndependentBackupActions.worker.submit(()->{}).get(15,TimeUnit.SECONDS);idle();}
    @Test public void openingOnlyReadsPrivateListsAndDoesNotCreateRepositoryOrNetworkUi()throws Exception{
        launch();assertEquals(0,SyntheticProvider.reads.get());assertEquals(0,SyntheticProvider.writes.get());assertFalse(permanent().exists());assertFalse(temporary().exists());assertFalse(app.getDatabasePath("haoduoyu-offline.db").exists());assertNull(first(activity.getWindow().getDecorView(),WebView.class));assertNull(Shadows.shadowOf(activity).getNextStartedActivity());assertTrue(all().contains("不等于完整 App 备份"));assertTrue(all().contains("不继承授权"));assertFalse(button("保留整份独立副本").isEnabled());
    }
    @Test public void selectedModuleArchiveNeverPretendsCoreWasEmptyAndReexportsExactBytes()throws Exception{
        JSONObject section=RecoveredModulesCatalogTest.fullModules().getJSONObject("ai_reports");
        byte[] original=SelectedModuleBackup.document("ai_reports","ai_reports",section,"2026-11-09T00:00:00Z").toString().getBytes(StandardCharsets.UTF_8);
        launch();writeSource(original);prepare();assertTrue(all().contains("核心记录未包含"));assertFalse(all().contains("实体 0"));
        String id=savePrepared();refresh();selectArchive(0);assertTrue(button("按模块浏览已保留资料").isEnabled());assertFalse(button("选择受支持正文").isEnabled());
        assertFalse(NativeBackupArchiveStore.read(permanent(),id).statistics().hasCore());exportSelected();assertArrayEquals(original,Files.readAllBytes(SyntheticProvider.target.toPath()));assertFalse(app.getDatabasePath("haoduoyu-offline.db").exists());
    }
    @Test public void moduleBrowserRequiresRetainedSelectionAndReceivesOnlyItsId()throws Exception{
        launch();assertFalse(button("按模块浏览已保留资料").isEnabled());prepare();assertFalse(button("按模块浏览已保留资料").isEnabled());
        String id=savePrepared();refresh();selectArchive(0);assertTrue(button("按模块浏览已保留资料").isEnabled());
        byte[] original=NativeBackupArchiveStore.readOriginal(permanent(),id);click("按模块浏览已保留资料");
        Intent intent=Shadows.shadowOf(activity).getNextStartedActivity();assertNotNull(intent);
        assertEquals(RecoveredModulesActivity.class.getName(),intent.getComponent().getClassName());
        assertEquals(id,intent.getStringExtra(RecoveredModulesActivity.EXTRA_ARCHIVE));assertEquals(1,intent.getExtras().size());
        assertArrayEquals(original,NativeBackupArchiveStore.readOriginal(permanent(),id));assertEquals(0,SyntheticProvider.writes.get());
    }
    @Test public void prepareNeedsExplicitConfirmationAndCancellationNeverChangesOriginal()throws Exception{
        byte[] original=Files.readAllBytes(SyntheticProvider.source.toPath());launch();prepare();assertEquals(1,SyntheticProvider.reads.get());assertTrue(NativeBackupArchiveStore.list(permanent()).entries().isEmpty());assertEquals(1,NativeBackupArchiveStore.listPrepared(temporary()).entries().size());assertTrue(all().contains("2020-01-02T03:04:05Z"));assertFalse(all().contains("PRIVATE_SOURCE_ACCOUNT"));assertFalse(all().contains("SYNTHETIC_UNKNOWN_WIRE"));click("保留整份独立副本");ShadowAlertDialog.getLatestAlertDialog().getButton(AlertDialog.BUTTON_NEGATIVE).performClick();assertTrue(NativeBackupArchiveStore.list(permanent()).entries().isEmpty());click("取消临时检查");readerDone();assertTrue(NativeBackupArchiveStore.listPrepared(temporary()).entries().isEmpty());assertArrayEquals(original,Files.readAllBytes(SyntheticProvider.source.toPath()));
    }
    @Test public void fullSafKeepReopenExportRoundTripLeavesActualSqliteSentinelIdentical()throws Exception{
        SqliteStateStore database=new SqliteStateStore(app);LocalRepository repository=new LocalRepository(database);
        repository.create("note_entry","life","2026-11-08",new JSONObject().put("text","ACTIVE_DATABASE_SENTINEL"));repository.create("note_entry","life","2026-11-09",new JSONObject().put("text","SECOND_ACTIVE_SENTINEL"));repository.setDraft("active-slot","ACTIVE_DRAFT_SENTINEL");
        JSONObject before=repository.snapshot();before.getJSONArray("operations").getJSONObject(0).put("status","frozen").put("wire",new JSONObject().put("save_id","SYNTHETIC_FROZEN").put("text","ACTIVE_FROZEN_WIRE"));before.getJSONObject("workspace").put("upload_consented",true);database.write(before);String logical=JsonUtil.sha256(database.read());database.close();
        File db=app.getDatabasePath("haoduoyu-offline.db");byte[] dbBytes=Files.readAllBytes(db.toPath()),original=Files.readAllBytes(SyntheticProvider.source.toPath());
        launch();prepare();String id=savePrepared();refresh();selectArchive(0);assertEquals(id,field("selectedId",String.class));controller.pause().stop().destroy();controller=null;
        launch();selectArchive(0);exportSelected();assertArrayEquals(original,Files.readAllBytes(SyntheticProvider.target.toPath()));assertArrayEquals(original,Files.readAllBytes(SyntheticProvider.source.toPath()));assertEquals(1,SyntheticProvider.reads.get());assertEquals(1,SyntheticProvider.writes.get());assertArrayEquals(dbBytes,Files.readAllBytes(db.toPath()));
        database=new SqliteStateStore(app);JSONObject after=database.read();assertEquals(logical,JsonUtil.sha256(after));assertEquals(2,after.getJSONArray("operations").length());assertEquals("frozen",after.getJSONArray("operations").getJSONObject(0).getString("status"));assertEquals("queued",after.getJSONArray("operations").getJSONObject(1).getString("status"));assertTrue(after.getJSONObject("workspace").getBoolean("upload_consented"));database.close();
        assertEquals(1,NativeBackupArchiveStore.list(permanent()).entries().size());assertArrayEquals(original,NativeBackupArchiveStore.readOriginal(permanent(),id));
    }
    @Test public void bodyPagingCopiesExactSegmentsAndRotationStoresOnlyReferences()throws Exception{
        String value=repeat("a",4095)+"🐟"+repeat("中文",6000)+"😀";writeSource(fixture(value));launch();prepare();selectBody(0);StringBuilder joined=new StringBuilder();do{String part=field("body",TextView.class).getText().toString();assertTrue(part.length()<=4096);assertFalse(Character.isHighSurrogate(part.charAt(part.length()-1)));assertFalse(Character.isLowSurrogate(part.charAt(0)));joined.append(part);click("复制当前段正文");ClipboardManager clipboard=(ClipboardManager)app.getSystemService(Context.CLIPBOARD_SERVICE);assertEquals(part,clipboard.getPrimaryClip().getItemAt(0).getText().toString());assertTrue(clipboard.getPrimaryClipDescription().getExtras().getBoolean("android.content.extra.IS_SENSITIVE"));if(!button("下一段").isEnabled())break;click("下一段");}while(true);assertEquals(value,joined.toString());String last=field("body",TextView.class).getText().toString();Bundle saved=rotate();assertFalse(saved.toString().contains("content://"));assertFalse(saved.toString().contains("中文中文"));assertEquals(last,field("body",TextView.class).getText().toString());assertEquals(1,SyntheticProvider.reads.get());
    }
    @Test public void textOverDisplayBudgetStillKeepsAndExportsEveryOriginalByte()throws Exception{
        byte[] original=fixture(repeat("x",NativeBackupInspection.MAX_STRING_CHARS+3));writeSource(original);launch();prepare();assertFalse(button("选择受支持正文").isEnabled());assertTrue(all().contains("正文超显示预算"));assertTrue(button("保留整份独立副本").isEnabled());savePrepared();refresh();selectArchive(0);assertTrue(all().contains("完整保留"));assertTrue(all().contains("未检查全部正文"));exportSelected();assertArrayEquals(original,Files.readAllBytes(SyntheticProvider.target.toPath()));
    }
    @Test public void repeatedConfirmAndAThenBThenAAcrossProcessMemoryResetCannotCreateNewA()throws Exception{
        byte[] a=fixture("A"),b=fixture("B");launch();writeSource(a);prepare();click("保留整份独立副本");AlertDialog same=ShadowAlertDialog.getLatestAlertDialog();same.getButton(AlertDialog.BUTTON_POSITIVE).performClick();same.getButton(AlertDialog.BUTTON_POSITIVE).performClick();await(()->IndependentBackupActions.save!=null&&IndependentBackupActions.save.done);String idA=IndependentBackupActions.save.id;String shaA=IndependentBackupActions.save.sha;
        saveSource(b);IndependentBackupActions.save=null;writeSource(a);prepare();assertFalse(button("保留整份独立副本").isEnabled());assertFalse(button("沿用原编号重试保留").isEnabled());assertEquals(java.util.Collections.singletonList(idA),IndependentBackupActions.history(app,shaA));assertEquals(2,NativeBackupArchiveStore.list(permanent()).entries().size());
    }
    @Test public void unknownSaveRequiresManualReviewAndExplicitSameIdRetry()throws Exception{
        AtomicInteger attempts=new AtomicInteger();IndependentBackupActions.storage=new StorageAdapter(){public NativeBackupArchive save(File dir,String id,NativeBackupArchiveStore.Prepared prepared)throws IOException{attempts.incrementAndGet();throw new IOException("PRIVATE_UNKNOWN");}};
        launch();prepare();click("保留整份独立副本");positive();await(()->IndependentBackupActions.save!=null&&IndependentBackupActions.save.done);String id=IndependentBackupActions.save.id;assertFalse(IndependentBackupActions.save.verified);IndependentBackupActions.storage=previousStorage;
        prepare();assertFalse(button("保留整份独立副本").isEnabled());assertFalse(button("沿用原编号重试保留").isEnabled());click("选择原保留编号只读核验");selectDialog(0);await(()->IndependentBackupActions.save.done);refresh();assertTrue(button("沿用原编号重试保留").isEnabled());assertEquals(1,attempts.get());click("沿用原编号重试保留");positive();await(()->IndependentBackupActions.save.done);assertTrue(IndependentBackupActions.save.verified);assertEquals(id,IndependentBackupActions.save.id);assertEquals(id,IndependentBackupActions.save.archiveId);assertEquals(1,NativeBackupArchiveStore.list(permanent()).entries().size());
    }
    @Test public void committedButThrowingSaveIsVerifiedReadOnlyWithoutSecondWrite()throws Exception{
        AtomicInteger attempts=new AtomicInteger();IndependentBackupActions.storage=new StorageAdapter(){public NativeBackupArchive save(File dir,String id,NativeBackupArchiveStore.Prepared prepared)throws IOException{attempts.incrementAndGet();previousStorage.save(dir,id,prepared);throw new IOException("UNCERTAIN_AFTER_COMMIT");}};
        launch();prepare();savePrepared();assertEquals(1,attempts.get());IndependentBackupActions.save=null;rotate();await(()->IndependentBackupActions.save!=null&&IndependentBackupActions.save.done);assertTrue(IndependentBackupActions.save.verified);assertEquals(1,attempts.get());assertEquals(1,NativeBackupArchiveStore.list(permanent()).entries().size());
    }
    @Test public void multipleHistoricalIdsRequireUserSelectionNeverGuessLastId()throws Exception{
        String sha=repeat("a",64),first=NativeBackupArchiveStore.newActionId(),second=NativeBackupArchiveStore.newActionId();IndependentBackupActions.prefs(app).edit().putString("save:"+first,sha).putString("save:"+second,sha).putString("save-last",second).commit();launch();assertNull(IndependentBackupActions.save);click("选择原保留编号只读核验");assertEquals(2,ShadowAlertDialog.getLatestAlertDialog().getListView().getCount());selectDialog(0);await(()->IndependentBackupActions.save!=null&&IndependentBackupActions.save.done);assertFalse(IndependentBackupActions.save.verified);assertTrue(NativeBackupArchiveStore.list(permanent()).entries().isEmpty());
    }
    @Test public void preservationContinuesThroughRotationAndLeavingWithoutDeletingArchive()throws Exception{
        CountDownLatch entered=new CountDownLatch(1);IndependentBackupActions.storage=new StorageAdapter(){public NativeBackupArchive save(File dir,String id,NativeBackupArchiveStore.Prepared prepared)throws IOException{entered.countDown();waitRelease();return previousStorage.save(dir,id,prepared);}};
        launch();prepare();click("保留整份独立副本");positive();assertTrue(entered.await(3,TimeUnit.SECONDS));rotate();click("返回");assertTrue(activity.isFinishing());controller.pause().stop().destroy();controller=null;release.countDown();await(()->IndependentBackupActions.save.done);assertTrue(IndependentBackupActions.save.verified);assertEquals(1,NativeBackupArchiveStore.list(permanent()).entries().size());launch();selectArchive(0);assertTrue(button("导出整份原始文件").isEnabled());
    }
    @Test public void pendingPickSurvivesRotationButOldOrRepeatedCallbacksCannotReadNewSource()throws Exception{
        launch();ShadowActivity.IntentForResult old=pick("选择本机备份文件");rotate();click("取消临时检查");ShadowActivity.IntentForResult current=pick("选择本机备份文件");assertNotEquals(old.requestCode,current.requestCode);deliver(old,SOURCE);assertEquals(0,SyntheticProvider.reads.get());assertFalse(button("选择本机备份文件").isEnabled());deliver(current,SOURCE);ready();deliver(current,SOURCE);assertEquals(1,SyntheticProvider.reads.get());
    }
    @Test public void pausedPreparationCannotRenderLateResultAndNeverKeepsPartialArchive()throws Exception{
        CountDownLatch entered=new CountDownLatch(1);IndependentBackupsActivity.source=new SourceAdapter(){public InputStream open(ContentResolver resolver,Uri uri,CancellationSignal signal)throws Exception{entered.countDown();waitRelease();return new ByteArrayInputStream(fixture("LATE_PRIVATE_BODY"));}};
        launch();ShadowActivity.IntentForResult request=pick("选择本机备份文件");deliver(request,SOURCE);assertTrue(entered.await(3,TimeUnit.SECONDS));controller.pause();release.countDown();readerDone();idle();assertFalse(all().contains("LATE_PRIVATE_BODY"));assertFalse(button("保留整份独立副本").isEnabled());controller.resume();ready();assertTrue(NativeBackupArchiveStore.list(permanent()).entries().isEmpty());assertTrue(NativeBackupArchiveStore.listPrepared(temporary()).entries().isEmpty());
    }
    @Test public void destinationCancellationAndDuplicateOrStaleExportCallbacksNeverRewrite()throws Exception{
        launch();saveSource(fixture("A"));refresh();selectArchive(0);ShadowActivity.IntentForResult old=pick("导出整份原始文件");activity.onActivityResult(old.requestCode,Activity.RESULT_CANCELED,null);ready();ShadowActivity.IntentForResult current=pick("导出整份原始文件");deliver(old,DESTINATION);assertEquals(0,SyntheticProvider.writes.get());rotate();deliver(current,DESTINATION);IndependentBackupActions.worker.submit(()->{}).get(10,TimeUnit.SECONDS);idle();assertEquals(1,SyntheticProvider.writes.get());deliver(current,DESTINATION);assertEquals(1,SyntheticProvider.writes.get());assertEquals(1,NativeBackupArchiveStore.list(permanent()).entries().size());
    }
    @Test public void unknownExportAfterPartialWriteIsNeverAutomaticallyReplayedOnResume()throws Exception{
        AtomicInteger attempts=new AtomicInteger();IndependentBackupActions.destination=(resolver,uri)->{attempts.incrementAndGet();OutputStream base=previousDestination.open(resolver,uri);return new OutputStream(){public void write(int value)throws IOException{base.write(value);throw new IOException("PRIVATE_WRITE_ERROR");}public void write(byte[] bytes,int off,int length)throws IOException{base.write(bytes,off,Math.min(7,length));throw new IOException("PRIVATE_WRITE_ERROR");}public void close()throws IOException{base.close();}};};
        launch();saveSource(fixture("PARTIAL"));refresh();selectArchive(0);exportSelected();assertEquals(7,SyntheticProvider.target.length());assertTrue(all().contains("目标文件可能不完整"));assertFalse(all().contains("PRIVATE_WRITE_ERROR"));rotate();assertEquals(1,attempts.get());assertEquals(1,NativeBackupArchiveStore.list(permanent()).entries().size());
    }
    @Test public void killedExportReceiptShowsUnknownWithoutOpeningAnyTarget()throws Exception{
        String source=NativeBackupArchiveStore.newActionId();IndependentBackupActions.Picker picker=IndependentBackupActions.newPicker(app,"export",source);assertTrue(IndependentBackupActions.consume(app,picker.token,"export","working"));launch();assertTrue(all().contains("上次导出结果未知"));rotate();assertEquals(0,SyntheticProvider.writes.get());assertEquals(0,SyntheticProvider.reads.get());
    }
    @Test public void corruptedSourceAfterSelectionCannotTruncateChosenDestination()throws Exception{
        launch();String id=saveSource(fixture("SAFE"));refresh();selectArchive(0);byte[] target="EXISTING_TARGET_SENTINEL".getBytes(StandardCharsets.UTF_8);Files.write(SyntheticProvider.target.toPath(),target);ShadowActivity.IntentForResult request=pick("导出整份原始文件");Files.write(new File(permanent(),id+".hdbarchive").toPath(),"PRIVATE_CORRUPT".getBytes(StandardCharsets.UTF_8));deliver(request,DESTINATION);IndependentBackupActions.worker.submit(()->{}).get(10,TimeUnit.SECONDS);idle();assertEquals(0,SyntheticProvider.writes.get());assertArrayEquals(target,Files.readAllBytes(SyntheticProvider.target.toPath()));assertFalse(all().contains("PRIVATE_CORRUPT"));assertTrue(all(),all().contains("结果尚未确认"));
    }
    @Test public void invalidSchemesMultipleFilesAndPermissionFailureNeverRetainData()throws Exception{
        launch();ShadowActivity.IntentForResult request=pick("选择本机备份文件");deliver(request,Uri.parse("file:///private/never-read"));ready();assertEquals(0,SyntheticProvider.reads.get());request=pick("选择本机备份文件");Intent many=new Intent().setData(SOURCE);ClipData clip=ClipData.newRawUri("one",SOURCE);clip.addItem(new ClipData.Item(Uri.parse("content://synthetic-independent/other")));many.setClipData(clip);activity.onActivityResult(request.requestCode,Activity.RESULT_OK,many);ready();assertEquals(0,SyntheticProvider.reads.get());SyntheticProvider.denyRead=true;prepare();assertFalse(button("保留整份独立副本").isEnabled());assertFalse(all().contains("PRIVATE_PERMISSION"));assertTrue(NativeBackupArchiveStore.list(permanent()).entries().isEmpty());
    }
    @Test public void malformedAndOver40MiBSourcesFailWithoutPartialPermanentCopies()throws Exception{
        launch();writeSource("{broken PRIVATE_CONTENT".getBytes(StandardCharsets.UTF_8));prepare();assertFalse(button("保留整份独立副本").isEnabled());assertFalse(all().contains("PRIVATE_CONTENT"));
        IndependentBackupsActivity.source=new SourceAdapter(){public InputStream open(ContentResolver resolver,Uri uri,CancellationSignal signal){return new InputStream(){long remaining=NativeBackupArchiveStore.MAX_SOURCE_BYTES+1L;public int read(){if(remaining==0)return-1;remaining--;return' ';}public int read(byte[] bytes,int off,int length){if(remaining==0)return-1;int n=(int)Math.min(remaining,length);java.util.Arrays.fill(bytes,off,off+n,(byte)' ');remaining-=n;return n;}};}};prepare();assertTrue(all().contains("超过 40 MiB"));assertTrue(NativeBackupArchiveStore.list(permanent()).entries().isEmpty());assertTrue(NativeBackupArchiveStore.listPrepared(temporary()).entries().isEmpty());
    }
    @Test public void abandonedPreparedFileCanBeManuallyReopenedAfterFreshActivityWithoutReadingUri()throws Exception{
        NativeBackupArchiveStore.Prepared prepared=NativeBackupArchiveStore.prepare(temporary(),NativeBackupArchiveStore.newActionId(),new ByteArrayInputStream(fixture("ABANDONED_SYNTHETIC")));launch();assertTrue(button("选择上次临时准备").isEnabled());click("选择上次临时准备");selectDialog(0);ready();assertTrue(button("保留整份独立副本").isEnabled());assertEquals(0,SyntheticProvider.reads.get());click("取消临时检查");readerDone();assertTrue(NativeBackupArchiveStore.listPrepared(temporary()).entries().isEmpty());assertTrue(NativeBackupArchiveStore.list(permanent()).entries().isEmpty());
    }
    @Test public void boundedProblemListDoesNotLeakRawCorruptContentOrDeleteFiles()throws Exception{
        permanent().mkdirs();for(int i=0;i<25;i++)Files.write(new File(permanent(),NativeBackupArchiveStore.newActionId()+".hdbarchive").toPath(),"PRIVATE_CORRUPT_CONTENT".getBytes(StandardCharsets.UTF_8));launch();assertTrue(all().contains("仅显示前 12 条问题"));assertTrue(all().contains("未逐项显示"));assertFalse(all().contains("PRIVATE_CORRUPT_CONTENT"));assertEquals(25,permanent().listFiles().length);assertFalse(button("打开已保留整份副本").isEnabled());
    }
    @Test public void staleConfirmationCannotSaveDifferentSelectionAndEmptyBodyIsCopyable()throws Exception{
        launch();prepare();click("保留整份独立副本");AlertDialog old=ShadowAlertDialog.getLatestAlertDialog();click("取消临时检查");writeSource(fixture(""));prepare();old.getButton(AlertDialog.BUTTON_POSITIVE).performClick();idle();assertNull(IndependentBackupActions.save);selectBody(0);click("复制当前段正文");ClipboardManager clipboard=(ClipboardManager)app.getSystemService(Context.CLIPBOARD_SERVICE);assertEquals("",clipboard.getPrimaryClip().getItemAt(0).getText().toString());assertTrue(NativeBackupArchiveStore.list(permanent()).entries().isEmpty());
    }
    @Test public void exportRejectsValidDifferentBytesUnderSameIdAfterUserSelection()throws Exception{
        launch();String id=saveSource(fixture("SOURCE_A"));refresh();selectArchive(0);ShadowActivity.IntentForResult picker=pick("导出整份原始文件");
        File other=Files.createTempDirectory(app.getCacheDir().toPath(),"synthetic-foreign-").toFile();File temp=new File(other,NativeBackupArchiveStore.PREPARATION_DIRECTORY_NAME),dir=new File(other,NativeBackupArchiveStore.DIRECTORY_NAME);
        NativeBackupArchiveStore.Prepared preparation=NativeBackupArchiveStore.prepare(temp,NativeBackupArchiveStore.newActionId(),new ByteArrayInputStream(fixture("SOURCE_B")));NativeBackupArchiveStore.save(dir,id,preparation);preparation.close();
        Files.write(new File(permanent(),id+".hdbarchive").toPath(),Files.readAllBytes(new File(dir,id+".hdbarchive").toPath()));
        byte[] sentinel="EXISTING_DESTINATION".getBytes(StandardCharsets.UTF_8);Files.write(SyntheticProvider.target.toPath(),sentinel);deliver(picker,DESTINATION);IndependentBackupActions.worker.submit(()->{}).get(10,TimeUnit.SECONDS);idle();assertEquals(0,SyntheticProvider.writes.get());assertArrayEquals(sentinel,Files.readAllBytes(SyntheticProvider.target.toPath()));assertTrue(all().contains("结果尚未确认"));
    }
    @Test public void writePermissionFailureHasSeparateUnknownExportReceiptAndKeepsArchive()throws Exception{
        launch();String id=saveSource(fixture("ORIGINAL_SAFE"));refresh();selectArchive(0);byte[] bytes=NativeBackupArchiveStore.readOriginal(permanent(),id);SyntheticProvider.denyWrite=true;exportSelected();assertTrue(all().contains("目标文件可能不完整"));assertFalse(all().contains("PRIVATE_DESTINATION"));assertTrue(IndependentBackupActions.save.verified);assertArrayEquals(bytes,NativeBackupArchiveStore.readOriginal(permanent(),id));assertEquals(1,SyntheticProvider.writes.get());rotate();assertEquals(1,SyntheticProvider.writes.get());
    }
    @Test public void damagedPreparationDirectoryDoesNotHideValidPermanentArchives()throws Exception{
        launch();saveSource(fixture("STILL_AVAILABLE"));remove(temporary());Files.write(temporary().toPath(),new byte[]{1,2,3});refresh();assertTrue(all().contains("临时准备目录无法核验"));assertTrue(button("打开已保留整份副本").isEnabled());selectArchive(0);assertTrue(button("导出整份原始文件").isEnabled());
    }
    @Test public void malformedHistoryFailsClosedRatherThanAllocatingNewSaveIdentity()throws Exception{
        IndependentBackupActions.prefs(app).edit().putString("save:invalid-id","PRIVATE_BAD_RECEIPT").commit();launch();prepare();assertFalse(button("保留整份独立副本").isEnabled());assertTrue(all().contains("历史记录存在无法识别内容"));assertFalse(all().contains("PRIVATE_BAD_RECEIPT"));assertNull(IndependentBackupActions.save);assertTrue(NativeBackupArchiveStore.list(permanent()).entries().isEmpty());
    }
    @Test public void failedTemporaryCleanupKeepsOriginalTokenForReadOnlyReviewAndCancellation()throws Exception{
        IndependentBackupsActivity.source=new SourceAdapter(){
            public NativeBackupArchiveStore.Prepared prepare(File directory,String token,InputStream input)throws IOException{
                // A non-regular pending entry is deliberately not deleted by the safety checks.
                Files.createDirectories(new File(directory,"."+token+".pending").toPath());throw new IOException("SYNTHETIC_PREPARE_FAILURE");
            }
        };
        launch();prepare();String token=field("stageToken",String.class);assertTrue(NativeBackupArchiveStore.validActionId(token));
        assertTrue(all().contains("未保存为正式档案"));assertTrue(all().contains("可能有临时残留"));assertTrue(all().contains(token));assertFalse(all().contains("没有保留部分文件"));assertFalse(all().contains("SYNTHETIC_PREPARE_FAILURE"));assertTrue(button("取消临时检查").isEnabled());assertFalse(button("保留整份独立副本").isEnabled());
        Bundle state=rotate();assertEquals(token,state.getString("independent_stage"));assertEquals(token,field("stageToken",String.class));assertTrue(button("选择上次临时准备").isEnabled());click("选择上次临时准备");selectDialog(0);ready();assertEquals(token,field("stageToken",String.class));
        click("取消临时检查");readerDone();assertTrue(new File(temporary(),"."+token+".pending").isDirectory());assertTrue(NativeBackupArchiveStore.list(permanent()).entries().isEmpty());assertEquals(1,SyntheticProvider.reads.get());
    }
    @Test public void destroyedActivityLateCallbackDefersCleanupWhileStoreLockIsHeld()throws Exception{
        CountDownLatch projecting=new CountDownLatch(1),allowProjection=new CountDownLatch(1),locked=new CountDownLatch(1),unlock=new CountDownLatch(1);
        IndependentBackupsActivity.source=new SourceAdapter(){
            public byte[] original(File directory,String id,boolean temporary)throws IOException{
                byte[] bytes=previousSource.original(directory,id,temporary);if(temporary){projecting.countDown();try{if(!allowProjection.await(5,TimeUnit.SECONDS))throw new IOException("Synthetic timeout");}catch(InterruptedException failure){throw new IOException("Synthetic interrupted",failure);}}return bytes;
            }
        };
        launch();ShadowActivity.IntentForResult request=pick("选择本机备份文件");activity.onActivityResult(request.requestCode,Activity.RESULT_OK,new Intent().setData(SOURCE));assertTrue(projecting.await(5,TimeUnit.SECONDS));
        ExecutorService reader=field("reader",ExecutorService.class);allowProjection.countDown();reader.submit(()->{}).get(5,TimeUnit.SECONDS); // Success callback is posted, but not dispatched yet.
        java.lang.reflect.Field monitorField=NativeBackupArchiveStore.class.getDeclaredField("MONITOR");monitorField.setAccessible(true);Object monitor=monitorField.get(null);
        Thread holder=new Thread(()->{synchronized(monitor){locked.countDown();try{unlock.await(5,TimeUnit.SECONDS);}catch(InterruptedException ignored){}}},"synthetic-store-lock-holder");holder.start();assertTrue(locked.await(3,TimeUnit.SECONDS));
        try{
            controller.pause().stop().destroy();controller=null;assertTrue(reader.isShutdown());
            long start=System.nanoTime();idle();long elapsed=TimeUnit.NANOSECONDS.toMillis(System.nanoTime()-start);
            assertTrue("Late callback blocked main thread for "+elapsed+" ms",elapsed<1000);assertFalse(all().contains("整份文件已准备，只有基础校验完成"));
        }finally{unlock.countDown();holder.join(6000);}
        assertTrue(reader.awaitTermination(5,TimeUnit.SECONDS));IndependentBackupActions.worker.submit(()->{}).get(5,TimeUnit.SECONDS);assertTrue(NativeBackupArchiveStore.listPrepared(temporary()).entries().isEmpty());assertTrue(NativeBackupArchiveStore.list(permanent()).entries().isEmpty());
    }
    private class StorageAdapter implements IndependentBackupActions.Storage{
        public NativeBackupArchive save(File dir,String id,NativeBackupArchiveStore.Prepared prepared)throws IOException{return previousStorage.save(dir,id,prepared);}
        public NativeBackupArchive read(File dir,String id)throws IOException{return previousStorage.read(dir,id);}
        public byte[] original(File dir,String id)throws IOException{return previousStorage.original(dir,id);}
    }
    private class SourceAdapter implements IndependentBackupsActivity.Source{
        public InputStream open(ContentResolver resolver,Uri uri,CancellationSignal signal)throws Exception{return previousSource.open(resolver,uri,signal);}
        public NativeBackupArchiveStore.Prepared prepare(File dir,String token,InputStream input)throws IOException{return previousSource.prepare(dir,token,input);}
        public NativeBackupArchiveStore.Prepared reopen(File dir,String token)throws IOException{return previousSource.reopen(dir,token);}
        public NativeBackupArchiveStore.Listing list(File dir)throws IOException{return previousSource.list(dir);}
        public NativeBackupArchive read(File dir,String id)throws IOException{return previousSource.read(dir,id);}
        public byte[] original(File dir,String id,boolean temporary)throws IOException{return previousSource.original(dir,id,temporary);}
    }
    private void waitRelease()throws IOException{boolean done=false;while(!done)try{done=release.await(10,TimeUnit.SECONDS);if(!done)throw new IOException("Synthetic timeout");}catch(InterruptedException ignored){}}
    private static String repeat(String value,int count){return String.join("",java.util.Collections.nCopies(count,value));}
    private void readerDone()throws Exception{field("reader",ExecutorService.class).submit(()->{}).get(15,TimeUnit.SECONDS);idle();}
    private void click(String label){Button found=button(label);assertNotNull(label,found);found.performClick();idle();}
    private Button button(String label){return button(activity.getWindow().getDecorView(),label);}
    private static Button button(View view,String label){if(view instanceof Button&&label.contentEquals(((Button)view).getText()))return(Button)view;if(view instanceof ViewGroup)for(int i=0;i<((ViewGroup)view).getChildCount();i++){Button found=button(((ViewGroup)view).getChildAt(i),label);if(found!=null)return found;}return null;}
    private String all(){return text(activity.getWindow().getDecorView());}
    private static String text(View view){StringBuilder result=new StringBuilder();if(view instanceof TextView)result.append(((TextView)view).getText()).append('\n');if(view instanceof ViewGroup)for(int i=0;i<((ViewGroup)view).getChildCount();i++)result.append(text(((ViewGroup)view).getChildAt(i)));return result.toString();}
    private static <T extends View>T first(View view,Class<T> type){if(type.isInstance(view))return type.cast(view);if(view instanceof ViewGroup)for(int i=0;i<((ViewGroup)view).getChildCount();i++){T found=first(((ViewGroup)view).getChildAt(i),type);if(found!=null)return found;}return null;}
    private <T>T field(String name,Class<T> type)throws Exception{java.lang.reflect.Field field=IndependentBackupsActivity.class.getDeclaredField(name);field.setAccessible(true);return type.cast(field.get(activity));}
    private static void idle(){Shadows.shadowOf(Looper.getMainLooper()).idleFor(100,TimeUnit.MILLISECONDS);}
    private static void await(BooleanSupplier condition)throws Exception{long end=System.nanoTime()+TimeUnit.SECONDS.toNanos(20);do{idle();if(condition.getAsBoolean())return;Thread.sleep(10);}while(System.nanoTime()<end);fail("Synthetic independent backup operation did not finish");}
}
