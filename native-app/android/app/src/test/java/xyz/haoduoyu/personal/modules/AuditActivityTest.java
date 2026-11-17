package xyz.haoduoyu.personal.modules;

import android.app.AlertDialog;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.os.Looper;
import android.view.View;
import android.view.ViewGroup;
import android.webkit.WebView;
import android.widget.Button;
import android.widget.EditText;
import android.widget.ListView;
import android.widget.TextView;
import java.io.IOException;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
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
import xyz.haoduoyu.personal.MainActivity;
import xyz.haoduoyu.personal.offline.ApiClient;
import static org.junit.Assert.*;

/** Real native controls and scoped cache, entirely synthetic read-only responses. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk=28)
@LooperMode(LooperMode.Mode.PAUSED)
public final class AuditActivityTest {
    private static final String CACHE_KEY = "audit-summary-latest-200";
    private ActivityController<AuditActivity> controller;
    private AuditActivity activity;
    private volatile String scope;
    private volatile int denied, blockedCall;
    private volatile boolean failedRead, failedIdentity;
    private final AtomicInteger calls = new AtomicInteger();
    private final List<String> paths = new CopyOnWriteArrayList<>();
    private final CountDownLatch entered = new CountDownLatch(1), release = new CountDownLatch(1), left = new CountDownLatch(1);
    @Before public void isolate() {
        ModuleRuntime.resetForTests();scope = "SYNTHETIC-audit-" + UUID.randomUUID();
        ModuleRuntime.factory = authenticated -> {
            assertTrue(authenticated);if (failedIdentity) throw new IOException("SYNTHETIC offline identity");final String sessionScope = scope;
            return new ModuleRuntime.Session(new ModuleApi() {
                public JSONObject object(String path) {throw new AssertionError("No key or object request: " + path);}
                public JSONArray array(String path) throws Exception {
                    assertEquals("/api/v1/audit", path);paths.add(path);int call = calls.incrementAndGet();
                    if (call == blockedCall) {
                        entered.countDown();boolean done = false, interrupted = false;
                        while (!done) try {done = release.await(5, TimeUnit.SECONDS);if (!done) throw new IOException("Synthetic latch timeout");} catch (InterruptedException ignored) {interrupted = true;}
                        if (interrupted) Thread.currentThread().interrupt();left.countDown();
                    }
                    if (denied != 0) throw new ApiClient.ApiException(denied, "DENIED", "SYNTHETIC denied", denied == 429 ? 60000 : 0);
                    if (failedRead) throw new IOException("SYNTHETIC read failure");
                    return new JSONArray().put(AuditReaderTest.row(2).put("action", "article.update").put("entity_label", "SYNTHETIC newest call " + call + " " + sessionScope))
                            .put(AuditReaderTest.row(1).put("action", "auth.login").put("entity_label", JSONObject.NULL).put("entity_id", JSONObject.NULL));
                }
            }, sessionScope);
        };
    }
    @After public void close() {release.countDown();if (controller != null) controller.pause().stop().destroy();ModuleRuntime.resetForTests();}
    private void launch(boolean wait) throws Exception {
        controller = Robolectric.buildActivity(AuditActivity.class).setup();activity = controller.get();
        if (wait) await(() -> activity.refresh.isEnabled() && activity.state.getText().toString().contains("已更新"));
    }
    @Test public void nativeSummariesSearchAndActionFilterNeverExposeRawDetailOrKeys() throws Exception {
        launch(true);assertNull(first(activity.getWindow().getDecorView(), WebView.class));assertTrue(all().contains("最近最多 200 条"));assertTrue(all().contains("不是全部历史"));
        assertEquals(1, paths.size());assertEquals("/api/v1/audit", paths.get(0));assertTrue(all().contains("article.update"));assertTrue(all().contains("auth.login"));assertFalse(all().contains("NEVER_CACHE_DETAIL"));
        EditText search = first(activity.getWindow().getDecorView(), EditText.class);search.setText("newest");idle();assertEquals(1, list().getAdapter().getCount());
        search.setText("");click("操作筛选 · 全部");AlertDialog filter = ShadowAlertDialog.getLatestAlertDialog();ListView choices = filter.getListView();
        for (int i = 0; i < choices.getAdapter().getCount(); i++) if ("auth.login".equals(choices.getAdapter().getItem(i))) {choices.performItemClick(null, i, i);break;}
        idle();assertEquals(1, list().getAdapter().getCount());assertTrue(text(list().getAdapter().getView(0,null,list())).contains("auth.login"));
        ModuleCache.Entry cached = new ModuleCache(activity).read(scope, CACHE_KEY);assertNotNull(cached);assertFalse(cached.data.payload.toString().contains("NEVER_CACHE_DETAIL"));
    }
    @Test public void detailAndClipboardContainOnlyAllowedSummaryAndNoWrites() throws Exception {
        launch(true);openRow(0);AlertDialog detail = ShadowAlertDialog.getLatestAlertDialog();String shown = text(detail.getWindow().getDecorView());
        assertTrue(shown.contains("未展示原始 detail"));assertFalse(shown.contains("NEVER_CACHE_DETAIL"));assertTrue(shown.contains("对象标识：synthetic-article"));
        detail.getButton(AlertDialog.BUTTON_NEUTRAL).performClick();idle();ClipboardManager clipboard = (ClipboardManager)activity.getSystemService(Context.CLIPBOARD_SERVICE);
        assertNotNull(clipboard.getPrimaryClip());String copied = clipboard.getPrimaryClip().getItemAt(0).getText().toString();assertTrue(copied.contains("日志标识："));assertFalse(copied.contains("NEVER_CACHE_DETAIL"));
        assertEquals(1, paths.size());assertNull(Shadows.shadowOf(activity).getNextStartedActivity());
    }
    @Test public void readFailureRetainsOnlyLastSanitizedCompleteWindow() throws Exception {
        launch(true);failedRead = true;activity.reload();await(() -> activity.refresh.isEnabled() && activity.state.getText().toString().contains("刷新未完成"));
        assertTrue(all().contains("SYNTHETIC newest call 1"));ModuleCache.Entry saved = new ModuleCache(activity).read(scope, CACHE_KEY);assertTrue(saved.data.complete);
        assertEquals("latest-up-to-200", saved.data.payload.getString("coverage"));assertFalse(saved.data.payload.toString().contains("NEVER_CACHE_DETAIL"));
    }
    @Test public void forbiddenResponseClosesDetailsHidesRowsAndUsesExistingLoginOnlyOnTap() throws Exception {
        launch(true);openRow(0);AlertDialog detail = ShadowAlertDialog.getLatestAlertDialog();denied = 403;activity.reload();
        await(() -> activity.refresh.isEnabled() && activity.content.getVisibility() != View.VISIBLE);assertFalse(detail.isShowing());assertEquals(0,list().getAdapter().getCount());
        assertNull(Shadows.shadowOf(activity).getNextStartedActivity());assertNotNull(new ModuleCache(activity).read(scope,CACHE_KEY));
        click("查看现有登录入口");Intent intent = Shadows.shadowOf(activity).getNextStartedActivity();assertEquals(MainActivity.class.getName(), intent.getComponent().getClassName());assertTrue(intent.getBooleanExtra(MainActivity.EXPLICIT_WEB_EXTRA,false));
    }
    @Test public void scopeChangeHidesPreviousRowsBeforeNewScopeFinishes() throws Exception {
        launch(true);String old = scope;scope = "SYNTHETIC-other-" + UUID.randomUUID();blockedCall = 2;activity.reload();assertTrue(entered.await(3,TimeUnit.SECONDS));
        await(() -> list().getAdapter().getCount() == 0);assertFalse(all().contains(old));release.countDown();
        await(() -> activity.refresh.isEnabled() && all().contains(scope));assertFalse(all().contains(old));
    }
    @Test public void cancelledOldRequestCannotReplaceLatestUi() throws Exception {
        launch(true);blockedCall = 2;activity.reload();assertTrue(entered.await(3,TimeUnit.SECONDS));activity.reload();
        await(() -> activity.refresh.isEnabled() && all().contains("SYNTHETIC newest call 3"));release.countDown();assertTrue(left.await(3,TimeUnit.SECONDS));idle();
        assertTrue(all().contains("SYNTHETIC newest call 3"));assertFalse(all().contains("SYNTHETIC newest call 2"));
    }
    @Test public void offlineIdentityRequiresExplicitConfirmationBeforeShowingPreviousScope() throws Exception {
        launch(true);failedIdentity = true;activity.reload();await(() -> activity.refresh.isEnabled() && button(activity.getWindow().getDecorView(),"查看上次离线副本") != null);
        assertEquals(0,list().getAdapter().getCount());assertNotEquals(View.VISIBLE,activity.content.getVisibility());
        click("查看上次离线副本");AlertDialog prompt = ShadowAlertDialog.getLatestAlertDialog();assertEquals(0,list().getAdapter().getCount());prompt.getButton(AlertDialog.BUTTON_POSITIVE).performClick();idle();
        assertTrue(all().contains("SYNTHETIC newest call 1"));assertTrue(activity.state.getText().toString().contains("身份未在线核实"));
    }
    @Test public void rateLimitDisablesRefreshWithoutRetryOrInventingEmptyHistory() throws Exception {
        denied = 429;launch(false);await(() -> activity.state.getText().toString().contains("请稍后再试"));assertFalse(activity.refresh.isEnabled());assertEquals(1,paths.size());
        activity.refresh.performClick();idle();assertEquals(1,paths.size());assertFalse(all().contains("本次副本 0 条"));
    }
    private static void idle() {Shadows.shadowOf(Looper.getMainLooper()).idle();}
    private ListView list() {return first(activity.getWindow().getDecorView(),ListView.class);}
    private void openRow(int position) {ListView list=list();list.performItemClick(list.getAdapter().getView(position,null,list),position,position);idle();}
    private void click(String label) {Button b=button(activity.getWindow().getDecorView(),label);assertNotNull("Missing "+label,b);b.performClick();idle();}
    private String all() {StringBuilder value=new StringBuilder(text(activity.getWindow().getDecorView()));ListView list=list();if(list!=null)for(int i=0;i<list.getAdapter().getCount();i++)value.append(text(list.getAdapter().getView(i,null,list)));return value.toString();}
    private static String text(View view) {StringBuilder out=new StringBuilder();if(view instanceof TextView)out.append(((TextView)view).getText()).append('\n');if(view instanceof ViewGroup)for(int i=0;i<((ViewGroup)view).getChildCount();i++)out.append(text(((ViewGroup)view).getChildAt(i)));return out.toString();}
    private static Button button(View view,String label) {if(view instanceof Button&&label.contentEquals(((Button)view).getText()))return(Button)view;if(view instanceof ViewGroup)for(int i=0;i<((ViewGroup)view).getChildCount();i++){Button b=button(((ViewGroup)view).getChildAt(i),label);if(b!=null)return b;}return null;}
    private static <T extends View>T first(View view,Class<T> type) {if(type.isInstance(view))return type.cast(view);if(view instanceof ViewGroup)for(int i=0;i<((ViewGroup)view).getChildCount();i++){T found=first(((ViewGroup)view).getChildAt(i),type);if(found!=null)return found;}return null;}
    private static void await(BooleanSupplier ready)throws Exception {long end=System.nanoTime()+TimeUnit.SECONDS.toNanos(8);do{idle();if(ready.getAsBoolean())return;Thread.sleep(10);}while(System.nanoTime()<end);fail("Synthetic audit work did not finish");}
}
