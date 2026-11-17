package xyz.haoduoyu.personal.modules;

import android.app.AlertDialog;
import android.app.Application;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.os.Looper;
import android.view.View;
import android.view.ViewGroup;
import android.webkit.WebView;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.ListView;
import android.widget.Spinner;
import android.widget.TextView;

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

import java.io.File;
import java.io.IOException;
import java.lang.reflect.Field;
import java.net.Proxy;
import java.net.ProxySelector;
import java.net.SocketAddress;
import java.net.URI;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.junit.Assert.*;

/** Real native controls with synthetic GET data; all outbound networking is forbidden. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 28, application = ReportsActivityTest.TestApplication.class)
@LooperMode(LooperMode.Mode.PAUSED)
public final class ReportsActivityTest {
    private ActivityController<ReportsActivity> controller;
    private ProxySelector oldProxy;
    private final List<URI> escaped = new CopyOnWriteArrayList<>();
    private final FakeApi api = new FakeApi();

    /** Keep synthetic cache paths below Windows native path limits, outside all real app data. */
    public static final class TestApplication extends Application {
        private File directory;
        @Override public synchronized File getNoBackupFilesDir() {
            if (directory == null) directory = new File(System.getProperty("java.io.tmpdir"), "ar-ui-" + UUID.randomUUID());
            if (!directory.isDirectory() && !directory.mkdirs()) throw new IllegalStateException("Cannot create isolated report test cache");
            return directory;
        }
    }
    @Before public void isolate() throws Exception {
        ModuleRuntime.resetForTests();
        ModuleRuntime.factory = authenticated -> { assertTrue("Reports require the verified read scope", authenticated); return new ModuleRuntime.Session(api, "reports-ui-synthetic-scope"); };
        oldProxy = ProxySelector.getDefault();
        ProxySelector.setDefault(new ProxySelector() {
            @Override public List<Proxy> select(URI uri) { escaped.add(uri); throw new SecurityException("No real network in report UI tests"); }
            @Override public void connectFailed(URI uri, SocketAddress address, IOException failure) { }
        });
        api.items = new JSONArray().put(report(1, "GPT", AIReportsReader.yesterday(), "# 报告主题\n<b>不是HTML</b>\n保留  两个空格。"))
                .put(report(2, "BOT", AIReportsReader.today(), "今天的独有内容"))
                .put(report(3, "GEMINI", AIReportsReader.yesterday(), "另一份昨天汇报"));
    }
    @After public void stop() {
        try { if (controller != null) { controller.pause().stop().destroy(); controller = null; } ModuleRuntime.resetForTests(); assertTrue(escaped.isEmpty()); }
        finally { ProxySelector.setDefault(oldProxy); }
    }

    @Test public void filtersAndCopiesRawText() throws Exception {
        ReportsActivity activity = launch(null); ready(activity, 2);
        assertTrue(field(activity, "date", android.widget.Button.class).getText().toString().contains(AIReportsReader.yesterday()));
        assertEquals(0, webViews(activity.getWindow().getDecorView()));
        assertEquals(1, api.paths.size());
        field(activity, "all", android.widget.Button.class).performClick();
        assertEquals(3, rows(activity));
        Spinner authors = field(activity, "authors", Spinner.class);
        for (int i = 0; i < authors.getAdapter().getCount(); i++) if ("GPT".equals(authors.getAdapter().getItem(i))) authors.setSelection(i);
        await(() -> rows(activity) == 1);
        field(activity, "search", EditText.class).setText("不是HTML");
        assertEquals(1, rows(activity));
        assertEquals("Filtering must not send additional report requests", 1, api.paths.size());
        ListView list = field(activity, "list", ListView.class);
        list.getAdapter().getView(0, null, list).performClick();
        AlertDialog dialog = ShadowAlertDialog.getLatestAlertDialog();
        TextView body = selectable(dialog.getWindow().getDecorView());
        assertNotNull(body); assertTrue(body.getText().toString().contains("<b>不是HTML</b>"));
        assertTrue(body.getText().toString().contains("保留  两个空格。"));
        assertFalse(body.getText().toString().startsWith(AIReportsReader.yesterday()));
        check(dialog.getWindow().getDecorView()).setChecked(true);
        String raw = api.items.getJSONObject(0).getString("content");
        assertEquals(raw, body.getText().toString());
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
        ClipboardManager clipboard = (ClipboardManager) activity.getSystemService(Context.CLIPBOARD_SERVICE);
        await(clipboard::hasPrimaryClip);
        assertEquals(raw, clipboard.getPrimaryClip().getItemAt(0).coerceToText(activity).toString());
        assertEquals("a", api.items.getJSONObject(0).getString("content_hash").substring(0, 1));
    }

    @Test public void sharingRequiresAnExplicitNativeAction() throws Exception {
        ReportsActivity activity = launch(null); ready(activity, 2);
        assertNull(Shadows.shadowOf(activity).peekNextStartedActivity());
        ListView list = field(activity, "list", ListView.class); list.getAdapter().getView(0, null, list).performClick();
        AlertDialog dialog = ShadowAlertDialog.getLatestAlertDialog();
        assertNull(Shadows.shadowOf(activity).peekNextStartedActivity());
        dialog.getButton(AlertDialog.BUTTON_NEUTRAL).performClick();
        await(() -> Shadows.shadowOf(activity).peekNextStartedActivity() != null);
        Intent chooser = Shadows.shadowOf(activity).getNextStartedActivity();
        assertEquals(Intent.ACTION_CHOOSER, chooser.getAction());
        Intent send = chooser.getParcelableExtra(Intent.EXTRA_INTENT);
        assertEquals(Intent.ACTION_SEND, send.getAction()); assertEquals("text/plain", send.getType());
        assertEquals(api.items.getJSONObject(0).getString("content"), send.getStringExtra(Intent.EXTRA_TEXT));
    }

    @Test public void cacheSurvivesPartialRefreshAndOfflineReopen() throws Exception {
        ReportsActivity activity = launch(null); ready(activity, 2);
        await(() -> state(activity).contains("已更新并保存离线副本"));
        api.partial = true;
        activity.reload();
        await(() -> state(activity).contains("刷新未完成"));
        assertEquals(2, rows(activity));
        controller.pause().stop().destroy(); controller = null;
        ModuleRuntime.resetForTests();
        ModuleRuntime.factory = authenticated -> { throw new IOException("Synthetic offline reopen"); };
        ReportsActivity reopened = launch(null);
        await(() -> {
            android.widget.Button offered = findButton(reopened.getWindow().getDecorView(), "查看上次离线副本");
            return offered != null && offered.getVisibility() == View.VISIBLE;
        });
        assertEquals("Unverified identity must not automatically display another saved scope", 0, rows(reopened));
        assertTrue(findButton(reopened.getWindow().getDecorView(), "查看上次离线副本").performClick());
        AlertDialog consent = ShadowAlertDialog.getLatestAlertDialog();
        assertEquals("查看离线副本", consent.getButton(AlertDialog.BUTTON_POSITIVE).getText().toString());
        assertTrue(consent.getButton(AlertDialog.BUTTON_POSITIVE).performClick());
        await(() -> state(reopened).contains("未在线核实"));
        assertEquals(2, rows(reopened));
        assertFalse(field(reopened, "empty", TextView.class).getText().toString().equals("暂无汇报"));
    }

    @Test public void failedFirstReadIsNotAnEmptySuccessAndStateRestores() throws Exception {
        api.failed = true;
        ReportsActivity activity = launch(null);
        await(() -> state(activity).contains("读取未完成"));
        assertEquals(0, rows(activity));
        assertTrue(field(activity, "empty", TextView.class).getText().toString().contains("尚未读取"));
        assertFalse(field(activity, "empty", TextView.class).getText().toString().contains("暂无"));
        field(activity, "all", android.widget.Button.class).performClick(); field(activity, "search", EditText.class).setText("筛选条件");
        Bundle saved = new Bundle(); controller.pause().saveInstanceState(saved).stop().destroy(); controller = null;
        ReportsActivity reopened = launch(saved);
        assertEquals("", field(reopened, "selectedDate", String.class));
        assertEquals("筛选条件", field(reopened, "search", EditText.class).getText().toString());
    }

    @Test public void accessDenialClosesAnOpenDetailWithoutDeletingItsCache() throws Exception {
        ReportsActivity activity = launch(null); ready(activity, 2);
        await(() -> state(activity).contains("已更新并保存离线副本"));
        ListView list = field(activity, "list", ListView.class); list.getAdapter().getView(0, null, list).performClick();
        AlertDialog open = ShadowAlertDialog.getLatestAlertDialog(); assertTrue(open.isShowing());
        api.denied = true; activity.reload();
        await(() -> state(activity).contains("登录或访问权限需要核对"));
        assertFalse(open.isShowing());
        assertEquals(View.GONE, activity.content.getVisibility());
        assertEquals(0, rows(activity));
        ModuleCache.Entry retained = new ModuleCache(activity).read("reports-ui-synthetic-scope", "ai-reports-all");
        assertNotNull(retained); assertEquals(3, retained.data.payload.getJSONArray("items").length());
    }

    private ReportsActivity launch(Bundle saved) {
        controller = Robolectric.buildActivity(ReportsActivity.class);
        if (saved == null) controller.create().start().resume().visible(); else controller.create(saved).start().restoreInstanceState(saved).resume().visible();
        return controller.get();
    }
    private static void ready(ReportsActivity activity, int count) throws Exception { await(() -> rows(activity) == count && (state(activity).contains("已更新") || state(activity).contains("已读取"))); }
    private static String state(ReportsActivity activity) { return activity.state.getText().toString(); }
    private static int rows(ReportsActivity activity) throws Exception { return field(activity, "list", ListView.class).getAdapter().getCount(); }
    private static void await(Callable<Boolean> check) throws Exception { long end = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(10); do { Shadows.shadowOf(Looper.getMainLooper()).idle(); if (check.call()) return; Thread.sleep(10); } while (System.nanoTime() < end); fail("Native report UI condition did not complete"); }
    private static <T> T field(Object target, String name, Class<T> kind) throws Exception { Field field = ReportsActivity.class.getDeclaredField(name); field.setAccessible(true); return kind.cast(field.get(target)); }
    private static TextView selectable(View view) { if (view instanceof TextView && ((TextView) view).isTextSelectable()) return (TextView) view; if (view instanceof ViewGroup) for (int i = 0; i < ((ViewGroup) view).getChildCount(); i++) { TextView found = selectable(((ViewGroup) view).getChildAt(i)); if (found != null) return found; } return null; }
    private static CheckBox check(View view) { if (view instanceof CheckBox) return (CheckBox) view; if (view instanceof ViewGroup) for (int i = 0; i < ((ViewGroup) view).getChildCount(); i++) { CheckBox found = check(((ViewGroup) view).getChildAt(i)); if (found != null) return found; } return null; }
    private static android.widget.Button findButton(View view, String label) { if (view instanceof android.widget.Button && label.contentEquals(((android.widget.Button) view).getText())) return (android.widget.Button) view; if (view instanceof ViewGroup) for (int i = 0; i < ((ViewGroup) view).getChildCount(); i++) { android.widget.Button found = findButton(((ViewGroup) view).getChildAt(i), label); if (found != null) return found; } return null; }
    private static int webViews(View view) { int count = view instanceof WebView ? 1 : 0; if (view instanceof ViewGroup) for (int i = 0; i < ((ViewGroup) view).getChildCount(); i++) count += webViews(((ViewGroup) view).getChildAt(i)); return count; }
    private static JSONObject report(int id, String author, String day, String body) throws Exception { return new JSONObject().put("id", String.format(java.util.Locale.ROOT, "00000000-0000-4000-8000-%012d", id)).put("author", author).put("content", day + "\r\n" + body).put("created_at", day + "T17:30:00.000Z").put("content_hash", "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"); }
    private static final class FakeApi implements ModuleApi {
        volatile JSONArray items = new JSONArray(); volatile boolean failed, partial, denied; final List<String> paths = new CopyOnWriteArrayList<>();
        @Override public JSONObject object(String path) throws Exception {
            paths.add(path);
            if (denied) throw new xyz.haoduoyu.personal.offline.ApiClient.ApiException(403, "FORBIDDEN", "Synthetic access denial");
            if (failed) throw new IOException("Synthetic read failure");
            if (!path.startsWith("/api/v1/ai-reports?offset=")) throw new IOException("Unexpected read path");
            if (partial) {
                if (!path.endsWith("offset=0")) throw new IOException("Synthetic interrupted later page");
                JSONArray hundred = new JSONArray(); for (int i = 0; i < 100; i++) hundred.put(report(100 + i, "GPT", AIReportsReader.yesterday(), "Partial record " + i));
                return new JSONObject().put("items", hundred).put("has_more", true);
            }
            return new JSONObject().put("items", new JSONArray(items.toString())).put("has_more", false);
        }
        @Override public JSONArray array(String path) { throw new AssertionError("Report library only has its GET object collection"); }
    }
}
