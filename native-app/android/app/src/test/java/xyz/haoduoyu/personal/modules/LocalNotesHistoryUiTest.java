package xyz.haoduoyu.personal.modules;

import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.os.Looper;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ListView;
import android.widget.TextView;
import org.json.JSONArray;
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
import xyz.haoduoyu.personal.offline.ApiClient;
import xyz.haoduoyu.personal.offline.LocalRepository;
import xyz.haoduoyu.personal.offline.OfflineRuntime;
import xyz.haoduoyu.personal.offline.SqliteStateStore;
import java.lang.reflect.Field;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;
import static org.junit.Assert.*;

/** Real native Activity + SQLite, synthetic records, explicit device mode and zero remote opens. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk=28)
@LooperMode(LooperMode.Mode.PAUSED)
@SQLiteMode(SQLiteMode.Mode.NATIVE)
public final class LocalNotesHistoryUiTest {
    private OfflineRuntime runtime;
    private Object previousTransport;
    private ActivityController<NotesHistoryActivity> controller;
    private final AtomicInteger remoteOpens=new AtomicInteger(),networkRequests=new AtomicInteger();
    private static Field field(Class<?> type,String name)throws Exception{Field f=type.getDeclaredField(name);f.setAccessible(true);return f;}
    @Before public void isolate()throws Exception{
        ModuleRuntime.resetForTests();
        assertNull(field(OfflineRuntime.class,"instance").get(null));
        previousTransport=field(OfflineRuntime.class,"transportFactory").get(null);
        Supplier<ApiClient.Transport> synthetic=()->(method,path,body)->{networkRequests.incrementAndGet();throw new java.io.IOException("Synthetic transport; no real requests");};
        field(OfflineRuntime.class,"transportFactory").set(null,synthetic);
        ModuleRuntime.factory=authenticated->{remoteOpens.incrementAndGet();throw new java.io.IOException("Local history must not open remote identity");};
        org.robolectric.nativeruntime.DefaultNativeRuntimeLoader.injectAndLoad();
        runtime=OfflineRuntime.get(RuntimeEnvironment.getApplication());
    }
    @After public void close()throws Exception{
        if(controller!=null)controller.pause().stop().destroy();
        ModuleRuntime.resetForTests();
        if(runtime!=null){
            runtime.local.shutdownNow();ExecutorService network=(ExecutorService)field(OfflineRuntime.class,"network").get(runtime);network.shutdownNow();
            assertTrue(runtime.local.awaitTermination(5,TimeUnit.SECONDS));assertTrue(network.awaitTermination(5,TimeUnit.SECONDS));
            ((android.os.Handler)field(OfflineRuntime.class,"main").get(runtime)).removeCallbacksAndMessages(null);
            ((SqliteStateStore)field(LocalRepository.class,"store").get(runtime.repository)).close();
        }
        field(OfflineRuntime.class,"instance").set(null,null);field(OfflineRuntime.class,"transportFactory").set(null,previousTransport);
        android.app.job.JobScheduler jobs=(android.app.job.JobScheduler)RuntimeEnvironment.getApplication().getSystemService(Context.JOB_SCHEDULER_SERVICE);if(jobs!=null)jobs.cancelAll();
        assertEquals("Device history must not open remote identity",0,remoteOpens.get());assertEquals("No transport request is needed",0,networkRequests.get());
    }
    private NotesHistoryActivity launch(Bundle saved){
        Intent intent=new Intent().putExtra("month","2026-11").putExtra("local_native_history",true);
        controller=Robolectric.buildActivity(NotesHistoryActivity.class,intent);
        if(saved==null)controller.setup();else controller.create(saved).start().resume().visible();return controller.get();
    }
    private String note(String category,String text)throws Exception{return runtime.local.submit(()->runtime.repository.create("note_entry",category,"2026-11-04",new JSONObject().put("text",text).put("labels",new JSONArray().put("生活")))).get(5,TimeUnit.SECONDS);}
    private static void await(BooleanSupplier condition)throws Exception{long end=System.nanoTime()+TimeUnit.SECONDS.toNanos(10);do{Shadows.shadowOf(Looper.getMainLooper()).idle();if(condition.getAsBoolean())return;Thread.sleep(10);}while(System.nanoTime()<end);fail("Synthetic local native history did not finish");}
    private static String text(View v){StringBuilder s=new StringBuilder();if(v instanceof TextView)s.append(((TextView)v).getText()).append('\n');if(v instanceof ViewGroup)for(int i=0;i<((ViewGroup)v).getChildCount();i++)s.append(text(((ViewGroup)v).getChildAt(i)));return s.toString();}
    private static <T extends View>T find(View v,Class<T> c){if(c.isInstance(v))return c.cast(v);if(v instanceof ViewGroup)for(int i=0;i<((ViewGroup)v).getChildCount();i++){T found=find(((ViewGroup)v).getChildAt(i),c);if(found!=null)return found;}return null;}
    private static String all(NotesHistoryActivity a){StringBuilder s=new StringBuilder(text(a.getWindow().getDecorView()));ListView list=find(a.getWindow().getDecorView(),ListView.class);if(list!=null)for(int i=0;i<list.getAdapter().getCount();i++)s.append(text(list.getAdapter().getView(i,null,list)));return s.toString();}
    @Test public void unsyncedLocalNoteAppearsThenRefreshReflectsEditAndSoftDeleteWithoutRemoteCache()throws Exception{
        String key=note("life","本机刚写的记录🙂\n未同步也可查看");String queue=runtime.repository.snapshot().getJSONArray("operations").toString();NotesHistoryActivity activity=launch(null);
        await(()->activity.refresh.isEnabled()&&all(activity).contains("本机刚写的记录"));assertTrue(activity.state.getText().toString().contains("无需联网"));assertEquals(queue,runtime.repository.snapshot().getJSONArray("operations").toString());
        runtime.local.submit(()->{runtime.repository.edit(key,new JSONObject().put("text","本机编辑立即可见"));return null;}).get(5,TimeUnit.SECONDS);activity.refresh.performClick();await(()->activity.refresh.isEnabled()&&all(activity).contains("本机编辑立即可见"));assertFalse(all(activity).contains("本机刚写的记录"));
        runtime.local.submit(()->{runtime.repository.remove(key);return null;}).get(5,TimeUnit.SECONDS);activity.refresh.performClick();await(()->activity.refresh.isEnabled()&&all(activity).contains("没有符合筛选的记录"));assertFalse(all(activity).contains("本机编辑立即可见"));
    }
    @Test public void localHistoryModeAndUnsyncedBodySurviveActivityRecreation()throws Exception{
        note("work","旋转后仍从本机读取的工作记录");final NotesHistoryActivity activity=launch(null);await(()->activity.refresh.isEnabled()&&all(activity).contains("旋转后仍从本机读取"));
        Bundle saved=new Bundle();controller.saveInstanceState(saved).pause().stop().destroy();controller=null;assertTrue(saved.getBoolean("history.local"));final NotesHistoryActivity restored=launch(saved);await(()->restored.refresh.isEnabled()&&all(restored).contains("旋转后仍从本机读取"));assertTrue(restored.state.getText().toString().contains("本机记录"));
    }
}
