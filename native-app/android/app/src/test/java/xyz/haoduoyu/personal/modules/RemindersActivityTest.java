package xyz.haoduoyu.personal.modules;

import android.app.AlertDialog;
import android.app.Application;
import android.app.NotificationManager;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.os.Looper;
import android.view.View;
import android.view.ViewGroup;
import android.webkit.WebView;
import android.widget.Button;
import android.widget.EditText;
import android.widget.TextView;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Field;
import java.net.Proxy;
import java.net.ProxySelector;
import java.net.SocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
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
import org.robolectric.shadows.ShadowAlertDialog;
import xyz.haoduoyu.personal.offline.ApiClient;
import static org.junit.Assert.*;

/** Real native views and file cache with synthetic GETs; no core DB or real network. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 28, application = RemindersActivityTest.TestApplication.class)
@LooperMode(LooperMode.Mode.PAUSED)
public final class RemindersActivityTest {
    public static final class TestApplication extends Application {
        private File directory;
        @Override public File getNoBackupFilesDir() {
            if (directory == null) directory = new File(System.getProperty("java.io.tmpdir"), "rr-" + UUID.randomUUID());
            if (!directory.isDirectory() && !directory.mkdirs()) throw new IllegalStateException("Synthetic cache directory unavailable");
            return directory;
        }
    }
    private ActivityController<RemindersActivity> controller;
    private JSONObject template;
    private String secondText;
    private final List<String> paths = new CopyOnWriteArrayList<>();
    private final List<Boolean> authenticated = new CopyOnWriteArrayList<>();
    private final List<URI> escapedNetwork = new CopyOnWriteArrayList<>();
    private final AtomicReference<Exception> factoryError = new AtomicReference<>(), apiError = new AtomicReference<>();
    private final AtomicReference<CountDownLatch> apiGate = new AtomicReference<>();
    private ProxySelector previousProxy;

    @Before public void syntheticOnly() throws Exception {
        stopRuntime();
        template = readFixture().getJSONArray("cases").getJSONObject(1).getJSONObject("body").getJSONObject("data");
        secondText = "  <b>原样摘要</b>\n" + new String(new char[800]).replace('\0', '长') + "\nNEEDLE 尾部  \n";
        RuntimeEnvironment.getApplication().getSharedPreferences(ReminderNotifications.PREFERENCES, Context.MODE_PRIVATE).edit().clear().commit();
        previousProxy = ProxySelector.getDefault();
        ProxySelector.setDefault(new ProxySelector() {
            @Override public List<Proxy> select(URI uri) { escapedNetwork.add(uri); throw new SecurityException("Synthetic UI forbids network"); }
            @Override public void connectFailed(URI uri, SocketAddress address, IOException error) { }
        });
        installFactory();
    }
    private void installFactory() {
        ModuleRuntime.factory = auth -> {
            authenticated.add(auth);
            if (factoryError.get() != null) throw factoryError.get();
            return new ModuleRuntime.Session(new ModuleApi() {
                @Override public JSONObject object(String path) throws Exception {
                    assertTrue("GET path is restricted to daily reminders", path.matches("/api/v1/work-reminders\\?date=[0-9]{4}-[0-9]{2}-[0-9]{2}"));
                    paths.add(path);
                    CountDownLatch gate = apiGate.get();
                    if (gate != null && !gate.await(60, TimeUnit.SECONDS)) throw new IOException("Synthetic read gate timed out");
                    if (apiError.get() != null) throw apiError.get();
                    return response(path.substring(path.indexOf('=') + 1));
                }
                @Override public JSONArray array(String path) { throw new AssertionError("No array or other endpoint is allowed"); }
            }, "synthetic-reminders-owner");
        };
    }
    @After public void cleanup() throws Exception {
        try {
            CountDownLatch gate = apiGate.get(); if (gate != null) gate.countDown();
            closePage(); stopRuntime();
            assertTrue("No request escaped the synthetic API", escapedNetwork.isEmpty());
            assertTrue("Reminder reads are public, not a login or write operation", authenticated.stream().noneMatch(Boolean::booleanValue));
        } finally { ProxySelector.setDefault(previousProxy); }
    }

    @Test public void readOnlyReminderSearchAndCopyRetainTheEntireOriginalText() throws Exception {
        RemindersActivity activity = launch(); loaded(activity);
        assertFalse(hasType(root(activity), WebView.class));
        EditText search = (EditText) byDescription(root(activity), "搜索本日工作提醒");
        assertNotNull(search); search.setText("needle");
        assertTrue(allText(root(activity)).contains("匹配 1 条"));
        button(root(activity), "阅读完整摘要").performClick();
        AlertDialog detail = ShadowAlertDialog.getLatestAlertDialog(); assertTrue(detail.isShowing());
        assertNotNull(exactText(detail.getWindow().getDecorView(), secondText));
        detail.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
        ClipboardManager clipboard = (ClipboardManager) activity.getSystemService(Context.CLIPBOARD_SERVICE);
        // AlertController dispatches the dialog button callback through its main Handler.
        waitFor(() -> clipboard.hasPrimaryClip() && clipboard.getPrimaryClip().getItemCount() > 0);
        assertEquals(secondText, clipboard.getPrimaryClip().getItemAt(0).getText().toString());
        assertTrue(allText(root(activity)).contains("synthetic:morning"));
        assertFalse(new ReminderNotifications(activity).state().requested);
        assertNull(((NotificationManager) activity.getSystemService(Context.NOTIFICATION_SERVICE)).getNotificationChannel(ReminderNotifications.CHANNEL_ID));
    }

    @Test public void historyNotificationEntryAndRecreationKeepTheSelectedBeijingDay() throws Exception {
        RemindersActivity activity = launch(); loaded(activity);
        String today = RemindersReader.today(System.currentTimeMillis()), yesterday = RemindersReader.shifted(today, -1);
        button(root(activity), "前一天").performClick();
        waitFor(() -> buttonContaining(root(controller.get()), yesterday + " · 北京") != null && controller.get().refresh.isEnabled());
        activity.onNewIntent(new Intent(activity, RemindersActivity.class).putExtra(ReminderNotifications.EXTRA_OPEN_TODAY, true));
        waitFor(() -> buttonContaining(root(controller.get()), today + " · 北京") != null && controller.get().refresh.isEnabled());
        assertFalse(activity.getIntent().getBooleanExtra(ReminderNotifications.EXTRA_OPEN_TODAY, false));
        button(root(activity), "前一天").performClick(); waitFor(() -> controller.get().refresh.isEnabled());
        Bundle saved = new Bundle(); controller.saveInstanceState(saved); Intent retained = activity.getIntent(); closePage();
        controller = Robolectric.buildActivity(RemindersActivity.class, retained).create(saved).start().resume().visible();
        loaded(controller.get()); assertNotNull(buttonContaining(root(controller.get()), yesterday + " · 北京"));
        assertTrue(paths.contains("/api/v1/work-reminders?date=" + yesterday));
        assertFalse(new ReminderNotifications(controller.get()).state().requested);
    }

    @Test public void offlineRestartNeedsConfirmationAndRefreshFailureRetainsTheCompleteCopy() throws Exception {
        RemindersActivity activity = launch(); loaded(activity); closePage(); stopRuntime();
        factoryError.set(new IOException("Synthetic offline identity")); installFactory();
        activity = launch(); final RemindersActivity offline = activity;
        waitFor(() -> {
            Button offer = buttonContaining(root(offline), "查看上次离线副本");
            return offer != null && offer.isShown() && offer.hasOnClickListeners();
        });
        assertFalse(allText(root(activity)).contains("第一条摘要"));
        assertTrue(buttonContaining(root(activity), "查看上次离线副本").performClick());
        AlertDialog confirm = ShadowAlertDialog.getLatestAlertDialog();
        assertTrue(confirm.getButton(AlertDialog.BUTTON_POSITIVE).getText().toString().contains("离线"));
        confirm.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
        waitFor(() -> allText(root(offline)).contains("第一条摘要"));
        assertTrue(offline.state.getText().toString().contains("核实"));
        assertFalse(offline.state.getText().toString().contains("已更新"));
        factoryError.set(null); apiError.set(new IOException("Synthetic reminder refresh failed"));
        offline.reload(); waitFor(() -> offline.refresh.isEnabled());
        assertTrue(allText(root(offline)).contains("第一条摘要"));
        assertTrue(offline.state.getText().toString().contains("保留上次完整副本"));
        assertFalse(allText(root(offline)).contains("这一天没有工作提醒"));
    }

    @Test public void accessLossClosesRemoteDetailsButLocalNotificationSettingsRemainUsable() throws Exception {
        RuntimeEnvironment.getApplication().getSharedPreferences(ReminderNotifications.PREFERENCES, Context.MODE_PRIVATE).edit()
                .putBoolean("requested", true).putBoolean("scheduled", false).putInt("hour", 7).putInt("minute", 25).commit();
        RemindersActivity activity = launch(); loaded(activity);
        button(root(activity), "阅读完整摘要").performClick(); AlertDialog detail = ShadowAlertDialog.getLatestAlertDialog();
        apiError.set(new ApiClient.ApiException(403, "DENIED", "Synthetic access denied"));
        activity.reload(); waitFor(() -> activity.state.getText().toString().contains("权限需要核对"));
        assertFalse(detail.isShowing()); assertEquals(View.GONE, activity.content.getVisibility());
        assertEquals(View.VISIBLE, activity.localControls.getVisibility());
        Button settings = buttonContaining(activity.localControls, "本机每日通知"); assertNotNull(settings); settings.performClick();
        AlertDialog local = ShadowAlertDialog.getLatestAlertDialog(); assertTrue(local.isShowing());
        assertNotNull(buttonContaining(local.getWindow().getDecorView(), "07:25（北京时间）"));
        assertTrue(allText(local.getWindow().getDecorView()).contains("尚未创建"));
        assertTrue(new ReminderNotifications(activity).state().requested);
        assertFalse(new ReminderNotifications(activity).state().enabled);
        assertNull(((NotificationManager) activity.getSystemService(Context.NOTIFICATION_SERVICE)).getNotificationChannel(ReminderNotifications.CHANNEL_ID));
    }

    @Test public void malformedCachedDayThrowsThroughRendererWithoutClaimingSuccess() throws Exception {
        String day = RemindersReader.today(System.currentTimeMillis());
        new ModuleCache(RuntimeEnvironment.getApplication()).write("synthetic-reminders-owner", "work-reminders:" + day,
                ModuleData.complete(response(RemindersReader.shifted(day, -1))), System.currentTimeMillis());
        apiGate.set(new CountDownLatch(1));
        RemindersActivity activity = launch();
        waitFor(() -> activity.state.getText().toString().contains("格式无法验证"));
        assertEquals(View.INVISIBLE, activity.content.getVisibility());
        assertEquals(View.VISIBLE, activity.localControls.getVisibility());
        assertFalse(activity.state.getText().toString().contains("已更新"));
        assertNotNull(buttonContaining(activity.localControls, "本机每日通知"));
    }

    private JSONObject response(String day) throws Exception {
        JSONObject data = new JSONObject(template.toString()).put("date", day).put("can_edit", false);
        JSONObject original = data.getJSONArray("items").getJSONObject(0);
        JSONObject first = new JSONObject(original.toString()).put("date", day).put("id", "00000000-0000-4000-8000-000000000031")
                .put("source_key", "synthetic:first").put("summary", "第一条摘要").put("can_edit", false);
        JSONObject second = new JSONObject(original.toString()).put("date", day).put("summary", secondText).put("can_edit", false);
        return data.put("items", new JSONArray().put(first).put(second));
    }
    private RemindersActivity launch() { controller = Robolectric.buildActivity(RemindersActivity.class).create().start().resume().visible(); return controller.get(); }
    private void closePage() { if (controller != null) { controller.pause().stop().destroy(); controller = null; } }
    private static void loaded(RemindersActivity activity) throws Exception { waitFor(() -> activity.refresh.isEnabled() && allText(root(activity)).contains("第一条摘要")); }
    private static void waitFor(Callable<Boolean> condition) throws Exception {
        long end = java.util.concurrent.TimeUnit.NANOSECONDS.toMillis(System.nanoTime()) + 10000;
        do { Shadows.shadowOf(Looper.getMainLooper()).idle(); if (condition.call()) return; Thread.sleep(10); }
        while (java.util.concurrent.TimeUnit.NANOSECONDS.toMillis(System.nanoTime()) < end);
        fail("Synthetic reminder UI did not reach its bounded condition");
    }
    private static void stopRuntime() throws Exception {
        Field instance = ModuleRuntime.class.getDeclaredField("instance"); instance.setAccessible(true);
        Object runtime = instance.get(null); ExecutorService worker = null;
        if (runtime != null) { Field field = ModuleRuntime.class.getDeclaredField("worker"); field.setAccessible(true); worker = (ExecutorService) field.get(runtime); }
        ModuleRuntime.resetForTests();
        if (worker != null) assertTrue("Synthetic module worker did not stop", worker.awaitTermination(10, TimeUnit.SECONDS));
    }
    private static View root(RemindersActivity activity) { return activity.getWindow().getDecorView(); }
    private static Button button(View root, String value) { Button result = findButton(root, value, false); assertNotNull(value, result); return result; }
    private static Button buttonContaining(View root, String value) { return findButton(root, value, true); }
    private static Button findButton(View root, String value, boolean contains) {
        if (root instanceof Button) { String text = ((Button) root).getText().toString(); if (contains ? text.contains(value) : text.equals(value)) return (Button) root; }
        if (root instanceof ViewGroup) for (int i = 0; i < ((ViewGroup) root).getChildCount(); i++) { Button found = findButton(((ViewGroup) root).getChildAt(i), value, contains); if (found != null) return found; }
        return null;
    }
    private static View byDescription(View root, String value) {
        if (value.contentEquals(root.getContentDescription() == null ? "" : root.getContentDescription())) return root;
        if (root instanceof ViewGroup) for (int i = 0; i < ((ViewGroup) root).getChildCount(); i++) { View found = byDescription(((ViewGroup) root).getChildAt(i), value); if (found != null) return found; }
        return null;
    }
    private static TextView exactText(View root, String value) {
        if (root instanceof TextView && value.contentEquals(((TextView) root).getText())) return (TextView) root;
        if (root instanceof ViewGroup) for (int i = 0; i < ((ViewGroup) root).getChildCount(); i++) { TextView found = exactText(((ViewGroup) root).getChildAt(i), value); if (found != null) return found; }
        return null;
    }
    private static boolean hasType(View root, Class<?> type) {
        if (type.isInstance(root)) return true;
        if (root instanceof ViewGroup) for (int i = 0; i < ((ViewGroup) root).getChildCount(); i++) if (hasType(((ViewGroup) root).getChildAt(i), type)) return true;
        return false;
    }
    private static String allText(View root) {
        if (root.getVisibility() != View.VISIBLE) return "";
        StringBuilder text = new StringBuilder(); if (root instanceof TextView) text.append(((TextView) root).getText()).append('\n');
        if (root instanceof ViewGroup) for (int i = 0; i < ((ViewGroup) root).getChildCount(); i++) text.append(allText(((ViewGroup) root).getChildAt(i)));
        return text.toString();
    }
    private static JSONObject readFixture() throws Exception {
        try (InputStream input = RemindersActivityTest.class.getResourceAsStream("/reminders-read.synthetic.json")) {
            assertNotNull(input); ByteArrayOutputStream bytes = new ByteArrayOutputStream(); byte[] buffer = new byte[4096]; int n;
            while ((n = input.read(buffer)) != -1) bytes.write(buffer, 0, n);
            return new JSONObject(new String(bytes.toByteArray(), StandardCharsets.UTF_8));
        }
    }
}
