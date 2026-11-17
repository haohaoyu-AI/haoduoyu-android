package xyz.haoduoyu.personal;

import android.app.job.JobInfo;
import android.app.job.JobScheduler;
import android.content.ComponentName;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Insets;
import android.os.Bundle;
import android.os.Looper;
import android.text.Spannable;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.view.inputmethod.BaseInputConnection;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputConnection;
import android.webkit.WebView;
import android.widget.Button;
import android.widget.EditText;
import android.widget.TextView;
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
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;
import org.robolectric.annotation.LooperMode;
import org.robolectric.annotation.SQLiteMode;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.time.Duration;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;
import xyz.haoduoyu.personal.memos.NativeMemoEditor;
import xyz.haoduoyu.personal.offline.ApiClient;
import xyz.haoduoyu.personal.offline.LocalRepository;
import xyz.haoduoyu.personal.offline.OfflineRuntime;
import xyz.haoduoyu.personal.offline.SqliteStateStore;
import static org.junit.Assert.*;

/** Isolated native widgets + SQLite + Skia. No production service, emulator or phone. */
@RunWith(RobolectricTestRunner.class) @Config(sdk=28,manifest=Config.NONE)
@LooperMode(LooperMode.Mode.PAUSED) @SQLiteMode(SQLiteMode.Mode.NATIVE)
public final class NativeMemosActivityTest {
    private ActivityController<NativeMemosActivity> controller;
    private OfflineRuntime runtime;
    private Object priorFactory;
    @Before public void isolate()throws Exception {
        Field instance=runtimeField("instance");OfflineRuntime prior=(OfflineRuntime)instance.get(null);if(prior!=null)closeRuntime(prior);instance.set(null,null);
        priorFactory=runtimeField("transportFactory").get(null);runtimeField("transportFactory").set(null,(Supplier<ApiClient.Transport>)()->(method,path,body)->{throw new IOException("Synthetic offline only: "+method);});
        ExecutorService bootstrap=Executors.newSingleThreadExecutor();try{bootstrap.submit(()->{org.robolectric.nativeruntime.DefaultNativeRuntimeLoader.injectAndLoad();new JobInfo.Builder(1,new ComponentName(RuntimeEnvironment.getApplication(),"synthetic.NoService")).setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY);}).get(60,TimeUnit.SECONDS);}finally{bootstrap.shutdown();}
    }
    @After public void stop()throws Exception {if(controller!=null){controller.pause().stop().destroy();controller=null;}if(runtime!=null)closeRuntime(runtime);runtimeField("instance").set(null,null);runtimeField("transportFactory").set(null,priorFactory);JobScheduler jobs=(JobScheduler)RuntimeEnvironment.getApplication().getSystemService(Context.JOB_SCHEDULER_SERVICE);if(jobs!=null)jobs.cancelAll();idle();}
    private NativeMemosActivity launch(Bundle state)throws Exception {controller=Robolectric.buildActivity(NativeMemosActivity.class);controller.get().setTheme(android.R.style.Theme_Material_Light_NoActionBar);controller.create(state).start().resume().visible();NativeMemosActivity activity=controller.get();await(()->field(activity,"editor")!=null);runtime=(OfflineRuntime)field(activity,"runtime");drain();return activity;}
    private void prepareRuntime()throws Exception {ExecutorService startup=Executors.newSingleThreadExecutor();try{runtime=startup.submit(()->OfflineRuntime.get(RuntimeEnvironment.getApplication())).get(20,TimeUnit.SECONDS);}finally{startup.shutdown();}}
    private String seed(String title,String body)throws Exception {return runtime.local.submit(()->{String key=runtime.repository.createNativeMemo("",java.util.UUID.randomUUID().toString(),"","");JSONObject row=row(key);runtime.repository.edit(key,new JSONObject().put("title",title).put("body",body));return key;}).get(10,TimeUnit.SECONDS);}
    private JSONObject row(String key)throws Exception {return runtime.repository.snapshot().getJSONObject("entities").getJSONObject(key).getJSONObject("local");}
    private NativeMemoEditor.Session session(NativeMemosActivity activity)throws Exception {return (NativeMemoEditor.Session)field(activity,"session");}
    private void open(NativeMemosActivity activity,String key)throws Exception {tag(activity,"memo_open:"+key).performClick();await(()->session(activity)!=null&&key.equals(session(activity).key));drain();}
    private void drain()throws Exception {runtime.local.submit(()->{}).get(10,TimeUnit.SECONDS);idle();runtime.local.submit(()->{}).get(10,TimeUnit.SECONDS);idle();}
    private static void idle(){Shadows.shadowOf(Looper.getMainLooper()).idle();}
    private interface Check{boolean get()throws Exception;}
    private void await(Check check)throws Exception {long end=System.nanoTime()+TimeUnit.SECONDS.toNanos(20);while(!check.get()&&System.nanoTime()<end){idle();Thread.sleep(10);}assertTrue("Native memo condition timed out",check.get());}
    private static Field runtimeField(String name)throws Exception {Field field=OfflineRuntime.class.getDeclaredField(name);field.setAccessible(true);return field;}
    private static Object field(Object owner,String name)throws Exception {Field field=owner.getClass().getDeclaredField(name);field.setAccessible(true);return field.get(owner);}
    private static void closeRuntime(OfflineRuntime runtime)throws Exception {runtime.local.submit(()->{}).get(10,TimeUnit.SECONDS);runtime.local.shutdown();ExecutorService network=(ExecutorService)field(runtime,"network");network.shutdown();runtime.local.awaitTermination(10,TimeUnit.SECONDS);network.awaitTermination(10,TimeUnit.SECONDS);((SqliteStateStore)field(runtime.repository,"store")).close();}
    private View tag(NativeMemosActivity activity,String name){View view=activity.getWindow().getDecorView().findViewWithTag(name);assertNotNull("Missing native widget "+name,view);return view;}
    private EditText input(NativeMemosActivity activity,String name){return (EditText)tag(activity,name);}
    private void measure(NativeMemosActivity activity,int width,int height)throws Exception {NativePageShell shell=(NativePageShell)field(activity,"shell");if(android.os.Build.VERSION.SDK_INT>=30)shell.host.dispatchApplyWindowInsets(new WindowInsets.Builder().setInsets(WindowInsets.Type.systemBars()|WindowInsets.Type.displayCutout()|WindowInsets.Type.ime(),Insets.NONE).setVisible(WindowInsets.Type.systemBars()|WindowInsets.Type.displayCutout()|WindowInsets.Type.ime(),false).build());shell.host.measure(View.MeasureSpec.makeMeasureSpec(width,View.MeasureSpec.EXACTLY),View.MeasureSpec.makeMeasureSpec(height,View.MeasureSpec.EXACTLY));shell.host.layout(0,0,width,height);idle();}
    private int count(String source)throws Exception {int count=0;JSONObject entities=runtime.repository.snapshot().getJSONObject("entities");java.util.Iterator<String> keys=entities.keys();while(keys.hasNext())if(source.equals(entities.getJSONObject(keys.next()).getJSONObject("local").optString("source")))count++;return count;}

    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE) @Config(sdk=35,qualifiers="w360dp-h800dp-port-mdpi",manifest=Config.NONE)
    public void renderSyntheticListAndEditorAt360And320()throws Exception {
        prepareRuntime();String key=seed("长期备忘 · 合成示例","这是用于原生布局核对的虚构笔记。\n\n保留完整换行，标题和正文均在本机保存。\n\n周五：整理书架。\n下周：补齐资料。");seed("出门前的检查清单","");seed("一个可以自然换行的较长笔记标题，用于核对窄屏布局","");runtime.repository.setUiState("native_memo_pane","notes");
        NativeMemosActivity activity=launch(null);measure(activity,360,800);screenshot(activity,"memo-list-360.png",360,800);measure(activity,320,800);screenshot(activity,"memo-list-320.png",320,800);
        open(activity,key);measure(activity,360,800);screenshot(activity,"memo-editor-360.png",360,800);measure(activity,320,800);screenshot(activity,"memo-editor-320.png",320,800);assertEquals(0,webViews(activity.getWindow().getDecorView()));assertNull(activity.getActionBar());assertEquals(16f,input(activity,"memo_title").getTextSize(),.01f);assertEquals(5,((NativePageShell)field(activity,"shell")).navigation.getChildCount());
    }
    private void screenshot(NativeMemosActivity activity,String name,int width,int height)throws Exception {NativePageShell shell=(NativePageShell)field(activity,"shell");Bitmap bitmap=Bitmap.createBitmap(width,height,Bitmap.Config.ARGB_8888);shell.host.draw(new Canvas(bitmap));File directory=new File("../../../validation/native-301-memos");assertTrue(directory.isDirectory()||directory.mkdirs());File file=new File(directory,name);try(FileOutputStream output=new FileOutputStream(file)){assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG,100,output));}bitmap.recycle();JSONObject receipt=new JSONObject().put("renderer","Robolectric 4.14.1 GraphicsMode.NATIVE / Android View.draw / Skia").put("width",width).put("height",height).put("synthetic_data_only",true).put("device_acceptance",false).put("reference","b242 final DOM/CSS; Oct 27 memo phone image is same-deployed-frontend supplement, not proven 3.0.1 APK image").put("viewport","App content only, NoActionBar applied before onCreate; explicit zero system-bar/cutout/IME Insets, no cropping");Files.write(new File(directory,name+".json").toPath(),receipt.toString(2).getBytes(StandardCharsets.UTF_8));assertTrue(file.length()>1000);}
    private int webViews(View view){int count=view instanceof WebView?1:0;if(view instanceof ViewGroup)for(int i=0;i<((ViewGroup)view).getChildCount();i++)count+=webViews(((ViewGroup)view).getChildAt(i));return count;}

    @Test public void repeatedCreateAnd700msAutosaveUseRealWidgetsAndSQLite()throws Exception {NativeMemosActivity activity=launch(null);tag(activity,"memo_add").performClick();tag(activity,"memo_add").performClick();await(()->session(activity)!=null);drain();assertEquals(1,count("memo_group"));assertEquals(1,count("memo_note"));String key=session(activity).key;input(activity,"memo_title").setText("可编辑标题");input(activity,"memo_body").setText("第一行\n第二行🐟");drain();assertEquals("",row(key).optString("body"));Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(700));drain();assertEquals("第一行\n第二行🐟",row(key).optString("body"));assertEquals("可编辑标题",row(key).optString("title"));assertEquals("自动保存",((TextView)tag(activity,"memo_status")).getText().toString());assertFalse(runtime.repository.publicUploadAllowed(ApiClient.ORIGIN,"synthetic"));}
    @Test public void backRecreationAndProcessReopenKeepDurableInvalidDraftWithoutBinderBody()throws Exception {NativeMemosActivity activity=launch(null);tag(activity,"memo_add").performClick();final NativeMemosActivity initial=activity;await(()->session(initial)!=null);String key=session(activity).key;input(activity,"memo_title").setText("");String oversized=new String(new char[70000]).replace('\0','文');input(activity,"memo_body").setText(oversized);drain();Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(700));drain();assertEquals("",row(key).optString("body"));assertTrue(session(activity).dirty);assertTrue(session(activity).durable);Bundle out=new Bundle();controller.saveInstanceState(out);assertFalse(out.toString().contains(oversized));android.os.Parcel parcel=android.os.Parcel.obtain();try{parcel.writeBundle(out);assertTrue("Saved-instance state must contain pointers, not body text",parcel.dataSize()<64000);}finally{parcel.recycle();}controller.pause().stop().destroy();controller=null;closeRuntime(runtime);runtime=null;runtimeField("instance").set(null,null);activity=launch(out);assertEquals(oversized,input(activity,"memo_body").getText().toString());assertEquals("",input(activity,"memo_title").getText().toString());tag(activity,"memo_back").performClick();drain();assertNull(session(activity));open(activity,key);assertEquals(oversized,input(activity,"memo_body").getText().toString());}
    @Test public void fullscreenMovesSameFieldsAndBackExitsBeforeList()throws Exception {NativeMemosActivity activity=launch(null);tag(activity,"memo_add").performClick();await(()->session(activity)!=null);EditText body=input(activity,"memo_body");body.setText("保留光标位置");body.setSelection(2,4);drain();measure(activity,360,800);tag(activity,"memo_fullscreen").performClick();measure(activity,360,800);assertSame(body,input(activity,"memo_body"));assertEquals(2,body.getSelectionStart());assertEquals(4,body.getSelectionEnd());assertTrue(((NativePageShell)field(activity,"shell")).isFullscreen());activity.onBackPressed();assertFalse(((NativePageShell)field(activity,"shell")).isFullscreen());assertNotNull(session(activity));activity.onBackPressed();drain();assertNull(session(activity));}
    @Test public void flatTitleListMergesExistingGroupsWithoutBodyPreviewAndKeepsOrder()throws Exception {
        prepareRuntime();String first=seed("第一篇标题","正文不应该出现在目录中");String group=runtime.repository.create("memo_group",null,null,new JSONObject().put("title","后台旧分组").put("position",9));String second=runtime.repository.create("memo_note",null,null,new JSONObject().put("title","另一分组的笔记").put("body","不展示正文摘要").put("position",0).put("group_id",row(group).getString("source_id")));runtime.repository.setUiState("native_memo_pane","notes");NativeMemosActivity activity=launch(null);measure(activity,320,800);
        assertNotNull(tag(activity,"memo_open:"+first));assertNotNull(tag(activity,"memo_open:"+second));String all=text(((NativePageShell)field(activity,"shell")).host);assertFalse(all.contains("后台旧分组"));assertFalse(all.contains("不展示正文摘要"));assertFalse(all.contains("正文不应该出现在目录中"));assertTrue(all.contains("笔记"));assertTrue(all.contains("自动保存"));assertEquals("备忘录",((NativePageShell)field(activity,"shell")).heading.getText().toString());
    }
    @Test public void listTrashSettingsRestoreAndSheetCancelUseActualNativeWidgets()throws Exception {
        prepareRuntime();String key=seed("可恢复的笔记","删除前完整正文");runtime.repository.setUiState("native_memo_pane","notes");NativeMemosActivity activity=launch(null);tag(activity,"memo_delete:"+key).performClick();drain();assertTrue(NativeMemoEditor.deleted(row(key)));assertNull(activity.getWindow().getDecorView().findViewWithTag("memo_open:"+key));
        NativePageShell shell=(NativePageShell)field(activity,"shell");shell.settingsButton.performClick();android.widget.PopupWindow gear=(android.widget.PopupWindow)field(activity,"popup");findButton(gear.getContentView(),"设置").performClick();android.app.Dialog settings=(android.app.Dialog)field(activity,"sheet");settings.getWindow().getDecorView().findViewWithTag("memo_trash").performClick();android.app.Dialog trash=(android.app.Dialog)field(activity,"sheet");assertTrue(text(trash.getWindow().getDecorView()).contains("超过30天归档保留，仍可恢复"));trash.getWindow().getDecorView().findViewWithTag("memo_restore:"+key).performClick();drain();assertFalse(NativeMemoEditor.deleted(row(key)));assertEquals("删除前完整正文",row(key).getString("body"));android.app.Dialog refreshed=(android.app.Dialog)field(activity,"sheet");findButton(refreshed.getWindow().getDecorView(),"×").performClick();assertFalse(refreshed.isShowing());assertNotNull(tag(activity,"memo_open:"+key));
    }
    @Test public void footerMenuOnlySavesAndDismissalLeavesTheSameDraft()throws Exception {
        NativeMemosActivity activity=launch(null);tag(activity,"memo_add").performClick();await(()->session(activity)!=null);String key=session(activity).key;input(activity,"memo_body").setText("菜单关闭后仍保留的草稿");drain();tag(activity,"memo_actions").performClick();android.widget.PopupWindow popup=(android.widget.PopupWindow)field(activity,"popup");assertEquals("立即保存\n",text(popup.getContentView()));activity.onBackPressed();assertFalse(popup.isShowing());assertNotNull(session(activity));assertEquals("菜单关闭后仍保留的草稿",input(activity,"memo_body").getText().toString());tag(activity,"memo_actions").performClick();popup=(android.widget.PopupWindow)field(activity,"popup");findButton(popup.getContentView(),"立即保存").performClick();drain();assertEquals("菜单关闭后仍保留的草稿",row(key).getString("body"));
    }
    @Test public void aNewKeystrokeWhileBackCheckpointWaitsCannotDismissOrLoseTheNewerDraft()throws Exception {
        NativeMemosActivity activity=launch(null);tag(activity,"memo_add").performClick();await(()->session(activity)!=null);java.util.concurrent.CountDownLatch entered=new java.util.concurrent.CountDownLatch(1),release=new java.util.concurrent.CountDownLatch(1);runtime.local.execute(()->{entered.countDown();try{release.await(10,TimeUnit.SECONDS);}catch(InterruptedException failure){Thread.currentThread().interrupt();}});assertTrue(entered.await(5,TimeUnit.SECONDS));
        input(activity,"memo_body").setText("返回前草稿");tag(activity,"memo_back").performClick();input(activity,"memo_body").append("，以及排队时的新输入");release.countDown();drain();assertNotNull(session(activity));assertTrue(session(activity).body.endsWith("新输入"));assertEquals(session(activity).body,new JSONObject(runtime.repository.draft(session(activity).slot)).getString("body"));tag(activity,"memo_back").performClick();drain();assertNull(session(activity));
    }
    @Test public void bottomNavigationUsesExplicitHintAndUnportedMediaNeverOpensReview()throws Exception {
        NativeMemosActivity activity=launch(null);tag(activity,"memo_add").performClick();await(()->session(activity)!=null);input(activity,"memo_body").setText("切换页面仍保留");tag(activity,"native_tab_media").performClick();assertNull(Shadows.shadowOf(activity).getNextStartedActivity());assertTrue(text(activity.getWindow().getDecorView()).contains("不会以复盘数据替代"));tag(activity,"native_tab_notes").performClick();drain();android.content.Intent next=Shadows.shadowOf(activity).getNextStartedActivity();assertNotNull(next);assertEquals(NativeWorkbenchActivity.class.getName(),next.getComponent().getClassName());assertEquals("notes",next.getStringExtra("open_native_tab"));assertNull(next.getData());assertTrue(runtime.repository.snapshot().getJSONObject("drafts").toString().contains("切换页面仍保留"));
    }
    private String text(View view){StringBuilder value=new StringBuilder();if(view instanceof TextView)value.append(((TextView)view).getText()).append('\n');if(view instanceof ViewGroup)for(int i=0;i<((ViewGroup)view).getChildCount();i++)value.append(text(((ViewGroup)view).getChildAt(i)));return value.toString();}
    private Button findButton(View view,String label){if(view instanceof Button&&label.contentEquals(((Button)view).getText()))return (Button)view;if(view instanceof ViewGroup)for(int i=0;i<((ViewGroup)view).getChildCount();i++){Button found=findButton(((ViewGroup)view).getChildAt(i),label);if(found!=null)return found;}return null;}
    @Test public void composingInputIsJournaledButNeverCommittedUntilImeFinishes()throws Exception {NativeMemosActivity activity=launch(null);tag(activity,"memo_add").performClick();await(()->session(activity)!=null);String key=session(activity).key;EditText body=input(activity,"memo_body");InputConnection connection=body.onCreateInputConnection(new EditorInfo());connection.setComposingText("中文组词",1);idle();drain();Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(1000));drain();assertEquals("",row(key).optString("body"));activity.onBackPressed();assertNotNull(session(activity));connection.finishComposingText();idle();Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(700));drain();assertEquals("中文组词",row(key).optString("body"));}
}
