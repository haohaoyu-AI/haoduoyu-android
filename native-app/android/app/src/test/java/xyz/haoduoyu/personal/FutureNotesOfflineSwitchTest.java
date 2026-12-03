package xyz.haoduoyu.personal;

import android.app.AlertDialog;
import android.app.job.JobInfo;
import android.app.job.JobScheduler;
import android.content.ComponentName;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.os.Bundle;
import android.os.Looper;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.LinearLayout;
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

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.lang.reflect.Field;
import java.net.Proxy;
import java.net.ProxySelector;
import java.net.SocketAddress;
import java.net.URI;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.Callable;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;

import xyz.haoduoyu.personal.offline.ApiClient;
import xyz.haoduoyu.personal.offline.FutureTodoTimes;
import xyz.haoduoyu.personal.offline.JsonUtil;
import xyz.haoduoyu.personal.offline.LocalRepository;
import xyz.haoduoyu.personal.offline.OfflineRuntime;
import xyz.haoduoyu.personal.offline.SqliteStateStore;

import static org.junit.Assert.*;

/**
 * 未来待办 and 碎碎念 after the home screen: synthetic local records, no network.
 * Every request fails like a phone without signal; switching pages, recreating the
 * Activity and restarting the process must keep showing what was already saved.
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 28)
@LooperMode(LooperMode.Mode.PAUSED)
@SQLiteMode(SQLiteMode.Mode.NATIVE)
public final class FutureNotesOfflineSwitchTest {
    private static final String OWNER = "switch-owner", SCOPE = "switch-scope";
    private static final String DENTIST = "预约牙医复诊", MEMBERSHIP = "退订视频会员", PHOTOS = "整理旧照片";
    private static final String OFFLINE_FUTURE = "断网时想到：周末买绿植";
    private static final String RUN = "早上跑了三公里，状态不错", REVIEW = "评审了周报模板", OFFLINE_NOTE = "断网时写下的一条碎碎念";
    private static final String YESTERDAY = "昨天的碎碎念不该出现在今天";

    private ActivityController<NativeWorkbenchActivity> controller;
    private Object previousFactory;
    private ProxySelector previousProxy;
    private final List<String> attemptedMethods = new CopyOnWriteArrayList<>();
    private final List<URI> escapedNetwork = new CopyOnWriteArrayList<>();

    @Before public void offlinePhone() throws Exception {
        OfflineRuntime prior = singleton();
        if (prior != null) closeRuntime(prior);
        runtimeField("instance").set(null, null);
        previousFactory = runtimeField("transportFactory").get(null);
        Supplier<ApiClient.Transport> offline = () -> (method, path, body) -> {
            attemptedMethods.add(method);
            throw new IOException("Synthetic airplane mode; real requests forbidden");
        };
        runtimeField("transportFactory").set(null, offline);
        previousProxy = ProxySelector.getDefault();
        ProxySelector.setDefault(new ProxySelector() {
            @Override public List<Proxy> select(URI uri) {
                escapedNetwork.add(uri);
                throw new SecurityException("No real network in offline switch tests");
            }
            @Override public void connectFailed(URI uri, SocketAddress address, IOException failure) { }
        });
        bootstrapFramework();
    }

    @After public void restore() throws Exception {
        try {
            if (controller != null) destroy(null);
            OfflineRuntime runtime = singleton();
            if (runtime != null) closeRuntime(runtime);
            runtimeField("instance").set(null, null);
            JobScheduler jobs = (JobScheduler) RuntimeEnvironment.getApplication().getSystemService(Context.JOB_SCHEDULER_SERVICE);
            if (jobs != null) jobs.cancelAll();
            Shadows.shadowOf(Looper.getMainLooper()).idle();
            assertTrue("Nothing may escape the synthetic transport", escapedNetwork.isEmpty());
            for (String method : attemptedMethods) assertEquals("An offline local user authorized no write", "GET", method);
        } finally {
            runtimeField("transportFactory").set(null, previousFactory);
            ProxySelector.setDefault(previousProxy);
        }
    }

    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE) @Config(sdk = 35, qualifiers = "w360dp-h800dp-port-notnight-mdpi")
    public void savedFutureAndNotesStayVisibleAcrossOfflineSwitchesLight() throws Exception { switchOffline("light"); }

    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE) @Config(sdk = 35, qualifiers = "w360dp-h800dp-port-night-mdpi")
    public void savedFutureAndNotesStayVisibleAcrossOfflineSwitchesDark() throws Exception { switchOffline("dark"); }

    private void switchOffline(String mode) throws Exception {
        NativeWorkbenchActivity activity = launch(null);
        OfflineRuntime runtime = ready(activity);
        seed(runtime);

        button(activity, "未来").performClick();
        assertFuture(activity, 4);
        String future = shownFuture(activity);
        assertTrue(future, future.contains("下周"));
        assertTrue(future, future.contains("不定"));
        // Website wording: a countdown instead of 2026-12-04, and never a stored week code like 2026-W50.
        assertTrue(rowText(activity, MEMBERSHIP), rowText(activity, MEMBERSHIP).contains("截止 · 还剩 2 天"));
        assertFalse(future, future.contains("-W") || future.contains("未设排期"));
        assertFalse("A brand-new offline item has no website schedule to wait for", rowText(activity, OFFLINE_FUTURE).contains("排期待读取"));
        assertTrue(rowText(activity, OFFLINE_FUTURE).contains("已存本机 · 待同步"));
        measureWorkbench(activity);
        capture(activity, mode + "-future-offline");

        button(activity, "碎碎念").performClick();
        NativeNotesPanel notes = assertNotes(activity);
        assertTrue(cardText(notes, OFFLINE_NOTE), cardText(notes, OFFLINE_NOTE).contains("已存本机 · 待同步"));
        assertFalse(cardText(notes, RUN), cardText(notes, RUN).contains("待同步"));
        measureWorkbench(activity);
        LinearLayout savedCards = field(notes, "savedList", LinearLayout.class);
        Button diaryTitle = findButton(notes, "日记小标题");
        assertNotNull(diaryTitle);
        assertSame(savedCards.getParent(), diaryTitle.getParent());
        assertTrue("日记小标题 touches the last 碎碎念 card", diaryTitle.getTop() - savedCards.getBottom()
                >= Math.round(10 * activity.getResources().getDisplayMetrics().density));
        capture(activity, mode + "-notes-offline");

        // Back to 待办: the 未来 panel is remembered, not reset to 今日, and its rows are unchanged.
        button(activity, "每日待办").performClick();
        assertFuture(activity, 4);
        assertEquals("未来待办", field(activity, "heading", TextView.class).getText().toString());
        button(activity, "碎碎念").performClick();
        assertSame(notes, assertNotes(activity));

        // Another module opens on top and returns through the closed native route table.
        controller.pause().stop();
        controller.restart().start().resume();
        activity.onNewIntent(NativeNavigation.intent(activity, "todo"));
        assertFuture(activity, 4);
        activity.onNewIntent(NativeNavigation.intent(activity, "notes"));
        assertNotes(activity);

        // Rotation or a system-initiated recreation.
        Bundle saved = new Bundle();
        destroy(saved);
        NativeWorkbenchActivity recreated = launch(saved);
        ready(recreated);
        assertNotes(recreated);
        button(recreated, "每日待办").performClick();
        assertFuture(recreated, 4);

        // The process is killed while offline; SQLite is all that remains.
        button(recreated, "碎碎念").performClick();
        assertNotes(recreated);
        restartProcess();
        NativeWorkbenchActivity restarted = launch(null);
        ready(restarted);
        assertNotes(restarted);
        button(restarted, "每日待办").performClick();
        assertFuture(restarted, 4);
        assertNoSyncReached(field(restarted, "runtime", OfflineRuntime.class));
    }

    @Test public void recordsWrittenOfflineSurviveSwitchingRecreationAndRestart() throws Exception {
        NativeWorkbenchActivity activity = launch(null);
        OfflineRuntime runtime = ready(activity);
        seed(runtime);

        button(activity, "碎碎念").performClick();
        NativeNotesPanel notes = assertNotes(activity);
        notes.start();
        notes.editor.setText("切页前刚写的碎碎念");
        advanceNotesSave();
        await("New note was not saved locally", () -> hasRow(runtime, "note_entry", "切页前刚写的碎碎念") && !notes.isSaving());

        button(activity, "每日待办").performClick();
        button(activity, "未来").performClick();
        assertFuture(activity, 4);
        workbenchRoot(activity).findViewWithTag("quick_capture").performClick();
        QuickCaptureSheet quick = field(activity, "quickCapture", QuickCaptureSheet.class);
        assertNotNull(quick);
        quick.editor.setText("切页前刚记的未来待办");
        Button store = findButton(quick.dialog.getWindow().getDecorView(), "保存");
        assertNotNull(store);
        store.performClick();
        await("Future todo was not saved locally", () -> hasRow(runtime, "unscheduled_todo", "切页前刚记的未来待办"));
        await("Quick capture stayed open", () -> !quick.dialog.isShowing());
        assertFuture(activity, 5);
        assertTrue(shownFuture(activity).contains("切页前刚记的未来待办"));
        assertFalse(rowText(activity, "切页前刚记的未来待办").contains("排期待读取"));

        button(activity, "碎碎念").performClick();
        assertNoteVisible(activity, "切页前刚写的碎碎念");
        button(activity, "每日待办").performClick();
        assertFuture(activity, 5);

        Bundle saved = new Bundle();
        destroy(saved);
        NativeWorkbenchActivity recreated = launch(saved);
        ready(recreated);
        assertFuture(recreated, 5);
        button(recreated, "碎碎念").performClick();
        assertNoteVisible(recreated, "切页前刚写的碎碎念");

        restartProcess();
        NativeWorkbenchActivity restarted = launch(null);
        OfflineRuntime again = ready(restarted);
        assertNoteVisible(restarted, "切页前刚写的碎碎念");
        button(restarted, "每日待办").performClick();
        assertFuture(restarted, 5);
        assertTrue(shownFuture(restarted).contains("切页前刚记的未来待办"));
        assertNoSyncReached(again);
    }

    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE) @Config(sdk = 35, qualifiers = "w360dp-h800dp-port-notnight-mdpi")
    public void roughTimeChosenOfflineMovesTheRowAndSurvivesSwitchingAndRestart() throws Exception {
        NativeWorkbenchActivity activity = launch(null);
        OfflineRuntime runtime = ready(activity);
        seed(runtime);
        button(activity, "未来").performClick();
        assertFuture(activity, 4);
        assertEquals("不定", groupOf(activity, PHOTOS));

        assertTrue(rowView(activity, PHOTOS).performLongClick());
        AlertDialog actions = ShadowAlertDialog.getLatestAlertDialog();
        int action = itemIndex(actions, "设置大概时间");
        measureWorkbench(activity);
        captureDialog(activity, actions, "light-future-actions");
        actions.getListView().performItemClick(null, action, action);
        AlertDialog choices = ShadowAlertDialog.getLatestAlertDialog();
        assertNotSame(actions, choices);
        String[] expected = {"本周", "下周", "本月", "下个月", "不定"};
        assertEquals(expected.length, choices.getListView().getAdapter().getCount());
        for (int i = 0; i < expected.length; i++) assertEquals(expected[i], choices.getListView().getAdapter().getItem(i).toString());
        captureDialog(activity, choices, "light-future-roughtime");
        choices.getListView().performItemClick(null, 0, 0);

        await("The row did not move to 本周", () -> "本周".equals(groupOf(activity, PHOTOS)));
        assertTrue(rowText(activity, PHOTOS), rowText(activity, PHOTOS).contains("已存本机 · 待同步"));
        JSONObject pending = runtime.repository.snapshot().getJSONObject("entities").getJSONObject("unscheduled_todo:" + id(3))
                .getJSONObject("future_schedule_pending");
        assertEquals(FutureTodoTimes.period("week", LocalDate.parse(beijingToday())), pending.getString("period"));
        assertEquals("", pending.getString("recurrence"));
        measureWorkbench(activity);
        capture(activity, "light-future-roughtime-moved");

        button(activity, "碎碎念").performClick();
        assertNotes(activity);
        button(activity, "每日待办").performClick();
        assertFuture(activity, 4);
        assertEquals("本周", groupOf(activity, PHOTOS));

        restartProcess();
        NativeWorkbenchActivity restarted = launch(null);
        OfflineRuntime again = ready(restarted);
        assertFuture(restarted, 4);
        assertEquals("本周", groupOf(restarted, PHOTOS));
        assertNoSyncReached(again);
    }

    // ---- synthetic records -------------------------------------------------------------

    private static String id(int n) { return String.format(Locale.ROOT, "73000000-0000-4000-8000-%012d", n); }

    private static void seed(OfflineRuntime runtime) throws Exception {
        LocalDate day = LocalDate.parse(beijingToday());
        runtime.local.submit(() -> {
            JSONArray rows = new JSONArray();
            JSONObject schedule = new JSONObject();
            future(rows, schedule, 1, DENTIST, FutureTodoTimes.period("week", day.plusWeeks(1)), "");
            future(rows, schedule, 2, MEMBERSHIP, "", day.plusDays(2).toString());
            future(rows, schedule, 3, PHOTOS, "", "");
            note(rows, 4, "life", day.toString(), RUN);
            note(rows, 5, "work", day.toString(), REVIEW);
            note(rows, 6, "life", day.minusDays(1).toString(), YESTERDAY);
            runtime.repository.applyRemote(OWNER, SCOPE, rows, new JSONObject().put("complete", true)
                    .put("scope_id", SCOPE).put("snapshot_format", "haoduoyu-workbench-snapshot-v2"));
            runtime.repository.mutateTodoFeatures(features -> features.put("future_schedule_details", schedule));
            runtime.repository.create("unscheduled_todo", null, null, new JSONObject().put("text", OFFLINE_FUTURE));
            runtime.repository.create("note_entry", "life", day.toString(), new JSONObject().put("text", OFFLINE_NOTE).put("labels", new JSONArray()));
            return null;
        }).get(5, TimeUnit.SECONDS);
        runtime.changed();
    }

    private static void future(JSONArray rows, JSONObject schedule, int n, String text, String period, String due) throws Exception {
        String key = "unscheduled_todo:" + id(n);
        rows.put(new JSONObject().put("entity_id", key).put("source_id", id(n)).put("source", "unscheduled_todo")
                .put("entity_type", "unscheduled_todo").put("completed", 0).put("version", 2)
                .put("date", JSONObject.NULL).put("deleted_at", JSONObject.NULL)
                .put("created_at", beijingToday() + "T0" + n + ":00:00.000Z").put("text", text));
        schedule.put(key, new JSONObject().put("version", 2).put("scope", SCOPE).put("period", period)
                .put("recurrence", "").put("due_date", due));
    }

    private static void note(JSONArray rows, int n, String category, String date, String text) throws Exception {
        JSONObject row = new JSONObject().put("entity_id", "note-entry:" + id(n)).put("source_id", id(n)).put("source", "note_entry")
                .put("entity_type", category + "_note").put("category", category).put("date", date).put("text", text)
                .put("version", 1).put("change_seq", n).put("created_at", date + "T0" + n + ":00:00Z")
                .put("updated_at", date + "T0" + n + ":00:00Z").put("deleted_at", JSONObject.NULL);
        row.put("content_hash", JsonUtil.sha256(row));
        rows.put(row);
    }

    // ---- page checks -------------------------------------------------------------------

    private static void assertFuture(NativeWorkbenchActivity activity, int expected) throws Exception {
        await("未来待办 did not show " + expected + " saved rows", () -> "todo".equals(field(activity, "tab", String.class))
                && "future".equals(field(activity, "todoPanel", String.class))
                && field(activity, "list", WorkbenchList.class).getVisibility() == View.VISIBLE
                && field(activity, "list", WorkbenchList.class).records.getCount() == expected);
        String shown = shownFuture(activity);
        for (String text : new String[]{DENTIST, MEMBERSHIP, PHOTOS, OFFLINE_FUTURE}) assertTrue(text + " missing: " + shown, shown.contains(text));
        assertTrue(field(activity, "count", TextView.class).getText().toString().startsWith(expected + " 项未来待办"));
    }

    private static String shownFuture(NativeWorkbenchActivity activity) throws Exception {
        WorkbenchList list = field(activity, "list", WorkbenchList.class);
        StringBuilder shown = new StringBuilder();
        for (int i = 0; i < list.records.getCount(); i++) shown.append(shownText(list.records.getView(i, null, list))).append("\n---\n");
        return shown.toString();
    }

    private static View rowView(NativeWorkbenchActivity activity, String text) throws Exception {
        WorkbenchList list = field(activity, "list", WorkbenchList.class);
        for (int i = 0; i < list.records.getCount(); i++) {
            View row = list.records.getView(i, null, list);
            if (shownText(row).contains(text)) return row;
        }
        throw new AssertionError("No 未来待办 row for " + text);
    }

    private static String rowText(NativeWorkbenchActivity activity, String text) throws Exception {
        return shownText(rowView(activity, text));
    }

    /** The 本周 / 下周 / 本月 / 下个月 / 不定 heading a row is shown under. */
    private static String groupOf(NativeWorkbenchActivity activity, String text) throws Exception {
        WorkbenchList list = field(activity, "list", WorkbenchList.class);
        String heading = "";
        for (int i = 0; i < list.records.getCount(); i++) {
            String shown = shownText(list.records.getView(i, null, list));
            String first = shown.split("\n", 2)[0];
            for (String name : new String[]{"本周", "下周", "本月", "下个月", "不定"}) if (name.equals(first)) heading = name;
            if (shown.contains(text)) return heading;
        }
        throw new AssertionError("No 未来待办 row for " + text);
    }

    private static String cardText(NativeNotesPanel notes, String text) {
        Button body = findAction(notes, "编辑碎碎念：" + text);
        assertNotNull("No 碎碎念 card for " + text, body);
        return shownText((View) body.getParent());
    }

    private static int itemIndex(AlertDialog dialog, String label) {
        for (int i = 0; i < dialog.getListView().getAdapter().getCount(); i++)
            if (label.equals(dialog.getListView().getAdapter().getItem(i).toString())) return i;
        throw new AssertionError("Missing menu item " + label);
    }

    private static NativeNotesPanel assertNotes(NativeWorkbenchActivity activity) throws Exception {
        NativeNotesPanel notes = field(activity, "nativeNotes", NativeNotesPanel.class);
        await("碎碎念 did not show today's saved notes", () -> notes.getVisibility() == View.VISIBLE
                && findAction(notes, "编辑碎碎念：" + RUN) != null && findAction(notes, "编辑碎碎念：" + REVIEW) != null
                && findAction(notes, "编辑碎碎念：" + OFFLINE_NOTE) != null);
        assertEquals("碎碎念", field(activity, "heading", TextView.class).getText().toString());
        assertNull("Another day's note leaked into today", findAction(notes, "编辑碎碎念：" + YESTERDAY));
        assertEquals(View.GONE, field(activity, "list", WorkbenchList.class).getVisibility());
        return notes;
    }

    private static void assertNoteVisible(NativeWorkbenchActivity activity, String text) throws Exception {
        NativeNotesPanel notes = assertNotes(activity);
        await("Offline note missing after switching: " + text, () -> findAction(notes, "编辑碎碎念：" + text) != null
                || notes.hasOpenEditor() && text.equals(notes.editor.getText().toString()));
    }

    private static boolean hasRow(OfflineRuntime runtime, String source, String text) {
        JSONObject entities = runtime.repository.snapshot().optJSONObject("entities");
        for (java.util.Iterator<String> it = entities.keys(); it.hasNext();) {
            JSONObject row = entities.optJSONObject(it.next()).optJSONObject("local");
            if (row != null && source.equals(row.optString("source")) && text.equals(row.optString("text"))) return true;
        }
        return false;
    }

    private void assertNoSyncReached(OfflineRuntime runtime) throws Exception {
        drain(runtime);
        assertFalse("A local-only phone must not upload", attemptedMethods.contains("POST") || attemptedMethods.contains("PATCH")
                || attemptedMethods.contains("PUT") || attemptedMethods.contains("DELETE"));
    }

    /** Text a person can actually see: hidden headers and collapsed parts are skipped. */
    static String shownText(View view) {
        if (view.getVisibility() != View.VISIBLE) return "";
        StringBuilder text = new StringBuilder();
        if (view instanceof TextView && !(view instanceof Button && ((Button) view).getText().length() == 0))
            text.append(((TextView) view).getText()).append('\n');
        if (view instanceof ViewGroup) for (int i = 0; i < ((ViewGroup) view).getChildCount(); i++) text.append(shownText(((ViewGroup) view).getChildAt(i)));
        return text.toString();
    }

    // ---- harness ----------------------------------------------------------------------

    private void restartProcess() throws Exception {
        destroy(null);
        OfflineRuntime runtime = singleton();
        if (runtime != null) closeRuntime(runtime);
        runtimeField("instance").set(null, null);
    }

    private NativeWorkbenchActivity launch(Bundle state) {
        controller = Robolectric.buildActivity(NativeWorkbenchActivity.class);
        controller.get().setTheme(R.style.AppTheme);
        if (state == null) controller.create().start().resume().visible();
        else controller.create(state).start().restoreInstanceState(state).resume().visible();
        return controller.get();
    }

    private void destroy(Bundle saved) throws Exception {
        NativeWorkbenchActivity activity = controller.get();
        controller.pause();
        if (saved != null) controller.saveInstanceState(saved);
        controller.stop().destroy();
        controller = null;
        assertTrue(field(activity, "startupAndLogin", ExecutorService.class).awaitTermination(5, TimeUnit.SECONDS));
    }

    private static OfflineRuntime ready(NativeWorkbenchActivity activity) throws Exception {
        await("Local startup did not complete", () -> field(activity, "runtime", OfflineRuntime.class) != null
                && field(activity, "save", Button.class).isEnabled());
        return field(activity, "runtime", OfflineRuntime.class);
    }

    private static void advanceNotesSave() { Shadows.shadowOf(Looper.getMainLooper()).idleFor(401, TimeUnit.MILLISECONDS); }

    private static void await(String message, Callable<Boolean> condition) throws Exception {
        long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        do {
            Shadows.shadowOf(Looper.getMainLooper()).idle();
            if (condition.call()) return;
            Thread.sleep(10);
        } while (System.nanoTime() < end);
        fail(message);
    }

    private static void drain(OfflineRuntime runtime) throws Exception {
        runtime.local.submit(() -> { }).get(5, TimeUnit.SECONDS);
        field(runtime, "network", ExecutorService.class).submit(() -> { }).get(5, TimeUnit.SECONDS);
        Shadows.shadowOf(Looper.getMainLooper()).idle();
        runtime.local.submit(() -> { }).get(5, TimeUnit.SECONDS);
        Shadows.shadowOf(Looper.getMainLooper()).idle();
    }

    private static void closeRuntime(OfflineRuntime runtime) throws Exception {
        drain(runtime);
        runtime.local.shutdown();
        ExecutorService network = field(runtime, "network", ExecutorService.class);
        network.shutdown();
        if (!runtime.local.awaitTermination(5, TimeUnit.SECONDS)) runtime.local.shutdownNow();
        if (!network.awaitTermination(5, TimeUnit.SECONDS)) network.shutdownNow();
        Field store = LocalRepository.class.getDeclaredField("store");
        store.setAccessible(true);
        ((SqliteStateStore) store.get(runtime.repository)).close();
    }

    /** Same host-only bootstraps as NativeWorkbenchActivityTest; no app runtime is created here. */
    private static void bootstrapFramework() throws Exception {
        assertNull(singleton());
        ComponentName service = new ComponentName(RuntimeEnvironment.getApplication(), "xyz.haoduoyu.synthetic.FrameworkBootstrapService");
        ExecutorService framework = java.util.concurrent.Executors.newSingleThreadExecutor(task -> {
            Thread thread = new Thread(task, "offline-switch-framework-bootstrap");
            thread.setDaemon(true);
            return thread;
        });
        try {
            assertNotNull(framework.submit(() -> new JobInfo.Builder(1, service).setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY))
                    .get(60, TimeUnit.SECONDS));
            assertTrue(framework.submit(() -> {
                org.robolectric.nativeruntime.DefaultNativeRuntimeLoader.injectAndLoad();
                return true;
            }).get(60, TimeUnit.SECONDS));
        } finally {
            framework.shutdownNow();
        }
        assertNull(singleton());
    }

    private static LinearLayout workbenchRoot(NativeWorkbenchActivity activity) {
        return (LinearLayout) ((ViewGroup) activity.findViewById(android.R.id.content)).getChildAt(0);
    }

    private static void measureWorkbench(NativeWorkbenchActivity activity) {
        Shadows.shadowOf(Looper.getMainLooper()).idle();
        LinearLayout root = workbenchRoot(activity);
        float density = activity.getResources().getDisplayMetrics().density;
        int width = Math.round(360 * density), height = Math.round(800 * density);
        root.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY));
        root.layout(0, 0, width, height);
        Shadows.shadowOf(Looper.getMainLooper()).idle();
    }

    private static void capture(NativeWorkbenchActivity activity, String name) throws Exception {
        LinearLayout root = workbenchRoot(activity);
        Bitmap bitmap = Bitmap.createBitmap(root.getMeasuredWidth(), root.getMeasuredHeight(), Bitmap.Config.ARGB_8888);
        root.draw(new Canvas(bitmap));
        File dir = new File("../../../validation/p0");
        assertTrue(dir.isDirectory() || dir.mkdirs());
        try (FileOutputStream out = new FileOutputStream(new File(dir, name + ".png"))) {
            assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, out));
        } finally {
            bitmap.recycle();
        }
    }

    /** The page with a scrim and the real dialog window drawn centred on top, as a phone shows it. */
    private static void captureDialog(NativeWorkbenchActivity activity, AlertDialog dialog, String name) throws Exception {
        Shadows.shadowOf(Looper.getMainLooper()).idle();
        LinearLayout root = workbenchRoot(activity);
        View window = dialog.getWindow().getDecorView();
        int width = root.getMeasuredWidth(), height = root.getMeasuredHeight(), dialogWidth = Math.round(width * 0.88f);
        window.measure(View.MeasureSpec.makeMeasureSpec(dialogWidth, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.AT_MOST));
        window.layout(0, 0, window.getMeasuredWidth(), window.getMeasuredHeight());
        Bitmap bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
        Canvas canvas = new Canvas(bitmap);
        root.draw(canvas);
        canvas.drawColor(0x66000000);
        canvas.translate((width - window.getMeasuredWidth()) / 2f, Math.max(0, (height - window.getMeasuredHeight()) / 2f));
        window.draw(canvas);
        File dir = new File("../../../validation/p0");
        assertTrue(dir.isDirectory() || dir.mkdirs());
        try (FileOutputStream out = new FileOutputStream(new File(dir, name + ".png"))) {
            assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, out));
        } finally {
            bitmap.recycle();
        }
    }

    private static String beijingToday() { return LocalDate.now(ZoneId.of("Asia/Shanghai")).toString(); }
    private static Field runtimeField(String name) throws Exception { Field f = OfflineRuntime.class.getDeclaredField(name); f.setAccessible(true); return f; }
    private static OfflineRuntime singleton() throws Exception { return (OfflineRuntime) runtimeField("instance").get(null); }
    private static <T> T field(Object target, String name, Class<T> type) throws Exception {
        Field f = target.getClass().getDeclaredField(name);
        f.setAccessible(true);
        return type.cast(f.get(target));
    }
    private static Button button(NativeWorkbenchActivity activity, String label) {
        Button result = findButton(activity.getWindow().getDecorView(), label);
        if (result == null) try { result = findButton(field(activity, "pageHeader", LinearLayout.class), label); }
        catch (Exception missing) { throw new AssertionError(missing); }
        assertNotNull("Native button missing: " + label, result);
        return result;
    }
    private static Button findButton(View view, String label) {
        if (view instanceof Button && (label.contentEquals(((Button) view).getText())
                || label.contentEquals(view.getContentDescription() == null ? "" : view.getContentDescription()))) return (Button) view;
        if (view instanceof ViewGroup) for (int i = 0; i < ((ViewGroup) view).getChildCount(); i++) {
            Button found = findButton(((ViewGroup) view).getChildAt(i), label);
            if (found != null) return found;
        }
        return null;
    }
    private static Button findAction(View view, String description) {
        if (view instanceof Button && view.getContentDescription() != null && view.getContentDescription().toString().contains(description)) return (Button) view;
        if (view instanceof ViewGroup) for (int i = 0; i < ((ViewGroup) view).getChildCount(); i++) {
            Button result = findAction(((ViewGroup) view).getChildAt(i), description);
            if (result != null) return result;
        }
        return null;
    }
}
