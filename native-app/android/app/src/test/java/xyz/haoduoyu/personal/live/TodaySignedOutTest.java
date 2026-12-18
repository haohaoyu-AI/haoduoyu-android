package xyz.haoduoyu.personal.live;

import android.Manifest;
import android.app.Notification;
import android.app.NotificationManager;
import android.content.Context;
import androidx.work.Configuration;
import androidx.work.Data;
import androidx.work.ListenableWorker;
import androidx.work.WorkInfo;
import androidx.work.WorkManager;
import androidx.work.Worker;
import androidx.work.WorkerFactory;
import androidx.work.WorkerParameters;
import androidx.work.testing.WorkManagerTestInitHelper;
import java.time.Instant;
import java.util.List;
import org.json.*;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.Shadows;
import org.robolectric.annotation.Config;
import static org.junit.Assert.*;

/**
 * 网站要登录以后（2026-12-17）：登录没了（App 里网页退出，或者挂件自己的请求最终被拒 401），
 * 挂件和通知栏不露正文、提示回 App 登录；没发出去的都留着，登录回来再交。全部是合成数据，不连网。
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 35)
public class TodaySignedOutTest {
    private Context c;
    private NotificationManager nm;
    private String today;
    private final TodayData.Wire realWire = TodayData.wire;
    private final TodayData.CookieSource realCookies = TodayData.cookies;

    @Before public void seed() throws Exception {
        c = RuntimeEnvironment.getApplication();
        Shadows.shadowOf(RuntimeEnvironment.getApplication()).grantPermissions(Manifest.permission.POST_NOTIFICATIONS);
        // Robolectric 不跑 AndroidX Startup：排上的后台活一律什么也不做，只看排没排。
        Configuration config = new Configuration.Builder().setWorkerFactory(new WorkerFactory() {
            @Override public ListenableWorker createWorker(Context context, String name, WorkerParameters parameters) {
                return new Worker(context, parameters) { @Override public Result doWork() { return Result.success(); } };
            }
        }).build();
        WorkManagerTestInitHelper.initializeTestWorkManager(c, config);
        nm = c.getSystemService(NotificationManager.class);
        Shadows.shadowOf(nm).setNotificationsEnabled(true);
        today = TodayData.day(Instant.now());
        JSONObject session = new JSONObject().put("id", "f1").put("version", 3).put("status", "paused")
                .put("todo_text", "合成专注待办").put("planned_seconds", JSONObject.NULL).put("focused_seconds", 60);
        TodayData.prefs(c).edit().putString(TodayData.OWNER,OWNER)
                .putString("tags",new JSONArray().put("合成标签").toString()).putString("selected","合成标签")
                .putString("rows", new JSONArray().put(new JSONObject().put("id", "t1").put("version", 2).put("text", "合成待办甲")).toString())
                .putString("date", today).putLong("updated", System.currentTimeMillis())
                .putString("cached-labels", new JSONObject().put("t1", "合成标签").toString())
                .putString("focus", new JSONObject().put("session", session)
                        .put("today", new JSONObject().put("date", today).put("total_seconds", 60)).toString())
                .putString("focus-command", new JSONObject().put("path", "/focus/sessions/f1/resume")
                        .put("body", new JSONObject().put("version", 3)).toString())
                .putString("record-r1", new JSONObject().put("id", "r1").put("focused_seconds", 30).toString())
                .putString(WidgetTodoWorker.FAILED + "d1", new JSONObject().put("create", "d1").put("text", "合成草稿").toString())
                .commit();
        TodayData.cookies = origin -> "matrix_session=synthetic";
    }

    @After public void restore() {
        TodayData.wire = realWire;
        TodayData.cookies = realCookies;
        TodayData.prefs(c).edit().clear().commit();
    }

    /** 通知栏那条今日待办上看得到的字：标题、正文、小字，加上展开后的列表。 */
    private String todayNotice() {
        Notification n = Shadows.shadowOf(nm).getNotification(TodaySurfaces.NOTICE);
        assertNotNull(n);
        StringBuilder all = new StringBuilder();
        for (String key : new String[]{Notification.EXTRA_TITLE, Notification.EXTRA_TEXT, Notification.EXTRA_SUB_TEXT})
            all.append(n.extras.getCharSequence(key)).append('\n');
        collect(TodaySurfaces.expanded(c, TodayData.rows(c)).apply(c, new android.widget.FrameLayout(c)), all);
        return all.toString();
    }

    private static void collect(android.view.View view, StringBuilder all) {
        if (view instanceof android.widget.TextView && view.getVisibility() == android.view.View.VISIBLE)
            all.append(((android.widget.TextView) view).getText()).append('\n');
        if (view instanceof android.view.ViewGroup)
            for (int i = 0; i < ((android.view.ViewGroup) view).getChildCount(); i++) collect(((android.view.ViewGroup) view).getChildAt(i), all);
    }

    private void assertUnsentKept() {
        assertTrue(TodayData.prefs(c).contains("focus-command"));
        assertTrue(TodayData.prefs(c).contains("record-r1"));
        assertTrue(TodayData.prefs(c).contains(WidgetTodoWorker.FAILED + "d1"));
        assertFalse("没登录不算网站拒绝", TodayData.prefs(c).contains("rejected-record-r1"));
        assertFalse(TodayData.prefs(c).contains("focus-feedback"));
    }

    @Test public void signingOutInTheAppHidesTodosTagsAndFocusTitleButKeepsUnsentWork() {
        TodaySurfaces.notifyToday(c);
        Focus.notify(c);
        assertTrue("合成数据本来看得到", todayNotice().contains("合成待办甲"));
        assertTrue(String.valueOf(Shadows.shadowOf(nm).getNotification(Focus.NOTICE).extras.getCharSequence(Notification.EXTRA_TITLE))
                .contains("合成专注待办"));

        TodaySurfaces.hide(c);

        String shown = todayNotice();
        assertFalse(shown, shown.contains("合成待办甲"));
        assertTrue(shown, shown.contains("请回 App 登录后查看"));
        assertTrue(shown, shown.contains("未登录"));
        assertEquals("今日待办", TodaySurfaces.heading(c, 0));
        assertNull("跨设备专注的待办名也不露", Shadows.shadowOf(nm).getNotification(Focus.NOTICE));
        assertEquals("—", Focus.today(c));
        assertEquals(0, WidgetTags.filtered(c).length());
        assertFalse(TodayData.prefs(c).contains("rows"));
        assertFalse(TodayData.prefs(c).contains("cached-labels"));
        assertFalse(TodayData.prefs(c).contains("focus"));
        assertUnsentKept();
    }

    @Test public void aFinal401HidesContentKeepsDraftsAndFocusWorkAndLoggingBackInRestoresEverything() throws Exception {
        Focus.notify(c);
        assertNotNull(Shadows.shadowOf(nm).getNotification(Focus.NOTICE));
        TodayData.wire = (base, path, method, change, cookie) -> {
            if (path.equals("/auth/me")) return identity(OWNER);
            throw new TodayData.ApiError(401, "LOGIN_REQUIRED");
        };
        TodayWorker.refreshRows(c);
        assertTrue(TodayData.signedOut(c));
        assertNull(Shadows.shadowOf(nm).getNotification(Focus.NOTICE));
        assertFalse(todayNotice().contains("合成待办甲"));
        assertTrue(todayNotice().contains("请回 App 登录后查看"));

        // 专注的核对命令、离线时段：没登录时一条都不丢，也不排重试。
        assertFalse(Focus.sync(c));
        assertUnsentKept();

        // 挂件新加的一条：原文留着，写明是没登录。
        Data data = new Data.Builder().putString(TodayData.OWNER,OWNER).putString("create", "d2").putString("text", "合成新草稿")
                .putString("date", today).putString("tag", "全部").build();
        assertEquals(ListenableWorker.Result.failure(), WidgetTodoWorker.submit(c, data));
        JSONObject draft = Focus.read(c, WidgetTodoWorker.FAILED + "d2");
        assertEquals("合成新草稿", draft.getString("text"));
        assertEquals("未登录", draft.getString("reason"));
        assertFalse(todayNotice().contains("合成待办甲"));

        // 回 App 登录了：第一次读到待办就恢复，留着的专注操作马上补交。
        JSONObject item = new JSONObject().put("id", "t2").put("text", "合成待办乙").put("version", 1).put("completed", false);
        TodayData.wire = (base, path, method, change, cookie) -> path.equals("/auth/me") ? identity(OWNER) : path.startsWith("/todos?date=")
                ? new JSONObject().put("date", today).put("items", new JSONArray().put(item)) : new JSONObject();
        TodayWorker.refreshRows(c);
        assertFalse(TodayData.signedOut(c));
        String shown = todayNotice();
        assertTrue(shown, shown.contains("合成待办乙"));
        assertFalse(shown, shown.contains("请回 App 登录后查看"));
        List<WorkInfo> sync = WorkManager.getInstance(c).getWorkInfosForUniqueWork("focus-sync").get();
        assertFalse("登录回来马上补交专注", sync.isEmpty());
        assertTrue(TodayData.prefs(c).contains(WidgetTodoWorker.FAILED + "d1"));
        assertTrue(TodayData.prefs(c).contains(WidgetTodoWorker.FAILED + "d2"));
    }

    @Test public void otherRefusalsStillBehaveAsBefore() throws Exception {
        // 不是登录的问题（比如版本冲突 409）：照旧，命令按网站的结果收掉，不会被当成没登录。
        TodayData.wire = (base, path, method, change, cookie) -> { if (path.equals("/auth/me")) return identity(OWNER); throw new TodayData.ApiError(409, "VERSION_CONFLICT"); };
        Focus.sync(c);
        assertFalse(TodayData.signedOut(c));
        assertFalse(TodayData.prefs(c).contains("focus-command"));
        assertTrue(TodayData.prefs(c).contains("rejected-record-r1"));
    }

    private static final String OWNER = "a".repeat(64);
    private static JSONObject identity(String scope) throws JSONException {
        return new JSONObject().put("id","public-business").put("publicBusiness",true)
                .put("login",true).put("recordingScope",scope);
    }

    private JSONObject todos() throws JSONException {
        return new JSONObject().put("date",today).put("items",new JSONArray()
                .put(new JSONObject().put("id","t1").put("text","合成新待办").put("version",1).put("completed",false)));
    }

    @Test public void focusFirst401InvalidatesBothNoticesAndEveryOldEntry() throws Exception {
        TodaySurfaces.notifyToday(c);
        Focus.notify(c);
        assertTrue(todayNotice().contains("合成待办甲"));
        assertNotNull(Shadows.shadowOf(nm).getNotification(Focus.NOTICE));
        long before = TodayData.epoch(c);
        TodayData.wire = (base,path,method,change,cookie) -> {
            if ("/auth/me".equals(path)) return identity(OWNER);
            assertEquals("/focus/current",path);
            throw new TodayData.ApiError(401,"LOGIN_REQUIRED");
        };
        try { Focus.refresh(c); fail(); } catch (TodayData.ApiError e) { assertEquals(401,e.status); }
        assertTrue(todayNotice().contains("请回 App 登录后查看"));
        assertNull(Shadows.shadowOf(nm).getNotification(Focus.NOTICE));
        Notification todo = Shadows.shadowOf(nm).getNotification(TodaySurfaces.NOTICE);
        assertTrue(todo.actions == null || todo.actions.length == 0);
        assertTrue(WidgetTags.names(c).isEmpty());
        assertFalse(TodayData.prefs(c).contains("selected"));
        assertFalse(TodayData.prefs(c).contains("tags"));
        for (String action : new String[]{"add","retry","more","failures","focus"}) {
            android.content.Intent intent = WidgetEntry.intent(c,action).putExtra(TodayData.EPOCH,before)
                    .putExtra("failed",WidgetTodoWorker.FAILED+"d1");
            WidgetEntry entry = org.robolectric.Robolectric.buildActivity(WidgetEntry.class,intent).create().get();
            assertTrue(entry.isFinishing());
        }
        assertUnsentKept();
    }

    @Test public void differentOwnerOrPublicAliasCannotReadOrUploadThePreviousWork() throws Exception {
        android.content.Intent old = WidgetEntry.intent(c,"retry").putExtra("failed",WidgetTodoWorker.FAILED+"d1");
        TodaySurfaces.signedOut(c);
        for (String scope : new String[]{"b".repeat(64), "", "not-a-scope"}) {
            TodayData.wire = (base,path,method,change,cookie) -> {
                assertEquals("/auth/me",path);
                return scope.isEmpty() ? new JSONObject().put("publicBusiness",true) : identity(scope);
            };
            TodayWorker.refreshRows(c);
            assertTrue(TodayData.signedOut(c));
            assertFalse(Focus.sync(c));
            assertUnsentKept();
        }
        TodayData.wire = (base,path,method,change,cookie) -> {
            assertEquals("matrix_session=synthetic",cookie);
            if (path.equals("/auth/me")) {
                TodayData.cookies = origin -> "matrix_session=different";
                return identity(OWNER);
            }
            return todos();
        };
        TodayWorker.refreshRows(c);
        assertFalse(TodayData.signedOut(c));
        assertTrue(todayNotice().contains("合成新待办"));
        assertTrue(org.robolectric.Robolectric.buildActivity(WidgetEntry.class,old).create().get().isFinishing());
        assertUnsentKept();
    }

    @Test public void lateResponseCannotReopenAfterSignOut() throws Exception {
        TodayData.wire = (base,path,method,change,cookie) -> {
            if (path.equals("/auth/me")) return identity(OWNER);
            TodaySurfaces.hide(c);
            return path.startsWith("/todos") ? todos() : new JSONObject().put("session",new JSONObject().put("todo_text","迟到"));
        };
        TodayWorker.refreshRows(c);
        assertTrue(TodayData.signedOut(c));
        assertFalse(TodayData.prefs(c).contains("rows"));
        TodayData.prefs(c).edit().putBoolean(TodayData.SIGNED_OUT,false).remove("focus-command").commit();
        try { Focus.refresh(c); fail(); } catch (TodayData.ApiError e) { assertEquals(401,e.status); }
        assertFalse(TodayData.prefs(c).contains("focus"));
        assertTrue(TodayData.signedOut(c));
    }

    @Test public void firstLoginDoesNotAdoptUnattributedWorkOrReplayPublicWrites() throws Exception {
        TodayData.prefs(c).edit().remove(TodayData.OWNER).remove(TodayData.LOGIN_FLAG).commit();
        java.util.List<String> sent = new java.util.ArrayList<>();
        TodayData.wire = (base,path,method,change,cookie) -> {
            sent.add(path);
            if (cookie == null) throw new TodayData.ApiError(401,"LOGIN_REQUIRED");
            if (path.equals("/auth/me")) return identity(OWNER);
            return todos();
        };
        TodayWorker.refreshRows(c);
        assertEquals(java.util.Arrays.asList("/todos?date="+today,"/auth/me","/todos?date="+today),sent);
        assertEquals(OWNER,TodayData.owner(c));
        for (String key : new String[]{"record-r1","focus-command",WidgetTodoWorker.FAILED+"d1"}) {
            assertFalse(TodayData.prefs(c).contains(key));
            assertTrue(TodayData.prefs(c).contains("unverified-"+key));
        }
        assertFalse(Focus.sync(c));
        assertEquals(3,sent.size());
    }

    @Test public void focusWriteChecksOwnerEvenWithoutLogoutSignal() throws Exception {
        TodayData.wire = (base,path,method,change,cookie) -> {
            assertEquals("/auth/me",path);
            return identity("b".repeat(64));
        };
        assertFalse(Focus.sync(c));
        assertTrue(TodayData.signedOut(c));
        assertUnsentKept();
    }

    @Test public void logoutDismissesAnOpenRetryDialogAndPreservesItsDraft() {
        String key = WidgetTodoWorker.FAILED + "d1";
        android.content.Intent retry = WidgetEntry.intent(c,"retry").putExtra("failed",key);
        WidgetEntry screen = org.robolectric.Robolectric.buildActivity(WidgetEntry.class,retry).setup().get();
        android.app.AlertDialog dialog = org.robolectric.shadows.ShadowAlertDialog.getLatestAlertDialog();
        assertNotNull(dialog);
        assertTrue(dialog.isShowing());
        assertFalse(screen.isFinishing());
        TodaySurfaces.signedOut(c);
        Shadows.shadowOf(android.os.Looper.getMainLooper()).idle();
        assertTrue(screen.isFinishing());
        assertFalse(dialog.isShowing());
        assertEquals("合成草稿", Focus.read(c,key).optString("text"));
        assertUnsentKept();
    }

    @Test public void logoutSuppressesLocalFocusAndRejectsItsStaleActionAfterLogin() throws Exception {
        JSONObject local = new JSONObject().put("id","local-timer").put("status","paused")
                .put("version",5).put("focused_seconds",45);
        TodayData.prefs(c).edit().putString("local-focus",local.toString()).commit();
        android.content.Intent finish = new android.content.Intent(c,TodayWidget.class)
                .setAction(Focus.ACTION).putExtra(TodayData.EPOCH,TodayData.epoch(c))
                .putExtra("operation","finish").putExtra("id","local-timer").putExtra("version",5L);
        Focus.notify(c);
        assertNotNull(Shadows.shadowOf(nm).getNotification(Focus.NOTICE));
        TodaySurfaces.signedOut(c);
        assertNull(Shadows.shadowOf(nm).getNotification(Focus.NOTICE));
        new TodayWidget().onReceive(c,finish);
        assertEquals("local-timer",Focus.read(c,"local-focus").getString("id"));
        TodayData.wire = (base,path,method,change,cookie) -> path.equals("/auth/me") ? identity(OWNER) : todos();
        TodayWorker.refreshRows(c);
        assertFalse(TodayData.signedOut(c));
        assertNotNull(Shadows.shadowOf(nm).getNotification(Focus.NOTICE));
        new TodayWidget().onReceive(c,finish);
        assertEquals(45,Focus.read(c,"local-focus").getInt("focused_seconds"));
        assertUnsentKept();
    }
}
