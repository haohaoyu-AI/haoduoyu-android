package xyz.haoduoyu.personal.modules;

import android.app.AlertDialog;
import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Insets;
import android.os.Bundle;
import android.os.Looper;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.webkit.WebView;
import android.widget.Button;
import android.widget.CheckBox;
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
import org.robolectric.annotation.GraphicsMode;
import org.robolectric.annotation.LooperMode;
import org.robolectric.annotation.SQLiteMode;
import org.robolectric.shadows.ShadowAlertDialog;
import xyz.haoduoyu.personal.NativePageShell;
import xyz.haoduoyu.personal.NativeWorkbenchActivity;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.lang.reflect.Field;
import java.net.Proxy;
import java.net.ProxySelector;
import java.net.SocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import static org.junit.Assert.*;
import static xyz.haoduoyu.personal.modules.DiagnosisReaderTest.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 28)
@LooperMode(LooperMode.Mode.PAUSED)
@SQLiteMode(SQLiteMode.Mode.NATIVE)
public final class NativeAiDiagnosisActivityTest {
    private Context context;
    private ActivityController<NativeAiDiagnosisActivity> controller;
    private ProxySelector priorProxy;
    private final AtomicInteger opened = new AtomicInteger();
    private final List<URI> escaped = new CopyOnWriteArrayList<>();
    private final List<CountDownLatch> gates = new ArrayList<>();
    @Before public void isolate() {
        ModuleRuntime.resetForTests(); context = RuntimeEnvironment.getApplication(); context.deleteDatabase(LocalDiagnosisStore.DATABASE);
        ModuleRuntime.factory = authenticated -> { opened.incrementAndGet(); throw new IOException("synthetic offline; no real network"); };
        priorProxy = ProxySelector.getDefault();
        ProxySelector.setDefault(new ProxySelector() {
            public List<Proxy> select(URI uri) { escaped.add(uri); throw new SecurityException("No real network allowed"); }
            public void connectFailed(URI uri, SocketAddress address, IOException error) { }
        });
    }
    @After public void stop() {
        for (CountDownLatch gate : gates) while (gate.getCount() > 0) gate.countDown();
        if (controller != null) controller.pause().stop().destroy(); ModuleRuntime.resetForTests(); ProxySelector.setDefault(priorProxy);
        assertTrue("No real network request may escape", escaped.isEmpty());
        assertFalse("Diagnosis must never open the core/outbox", context.getDatabasePath("haoduoyu-offline.db").exists());
    }
    private NativeAiDiagnosisActivity launch(String tab) throws Exception {
        Intent intent = new Intent(context, NativeAiDiagnosisActivity.class).putExtra("diagnosis_tab", tab).putExtra("date", "2026-11-09");
        controller = Robolectric.buildActivity(NativeAiDiagnosisActivity.class, intent);
        controller.get().setTheme(android.R.style.Theme_Material_Light_NoActionBar);
        controller.create().start().resume().visible(); await(() -> field("local") != null); return controller.get();
    }
    private void seed(JSONObject... reports) throws Exception { try (LocalDiagnosisStore store = new LocalDiagnosisStore(context)) { store.importVerified(SCOPE_A, data(reports), java.time.Instant.parse("2026-11-09T01:00:00Z").toEpochMilli()); } }
    private NativePageShell shell() { return (NativePageShell) field("shell"); }
    private Object field(String name) {
        try { Field field = NativeAiDiagnosisActivity.class.getDeclaredField(name); field.setAccessible(true); return field.get(controller.get()); }
        catch (Exception failure) { throw new AssertionError(failure); }
    }
    private View tag(String name) { return shell().host.findViewWithTag(name); }
    private void tap(String name) { View view = tag(name); assertNotNull(name, view); assertTrue(name, view.performClick()); Shadows.shadowOf(Looper.getMainLooper()).idle(); }
    private static void await(BooleanSupplier condition) throws Exception {
        long limit = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        do { Shadows.shadowOf(Looper.getMainLooper()).idle(); if (condition.getAsBoolean()) return; Thread.sleep(5); } while (System.nanoTime() < limit);
        fail("Synthetic asynchronous operation exceeded 10 seconds");
    }
    @Test public void enteringAndReadingSavedReportsNeedNoNetworkIdentityOrWebView() throws Exception {
        seed(row(1, "# 离线原文\n" + "已保存的段落。".repeat(90) + "\n完整报告尾部")); launch("help");
        assertEquals(0, opened.get()); assertEquals("AI诊断", shell().heading.getText().toString());
        assertEquals(View.VISIBLE, tag("diagnosis_help_panel").getVisibility()); assertFalse(tag("diagnosis_run_unavailable").isEnabled());
        assertFalse(tag("diagnosis_model").isEnabled());
        tap("diagnosis_tab_reports"); tap("diagnosis_day:2026-11-10"); assertNull(tag("diagnosis_run:" + id(1)));
        tap("diagnosis_tab_help"); tap("diagnosis_open_reports");
        assertNotNull(tag("diagnosis_run:" + id(1))); assertEquals(0, opened.get()); assertEquals(0, webViews(shell().host));
        assertTrue(((TextView) tag("diagnosis_inline_text")).getText().toString().endsWith("完整报告尾部"));
        tap("diagnosis_read:" + id(1)); assertTrue(ShadowAlertDialog.getLatestAlertDialog().isShowing()); assertEquals(0, opened.get());
    }
    @Test public void corruptLocalStoreIsAnUnavailableStateNotAnEmptyReportSet() throws Exception {
        seed(row(1, "retained original"));
        try (LocalDiagnosisStore store = new LocalDiagnosisStore(context)) { store.getWritableDatabase().execSQL("UPDATE diagnosis_runs SET sha256='damaged'"); }
        Intent intent = new Intent(context, NativeAiDiagnosisActivity.class).putExtra("diagnosis_tab", "reports");
        controller = Robolectric.buildActivity(NativeAiDiagnosisActivity.class, intent); controller.get().setTheme(android.R.style.Theme_Material_Light_NoActionBar);
        controller.create().start().resume().visible();
        await(() -> ((TextView) tag("diagnosis_local_state")).getText().toString().contains("未完整读取"));
        assertNull(field("local")); assertTrue(((TextView) tag("diagnosis_latest")).getText().toString().contains("不能判断")); assertEquals(0, opened.get());
    }

