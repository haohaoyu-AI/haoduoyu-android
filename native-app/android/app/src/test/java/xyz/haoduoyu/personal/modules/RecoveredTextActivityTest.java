package xyz.haoduoyu.personal.modules;

import android.app.AlertDialog;
import android.content.ClipboardManager;
import android.content.Context;
import android.os.Bundle;
import android.os.Looper;
import android.view.View;
import android.view.ViewGroup;
import android.webkit.WebView;
import android.widget.Button;
import android.widget.ScrollView;
import android.widget.TextView;
import java.io.File;
import java.io.IOException;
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
import org.robolectric.shadows.ShadowAlertDialog;
import xyz.haoduoyu.personal.offline.NativeBackupInspection;
import xyz.haoduoyu.personal.offline.NativeRecoveredText;
import xyz.haoduoyu.personal.offline.NativeRecoveredTextStore;
import static org.junit.Assert.*;

/** Synthetic private-store fixtures only, with real background reads and Robolectric lifecycle. */
@RunWith(RobolectricTestRunner.class) @Config(sdk=28) @LooperMode(LooperMode.Mode.PAUSED)
public final class RecoveredTextActivityTest {
    private ActivityController<RecoveredTextActivity> controller;
    private RecoveredTextActivity activity;
    private RecoveredTextActivity.Source previous;
    private final CountDownLatch release=new CountDownLatch(1);
    @Before public void before()throws Exception{previous=RecoveredTextActivity.source;remove(directory());}
    @After public void after()throws Exception{release.countDown();if(controller!=null){ExecutorService reader=field("reader",ExecutorService.class);controller.pause().stop().destroy();reader.awaitTermination(5,TimeUnit.SECONDS);}RecoveredTextActivity.source=previous;idle();}
    private static void remove(File file)throws IOException{if(!file.exists())return;if(file.isDirectory()){File[] children=file.listFiles();if(children!=null)for(File child:children)remove(child);}if(!file.delete())throw new IOException("Synthetic cleanup");}
    private File directory(){return new File(RuntimeEnvironment.getApplication().getFilesDir(),"native-recovered-text");}
    private NativeRecoveredText save(String body)throws Exception{
        String raw="{\"format\":\"haoduoyu-native-backup\",\"version\":1,\"exported_at\":\"2020-01-01T00:00:00Z\",\"state\":{\"schema\":1,\"account_id\":\"PRIVATE_ACCOUNT\",\"scope_id\":\"PRIVATE_SCOPE\",\"entities\":{},\"drafts\":{\"synthetic\":\"\"},\"conflicts\":[],\"operations\":[],\"ui\":{},\"manifest\":{},\"status\":{},\"workspace\":{}}}";
        org.json.JSONObject json=new org.json.JSONObject(raw);json.getJSONObject("state").getJSONObject("drafts").put("synthetic",body);
        return NativeRecoveredTextStore.save(directory(),NativeRecoveredTextStore.newActionId(),NativeBackupInspection.inspect(json.toString().getBytes(StandardCharsets.UTF_8)),0);
    }
    private void launch()throws Exception{controller=Robolectric.buildActivity(RecoveredTextActivity.class).setup();activity=controller.get();ready();}
    private void ready()throws Exception{await(()->button("刷新本机副本列表").isEnabled());}
    private void select(int index)throws Exception{click("选择已保留正文");AlertDialog dialog=ShadowAlertDialog.getLatestAlertDialog();assertNotNull(dialog);dialog.getListView().performItemClick(dialog.getListView().getChildAt(index),index,index);idle();ready();}
    private Bundle recreate()throws Exception{Bundle saved=new Bundle();controller.pause().saveInstanceState(saved).stop().destroy();controller=Robolectric.buildActivity(RecoveredTextActivity.class).create(saved).start().restoreInstanceState(saved).resume().visible();activity=controller.get();ready();return saved;}
    @Test public void emptyPageOnlyReadsIndependentStoreWithoutCreatingDatabaseOrWebView()throws Exception{
        launch();assertFalse(directory().exists());assertFalse(button("选择已保留正文").isEnabled());assertFalse(button("复制当前段正文").isEnabled());assertNotNull(first(activity.getWindow().getDecorView(),ScrollView.class));assertNull(first(activity.getWindow().getDecorView(),WebView.class));assertFalse(activity.getDatabasePath("haoduoyu-offline.db").exists());assertNull(Shadows.shadowOf(activity).getNextStartedActivity());assertTrue(all().contains("不编辑或删除"));assertTrue(all().contains("没有可查看的完整正文"));
    }
    @Test public void selectedCopyShowsBoundedProvenanceNotOriginalDatesAccountsOrAuthority()throws Exception{
        NativeRecoveredText original=save("合成完整正文🐟");launch();assertFalse(all().contains(original.body()));select(0);assertTrue(all().contains(original.body()));assertTrue(all().contains(original.sourceSha256()));assertTrue(all().contains(java.time.Instant.ofEpochMilli(original.savedAtMillis()).toString()));assertTrue(all().contains("不是原文日期"));assertTrue(all().contains("不是认证"));assertFalse(all().contains("2020-01-01"));assertFalse(all().contains("PRIVATE_ACCOUNT"));assertFalse(all().contains("PRIVATE_SCOPE"));assertFalse(activity.getDatabasePath("haoduoyu-offline.db").exists());
    }
    @Test public void emptyStringRemainsCopyableAndSensitiveClipboardMarked()throws Exception{
        save("");launch();select(0);assertTrue(all().contains("明确空文本"));click("复制当前段正文");ClipboardManager clipboard=(ClipboardManager)activity.getSystemService(Context.CLIPBOARD_SERVICE);assertEquals("",clipboard.getPrimaryClip().getItemAt(0).getText().toString());assertTrue(clipboard.getPrimaryClipDescription().getExtras().getBoolean("android.content.extra.IS_SENSITIVE"));
    }
    @Test public void allLongBodySegmentsReassembleExactlyWithoutSplittingSurrogates()throws Exception{
        String original=String.join("",java.util.Collections.nCopies(4095,"a"))+"🐟"+String.join("",java.util.Collections.nCopies(21000,"文"))+"😀末尾";save(original);launch();select(0);StringBuilder result=new StringBuilder();
        do{String part=field("body",TextView.class).getText().toString();assertTrue(part.length()<=4096);assertFalse(Character.isHighSurrogate(part.charAt(part.length()-1)));assertFalse(Character.isLowSurrogate(part.charAt(0)));result.append(part);click("复制当前段正文");ClipboardManager clipboard=(ClipboardManager)activity.getSystemService(Context.CLIPBOARD_SERVICE);assertEquals(part,clipboard.getPrimaryClip().getItemAt(0).getText().toString());assertTrue(org.robolectric.shadows.ShadowToast.getTextOfLatestToast().contains("不是完整正文"));if(!button("下一段").isEnabled())break;click("下一段");}while(true);
        assertEquals(original,result.toString());click("上一段");assertTrue(button("下一段").isEnabled());
    }
    @Test public void maximumSupportedTextIsStillPagedAndNeverPutInSavedState()throws Exception{
        String original=String.join("",java.util.Collections.nCopies(NativeBackupInspection.MAX_STRING_CHARS-2,"文"))+"🐟";NativeRecoveredText copy=save(original);launch();select(0);assertEquals(4096,field("body",TextView.class).getText().length());Bundle state=recreate();assertEquals(copy.id(),state.getString("recovered_text_id"));assertFalse(state.toString().contains("文文文"));assertFalse(state.toString().contains(copy.sourceSha256()));assertEquals(4096,field("body",TextView.class).getText().length());
    }
    @Test public void rotationRestoresOnlyIdAndPageThenRereadsLocalCopy()throws Exception{
        String original=String.join("",java.util.Collections.nCopies(5000,"正文"));NativeRecoveredText copy=save(original);launch();select(0);click("下一段");String before=field("body",TextView.class).getText().toString();Bundle state=recreate();assertEquals(copy.id(),state.getString("recovered_text_id"));assertEquals(1,state.getInt("recovered_text_page"));assertFalse(state.toString().contains("正文正文"));assertFalse(state.toString().contains("content://"));assertEquals(before,field("body",TextView.class).getText().toString());assertTrue(all().contains("第 2 /"));
    }
    @Test public void corruptAndPartialSiblingsAreReportedWithoutHidingValidTextOrLeakingBytes()throws Exception{
        NativeRecoveredText good=save("GOOD_SYNTHETIC");String corrupt=NativeRecoveredTextStore.newActionId(),pending=NativeRecoveredTextStore.newActionId();Files.write(new File(directory(),corrupt+".json").toPath(),"CORRUPT_PRIVATE_BODY".getBytes(StandardCharsets.UTF_8));Files.write(new File(directory(),"."+pending+".pending").toPath(),"PARTIAL_PRIVATE_BODY".getBytes(StandardCharsets.UTF_8));launch();assertTrue(all().contains("已核验 1 个"));assertTrue(all().contains("2 项损坏或未完成"));assertFalse(all().contains("CORRUPT_PRIVATE_BODY"));assertFalse(all().contains("PARTIAL_PRIVATE_BODY"));select(0);assertTrue(all().contains(good.body()));assertTrue(new File(directory(),corrupt+".json").exists());assertTrue(new File(directory(),"."+pending+".pending").exists());
    }
    @Test public void manyDamagedSiblingsHaveExplicitBoundedDiagnosticsAndKeepGoodCopyVisible()throws Exception{
        save("GOOD_BOUNDED_SYNTHETIC");for(int i=0;i<80;i++)Files.write(new File(directory(),NativeRecoveredTextStore.newActionId()+".json").toPath(),new byte[]{1,2,3});launch();assertTrue(all().contains("80 项损坏或未完成"));assertTrue(all().contains("仅显示前 12 条问题，另有 68 条"));assertTrue(all().contains("文件均保留"));assertTrue(field("status",TextView.class).getText().length()<3000);select(0);assertTrue(all().contains("GOOD_BOUNDED_SYNTHETIC"));assertEquals(80,NativeRecoveredTextStore.list(directory()).problems().size());
    }
    @Test public void changedCopyAfterListFailsClosedWithoutDisplayingPartialText()throws Exception{
        NativeRecoveredText original=save("ORIGINAL_SYNTHETIC");launch();Files.write(new File(directory(),original.id()+".json").toPath(),"RAW_PRIVATE_FAILURE".getBytes(StandardCharsets.UTF_8));select(0);assertTrue(all().contains("所选正文无法核验"));assertFalse(button("复制当前段正文").isEnabled());assertFalse(all().contains("ORIGINAL_SYNTHETIC"));assertFalse(all().contains("RAW_PRIVATE_FAILURE"));
    }
    @Test public void missingCopyAfterListDoesNotCreateOrReplayAnySave()throws Exception{
        NativeRecoveredText original=save("ORIGINAL_SYNTHETIC");launch();assertTrue(new File(directory(),original.id()+".json").delete());select(0);assertFalse(button("复制当前段正文").isEnabled());assertTrue(all().contains("所选正文无法核验"));assertTrue(NativeRecoveredTextStore.list(directory()).entries().isEmpty());
    }
    @Test public void pausedLateReadCannotRenderAndResumeReadsSameSelectedId()throws Exception{
        NativeRecoveredText original=save("PAUSED_SYNTHETIC");CountDownLatch reading=new CountDownLatch(1);AtomicInteger reads=new AtomicInteger();
        RecoveredTextActivity.source=new RecoveredTextActivity.Source(){
            public NativeRecoveredTextStore.Listing list(File directory)throws IOException{return previous.list(directory);}
            public NativeRecoveredText read(File directory,String id)throws IOException{NativeRecoveredText value=previous.read(directory,id);if(reads.incrementAndGet()==1){reading.countDown();boolean done=false;while(!done)try{done=release.await(5,TimeUnit.SECONDS);if(!done)throw new IOException("Synthetic timeout");}catch(InterruptedException ignored){}}return value;}
        };
        launch();click("选择已保留正文");AlertDialog dialog=ShadowAlertDialog.getLatestAlertDialog();dialog.getListView().performItemClick(null,0,0);assertTrue(reading.await(3,TimeUnit.SECONDS));controller.pause();release.countDown();field("reader",ExecutorService.class).submit(()->{}).get(5,TimeUnit.SECONDS);idle();assertFalse(all().contains(original.body()));assertFalse(button("复制当前段正文").isEnabled());controller.resume();ready();assertTrue(all().contains(original.body()));assertEquals(2,reads.get());assertEquals(1,NativeRecoveredTextStore.list(directory()).entries().size());
    }
    @Test public void repeatedRefreshAndNavigationNeverModifyRetainedFiles()throws Exception{
        NativeRecoveredText original=save("UNCHANGED_SYNTHETIC");File stored=new File(directory(),original.id()+".json");byte[] before=Files.readAllBytes(stored.toPath());long modified=stored.lastModified();launch();select(0);click("刷新本机副本列表");ready();click("刷新本机副本列表");ready();recreate();assertArrayEquals(before,Files.readAllBytes(stored.toPath()));assertEquals(modified,stored.lastModified());assertEquals(1,NativeRecoveredTextStore.list(directory()).entries().size());assertNull(button("删除"));assertNull(button("编辑"));assertNull(button("上传"));
    }
    @Test public void listReadFailureUsesSanitizedErrorAndNoAutomaticRetry()throws Exception{
        AtomicInteger calls=new AtomicInteger();RecoveredTextActivity.source=new RecoveredTextActivity.Source(){
            public NativeRecoveredTextStore.Listing list(File directory)throws IOException{calls.incrementAndGet();throw new IOException("SECRET_PATH_TOKEN");}
            public NativeRecoveredText read(File directory,String id)throws IOException{throw new AssertionError("No body should read");}
        };launch();assertTrue(all().contains("本机副本列表无法核验"));assertFalse(all().contains("SECRET_PATH_TOKEN"));assertEquals(1,calls.get());assertFalse(button("选择已保留正文").isEnabled());idle();assertEquals(1,calls.get());
    }
    @Test public void forgedIntentPayloadIsNeverInterpretedAsBodyOrPath()throws Exception{
        android.content.Intent intent=new android.content.Intent().putExtra("recovered_text_id","../../private").putExtra(android.content.Intent.EXTRA_TEXT,"UNTRUSTED_BODY");controller=Robolectric.buildActivity(RecoveredTextActivity.class,intent).setup();activity=controller.get();ready();assertFalse(all().contains("UNTRUSTED_BODY"));assertFalse(all().contains("../../private"));assertFalse(button("复制当前段正文").isEnabled());assertFalse(directory().exists());
    }
    private void click(String label){Button value=button(label);assertNotNull(label,value);value.performClick();idle();}
    private Button button(String label){return button(activity.getWindow().getDecorView(),label);}
    private static Button button(View view,String label){if(view instanceof Button&&label.contentEquals(((Button)view).getText()))return(Button)view;if(view instanceof ViewGroup)for(int i=0;i<((ViewGroup)view).getChildCount();i++){Button found=button(((ViewGroup)view).getChildAt(i),label);if(found!=null)return found;}return null;}
    private String all(){return text(activity.getWindow().getDecorView());}
    private static String text(View view){StringBuilder result=new StringBuilder();if(view instanceof TextView)result.append(((TextView)view).getText()).append('\n');if(view instanceof ViewGroup)for(int i=0;i<((ViewGroup)view).getChildCount();i++)result.append(text(((ViewGroup)view).getChildAt(i)));return result.toString();}
    private static <T extends View>T first(View view,Class<T> type){if(type.isInstance(view))return type.cast(view);if(view instanceof ViewGroup)for(int i=0;i<((ViewGroup)view).getChildCount();i++){T found=first(((ViewGroup)view).getChildAt(i),type);if(found!=null)return found;}return null;}
    private <T>T field(String name,Class<T> type)throws Exception{java.lang.reflect.Field field=RecoveredTextActivity.class.getDeclaredField(name);field.setAccessible(true);return type.cast(field.get(activity));}
    private static void idle(){Shadows.shadowOf(Looper.getMainLooper()).idle();}
    private static void await(BooleanSupplier condition)throws Exception{long end=System.nanoTime()+TimeUnit.SECONDS.toNanos(8);do{idle();if(condition.getAsBoolean())return;Thread.sleep(10);}while(System.nanoTime()<end);fail("Synthetic retained-text read did not finish");}
}
