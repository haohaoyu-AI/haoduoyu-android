package xyz.haoduoyu.personal.modules;

import android.app.AlertDialog;
import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.os.Looper;
import android.view.View;
import android.view.ViewGroup;
import android.webkit.WebView;
import android.widget.Button;
import android.widget.ListView;
import android.widget.TextView;
import java.lang.reflect.Field;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;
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
import org.robolectric.annotation.LooperMode;
import org.robolectric.annotation.SQLiteMode;
import org.robolectric.shadows.ShadowAlertDialog;
import xyz.haoduoyu.personal.NativeWorkbenchActivity;
import xyz.haoduoyu.personal.offline.ApiClient;
import xyz.haoduoyu.personal.offline.LocalFeatureRepository;
import xyz.haoduoyu.personal.offline.LocalRepository;
import xyz.haoduoyu.personal.offline.OfflineRuntime;
import xyz.haoduoyu.personal.offline.SqliteStateStore;
import static org.junit.Assert.*;

/** Real native Activity + SQLite, synthetic data and explicit device mode with zero remote opens. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk=28)
@LooperMode(LooperMode.Mode.PAUSED)
@SQLiteMode(SQLiteMode.Mode.NATIVE)
public final class LocalTodoMonthActivityTest {
    private OfflineRuntime runtime;private Object previousTransport;
    private ActivityController<TodoMonthActivity> controller;private TodoMonthActivity activity;
    private final AtomicInteger remoteOpens = new AtomicInteger(), networkRequests = new AtomicInteger();
    private static Field field(Class<?> type,String name) throws Exception {Field f=type.getDeclaredField(name);f.setAccessible(true);return f;}
    @Before public void isolate() throws Exception {
        ModuleRuntime.resetForTests();assertNull(field(OfflineRuntime.class,"instance").get(null));
        previousTransport=field(OfflineRuntime.class,"transportFactory").get(null);
        Supplier<ApiClient.Transport> synthetic=()->(method,path,body)->{networkRequests.incrementAndGet();throw new java.io.IOException("Synthetic transport; no real requests");};
        field(OfflineRuntime.class,"transportFactory").set(null,synthetic);
        ModuleRuntime.factory=authenticated->{remoteOpens.incrementAndGet();throw new java.io.IOException("Local month must not open remote identity");};
        org.robolectric.nativeruntime.DefaultNativeRuntimeLoader.injectAndLoad();runtime=OfflineRuntime.get(RuntimeEnvironment.getApplication());
    }
    @After public void close() throws Exception {
        if(controller!=null)controller.pause().stop().destroy();ModuleRuntime.resetForTests();
        if(runtime!=null){
            runtime.local.shutdownNow();ExecutorService network=(ExecutorService)field(OfflineRuntime.class,"network").get(runtime);network.shutdownNow();
            assertTrue(runtime.local.awaitTermination(5,TimeUnit.SECONDS));assertTrue(network.awaitTermination(5,TimeUnit.SECONDS));
            ((android.os.Handler)field(OfflineRuntime.class,"main").get(runtime)).removeCallbacksAndMessages(null);
            ((SqliteStateStore)field(LocalRepository.class,"store").get(runtime.repository)).close();
        }
        field(OfflineRuntime.class,"instance").set(null,null);field(OfflineRuntime.class,"transportFactory").set(null,previousTransport);
        android.app.job.JobScheduler jobs=(android.app.job.JobScheduler)RuntimeEnvironment.getApplication().getSystemService(Context.JOB_SCHEDULER_SERVICE);if(jobs!=null)jobs.cancelAll();
        assertEquals("Device calendar must not open remote identity",0,remoteOpens.get());assertEquals("Device calendar needs no transport request",0,networkRequests.get());
    }
    private void launch(Bundle saved, boolean flag) {
        Intent intent=new Intent().putExtra("date","2026-11-04");if(flag)intent.putExtra("local_native_month",true);
        controller=Robolectric.buildActivity(TodoMonthActivity.class,intent);
        if(saved==null)controller.setup();else controller.create(saved).start().resume().visible();activity=controller.get();
    }
    private String todo(String date,String text) throws Exception {return runtime.local.submit(()->runtime.repository.create("todo",null,date,new JSONObject().put("text",text))).get(5,TimeUnit.SECONDS);}
    private void local(RunnableWithFailure action) throws Exception {runtime.local.submit(()->{action.run();return null;}).get(5,TimeUnit.SECONDS);}
    private interface RunnableWithFailure {void run() throws Exception;}
    private void loaded() throws Exception {await(()->activity.refresh.isEnabled()&&activity.state.getText().toString().contains("无需联网"));}
    @Test public void unsyncedEditsCompletionAndDeletionAppearWithoutRemoteOrOutboxChanges() throws Exception {
        String key=todo("2026-11-04","刚保存未同步的原生待办🙂");todo("2026-11-30","月末也在同一快照");String before=runtime.repository.snapshot().toString();
        launch(null,true);loaded();assertNull(first(activity.getWindow().getDecorView(),WebView.class));
        assertTrue(all().contains("刚保存未同步"));assertTrue(all().contains("本机快照完整 · 2 项 · 已完成 0 项"));assertTrue(all().contains("包含尚未同步"));assertFalse(all().contains("不含本机未同步"));
        assertEquals(before,runtime.repository.snapshot().toString());
        local(()->{runtime.repository.editTodoText(key,"本机更改后立即可见");runtime.repository.setComplete(key,true);});
        before=runtime.repository.snapshot().toString();activity.refresh.performClick();loaded();assertTrue(all().contains("本机更改后立即可见"));assertTrue(all().contains("2 项 · 已完成 1 项 · 未完成 1 项"));assertEquals(before,runtime.repository.snapshot().toString());
        click("未完成");assertFalse(all().contains("本机更改后立即可见"));click("已完成");assertTrue(all().contains("本机更改后立即可见"));
        local(()->runtime.repository.remove(key));activity.refresh.performClick();loaded();assertFalse(all().contains("本机更改后立即可见"));assertTrue(all().contains("本机快照完整 · 1 项 · 已完成 0 项"));
    }
    @Test public void localModeDateAndFilterSurviveRecreationEvenWithoutIntentOptInAgain() throws Exception {
        String key=todo("2026-11-04","旋转后仍可见本机待办");local(()->runtime.repository.setComplete(key,true));launch(null,true);loaded();click("已完成");
        Bundle saved=new Bundle();controller.saveInstanceState(saved).pause().stop().destroy();controller=null;
        assertTrue(saved.getBoolean("todo.month.local"));assertEquals("done",saved.getString("todo.month.filter"));
        launch(saved,false);loaded();assertTrue(all().contains("旋转后仍可见本机待办"));assertTrue(all().contains("2026-11-04 · 1 项"));
        assertTrue(field(TodoMonthActivity.class,"localNativeMonth").getBoolean(activity));assertEquals("done",field(TodoMonthActivity.class,"filter").get(activity));
    }
    @Test public void navigationCarriesOnlyTheChosenDateNotLocalRowsVersionsOrWriteAuthority() throws Exception {
        todo("2026-11-04","不能把月历快照当成写权限");launch(null,true);loaded();Button day=description(header(),"2026-11-06，");assertNotNull(day);day.performClick();idle();click("在主待办打开该日");
        Intent opened=Shadows.shadowOf(activity).getNextStartedActivity();assertNotNull(opened);assertEquals(NativeWorkbenchActivity.class.getName(),opened.getComponent().getClassName());
        assertEquals("2026-11-06",opened.getStringExtra("open_todo_date"));assertEquals(1,opened.getExtras().size());assertEquals(Intent.FLAG_ACTIVITY_CLEAR_TOP|Intent.FLAG_ACTIVITY_SINGLE_TOP,opened.getFlags());
    }
    @Test public void futureTransitionIsVisibleWithHonestPendingStatusAndNoSubmitSideEffect() throws Exception {
        String source=runtime.local.submit(()->runtime.repository.create("unscheduled_todo",null,null,new JSONObject().put("text","未来事项安排到月历"))).get(5,TimeUnit.SECONDS);
        local(()->runtime.repository.moveFutureTodo(source,"2026-11-04"));String before=runtime.repository.snapshot().toString();launch(null,true);loaded();
        assertTrue(all().contains("本机快照完整 · 1 项"));ListView list=first(activity.getWindow().getDecorView(),ListView.class);int p=list.getHeaderViewsCount();
        list.performItemClick(list.getAdapter().getView(p,null,list),p,p);idle();AlertDialog detail=ShadowAlertDialog.getLatestAlertDialog();assertNotNull(detail);assertTrue(detail.isShowing());
        String text=text(detail.getWindow().getDecorView());assertTrue(text.contains("本机只读记录"));assertTrue(text.contains("排期待同步"));assertTrue(text.contains("未来事项安排到月历"));
        assertEquals(before,runtime.repository.snapshot().toString());
    }
    @Test public void localCompletedHidePreferenceDoesNotFalsifyWholeMonthCounts() throws Exception {
        String key=todo("2026-11-04","完成项仍计入整月");local(()->{runtime.repository.setComplete(key,true);new LocalFeatureRepository(runtime.repository).setCompletedMode("hide");});
        String before=runtime.repository.snapshot().toString();launch(null,true);loaded();assertTrue(all().contains("本机快照完整 · 1 项 · 已完成 1 项 · 未完成 0 项"));assertTrue(all().contains("完成项仍计入整月"));assertEquals(before,runtime.repository.snapshot().toString());
    }
    @Test public void localReadsNeitherDisplayNorOverwriteExistingScopedRemoteCache() throws Exception {
        Context context=RuntimeEnvironment.getApplication();ModuleCache cache=new ModuleCache(context);JSONObject remote=TodoMonthReaderTest.complete("2026-11");
        remote.getJSONArray("days").getJSONObject(3).getJSONArray("items").put(TodoMonthReaderTest.row("2026-11-04",1).put("text","不能泄露旧账号远程副本"));
        cache.write("synthetic-old-scope","todos-month:2026-11",new ModuleData(remote,true,TodoMonthReader.NOTICE),123456L);
        todo("2026-11-04","只显示本机现有待办");launch(null,true);loaded();assertTrue(all().contains("只显示本机现有待办"));assertFalse(all().contains("不能泄露旧账号远程副本"));
        ModuleCache.Entry old=cache.read("synthetic-old-scope","todos-month:2026-11");assertNotNull(old);assertEquals(123456L,old.fetchedAt);assertTrue(xyz.haoduoyu.personal.offline.JsonUtil.equal(remote,old.data.payload));
        assertEquals("",runtime.repository.snapshot().getString("account_id"));assertEquals("",runtime.repository.snapshot().getString("scope_id"));assertEquals(0,runtime.repository.workspace().length());
    }
    @Test public void returningToLocalCalendarReloadsTheCurrentDeviceState() throws Exception {
        String key=todo("2026-11-04","离开前的本机内容");launch(null,true);loaded();controller.pause().stop();local(()->runtime.repository.editTodoText(key,"返回后读取最新本机内容"));
        controller.start().resume().visible();loaded();assertTrue(all().contains("返回后读取最新本机内容"));assertFalse(all().contains("离开前的本机内容"));
        click("下月");loaded();assertTrue(all().contains("2026-12-01"));assertTrue(all().contains("本机快照完整 · 0 项"));
    }
    private View header() {ListView list=first(activity.getWindow().getDecorView(),ListView.class);return list.getAdapter().getView(0,null,list);}
    private void click(String label) {Button b=button(activity.getWindow().getDecorView(),label);if(b==null)b=button(header(),label);assertNotNull("Missing button "+label,b);b.performClick();idle();}
    private String all() {StringBuilder value=new StringBuilder(text(activity.getWindow().getDecorView()));ListView list=first(activity.getWindow().getDecorView(),ListView.class);if(list!=null)for(int i=0;i<list.getAdapter().getCount();i++)value.append(text(list.getAdapter().getView(i,null,list)));return value.toString();}
    private static String text(View view) {if(view==null)return "";StringBuilder out=new StringBuilder();if(view instanceof TextView)out.append(((TextView)view).getText()).append('\n');if(view instanceof ViewGroup)for(int i=0;i<((ViewGroup)view).getChildCount();i++)out.append(text(((ViewGroup)view).getChildAt(i)));return out.toString();}
    private static Button button(View view,String label) {if(view instanceof Button&&label.contentEquals(((Button)view).getText()))return(Button)view;if(view instanceof ViewGroup)for(int i=0;i<((ViewGroup)view).getChildCount();i++){Button found=button(((ViewGroup)view).getChildAt(i),label);if(found!=null)return found;}return null;}
    private static Button description(View view,String prefix) {if(view==null)return null;if(view instanceof Button&&view.getContentDescription()!=null&&view.getContentDescription().toString().startsWith(prefix))return(Button)view;if(view instanceof ViewGroup)for(int i=0;i<((ViewGroup)view).getChildCount();i++){Button found=description(((ViewGroup)view).getChildAt(i),prefix);if(found!=null)return found;}return null;}
    private static <T extends View>T first(View view,Class<T> type) {if(type.isInstance(view))return type.cast(view);if(view instanceof ViewGroup)for(int i=0;i<((ViewGroup)view).getChildCount();i++){T found=first(((ViewGroup)view).getChildAt(i),type);if(found!=null)return found;}return null;}
    private static void idle() {Shadows.shadowOf(Looper.getMainLooper()).idle();}
    private static void await(BooleanSupplier ready) throws Exception {long end=System.nanoTime()+TimeUnit.SECONDS.toNanos(10);do{idle();if(ready.getAsBoolean())return;Thread.sleep(10);}while(System.nanoTime()<end);fail("Synthetic local month work did not finish");}
}