    @Test public void dateAndMonthNavigationNeverFetchesAndKeepsSelectedDate() throws Exception {
        seed(row(1, "report")); launch("reports"); tap("diagnosis_next_month");
        assertEquals("2026年12月", ((TextView) tag("diagnosis_month")).getText().toString());
        assertTrue(((TextView) tag("diagnosis_selected_date")).getText().toString().startsWith("2026-11-09"));
        tap("diagnosis_day:2026-12-01"); assertTrue(((TextView) tag("diagnosis_selected_date")).getText().toString().startsWith("2026-12-01"));
        tap("diagnosis_previous_month"); assertEquals(0, opened.get());
    }
    @Test public void onlyExplicitImportReadsTheVerifiedCurrentScopeAndNeverImportsCachedRows() throws Exception {
        seed(row(1, "old device report"));
        new ModuleCache(context).write(SCOPE_B, DiagnosisReader.CACHE_KEY, data(row(3, "untrusted old cache")), 1);
        List<String> paths = new CopyOnWriteArrayList<>();
        ModuleRuntime.factory = authenticated -> {
            assertTrue(authenticated); opened.incrementAndGet();
            return new ModuleRuntime.Session(new ModuleApi() {
                public JSONObject object(String path) throws Exception { paths.add(path); return new JSONObject().put("items", new JSONArray().put(row(2, "fresh B"))).put("has_more", false); }
                public JSONArray array(String path) { throw new AssertionError("Unexpected API endpoint"); }
            }, SCOPE_B);
        };
        launch("reports"); assertEquals(0, opened.get()); tap("diagnosis_import_online");
        await(() -> !((Boolean) field("busy")));
        assertEquals(1, opened.get()); assertEquals(java.util.Collections.singletonList("/api/v1/openai-review/runs?offset=0"), paths);
        assertNotNull(tag("diagnosis_run:" + id(2))); assertNull(tag("diagnosis_run:" + id(3))); assertNull(tag("diagnosis_run:" + id(1)));
        try (LocalDiagnosisStore store = new LocalDiagnosisStore(context)) {
            assertEquals(SCOPE_B, store.readSelected().payload.getString("scope"));
            assertEquals(2, store.readSelected().payload.getJSONArray("sources").length());
            assertEquals("old device report", store.selectSource(SCOPE_A).payload.getJSONArray("items").getJSONObject(0).getString("report_markdown"));
        }
    }
    @Test public void offlineOrDeniedImportCannotAdoptAnOldRemoteIdentity() throws Exception {
        new ModuleCache(context).write(SCOPE_B, DiagnosisReader.CACHE_KEY, data(row(3, "old identity")), 1);
        launch("reports"); tap("diagnosis_import_online"); await(() -> !((Boolean) field("busy")));
        try (LocalDiagnosisStore store = new LocalDiagnosisStore(context)) { assertFalse(store.readSelected().payload.getBoolean("has_source")); }
        assertNull(tag("diagnosis_run:" + id(3))); assertEquals(1, opened.get());
        ModuleRuntime.factory = authenticated -> { opened.incrementAndGet(); throw new xyz.haoduoyu.personal.offline.ApiClient.ApiException(403, "FORBIDDEN", "synthetic denied"); };
        tap("diagnosis_import_online"); await(() -> !((Boolean) field("busy"))); assertEquals(2, opened.get()); assertNull(tag("diagnosis_run:" + id(3)));
    }
    @Test public void verifiedScopeCacheIsNeverImportedWhenFreshReadFails() throws Exception {
        seed(row(1, "device original"));
        new ModuleCache(context).write(SCOPE_A, DiagnosisReader.CACHE_KEY, data(row(3, "same-scope stale cache")), 1);
        ModuleRuntime.factory = authenticated -> {
            opened.incrementAndGet(); return new ModuleRuntime.Session(new ModuleApi() {
                public JSONObject object(String path) throws Exception { throw new IOException("synthetic fresh-read failure"); }
                public JSONArray array(String path) { throw new AssertionError(); }
            }, SCOPE_A);
        };
        launch("reports"); tap("diagnosis_import_online"); await(() -> !((Boolean) field("busy")));
        assertNotNull(tag("diagnosis_run:" + id(1))); assertNull(tag("diagnosis_run:" + id(3)));
        try (LocalDiagnosisStore store = new LocalDiagnosisStore(context)) { assertEquals(1, store.readSelected().payload.getJSONArray("items").length()); }
    }
    @Test public void sourceChooserIsExplicitOfflineAndNeverMergesAnotherIdentity() throws Exception {
        seed(row(1, "A"));
        try (LocalDiagnosisStore store = new LocalDiagnosisStore(context)) { store.importVerified(SCOPE_B, data(row(2, "B")), 20); }
        launch("reports"); assertNotNull(tag("diagnosis_run:" + id(2))); tap("diagnosis_sources");
        AlertDialog choices = ShadowAlertDialog.getLatestAlertDialog();
        choices.getListView().performItemClick(choices.getListView().getChildAt(0), 0, 0);
        await(() -> tag("diagnosis_run:" + id(1)) != null);
        assertNull(tag("diagnosis_run:" + id(2))); assertEquals(0, opened.get());
    }
    @Test public void gearOpensMainNativeSettingsWithoutAddingAFalseBottomTab() throws Exception {
        launch("help"); shell().settingsButton.performClick();
        Intent next = Shadows.shadowOf(controller.get()).getNextStartedActivity();
        assertEquals(NativeWorkbenchActivity.class.getName(), next.getComponent().getClassName());
        assertTrue(next.getBooleanExtra("open_native_settings", false)); assertEquals(5, shell().navigation.getChildCount()); assertEquals(0, opened.get());
    }

