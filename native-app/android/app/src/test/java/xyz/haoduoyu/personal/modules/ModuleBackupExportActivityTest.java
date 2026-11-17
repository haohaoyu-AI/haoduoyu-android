package xyz.haoduoyu.personal.modules;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.database.Cursor;
import android.net.Uri;
import android.os.Bundle;
import android.os.Looper;
import android.os.ParcelFileDescriptor;
import android.view.View;
import android.widget.Button;
import android.widget.Spinner;
import android.widget.TextView;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import org.json.JSONObject;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.android.controller.ContentProviderController;
import org.robolectric.annotation.*;
import org.robolectric.shadows.ShadowActivity;
import org.robolectric.shadows.ShadowAlertDialog;
import xyz.haoduoyu.personal.offline.*;
import static org.junit.Assert.*;

/** Synthetic local fixtures and a synthetic SAF provider only. No phone, real account,
 * network identity, import/restore, or production business data is exercised. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk=28,manifest=Config.NONE,application=ContentReviewLocalStoreTest.SyntheticApplication.class)
@LooperMode(LooperMode.Mode.PAUSED) @SQLiteMode(SQLiteMode.Mode.NATIVE)
public final class ModuleBackupExportActivityTest {
    private Context app;
    private ActivityController<ModuleBackupExportActivity> controller;
    private ModuleBackupExportActivity activity;
    private ModuleBackupExportActivity.Source originalSource;
    private ModuleBackupExportActions.Destination originalDestination;
    private ContentProviderController<SyntheticProvider> provider;
    private final CountDownLatch release=new CountDownLatch(1);
    private final AtomicInteger listCalls=new AtomicInteger(),captureCalls=new AtomicInteger(),onlineCalls=new AtomicInteger();
    private static final Uri TARGET=Uri.parse("content://synthetic-selected-export/exact-target");
    private static final String BODY="合成完整正文\r\n  保留空格、引号\"、反斜杠\\和🐟😀\n";

    @Before public void before()throws Exception {
        app=RuntimeEnvironment.getApplication();originalSource=ModuleBackupExportActivity.source;originalDestination=ModuleBackupExportActions.destination;
        workerDone();ModuleBackupExportActions.prefs(app).edit().clear().commit();remove(ModuleBackupExportActions.directory(app));
        ModuleRuntime.resetForTests();ModuleRuntime.factory=authenticated->{onlineCalls.incrementAndGet();throw new AssertionError("Selected export must never connect or resolve online identity");};
        reports(BODY);ModuleBackupExportActivity.source=new SourceAdapter();
        SyntheticProvider.target=File.createTempFile("synthetic-selected-target-",".json",app.getCacheDir());Files.write(SyntheticProvider.target.toPath(),"UNCHANGED_TARGET".getBytes(StandardCharsets.UTF_8));
        SyntheticProvider.writes.set(0);SyntheticProvider.denied=false;SyntheticProvider.last=null;
        provider=Robolectric.buildContentProvider(SyntheticProvider.class).create("synthetic-selected-export");
    }
    @After public void after()throws Exception {
        release.countDown();destroy();workerDone();ModuleBackupExportActivity.source=originalSource;ModuleBackupExportActions.destination=originalDestination;
        provider.shutdown();ModuleRuntime.resetForTests();idle();assertEquals("No online identity calls",0,onlineCalls.get());
    }
    private class SourceAdapter implements ModuleBackupExportActivity.Source {
        public ModuleBackupSelection.Listing list(Activity owner)throws Exception {assertNotSame(Looper.getMainLooper().getThread(),Thread.currentThread());listCalls.incrementAndGet();return ModuleBackupSelection.list(app);}
        public JSONObject capture(Activity owner,ModuleBackupSelection.Choice choice)throws Exception {assertNotSame(Looper.getMainLooper().getThread(),Thread.currentThread());captureCalls.incrementAndGet();return ModuleBackupSelection.capture(app,choice);}
    }
    public static final class SyntheticProvider extends ContentProvider {
        static File target;static boolean denied;static Uri last;static final AtomicInteger writes=new AtomicInteger();
        @Override public boolean onCreate(){return true;}
        @Override public ParcelFileDescriptor openFile(Uri uri,String mode)throws FileNotFoundException {
            assertNotSame(Looper.getMainLooper().getThread(),Thread.currentThread());assertEquals(TARGET,uri);assertEquals("wt",mode);last=uri;writes.incrementAndGet();
            if(denied)throw new FileNotFoundException("SYNTHETIC_PRIVATE_PROVIDER_DENIAL");
            return ParcelFileDescriptor.open(target,ParcelFileDescriptor.MODE_WRITE_ONLY|ParcelFileDescriptor.MODE_TRUNCATE|ParcelFileDescriptor.MODE_CREATE);
        }
        @Override public String getType(Uri uri){return "application/json";}
        @Override public Cursor query(Uri uri,String[] columns,String selection,String[] args,String order){throw new AssertionError("No provider query");}
        @Override public Uri insert(Uri uri,ContentValues values){throw new AssertionError("No provider insert");}
        @Override public int update(Uri uri,ContentValues values,String selection,String[] args){throw new AssertionError("No provider update");}
        @Override public int delete(Uri uri,String selection,String[] args){throw new AssertionError("No provider delete");}
    }
    private void reports(String text)throws Exception {new LocalAiReportsStore(app).importComplete(AiDailyPresentationTest.collection(AiDailyPresentationTest.row("synthetic-report","GPT",text,"2026-11-09T01:00:00Z")),10,LocalRemindersStore.Origin.EXPLICIT_OFFLINE_CHOICE,"");}
    private void launch() {controller=Robolectric.buildActivity(ModuleBackupExportActivity.class).setup();activity=controller.get();}
    private void ready()throws Exception {await(()->button("refresh").isEnabled());}
    private View root(){return activity.findViewById(android.R.id.content);}
    private Button button(String suffix){return root().findViewWithTag("module_export_"+suffix);}
    private Spinner choices(){return root().findViewWithTag("module_export_choices");}
    private String text(String suffix){return ((TextView)root().findViewWithTag("module_export_"+suffix)).getText().toString();}
    private void click(String suffix){button(suffix).performClick();idle();}
    private void select()throws Exception {ready();assertEquals(2,choices().getCount());choices().setSelection(1);idle();assertTrue(button("prepare").isEnabled());}
    private ShadowActivity.IntentForResult prepare()throws Exception {select();click("prepare");await(()->receipt()!=null&&button("cancel").isEnabled());idle();ShadowActivity.IntentForResult picker=Shadows.shadowOf(activity).getNextStartedActivityForResult();assertNotNull("Freeze must complete before SAF",picker);assertEquals(Intent.ACTION_CREATE_DOCUMENT,picker.intent.getAction());assertEquals("application/json",picker.intent.getType());assertTrue(picker.intent.hasCategory(Intent.CATEGORY_OPENABLE));assertEquals(receipt().request,picker.requestCode);assertEquals(picker.intent,Shadows.shadowOf(activity).getNextStartedActivity());assertNull(Shadows.shadowOf(activity).getNextStartedActivity());return picker;}
    private void deliver(ShadowActivity.IntentForResult picker,Intent value){activity.onActivityResult(picker.requestCode,Activity.RESULT_OK,value);idle();}
    private ModuleBackupExportActions.Receipt receipt(){return ModuleBackupExportActions.current(app);}
    private byte[] frozen()throws Exception{return NativeBackupExportFile.read(ModuleBackupExportActions.directory(app),receipt().stage);}
    private File frozenFile(){return new File(app.getCacheDir(),"selected-module-exports-v1/"+receipt().stage+".json");}
    private static void idle(){Shadows.shadowOf(Looper.getMainLooper()).idle();}
    private static void await(BooleanSupplier check)throws Exception {long until=System.nanoTime()+TimeUnit.SECONDS.toNanos(15);while(!check.getAsBoolean()&&System.nanoTime()<until){idle();Thread.sleep(5);}idle();assertTrue("Synthetic export did not settle",check.getAsBoolean());}
    private void workerDone()throws Exception {ModuleBackupExportActions.worker.submit(()->{}).get(15,TimeUnit.SECONDS);Shadows.shadowOf(Looper.getMainLooper()).idleFor(300,TimeUnit.MILLISECONDS);}
    private ExecutorService reader()throws Exception {java.lang.reflect.Field field=ModuleBackupExportActivity.class.getDeclaredField("reader");field.setAccessible(true);return (ExecutorService)field.get(activity);}
    private void readerDone()throws Exception {reader().submit(()->{}).get(15,TimeUnit.SECONDS);idle();}
    private void destroy()throws Exception {if(controller!=null){ExecutorService executor=reader();controller.pause().stop().destroy();controller=null;assertTrue(executor.awaitTermination(15,TimeUnit.SECONDS));}}
    private Bundle rotate()throws Exception {Bundle state=new Bundle();ExecutorService old=reader();controller.pause().saveInstanceState(state).stop().destroy();assertTrue(old.awaitTermination(15,TimeUnit.SECONDS));controller=Robolectric.buildActivity(ModuleBackupExportActivity.class).create(state).start().restoreInstanceState(state).resume().visible();activity=controller.get();idle();return state;}
    private void acknowledge(boolean accept)throws Exception {click("acknowledge");AlertDialog dialog=ShadowAlertDialog.getLatestAlertDialog();assertNotNull(dialog);dialog.getButton(accept?AlertDialog.BUTTON_POSITIVE:AlertDialog.BUTTON_NEGATIVE).performClick();idle();workerDone();}
    private static void remove(File file)throws IOException {if(!file.exists())return;if(file.isDirectory())for(File child:file.listFiles())remove(child);if(!file.delete())throw new IOException("Synthetic cleanup failed");}
    private static Map<String,byte[]> snapshot(File root)throws Exception {Map<String,byte[]> out=new TreeMap<>();walk(root,root,out);return out;}
    private static void walk(File root,File item,Map<String,byte[]> out)throws Exception {if(!item.exists())return;if(item.isDirectory())for(File child:item.listFiles())walk(root,child,out);else out.put(root.toPath().relativize(item.toPath()).toString(),Files.readAllBytes(item.toPath()));}
    private static void unchanged(Map<String,byte[]> a,Map<String,byte[]> b){assertEquals(a.keySet(),b.keySet());for(String key:a.keySet())assertArrayEquals(key,a.get(key),b.get(key));}

    @Test public void openingListsOffMainButRequiresExplicitSelectionAndNeverCreatesBusinessDatabase()throws Exception {
        Map<String,byte[]> business=snapshot(app.getNoBackupFilesDir());launch();ready();assertEquals(1,listCalls.get());assertEquals(0,captureCalls.get());assertEquals(0,choices().getSelectedItemPosition());assertFalse(button("prepare").isEnabled());
        click("prepare");assertNull(receipt());assertNull(Shadows.shadowOf(activity).getNextStartedActivity());assertFalse(ModuleBackupExportActions.directory(app).exists());assertEquals(0,SyntheticProvider.writes.get());
        assertFalse(app.getDatabasePath("haoduoyu-offline.db").exists());assertFalse(app.getDatabasePath(LocalDiagnosisStore.DATABASE).exists());assertFalse(NativeContentReviewRenderTest.hasWebView(root()));unchanged(business,snapshot(app.getNoBackupFilesDir()));
        assertTrue(text("notice").contains("40 MiB"));assertTrue(text("notice").contains("不是完整 App 备份"));assertTrue(text("notice").contains("明文"));
    }
    @Test public void frozenBytesExistBeforePickerAndRepeatedPrepareCannotScheduleAnotherFreeze()throws Exception {
        CountDownLatch entered=new CountDownLatch(1);ModuleBackupExportActivity.source=new SourceAdapter(){public JSONObject capture(Activity a,ModuleBackupSelection.Choice c)throws Exception{JSONObject result=super.capture(a,c);entered.countDown();assertTrue(release.await(10,TimeUnit.SECONDS));return result;}};
        launch();select();click("prepare");assertTrue(entered.await(10,TimeUnit.SECONDS));click("prepare");click("refresh");assertFalse(button("prepare").isEnabled());assertFalse(choices().isEnabled());assertNull(receipt());assertNull(Shadows.shadowOf(activity).getNextStartedActivity());assertEquals(1,captureCalls.get());
        release.countDown();await(()->receipt()!=null&&button("cancel").isEnabled());assertTrue(frozen().length>0);assertEquals("picker",receipt().state);ShadowActivity.IntentForResult launched=Shadows.shadowOf(activity).getNextStartedActivityForResult();assertNotNull(launched);assertEquals(launched.intent,Shadows.shadowOf(activity).getNextStartedActivity());assertNull(Shadows.shadowOf(activity).getNextStartedActivity());assertEquals(1,captureCalls.get());assertEquals(0,SyntheticProvider.writes.get());
    }
    @Test public void exactFullFrozenBytesReachOnlySelectedDestinationAndActualCoreDatabaseStaysIdentical()throws Exception {
        SqliteStateStore database=new SqliteStateStore(app);LocalRepository repository=new LocalRepository(database);repository.create("note_entry","life","2026-11-09",new JSONObject().put("text","ACTIVE_CORE_SENTINEL"));repository.setDraft("slot","ACTIVE_DRAFT_SENTINEL");database.close();
        File db=app.getDatabasePath("haoduoyu-offline.db");byte[] core=Files.readAllBytes(db.toPath());Map<String,byte[]> business=snapshot(app.getNoBackupFilesDir());launch();ShadowActivity.IntentForResult picker=prepare();byte[] bytes=frozen();String exported=new String(bytes,StandardCharsets.UTF_8);
        JSONObject document=new JSONObject(exported);assertEquals(SelectedModuleBackup.FORMAT,document.getString("format"));assertFalse(document.has("state"));assertFalse(exported.contains("ACTIVE_CORE_SENTINEL"));assertEquals(BODY,document.getJSONObject("module_copy").getJSONArray("entries").getJSONObject(0).getJSONObject("data").getJSONArray("items").getJSONObject(0).getString("content"));
        deliver(picker,new Intent().setData(TARGET));workerDone();assertEquals("success",receipt().state);assertEquals(TARGET,SyntheticProvider.last);assertEquals(1,SyntheticProvider.writes.get());assertArrayEquals(bytes,Files.readAllBytes(SyntheticProvider.target.toPath()));assertArrayEquals(core,Files.readAllBytes(db.toPath()));unchanged(business,snapshot(app.getNoBackupFilesDir()));assertFalse(frozenFile().exists());
    }
    @Test public void sourceChangeWhilePickerIsOpenCannotSubstituteNewLiveContent()throws Exception {
        launch();ShadowActivity.IntentForResult picker=prepare();byte[] bytes=frozen();reports("SOURCE_CHANGED_AFTER_PICKER");Map<String,byte[]> changed=snapshot(app.getNoBackupFilesDir());deliver(picker,new Intent().setData(TARGET));workerDone();assertArrayEquals(bytes,Files.readAllBytes(SyntheticProvider.target.toPath()));assertEquals(1,captureCalls.get());unchanged(changed,snapshot(app.getNoBackupFilesDir()));
    }
    @Test public void rotationRetainsOpaqueSelectionAndPendingReceiptWithoutLaunchingAnotherPicker()throws Exception {
        launch();ShadowActivity.IntentForResult picker=prepare();String id=receipt().id;byte[] bytes=frozen();Bundle state=rotate();assertEquals(id,receipt().id);assertEquals("picker",receipt().state);assertNull(Shadows.shadowOf(activity).getNextStartedActivity());assertFalse(state.toString().contains(BODY));assertFalse(state.toString().contains("content://"));assertFalse(state.toString().contains("synthetic-report"));assertTrue(button("cancel").isEnabled());
        deliver(picker,new Intent().setData(TARGET));workerDone();assertEquals("success",receipt().state);assertArrayEquals(bytes,Files.readAllBytes(SyntheticProvider.target.toPath()));rotate();assertTrue(text("receipt").contains("已写入"));assertFalse(button("prepare").isEnabled());assertEquals(1,SyntheticProvider.writes.get());
    }
    @Test public void selectedUnitRestoresAfterRotationWithoutAutomaticallyFreezingIt()throws Exception {launch();select();rotate();ready();assertEquals(1,choices().getSelectedItemPosition());assertTrue(button("prepare").isEnabled());assertEquals(0,captureCalls.get());assertNull(receipt());assertNull(Shadows.shadowOf(activity).getNextStartedActivity());}
    @Test public void duplicateResultBeforeAndAfterCompletionWritesExactlyOnce()throws Exception {
        CountDownLatch opened=new CountDownLatch(1);ModuleBackupExportActions.destination=(resolver,uri)->{opened.countDown();assertTrue(release.await(10,TimeUnit.SECONDS));return originalDestination.open(resolver,uri);};
        launch();ShadowActivity.IntentForResult picker=prepare();Intent data=new Intent().setData(TARGET);deliver(picker,data);assertTrue(opened.await(10,TimeUnit.SECONDS));deliver(picker,data);assertEquals("writing",receipt().state);assertFalse(button("acknowledge").isEnabled());assertFalse(ModuleBackupExportActions.acknowledge(app,receipt().id));release.countDown();workerDone();deliver(picker,data);workerDone();assertEquals(1,SyntheticProvider.writes.get());assertEquals("success",receipt().state);
    }
    @Test public void staleResultCannotWriteTheNextExplicitExport()throws Exception {
        launch();ShadowActivity.IntentForResult old=prepare();click("cancel");acknowledge(true);ready();ShadowActivity.IntentForResult next=prepare();assertNotEquals(old.requestCode,next.requestCode);deliver(old,new Intent().setData(TARGET));workerDone();assertEquals("picker",receipt().state);assertEquals(0,SyntheticProvider.writes.get());deliver(next,new Intent().setData(TARGET));workerDone();assertEquals(1,SyntheticProvider.writes.get());
    }
    @Test public void cancelWrongSchemeNullAndMultipleTargetsNeverOpenProviderOrChangeSource()throws Exception {
        Map<String,byte[]> before=snapshot(app.getNoBackupFilesDir());launch();Intent multiple=new Intent().setData(TARGET);ClipData clip=ClipData.newRawUri("synthetic",TARGET);clip.addItem(new ClipData.Item(Uri.parse("content://synthetic-selected-export/other")));multiple.setClipData(clip);
        Intent[] invalid={null,new Intent(),new Intent().setData(Uri.parse("file:///tmp/not-an-export")),new Intent().setData(Uri.parse("https://example.invalid/never")),multiple};
        for(Intent result:invalid){ShadowActivity.IntentForResult picker=prepare();File staged=frozenFile();deliver(picker,result);workerDone();assertEquals("cancelled",receipt().state);assertFalse(staged.exists());acknowledge(true);ready();}
        ShadowActivity.IntentForResult cancelled=prepare();activity.onActivityResult(cancelled.requestCode,Activity.RESULT_CANCELED,new Intent().setData(TARGET));idle();assertEquals("cancelled",receipt().state);assertEquals(0,SyntheticProvider.writes.get());unchanged(before,snapshot(app.getNoBackupFilesDir()));
    }
    @Test public void explicitCancelRejectsAnyLatePickerResultAndPreservesBusinessFiles()throws Exception {Map<String,byte[]> before=snapshot(app.getNoBackupFilesDir());launch();ShadowActivity.IntentForResult picker=prepare();click("cancel");deliver(picker,new Intent().setData(TARGET));workerDone();assertEquals("cancelled",receipt().state);assertEquals(0,SyntheticProvider.writes.get());unchanged(before,snapshot(app.getNoBackupFilesDir()));}
    @Test public void deniedDestinationIsUnknownNotRetriedAndExceptionDetailsStayPrivate()throws Exception {
        SyntheticProvider.denied=true;launch();ShadowActivity.IntentForResult picker=prepare();byte[] bytes=frozen();deliver(picker,new Intent().setData(TARGET));workerDone();assertEquals("unknown",receipt().state);assertArrayEquals(bytes,frozen());assertEquals(1,SyntheticProvider.writes.get());assertTrue(text("receipt").contains("未知"));assertFalse(text("receipt").contains("SYNTHETIC_PRIVATE"));rotate();deliver(picker,new Intent().setData(TARGET));workerDone();assertEquals(1,SyntheticProvider.writes.get());assertFalse(button("prepare").isEnabled());
    }
    @Test public void frozenChecksumFailureHappensBeforeProviderOpen()throws Exception {launch();ShadowActivity.IntentForResult picker=prepare();Files.write(frozenFile().toPath(),"SYNTHETIC_CORRUPTION".getBytes(StandardCharsets.UTF_8));deliver(picker,new Intent().setData(TARGET));workerDone();assertEquals("failed",receipt().state);assertEquals(0,SyntheticProvider.writes.get());assertTrue(text("receipt").contains("未打开目标文件"));assertTrue(frozenFile().exists());}
    @Test public void receiptChecksumAndLengthAreBothCheckedBeforeProviderOpen()throws Exception {
        launch();for(boolean corruptLength:new boolean[]{false,true}){ShadowActivity.IntentForResult picker=prepare();String id=receipt().id;if(corruptLength)ModuleBackupExportActions.prefs(app).edit().putLong(id+":length",1L).commit();else ModuleBackupExportActions.prefs(app).edit().putString(id+":sha","wrong").commit();deliver(picker,new Intent().setData(TARGET));workerDone();assertEquals("failed",receipt().state);assertEquals(0,SyntheticProvider.writes.get());acknowledge(true);ready();}
    }
    @Test public void partialWriteFailureRetainsFrozenCopyAndNeverRetriesOnRecreation()throws Exception {
        AtomicInteger attempts=new AtomicInteger();ByteArrayOutputStream partial=new ByteArrayOutputStream();ModuleBackupExportActions.destination=(resolver,uri)->{assertEquals(TARGET,uri);attempts.incrementAndGet();return new OutputStream(){public void write(int value)throws IOException{partial.write(value);throw new IOException("SYNTHETIC_PARTIAL_WRITE");}public void write(byte[] bytes,int offset,int length)throws IOException{partial.write(bytes,offset,Math.min(17,length));throw new IOException("SYNTHETIC_PARTIAL_WRITE");}};};
        launch();ShadowActivity.IntentForResult picker=prepare();byte[] bytes=frozen();deliver(picker,new Intent().setData(TARGET));workerDone();assertEquals("unknown",receipt().state);assertEquals(17,partial.size());assertArrayEquals(bytes,frozen());rotate();deliver(picker,new Intent().setData(TARGET));workerDone();assertEquals(1,attempts.get());assertFalse(text("receipt").contains("SYNTHETIC_PARTIAL_WRITE"));
    }
    @Test public void closeFailureIsUnknownEvenAfterAllBytesWereWritten()throws Exception {
        AtomicInteger attempts=new AtomicInteger();ByteArrayOutputStream written=new ByteArrayOutputStream();ModuleBackupExportActions.destination=(resolver,uri)->{attempts.incrementAndGet();return new FilterOutputStream(written){public void close()throws IOException{throw new IOException("SYNTHETIC_CLOSE_FAILURE");}};};
        launch();ShadowActivity.IntentForResult picker=prepare();byte[] bytes=frozen();deliver(picker,new Intent().setData(TARGET));workerDone();assertArrayEquals(bytes,written.toByteArray());assertEquals("unknown",receipt().state);assertArrayEquals(bytes,frozen());rotate();workerDone();assertEquals(1,attempts.get());
    }
    @Test public void nullStreamIsUnknownAndConsumedRatherThanTreatedAsSuccess()throws Exception {AtomicInteger attempts=new AtomicInteger();ModuleBackupExportActions.destination=(resolver,uri)->{attempts.incrementAndGet();return null;};launch();ShadowActivity.IntentForResult picker=prepare();deliver(picker,new Intent().setData(TARGET));workerDone();assertEquals("unknown",receipt().state);deliver(picker,new Intent().setData(TARGET));workerDone();assertEquals(1,attempts.get());assertTrue(frozenFile().exists());}
    @Test public void processLossWritingReceiptIsNeverResumedAndStoresNoDestinationOrBody()throws Exception {
        launch();ShadowActivity.IntentForResult picker=prepare();String id=receipt().id;byte[] bytes=frozen();ModuleBackupExportActions.prefs(app).edit().putString(id+":state","writing").commit();destroy();launch();idle();assertEquals("unknown",receipt().state);assertTrue(text("receipt").contains("上次写入结果未知"));assertNull(Shadows.shadowOf(activity).getNextStartedActivity());deliver(picker,new Intent().setData(TARGET));workerDone();assertEquals(0,SyntheticProvider.writes.get());assertArrayEquals(bytes,frozen());String prefs=ModuleBackupExportActions.prefs(app).getAll().toString();assertFalse(prefs.contains("content://"));assertFalse(prefs.contains("synthetic-report"));assertFalse(prefs.contains(BODY));
    }
    @Test public void explicitAcknowledgmentOnlyClearsFrozenCacheAndDoesNotTouchTargetOrBusinessFiles()throws Exception {
        Map<String,byte[]> before=snapshot(app.getNoBackupFilesDir());SyntheticProvider.denied=true;launch();ShadowActivity.IntentForResult picker=prepare();deliver(picker,new Intent().setData(TARGET));workerDone();File stage=frozenFile();String id=receipt().id;byte[] target=Files.readAllBytes(SyntheticProvider.target.toPath());acknowledge(false);assertEquals(id,receipt().id);assertTrue(stage.exists());acknowledge(true);assertNull(receipt());assertFalse(stage.exists());assertArrayEquals(target,Files.readAllBytes(SyntheticProvider.target.toPath()));unchanged(before,snapshot(app.getNoBackupFilesDir()));assertEquals(1,SyntheticProvider.writes.get());
    }
    @Test public void failedCacheCleanupKeepsReceiptUntilExplicitRetry()throws Exception {
        SyntheticProvider.denied=true;launch();ShadowActivity.IntentForResult picker=prepare();
        deliver(picker,new Intent().setData(TARGET));workerDone();
        String id=receipt().id;File stage=frozenFile();Files.delete(stage.toPath());Files.createDirectory(stage.toPath());
        acknowledge(true);
        assertNotNull("Cleanup failure must retain the receipt",receipt());assertEquals(id,receipt().id);assertEquals("unknown",receipt().state);
        assertTrue(text("receipt").contains("未能清理本次冻结缓存"));assertTrue(stage.isDirectory());
        assertFalse(button("prepare").isEnabled());assertEquals(1,SyntheticProvider.writes.get());
        Files.delete(stage.toPath());acknowledge(true);
        assertNull(receipt());assertFalse(stage.exists());assertEquals(1,SyntheticProvider.writes.get());
    }
    @Test public void pendingReceiptCannotBeAcknowledgedOrReplaced()throws Exception {launch();prepare();String id=receipt().id;assertFalse(ModuleBackupExportActions.acknowledge(app,id));try{ModuleBackupExportActions.begin(app,receipt().stage);fail("Pending receipt must block replacement");}catch(IOException expected){}assertEquals(id,receipt().id);assertFalse(button("acknowledge").isEnabled());assertEquals(0,SyntheticProvider.writes.get());}
    @Test public void pausedLateFreezeCannotOpenPickerOrWriteAndItsStageIsDiscarded()throws Exception {
        CountDownLatch entered=new CountDownLatch(1);ModuleBackupExportActivity.source=new SourceAdapter(){public JSONObject capture(Activity a,ModuleBackupSelection.Choice c)throws Exception{JSONObject result=super.capture(a,c);entered.countDown();boolean waiting=true;while(waiting)try{release.await();waiting=false;}catch(InterruptedException ignored){}return result;}};
        launch();select();click("prepare");assertTrue(entered.await(10,TimeUnit.SECONDS));controller.pause();release.countDown();readerDone();workerDone();assertNull(Shadows.shadowOf(activity).getNextStartedActivity());assertEquals(0,SyntheticProvider.writes.get());assertTrue(receipt()==null||"cancelled".equals(receipt().state));assertEquals(0,ModuleBackupExportActions.directory(app).listFiles()==null?0:ModuleBackupExportActions.directory(app).listFiles().length);controller.resume();idle();assertFalse(button("prepare").isEnabled()&&receipt()!=null);
    }
    @Test public void destroyedLateFreezeCannotLaunchUiAndReceiptRemainsNonWriting()throws Exception {
        CountDownLatch entered=new CountDownLatch(1);ModuleBackupExportActivity.source=new SourceAdapter(){public JSONObject capture(Activity a,ModuleBackupSelection.Choice c)throws Exception{JSONObject result=super.capture(a,c);entered.countDown();while(release.getCount()>0)try{release.await();}catch(InterruptedException ignored){}return result;}};
        launch();select();click("prepare");assertTrue(entered.await(10,TimeUnit.SECONDS));ExecutorService executor=reader();ModuleBackupExportActivity old=activity;controller.pause().stop().destroy();controller=null;release.countDown();assertTrue(executor.awaitTermination(15,TimeUnit.SECONDS));idle();assertNull(Shadows.shadowOf(old).getNextStartedActivity());assertEquals(0,SyntheticProvider.writes.get());assertTrue(receipt()==null||"cancelled".equals(receipt().state));
    }
    @Test public void interruptedListCannotReplaceNewerListAfterResume()throws Exception {
        CountDownLatch entered=new CountDownLatch(1);AtomicInteger calls=new AtomicInteger();ModuleBackupExportActivity.source=new SourceAdapter(){public ModuleBackupSelection.Listing list(Activity a)throws Exception{if(calls.incrementAndGet()==1){entered.countDown();while(release.getCount()>0)try{release.await();}catch(InterruptedException ignored){}return new ModuleBackupSelection.Listing(Collections.emptyList(),"STALE_OLD_LIST");}return super.list(a);}};
        launch();assertTrue(entered.await(10,TimeUnit.SECONDS));controller.pause().resume();release.countDown();ready();assertEquals(2,choices().getCount());assertFalse(text("status").contains("STALE_OLD_LIST"));assertEquals(0,captureCalls.get());
    }
    @Test public void failedCompleteFreezeNeverOpensPickerOrCreatesAnExportReceipt()throws Exception {
        ModuleBackupExportActivity.source=new SourceAdapter(){public JSONObject capture(Activity a,ModuleBackupSelection.Choice c)throws Exception{super.capture(a,c);throw new IOException("SYNTHETIC_SOURCE_CHANGED");}};launch();select();click("prepare");readerDone();assertNull(receipt());assertNull(Shadows.shadowOf(activity).getNextStartedActivity());assertEquals(0,SyntheticProvider.writes.get());assertTrue(text("status").contains("未完整冻结"));assertFalse(text("status").contains("SYNTHETIC_SOURCE_CHANGED"));assertTrue(button("prepare").isEnabled());
    }
    @Test public void credentialFieldInFrozenDocumentNeverEscapesToPicker()throws Exception {ModuleBackupExportActivity.source=new SourceAdapter(){public JSONObject capture(Activity a,ModuleBackupSelection.Choice c)throws Exception{JSONObject doc=super.capture(a,c);doc.getJSONObject("module_copy").getJSONArray("entries").getJSONObject(0).getJSONObject("provenance").put("access_token","SYNTHETIC_SECRET_SENTINEL");return doc;}};launch();select();click("prepare");readerDone();assertNull(receipt());assertNull(Shadows.shadowOf(activity).getNextStartedActivity());assertTrue(text("status").contains("凭据"));assertFalse(text("status").contains("SYNTHETIC_SECRET"));assertEquals(0,SyntheticProvider.writes.get());}
    @Test public void exhaustedOrCorruptRequestCounterFailsClosedWithoutReusingPickerNumbers()throws Exception {launch();for(Object invalid:new Object[]{65000,"bad"}){if(invalid instanceof Integer)ModuleBackupExportActions.prefs(app).edit().putInt("next",(Integer)invalid).commit();else ModuleBackupExportActions.prefs(app).edit().putString("next",(String)invalid).commit();select();click("prepare");readerDone();assertNull(receipt());assertNull(Shadows.shadowOf(activity).getNextStartedActivity());assertEquals(0,SyntheticProvider.writes.get());}}
    @Test public void staleFreezeUiPostCannotClearNewerPreparationFlag()throws Exception {
        CountDownLatch secondEntered=new CountDownLatch(1);AtomicInteger captures=new AtomicInteger();
        ModuleBackupExportActivity.source=new SourceAdapter(){public JSONObject capture(Activity a,ModuleBackupSelection.Choice c)throws Exception{JSONObject doc=super.capture(a,c);if(captures.incrementAndGet()==2){secondEntered.countDown();assertTrue(release.await(10,TimeUnit.SECONDS));}return doc;}};
        launch();select();button("prepare").performClick();
        // Drain the old worker only, deliberately leaving its main-loop completion queued.
        reader().submit(()->{}).get(15,TimeUnit.SECONDS);assertNotNull(receipt());String oldId=receipt().id;
        activity.onPause();assertTrue(ModuleBackupExportActions.cancel(app,oldId));assertTrue(ModuleBackupExportActions.acknowledge(app,oldId));ModuleBackupExportActions.worker.submit(()->{}).get(15,TimeUnit.SECONDS);activity.onResume();button("prepare").performClick();assertTrue(secondEntered.await(10,TimeUnit.SECONDS));
        idle();java.lang.reflect.Field field=ModuleBackupExportActivity.class.getDeclaredField("preparing");field.setAccessible(true);
        assertTrue("A stale completion must not clear a newer preparation flag",field.getBoolean(activity));assertFalse(button("prepare").isEnabled());assertNull(Shadows.shadowOf(activity).getNextStartedActivity());
        release.countDown();readerDone();assertEquals(2,captures.get());assertNotNull(receipt());assertNotEquals(oldId,receipt().id);assertNotNull(Shadows.shadowOf(activity).getNextStartedActivityForResult());assertEquals(0,SyntheticProvider.writes.get());
    }

}
