package xyz.haoduoyu.personal.modules;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipboardManager;
import android.content.ContentProvider;
import android.content.ContentValues;
import android.database.Cursor;
import android.os.ParcelFileDescriptor;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.os.Looper;
import android.view.View;
import android.view.ViewGroup;
import android.webkit.WebView;
import android.widget.Button;
import android.widget.ScrollView;
import android.widget.TextView;
import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.IOException;
import java.io.FileNotFoundException;
import java.io.InputStream;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.Shadows;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.LooperMode;
import org.robolectric.shadows.ShadowActivity;
import org.robolectric.shadows.ShadowAlertDialog;
import xyz.haoduoyu.personal.offline.NativeBackupInspectionFiles;
import xyz.haoduoyu.personal.offline.NativeBackupInspection;
import xyz.haoduoyu.personal.offline.NativeRecoveredText;
import xyz.haoduoyu.personal.offline.NativeRecoveredTextStore;
import static org.junit.Assert.*;

/** Uses synthetic SAF results/readers and Robolectric app-private cache only. Never touches runtime. */
@RunWith(RobolectricTestRunner.class) @Config(sdk=28) @LooperMode(LooperMode.Mode.PAUSED)
public final class NativeBackupInspectorActivityTest {
    private ActivityController<NativeBackupInspectorActivity> controller;
    private NativeBackupInspectorActivity activity;
    private NativeBackupInspectorActivity.Source previous;
    private NativeBackupInspectorActivity.Preservation.Store previousStore;
    private final AtomicInteger reads=new AtomicInteger();
    private final CountDownLatch entered=new CountDownLatch(1),release=new CountDownLatch(1);
    private volatile boolean blocked;
    private volatile Exception failure;
    private byte[] bytes=valid();
    private static byte[] valid(){return ("{\"format\":\"haoduoyu-native-backup\",\"version\":1,\"exported_at\":\"2026-11-08T00:00:00Z\",\"state\":{\"schema\":1,\"account_id\":\"synthetic-account\",\"scope_id\":\"synthetic-scope\",\"entities\":{\"a\":{\"local\":{\"entity_id\":\"a\",\"source\":\"note_entry\",\"text\":\"合成正文🐟\\n第二行\"},\"dirty\":false,\"server\":null}},\"drafts\":{\"composer:todo:2026-11-08\":\"\"},\"conflicts\":[],\"operations\":[],\"ui\":{},\"manifest\":{},\"status\":{},\"workspace\":{}}}").getBytes(StandardCharsets.UTF_8);}
    @Before public void before()throws Exception{
        NativeBackupInspectorActivity.Preservation.worker.submit(()->{}).get(5,TimeUnit.SECONDS);
        previousStore=NativeBackupInspectorActivity.Preservation.store;NativeBackupInspectorActivity.Preservation.operation=null;
        RuntimeEnvironment.getApplication().getSharedPreferences(NativeBackupInspectorActivity.Preservation.PREFERENCES,Context.MODE_PRIVATE).edit().clear().commit();
        remove(retainedDirectory());
        previous=NativeBackupInspectorActivity.source;NativeBackupInspectorActivity.source=(resolver,uri,cancel)->{
            reads.incrementAndGet();assertEquals("content",uri.getScheme());if(blocked){entered.countDown();boolean done=false;while(!done)try{done=release.await(5,TimeUnit.SECONDS);if(!done)throw new IOException("Synthetic timeout");}catch(InterruptedException ignored){}}
            if(failure!=null)throw failure;return new ByteArrayInputStream(bytes);
        };
        File[] files=directory().listFiles();if(files!=null)for(File file:files)assertTrue(file.delete());
    }
    @After public void after()throws Exception{release.countDown();if(controller!=null)controller.pause().stop().destroy();NativeBackupInspectorActivity.source=previous;NativeBackupInspectorActivity.Preservation.worker.submit(()->{}).get(5,TimeUnit.SECONDS);NativeBackupInspectorActivity.Preservation.store=previousStore;NativeBackupInspectorActivity.Preservation.operation=null;idle();}
    private File directory(){return new File(RuntimeEnvironment.getApplication().getCacheDir(),"native-backup-inspection");}
    private void launch(){controller=Robolectric.buildActivity(NativeBackupInspectorActivity.class).setup();activity=controller.get();idle();}
    private ShadowActivity.IntentForResult choose(){click("选择本机备份文件");ShadowActivity.IntentForResult result=Shadows.shadowOf(activity).getNextStartedActivityForResult();assertNotNull(result);return result;}
    private void deliver(ShadowActivity.IntentForResult picker){activity.onActivityResult(picker.requestCode,Activity.RESULT_OK,new Intent().setData(Uri.parse("content://synthetic-backups/only.json")));}
    private void read()throws Exception{deliver(choose());await(()->button("选择要查看的正文").isEnabled());}
    private Bundle recreate(){Bundle saved=new Bundle();controller.pause().saveInstanceState(saved).stop().destroy();controller=Robolectric.buildActivity(NativeBackupInspectorActivity.class).create(saved).start().restoreInstanceState(saved).resume().visible();activity=controller.get();idle();return saved;}
    @Test public void openingIsNativeAndNeverReadsOrCreatesLiveDatabase(){
        launch();assertEquals(0,reads.get());assertNull(first(activity.getWindow().getDecorView(),WebView.class));assertNotNull(first(activity.getWindow().getDecorView(),ScrollView.class));assertFalse(button("选择要查看的正文").isEnabled());assertFalse(button("复制所选正文").isEnabled());assertFalse(activity.getDatabasePath("haoduoyu-offline.db").exists());assertTrue(all().contains("非完整 App 备份"));assertTrue(all().contains("40 MiB"));assertNull(Shadows.shadowOf(activity).getNextStartedActivity());
    }
    @Test public void pickerIsExplicitOpenDocumentSingleReadOnlyAndNoTextPayload(){
        launch();ShadowActivity.IntentForResult picker=choose();assertEquals(Intent.ACTION_OPEN_DOCUMENT,picker.intent.getAction());assertEquals("application/json",picker.intent.getType());assertTrue(picker.intent.getCategories().contains(Intent.CATEGORY_OPENABLE));assertEquals(0,picker.intent.getFlags()&Intent.FLAG_GRANT_WRITE_URI_PERMISSION);assertEquals(0,picker.intent.getFlags()&Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);assertNull(picker.intent.getData());assertNull(picker.intent.getStringExtra(Intent.EXTRA_TEXT));assertEquals(0,reads.get());
    }
    @Test public void acceptedFileShowsMetadataAndOnlySelectedFullBodyCanCopy()throws Exception{
        launch();read();assertEquals(1,reads.get());assertTrue(all().contains("synthetic-account"));assertTrue(all().contains("实体 1 项"));assertFalse(all().contains("合成正文"));assertFalse(button("复制所选正文").isEnabled());
        select(0);assertTrue(all().contains("合成正文🐟\n第二行"));click("复制所选正文");ClipboardManager clipboard=(ClipboardManager)activity.getSystemService(Context.CLIPBOARD_SERVICE);assertEquals("合成正文🐟\n第二行",clipboard.getPrimaryClip().getItemAt(0).getText().toString());assertTrue(clipboard.getPrimaryClipDescription().getExtras().getBoolean("android.content.extra.IS_SENSITIVE"));assertFalse(activity.getDatabasePath("haoduoyu-offline.db").exists());
    }
    @Test public void emptyDraftIsExplicitAndCopiesEmptyString()throws Exception{
        launch();read();select(1);assertTrue(all().contains("明确空文本"));assertTrue(button("复制所选正文").isEnabled());click("复制所选正文");ClipboardManager clipboard=(ClipboardManager)activity.getSystemService(Context.CLIPBOARD_SERVICE);assertEquals("",clipboard.getPrimaryClip().getItemAt(0).getText().toString());
    }
    @Test public void cancellationCleansRequestAndNeverReads()throws Exception{
        launch();ShadowActivity.IntentForResult picker=choose();String token=field("token",String.class);assertTrue(new File(directory(),token+".pending").isFile());activity.onActivityResult(picker.requestCode,Activity.RESULT_CANCELED,null);assertEquals(0,reads.get());assertEquals("",field("token",String.class));assertEquals(0,directory().list().length);assertTrue(all().contains("已取消文件选择"));
    }
    @Test public void unexpectedUriAndUnsolicitedResultNeverRead()throws Exception{
        launch();activity.onActivityResult(4201,Activity.RESULT_OK,new Intent().setData(Uri.parse("content://synthetic-backups/unsolicited")));assertEquals(0,reads.get());ShadowActivity.IntentForResult picker=choose();activity.onActivityResult(picker.requestCode,Activity.RESULT_OK,new Intent().setData(Uri.parse("file:///synthetic.json")));assertEquals(0,reads.get());assertEquals("",field("token",String.class));assertTrue(all().contains("请选择一个系统 content 文件"));
    }
    @Test public void fileFormatErrorsDoNotDisplaySuccessOrPartialContent()throws Exception{
        bytes="{\"format\":\"haoduoyu-native-backup\",\"version\":2}".getBytes(StandardCharsets.UTF_8);launch();deliver(choose());await(()->all().contains("检查未完成"));assertFalse(button("选择要查看的正文").isEnabled());assertEquals("",field("token",String.class));assertEquals(0,directory().list().length);assertFalse(all().contains("所选文件格式／结构可读"));controller.pause().resume();idle();assertEquals(1,reads.get());
    }
    @Test public void permissionFailureMessageCannotLeakProviderSecrets()throws Exception{
        failure=new SecurityException("SYNTHETIC-COOKIE-SECRET content://private/path");launch();deliver(choose());await(()->all().contains("检查未完成"));assertTrue(all().contains("权限已失效"));assertFalse(all().contains("SYNTHETIC-COOKIE-SECRET"));assertEquals(1,reads.get());assertFalse(button("选择要查看的正文").isEnabled());
    }
    @Test public void readyRotationContainsOnlyTokenAndNeverReopensOriginal()throws Exception{
        launch();read();select(0);String token=field("token",String.class);Bundle saved=recreate();assertEquals(token,saved.getString("backup_inspection_token"));assertFalse(saved.toString().contains("合成正文"));assertFalse(saved.toString().contains("synthetic-account"));assertFalse(saved.toString().contains("content://"));await(()->button("选择要查看的正文").isEnabled());assertEquals(1,reads.get());assertTrue(all().contains("已重新显示独立只读副本"));assertFalse(all().contains("合成正文"));
    }
    @Test public void pickerRotationUsesOnlyPendingTokenAndAcceptsOneResult()throws Exception{
        launch();ShadowActivity.IntentForResult picker=choose();String token=field("token",String.class);Bundle saved=recreate();assertEquals(token,saved.getString("backup_inspection_token"));assertEquals(0,reads.get());assertFalse(button("选择本机备份文件").isEnabled());deliver(picker);await(()->button("选择要查看的正文").isEnabled());deliver(picker);idle();assertEquals(1,reads.get());assertTrue(all().contains("文件选择结果已失效"));
    }
    @Test public void resultBeforeResumeReadsOnlyWhenResumed()throws Exception{
        launch();ShadowActivity.IntentForResult picker=choose();controller.pause();deliver(picker);assertEquals(0,reads.get());controller.resume();await(()->button("选择要查看的正文").isEnabled());assertEquals(1,reads.get());
    }
    @Test public void pausedLateReadIsDiscardedAndResumeDoesNotRepeat()throws Exception{
        blocked=true;launch();deliver(choose());assertTrue(entered.await(3,TimeUnit.SECONDS));controller.pause();release.countDown();field("reader",ExecutorService.class).submit(()->{}).get(5,TimeUnit.SECONDS);idle();controller.resume();idle();assertEquals(1,reads.get());assertEquals("",field("token",String.class));assertFalse(button("选择要查看的正文").isEnabled());assertEquals(0,directory().list().length);assertTrue(all().contains("检查已暂停并取消"));
    }
    @Test public void rotationDuringReadCancelsWithoutSavingUriOrBody()throws Exception{
        blocked=true;launch();deliver(choose());assertTrue(entered.await(3,TimeUnit.SECONDS));ExecutorService old=field("reader",ExecutorService.class);Bundle saved=recreate();release.countDown();await(old::isTerminated);assertEquals("",saved.getString("backup_inspection_token"));assertEquals(1,reads.get());assertFalse(button("选择要查看的正文").isEnabled());assertFalse(saved.toString().contains("content://"));assertEquals(0,directory().list().length);
    }
    @Test public void finishingBeforeLateReadCannotDisplayOrRetainCopy()throws Exception{
        blocked=true;launch();deliver(choose());assertTrue(entered.await(3,TimeUnit.SECONDS));activity.finish();release.countDown();field("reader",ExecutorService.class).submit(()->{}).get(5,TimeUnit.SECONDS);idle();assertFalse(button("选择要查看的正文").isEnabled());assertEquals(0,directory().list().length);
    }
    @Test public void corruptedPrivateCopyFailsClosedWithoutExternalReread()throws Exception{
        launch();read();String token=field("token",String.class);Files.write(new File(directory(),token+".copy").toPath(),new byte[]{1,2,3});recreate();await(()->all().contains("私有只读副本损坏"));assertEquals(1,reads.get());assertFalse(button("选择要查看的正文").isEnabled());assertEquals(0,directory().list().length);
    }
    @Test public void expiredCopyOnResumeIsCleanedAndNeverReadAgain()throws Exception{
        launch();read();String token=field("token",String.class);controller.pause();try(RandomAccessFile file=new RandomAccessFile(new File(directory(),token+".copy"),"rw")){file.seek(4);file.writeLong(System.currentTimeMillis()-NativeBackupInspectionFiles.TTL_MILLIS-10000);}
        controller.resume();idle();assertTrue(all().contains("已过期或失效"));assertEquals(1,reads.get());assertFalse(button("选择要查看的正文").isEnabled());assertEquals(0,directory().list().length);
    }
    @Test public void explicitClearDeletesReadyCopyAndSelectedBody()throws Exception{
        launch();read();select(0);click("取消检查并清理副本");assertFalse(all().contains("合成正文"));assertFalse(all().contains("synthetic-account"));assertFalse(button("复制所选正文").isEnabled());assertEquals(0,directory().list().length);assertEquals(1,reads.get());
    }
    @Test public void longBodyIsPagedWithoutUnicodeLossAndClipboardContainsOnlyCurrentSegment()throws Exception{
        StringBuilder value=new StringBuilder();for(int i=0;i<4095;i++)value.append('a');value.append("🐟");for(int i=0;i<10000;i++)value.append('文');value.append("\n末尾😀");String original=value.toString();
        org.json.JSONObject fixture=new org.json.JSONObject(new String(valid(),StandardCharsets.UTF_8));fixture.getJSONObject("state").getJSONObject("entities").getJSONObject("a").getJSONObject("local").put("text",original);bytes=fixture.toString().getBytes(StandardCharsets.UTF_8);
        launch();read();select(0);assertTrue(all().contains("第 1 / 4 段"));StringBuilder reconstructed=new StringBuilder();
        do{String part=field("body",TextView.class).getText().toString();assertTrue(part.length()<=NativeBackupInspectorActivity.PAGE_CHARS);assertFalse(Character.isHighSurrogate(part.charAt(part.length()-1)));assertFalse(Character.isLowSurrogate(part.charAt(0)));reconstructed.append(part);
            click("复制当前段正文");ClipboardManager clipboard=(ClipboardManager)activity.getSystemService(Context.CLIPBOARD_SERVICE);assertEquals(part,clipboard.getPrimaryClip().getItemAt(0).getText().toString());assertTrue(org.robolectric.shadows.ShadowToast.getTextOfLatestToast().contains("不是完整正文"));
            if(!button("下一段").isEnabled())break;click("下一段");
        }while(true);
        assertEquals(original,reconstructed.toString());click("上一段");assertTrue(all().contains("第 3 / 4 段"));assertTrue(all().contains("复制仅含当前段"));
    }
    private File retainedDirectory(){return new File(RuntimeEnvironment.getApplication().getFilesDir(),"native-recovered-text");}
    private static void remove(File file)throws IOException{if(!file.exists())return;if(file.isDirectory()){File[] children=file.listFiles();if(children!=null)for(File child:children)remove(child);}if(!file.delete())throw new IOException("Synthetic cleanup failed");}
    private AlertDialog confirmation(){click("保留完整正文副本");AlertDialog dialog=ShadowAlertDialog.getLatestAlertDialog();assertNotNull(dialog);return dialog;}
    private void confirm(){confirmation().getButton(AlertDialog.BUTTON_POSITIVE).performClick();idle();}
    private void completeSave()throws Exception{idle();NativeBackupInspectorActivity.Preservation.worker.submit(()->{}).get(5,TimeUnit.SECONDS);Shadows.shadowOf(Looper.getMainLooper()).idleFor(150,TimeUnit.MILLISECONDS);}
    private void body(String value)throws Exception{org.json.JSONObject fixture=new org.json.JSONObject(new String(valid(),StandardCharsets.UTF_8));fixture.getJSONObject("state").getJSONObject("entities").getJSONObject("a").getJSONObject("local").put("text",value);bytes=fixture.toString().getBytes(StandardCharsets.UTF_8);}
    @Test public void fullBodyPreservationRequiresExplicitConfirmationAndCancelDoesNothing()throws Exception{
        launch();read();select(0);assertTrue(button("保留完整正文副本").isEnabled());assertTrue(NativeRecoveredTextStore.list(retainedDirectory()).entries().isEmpty());
        AlertDialog dialog=confirmation();assertTrue(Shadows.shadowOf(dialog).getMessage().toString().contains("不是当前 4096"));dialog.getButton(AlertDialog.BUTTON_NEGATIVE).performClick();completeSave();assertTrue(NativeRecoveredTextStore.list(retainedDirectory()).entries().isEmpty());assertNull(NativeBackupInspectorActivity.Preservation.operation);
    }
    @Test public void preservationKeepsEntireLongBodyNotSelectedSegmentAndIsOffMainThread()throws Exception{
        String original=String.join("",java.util.Collections.nCopies(20000,"正文🐟"));body(original);
        AtomicInteger saves=new AtomicInteger();NativeBackupInspectorActivity.Preservation.store=new NativeBackupInspectorActivity.Preservation.Store(){
            public NativeRecoveredText save(File directory,String id,NativeBackupInspection source,int index)throws IOException{assertNotEquals(Looper.getMainLooper(),Looper.myLooper());saves.incrementAndGet();return previousStore.save(directory,id,source,index);}
            public NativeRecoveredText read(File directory,String id)throws IOException{return previousStore.read(directory,id);}
        };
        launch();read();select(0);click("下一段");AlertDialog dialog=confirmation();String message=Shadows.shadowOf(dialog).getMessage().toString();assertTrue(message.contains(original.length()+" 个 UTF-16"));assertTrue(message.length()<600);dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick();completeSave();
        assertEquals(1,saves.get());assertTrue(NativeBackupInspectorActivity.Preservation.operation.verified);String id=NativeBackupInspectorActivity.Preservation.operation.id;assertEquals(original,NativeRecoveredTextStore.read(retainedDirectory(),id).body());assertTrue(all().contains("已核验并保留完整正文"));assertFalse(button("保留完整正文副本").isEnabled());assertFalse(activity.getDatabasePath("haoduoyu-offline.db").exists());
        Bundle saved=recreate();assertFalse(saved.toString().contains("正文🐟"));assertFalse(saved.toString().contains("content://"));completeSave();assertEquals(1,saves.get());
    }
    @Test public void explicitEmptyTextCanBePreservedButNullCannot()throws Exception{
        org.json.JSONObject fixture=new org.json.JSONObject(new String(valid(),StandardCharsets.UTF_8));fixture.getJSONObject("state").getJSONObject("entities").getJSONObject("a").getJSONObject("local").put("text",org.json.JSONObject.NULL);bytes=fixture.toString().getBytes(StandardCharsets.UTF_8);
        launch();read();select(0);assertFalse(button("保留完整正文副本").isEnabled());select(1);confirm();completeSave();assertEquals("",NativeRecoveredTextStore.read(retainedDirectory(),NativeBackupInspectorActivity.Preservation.operation.id).body());
    }
    @Test public void oldConfirmationCannotSaveChangedSelectionOrExpiredSource()throws Exception{
        launch();read();select(0);AlertDialog old=confirmation();select(1);old.getButton(AlertDialog.BUTTON_POSITIVE).performClick();completeSave();assertTrue(NativeRecoveredTextStore.list(retainedDirectory()).entries().isEmpty());
        select(0);AlertDialog expired=confirmation();String token=field("token",String.class);try(RandomAccessFile file=new RandomAccessFile(new File(directory(),token+".copy"),"rw")){file.seek(4);file.writeLong(System.currentTimeMillis()-NativeBackupInspectionFiles.TTL_MILLIS-10000);}
        expired.getButton(AlertDialog.BUTTON_POSITIVE).performClick();completeSave();assertTrue(NativeRecoveredTextStore.list(retainedDirectory()).entries().isEmpty());assertNull(NativeBackupInspectorActivity.Preservation.operation);
    }
    @Test public void duplicatePositiveCallbacksAndRotationUseExactlyOneStableId()throws Exception{
        CountDownLatch saving=new CountDownLatch(1),finish=new CountDownLatch(1);AtomicInteger saves=new AtomicInteger();java.util.List<String> ids=new java.util.concurrent.CopyOnWriteArrayList<>();
        NativeBackupInspectorActivity.Preservation.store=new NativeBackupInspectorActivity.Preservation.Store(){
            public NativeRecoveredText save(File directory,String id,NativeBackupInspection source,int index)throws IOException{saves.incrementAndGet();ids.add(id);saving.countDown();try{if(!finish.await(5,TimeUnit.SECONDS))throw new IOException("Synthetic timeout");}catch(InterruptedException interrupted){throw new IOException(interrupted);}return previousStore.save(directory,id,source,index);}
            public NativeRecoveredText read(File directory,String id)throws IOException{return previousStore.read(directory,id);}
        };
        launch();read();select(0);AlertDialog dialog=confirmation();Button positive=dialog.getButton(AlertDialog.BUTTON_POSITIVE);positive.performClick();positive.performClick();idle();assertTrue(saving.await(3,TimeUnit.SECONDS));String id=NativeBackupInspectorActivity.Preservation.operation.id;Bundle state=recreate();assertFalse(state.toString().contains("合成正文"));assertEquals(id,NativeBackupInspectorActivity.Preservation.operation.id);finish.countDown();completeSave();assertEquals(1,saves.get());assertEquals(id,ids.get(0));assertEquals(1,NativeRecoveredTextStore.list(retainedDirectory()).entries().size());assertTrue(all().contains("已核验并保留完整正文"));
    }
    @Test public void inspectionClearAndTtlExpiryNeverDeleteRetainedUserCopy()throws Exception{
        launch();read();select(0);confirm();completeSave();String id=NativeBackupInspectorActivity.Preservation.operation.id;String token=field("token",String.class);
        controller.pause();try(RandomAccessFile file=new RandomAccessFile(new File(directory(),token+".copy"),"rw")){file.seek(4);file.writeLong(System.currentTimeMillis()-NativeBackupInspectionFiles.TTL_MILLIS-10000);}controller.resume();idle();assertNotNull(NativeRecoveredTextStore.read(retainedDirectory(),id));
        click("取消检查并清理副本");activity.finish();controller.pause().stop().destroy();controller=null;assertEquals("合成正文🐟\n第二行",NativeRecoveredTextStore.read(retainedDirectory(),id).body());
    }
    @Test public void pauseDuringSaveKeepsResultSeparateAndResumeOnlyShowsSameId()throws Exception{
        CountDownLatch saving=new CountDownLatch(1),finish=new CountDownLatch(1);AtomicInteger saves=new AtomicInteger();
        NativeBackupInspectorActivity.Preservation.store=new NativeBackupInspectorActivity.Preservation.Store(){
            public NativeRecoveredText save(File directory,String id,NativeBackupInspection source,int index)throws IOException{saves.incrementAndGet();saving.countDown();try{finish.await(5,TimeUnit.SECONDS);}catch(InterruptedException e){throw new IOException(e);}return previousStore.save(directory,id,source,index);}
            public NativeRecoveredText read(File directory,String id)throws IOException{return previousStore.read(directory,id);}
        };
        launch();read();select(0);confirm();assertTrue(saving.await(3,TimeUnit.SECONDS));click("取消检查并清理副本");controller.pause();String status=field("preservationStatus",TextView.class).getText().toString();finish.countDown();completeSave();assertEquals(status,field("preservationStatus",TextView.class).getText().toString());controller.resume();idle();assertEquals(1,saves.get());assertTrue(all().contains("已核验并保留完整正文"));assertEquals(1,NativeRecoveredTextStore.list(retainedDirectory()).entries().size());assertFalse(all().contains("合成正文"));
    }
    @Test public void exceptionAfterCommitIsReadBackInsteadOfReportedAsFailureOrReplayed()throws Exception{
        AtomicInteger saves=new AtomicInteger();NativeBackupInspectorActivity.Preservation.store=new NativeBackupInspectorActivity.Preservation.Store(){
            public NativeRecoveredText save(File directory,String id,NativeBackupInspection source,int index)throws IOException{saves.incrementAndGet();previousStore.save(directory,id,source,index);throw new IOException("SECRET_AFTER_COMMIT");}
            public NativeRecoveredText read(File directory,String id)throws IOException{return previousStore.read(directory,id);}
        };
        launch();read();select(0);confirm();completeSave();assertTrue(NativeBackupInspectorActivity.Preservation.operation.verified);assertFalse(all().contains("SECRET_AFTER_COMMIT"));click("仅核验上次保留结果");completeSave();assertEquals(1,saves.get());
    }
    @Test public void partialWriteAndProcessUnknownOnlyVerifyOriginalIdWithoutReplay()throws Exception{
        AtomicInteger saves=new AtomicInteger();NativeBackupInspectorActivity.Preservation.store=new NativeBackupInspectorActivity.Preservation.Store(){
            public NativeRecoveredText save(File directory,String id,NativeBackupInspection source,int index)throws IOException{saves.incrementAndGet();assertTrue(directory.mkdirs()||directory.isDirectory());Files.write(new File(directory,"."+id+".pending").toPath(),"PARTIAL_PRIVATE".getBytes(StandardCharsets.UTF_8));throw new IOException("SECRET_ERROR");}
            public NativeRecoveredText read(File directory,String id)throws IOException{return previousStore.read(directory,id);}
        };
        launch();read();select(0);confirm();completeSave();String id=NativeBackupInspectorActivity.Preservation.operation.id;assertTrue(all().contains("尚未核实"));assertFalse(all().contains("SECRET_ERROR"));assertFalse(button("保留完整正文副本").isEnabled());NativeBackupInspectorActivity.Preservation.operation=null;recreate();completeSave();assertEquals(id,NativeBackupInspectorActivity.Preservation.operation.id);assertEquals(1,saves.get());click("仅核验上次保留结果");completeSave();assertEquals(1,saves.get());assertTrue(new File(retainedDirectory(),"."+id+".pending").exists());assertFalse(all().contains("PARTIAL_PRIVATE"));
    }
    @Test public void fullCapacityCannotProduceSuccessAndNeverAutomaticallyRetries()throws Exception{
        File dir=retainedDirectory();assertTrue(dir.mkdirs()||dir.isDirectory());try(RandomAccessFile file=new RandomAccessFile(new File(dir,"capacity-fixture"),"rw")){file.setLength(NativeRecoveredTextStore.MAX_TOTAL_BYTES);}
        launch();read();select(0);confirm();completeSave();String id=NativeBackupInspectorActivity.Preservation.operation.id;assertFalse(NativeBackupInspectorActivity.Preservation.operation.verified);assertTrue(all().contains("容量不足"));assertFalse(new File(dir,id+".json").exists());click("仅核验上次保留结果");completeSave();assertEquals(id,NativeBackupInspectorActivity.Preservation.operation.id);assertFalse(new File(dir,id+".json").exists());
    }
    @Test public void corruptedResultRemainsUnknownAndDoesNotStartAnotherSave()throws Exception{
        launch();read();select(0);confirm();completeSave();String id=NativeBackupInspectorActivity.Preservation.operation.id;Files.write(new File(retainedDirectory(),id+".json").toPath(),"CORRUPT_PRIVATE".getBytes(StandardCharsets.UTF_8));click("仅核验上次保留结果");completeSave();assertFalse(NativeBackupInspectorActivity.Preservation.operation.verified);assertTrue(all().contains("尚未核实"));assertFalse(all().contains("CORRUPT_PRIVATE"));select(1);assertTrue(button("保留完整正文副本").isEnabled());
    }
    @Test public void lostProcessResultWithCommittedCopyRecoversByIdWithoutNewSave()throws Exception{
        launch();read();select(0);confirm();completeSave();String id=NativeBackupInspectorActivity.Preservation.operation.id;NativeBackupInspectorActivity.Preservation.operation=null;recreate();completeSave();assertEquals(id,NativeBackupInspectorActivity.Preservation.operation.id);assertTrue(NativeBackupInspectorActivity.Preservation.operation.verified);assertEquals(1,NativeRecoveredTextStore.list(retainedDirectory()).entries().size());
    }
    @Test public void corruptActionReceiptFailsClosedWithoutLeakingRawStoredValue()throws Exception{
        RuntimeEnvironment.getApplication().getSharedPreferences(NativeBackupInspectorActivity.Preservation.PREFERENCES,Context.MODE_PRIVATE).edit().putString("id","SECRET_BAD_ID").putString("binding","PRIVATE_BINDING").commit();launch();read();select(0);assertFalse(button("保留完整正文副本").isEnabled());assertFalse(all().contains("SECRET_BAD_ID"));assertFalse(all().contains("PRIVATE_BINDING"));assertTrue(all().contains("上次保留记录无法核验"));
    }
    @Test public void explicitDifferentBodyCanContinueAfterUnknownWhileOriginalReceiptStaysAvailable()throws Exception{
        NativeBackupInspectorActivity.Preservation.store=new NativeBackupInspectorActivity.Preservation.Store(){
            public NativeRecoveredText save(File directory,String id,NativeBackupInspection source,int index)throws IOException{throw new IOException("Synthetic pre-write error");}
            public NativeRecoveredText read(File directory,String id)throws IOException{return previousStore.read(directory,id);}
        };
        launch();read();select(0);confirm();completeSave();String unresolved=NativeBackupInspectorActivity.Preservation.operation.id;
        assertFalse(button("保留完整正文副本").isEnabled());select(1);assertTrue(button("保留完整正文副本").isEnabled());NativeBackupInspectorActivity.Preservation.store=previousStore;confirm();completeSave();String successful=NativeBackupInspectorActivity.Preservation.operation.id;
        assertNotEquals(unresolved,successful);assertTrue(NativeBackupInspectorActivity.Preservation.operation.verified);assertTrue(NativeBackupInspectorActivity.Preservation.receipts(activity).contains("history:"+unresolved));
        select(0);click("选择保留记录核验");AlertDialog dialog=ShadowAlertDialog.getLatestAlertDialog();dialog.getListView().performItemClick(null,0,0);completeSave();assertEquals(unresolved,NativeBackupInspectorActivity.Preservation.operation.id);assertFalse(NativeBackupInspectorActivity.Preservation.operation.verified);assertEquals(1,NativeRecoveredTextStore.list(retainedDirectory()).entries().size());
    }
    @Test public void freedCapacityRequiresReadOnlyCheckThenExplicitSameIdConfirmation()throws Exception{
        File dir=retainedDirectory();assertTrue(dir.mkdirs()||dir.isDirectory());File capacity=new File(dir,"capacity-fixture");try(RandomAccessFile file=new RandomAccessFile(capacity,"rw")){file.setLength(NativeRecoveredTextStore.MAX_TOTAL_BYTES);}
        launch();read();select(0);confirm();completeSave();String id=NativeBackupInspectorActivity.Preservation.operation.id;assertFalse(button("沿用原编号重新确认保留").isEnabled());assertTrue(capacity.delete());
        controller.pause().resume();completeSave();assertTrue(NativeRecoveredTextStore.list(dir).entries().isEmpty());assertFalse(button("沿用原编号重新确认保留").isEnabled());
        click("仅核验上次保留结果");completeSave();assertTrue(button("沿用原编号重新确认保留").isEnabled());assertTrue(NativeRecoveredTextStore.list(dir).entries().isEmpty());
        click("沿用原编号重新确认保留");AlertDialog dialog=ShadowAlertDialog.getLatestAlertDialog();assertTrue(Shadows.shadowOf(dialog).getMessage().toString().contains(id));assertTrue(Shadows.shadowOf(dialog).getMessage().toString().contains("不生成新编号"));Button positive=dialog.getButton(AlertDialog.BUTTON_POSITIVE);positive.performClick();positive.performClick();completeSave();assertEquals(id,NativeBackupInspectorActivity.Preservation.operation.id);assertTrue(NativeBackupInspectorActivity.Preservation.operation.verified);assertEquals(1,NativeRecoveredTextStore.list(dir).entries().size());
    }
    @Test public void explicitSameIdRetryNeverOverwritesOrReplaysPartialStoreRecord()throws Exception{
        NativeBackupInspectorActivity.Preservation.store=new NativeBackupInspectorActivity.Preservation.Store(){
            public NativeRecoveredText save(File directory,String id,NativeBackupInspection source,int index)throws IOException{assertTrue(directory.mkdirs()||directory.isDirectory());Files.write(new File(directory,"."+id+".pending").toPath(),"PARTIAL_KEEP".getBytes(StandardCharsets.UTF_8));throw new IOException("Synthetic interruption");}
            public NativeRecoveredText read(File directory,String id)throws IOException{return previousStore.read(directory,id);}
        };
        launch();read();select(0);confirm();completeSave();String id=NativeBackupInspectorActivity.Preservation.operation.id;NativeBackupInspectorActivity.Preservation.store=previousStore;click("仅核验上次保留结果");completeSave();click("沿用原编号重新确认保留");ShadowAlertDialog.getLatestAlertDialog().getButton(AlertDialog.BUTTON_POSITIVE).performClick();completeSave();assertEquals(id,NativeBackupInspectorActivity.Preservation.operation.id);assertFalse(NativeBackupInspectorActivity.Preservation.operation.verified);assertFalse(button("沿用原编号重新确认保留").isEnabled());assertEquals("PARTIAL_KEEP",new String(Files.readAllBytes(new File(retainedDirectory(),"."+id+".pending").toPath()),StandardCharsets.UTF_8));assertFalse(new File(retainedDirectory(),id+".json").exists());
    }
    @Test public void sameIdRetryConfirmationRejectsChangedSelection()throws Exception{
        NativeBackupInspectorActivity.Preservation.store=new NativeBackupInspectorActivity.Preservation.Store(){
            public NativeRecoveredText save(File directory,String id,NativeBackupInspection source,int index)throws IOException{throw new IOException("Synthetic failure");}
            public NativeRecoveredText read(File directory,String id)throws IOException{return previousStore.read(directory,id);}
        };
        launch();read();select(0);confirm();completeSave();String id=NativeBackupInspectorActivity.Preservation.operation.id;NativeBackupInspectorActivity.Preservation.store=previousStore;click("仅核验上次保留结果");completeSave();click("沿用原编号重新确认保留");AlertDialog old=ShadowAlertDialog.getLatestAlertDialog();select(1);old.getButton(AlertDialog.BUTTON_POSITIVE).performClick();completeSave();assertEquals(id,NativeBackupInspectorActivity.Preservation.operation.id);assertFalse(new File(retainedDirectory(),id+".json").exists());
    }
    @Test public void actionReceiptCommitFailureStartsNoWriteAndCanRecoverWithExplicitSameIdRetry()throws Exception{
        launch();read();select(0);final android.content.SharedPreferences actual=NativeBackupInspectorActivity.Preservation.receipts(activity);
        final android.content.SharedPreferences.Editor realEditor=actual.edit();
        final android.content.SharedPreferences.Editor editor=(android.content.SharedPreferences.Editor)java.lang.reflect.Proxy.newProxyInstance(getClass().getClassLoader(),new Class<?>[]{android.content.SharedPreferences.Editor.class},(proxy,method,args)->{
            if(method.getName().equals("commit"))return false;Object result=method.invoke(realEditor,args);return result instanceof android.content.SharedPreferences.Editor?proxy:result;
        });
        final android.content.SharedPreferences failing=(android.content.SharedPreferences)java.lang.reflect.Proxy.newProxyInstance(getClass().getClassLoader(),new Class<?>[]{android.content.SharedPreferences.class},(proxy,method,args)->method.getName().equals("edit")?editor:method.invoke(actual,args));
        Context context=new android.content.ContextWrapper(activity.getApplicationContext()){@Override public android.content.SharedPreferences getSharedPreferences(String name,int mode){return failing;}};
        NativeBackupInspectorActivity.Preservation.start(context,directory(),field("token",String.class),field("inspection",NativeBackupInspection.class),0);completeSave();String id=NativeBackupInspectorActivity.Preservation.operation.id;
        assertTrue(NativeBackupInspectorActivity.Preservation.operation.message.contains("没有开始写入正文"));assertFalse(actual.contains("id"));assertTrue(NativeRecoveredTextStore.list(retainedDirectory()).entries().isEmpty());controller.pause().resume();idle();
        click("仅核验上次保留结果");completeSave();click("沿用原编号重新确认保留");ShadowAlertDialog.getLatestAlertDialog().getButton(AlertDialog.BUTTON_POSITIVE).performClick();completeSave();assertEquals(id,NativeBackupInspectorActivity.Preservation.operation.id);assertTrue(NativeBackupInspectorActivity.Preservation.operation.verified);assertEquals(id,actual.getString("id",""));assertEquals(1,NativeRecoveredTextStore.list(retainedDirectory()).entries().size());
    }
    @Test public void wrongTypeActionReceiptFailsClosedWithoutClassCastCrash()throws Exception{
        RuntimeEnvironment.getApplication().getSharedPreferences(NativeBackupInspectorActivity.Preservation.PREFERENCES,Context.MODE_PRIVATE).edit().putLong("id",1234).putBoolean("binding",true).commit();launch();read();select(0);assertTrue(all().contains("上次保留记录无法核验"));assertFalse(button("保留完整正文副本").isEnabled());assertFalse(button("沿用原编号重新确认保留").isEnabled());
    }
    @Test public void unknownAThenSuccessfulBThenAOnlyUsesOriginalHistoryId()throws Exception{
        AtomicInteger saves=new AtomicInteger(),failA=new AtomicInteger(1);java.util.List<String> ids=new java.util.concurrent.CopyOnWriteArrayList<>();
        NativeBackupInspectorActivity.Preservation.store=new NativeBackupInspectorActivity.Preservation.Store(){
            public NativeRecoveredText save(File directory,String id,NativeBackupInspection source,int index)throws IOException{saves.incrementAndGet();ids.add(id);if(index==0&&failA.getAndDecrement()>0)throw new IOException("Synthetic unknown A");return previousStore.save(directory,id,source,index);}
            public NativeRecoveredText read(File directory,String id)throws IOException{return previousStore.read(directory,id);}
        };
        launch();read();select(0);confirm();completeSave();String a=NativeBackupInspectorActivity.Preservation.operation.id;select(1);confirm();completeSave();String b=NativeBackupInspectorActivity.Preservation.operation.id;
        select(0);assertFalse(button("保留完整正文副本").isEnabled());assertTrue(all().contains(a));assertTrue(all().contains("当前选中正文已有保留记录"));click("保留完整正文副本");completeSave();assertEquals(2,saves.get());assertEquals(b,NativeBackupInspectorActivity.Preservation.operation.id);
        click("选择保留记录核验");AlertDialog dialog=ShadowAlertDialog.getLatestAlertDialog();assertEquals(1,dialog.getListView().getAdapter().getCount());assertEquals(a,dialog.getListView().getAdapter().getItem(0));dialog.getListView().performItemClick(null,0,0);completeSave();assertEquals(a,NativeBackupInspectorActivity.Preservation.operation.id);assertFalse(NativeBackupInspectorActivity.Preservation.operation.verified);assertEquals(2,saves.get());
        click("沿用原编号重新确认保留");ShadowAlertDialog.getLatestAlertDialog().getButton(AlertDialog.BUTTON_POSITIVE).performClick();completeSave();assertEquals(a,NativeBackupInspectorActivity.Preservation.operation.id);assertTrue(NativeBackupInspectorActivity.Preservation.operation.verified);assertEquals(java.util.Arrays.asList(a,b,a),ids);assertEquals(2,NativeRecoveredTextStore.list(retainedDirectory()).entries().size());
    }
    @Test public void successfulAThenBThenANeverGeneratesAnotherIdOrSave()throws Exception{
        AtomicInteger saves=new AtomicInteger();NativeBackupInspectorActivity.Preservation.store=new NativeBackupInspectorActivity.Preservation.Store(){
            public NativeRecoveredText save(File directory,String id,NativeBackupInspection source,int index)throws IOException{saves.incrementAndGet();return previousStore.save(directory,id,source,index);}
            public NativeRecoveredText read(File directory,String id)throws IOException{return previousStore.read(directory,id);}
        };
        launch();read();select(0);confirm();completeSave();String a=NativeBackupInspectorActivity.Preservation.operation.id;select(1);confirm();completeSave();String b=NativeBackupInspectorActivity.Preservation.operation.id;select(0);assertFalse(button("保留完整正文副本").isEnabled());
        NativeBackupInspectorActivity.Preservation.start(activity.getApplicationContext(),directory(),field("token",String.class),field("inspection",NativeBackupInspection.class),0);completeSave();assertEquals(b,NativeBackupInspectorActivity.Preservation.operation.id);assertEquals(2,saves.get());
        click("选择保留记录核验");ShadowAlertDialog.getLatestAlertDialog().getListView().performItemClick(null,0,0);completeSave();assertEquals(a,NativeBackupInspectorActivity.Preservation.operation.id);assertTrue(NativeBackupInspectorActivity.Preservation.operation.verified);assertFalse(button("沿用原编号重新确认保留").isEnabled());assertEquals(2,saves.get());assertEquals(2,NativeRecoveredTextStore.list(retainedDirectory()).entries().size());
    }
    @Test public void processRestoreOfLatestBStillBlocksNewIdForEarlierUnknownA()throws Exception{
        AtomicInteger saves=new AtomicInteger();NativeBackupInspectorActivity.Preservation.store=new NativeBackupInspectorActivity.Preservation.Store(){
            public NativeRecoveredText save(File directory,String id,NativeBackupInspection source,int index)throws IOException{saves.incrementAndGet();if(index==0)throw new IOException("Synthetic unknown A");return previousStore.save(directory,id,source,index);}
            public NativeRecoveredText read(File directory,String id)throws IOException{return previousStore.read(directory,id);}
        };
        launch();read();select(0);confirm();completeSave();String a=NativeBackupInspectorActivity.Preservation.operation.id;select(1);confirm();completeSave();String b=NativeBackupInspectorActivity.Preservation.operation.id;NativeBackupInspectorActivity.Preservation.operation=null;recreate();completeSave();await(()->button("选择要查看的正文").isEnabled());assertEquals(b,NativeBackupInspectorActivity.Preservation.operation.id);
        select(0);assertFalse(button("保留完整正文副本").isEnabled());assertTrue(all().contains(a));click("保留完整正文副本");completeSave();assertEquals(2,saves.get());click("选择保留记录核验");ShadowAlertDialog.getLatestAlertDialog().getListView().performItemClick(null,0,0);completeSave();assertEquals(a,NativeBackupInspectorActivity.Preservation.operation.id);assertFalse(NativeBackupInspectorActivity.Preservation.operation.verified);assertEquals(2,saves.get());assertEquals(1,NativeRecoveredTextStore.list(retainedDirectory()).entries().size());
    }
    @Test public void multipleHistoricalIdsForSameBodyRequireExplicitSelectionWithoutChoosingOne()throws Exception{
        launch();read();select(0);confirm();completeSave();String a=NativeBackupInspectorActivity.Preservation.operation.id;String binding=NativeBackupInspectorActivity.Preservation.operation.binding;select(1);confirm();completeSave();String b=NativeBackupInspectorActivity.Preservation.operation.id;String another=NativeRecoveredTextStore.newActionId();NativeBackupInspectorActivity.Preservation.receipts(activity).edit().putString("history:"+another,binding).commit();
        select(0);assertFalse(button("保留完整正文副本").isEnabled());assertFalse(button("沿用原编号重新确认保留").isEnabled());assertTrue(all().contains("对应 2 个历史编号"));assertTrue(all().contains("不自动选取某一个"));assertEquals(b,NativeBackupInspectorActivity.Preservation.operation.id);
        click("选择保留记录核验");AlertDialog dialog=ShadowAlertDialog.getLatestAlertDialog();assertEquals(2,dialog.getListView().getAdapter().getCount());assertEquals(b,NativeBackupInspectorActivity.Preservation.operation.id);int index=a.compareTo(another)<0?0:1;dialog.getListView().performItemClick(null,index,index);completeSave();assertEquals(a,NativeBackupInspectorActivity.Preservation.operation.id);assertTrue(NativeBackupInspectorActivity.Preservation.operation.verified);assertFalse(button("保留完整正文副本").isEnabled());assertEquals(2,NativeRecoveredTextStore.list(retainedDirectory()).entries().size());
    }
    @Test public void historyRecordedAfterDialogOpenedStillPreventsNewIdAtConfirmation()throws Exception{
        launch();read();select(0);AlertDialog dialog=confirmation();String id=NativeRecoveredTextStore.newActionId();String binding=field("inspection",NativeBackupInspection.class).sha256()+":0";
        NativeBackupInspectorActivity.Preservation.receipts(activity).edit().putString("history:"+id,binding).commit();dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick();completeSave();assertNull(NativeBackupInspectorActivity.Preservation.operation);assertTrue(NativeRecoveredTextStore.list(retainedDirectory()).entries().isEmpty());assertFalse(button("保留完整正文副本").isEnabled());assertTrue(all().contains(id));
    }
    @Test public void processWithoutLatestPointerStillHonorsAllHistoricalBindings()throws Exception{
        launch();read();select(0);confirm();completeSave();String a=NativeBackupInspectorActivity.Preservation.operation.id;select(1);confirm();completeSave();NativeBackupInspectorActivity.Preservation.receipts(activity).edit().remove("id").remove("binding").commit();NativeBackupInspectorActivity.Preservation.operation=null;recreate();completeSave();await(()->button("选择要查看的正文").isEnabled());assertNull(NativeBackupInspectorActivity.Preservation.operation);select(0);assertFalse(button("保留完整正文副本").isEnabled());assertTrue(all().contains(a));click("保留完整正文副本");completeSave();assertNull(NativeBackupInspectorActivity.Preservation.operation);assertEquals(2,NativeRecoveredTextStore.list(retainedDirectory()).entries().size());
    }
    @Test public void malformedHistoricalIdWithMatchingBindingStillCannotBecomeNewSave()throws Exception{
        launch();read();select(0);String binding=field("inspection",NativeBackupInspection.class).sha256()+":0";NativeBackupInspectorActivity.Preservation.receipts(activity).edit().putString("history:PRIVATE_BAD_ID",binding).commit();select(1);select(0);assertFalse(button("保留完整正文副本").isEnabled());assertTrue(all().contains("历史编号无法核验"));assertFalse(all().contains("PRIVATE_BAD_ID"));click("保留完整正文副本");completeSave();assertNull(NativeBackupInspectorActivity.Preservation.operation);assertTrue(NativeRecoveredTextStore.list(retainedDirectory()).entries().isEmpty());
    }
    @Test public void trustedFilesParentAliasResolvesWithoutCanonicalizingPrivateChild()throws Exception{
        File root=Files.createTempDirectory(RuntimeEnvironment.getApplication().getCacheDir().toPath(),"trusted-parent-").toFile();File real=new File(root,"real"),alias=new File(root,"alias");assertTrue(real.mkdir());Files.createSymbolicLink(alias.toPath(),real.toPath());
        Context wrapper=new android.content.ContextWrapper(RuntimeEnvironment.getApplication()){@Override public File getFilesDir(){return alias;}};
        File result=NativeBackupInspectorActivity.Preservation.directory(wrapper);assertEquals(new File(real.getCanonicalFile(),"native-recovered-text"),result);
        File other=new File(root,"other");assertTrue(other.mkdir());Files.createSymbolicLink(result.toPath(),other.toPath());assertEquals(result,NativeBackupInspectorActivity.Preservation.directory(wrapper));
        try{NativeRecoveredTextStore.save(result,NativeRecoveredTextStore.newActionId(),NativeBackupInspection.inspect(valid()),0);fail("Linked child must be rejected");}catch(IOException expected){}assertEquals(0,other.list().length);
        Files.delete(result.toPath());Files.delete(alias.toPath());remove(root);
    }
    @Test public void recoveredTextNavigationHasNoBodyOrSourceUriPayload()throws Exception{
        launch();click("已保留正文副本");Intent next=Shadows.shadowOf(activity).getNextStartedActivity();assertEquals(RecoveredTextActivity.class.getName(),next.getComponent().getClassName());assertNull(next.getExtras());assertNull(next.getData());assertEquals(0,reads.get());
    }
    public static final class SyntheticProvider extends ContentProvider{
        static File file;static final AtomicInteger opens=new AtomicInteger();
        @Override public boolean onCreate(){return true;}
        @Override public ParcelFileDescriptor openFile(Uri uri,String mode)throws FileNotFoundException{assertEquals("r",mode);opens.incrementAndGet();return ParcelFileDescriptor.open(file,ParcelFileDescriptor.MODE_READ_ONLY);}
        @Override public String getType(Uri uri){return "application/json";}
        @Override public Cursor query(Uri uri,String[] projection,String selection,String[] args,String order){return null;}
        @Override public Uri insert(Uri uri,ContentValues values){throw new AssertionError("No provider writes allowed");}
        @Override public int update(Uri uri,ContentValues values,String selection,String[] args){throw new AssertionError("No provider writes allowed");}
        @Override public int delete(Uri uri,String selection,String[] args){throw new AssertionError("No provider writes allowed");}
    }
    @Test public void realSafDescriptorReadUsesReadOnlyModeAndDoesNotModifySource()throws Exception{
        SyntheticProvider.file=File.createTempFile("synthetic-backup-",".json",RuntimeEnvironment.getApplication().getCacheDir());Files.write(SyntheticProvider.file.toPath(),valid());SyntheticProvider.opens.set(0);
        org.robolectric.android.controller.ContentProviderController<SyntheticProvider> provider=Robolectric.buildContentProvider(SyntheticProvider.class).create("synthetic-backups");NativeBackupInspectorActivity.source=previous;
        try{launch();read();assertEquals(1,SyntheticProvider.opens.get());assertEquals(0,reads.get());assertArrayEquals(valid(),Files.readAllBytes(SyntheticProvider.file.toPath()));assertFalse(activity.getDatabasePath("haoduoyu-offline.db").exists());}finally{provider.shutdown();assertTrue(SyntheticProvider.file.delete());}
    }
    @Test public void lateCancelledPickerResultCannotBecomeANewerSelection()throws Exception{
        launch();ShadowActivity.IntentForResult old=choose();click("取消检查并清理副本");ShadowActivity.IntentForResult newer=choose();assertNotEquals(old.requestCode,newer.requestCode);deliver(old);idle();assertEquals(0,reads.get());assertFalse(button("选择本机备份文件").isEnabled());deliver(newer);await(()->button("选择要查看的正文").isEnabled());assertEquals(1,reads.get());
    }
    private void select(int index){click("选择要查看的正文");AlertDialog dialog=ShadowAlertDialog.getLatestAlertDialog();assertNotNull(dialog);dialog.getListView().performItemClick(dialog.getListView().getChildAt(index),index,index);idle();}
    private void click(String label){Button button=button(label);assertNotNull(label,button);button.performClick();idle();}
    private Button button(String label){return button(activity.getWindow().getDecorView(),label);}
    private static Button button(View view,String label){if(view instanceof Button&&label.contentEquals(((Button)view).getText()))return(Button)view;if(view instanceof ViewGroup)for(int i=0;i<((ViewGroup)view).getChildCount();i++){Button found=button(((ViewGroup)view).getChildAt(i),label);if(found!=null)return found;}return null;}
    private String all(){return text(activity.getWindow().getDecorView());}
    private static String text(View view){StringBuilder value=new StringBuilder();if(view instanceof TextView)value.append(((TextView)view).getText()).append('\n');if(view instanceof ViewGroup)for(int i=0;i<((ViewGroup)view).getChildCount();i++)value.append(text(((ViewGroup)view).getChildAt(i)));return value.toString();}
    private static <T extends View>T first(View view,Class<T> type){if(type.isInstance(view))return type.cast(view);if(view instanceof ViewGroup)for(int i=0;i<((ViewGroup)view).getChildCount();i++){T found=first(((ViewGroup)view).getChildAt(i),type);if(found!=null)return found;}return null;}
    private <T>T field(String name,Class<T> type)throws Exception{java.lang.reflect.Field field=NativeBackupInspectorActivity.class.getDeclaredField(name);field.setAccessible(true);return type.cast(field.get(activity));}
    private static void idle(){Shadows.shadowOf(Looper.getMainLooper()).idle();}
    private static void await(BooleanSupplier condition)throws Exception{long end=System.nanoTime()+TimeUnit.SECONDS.toNanos(8);do{idle();if(condition.getAsBoolean())return;Thread.sleep(10);}while(System.nanoTime()<end);fail("Synthetic read-only inspection did not finish");}
}
