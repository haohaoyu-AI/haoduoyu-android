package xyz.haoduoyu.personal;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.job.JobScheduler;
import android.content.Context;
import android.os.Looper;
import android.view.View;
import android.widget.ListView;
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
import org.robolectric.annotation.SQLiteMode;
import org.robolectric.shadows.ShadowAlertDialog;
import java.lang.reflect.Field;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;
import xyz.haoduoyu.personal.offline.ApiClient;
import xyz.haoduoyu.personal.offline.LabelRepository;
import xyz.haoduoyu.personal.offline.LocalFeatureRepository;
import xyz.haoduoyu.personal.offline.NativeNoteLabelsReadTest;
import xyz.haoduoyu.personal.offline.OfflineRuntime;
import static org.junit.Assert.*;
import static xyz.haoduoyu.personal.offline.NativeNoteLabelsReadTest.*;

/** Real native note controls, isolated SQLite and synthetic GET-only transport. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 28)
@LooperMode(LooperMode.Mode.PAUSED)
@SQLiteMode(SQLiteMode.Mode.NATIVE)
public final class NativeNotesLabelsTest {
    private final NativeWorkbenchActivityTest environment = new NativeWorkbenchActivityTest();
    private ActivityController<Activity> controller;
    private NativeNotesPanel panel;
    private OfflineRuntime runtime;
    private int changed;
    private final List<String> messages = new CopyOnWriteArrayList<>();
    private Runnable render;
    @Before public void setup() throws Exception {
        // Reuse the existing bounded host JNI/framework isolation, without launching its workbench.
        environment.isolateLocalRuntime();
        controller = Robolectric.buildActivity(Activity.class).setup(); Activity activity = controller.get();
        runtime = OfflineRuntime.get(activity);
        panel = new NativeNotesPanel(activity, new NativeNotesPanel.Host() {
            public void navigate(String category, String date) { panel.bind(runtime, runtime.repository.snapshot(), category, date); }
            public void changed() { changed++; }
            public void capture() { panel.start(); }
            public void message(String message) { messages.add(message); }
            public void resolveConflicts() { }
            public void exportDraft(String slot) { }
        }, null);
        activity.setContentView(panel);
        render = () -> panel.bind(runtime, runtime.repository.snapshot(), "life", DAY);
        runtime.listen(render);
    }
    @After public void teardown() throws Exception {
        if (panel != null) panel.dispose(); if (runtime != null && render != null) runtime.unlisten(render);
        if (controller != null) controller.pause().stop().destroy();
        environment.stopWorkersAndRestoreEnvironment();
    }
    private void transport(GetOnly remote) throws Exception {
        Field field = OfflineRuntime.class.getDeclaredField("transportFactory"); field.setAccessible(true);
        field.set(null, (Supplier<ApiClient.Transport>) () -> remote);
    }
    private void remote() throws Exception {
        installRemote(runtime.repository); runtime.repository.consentPublicUpload(ApiClient.ORIGIN, SCOPE);
        runtime.repository.edit(KEY, new JSONObject().put("text", "Pending old body"));
        new LabelRepository(runtime.repository).enqueueCreate("Pending registry operation");
    }
    private void open(String key) throws Exception {
        panel.bind(runtime, runtime.repository.snapshot(), "life", DAY);
        panel.open(runtime.repository.snapshot().getJSONObject("entities").getJSONObject(key).getJSONObject("local")); drain();
    }
    private AlertDialog beginRead() throws Exception {
        panel.chooseLabels(); AlertDialog explanation = ShadowAlertDialog.getLatestAlertDialog();
        assertEquals("读取完整标签", explanation.getButton(AlertDialog.BUTTON_POSITIVE).getText().toString());
        explanation.getButton(AlertDialog.BUTTON_POSITIVE).performClick(); Shadows.shadowOf(Looper.getMainLooper()).idle();
        return ShadowAlertDialog.getLatestAlertDialog();
    }
    private void drain() throws Exception {
        runtime.local.submit(() -> { }).get(5, TimeUnit.SECONDS);
        Field field = OfflineRuntime.class.getDeclaredField("network"); field.setAccessible(true);
        ((ExecutorService) field.get(runtime)).submit(() -> { }).get(5, TimeUnit.SECONDS);
        Shadows.shadowOf(Looper.getMainLooper()).idle();
        runtime.local.submit(() -> { }).get(5, TimeUnit.SECONDS); Shadows.shadowOf(Looper.getMainLooper()).idle();
    }
    private static void choices(AlertDialog dialog) {
        ListView list = dialog.getListView(); list.measure(View.MeasureSpec.makeMeasureSpec(500, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(800, View.MeasureSpec.AT_MOST));
        list.layout(0, 0, list.getMeasuredWidth(), list.getMeasuredHeight()); Shadows.shadowOf(Looper.getMainLooper()).idle();
    }
    private static int option(AlertDialog dialog, String name) {
        for (int i = 0; i < dialog.getListView().getAdapter().getCount(); i++) if (name.equals(dialog.getListView().getAdapter().getItem(i).toString())) return i;
        throw new AssertionError("Missing choice " + name);
    }
    private static String bodyDraft() { return "Retained body draft must not be saved by label reading"; }
    private static String labelsDraft() { return "{\"labels\":[\"工作\"],\"base_labels\":[\"生活\"],\"base_version\":1}"; }

    @Test public void autosavedNewLocalNoteCanSelectBothBuiltinsAsOrdinaryLabels() throws Exception {
        LocalFeatureRepository local = new LocalFeatureRepository(runtime.repository); local.createLabel("旅行");
        panel.bind(runtime, runtime.repository.snapshot(), "life", DAY); panel.add.performClick(); panel.editor.setText("Autosaved local body");
        Shadows.shadowOf(Looper.getMainLooper()).idleFor(401, TimeUnit.MILLISECONDS); drain();
        String key = runtime.repository.snapshot().getJSONObject("entities").keys().next();
        assertFalse(panel.isSaving());
        panel.chooseLabels(); AlertDialog picker = ShadowAlertDialog.getLatestAlertDialog(); choices(picker);
        assertFalse(picker.getListView().isItemChecked(option(picker, "生活")));
        assertFalse(picker.getListView().isItemChecked(option(picker, "工作")));
        int life = option(picker, "生活"), work = option(picker, "工作");
        picker.getListView().performItemClick(null, life, life);
        picker.getListView().performItemClick(null, work, work);
        int travel = option(picker, "旅行"); picker.getListView().performItemClick(null, travel, travel);
        picker.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
        Shadows.shadowOf(Looper.getMainLooper()).idleFor(401, TimeUnit.MILLISECONDS); drain();
        JSONObject row = runtime.repository.snapshot().getJSONObject("entities").getJSONObject(key).getJSONObject("local");
        assertEquals("[\"工作\",\"旅行\",\"生活\"]", row.getJSONArray("labels").toString()); assertEquals("Autosaved local body", row.getString("text"));
        assertEquals(0, runtime.repository.workspace().length());
    }
    @Test public void unknownRemoteOffersReadAndCompletionPreservesDraftsWithoutAutoPopupOrSync() throws Exception {
        remote(); runtime.repository.setDraft("edit:" + KEY, bodyDraft()); runtime.repository.setDraft("edit:" + KEY + ":labels", labelsDraft());
        GetOnly remote = new GetOnly(); transport(remote); open(KEY);
        String coreQueue = runtime.repository.snapshot().getJSONArray("operations").toString(); String labelsQueue = new LabelRepository(runtime.repository).snapshot().getJSONArray("operations").toString();
        AlertDialog progress = beginRead(); drain();
        Shadows.shadowOf(Looper.getMainLooper()).idleFor(1200, TimeUnit.MILLISECONDS); drain();
        assertTrue(new LabelRepository(runtime.repository).labelsForNote(KEY).getBoolean("known"));
        assertFalse(progress.isShowing()); assertSame("Read never auto-reopens the picker", progress, ShadowAlertDialog.getLatestAlertDialog());
        assertEquals(bodyDraft(), panel.editor.getText().toString()); assertEquals(bodyDraft(), runtime.repository.draft("edit:" + KEY));
        assertEquals(labelsDraft(), runtime.repository.draft("edit:" + KEY + ":labels"));
        assertEquals(coreQueue, runtime.repository.snapshot().getJSONArray("operations").toString()); assertEquals(labelsQueue, new LabelRepository(runtime.repository).snapshot().getJSONArray("operations").toString());
        assertEquals("Readonly completion must not call the write-capable host.changed", 0, changed); assertEquals(2, remote.authReads); assertEquals(2, remote.indexes); assertEquals(7, remote.calls.size());
        assertTrue(messages.stream().anyMatch(message -> message.contains("完整标签已读取")));
        panel.chooseLabels(); AlertDialog picker = ShadowAlertDialog.getLatestAlertDialog(); choices(picker);
        assertTrue(picker.getListView().isItemChecked(option(picker, "旅行"))); picker.getButton(AlertDialog.BUTTON_NEGATIVE).performClick();
        assertEquals(labelsDraft(), runtime.repository.draft("edit:" + KEY + ":labels"));
    }
    @Test public void cancelDuringReadRetainsCacheUnknownAndIgnoresLateCompletion() throws Exception {
        remote(); GetOnly remote = new GetOnly(); CountDownLatch entered = new CountDownLatch(1), release = new CountDownLatch(1);
        remote.duringDetail = () -> { entered.countDown(); try { release.await(5, TimeUnit.SECONDS); } catch (InterruptedException ignored) { } };
        transport(remote); open(KEY); AlertDialog progress = beginRead(); assertTrue(entered.await(5, TimeUnit.SECONDS));
        progress.getButton(AlertDialog.BUTTON_NEGATIVE).performClick(); Shadows.shadowOf(Looper.getMainLooper()).idle(); release.countDown(); drain();
        assertFalse(new LabelRepository(runtime.repository).labelsForNote(KEY).getBoolean("known")); assertFalse(progress.isShowing());
        assertSame(progress, ShadowAlertDialog.getLatestAlertDialog()); assertEquals(0, changed);
        assertFalse(messages.stream().anyMatch(message -> message.contains("完整标签已读取")));
    }
    @Test public void pauseWhileReadIsInFlightCannotPopulateOrReopenOldEditor() throws Exception {
        remote(); GetOnly remote = new GetOnly(); CountDownLatch entered = new CountDownLatch(1), release = new CountDownLatch(1);
        remote.duringDetail = () -> { entered.countDown(); try { release.await(5, TimeUnit.SECONDS); } catch (InterruptedException ignored) { } };
        transport(remote); open(KEY); AlertDialog progress = beginRead(); assertTrue(entered.await(5, TimeUnit.SECONDS));
        panel.pause(); release.countDown(); drain(); assertFalse(progress.isShowing()); assertFalse(new LabelRepository(runtime.repository).labelsForNote(KEY).getBoolean("known"));
        assertFalse(messages.stream().anyMatch(message -> message.contains("完整标签已读取"))); assertEquals(0, changed);
    }
    @Test public void readThrottleNeverSchedulesWriteCapableRecoveryJob() throws Exception {
        remote(); GetOnly remote = new GetOnly(); remote.detailStatus = 429; transport(remote); open(KEY);
        JobScheduler jobs = (JobScheduler) controller.get().getSystemService(Context.JOB_SCHEDULER_SERVICE); jobs.cancelAll();
        String pending = runtime.repository.snapshot().getJSONArray("operations").toString(); beginRead(); drain();
        assertTrue(jobs.getAllPendingJobs().isEmpty()); assertEquals(pending, runtime.repository.snapshot().getJSONArray("operations").toString());
        assertFalse(new LabelRepository(runtime.repository).labelsForNote(KEY).getBoolean("known")); assertEquals(0, changed);
        assertTrue(messages.stream().anyMatch(message -> message.contains("可稍后重试")));
    }
    @Test public void unboundFrozenLocalNoteOffersActionableNextStepWithoutNetwork() throws Exception {
        String key = runtime.repository.create("note_entry", "life", DAY, new JSONObject().put("text", "Unknown old save"));
        JSONObject operation = runtime.repository.nextOperation(); runtime.repository.freezeOperation(operation.getString("op_id"), new JSONObject().put("method", "PUT"));
        GetOnly remote = new GetOnly(); transport(remote); open(key); beginRead(); drain();
        assertTrue(remote.calls.isEmpty()); assertTrue(messages.stream().anyMatch(message -> message.contains("设置中读取网页资料")));
        assertEquals("frozen", runtime.repository.nextOperation().getString("status"));
    }
    @Test public void localLabelManagerStillArchivesWithoutChangingNoteAssociations() throws Exception {
        LocalFeatureRepository features = new LocalFeatureRepository(runtime.repository); features.createLabel("旅行");
        String key = runtime.repository.create("note_entry", "life", DAY, new JSONObject().put("text", "Keep linked tag").put("labels", new JSONArray().put("旅行"))); open(key);
        GetOnly remote = new GetOnly(); transport(remote); panel.showLabelManager(); AlertDialog manager = ShadowAlertDialog.getLatestAlertDialog();
        int travel = option(manager, "旅行"); manager.getListView().performItemClick(null, travel, travel); AlertDialog action = ShadowAlertDialog.getLatestAlertDialog();
        assertEquals("归档标签", action.getButton(AlertDialog.BUTTON_POSITIVE).getText().toString()); action.getButton(AlertDialog.BUTTON_POSITIVE).performClick(); drain();
        assertFalse(features.availableLabelNames().toString().contains("旅行")); assertEquals("[\"旅行\"]", new LabelRepository(runtime.repository).labelsForNote(key).getJSONArray("labels").toString()); assertTrue(remote.calls.isEmpty());
    }
}