    @Test public void repeatedClickAndPauseCannotImportLateResult() throws Exception {
        CountDownLatch entered = new CountDownLatch(1), release = new CountDownLatch(1); gates.add(release);
        ModuleRuntime.factory = authenticated -> {
            opened.incrementAndGet(); return new ModuleRuntime.Session(new ModuleApi() {
                public JSONObject object(String path) throws Exception { entered.countDown(); if (!release.await(5, TimeUnit.SECONDS)) throw new IOException("synthetic gate timeout"); return new JSONObject().put("items", new JSONArray().put(row(2, "late"))).put("has_more", false); }
                public JSONArray array(String path) { throw new AssertionError(); }
            }, SCOPE_B);
        };
        launch("reports"); tap("diagnosis_import_online"); assertTrue(entered.await(5, TimeUnit.SECONDS));
        assertFalse(tag("diagnosis_import_online").isEnabled()); tag("diagnosis_import_online").performClick();
        controller.pause(); release.countDown(); Thread.sleep(30); Shadows.shadowOf(Looper.getMainLooper()).idle();
        assertEquals(1, opened.get()); try (LocalDiagnosisStore store = new LocalDiagnosisStore(context)) { assertFalse(store.readSelected().payload.getBoolean("has_source")); }
        controller.resume(); await(() -> field("local") != null); assertEquals(1, opened.get());
    }
    @Test public void originalMarkdownAndDialogBackPreserveExactContentWithoutExecutingHtml() throws Exception {
        String original = "# 标题\r\n<script>alert('x')</script>\n**完整**  \n🌊"; seed(row(1, original)); launch("reports");
        tap("diagnosis_read:" + id(1)); AlertDialog dialog = ShadowAlertDialog.getLatestAlertDialog();
        CheckBox raw = findCheckBox((ViewGroup) dialog.getWindow().getDecorView()); assertNotNull(raw); raw.setChecked(true);
        TextView full = dialog.getWindow().getDecorView().findViewWithTag("diagnosis_full_text"); assertEquals(original, full.getText().toString());
        controller.get().onBackPressed(); assertFalse(dialog.isShowing()); assertNotNull(tag("diagnosis_run:" + id(1))); assertEquals(0, opened.get());
    }
    @Test public void configurationRecreationRestoresTabDayMonthAndReportDialogLocally() throws Exception {
        seed(row(1, "saved report")); launch("reports"); tap("diagnosis_read:" + id(1));
        Bundle saved = new Bundle(); controller.saveInstanceState(saved).pause().stop().destroy(); controller = null;
        controller = Robolectric.buildActivity(NativeAiDiagnosisActivity.class); controller.get().setTheme(android.R.style.Theme_Material_Light_NoActionBar);
        controller.create(saved).start().resume().visible(); await(() -> field("local") != null);
        assertEquals(View.VISIBLE, tag("diagnosis_reports_panel").getVisibility()); assertEquals("2026-11-09", field("date"));
        assertTrue(ShadowAlertDialog.getLatestAlertDialog().isShowing()); assertEquals(0, opened.get());
    }
    @Test public void bottomNavigationUsesClosedNativeRoute() throws Exception {
        launch("reports"); tap("native_tab_todo");
        Intent next = Shadows.shadowOf(controller.get()).getNextStartedActivity();
        assertEquals(NativeWorkbenchActivity.class.getName(), next.getComponent().getClassName()); assertEquals("todo", next.getStringExtra("open_native_tab")); assertEquals(0, opened.get());
    }
    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE) @Config(sdk = 35, qualifiers = "w360dp-h800dp-port-mdpi")
    public void draw360CloudNativeHelpCalendarAndReport() throws Exception {
        seed(row(1, "# 下一轮内容建议\n\n这是一份合成测试诊断报告，不含用户真实资料。\n\n**先核对观察窗口**，再比较文章表现。\n\n- 记录指标采集时间\n- 不把缺失数据当作零\n- 根据样本量决定下一轮实验"));
        launch("help"); render("diagnosis-help-360.png", 360, 800); float expandedSize=shell().heading.getTextSize();
        tap("diagnosis_tab_reports"); render("diagnosis-reports-calendar-360.png", 360, 800);
        shell().scroll.scrollTo(0, 365); render("diagnosis-report-360.png", 360, 800);
        assertTrue(shell().heading.getTextSize()<expandedSize);
        int[] collapsed=headerPixels();
        shell().scroll.scrollBy(0,64);render("diagnosis-report-360.png",360,800);
        assertArrayEquals("Content stays below the collapsed app bar",collapsed,headerPixels());
        assertEquals(0, opened.get());
    }
    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE) @Config(sdk = 35, qualifiers = "w320dp-h800dp-port-mdpi")
    public void draw320CloudNativeViewportWithoutClippedCalendarCells() throws Exception {
        seed(row(1, "# 合成诊断\n本地保存的报告可以离线阅读。")); launch("reports"); render("diagnosis-reports-calendar-320.png", 320, 800);
        for (int day = 1; day <= 30; day++) {
            View cell = tag("diagnosis_day:2026-11-" + String.format(java.util.Locale.ROOT, "%02d", day));
            assertNotNull(cell); assertTrue(cell.getWidth() >= 40); assertTrue(cell.getHeight() >= 44);
        }
        shell().scroll.scrollTo(0, 430);
        render("diagnosis-report-320.png", 320, 800);
        assertEquals(0, opened.get());
    }
    private void render(String name, int width, int height) throws Exception {
        NativeAiDiagnosisActivity activity = controller.get(); View root = shell().host;
        root.dispatchApplyWindowInsets(new WindowInsets.Builder().setInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout() | WindowInsets.Type.ime(), Insets.NONE).setVisible(WindowInsets.Type.ime(), false).build());
        root.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY)); root.layout(0, 0, width, height);
        assertNull(activity.getActionBar()); assertEquals(0, root.getPaddingTop()); assertEquals(0, shell().root.getPaddingTop()); assertEquals(0, webViews(root));
        Bitmap bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888); root.draw(new Canvas(bitmap));
        File directory = new File(System.getProperty("native.diagnosis.screenshotDir", "../../../validation/native-ai-diagnosis-renders")); assertTrue(directory.isDirectory() || directory.mkdirs());
        File file = new File(directory, name); try (FileOutputStream output = new FileOutputStream(file)) { assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, output)); } bitmap.recycle();
        JSONObject receipt = new JSONObject().put("image", name).put("width", width).put("height", height).put("renderer", "Robolectric GraphicsMode.NATIVE / Android native View.draw and Skia")
                .put("historical_source", "5044ed66af80f9593879453d23c88c3851a06f12:web/ai-diagnosis-controller.mjs, web/pages/openai-review.mjs, public/style.css")
                .put("theme", "Theme.Material.Light.NoActionBar before onCreate").put("viewport", "App content only. System bars, cutout and IME insets explicitly zero. No crop.")
                .put("native_scroll_y", shell().scroll.getScrollY()).put("viewport_top", shell().viewport.getTop()).put("viewport_height", shell().viewport.getHeight())
                .put("synthetic_data_only", true).put("network_requests", opened.get()).put("webview_count", 0).put("physical_device_acceptance", false);
        Files.write(new File(directory, name + ".json").toPath(), receipt.toString(2).getBytes(StandardCharsets.UTF_8));
    }
    private int[] headerPixels() {
        View root = shell().host; Bitmap bitmap = Bitmap.createBitmap(root.getWidth(), root.getHeight(), Bitmap.Config.ARGB_8888);
        root.draw(new Canvas(bitmap)); int height=shell().headingRow.getHeight();int[] pixels = new int[root.getWidth() * height]; bitmap.getPixels(pixels, 0, root.getWidth(), 0, 0, root.getWidth(), height); bitmap.recycle(); return pixels;
    }
    private static int webViews(View view) { int count = view instanceof WebView ? 1 : 0; if (view instanceof ViewGroup) for (int i = 0; i < ((ViewGroup) view).getChildCount(); i++) count += webViews(((ViewGroup) view).getChildAt(i)); return count; }
    private static CheckBox findCheckBox(ViewGroup group) { for (int i = 0; i < group.getChildCount(); i++) { View view = group.getChildAt(i); if (view instanceof CheckBox) return (CheckBox) view; if (view instanceof ViewGroup) { CheckBox child = findCheckBox((ViewGroup) view); if (child != null) return child; } } return null; }
}
