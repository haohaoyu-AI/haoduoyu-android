package xyz.haoduoyu.personal.modules;

import android.app.AlertDialog;
import android.content.Intent;
import android.os.Looper;
import android.view.View;
import android.view.ViewGroup;
import android.webkit.WebView;
import android.widget.Button;
import android.widget.ListView;
import android.widget.TextView;
import java.io.IOException;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.Shadows;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.LooperMode;
import org.robolectric.shadows.ShadowAlertDialog;
import xyz.haoduoyu.personal.NativeWorkbenchActivity;
import xyz.haoduoyu.personal.offline.ApiClient;
import static org.junit.Assert.*;

/** Real native views and scoped cache with isolated daily fixtures; no production transport. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk=28)
@LooperMode(LooperMode.Mode.PAUSED)
public final class TodoMonthActivityTest {
    private ActivityController<TodoMonthActivity> controller;
    private TodoMonthActivity activity;
    private final List<String> paths = new CopyOnWriteArrayList<>();
    private volatile String scope, blockedDate = "";
    private volatile int denied;
    private volatile boolean failDay;
    private final CountDownLatch entered = new CountDownLatch(1), release = new CountDownLatch(1);
    @Before public void isolate() {
        ModuleRuntime.resetForTests();scope = "SYNTHETIC-todo-month-" + UUID.randomUUID();
        ModuleRuntime.factory = authenticated -> {
            assertTrue(authenticated);final String sessionScope = scope;
            return new ModuleRuntime.Session(new ModuleApi() {
                public JSONObject object(String path) throws Exception {
                    assertTrue(path.matches("/api/v1/todos\\?date=[0-9]{4}-[0-9]{2}-[0-9]{2}"));paths.add(path);
                    String date = path.substring(path.indexOf('=') + 1);
                    if (date.equals(blockedDate)) {
                        entered.countDown();boolean ready = false;
                        // Deliberately return a late response even after cancellation.
                        while (!ready) try {ready = release.await(5, TimeUnit.SECONDS);if (!ready) throw new IOException("Synthetic latch timeout");} catch (InterruptedException ignored) { }
                    }
                    if (denied != 0) throw new ApiClient.ApiException(denied, "DENIED", "SYNTHETIC denied", denied == 429 ? 60000 : 0);
                    if (failDay && date.endsWith("-15")) throw new IOException("SYNTHETIC incomplete month");
                    JSONObject value = TodoMonthReaderTest.day(date);
                    if (date.endsWith("-04")) value.getJSONArray("items").put(TodoMonthReaderTest.row(date, 1).put("text", "SYNTHETIC open " + date + " " + sessionScope))
                            .put(TodoMonthReaderTest.row(date, 2).put("text", "SYNTHETIC done " + date).put("completed", true));
                    return value;
                }
                public JSONArray array(String path) {throw new AssertionError("No array endpoint");}
            }, sessionScope);
        };
    }
    @After public void close() {release.countDown();if (controller != null) controller.pause().stop().destroy();ModuleRuntime.resetForTests();}
    private void launch(boolean wait) throws Exception {
        controller = Robolectric.buildActivity(TodoMonthActivity.class, new Intent().putExtra("date", "2026-11-04")).setup();activity = controller.get();
        if (wait) await(() -> activity.refresh.isEnabled() && activity.state.getText().toString().contains("已更新"));
    }
    @Test public void nativeCalendarShowsCompleteCountsAndFiltersWithoutWebView() throws Exception {
        launch(true);assertNull(first(activity.getWindow().getDecorView(), WebView.class));
        assertTrue(all().contains("不含本机未同步变更"));assertTrue(all().contains("并非同一时刻快照"));
        assertTrue(all().contains("2 项 · 已完成 1 项 · 未完成 1 项"));assertTrue(all().contains("SYNTHETIC open"));assertTrue(all().contains("SYNTHETIC done"));
        click("未完成");assertTrue(all().contains("SYNTHETIC open"));assertFalse(all().contains("SYNTHETIC done"));
        click("已完成");assertFalse(all().contains("SYNTHETIC open"));assertTrue(all().contains("SYNTHETIC done"));
        assertNotNull(description(header(), "2026-11-04，2项，已完成1项"));
    }
    @Test public void dateNavigationPassesOnlyDateAndNeverServerVersionOrRows() throws Exception {
        launch(true);Button day=description(header(),"2026-11-06，");assertNotNull(day);day.performClick();idle();
        click("在主待办打开该日");Intent opened=Shadows.shadowOf(activity).getNextStartedActivity();assertNotNull(opened);
        assertEquals(NativeWorkbenchActivity.class.getName(),opened.getComponent().getClassName());assertEquals("2026-11-06",opened.getStringExtra("open_todo_date"));
        assertEquals(1,opened.getExtras().size());assertEquals(Intent.FLAG_ACTIVITY_CLEAR_TOP|Intent.FLAG_ACTIVITY_SINGLE_TOP,opened.getFlags());
    }
    @Test public void failingDailyReadRetainsLastCompleteMonthAndCache() throws Exception {
        launch(true);failDay=true;activity.reload();await(()->activity.refresh.isEnabled()&&activity.state.getText().toString().contains("刷新未完成"));
        assertTrue(all().contains("SYNTHETIC open"));ModuleCache.Entry saved=new ModuleCache(activity).read(scope,"todos-month:2026-11");
        assertNotNull(saved);assertTrue(saved.data.complete);assertEquals(30,saved.data.payload.getJSONArray("days").length());
    }
    @Test public void forbiddenRefreshHidesCacheAndClosesReadOnlyDetail() throws Exception {
        launch(true);ListView list=first(activity.getWindow().getDecorView(),ListView.class);
        int p=list.getHeaderViewsCount();list.performItemClick(list.getAdapter().getView(p,null,list),p,p);idle();AlertDialog detail=ShadowAlertDialog.getLatestAlertDialog();assertTrue(detail.isShowing());
        denied=403;activity.reload();await(()->activity.refresh.isEnabled()&&activity.content.getVisibility()!=View.VISIBLE);
        assertFalse(detail.isShowing());assertFalse(all().contains("SYNTHETIC open"));assertNotNull(new ModuleCache(activity).read(scope,"todos-month:2026-11"));
        click("全部");assertFalse(all().contains("SYNTHETIC open"));
    }
    @Test public void newMonthCannotBePollutedByLateOldMonthResponse() throws Exception {
        blockedDate="2026-11-01";launch(false);assertTrue(entered.await(3,TimeUnit.SECONDS));click("下月");
        await(()->activity.refresh.isEnabled()&&activity.state.getText().toString().contains("已更新")&&all().contains("2026-12"));
        release.countDown();await(()->paths.contains("/api/v1/todos?date=2026-11-30"));idle();
        assertNotNull(button(activity.getWindow().getDecorView(),"2026-12"));assertFalse(all().contains("SYNTHETIC open 2026-11"));
        assertTrue(all().contains("2026-12-01"));
    }
    @Test public void scopeChangeDoesNotDisplayAnotherWorkspacesCachedRows() throws Exception {
        launch(true);String old=scope;scope="SYNTHETIC-new-scope-"+UUID.randomUUID();blockedDate="2026-11-01";activity.reload();assertTrue(entered.await(3,TimeUnit.SECONDS));
        await(()->!all().contains("SYNTHETIC open"));assertFalse(all().contains(old));release.countDown();
        await(()->activity.refresh.isEnabled()&&all().contains(scope));assertFalse(all().contains(old));
    }
    @Test public void rateLimitDisablesRefreshAndNoFurtherDayRequestsAreMade() throws Exception {
        denied=429;launch(false);await(()->activity.state.getText().toString().contains("请稍后再试"));assertFalse(activity.refresh.isEnabled());assertEquals(1,paths.size());
        activity.refresh.performClick();idle();assertEquals(1,paths.size());assertFalse(all().contains("0 项 · 已完成"));
    }
    private static void idle(){Shadows.shadowOf(Looper.getMainLooper()).idle();}
    private View header(){ListView list=first(activity.getWindow().getDecorView(),ListView.class);return list.getAdapter().getView(0,null,list);}
    private void click(String label){Button b=button(activity.getWindow().getDecorView(),label);if(b==null)b=button(header(),label);assertNotNull("Missing button "+label,b);b.performClick();idle();}
    private String all(){StringBuilder value=new StringBuilder(text(activity.getWindow().getDecorView()));ListView list=first(activity.getWindow().getDecorView(),ListView.class);if(list!=null)for(int i=0;i<list.getAdapter().getCount();i++)value.append(text(list.getAdapter().getView(i,null,list)));return value.toString();}
    private static String text(View view){if(view==null)return "";StringBuilder out=new StringBuilder();if(view instanceof TextView)out.append(((TextView)view).getText()).append('\n');if(view instanceof ViewGroup)for(int i=0;i<((ViewGroup)view).getChildCount();i++)out.append(text(((ViewGroup)view).getChildAt(i)));return out.toString();}
    private static Button button(View view,String label){if(view instanceof Button&&label.contentEquals(((Button)view).getText()))return(Button)view;if(view instanceof ViewGroup)for(int i=0;i<((ViewGroup)view).getChildCount();i++){Button found=button(((ViewGroup)view).getChildAt(i),label);if(found!=null)return found;}return null;}
    private static Button description(View view,String prefix){if(view==null)return null;if(view instanceof Button&&view.getContentDescription()!=null&&view.getContentDescription().toString().startsWith(prefix))return(Button)view;if(view instanceof ViewGroup)for(int i=0;i<((ViewGroup)view).getChildCount();i++){Button found=description(((ViewGroup)view).getChildAt(i),prefix);if(found!=null)return found;}return null;}
    private static <T extends View>T first(View view,Class<T> type){if(type.isInstance(view))return type.cast(view);if(view instanceof ViewGroup)for(int i=0;i<((ViewGroup)view).getChildCount();i++){T found=first(((ViewGroup)view).getChildAt(i),type);if(found!=null)return found;}return null;}
    private static void await(BooleanSupplier ready)throws Exception{long end=System.nanoTime()+TimeUnit.SECONDS.toNanos(8);do{idle();if(ready.getAsBoolean())return;Thread.sleep(10);}while(System.nanoTime()<end);fail("Synthetic month work did not finish");}
}
