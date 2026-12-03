package xyz.haoduoyu.personal;

import android.app.AlertDialog;
import android.Manifest;
import android.content.pm.PackageManager;
import android.media.AudioRecord;
import android.app.Application;
import android.app.DatePickerDialog;
import android.app.job.JobInfo;
import android.app.job.JobScheduler;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Bundle;
import android.os.Looper;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Insets;
import android.view.WindowInsets;
import android.view.View;
import android.view.ViewGroup;
import android.webkit.WebView;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;

import org.json.JSONObject;
import org.json.JSONArray;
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
import org.robolectric.shadows.ShadowActivity;
import org.robolectric.shadows.ShadowAudioRecord;
import org.robolectric.shadows.ShadowToast;

import java.io.IOException;
import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.lang.reflect.Field;
import java.net.Proxy;
import java.net.ProxySelector;
import java.net.SocketAddress;
import java.net.URI;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;

import xyz.haoduoyu.personal.offline.ApiClient;
import xyz.haoduoyu.personal.offline.JsonUtil;
import xyz.haoduoyu.personal.offline.LocalRepository;
import xyz.haoduoyu.personal.offline.OfflineRuntime;
import xyz.haoduoyu.personal.offline.SqliteStateStore;

import static org.junit.Assert.*;

/** Exercises real native widgets and SQLite; no request may reach a real server. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 28)
@LooperMode(LooperMode.Mode.PAUSED)
@SQLiteMode(SQLiteMode.Mode.NATIVE)
public final class NativeWorkbenchActivityTest {
    private ActivityController<NativeWorkbenchActivity> controller;
    private Object previousFactory;
    private ProxySelector previousProxy;
    private final List<String> attemptedMethods = new CopyOnWriteArrayList<>();
    private final List<URI> escapedNetwork = new CopyOnWriteArrayList<>();

    @Before public void isolateLocalRuntime() throws Exception {
        OfflineRuntime prior = singleton();
        if (prior != null) closeRuntime(prior);
        runtimeField("instance").set(null, null);
        previousFactory = runtimeField("transportFactory").get(null);
        Supplier<ApiClient.Transport> offline = () -> (method, path, body) -> {
            attemptedMethods.add(method);
            throw new IOException("Synthetic offline transport; real requests forbidden");
        };
        runtimeField("transportFactory").set(null, offline);
        previousProxy = ProxySelector.getDefault();
        ProxySelector.setDefault(new ProxySelector() {
            @Override public List<Proxy> select(URI uri) {
                escapedNetwork.add(uri);
                throw new SecurityException("No real network in native workbench tests");
            }
            @Override public void connectFailed(URI uri, SocketAddress address, IOException failure) { }
        });
        bootstrapSchedulerFramework();
        bootstrapNativeRuntime();
    }

    /** Load Robolectric's host JNI DLL, not an application database or runtime. */
    private static void bootstrapNativeRuntime() throws Exception {
        assertNull("Native fixture setup must not initialize the app runtime", singleton());
        long started = hostMillis();
        System.err.println("[native-startup] host native DLL bootstrap begin hostUptimeMs=" + started);
        ExecutorService nativeLoader = java.util.concurrent.Executors.newSingleThreadExecutor(task -> {
            Thread thread = new Thread(task, "native-host-dll-bootstrap");
            thread.setDaemon(true);
            return thread;
        });
        java.util.concurrent.Future<Boolean> loaded = nativeLoader.submit(() -> {
            org.robolectric.nativeruntime.DefaultNativeRuntimeLoader.injectAndLoad();
            return true;
        });
        try {
            assertTrue(loaded.get(60, TimeUnit.SECONDS));
        } catch (java.util.concurrent.TimeoutException exceeded) {
            loaded.cancel(true);
            throw new AssertionError("Robolectric host native DLL bootstrap exceeded its 60s bound; app startup was not attempted", exceeded);
        } finally {
            nativeLoader.shutdownNow();
        }
        assertNull("Host JNI loading must leave the app runtime uninitialized", singleton());
        System.err.println("[native-startup] host native DLL bootstrap complete hostElapsedMs=" + (hostMillis() - started));
    }

    /**
     * The diagnostic first-method failure was in Robolectric's MethodHandle/static
     * initialization of NetworkRequest.Type while JobInfo was being constructed.
     * Complete that host-only framework bootstrap before timing the Activity.
     * This constructs a real JobInfo.Builder, but schedules no work, creates no app
     * repository/database, and leaves the application's asynchronous startup intact.
     */
    private static void bootstrapSchedulerFramework() throws Exception {
        assertNull("Framework bootstrap must not initialize the app runtime", singleton());
        long started = hostMillis();
        System.err.println("[native-startup] scheduler framework bootstrap begin hostUptimeMs=" + started);
        ComponentName syntheticService = new ComponentName(RuntimeEnvironment.getApplication(), "xyz.haoduoyu.synthetic.FrameworkBootstrapService");
        ExecutorService framework = java.util.concurrent.Executors.newSingleThreadExecutor(task -> {
            Thread thread = new Thread(task, "native-scheduler-framework-bootstrap");
            thread.setDaemon(true);
            return thread;
        });
        java.util.concurrent.Future<JobInfo.Builder> bootstrap = framework.submit(() ->
                new JobInfo.Builder(1, syntheticService).setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY));
        try {
            assertNotNull(bootstrap.get(60, TimeUnit.SECONDS));
        } catch (java.util.concurrent.TimeoutException exceeded) {
            bootstrap.cancel(true);
            throw new AssertionError("Robolectric scheduler framework bootstrap exceeded its 60s host bound; app startup was not attempted", exceeded);
        } finally {
            framework.shutdownNow();
        }
        assertNull("Only Android framework classes may be bootstrapped here", singleton());
        System.err.println("[native-startup] scheduler framework bootstrap complete hostElapsedMs=" + (hostMillis() - started));
    }

    void assertNoWebsiteRequests() {
        assertTrue("Local rendering must not send a website request: " + attemptedMethods, attemptedMethods.isEmpty());
    }

    @After public void stopWorkersAndRestoreEnvironment() throws Exception {
        try {
            if (controller != null) destroy(null);
            OfflineRuntime runtime = singleton();
            if (runtime != null) closeRuntime(runtime);
            runtimeField("instance").set(null, null);
            JobScheduler jobs = (JobScheduler) RuntimeEnvironment.getApplication().getSystemService(Context.JOB_SCHEDULER_SERVICE);
            if (jobs != null) jobs.cancelAll();
            Shadows.shadowOf(Looper.getMainLooper()).idle();
            assertTrue("Nothing may escape the synthetic transport", escapedNetwork.isEmpty());
            assertTrue("A local-only user has not authorized any write", attemptedMethods.stream().allMatch("GET"::equals));
        } finally {
            runtimeField("transportFactory").set(null, previousFactory);
            ProxySelector.setDefault(previousProxy);
        }
    }

    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE) @Config(sdk=35,qualifiers="w360dp-h800dp-port-mdpi")
    public void rendersRepeatedFutureTodosWithSyntheticData() throws Exception {
        NativeWorkbenchActivity activity = launch(null);
        OfflineRuntime runtime = ready(activity);
        java.time.LocalDate day = java.time.LocalDate.parse(beijingToday());
        runtime.local.submit(() -> {
            JSONArray rows = new JSONArray();
            JSONObject schedule = new JSONObject();
            for (int i = 0; i < 5; i++) {
                String id = String.format(java.util.Locale.ROOT, "72000000-0000-4000-8000-%012d", i);
                String key = "unscheduled_todo:" + id;
                String task = i < 2 ? "练习英语口语" : "整理本月读书笔记";
                rows.put(new JSONObject().put("entity_id", key).put("source_id", id)
                        .put("source", "unscheduled_todo").put("entity_type", "unscheduled_todo")
                        .put("completed", i == 4 ? 1 : 0).put("version", 2)
                        .put("date", JSONObject.NULL).put("deleted_at", JSONObject.NULL)
                        .put("created_at", day + "T00:00:00.000Z").put("text", task));
                String repeat = i < 2 ? "week" : "month";
                java.time.LocalDate target = i == 0 || i == 4 ? day : i == 1 ? day.plusWeeks(1) : day.plusMonths(1);
                schedule.put(key, new JSONObject().put("version", 2).put("scope", "fixture-scope")
                        .put("period", xyz.haoduoyu.personal.offline.FutureTodoTimes.period(repeat, target))
                        .put("recurrence", i == 4 ? "" : repeat));
            }
            runtime.repository.applyRemote("fixture-owner", "fixture-scope", rows,
                    new JSONObject().put("complete", true).put("scope_id", "fixture-scope")
                            .put("snapshot_format", "haoduoyu-workbench-snapshot-v2"));
            runtime.repository.mutateTodoFeatures(features -> features.put("future_schedule_details", schedule));
            return null;
        }).get(5, TimeUnit.SECONDS);
        button(activity, "未来").performClick();
        runtime.changed();
        WorkbenchList list = field(activity, "list", WorkbenchList.class);
        await("Repeating copies were not grouped", () -> recordAdapter(list).getCount() == 2);
        measureWorkbench(activity, 360, 800);
        String visible = viewText(workbenchRoot(activity));
        assertTrue(visible.contains("每周 2 次 · 本周 1/2"));
        assertTrue(visible.contains("每月 2 次 · 本月 3/2，多做了 1 次"));
        assertNotNull(findAction(workbenchRoot(activity), "额外完成一次：整理本月读书笔记"));
    }

    @Test public void startsWithoutWebViewAndPreservesEarlyInputAcrossNativeTabs() throws Exception {
        NativeWorkbenchActivity activity=launch(null);EditText composer=field(activity,"composer",EditText.class);
        assertEquals(0,webViews(activity.getWindow().getDecorView()));assertTrue(composer.isEnabled());
        composer.setText("A thought entered before local startup finished");OfflineRuntime runtime=ready(activity);
        assertEquals(5,field(activity,"tabs",LinearLayout.class).getChildCount());assertEquals("A thought entered before local startup finished",composer.getText().toString());
        NativeNotesPanel notes=openNotes(activity,"life");notes.start();notes.editor.setText("A separate life-note draft");
        button(activity,"每日待办").performClick();assertEquals("A thought entered before local startup finished",composer.getText().toString());drain(runtime);
        assertTrue(runtime.repository.snapshot().getJSONObject("drafts").toString().contains("A separate life-note draft"));
    }

    @Test public void bottomNavigationMatchesCurrentWebsiteAndHidesMemoEntries() throws Exception {
        NativeWorkbenchActivity activity=launch(null);OfflineRuntime runtime=ready(activity);
        await("Initial workbench state was not rendered", () -> field(activity,"displayedState",JSONObject.class)!=null);
        LinearLayout navigation=field(activity,"tabs",LinearLayout.class);
        String[] labels={"内容复盘","每日待办","碎碎念","想法池","AI 日报"},pages={"review","todo","notes","ideas","ai-reports"};
        assertEquals(5,navigation.getChildCount());
        for(int i=0;i<labels.length;i++){Button item=(Button)navigation.getChildAt(i);assertEquals(labels[i],item.getText().toString());assertEquals(pages[i],item.getTag());assertEquals(labels[i],item.getContentDescription());assertNotNull(item.getCompoundDrawables()[1]);assertEquals("todo".equals(pages[i]),item.isSelected());}
        LinearLayout root=workbenchRoot(activity);assertEquals(root.getChildCount()-1,root.indexOfChild(navigation));
        LinearLayout bar=(LinearLayout)root.getChildAt(0);
        LinearLayout headingRow=(LinearLayout)bar.getChildAt(0);
        assertSame(headingRow,button(activity,"搜索").getParent());
        assertSame(headingRow,field(activity,"status",TextView.class).getParent());
        TextView heading=field(activity,"heading",TextView.class);
        assertTrue(isDescendant(heading,bar));assertTrue(heading.isAccessibilityHeading());
        assertSame(headingRow,button(activity,"设置").getParent());
        assertEquals("每日待办",heading.getText().toString());
        assertNull(findButton(root,"更多"));assertNull(findButton(root,"备忘录"));assertNull(findButton(root,"提醒"));assertNull(findButton(root,"图文"));
        assertEquals(View.VISIBLE,field(activity,"status",android.widget.TextView.class).getVisibility());
        assertEquals("",field(activity,"status",TextView.class).getText().toString());assertNotNull(field(activity,"status",TextView.class).getContentDescription());
        field(activity,"composer",EditText.class).setText("Keep input while opening native destinations");String slot=field(activity,"slot",String.class);
        button(activity,"内容复盘").performClick();assertNativeIntent(activity,"xyz.haoduoyu.personal.modules.NativeContentReviewActivity");
        button(activity,"AI 日报").performClick();assertNativeIntent(activity,"xyz.haoduoyu.personal.modules.NativeAiDailyActivity");
        assertNull(navigation.findViewWithTag("ai-diagnosis"));
        button(activity,"设置").performClick();assertNull(settingsView(activity).findViewWithTag(NativeSettingsSheet.ACTION_TAG+13));
        assertEquals("todo",field(activity,"tab",String.class));assertTrue(navigation.findViewWithTag("todo").isSelected());
        drain(runtime);assertEquals("Keep input while opening native destinations",runtime.repository.draft(slot));assertEquals(0,runtime.repository.snapshot().getJSONArray("operations").length());assertEquals(0,webViews(root));
    }

    @Test public void mobileIdeasOpensLocalAndBackKeepsDailyDraft() throws Exception {
        NativeWorkbenchActivity activity = launch(null);
        OfflineRuntime runtime = ready(activity);
        EditText composer = field(activity, "composer", EditText.class);
        composer.setText("合成待办草稿");
        String slot = field(activity, "slot", String.class);
        LinearLayout tabs = field(activity, "tabs", LinearLayout.class);
        assertTrue(tabs.findViewWithTag("ideas").performClick());
        Intent intent = Shadows.shadowOf(activity).getNextStartedActivity();
        assertEquals(NativeIdeasActivity.class.getName(), intent.getComponent().getClassName());
        controller.pause().stop();
        ActivityController<NativeIdeasActivity> opened = Robolectric.buildActivity(NativeIdeasActivity.class, intent).setup();
        try {
            NativeIdeasActivity ideas = opened.get();
            View root = ideas.getWindow().getDecorView();
            await("Local ideas were not displayed", () -> root.findViewWithTag("ideas-filter:open") != null);
            assertTrue(root.findViewWithTag("native_tab_ideas").isSelected());
            assertEquals("来源 · 本机碎碎念", ((Button)root.findViewWithTag("ideas-source")).getText());
            ideas.onBackPressed();
            assertTrue(ideas.isFinishing());
        } finally { opened.pause().stop().destroy(); }
        controller.restart().start().resume();
        assertTrue(tabs.findViewWithTag("todo").isSelected());
        assertEquals("合成待办草稿", composer.getText().toString());
        drain(runtime);
        assertEquals("合成待办草稿", runtime.repository.draft(slot));
        assertEquals(0, runtime.repository.snapshot().getJSONArray("operations").length());
    }

    @Test public void nativeSettingsCloseAndBackPreserveTheExactTodoEditorAndSelection() throws Exception {
        NativeWorkbenchActivity activity=launch(null);OfflineRuntime runtime=ready(activity);EditText input=field(activity,"composer",EditText.class);
        input.setText("Synthetic unsubmitted text survives settings");input.setSelection(7,18);String slot=field(activity,"slot",String.class);
        button(activity,"设置").performClick();View root=settingsView(activity);assertTrue(root.findViewWithTag("native_settings_page_sync").performClick());
        assertTrue(root.findViewWithTag("native_settings_close").performClick());assertFalse(field(activity,"settingsSheet",NativeSettingsSheet.class).isShowing());
        assertSame(input,field(activity,"composer",EditText.class));assertEquals("Synthetic unsubmitted text survives settings",input.getText().toString());assertEquals(7,input.getSelectionStart());assertEquals(18,input.getSelectionEnd());
        button(activity,"设置").performClick();settingsView(activity).findViewWithTag("native_settings_page_backup").performClick();activity.onBackPressed();assertTrue(field(activity,"settingsSheet",NativeSettingsSheet.class).isShowing());assertNotNull(settingsView(activity).findViewWithTag("native_settings_page_sync"));activity.onBackPressed();assertFalse(field(activity,"settingsSheet",NativeSettingsSheet.class).isShowing());
        drain(runtime);assertEquals("Synthetic unsubmitted text survives settings",runtime.repository.draft(slot));assertEquals(0,runtime.repository.snapshot().getJSONArray("operations").length());assertTrue(attemptedMethods.isEmpty());assertEquals(0,webViews(workbenchRoot(activity)));
    }

    @Test public void freshInstallExplainsTheLocalStartAndReadsTheWebsiteOnlyWhenAsked() throws Exception {
        NativeWorkbenchActivity activity=launch(null);OfflineRuntime runtime=ready(activity);
        Button read=field(activity,"firstRunRead",Button.class);TextView empty=field(activity,"empty",TextView.class);
        await("Fresh install state not shown",()->read.getVisibility()==View.VISIBLE&&empty.getVisibility()==View.VISIBLE);
        assertTrue(empty.getText().toString().startsWith("这台手机还没有好多鱼记录"));assertTrue(empty.getText().toString().contains("允许同步后"));
        assertTrue(attemptedMethods.isEmpty());assertTrue(escapedNetwork.isEmpty());assertEquals(0,webViews(workbenchRoot(activity)));
        read.performClick();AlertDialog dialog=ShadowAlertDialog.getLatestAlertDialog();
        assertTrue(dialog.isShowing());assertTrue(viewText(dialog.getWindow().getDecorView()).contains("不会上传本机内容"));
        dialog.getButton(AlertDialog.BUTTON_NEGATIVE).performClick();Shadows.shadowOf(Looper.getMainLooper()).idle();
        assertTrue("Opening the explanation must not read the website",attemptedMethods.isEmpty());
        assertFalse(runtime.repository.workspace().optBoolean("upload_consented"));
        runtime.repository.create("todo",null,beijingToday(),new JSONObject().put("text","整理今天的采访提纲"));runtime.changed();
        await("Fresh install state must leave once a local record exists",()->read.getVisibility()==View.GONE);
        assertFalse(empty.getText().toString().contains("这台手机还没有好多鱼记录"));
    }

    @Test public void groupedWebsiteReadEntryOpensRealReviewWithoutReadingOrGrantingUpload() throws Exception {
        NativeWorkbenchActivity activity=launch(null);OfflineRuntime runtime=ready(activity);EditText input=field(activity,"composer",EditText.class);input.setText("Synthetic draft before website connection review");
        button(activity,"设置").performClick();assertTrue(clickSettingsAction(activity,NativeSettingsSheet.READ_WEBSITE));AlertDialog read=ShadowAlertDialog.getLatestAlertDialog();
        assertTrue(read.isShowing());assertTrue(viewText(read.getWindow().getDecorView()).contains("从网页版读取数据"));assertTrue(viewText(read.getWindow().getDecorView()).contains("不会上传本机内容"));assertTrue(read.getButton(AlertDialog.BUTTON_POSITIVE).isEnabled());
        assertTrue(attemptedMethods.isEmpty());assertFalse(runtime.repository.workspace().optBoolean("upload_consented"));assertEquals(0,runtime.repository.snapshot().getJSONArray("operations").length());
        read.getButton(AlertDialog.BUTTON_NEGATIVE).performClick();Shadows.shadowOf(Looper.getMainLooper()).idle();assertEquals("Synthetic draft before website connection review",input.getText().toString());assertEquals(0,webViews(workbenchRoot(activity)));
    }

    @Test public void firstWebsiteReadSafelyClosesAnUntouchedNewNotesWriter() throws Exception {
        NativeWorkbenchActivity activity=launch(null);OfflineRuntime runtime=ready(activity);NativeNotesPanel notes=openNotes(activity,"life");notes.start();assertTrue(notes.hasOpenEditor());
        button(activity,"设置").performClick();assertTrue(clickSettingsAction(activity,NativeSettingsSheet.READ_WEBSITE));AlertDialog read=ShadowAlertDialog.getLatestAlertDialog();await("Read dialog listener not installed",()->read.getButton(AlertDialog.BUTTON_POSITIVE).getText().toString().contains("重试"));read.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
        assertFalse(notes.hasOpenEditor());await("Explicit read did not start",()->!attemptedMethods.isEmpty());assertEquals(0,sourceRows(runtime.repository.snapshot(),"note_entry").size());assertEquals("life",field(activity,"tab",String.class));
    }
    @Test public void firstWebsiteReadWaitsForTheCurrentNewNotesDraftInsteadOfChangingItsIdentity() throws Exception {
        NativeWorkbenchActivity activity=launch(null);OfflineRuntime runtime=ready(activity);NativeNotesPanel notes=openNotes(activity,"life");notes.start();notes.editor.setText("Synthetic note stays local before first connection");String slot=notes.activeDraftSlot();
        button(activity,"设置").performClick();assertTrue(clickSettingsAction(activity,NativeSettingsSheet.READ_WEBSITE));AlertDialog read=ShadowAlertDialog.getLatestAlertDialog();await("Read dialog listener not installed",()->read.getButton(AlertDialog.BUTTON_POSITIVE).getText().toString().contains("重试"));read.getButton(AlertDialog.BUTTON_POSITIVE).performClick();assertTrue(attemptedMethods.isEmpty());assertEquals("Synthetic note stays local before first connection",notes.editor.getText().toString());
        await("New note not committed before first binding",()->sourceRows(runtime.repository.snapshot(),"note_entry").size()==1&&!notes.isSaving());drain(runtime);assertEquals("Synthetic note stays local before first connection",sourceRows(runtime.repository.snapshot(),"note_entry").get(0).getString("text"));
        read.getButton(AlertDialog.BUTTON_POSITIVE).performClick();await("Explicit read did not begin after local commit",()->!attemptedMethods.isEmpty());assertEquals(1,sourceRows(runtime.repository.snapshot(),"note_entry").size());
    }

    @Test public void nativeSettingsRecreationRestoresGroupAndKeepsTodoAndNotesDrafts() throws Exception {
        NativeWorkbenchActivity activity=launch(null);OfflineRuntime runtime=ready(activity);field(activity,"composer",EditText.class).setText("Synthetic daily draft before settings");String daily=field(activity,"slot",String.class);
        NativeNotesPanel notes=openNotes(activity,"life");notes.start();notes.editor.setText("Synthetic note draft before settings");String note=notes.activeDraftSlot();
        assertTrue(isDescendant(button(activity,"设置"),(ViewGroup)workbenchRoot(activity).getChildAt(0)));
        button(activity,"设置").performClick();settingsView(activity).findViewWithTag("native_settings_page_tools").performClick();Bundle saved=new Bundle();destroy(saved);NativeWorkbenchActivity restored=launch(saved);ready(restored);
        await("Settings not restored after local startup",()->field(restored,"settingsSheet",NativeSettingsSheet.class)!=null&&field(restored,"settingsSheet",NativeSettingsSheet.class).isShowing());
        assertNotNull(settingsView(restored).findViewWithTag(NativeSettingsSheet.ACTION_TAG+17));settingsView(restored).findViewWithTag("native_settings_close").performClick();
        NativeNotesPanel restoredNotes=notes(restored);await("Notes draft not restored",()->restoredNotes.hasOpenEditor());assertEquals("Synthetic note draft before settings",restoredNotes.editor.getText().toString());
        button(restored,"每日待办").performClick();assertEquals("Synthetic daily draft before settings",field(restored,"composer",EditText.class).getText().toString());drain(runtime);
        assertEquals("Synthetic daily draft before settings",runtime.repository.draft(daily));assertEquals("Synthetic note draft before settings",runtime.repository.draft(note));assertEquals(0,webViews(workbenchRoot(restored)));assertTrue(attemptedMethods.isEmpty());
    }

    @Test public void nativeReaderNavigationRetainsCategoryAndDraftsAcrossRecreation() throws Exception {
        NativeWorkbenchActivity activity=launch(null);OfflineRuntime runtime=ready(activity);
        field(activity,"composer",EditText.class).setText("Independent daily draft");String daily=field(activity,"slot",String.class);
        NativeNotesPanel notes=openNotes(activity,"work");notes.start();notes.editor.setText("Work note survives reader navigation");String work=notes.activeDraftSlot();
        button(activity,"AI 日报").performClick();assertNativeIntent(activity,"xyz.haoduoyu.personal.modules.NativeAiDailyActivity");button(activity,"内容复盘").performClick();assertNativeIntent(activity,"xyz.haoduoyu.personal.modules.NativeContentReviewActivity");
        assertEquals("work",field(activity,"tab",String.class));assertTrue(field(activity,"tabs",LinearLayout.class).findViewWithTag("notes").isSelected());assertEquals("碎碎念",field(activity,"heading",TextView.class).getText().toString());
        Bundle state=new Bundle();destroy(state);NativeWorkbenchActivity restored=launch(state);ready(restored);NativeNotesPanel restoredNotes=notes(restored);
        await("Work note not restored",()->restoredNotes.hasOpenEditor());assertEquals("work",field(restored,"tab",String.class));assertEquals(work,restoredNotes.activeDraftSlot());assertEquals("Work note survives reader navigation",restoredNotes.editor.getText().toString());
        button(restored,"每日待办").performClick();assertEquals("Independent daily draft",field(restored,"composer",EditText.class).getText().toString());
        drain(runtime);assertEquals("Independent daily draft",runtime.repository.draft(daily));assertEquals("Work note survives reader navigation",runtime.repository.draft(work));assertEquals(0,webViews(restored.getWindow().getDecorView()));
    }

    @Test public void hiddenMemoStoredDataAndSavedStateTextAreRetainedWithoutVisibleRoute() throws Exception {
        NativeWorkbenchActivity activity=launch(null);OfflineRuntime runtime=ready(activity);
        runtime.local.submit(()->{String group=runtime.repository.create("memo_group","",null,new JSONObject().put("title","Hidden preserved group").put("position",0));String key=runtime.repository.create("memo_note","",null,new JSONObject().put("title","Hidden preserved note").put("body","Preserve this exact old memo body").put("position",0).put("group_id",group.substring(group.indexOf(':')+1)));runtime.repository.remove(key);runtime.repository.setUiState("tab","memo");runtime.repository.setDraft("composer:memo:"+beijingToday(),"Existing memo draft");return null;}).get(5,TimeUnit.SECONDS);
        Bundle state=new Bundle();destroy(state);state.putString("tab","memo");state.putString("draft","Last hidden memo saved-state input");state.putString("draft_slot","composer:memo:"+beijingToday());
        NativeWorkbenchActivity restored=launch(state);ready(restored);drain(runtime);
        assertEquals("todo",field(restored,"tab",String.class));assertEquals("",field(restored,"composer",EditText.class).getText().toString());assertNull(findButton(workbenchRoot(restored),"备忘录"));
        assertEquals(1,sourceRows(runtime.repository.snapshot(),"memo_group").size());assertEquals(1,sourceRows(runtime.repository.snapshot(),"memo_note").size());assertEquals("Preserve this exact old memo body",sourceRows(runtime.repository.snapshot(),"memo_note").get(0).getString("body"));assertEquals("Existing memo draft",runtime.repository.draft("composer:memo:"+beijingToday()));assertTrue(runtime.repository.snapshot().getJSONObject("drafts").toString().contains("Last hidden memo saved-state input"));
        button(restored,"设置").performClick();assertTrue(clickSettingsAction(restored,3));AlertDialog trash=ShadowAlertDialog.getLatestAlertDialog();assertTrue(viewText(trash.getWindow().getDecorView()).contains("没有已删除记录"));
    }

    @Test public void secondaryNativeSettingsHintOpensGearOnlyAfterLocalStartupAndIsConsumed() throws Exception {
        NativeWorkbenchActivity activity=launch(null,new Intent().putExtra(NativeNavigation.OPEN_SETTINGS,true));ready(activity);await("Native settings not opened",()->field(activity,"settingsSheet",NativeSettingsSheet.class)!=null&&field(activity,"settingsSheet",NativeSettingsSheet.class).isShowing());
        assertFalse(activity.getIntent().hasExtra(NativeNavigation.OPEN_SETTINGS));assertNull(settingsView(activity).findViewWithTag(NativeSettingsSheet.ACTION_TAG+13));assertEquals("todo",field(activity,"tab",String.class));assertEquals(0,webViews(workbenchRoot(activity)));
    }

    @Test public void tappingSelectedBottomTabKeepsCursorCategoryQueryAndDraftSlot() throws Exception {
        NativeWorkbenchActivity activity=launch(null);ready(activity);EditText input=field(activity,"composer",EditText.class);input.setText("An existing daily draft");input.setSelection(3);String daily=field(activity,"slot",String.class);button(activity,"每日待办").performClick();assertEquals(3,input.getSelectionStart());assertEquals(daily,field(activity,"slot",String.class));
        NativeNotesPanel notes=openNotes(activity,"work");notes.start();notes.editor.setText("A selected work-note draft");notes.editor.setSelection(4);String work=notes.activeDraftSlot();button(activity,"碎碎念").performClick();
        assertEquals("work",field(activity,"tab",String.class));assertEquals(work,notes.activeDraftSlot());assertEquals(4,notes.editor.getSelectionStart());assertEquals("A selected work-note draft",notes.editor.getText().toString());
        assertEquals(View.GONE,field(activity,"list",WorkbenchList.class).getVisibility());assertFalse(viewText(notes).contains("历史日历"));
    }

    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE) @Config(sdk=35,qualifiers="w360dp-h800dp-port-mdpi")
    public void keyboardInsetsHideOnlyBottomNavigationAndPreserveNativeDraft() throws Exception {
        NativeWorkbenchActivity activity=launch(null);ready(activity);
        EditText input=field(activity,"composer",EditText.class);input.setText("Keep typing while IME changes");
        LinearLayout root=workbenchRoot(activity),navigation=field(activity,"tabs",LinearLayout.class);
        WindowInsets bars=new WindowInsets.Builder().setInsets(WindowInsets.Type.systemBars(),Insets.of(3,24,5,20))
                .setInsets(WindowInsets.Type.ime(),Insets.NONE).setVisible(WindowInsets.Type.ime(),false).build();
        assertTrue(root.dispatchApplyWindowInsets(bars).isConsumed());
        assertEquals(3,root.getPaddingLeft());assertEquals(24,root.getPaddingTop());assertEquals(5,root.getPaddingRight());
        assertEquals(20,root.getPaddingBottom());assertEquals(View.VISIBLE,navigation.getVisibility());
        WindowInsets keyboard=new WindowInsets.Builder(bars).setInsets(WindowInsets.Type.ime(),Insets.of(0,0,0,260))
                .setVisible(WindowInsets.Type.ime(),true).build();
        assertTrue(root.dispatchApplyWindowInsets(keyboard).isConsumed());
        assertEquals(260,root.getPaddingBottom());assertEquals(View.GONE,navigation.getVisibility());
        assertEquals(View.GONE,field(activity,"composeBar",LinearLayout.class).getVisibility());
        assertNotNull(workbenchRoot(activity).findViewWithTag("quick_capture"));
        assertTrue(input.isEnabled());assertEquals("Keep typing while IME changes",input.getText().toString());
        root.dispatchApplyWindowInsets(bars);assertEquals(View.VISIBLE,navigation.getVisibility());assertEquals(20,root.getPaddingBottom());
        assertEquals("Keep typing while IME changes",input.getText().toString());
        assertEquals(0,webViews(root));
    }

    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE) @Config(sdk=35,qualifiers="w360dp-h800dp-port-mdpi")
    public void narrowPhoneMeasuresNativeTouchTargetsAndComposerBeforeTheRecordList() throws Exception {
        NativeWorkbenchActivity activity=launch(null);OfflineRuntime runtime=ready(activity);
        runtime.local.submit(()->{runtime.repository.create("todo","",beijingToday(),new JSONObject().put("text","A native row fits on a narrow phone"));return null;}).get(5,TimeUnit.SECONDS);
        runtime.changed();WorkbenchList records=field(activity,"list",WorkbenchList.class);await("Narrow fixture missing",()->recordAdapter(records).getCount()==1);measureWorkbench(activity,320,740);
        LinearLayout root=workbenchRoot(activity),navigation=field(activity,"tabs",LinearLayout.class),toolbar=field(activity,"todoPanels",LinearLayout.class),compose=field(activity,"composeBar",LinearLayout.class);
        assertEquals(320,root.getMeasuredWidth());
        String[] todoTabs = {"今日", "未来", "日历", "常用"};
        assertEquals(todoTabs.length,toolbar.getChildCount());
        for (int i = 0; i < todoTabs.length; i++) {
            assertEquals(todoTabs[i], ((Button) toolbar.getChildAt(i)).getText().toString());
        }
        for(int i=0;i<navigation.getChildCount();i++)assertTouchTarget(navigation.getChildAt(i));for(int i=0;i<toolbar.getChildCount();i++)assertTouchTarget(toolbar.getChildAt(i));
        assertTouchTarget(root.findViewWithTag("quick_capture"));assertTouchTarget(button(activity,"设置"));assertTouchTarget(field(activity,"dateButton",Button.class));
        assertFalse(compose.isShown());
        assertTrue(records.getMeasuredHeight()>=48);assertTrue(navigation.getBottom()<=root.getMeasuredHeight());
        View row=recordAdapter(records).getView(0,null,records);measureRow(row,records.getMeasuredWidth());assertTouchTarget(findAction(row,"标记完成"));assertTrue(row.isLongClickable());
        assertNoHorizontalOverflow(root);button(activity,"碎碎念").performClick();measureWorkbench(activity,320,740);assertNoHorizontalOverflow(root);assertEquals(0,webViews(root));
    }

    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE) @Config(sdk=35, qualifiers="w320dp-h740dp-port-mdpi")
    public void voicePermissionDenialKeepsNarrowDailyComposerUsable() throws Exception {
        NativeWorkbenchActivity activity = launch(null);
        ready(activity);
        EditText editor = field(activity, "composer", EditText.class);
        editor.setText("合成键盘草稿");
        Shadows.shadowOf(activity.getApplication()).denyPermissions(Manifest.permission.RECORD_AUDIO);
        measureWorkbench(activity, 320, 740);
        workbenchRoot(activity).findViewWithTag("quick_capture").performClick();
        QuickCaptureSheet capture=field(activity,"quickCapture",QuickCaptureSheet.class);
        editor=capture.editor;
        Button microphone=findButton(capture.dialog.getWindow().getDecorView(),"语音输入");
        assertNotNull(microphone);
        microphone.performClick();
        ShadowActivity.PermissionsRequest request = Shadows.shadowOf(activity).getLastRequestedPermission();
        assertNotNull(request);
        assertEquals(NativeVoiceInput.PERMISSION, request.requestCode);
        assertArrayEquals(new String[]{Manifest.permission.RECORD_AUDIO}, request.requestedPermissions);
        activity.onRequestPermissionsResult(request.requestCode, request.requestedPermissions,
                new int[]{PackageManager.PERMISSION_DENIED});
        Shadows.shadowOf(Looper.getMainLooper()).idle();
        assertEquals("未获得麦克风权限，可以继续打字", ShadowToast.getTextOfLatestToast());
        assertFalse(field(activity, "voiceInput", NativeVoiceInput.class).isOpen());
        assertTrue(editor.isEnabled());
        editor.append("继续");
        assertEquals("合成键盘草稿继续", editor.getText().toString());
    }

    @Test public void voiceCancelWhileRecordingStopsMicrophoneWithoutTranscribing() throws Exception {
        assertVoiceCaptureDiscarded(false);
    }

    @Test public void voiceBackgroundWhileRecordingStopsMicrophoneWithoutTranscribing() throws Exception {
        assertVoiceCaptureDiscarded(true);
    }

    private void assertVoiceCaptureDiscarded(boolean background) throws Exception {
        NativeWorkbenchActivity activity = launch(null);
        ready(activity);
        EditText editor = field(activity, "composer", EditText.class);
        editor.setText("合成保留草稿");
        List<byte[]> sent = new CopyOnWriteArrayList<>();
        NativeVoiceInput voice = installSyntheticTranscriber(activity, (wav, cancelled) -> {
            sent.add(wav);
            return "合成识别";
        });
        CountDownLatch reading = new CountDownLatch(1);
        CountDownLatch finishRead = new CountDownLatch(1);
        AtomicReference<AudioRecord> recorder = new AtomicReference<>();
        AtomicReference<Thread> captureThread = new AtomicReference<>();
        ShadowAudioRecord.setSourceProvider(input -> new ShadowAudioRecord.AudioRecordSource() {
            @Override public int readInShortArray(short[] samples, int offset, int length, boolean blocking) {
                recorder.set(input);
                captureThread.set(Thread.currentThread());
                reading.countDown();
                try {
                    if (!finishRead.await(10, TimeUnit.SECONDS)) return AudioRecord.ERROR;
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    return AudioRecord.ERROR;
                }
                samples[offset] = 17;
                return 1;
            }
        });
        boolean paused = false;
        try {
            AlertDialog dialog = startSyntheticRecording(activity);
            assertTrue("The capture worker reached the microphone", reading.await(5, TimeUnit.SECONDS));
            assertEquals(AudioRecord.RECORDSTATE_RECORDING, recorder.get().getRecordingState());
            if (background) {
                controller.pause();
                paused = true;
            } else {
                dialog.getButton(AlertDialog.BUTTON_NEGATIVE).performClick();
            }
            Shadows.shadowOf(Looper.getMainLooper()).idle();
            assertFalse(dialog.isShowing());
            assertFalse(voice.isOpen());
            assertEquals(AudioRecord.RECORDSTATE_STOPPED, recorder.get().getRecordingState());
            finishRead.countDown();
            captureThread.get().join(5000);
            assertFalse("Capture worker must exit", captureThread.get().isAlive());
            assertEquals(AudioRecord.STATE_UNINITIALIZED, recorder.get().getState());
            Shadows.shadowOf(Looper.getMainLooper()).idle();
            assertTrue(sent.isEmpty());
            assertEquals("合成保留草稿", editor.getText().toString());
        } finally {
            finishRead.countDown();
            voice.dismiss();
            ShadowAudioRecord.clearSource();
            if (paused) controller.resume();
        }
    }

    @Test public void voiceAt55SecondsWaitsForManualSendAndPreservesChangedEditor() throws Exception {
        NativeWorkbenchActivity activity = launch(null);
        ready(activity);
        EditText editor = field(activity, "composer", EditText.class);
        editor.setText("原始合成草稿");
        editor.setSelection(2);
        List<byte[]> sent = new CopyOnWriteArrayList<>();
        CountDownLatch returnTranscript = new CountDownLatch(1);
        String transcript = "合成识别结果";
        NativeVoiceInput voice = installSyntheticTranscriber(activity, (wav, cancelled) -> {
            sent.add(wav);
            if (!returnTranscript.await(10, TimeUnit.SECONDS)) throw new IOException("Timed out waiting for draft edit");
            return transcript;
        });
        AtomicInteger supplied = new AtomicInteger();
        ShadowAudioRecord.setSource(new ShadowAudioRecord.AudioRecordSource() {
            @Override public int readInShortArray(short[] samples, int offset, int length, boolean blocking) {
                java.util.Arrays.fill(samples, offset, offset + length, (short) 17);
                supplied.addAndGet(length);
                return length;
            }
        });
        try {
            AlertDialog dialog = startSyntheticRecording(activity);
            editor=field(activity,"quickCapture",QuickCaptureSheet.class).editor;
            Button action = dialog.getButton(AlertDialog.BUTTON_POSITIVE);
            await("Full recording should wait for manual recognition", () -> "识别".contentEquals(action.getText()));
            int expectedSamples = 55 * 16000;
            assertEquals(expectedSamples, supplied.get());
            assertTrue(sent.isEmpty());
            assertEquals("原始合成草稿", editor.getText().toString());
            action.performClick();
            await("One explicit recognition request", () -> sent.size() == 1);
            byte[] wav = sent.get(0);
            assertEquals(44 + expectedSamples * 2, wav.length);
            java.nio.ByteBuffer header = java.nio.ByteBuffer.wrap(wav).order(java.nio.ByteOrder.LITTLE_ENDIAN);
            assertEquals(16000, header.getInt(24));
            assertEquals(expectedSamples * 2, header.getInt(40));
            editor.setText("用户改写的合成草稿");
            returnTranscript.countDown();
            await("Changed editor should offer copy", () -> "复制文字".contentEquals(action.getText()));
            assertEquals("用户改写的合成草稿", editor.getText().toString());
            action.performClick();
            android.content.ClipboardManager clipboard =
                    (android.content.ClipboardManager) activity.getSystemService(Context.CLIPBOARD_SERVICE);
            assertEquals(transcript, clipboard.getPrimaryClip().getItemAt(0).getText().toString());
            assertEquals("用户改写的合成草稿", editor.getText().toString());
            assertEquals(1, sent.size());
        } finally {
            returnTranscript.countDown();
            voice.dismiss();
            ShadowAudioRecord.clearSource();
        }
    }

    private static NativeVoiceInput installSyntheticTranscriber(NativeWorkbenchActivity activity,
            NativeVoiceInput.Transcriber transcriber) throws ReflectiveOperationException {
        NativeVoiceInput voice = new NativeVoiceInput(activity, transcriber);
        Field owner = NativeWorkbenchActivity.class.getDeclaredField("voiceInput");
        owner.setAccessible(true);
        owner.set(activity, voice);
        Shadows.shadowOf(activity.getApplication()).grantPermissions(Manifest.permission.RECORD_AUDIO);
        return voice;
    }

    private static AlertDialog startSyntheticRecording(NativeWorkbenchActivity activity) throws Exception {
        workbenchRoot(activity).findViewWithTag("quick_capture").performClick();
        QuickCaptureSheet capture=field(activity,"quickCapture",QuickCaptureSheet.class);
        findButton(capture.dialog.getWindow().getDecorView(),"语音输入").performClick();
        AlertDialog dialog = ShadowAlertDialog.getLatestAlertDialog();
        assertNotNull(dialog);
        assertTrue(dialog.isShowing());
        Button start = dialog.getButton(AlertDialog.BUTTON_POSITIVE);
        assertEquals("开始录音", start.getText().toString());
        start.performClick();
        return dialog;
    }

    @Test public void dailyDateStepsKeepSeparateDraftsAndDoNotShowInFuture() throws Exception {
        NativeWorkbenchActivity activity = launch(null);
        OfflineRuntime runtime = ready(activity);
        EditText editor = field(activity, "composer", EditText.class);
        editor.setText("合成当天草稿");
        dateAction(activity,"前一天").performClick();
        drain(runtime);
        assertEquals("", editor.getText().toString());
        editor.setText("合成前一天草稿");
        dateAction(activity,"后一天").performClick();
        drain(runtime);
        assertEquals("合成当天草稿", editor.getText().toString());
        dateAction(activity,"前一天").performClick();
        drain(runtime);
        assertEquals("合成前一天草稿", editor.getText().toString());
        button(activity, "未来").performClick();
        drain(runtime);
        assertEquals("核对网站排期",field(activity,"dateButton",Button.class).getContentDescription());
    }

    @Test public void repeatedStaleCompletionTapDisablesOnlyAffectedRowUntilDurableWrite() throws Exception {
        NativeWorkbenchActivity activity=launch(null);OfflineRuntime runtime=ready(activity);
        String[] keys=runtime.local.submit(()->new String[]{
                runtime.repository.create("todo","",beijingToday(),new JSONObject().put("text","First synthetic task")),
                runtime.repository.create("todo","",beijingToday(),new JSONObject().put("text","Second synthetic task"))}).get(5,TimeUnit.SECONDS);
        runtime.changed();WorkbenchList records=field(activity,"list",WorkbenchList.class);await("Completion fixtures not visible",()->recordAdapter(records).getCount()==2);drain(runtime);
        int index=0;for(int i=0;i<recordAdapter(records).getCount();i++)if(viewText(recordAdapter(records).getView(i,null,records)).contains("First synthetic task"))index=i;
        int selected=index,other=1-index;View stale=recordAdapter(records).getView(selected,null,records);
        Button first=findAction(stale,"标记完成");assertNotNull(first);
        java.util.concurrent.CountDownLatch entered=new java.util.concurrent.CountDownLatch(1),release=new java.util.concurrent.CountDownLatch(1);
        java.util.concurrent.Future<?> blocked=runtime.local.submit(()->{entered.countDown();try{if(!release.await(5,TimeUnit.SECONDS))throw new AssertionError("Synthetic SQLite blocker timed out");}catch(InterruptedException interrupted){Thread.currentThread().interrupt();}});
        assertTrue(entered.await(5,TimeUnit.SECONDS));
        try{
            first.performClick();first.performClick();
            assertEquals(Collections.singleton(keys[0]),field(activity,"pendingRecordWrites",java.util.Set.class));
            assertFalse(findAction(recordAdapter(records).getView(selected,null,records),"标记完成").isEnabled());
            assertTrue(findAction(recordAdapter(records).getView(other,null,records),"标记完成").isEnabled());
            assertFalse("The repository must not change before the local write runs",runtime.repository.snapshot().getJSONObject("entities").getJSONObject(keys[0]).getJSONObject("local").optBoolean("completed"));
        }finally{release.countDown();blocked.get(5,TimeUnit.SECONDS);}
        expandCompleted(activity);
        await("Completion write, pending guard or rendered row did not settle",()->runtime.repository.snapshot().getJSONObject("entities").getJSONObject(keys[0]).getJSONObject("local").optBoolean("completed")
                &&field(activity,"pendingRecordWrites",java.util.Set.class).isEmpty()
                &&recordAction(records,"标记未完成：First synthetic task")!=null);
        Button revert=recordAction(records,"标记未完成：First synthetic task");assertNotNull(revert);assertTrue(revert.isEnabled());
        revert.performClick();await("The completed row must be toggleable after the first write",()->!runtime.repository.snapshot().getJSONObject("entities").getJSONObject(keys[0]).getJSONObject("local").optBoolean("completed")
                &&field(activity,"pendingRecordWrites",java.util.Set.class).isEmpty());
        assertFalse(runtime.repository.snapshot().getJSONObject("entities").getJSONObject(keys[1]).getJSONObject("local").optBoolean("completed"));
    }

    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE) @Config(sdk=35,qualifiers="w360dp-h800dp-port-mdpi")
    public void touchingQuickChipCreatesOneDurableLocalTodoWithoutConsumingComposer() throws Exception {
        NativeWorkbenchActivity activity=launch(null);OfflineRuntime runtime=ready(activity);
        String template=runtime.local.submit(()->new xyz.haoduoyu.personal.offline.LocalFeatureRepository(runtime.repository).createTemplate("写日记")).get(5,TimeUnit.SECONDS);
        runtime.changed();await("Local chip not rendered",()->findAction(workbenchRoot(activity),"常用事项：写日记")!=null);
        EditText input=field(activity,"composer",EditText.class);input.setText("Keep the independent typed draft");String slot=field(activity,"slot",String.class);drain(runtime);
        measureWorkbench(activity,360,800);Button chip=findAction(workbenchRoot(activity),"常用事项：写日记");assertTouchTarget(chip);
        touchNativeView(workbenchRoot(activity),chip);chip.performClick();
        await("Template use did not commit",()->new xyz.haoduoyu.personal.offline.LocalFeatureRepository(runtime.repository).associationsForDate(beijingToday()).length()==1);
        drain(runtime);assertEquals(1,sourceRows(runtime.repository.snapshot(),"todo").size());assertEquals(1,runtime.repository.snapshot().getJSONArray("operations").length());
        assertEquals("Keep the independent typed draft",input.getText().toString());assertEquals("Keep the independent typed draft",runtime.repository.draft(slot));
        Button added=findAction(workbenchRoot(activity),"常用事项：写日记");assertTrue(added.getContentDescription().toString().contains("今日已添加"));assertFalse(added.isEnabled());
        String key=new xyz.haoduoyu.personal.offline.LocalFeatureRepository(runtime.repository).associationsForDate(beijingToday()).getJSONObject(0).getString("todo_key");
        Bundle state=new Bundle();destroy(state);NativeWorkbenchActivity restored=launch(state);ready(restored);
        assertEquals("Keep the independent typed draft",field(restored,"composer",EditText.class).getText().toString());
        assertFalse(findAction(workbenchRoot(restored),"常用事项：写日记").isEnabled());
        runtime.local.submit(()->new xyz.haoduoyu.personal.offline.LocalFeatureRepository(runtime.repository).useTemplate(template,beijingToday())).get(5,TimeUnit.SECONDS);
        assertEquals(key,new xyz.haoduoyu.personal.offline.LocalFeatureRepository(runtime.repository).associationsForDate(beijingToday()).getJSONObject(0).getString("todo_key"));assertEquals(1,sourceRows(runtime.repository.snapshot(),"todo").size());
    }

    @Test public void nativeCompletedChoicePreservesLegacyFallbackAndPersistsExplicitOverride() throws Exception {
        NativeWorkbenchActivity activity=launch(null);OfflineRuntime runtime=ready(activity);
        runtime.local.submit(()->{
            runtime.repository.discoverPublicTarget(ApiClient.ORIGIN,"aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa");
            new xyz.haoduoyu.personal.offline.TodoFeatures(runtime.repository).setLocalCompletedMode("hide");
            String key=runtime.repository.create("todo","",beijingToday(),new JSONObject().put("text","A completed historical task"));runtime.repository.setComplete(key,true);
            new xyz.haoduoyu.personal.offline.LocalFeatureRepository(runtime.repository).createTemplate("Unrelated catalog addition");return null;
        }).get(5,TimeUnit.SECONDS);runtime.changed();drain(runtime);
        WorkbenchList records=field(activity,"list",WorkbenchList.class);await("Legacy hide preference was lost",()->recordAdapter(records).getCount()==0);
        xyz.haoduoyu.personal.offline.LocalFeatureRepository features=new xyz.haoduoyu.personal.offline.LocalFeatureRepository(runtime.repository);assertFalse(features.hasExplicitCompletedMode());
        String legacy=runtime.repository.todoFeaturesState().toString(),operations=runtime.repository.snapshot().getJSONArray("operations").toString();
        assertNull(findAction(workbenchRoot(activity),"完成后显示方式"));assertNull(findButton(workbenchRoot(activity),"划线显示"));
        openTodoSettings(activity);assertTrue(viewText(settingsView(activity)).contains("隐藏已完成"));
        assertTrue(clickSettingsAction(activity,NativeSettingsSheet.COMPLETED_MODE));
        assertEquals(1,ShadowAlertDialog.getLatestAlertDialog().getListView().getCheckedItemPosition());
        ShadowAlertDialog.getLatestAlertDialog().getListView().performItemClick(null,0,0);
        await("Explicit native strike choice not applied",()->features.hasExplicitCompletedMode()&&recordAdapter(records).getCount()==1);
        assertTrue(field(activity,"settingsSheet",NativeSettingsSheet.class).isShowing());assertTrue(viewText(settingsView(activity)).contains("划线显示"));
        closeTodoSettings(activity);
        assertEquals("strike",features.completedMode());assertEquals(legacy,runtime.repository.todoFeaturesState().toString());assertEquals(operations,runtime.repository.snapshot().getJSONArray("operations").toString());
        Bundle state=new Bundle();destroy(state);NativeWorkbenchActivity restored=launch(state);ready(restored);
        expandCompleted(restored);await("Explicit mode was not restored",()->recordAdapter(field(restored,"list",WorkbenchList.class)).getCount()==1);
        openTodoSettings(restored);assertTrue(viewText(settingsView(restored)).contains("划线显示"));
        assertEquals(legacy,runtime.repository.todoFeaturesState().toString());assertEquals(operations,runtime.repository.snapshot().getJSONArray("operations").toString());
    }

    @Test public void completedDisplaySettingsSurviveDatabaseReopenWithoutChangingRecordsDraftsOrQueue() throws Exception {
        NativeWorkbenchActivity activity=launch(null);OfflineRuntime runtime=ready(activity);
        runtime.local.submit(()->{
            String key=runtime.repository.create("todo","",beijingToday(),new JSONObject().put("text","Synthetic completed task"));
            runtime.repository.setComplete(key,true);return null;
        }).get(5,TimeUnit.SECONDS);runtime.changed();drain(runtime);
        field(activity,"composer",EditText.class).setText("Synthetic unsaved draft stays intact");drain(runtime);
        String slot = field(activity, "slot", String.class);
        JSONObject before = runtime.repository.snapshot();
        String entities = JsonUtil.canonical(before.getJSONObject("entities"));
        String operations = JsonUtil.canonical(before.getJSONArray("operations"));
        WorkbenchList list=field(activity,"list",WorkbenchList.class);expandCompleted(activity);assertEquals(1,recordAdapter(list).getCount());
        TextView done=findExactText(recordAdapter(list).getView(0,null,list),"Synthetic completed task");assertNotNull(done);
        assertTrue("Completed text must retain its strikethrough",(done.getPaintFlags()&android.graphics.Paint.STRIKE_THRU_TEXT_FLAG)!=0);
        assertNull(findButton(workbenchRoot(activity),"划线显示"));assertNull(findAction(workbenchRoot(activity),"完成后显示方式"));
        openTodoSettings(activity);assertTrue(clickSettingsAction(activity,NativeSettingsSheet.COMPLETED_MODE));
        AlertDialog choices=ShadowAlertDialog.getLatestAlertDialog();assertEquals(0,choices.getListView().getCheckedItemPosition());
        choices.getButton(AlertDialog.BUTTON_NEGATIVE).performClick();
        assertFalse(new xyz.haoduoyu.personal.offline.LocalFeatureRepository(runtime.repository).hasExplicitCompletedMode());
        assertTrue(clickSettingsAction(activity,NativeSettingsSheet.COMPLETED_MODE));ShadowAlertDialog.getLatestAlertDialog().getListView().performItemClick(null,1,1);
        await("Saved hide mode not reflected in settings",()->viewText(settingsView(activity)).contains("隐藏已完成"));
        closeTodoSettings(activity);
        await("Returning from settings must hide completed rows",()->recordAdapter(list).getCount()==0);
        assertTrue(field(activity,"empty",TextView.class).getText().toString().contains("设置 → 待办切换"));
        JSONObject hidden = runtime.repository.snapshot();
        assertEquals(entities, JsonUtil.canonical(hidden.getJSONObject("entities")));
        assertEquals(operations, JsonUtil.canonical(hidden.getJSONArray("operations")));
        assertEquals("Synthetic unsaved draft stays intact",runtime.repository.draft(slot));assertTrue(attemptedMethods.isEmpty());
        destroy(null);closeRuntime(runtime);runtimeField("instance").set(null,null);
        NativeWorkbenchActivity restored=launch(null);OfflineRuntime reopened=ready(restored);drain(reopened);
        WorkbenchList restoredList=field(restored,"list",WorkbenchList.class);assertEquals(0,recordAdapter(restoredList).getCount());
        assertEquals("hide",new xyz.haoduoyu.personal.offline.LocalFeatureRepository(reopened.repository).completedMode());
        assertEquals("Synthetic unsaved draft stays intact",field(restored,"composer",EditText.class).getText().toString());
        openTodoSettings(restored);assertTrue(viewText(settingsView(restored)).contains("隐藏已完成"));
        assertTrue(clickSettingsAction(restored,NativeSettingsSheet.COMPLETED_MODE));ShadowAlertDialog.getLatestAlertDialog().getListView().performItemClick(null,0,0);
        await("Strike mode not restored",()->recordAdapter(restoredList).getCount()==1&&viewText(settingsView(restored)).contains("划线显示"));
        closeTodoSettings(restored);
        TextView restoredDone=findExactText(recordAdapter(restoredList).getView(0,null,restoredList),"Synthetic completed task");assertNotNull(restoredDone);
        assertTrue((restoredDone.getPaintFlags()&android.graphics.Paint.STRIKE_THRU_TEXT_FLAG)!=0);
        JSONObject after = reopened.repository.snapshot();
        assertEquals(entities, JsonUtil.canonical(after.getJSONObject("entities")));
        assertEquals(operations, JsonUtil.canonical(after.getJSONArray("operations")));
        assertEquals("Synthetic unsaved draft stays intact",reopened.repository.draft(slot));assertTrue(attemptedMethods.isEmpty());
    }

    @Test public void managesRealOfflineTemplatesWithoutRemoteFeatureRequests() throws Exception {
        NativeWorkbenchActivity activity=launch(null);OfflineRuntime runtime=ready(activity);button(activity,"管理常用").performClick();
        AlertDialog manager=ShadowAlertDialog.getLatestAlertDialog();manager.getButton(AlertDialog.BUTTON_POSITIVE).performClick();Shadows.shadowOf(Looper.getMainLooper()).idle();
        AlertDialog editor=ShadowAlertDialog.getLatestAlertDialog();EditText input=findFirstInput(editor.getWindow().getDecorView());assertNotNull(input);input.setText("离线常用事项");editor.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
        await("Offline template not saved",()->new xyz.haoduoyu.personal.offline.LocalFeatureRepository(runtime.repository).templates(false).length()==1);
        drain(runtime);assertNotNull(findAction(workbenchRoot(activity),"常用事项：离线常用事项"));assertEquals(0,runtime.repository.snapshot().getJSONArray("operations").length());assertEquals(0,sourceRows(runtime.repository.snapshot(),"todo").size());
        button(activity,"管理常用").performClick();ShadowAlertDialog.getLatestAlertDialog().getListView().performItemClick(null,0,0);ShadowAlertDialog.getLatestAlertDialog().getListView().performItemClick(null,2,2);
        await("Template not archived",()->new xyz.haoduoyu.personal.offline.LocalFeatureRepository(runtime.repository).templates(false).length()==0);drain(runtime);
        assertNull(findAction(workbenchRoot(activity),"常用事项：离线常用事项"));assertEquals(0,runtime.repository.snapshot().getJSONArray("operations").length());
    }

    /** These are real Android View.draw/Skia renders in cloud Robolectric, never phone acceptance. */
    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE) @Config(sdk=35,qualifiers="w360dp-h800dp-port-mdpi")
    public void rendersWarmNativeWidgetsWithSyntheticDataForVisualReview() throws Exception {
        NativeWorkbenchActivity activity=launch(null);OfflineRuntime runtime=ready(activity);
        runtime.local.submit(()->{
            xyz.haoduoyu.personal.offline.LocalFeatureRepository features=new xyz.haoduoyu.personal.offline.LocalFeatureRepository(runtime.repository);
            String diary=features.createTemplate("写日记"),headline=features.createTemplate("头条3篇"),zhihu=features.createTemplate("知乎3篇"),tech=features.createTemplate("科技3篇");
            String done=features.useTemplate(headline,beijingToday());runtime.repository.setComplete(done,true);
            features.useTemplate(diary,beijingToday());features.useTemplate(zhihu,beijingToday());features.useTemplate(tech,beijingToday());return null;
        }).get(5,TimeUnit.SECONDS);
        runtime.changed();WorkbenchList records=field(activity,"list",WorkbenchList.class);await("Three pending tasks should remain visible with completed folded",()->recordAdapter(records).getCount()==3);
        assertTrue(field(activity,"completedToggle",Button.class).getText().toString().contains("(1)"));
        drain(runtime);field(activity,"composer",EditText.class).setText("");records.setSelection(0);
        assertNull("Production theme has no native ActionBar",activity.getActionBar());
        workbenchRoot(activity).dispatchApplyWindowInsets(new WindowInsets.Builder().setInsets(WindowInsets.Type.systemBars()|WindowInsets.Type.displayCutout()|WindowInsets.Type.ime(),Insets.NONE).build());
        measureWorkbench(activity,360,800);
        assertNull(findExactText(workbenchRoot(activity),"完成后"));assertNull(findButton(workbenchRoot(activity),"划线显示"));
        assertNull(findAction(workbenchRoot(activity),"完成后显示方式"));
        writeNativeScreenshot(activity,"r26-todo-360x800.png",360,800);
        measureWorkbench(activity,320,740);writeNativeScreenshot(activity,"r26-todo-320x740.png",320,740);
        assertEquals(0,webViews(workbenchRoot(activity)));
    }

    /** Offscreen Android rendering of the Notes views from the fixed historical source. */
    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE) @Config(sdk=35,qualifiers="w360dp-h800dp-port-mdpi")
    public void renders302NotesViewsWithMergedRecordsAndLabelHistory() throws Exception {
        NativeWorkbenchActivity activity=launch(null);OfflineRuntime runtime=ready(activity);
        java.time.LocalDate today = java.time.LocalDate.parse(beijingToday());
        boolean otherDayIsEarlier = today.getDayOfMonth() > 1;
        String otherDay = today.plusDays(otherDayIsEarlier ? -1 : 1).toString();
        runtime.local.submit(()->{
            runtime.repository.create("note_entry","life",beijingToday(),new JSONObject().put("text","傍晚散步，走到河边时风刚好停了。\n想把这些平常的小事记下来。"));
            runtime.repository.create("note_entry","life",beijingToday(),new JSONObject().put("text","今天给阳台的薄荷浇了水，新长出的叶子很柔软。"));
            runtime.repository.create("note_entry","work",beijingToday(),new JSONObject().put("text","先把手头的一件事做完，再开始下一件。").put("labels",new JSONArray().put("生活").put("工作")));
            runtime.repository.create("note_entry", "work", otherDay,
                    new JSONObject().put("text", "另一天的测试记录").put("labels", new JSONArray().put("工作")));
            new xyz.haoduoyu.personal.offline.LocalFeatureRepository(runtime.repository).createLabel("旅行");
            return null;
        }).get(5,TimeUnit.SECONDS);
        button(activity,"碎碎念").performClick();NativeNotesPanel notes=field(activity,"nativeNotes",NativeNotesPanel.class);
        await("Native notes not bound",()->notes.getVisibility()==View.VISIBLE&&viewText(notes).contains("傍晚散步"));
        assertEquals("碎碎念",field(activity,"heading",TextView.class).getText().toString());assertFalse(dateAction(activity,"后一天").isEnabled());field(activity,"dateSheet",android.app.Dialog.class).dismiss();
        assertNull(findButton(notes, "生活碎碎念"));
        assertNull(findButton(notes, "工作碎碎念"));
        assertNotNull(findAction(notes, "编辑碎碎念：先把手头"));
        assertNotNull(findButton(notes, "今日碎碎念"));
        assertNull(activity.getActionBar());
        // App content only, no crop: zero system-bar, cutout, and IME insets explicitly.
        workbenchRoot(activity).dispatchApplyWindowInsets(new WindowInsets.Builder().setInsets(WindowInsets.Type.systemBars()|WindowInsets.Type.displayCutout()|WindowInsets.Type.ime(),Insets.NONE).build());
        measureWorkbench(activity,360,800);assertNoHorizontalOverflow(workbenchRoot(activity));
        writeNativeScreenshot(activity,"r26-notes-saved-360x800.png",360,800);
        measureWorkbench(activity,320,740);assertNoHorizontalOverflow(workbenchRoot(activity));
        writeNativeScreenshot(activity,"r26-notes-saved-320x740.png",320,740);
        ((Button) notes.findViewWithTag("notes-view:history")).performClick();
        NativeNotesHistoryPanel history = field(notes, "history", NativeNotesHistoryPanel.class);
        await("Local history did not show both categories", () -> viewText(history).contains("先把手头") && viewText(history).contains("傍晚散步"));
        measureWorkbench(activity,360,800);assertNoHorizontalOverflow(workbenchRoot(activity));
        writeNativeScreenshot(activity,"r26-notes-history-360x800.png",360,800);
        findButton(history, "时间轴").performClick();
        findButton(history, "全部标签").performClick();
        AlertDialog filter = ShadowAlertDialog.getLatestAlertDialog();
        int work = labelIndex(filter, "工作");
        filter.getListView().performItemClick(null, work, work);
        assertTrue(viewText(history).contains("先把手头"));
        assertFalse(viewText(history).contains("傍晚散步"));
        String newest = viewText(history);
        assertTrue(newest.contains("另一天的测试记录"));
        assertEquals(otherDayIsEarlier, newest.indexOf("先把手头") < newest.indexOf("另一天的测试记录"));
        findButton(history, "时间：从新到旧").performClick();
        String oldest = viewText(history);
        assertEquals(otherDayIsEarlier, oldest.indexOf("另一天的测试记录") < oldest.indexOf("先把手头"));
        measureWorkbench(activity,360,800);assertNoHorizontalOverflow(workbenchRoot(activity));
        writeNativeScreenshot(activity,"r26-notes-timeline-360x800.png",360,800);
        ((Button) notes.findViewWithTag("notes-view:labels")).performClick();
        assertNotNull(findAction(notes, "删除标签 生活"));
        assertNotNull(findAction(notes, "删除标签 工作"));
        assertNotNull(findAction(notes, "删除标签 旅行"));
        measureWorkbench(activity,360,800);assertNoHorizontalOverflow(workbenchRoot(activity));
        writeNativeScreenshot(activity,"r26-notes-labels-360x800.png",360,800);
        ((Button) notes.findViewWithTag("notes-view:today")).performClick();
        findAction(notes, "编辑碎碎念：先把手头").performClick();
        assertEquals("work", field(field(notes, "active", Object.class), "category", String.class));
        assertTrue(notes.collapse.performClick());
        notes.start();notes.editor.setText("想记住此刻的心情，\n也给明天留一点期待。");
        measureWorkbench(activity,360,800);writeNativeScreenshot(activity,"r26-notes-editor-360x800.png",360,800);
        measureWorkbench(activity,320,740);writeNativeScreenshot(activity,"r26-notes-editor-320x740.png",320,740);
        assertEquals(0,webViews(workbenchRoot(activity)));
    }

    @Test public void copyingSyncedTodoPreservesExistingDraftAcrossRecreationAndSave() throws Exception {
        NativeWorkbenchActivity activity=launch(null);OfflineRuntime runtime=ready(activity);
        String day=field(activity,"date",String.class), originalSlot=field(activity,"slot",String.class);
        JSONObject original=new JSONObject().put("entity_id","todo:copy-fixture").put("source","todo")
                .put("source_id","copy-fixture").put("date",day).put("text","Existing synced todo")
                .put("completed",false).put("version",1).put("deleted_at",JSONObject.NULL);
        runtime.local.submit(()->{runtime.repository.applyRemote("copy-account","copy-scope",new JSONArray().put(original),
                new JSONObject().put("complete",true).put("scope_id","copy-scope").put("snapshot_format","haoduoyu-workbench-snapshot-v1"));return null;}).get(5,TimeUnit.SECONDS);
        runtime.changed();WorkbenchList list=field(activity,"list",WorkbenchList.class);
        await("Synced todo did not appear",()->recordAdapter(list).getCount()==1);
        field(activity,"composer",EditText.class).setText("My unfinished input must survive");
        recordAdapter(list).getView(0,null,list).performClick();
        AlertDialog actions=ShadowAlertDialog.getLatestAlertDialog();
        assertEquals("复制并编辑为新待办",actions.getListView().getAdapter().getItem(0).toString());
        actions.getListView().performItemClick(null,0,0);drain(runtime);
        String copySlot=field(activity,"slot",String.class);
        assertNotEquals(originalSlot,copySlot);
        assertEquals("My unfinished input must survive",runtime.repository.draft(originalSlot));
        assertEquals("Existing synced todo",runtime.repository.draft(copySlot));
        Bundle saved=new Bundle();destroy(saved);NativeWorkbenchActivity recreated=launch(saved);ready(recreated);
        assertEquals(copySlot,field(recreated,"slot",String.class));
        field(recreated,"composer",EditText.class).setText("The independently edited copy");
        saveButton(recreated).performClick();
        await("Copied todo was not saved",()->sourceRows(runtime.repository.snapshot(),"todo").size()==2
                &&field(recreated,"save",Button.class).isEnabled());drain(runtime);
        assertEquals("My unfinished input must survive",runtime.repository.draft(originalSlot));
        assertEquals("Existing synced todo",runtime.repository.snapshot().getJSONObject("entities")
                .getJSONObject("todo:copy-fixture").getJSONObject("local").getString("text"));
        button(recreated,"每日待办").performClick();
        assertEquals("My unfinished input must survive",field(recreated,"composer",EditText.class).getText().toString());
    }

    @Test public void savesOneDurableTodoAndDoesNotResurrectComposerAfterRecreation() throws Exception {
        NativeWorkbenchActivity activity = launch(null);
        OfflineRuntime runtime = ready(activity);
        field(activity, "composer", EditText.class).setText("Keep this todo through Activity recreation");
        saveButton(activity).performClick();
        await("Todo was not committed", () -> sourceRows(runtime.repository.snapshot(), "todo").size() == 1
                && field(activity, "save", Button.class).isEnabled());
        assertEquals("", field(activity, "composer", EditText.class).getText().toString());
        Bundle state = new Bundle();
        destroy(state);
        NativeWorkbenchActivity recreated = launch(state);
        ready(recreated);
        assertEquals("", field(recreated, "composer", EditText.class).getText().toString());
        drain(runtime);
        SqliteStateStore disk = new SqliteStateStore(RuntimeEnvironment.getApplication());
        try {
            List<JSONObject> rows = sourceRows(disk.read(), "todo");
            assertEquals(1, rows.size());
            assertEquals("Keep this todo through Activity recreation", rows.get(0).getString("text"));
        } finally { disk.close(); }
    }

    @Test public void createsWorkNoteLocallyWithoutShowingHiddenMemo() throws Exception {
        NativeWorkbenchActivity activity=launch(null);OfflineRuntime runtime=ready(activity);NativeNotesPanel notes=openNotes(activity,"work");notes.start();notes.editor.setText("Work note made while offline");advanceNotesSave();await("Work note was not committed",()->sourceRows(runtime.repository.snapshot(),"note_entry").size()==1&&!notes.isSaving());assertEquals("work",sourceRows(runtime.repository.snapshot(),"note_entry").get(0).getString("category"));assertEquals(0,sourceRows(runtime.repository.snapshot(),"memo_note").size());assertNull(findButton(workbenchRoot(activity),"备忘录"));assertEquals(0,webViews(activity.getWindow().getDecorView()));
    }

    @Test public void softDeletionCanBeRecoveredThroughTheNativeTrashDialog() throws Exception {
        NativeWorkbenchActivity activity = launch(null);
        OfflineRuntime runtime = ready(activity);
        field(activity, "composer", EditText.class).setText("Recover this local-only task");
        saveButton(activity).performClick();
        WorkbenchList list = field(activity, "list", WorkbenchList.class);
        await("Todo not shown", () -> recordAdapter(list).getCount() == 1 && field(activity, "save", Button.class).isEnabled());
        recordAdapter(list).getView(0, null, list).performClick();
        AlertDialog actions = ShadowAlertDialog.getLatestAlertDialog();
        int deleteIndex = actions.getListView().getAdapter().getCount() - 1;
        actions.getListView().performItemClick(null, deleteIndex, deleteIndex);
        Shadows.shadowOf(Looper.getMainLooper()).idle();
        Button undo = activity.findViewById(com.google.android.material.R.id.snackbar_action);
        assertNotNull(undo);
        undo.performClick();
        Shadows.shadowOf(Looper.getMainLooper()).idleFor(4,TimeUnit.SECONDS);
        assertFalse(deleted(sourceRows(runtime.repository.snapshot(),"todo").get(0)));
        recordAdapter(list).getView(0,null,list).performClick();
        actions=ShadowAlertDialog.getLatestAlertDialog();
        actions.getListView().performItemClick(null,deleteIndex,deleteIndex);
        Shadows.shadowOf(Looper.getMainLooper()).idle();
        View content=activity.findViewById(android.R.id.content);
        content.measure(View.MeasureSpec.makeMeasureSpec(360,View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(800,View.MeasureSpec.EXACTLY));
        content.layout(0,0,360,800);
        Shadows.shadowOf(Looper.getMainLooper()).idleFor(6,TimeUnit.SECONDS);
        await("Soft delete not committed", () -> deleted(sourceRows(runtime.repository.snapshot(), "todo").get(0)));
        button(activity, "设置").performClick();
        clickSettingsAction(activity,3);
        AlertDialog trash = ShadowAlertDialog.getLatestAlertDialog();
        assertEquals(1, trash.getListView().getAdapter().getCount());
        trash.getListView().performItemClick(null, 0, 0);
        AlertDialog restore = ShadowAlertDialog.getLatestAlertDialog();
        assertTrue(restore.getButton(AlertDialog.BUTTON_POSITIVE).performClick());
        await("Local restore not committed", () -> !deleted(sourceRows(runtime.repository.snapshot(), "todo").get(0)));
        assertEquals("Recover this local-only task", sourceRows(runtime.repository.snapshot(), "todo").get(0).getString("text"));
    }

    @Test public void todoMonthEntrySavesComposerAndOpensOnlyTheNativeReadPage() throws Exception {
        NativeWorkbenchActivity activity=launch(null);OfflineRuntime runtime=ready(activity);
        field(activity,"composer",EditText.class).setText("Keep while inspecting the month");String slot=field(activity,"slot",String.class),date=field(activity,"date",String.class);
        button(activity,"日历").performClick();drain(runtime);
        Intent opened=Shadows.shadowOf(activity).getNextStartedActivity();assertNotNull(opened);assertEquals("xyz.haoduoyu.personal.modules.TodoMonthActivity",opened.getComponent().getClassName());assertEquals(date,opened.getStringExtra("date"));assertTrue(opened.getBooleanExtra("local_native_month",false));assertNull(opened.getData());
        assertEquals("Keep while inspecting the month",runtime.repository.draft(slot));assertEquals(0,webViews(activity.getWindow().getDecorView()));
    }

    @Test public void auditEntryPreservesComposerAndLaunchesOnlyNativeSummaries() throws Exception {
        NativeWorkbenchActivity activity=launch(null);OfflineRuntime runtime=ready(activity);
        field(activity,"composer",EditText.class).setText("Keep while inspecting audit summaries");String slot=field(activity,"slot",String.class);
        button(activity,"设置").performClick();assertTrue(clickSettingsAction(activity,6));
        AlertDialog pages=ShadowAlertDialog.getLatestAlertDialog();ListView choices=pages.getListView();assertEquals(4,choices.getAdapter().getCount());
        assertEquals("操作日志 · 最近只读摘要",choices.getAdapter().getItem(3));choices.performItemClick(null,3,3);drain(runtime);
        Intent opened=Shadows.shadowOf(activity).getNextStartedActivity();assertNotNull(opened);assertEquals("xyz.haoduoyu.personal.modules.AuditActivity",opened.getComponent().getClassName());assertNull(opened.getData());
        assertEquals("Keep while inspecting audit summaries",runtime.repository.draft(slot));assertEquals(0,runtime.repository.snapshot().getJSONArray("operations").length());assertEquals(0,webViews(activity.getWindow().getDecorView()));
    }

    @Test public void publicationCsvEntryPreservesComposerAndOnlyOpensNativeChoicePage() throws Exception {
        NativeWorkbenchActivity activity=launch(null);OfflineRuntime runtime=ready(activity);
        field(activity,"composer",EditText.class).setText("Keep while preparing CSV export");String slot=field(activity,"slot",String.class);
        button(activity,"设置").performClick();assertTrue(clickSettingsAction(activity,9));drain(runtime);
        Intent opened=Shadows.shadowOf(activity).getNextStartedActivity();assertNotNull(opened);assertEquals("xyz.haoduoyu.personal.modules.PublicationExportActivity",opened.getComponent().getClassName());assertNull(opened.getData());
        assertEquals("Keep while preparing CSV export",runtime.repository.draft(slot));org.robolectric.shadows.ShadowActivity.IntentForResult navigation=Shadows.shadowOf(activity).getNextStartedActivityForResult();assertNotNull(navigation);assertEquals(-1,navigation.requestCode);assertNotEquals(Intent.ACTION_CREATE_DOCUMENT,navigation.intent.getAction());assertEquals(0,runtime.repository.snapshot().getJSONArray("operations").length());assertEquals(0,webViews(activity.getWindow().getDecorView()));
    }

    @Test public void backupInspectionEntryKeepsComposerAndDoesNotPassStateOrSourceUri() throws Exception {
        NativeWorkbenchActivity activity=launch(null);OfflineRuntime runtime=ready(activity);
        field(activity,"composer",EditText.class).setText("Keep while inspecting a separate backup");String slot=field(activity,"slot",String.class);
        button(activity,"设置").performClick();assertTrue(clickSettingsAction(activity,10));drain(runtime);
        Intent opened=Shadows.shadowOf(activity).getNextStartedActivity();assertNotNull(opened);assertEquals("xyz.haoduoyu.personal.modules.NativeBackupInspectorActivity",opened.getComponent().getClassName());assertNull(opened.getData());assertNull(opened.getExtras());
        assertEquals("Keep while inspecting a separate backup",runtime.repository.draft(slot));assertEquals(0,runtime.repository.snapshot().getJSONArray("operations").length());assertEquals(0,webViews(activity.getWindow().getDecorView()));
        org.robolectric.shadows.ShadowActivity.IntentForResult navigation=Shadows.shadowOf(activity).getNextStartedActivityForResult();assertNotNull(navigation);assertEquals(-1,navigation.requestCode);assertNotEquals(Intent.ACTION_OPEN_DOCUMENT,navigation.intent.getAction());
    }

    @Test public void preservedTextEntryOnlyOpensIndependentNativeListWithoutImporting() throws Exception {
        NativeWorkbenchActivity activity=launch(null);OfflineRuntime runtime=ready(activity);
        field(activity,"composer",EditText.class).setText("Keep current draft while reading preserved text");String slot=field(activity,"slot",String.class);
        button(activity,"设置").performClick();assertTrue(clickSettingsAction(activity,11));drain(runtime);
        Intent opened=Shadows.shadowOf(activity).getNextStartedActivity();assertNotNull(opened);assertEquals("xyz.haoduoyu.personal.modules.RecoveredTextActivity",opened.getComponent().getClassName());assertNull(opened.getData());assertNull(opened.getExtras());
        assertEquals("Keep current draft while reading preserved text",runtime.repository.draft(slot));assertEquals(0,runtime.repository.snapshot().getJSONArray("operations").length());assertEquals(0,webViews(activity.getWindow().getDecorView()));
    }

    @Test public void wholeBackupEntryKeepsActiveDraftAndOpensOnlyIndependentCopyManager() throws Exception {
        NativeWorkbenchActivity activity=launch(null);OfflineRuntime runtime=ready(activity);
        field(activity,"composer",EditText.class).setText("Current work must survive independent backup inspection");String slot=field(activity,"slot",String.class);
        button(activity,"设置").performClick();assertTrue(clickSettingsAction(activity,12));drain(runtime);
        Intent opened=Shadows.shadowOf(activity).getNextStartedActivity();assertNotNull(opened);assertEquals("xyz.haoduoyu.personal.modules.IndependentBackupsActivity",opened.getComponent().getClassName());assertNull(opened.getData());assertNull(opened.getExtras());
        assertEquals("Current work must survive independent backup inspection",runtime.repository.draft(slot));assertEquals(0,runtime.repository.snapshot().getJSONArray("operations").length());assertEquals(0,webViews(activity.getWindow().getDecorView()));
    }

    @Test public void monthDateNavigationReturnsToDailyTodosWithoutReplacingOtherDrafts() throws Exception {
        NativeWorkbenchActivity activity=launch(null);OfflineRuntime runtime=ready(activity);
        field(activity,"composer",EditText.class).setText("Preserve original daily input");String originalSlot=field(activity,"slot",String.class);
        openFuture(activity);field(activity,"composer",EditText.class).setText("Preserve undated input");String futureSlot=field(activity,"slot",String.class);
        Intent navigation=new Intent(activity,NativeWorkbenchActivity.class).putExtra("open_todo_date","2026-10-27");activity.onNewIntent(navigation);drain(runtime);
        assertEquals("todo",field(activity,"tab",String.class));assertEquals("daily",field(activity,"todoPanel",String.class));assertEquals("2026-10-27",field(activity,"date",String.class));assertEquals("",field(activity,"composer",EditText.class).getText().toString());
        assertEquals("Preserve original daily input",runtime.repository.draft(originalSlot));assertEquals("Preserve undated input",runtime.repository.draft(futureSlot));assertEquals(0,runtime.repository.snapshot().getJSONArray("operations").length());
        activity.onNewIntent(new Intent(activity,NativeWorkbenchActivity.class).putExtra("open_todo_date","2026-02-30"));assertEquals("2026-10-27",field(activity,"date",String.class));
    }

    @Test public void backupRequiresTheUsersSystemFileDestination() throws Exception {
        NativeWorkbenchActivity activity = launch(null);
        ready(activity);
        button(activity, "设置").performClick();
        clickSettingsAction(activity,4);
        await("Frozen backup picker not launched",()->Shadows.shadowOf(activity).peekNextStartedActivityForResult()!=null);
        Intent intent = Shadows.shadowOf(activity).getNextStartedActivityForResult().intent;
        assertEquals(Intent.ACTION_CREATE_DOCUMENT, intent.getAction());
        assertEquals("application/json", intent.getType());
        assertNull(intent.getData());
    }

    @Test public void backupFreezesVisibleInputBeforePickerAndKeepsFullRepositoryDuringLaterEdits() throws Exception {
        NativeWorkbenchActivity activity=launch(null);OfflineRuntime runtime=ready(activity);drain(runtime);
        seedRetainedArchive(runtime,new JSONArray().put(retainedConflict("backup-history","Historical original")));
        runtime.local.submit(()->{
            runtime.repository.mutateLabelState(state->state.put("synthetic_marker","LABEL_STATE"));
            runtime.repository.mutateTodoFeatures(state->state.put("synthetic_marker","TEMPLATE_STATE"));return null;
        }).get(5,TimeUnit.SECONDS);
        java.util.concurrent.CountDownLatch entered=new java.util.concurrent.CountDownLatch(1),release=new java.util.concurrent.CountDownLatch(1);
        runtime.local.execute(()->{entered.countDown();try{release.await(5,TimeUnit.SECONDS);}catch(InterruptedException interrupted){Thread.currentThread().interrupt();}});assertTrue(entered.await(5,TimeUnit.SECONDS));
        String slot=field(activity,"slot",String.class);field(activity,"composer",EditText.class).setText("Clicked input😀 with ordinary password prose");
        beginBackup(activity);assertTrue(field(activity,"preparingBackupExport",Boolean.class));assertNull(Shadows.shadowOf(activity).getNextStartedActivityForResult());
        field(activity,"composer",EditText.class).setText("Typed after the click");release.countDown();
        org.robolectric.shadows.ShadowActivity.IntentForResult picker=awaitBackupPicker(activity);String token=field(activity,"pendingBackupExport",String.class);
        JSONObject frozen=new JSONObject(new String(xyz.haoduoyu.personal.offline.NativeBackupExportFile.read(backupDirectory(activity),token),java.nio.charset.StandardCharsets.UTF_8));
        assertEquals("Clicked input😀 with ordinary password prose",frozen.getJSONObject("state").getJSONObject("drafts").getString(slot));
        assertEquals("LABEL_STATE",frozen.getJSONObject("state").getJSONObject("note_labels_v3").getString("synthetic_marker"));
        assertEquals("TEMPLATE_STATE",frozen.getJSONObject("state").getJSONObject("todo_features_v1").getString("synthetic_marker"));
        for(String key:new String[]{"entities","operations","conflicts","workspace","sync_stage"})assertJsonEquals(runtime.repository.snapshot().get(key),frozen.getJSONObject("state").get(key));
        java.time.Instant.parse(frozen.getString("exported_at"));assertEquals(4,frozen.length());assertEquals(1,picker.intent.getExtras().size());
        field(activity,"composer",EditText.class).setText("Edited while file picker is open");drain(runtime);JSONObject before=runtime.repository.snapshot();
        JSONObject exported=finishBackup(activity,picker,"frozen.json");assertJsonEquals(frozen,exported);assertRetainedStateUnchanged(runtime,before);
        assertEquals("Edited while file picker is open",runtime.repository.draft(slot));assertEquals("",field(activity,"pendingBackupExport",String.class));
    }

    @Test public void backupPickerRotationStoresOnlyTokenAndNeverRereadsRepositoryForTarget() throws Exception {
        NativeWorkbenchActivity activity=launch(null);OfflineRuntime runtime=ready(activity);drain(runtime);
        runtime.local.submit(()->{runtime.repository.setDraft("edit:synthetic","Frozen repository-only body");return null;}).get(5,TimeUnit.SECONDS);
        org.robolectric.shadows.ShadowActivity.IntentForResult picker=chooseBackup(activity);String token=field(activity,"pendingBackupExport",String.class);
        Bundle saved=new Bundle();destroy(saved);assertEquals(token,saved.getString("backup_export_token"));assertFalse(saved.toString().contains("Frozen repository-only body"));assertFalse(saved.containsKey("state"));
        NativeWorkbenchActivity restored=launch(saved);ready(restored);
        runtime.local.submit(()->{runtime.repository.setDraft("edit:synthetic","Newer repository body");return null;}).get(5,TimeUnit.SECONDS);
        JSONObject exported=finishBackup(restored,picker,"rotation.json");assertEquals("Frozen repository-only body",exported.getJSONObject("state").getJSONObject("drafts").getString("edit:synthetic"));
        assertEquals("Newer repository body",runtime.repository.draft("edit:synthetic"));assertFalse(new java.io.File(backupDirectory(restored),token+".json").exists());
    }

    @Test public void backupPreparationPauseQuickResumeAndFinishCancelOldPicker() throws Exception {
        NativeWorkbenchActivity activity=launch(null);OfflineRuntime runtime=ready(activity);drain(runtime);persistRetainedInputBaseline(activity,runtime);JSONObject before=runtime.repository.snapshot();
        for(int mode=0;mode<3;mode++){
            beginBackup(activity);runtime.local.submit(()->{}).get(5,TimeUnit.SECONDS);assertEquals(2,backupDirectory(activity).list().length);
            if(mode==2)activity.finish();else{controller.pause();if(mode==1)controller.resume();}
            drain(runtime);assertEquals(0,backupDirectory(activity).list().length);assertFalse(field(activity,"preparingBackupExport",Boolean.class));assertEquals("",field(activity,"pendingBackupExport",String.class));
            assertNull(Shadows.shadowOf(activity).getNextStartedActivityForResult());assertTrue(lastToast().contains("备份导出准备已取消"));assertRetainedStateUnchanged(runtime,before);
            if(mode==0)controller.resume();
        }
    }

    @Test public void backupPreparationDestroyedBeforeCallbackDiscardsFrozenFile() throws Exception {
        NativeWorkbenchActivity activity=launch(null);OfflineRuntime runtime=ready(activity);drain(runtime);persistRetainedInputBaseline(activity,runtime);JSONObject before=runtime.repository.snapshot();
        beginBackup(activity);runtime.local.submit(()->{}).get(5,TimeUnit.SECONDS);assertEquals(2,backupDirectory(activity).list().length);
        Bundle state=new Bundle();destroy(state);Shadows.shadowOf(Looper.getMainLooper()).idle();assertEquals("",state.getString("backup_export_token"));assertEquals(0,backupDirectory(activity).list().length);
        assertTrue(lastToast().contains("备份导出准备已取消"));NativeWorkbenchActivity restored=launch(state);ready(restored);assertNull(Shadows.shadowOf(restored).getNextStartedActivityForResult());assertRetainedStateUnchanged(runtime,before);
    }

    @Test public void backupCancelInvalidContentUriAndOldCallbackNeverWriteOrAlterOperations() throws Exception {
        NativeWorkbenchActivity activity=launch(null);OfflineRuntime runtime=ready(activity);drain(runtime);persistRetainedInputBaseline(activity,runtime);JSONObject before=runtime.repository.snapshot();
        org.robolectric.shadows.ShadowActivity.IntentForResult picker=chooseBackup(activity);String token=field(activity,"pendingBackupExport",String.class);
        activity.onActivityResult(picker.requestCode,android.app.Activity.RESULT_CANCELED,null);Shadows.shadowOf(Looper.getMainLooper()).idle();assertEquals(0,backupDirectory(activity).list().length);assertTrue(lastToast().contains("已取消"));
        for(String uri:new String[]{"file:///synthetic-never-written.json","content:/missing-authority"}){
            picker=chooseBackup(activity);activity.onActivityResult(picker.requestCode,android.app.Activity.RESULT_OK,new Intent().setData(android.net.Uri.parse(uri)));
            Shadows.shadowOf(Looper.getMainLooper()).idle();assertEquals(0,backupDirectory(activity).list().length);assertTrue(lastToast().contains("系统文件保存器"));
        }
        java.io.ByteArrayOutputStream bytes=new java.io.ByteArrayOutputStream();android.net.Uri target=android.net.Uri.parse("content://synthetic-backup/old.json");Shadows.shadowOf(activity.getContentResolver()).registerOutputStream(target,bytes);
        activity.onActivityResult(4001,android.app.Activity.RESULT_OK,new Intent().setData(target));drain(runtime);assertEquals(0,bytes.size());assertTrue(lastToast().contains("备份请求已失效"));assertRetainedStateUnchanged(runtime,before);
        assertFalse(new java.io.File(backupDirectory(activity),token+".json").exists());
    }

    @Test public void backupMissingDamagedAndInvalidTokenFailBeforeTargetWrite() throws Exception {
        NativeWorkbenchActivity activity=launch(null);OfflineRuntime runtime=ready(activity);drain(runtime);persistRetainedInputBaseline(activity,runtime);JSONObject before=runtime.repository.snapshot();
        for(int mode=0;mode<3;mode++){
            org.robolectric.shadows.ShadowActivity.IntentForResult picker=chooseBackup(activity);String token=field(activity,"pendingBackupExport",String.class);
            java.io.File cache=new java.io.File(backupDirectory(activity),token+".json");
            if(mode==0)assertTrue(cache.delete());else if(mode==1)try(java.io.FileOutputStream corrupt=new java.io.FileOutputStream(cache)){corrupt.write("truncated".getBytes(java.nio.charset.StandardCharsets.UTF_8));}
            else{xyz.haoduoyu.personal.offline.NativeBackupExportFile.discard(backupDirectory(activity),token);Field pending=NativeWorkbenchActivity.class.getDeclaredField("pendingBackupExport");pending.setAccessible(true);pending.set(activity,"../invalid");}
            android.net.Uri target=android.net.Uri.parse("content://synthetic-backup/damaged"+mode);java.io.ByteArrayOutputStream bytes=new java.io.ByteArrayOutputStream();Shadows.shadowOf(activity.getContentResolver()).registerOutputStream(target,bytes);
            int notices=org.robolectric.shadows.ShadowToast.shownToastCount();activity.onActivityResult(picker.requestCode,android.app.Activity.RESULT_OK,new Intent().setData(target));
            await("Damaged backup result missing",()->org.robolectric.shadows.ShadowToast.shownToastCount()>notices);assertEquals(0,bytes.size());assertTrue(lastToast().contains("未完成"));assertEquals(0,backupDirectory(activity).list().length);assertRetainedStateUnchanged(runtime,before);
        }
    }

    @Test public void backupSelectedWriteSurvivesRotationAndResultIsShownOnce() throws Exception {
        NativeWorkbenchActivity activity=launch(null);OfflineRuntime runtime=ready(activity);drain(runtime);persistRetainedInputBaseline(activity,runtime);JSONObject before=runtime.repository.snapshot();
        org.robolectric.shadows.ShadowActivity.IntentForResult picker=chooseBackup(activity);String token=field(activity,"pendingBackupExport",String.class);
        android.net.Uri target=android.net.Uri.parse("content://synthetic-backup/slow.json");java.util.concurrent.CountDownLatch entered=new java.util.concurrent.CountDownLatch(1),release=new java.util.concurrent.CountDownLatch(1);java.io.ByteArrayOutputStream bytes=new java.io.ByteArrayOutputStream();
        java.util.concurrent.atomic.AtomicBoolean closed=new java.util.concurrent.atomic.AtomicBoolean();
        Shadows.shadowOf(activity.getContentResolver()).registerOutputStream(target,new java.io.OutputStream(){
            @Override public void write(int b){bytes.write(b);}
            @Override public void write(byte[] b,int offset,int length)throws IOException{entered.countDown();try{if(!release.await(5,TimeUnit.SECONDS))throw new IOException("Test release missing");}catch(InterruptedException e){throw new IOException(e);}bytes.write(b,offset,length);}
            @Override public void close(){closed.set(true);}
        });
        activity.onActivityResult(picker.requestCode,android.app.Activity.RESULT_OK,new Intent().setData(target));assertTrue(entered.await(5,TimeUnit.SECONDS));
        Bundle saved=new Bundle();destroy(saved);assertEquals("",saved.getString("backup_export_token"));NativeWorkbenchActivity restored=launch(saved);ready(restored);release.countDown();
        await("Backup write did not survive rotation",()->closed.get()&&lastToast().contains("本机备份已导出"));assertEquals("haoduoyu-native-backup",new JSONObject(new String(bytes.toByteArray(),java.nio.charset.StandardCharsets.UTF_8)).getString("format"));
        assertFalse(new java.io.File(backupDirectory(restored),token+".json").exists());int notices=org.robolectric.shadows.ShadowToast.shownToastCount();controller.pause().resume();drain(runtime);assertEquals(notices,org.robolectric.shadows.ShadowToast.shownToastCount());assertRetainedStateUnchanged(runtime,before);
    }

    @Test public void backupPartialTargetFailureSurvivesDestroyWithoutLeakingOrRetrying() throws Exception {
        NativeWorkbenchActivity activity=launch(null);OfflineRuntime runtime=ready(activity);drain(runtime);persistRetainedInputBaseline(activity,runtime);JSONObject before=runtime.repository.snapshot();
        org.robolectric.shadows.ShadowActivity.IntentForResult picker=chooseBackup(activity);
        android.net.Uri target=android.net.Uri.parse("content://synthetic-backup/fail.json");java.util.concurrent.atomic.AtomicInteger written=new java.util.concurrent.atomic.AtomicInteger();
        java.util.concurrent.CountDownLatch entered=new java.util.concurrent.CountDownLatch(1),release=new java.util.concurrent.CountDownLatch(1);
        Shadows.shadowOf(activity.getContentResolver()).registerOutputStream(target,new java.io.OutputStream(){@Override public void write(int b)throws IOException{
            if(written.incrementAndGet()<=10)return;entered.countDown();try{if(!release.await(5,TimeUnit.SECONDS))throw new IOException("Test timeout");}catch(InterruptedException e){Thread.currentThread().interrupt();}throw new IOException("SYNTHETIC_PRIVATE_BACKUP_ERROR");
        }});
        activity.onActivityResult(picker.requestCode,android.app.Activity.RESULT_OK,new Intent().setData(target));assertTrue(entered.await(5,TimeUnit.SECONDS));Bundle state=new Bundle();destroy(state);release.countDown();
        await("Failure notice missing",()->lastToast().contains("目标文件可能不完整"));assertTrue(written.get()>10);assertFalse(lastToast().contains("SYNTHETIC_PRIVATE_BACKUP_ERROR"));assertEquals(0,backupDirectory(activity).list().length);
        int notices=org.robolectric.shadows.ShadowToast.shownToastCount(),count=written.get();NativeWorkbenchActivity restored=launch(state);ready(restored);drain(runtime);assertEquals(notices,org.robolectric.shadows.ShadowToast.shownToastCount());assertEquals(count,written.get());assertRetainedStateUnchanged(runtime,before);
    }

    @Test public void backupUnknownProcessResultIsExplicitConsumedOnceAndNotRetried() throws Exception {
        NativeWorkbenchActivity activity=launch(null);OfflineRuntime runtime=ready(activity);drain(runtime);org.robolectric.shadows.ShadowActivity.IntentForResult picker=chooseBackup(activity);String token=field(activity,"pendingBackupExport",String.class);
        Bundle saved=new Bundle();destroy(saved);Context app=RuntimeEnvironment.getApplication();app.getSharedPreferences("draft-export-results",Context.MODE_PRIVATE).edit().putString(token,"working-backup").commit();
        NativeWorkbenchActivity restored=launch(saved);ready(restored);assertTrue(lastToast().contains("主仓库备份导出结果未确认"));assertTrue(lastToast().contains("未自动重试"));assertEquals("",field(restored,"pendingBackupExport",String.class));assertEquals(0,backupDirectory(restored).list().length);
        assertTrue(app.getSharedPreferences("draft-export-results",Context.MODE_PRIVATE).getAll().isEmpty());int notices=org.robolectric.shadows.ShadowToast.shownToastCount();controller.pause().resume();drain(runtime);assertEquals(notices,org.robolectric.shadows.ShadowToast.shownToastCount());assertNull(Shadows.shadowOf(restored).getNextStartedActivityForResult());
    }

    @Test public void backupRejectsCredentialsWithoutOpeningPickerOrChangingOriginal() throws Exception {
        NativeWorkbenchActivity activity=launch(null);OfflineRuntime runtime=ready(activity);drain(runtime);JSONObject bad=retainedConflict("backup-sensitive","User prose contains password and 密码");
        bad.getJSONObject("operation").getJSONObject("wire").getJSONObject("headers").put("Authorization","SYNTHETIC_BACKUP_CREDENTIAL");seedRetainedArchive(runtime,new JSONArray().put(bad));persistRetainedInputBaseline(activity,runtime);JSONObject before=runtime.repository.snapshot();
        beginBackup(activity);await("Credential refusal missing",()->!field(activity,"preparingBackupExport",Boolean.class));assertNull(Shadows.shadowOf(activity).getNextStartedActivityForResult());assertTrue(lastToast().contains("异常凭据"));assertFalse(lastToast().contains("SYNTHETIC_BACKUP_CREDENTIAL"));assertEquals(0,backupDirectory(activity).list().length);assertRetainedStateUnchanged(runtime,before);
    }

    @Test public void backupAndSingleCopyPickerSelectionsCannotOverwriteEachOther() throws Exception {
        NativeWorkbenchActivity activity=launch(null);OfflineRuntime runtime=ready(activity);drain(runtime);
        JSONObject copy=retainedConflict("mutual","One selection at a time");org.robolectric.shadows.ShadowActivity.IntentForResult picker=chooseBackup(activity);String token=field(activity,"pendingBackupExport",String.class);
        beginRetainedExport(activity,new JSONArray().put(copy),0,true);drain(runtime);assertEquals(token,field(activity,"pendingBackupExport",String.class));assertEquals("",field(activity,"pendingDraftExport",String.class));assertNull(Shadows.shadowOf(activity).getNextStartedActivityForResult());
        activity.onActivityResult(picker.requestCode,android.app.Activity.RESULT_CANCELED,null);beginRetainedExport(activity,new JSONArray().put(copy),0,true);await("Retained picker missing",()->Shadows.shadowOf(activity).peekNextStartedActivityForResult()!=null);picker=Shadows.shadowOf(activity).getNextStartedActivityForResult();
        token=field(activity,"pendingDraftExport",String.class);beginBackup(activity);drain(runtime);assertEquals(token,field(activity,"pendingDraftExport",String.class));assertEquals("",field(activity,"pendingBackupExport",String.class));assertNull(Shadows.shadowOf(activity).getNextStartedActivityForResult());activity.onActivityResult(picker.requestCode,android.app.Activity.RESULT_CANCELED,null);
    }

    @Test public void combinedBackupFreezesModulesBeforePickerAndDoesNotReloadAfterRotation() throws Exception {
        NativeWorkbenchActivity activity=launch(null);OfflineRuntime runtime=ready(activity);drain(runtime);
        xyz.haoduoyu.personal.modules.LocalAiReportsStore store=new xyz.haoduoyu.personal.modules.LocalAiReportsStore(activity);
        JSONObject row=new JSONObject().put("id","synthetic-report").put("author","GPT").put("content","frozen module original")
                .put("created_at","2026-11-09T00:00:00Z").put("content_hash","synthetic");
        JSONObject data=new JSONObject().put("items",new JSONArray().put(row)).put("loaded_pages",1).put("next_offset",JSONObject.NULL);
        store.importComplete(xyz.haoduoyu.personal.modules.ModuleData.complete(data),1,xyz.haoduoyu.personal.modules.LocalRemindersStore.Origin.EXPLICIT_OFFLINE_CHOICE,"");
        button(activity,"设置").performClick();assertTrue(clickSettingsAction(activity,NativeSettingsSheet.EXPORT_MODULES));
        org.robolectric.shadows.ShadowActivity.IntentForResult picker=awaitBackupPicker(activity);
        assertTrue(picker.intent.getStringExtra(Intent.EXTRA_TITLE).contains("记录与模块资料"));
        Bundle saved=new Bundle();destroy(saved);NativeWorkbenchActivity restored=launch(saved);ready(restored);
        row.put("content","newer module after picker");store.importComplete(xyz.haoduoyu.personal.modules.ModuleData.complete(data),2,xyz.haoduoyu.personal.modules.LocalRemindersStore.Origin.EXPLICIT_OFFLINE_CHOICE,"");
        JSONObject exported=finishBackup(restored,picker,"joined-rotation.json");
        assertEquals("frozen module original",exported.getJSONObject("independent_modules").getJSONObject("ai_reports").getJSONArray("entries").getJSONObject(0).getJSONObject("data").getJSONArray("items").getJSONObject(0).getString("content"));
        assertEquals("newer module after picker",store.read().data.payload.getJSONArray("items").getJSONObject(0).getString("content"));
        assertFalse(restored.getDatabasePath(xyz.haoduoyu.personal.modules.LocalDiagnosisStore.DATABASE).exists());
    }
    @Test public void combinedBackupFailureOffersNoTargetAndLeavesCoreExportUsable() throws Exception {
        NativeWorkbenchActivity activity=launch(null);OfflineRuntime runtime=ready(activity);drain(runtime);
        File damaged=new File(activity.getNoBackupFilesDir(),"native-local-ai-reports-v1.json");byte[] original="broken-module-do-not-delete".getBytes(StandardCharsets.UTF_8);Files.write(damaged.toPath(),original);
        button(activity,"设置").performClick();assertTrue(clickSettingsAction(activity,NativeSettingsSheet.EXPORT_MODULES));
        await("Combined backup refusal missing",()->!field(activity,"preparingBackupExport",Boolean.class));
        assertNull(Shadows.shadowOf(activity).getNextStartedActivityForResult());assertTrue(lastToast().contains("仍可单独导出核心记录"));assertArrayEquals(original,Files.readAllBytes(damaged.toPath()));
        JSONObject backup=finishBackup(activity,chooseBackup(activity),"core-fallback.json");assertFalse(backup.has("independent_modules"));assertArrayEquals(original,Files.readAllBytes(damaged.toPath()));
    }

    @Test public void combinedBackupMemoryFailureResetsBusyAndDoesNotBlockCoreFallback() throws Exception {
        NativeWorkbenchActivity activity=launch(null);OfflineRuntime runtime=ready(activity);drain(runtime);
        Field provider=NativeWorkbenchActivity.class.getDeclaredField("moduleBackupSnapshot");provider.setAccessible(true);
        provider.set(activity,(java.util.concurrent.Callable<JSONObject>)()->{throw new OutOfMemoryError("synthetic allocation failure");});
        button(activity,"设置").performClick();assertTrue(clickSettingsAction(activity,NativeSettingsSheet.EXPORT_MODULES));
        await("Memory failure did not reset export",()->!field(activity,"preparingBackupExport",Boolean.class));
        assertTrue(lastToast().contains("内存不足"));assertNull(Shadows.shadowOf(activity).getNextStartedActivityForResult());
        assertFalse(finishBackup(activity,chooseBackup(activity),"oom-core-fallback.json").has("independent_modules"));
    }
    private static void beginBackup(NativeWorkbenchActivity activity){button(activity,"设置").performClick();assertTrue(clickSettingsAction(activity,4));}
    private static java.io.File backupDirectory(NativeWorkbenchActivity activity){return new java.io.File(activity.getCacheDir(),"native-backup-copies");}
    private static String lastToast(){return String.valueOf(org.robolectric.shadows.ShadowToast.getTextOfLatestToast());}
    private static org.robolectric.shadows.ShadowActivity.IntentForResult awaitBackupPicker(NativeWorkbenchActivity activity)throws Exception{
        await("Frozen backup picker missing",()->Shadows.shadowOf(activity).peekNextStartedActivityForResult()!=null);return Shadows.shadowOf(activity).getNextStartedActivityForResult();
    }
    private static org.robolectric.shadows.ShadowActivity.IntentForResult chooseBackup(NativeWorkbenchActivity activity)throws Exception{beginBackup(activity);return awaitBackupPicker(activity);}
    private static JSONObject finishBackup(NativeWorkbenchActivity activity,org.robolectric.shadows.ShadowActivity.IntentForResult picker,String filename)throws Exception{
        android.net.Uri target=android.net.Uri.parse("content://synthetic-backup/"+filename);java.io.ByteArrayOutputStream bytes=new java.io.ByteArrayOutputStream();java.util.concurrent.atomic.AtomicBoolean closed=new java.util.concurrent.atomic.AtomicBoolean();
        Shadows.shadowOf(activity.getContentResolver()).registerOutputStream(target,new java.io.FilterOutputStream(bytes){@Override public void close()throws IOException{super.close();closed.set(true);}});
        activity.onActivityResult(picker.requestCode,android.app.Activity.RESULT_OK,new Intent().setData(target));await("Frozen backup not written",()->closed.get()&&lastToast().contains("本机备份已导出"));return new JSONObject(new String(bytes.toByteArray(),java.nio.charset.StandardCharsets.UTF_8));
    }

    @Test public void selectedDraftJsonExportKeepsOnlyItsFieldsAndSurvivesPickerRecreation() throws Exception {
        NativeWorkbenchActivity activity=launch(null);OfflineRuntime runtime=ready(activity);
        String key="edit:memo-note:00000000-0000-4000-8000-000000000001";
        runtime.local.submit(()->{runtime.repository.setDraft(key,"  Selected body😀\r\n");runtime.repository.setDraft("edit-title:"+key.substring(5),"Selected title");runtime.repository.setDraft("composer:life:2026-11-08","Other private draft must stay out");return null;}).get(5,TimeUnit.SECONDS);
        org.robolectric.shadows.ShadowActivity.IntentForResult picker=chooseDraftExport(activity,"Selected body",0);
        assertEquals(Intent.ACTION_CREATE_DOCUMENT,picker.intent.getAction());assertEquals("application/json",picker.intent.getType());assertNull(picker.intent.getData());assertNull(picker.intent.getStringExtra(Intent.EXTRA_TEXT));
        String token=field(activity,"pendingDraftExport",String.class);assertFalse(token.isEmpty());
        Bundle saved=new Bundle();destroy(saved);assertEquals(token,saved.getString("draft_export_token"));assertFalse(saved.toString().contains("Selected body"));
        NativeWorkbenchActivity restored=launch(saved);
        runtime.local.submit(()->{runtime.repository.setDraft(key,"Newer text after the preview");return null;}).get(5,TimeUnit.SECONDS);
        android.net.Uri destination=android.net.Uri.parse("content://synthetic-draft/selected.json");
        java.io.ByteArrayOutputStream bytes=new java.io.ByteArrayOutputStream();java.util.concurrent.atomic.AtomicBoolean closed=new java.util.concurrent.atomic.AtomicBoolean();
        java.io.OutputStream output=new java.io.FilterOutputStream(bytes){@Override public void close()throws IOException{super.close();closed.set(true);}};
        Shadows.shadowOf(restored.getContentResolver()).registerOutputStream(destination,output);
        restored.onActivityResult(picker.requestCode,android.app.Activity.RESULT_OK,new Intent().setData(destination));
        await("Selected export was not written",closed::get);ready(restored);
        JSONObject exported=new JSONObject(new String(bytes.toByteArray(),java.nio.charset.StandardCharsets.UTF_8));
        assertEquals("haoduoyu-native-draft-export",exported.getString("format"));assertFalse(exported.getBoolean("complete_backup"));
        JSONObject fields=exported.getJSONObject("draft").getJSONObject("fields");assertEquals(2,fields.length());assertEquals("  Selected body😀\r\n",fields.getString(key));assertEquals("Selected title",fields.getString("edit-title:"+key.substring(5)));
        assertFalse(exported.toString().contains("Other private draft"));assertFalse(exported.has("state"));assertEquals("Newer text after the preview",runtime.repository.draft(key));
        await("Temporary export copy was not cleared",()->!new java.io.File(restored.getCacheDir(),"draft-export-copies/"+token+".json").exists());
    }

    @Test public void draftListIncludesVisibleInputAndTextExportDoesNotConsumeIt() throws Exception {
        NativeWorkbenchActivity activity=launch(null);OfflineRuntime runtime=ready(activity);
        field(activity,"composer",EditText.class).setText("Unsubmitted visible input 😀");
        String slot=field(activity,"slot",String.class);
        org.robolectric.shadows.ShadowActivity.IntentForResult picker=chooseDraftExport(activity,"Unsubmitted visible input",1);
        assertEquals("text/plain",picker.intent.getType());assertTrue(picker.intent.getStringExtra(Intent.EXTRA_TITLE).endsWith(".txt"));
        android.net.Uri destination=android.net.Uri.parse("content://synthetic-draft/selected.txt");
        java.io.ByteArrayOutputStream bytes=new java.io.ByteArrayOutputStream();java.util.concurrent.atomic.AtomicBoolean closed=new java.util.concurrent.atomic.AtomicBoolean();
        Shadows.shadowOf(activity.getContentResolver()).registerOutputStream(destination,new java.io.FilterOutputStream(bytes){@Override public void close()throws IOException{super.close();closed.set(true);}});
        activity.onActivityResult(picker.requestCode,android.app.Activity.RESULT_OK,new Intent().setData(destination));
        await("TXT export was not written",closed::get);drain(runtime);
        String text=new String(bytes.toByteArray(),java.nio.charset.StandardCharsets.UTF_8);assertTrue(text.contains("非完整备份"));assertTrue(text.contains("Unsubmitted visible input 😀"));
        assertEquals("Unsubmitted visible input 😀",runtime.repository.draft(slot));assertEquals(0,runtime.repository.snapshot().getJSONArray("operations").length());
    }

    @Test public void cancellingDraftFileSelectionRetainsDraftAndRemovesOnlyStagedCopy() throws Exception {
        NativeWorkbenchActivity activity=launch(null);OfflineRuntime runtime=ready(activity);field(activity,"composer",EditText.class).setText("Cancel and retain this input");
        String slot=field(activity,"slot",String.class);org.robolectric.shadows.ShadowActivity.IntentForResult picker=chooseDraftExport(activity,"Cancel and retain",0);
        String token=field(activity,"pendingDraftExport",String.class);java.io.File staged=new java.io.File(activity.getCacheDir(),"draft-export-copies/"+token+".json");assertTrue(staged.isFile());
        activity.onActivityResult(picker.requestCode,android.app.Activity.RESULT_CANCELED,null);assertFalse(staged.exists());assertEquals("",field(activity,"pendingDraftExport",String.class));
        assertEquals("Cancel and retain this input",runtime.repository.draft(slot));assertEquals(0,runtime.repository.snapshot().getJSONArray("operations").length());
    }

    @Test public void failedDraftDestinationReportsPartialFileWithoutChangingOriginal() throws Exception {
        NativeWorkbenchActivity activity=launch(null);OfflineRuntime runtime=ready(activity);field(activity,"composer",EditText.class).setText("Keep the complete original after failure");
        String slot=field(activity,"slot",String.class);org.robolectric.shadows.ShadowActivity.IntentForResult picker=chooseDraftExport(activity,"Keep the complete original",0);
        String token=field(activity,"pendingDraftExport",String.class);android.net.Uri destination=android.net.Uri.parse("content://synthetic-draft/failing.json");java.util.concurrent.atomic.AtomicInteger written=new java.util.concurrent.atomic.AtomicInteger();
        Shadows.shadowOf(activity.getContentResolver()).registerOutputStream(destination,new java.io.OutputStream(){@Override public void write(int value)throws IOException{if(written.incrementAndGet()>10)throw new IOException("Synthetic full destination");}});
        activity.onActivityResult(picker.requestCode,android.app.Activity.RESULT_OK,new Intent().setData(destination));
        await("Partial export failure was not reported",()->String.valueOf(org.robolectric.shadows.ShadowToast.getTextOfLatestToast()).contains("目标文件可能不完整"));
        assertTrue(written.get()>10);assertEquals("Keep the complete original after failure",runtime.repository.draft(slot));assertEquals(0,runtime.repository.snapshot().getJSONArray("operations").length());
        await("Failed export temporary copy not cleared",()->!new java.io.File(activity.getCacheDir(),"draft-export-copies/"+token+".json").exists());
    }

    @Test public void draftExportRejectsUnexpectedFileUriAndStaleResults() throws Exception {
        NativeWorkbenchActivity activity=launch(null);OfflineRuntime runtime=ready(activity);field(activity,"composer",EditText.class).setText("Stay private");
        org.robolectric.shadows.ShadowActivity.IntentForResult picker=chooseDraftExport(activity,"Stay private",0);
        java.io.File forbidden=new java.io.File(activity.getCacheDir(),"must-not-write.txt");assertFalse(forbidden.exists());
        activity.onActivityResult(picker.requestCode,android.app.Activity.RESULT_OK,new Intent().setData(android.net.Uri.fromFile(forbidden)));assertFalse(forbidden.exists());
        java.util.concurrent.atomic.AtomicInteger opens=new java.util.concurrent.atomic.AtomicInteger();android.net.Uri stale=android.net.Uri.parse("content://synthetic-draft/stale");
        Shadows.shadowOf(activity.getContentResolver()).registerOutputStreamSupplier(stale,()->{opens.incrementAndGet();return new java.io.ByteArrayOutputStream();});
        activity.onActivityResult(picker.requestCode,android.app.Activity.RESULT_OK,new Intent().setData(stale));assertEquals(0,opens.get());assertEquals(0,runtime.repository.snapshot().getJSONArray("operations").length());
    }

    @Test public void rotationBetweenStagingAndPickerRemovesFrozenCopyAndReportsCancellation() throws Exception {
        NativeWorkbenchActivity activity=launch(null);OfflineRuntime runtime=ready(activity);
        JSONObject draft=new JSONObject().put("id","composer:todo:2026-11-08").put("fields",new JSONObject().put("composer:todo:2026-11-08","Prepared during rotation"));
        java.lang.reflect.Method begin=NativeWorkbenchActivity.class.getDeclaredMethod("beginDraftExport",JSONObject.class,boolean.class);begin.setAccessible(true);begin.invoke(activity,draft,true);
        runtime.local.submit(()->{}).get(5,TimeUnit.SECONDS);
        java.io.File directory=new java.io.File(activity.getCacheDir(),"draft-export-copies");assertEquals(1,directory.list().length);
        Bundle state=new Bundle();destroy(state);assertEquals("",state.getString("draft_export_token"));
        Shadows.shadowOf(Looper.getMainLooper()).idle();
        assertEquals(0,directory.list().length);assertTrue(String.valueOf(org.robolectric.shadows.ShadowToast.getTextOfLatestToast()).contains("导出准备已取消"));
        NativeWorkbenchActivity restored=launch(state);ready(restored);assertNull(Shadows.shadowOf(restored).getNextStartedActivityForResult());
    }

    @Test public void destinationFailureDuringRotationStillHasAnOutcomeAndRetainsTheDraft() throws Exception {
        NativeWorkbenchActivity activity=launch(null);OfflineRuntime runtime=ready(activity);field(activity,"composer",EditText.class).setText("Retain across a rotated file failure");
        String slot=field(activity,"slot",String.class);org.robolectric.shadows.ShadowActivity.IntentForResult picker=chooseDraftExport(activity,"Retain across",0);
        java.util.concurrent.CountDownLatch entered=new java.util.concurrent.CountDownLatch(1),release=new java.util.concurrent.CountDownLatch(1);
        android.net.Uri destination=android.net.Uri.parse("content://synthetic-draft/rotated-failure");
        Shadows.shadowOf(activity.getContentResolver()).registerOutputStream(destination,new java.io.OutputStream(){@Override public void write(int value)throws IOException{entered.countDown();try{if(!release.await(5,TimeUnit.SECONDS))throw new IOException("Test release missing");}catch(InterruptedException failure){Thread.currentThread().interrupt();}throw new IOException("Synthetic rotated destination failure");}});
        activity.onActivityResult(picker.requestCode,android.app.Activity.RESULT_OK,new Intent().setData(destination));assertTrue(entered.await(5,TimeUnit.SECONDS));
        Bundle state=new Bundle();destroy(state);NativeWorkbenchActivity restored=launch(state);ready(restored);release.countDown();
        await("Rotated file failure was not delivered",()->String.valueOf(org.robolectric.shadows.ShadowToast.getTextOfLatestToast()).contains("目标文件可能不完整"));
        assertEquals("Retain across a rotated file failure",runtime.repository.draft(slot));assertTrue(restored.getSharedPreferences("draft-export-results",Context.MODE_PRIVATE).getAll().isEmpty());
    }

    @Test public void unconfirmedExportAfterAProcessRestartIsNotReportedAsSuccess() throws Exception {
        Context app=RuntimeEnvironment.getApplication();app.getSharedPreferences("draft-export-results",Context.MODE_PRIVATE).edit().putString("00000000-0000-4000-8000-000000000777","working").commit();
        NativeWorkbenchActivity activity=launch(null);ready(activity);
        assertTrue(String.valueOf(org.robolectric.shadows.ShadowToast.getTextOfLatestToast()).contains("上次草稿导出结果未确认"));
        assertTrue(app.getSharedPreferences("draft-export-results",Context.MODE_PRIVATE).getAll().isEmpty());
    }

    @Test public void orphanedDraftReceiptRejectsRestoredPicker() throws Exception {
        assertRestoredDraftPickerCannotReplay("working-copy","本机副本导出结果未确认");
    }

    @Test public void terminalDraftReceiptRejectsRestoredPicker() throws Exception {
        assertRestoredDraftPickerCannotReplay("选定草稿副本已导出；本机原稿未改变","选定草稿副本已导出");
    }

    private void assertRestoredDraftPickerCannotReplay(String receipt,String notice) throws Exception {
        NativeWorkbenchActivity activity=launch(null);OfflineRuntime runtime=ready(activity);
        String original="Synthetic draft survives an unknown export";
        field(activity,"composer",EditText.class).setText(original);drain(runtime);
        String slot=field(activity,"slot",String.class);
        org.robolectric.shadows.ShadowActivity.IntentForResult picker=chooseDraftExport(activity,"Synthetic draft survives",0);
        String token=field(activity,"pendingDraftExport",String.class);
        File stage=stagedCopy(activity,token);assertTrue(stage.isFile());
        Bundle saved=new Bundle();destroy(saved);assertEquals(token,saved.getString("draft_export_token"));
        assertTrue(stage.isFile());
        SharedPreferences receipts=RuntimeEnvironment.getApplication().getSharedPreferences("draft-export-results",Context.MODE_PRIVATE);
        assertTrue(receipts.edit().putString(token,receipt).commit());

        NativeWorkbenchActivity restored=launch(saved);ready(restored);
        assertTrue(lastToast().contains(notice));
        byte[] prior="synthetic destination from the lost process".getBytes(StandardCharsets.UTF_8);
        java.io.ByteArrayOutputStream target=new java.io.ByteArrayOutputStream();target.write(prior);
        java.util.concurrent.atomic.AtomicInteger opens=new java.util.concurrent.atomic.AtomicInteger();
        android.net.Uri uri=android.net.Uri.parse("content://synthetic-draft/orphaned.json");
        Shadows.shadowOf(restored.getContentResolver()).registerOutputStreamSupplier(uri,()->{
            opens.incrementAndGet();target.reset();return target;
        });
        restored.onActivityResult(picker.requestCode,android.app.Activity.RESULT_OK,new Intent().setData(uri));
        await("Consumed draft fixture did not finish cleanup",()->!stage.exists());
        assertEquals("A stale picker must not reopen a consumed destination",0,opens.get());
        assertArrayEquals(prior,target.toByteArray());
        assertEquals("",field(restored,"pendingDraftExport",String.class));
        assertEquals(original,runtime.repository.draft(slot));
        assertEquals(0,runtime.repository.snapshot().getJSONArray("operations").length());
    }

    public static class DraftReceiptFailureApplication extends Application {
        int rejectedCommits;
        @Override public SharedPreferences getSharedPreferences(String name,int mode){
            SharedPreferences actual=super.getSharedPreferences(name,mode);
            if(!"draft-export-results".equals(name))return actual;
            return (SharedPreferences)java.lang.reflect.Proxy.newProxyInstance(SharedPreferences.class.getClassLoader(),
                    new Class<?>[]{SharedPreferences.class},(proxy,method,args)->
                    "edit".equals(method.getName())?receiptEditor(actual.edit()):method.invoke(actual,args));
        }
        private SharedPreferences.Editor receiptEditor(SharedPreferences.Editor actual){
            java.util.concurrent.atomic.AtomicBoolean writing=new java.util.concurrent.atomic.AtomicBoolean();
            return (SharedPreferences.Editor)java.lang.reflect.Proxy.newProxyInstance(SharedPreferences.Editor.class.getClassLoader(),
                    new Class<?>[]{SharedPreferences.Editor.class},(proxy,method,args)->{
                if("putString".equals(method.getName())&&"working-copy".equals(args[1]))writing.set(true);
                if("commit".equals(method.getName())&&writing.get()){rejectedCommits++;return false;}
                Object result=method.invoke(actual,args);
                return result==actual?proxy:result;
            });
        }
    }

    @Test @Config(application=DraftReceiptFailureApplication.class)
    public void failedDraftReceiptNeverOpensTarget() throws Exception {
        NativeWorkbenchActivity activity=launch(null);OfflineRuntime runtime=ready(activity);
        String original="Synthetic draft with a refused receipt";
        field(activity,"composer",EditText.class).setText(original);drain(runtime);
        String slot=field(activity,"slot",String.class);
        org.robolectric.shadows.ShadowActivity.IntentForResult picker=chooseDraftExport(activity,"Synthetic draft with",0);
        File stage=stagedCopy(activity,field(activity,"pendingDraftExport",String.class));assertTrue(stage.isFile());
        byte[] prior="existing synthetic draft destination".getBytes(StandardCharsets.UTF_8);
        java.io.ByteArrayOutputStream target=new java.io.ByteArrayOutputStream();target.write(prior);
        java.util.concurrent.atomic.AtomicInteger opens=new java.util.concurrent.atomic.AtomicInteger();
        android.net.Uri uri=android.net.Uri.parse("content://synthetic-draft/receipt-failure.json");
        Shadows.shadowOf(activity.getContentResolver()).registerOutputStreamSupplier(uri,()->{
            opens.incrementAndGet();target.reset();return target;
        });
        activity.onActivityResult(picker.requestCode,android.app.Activity.RESULT_OK,new Intent().setData(uri));
        await("Rejected receipt fixture did not settle",()->!stage.exists()||lastToast().contains("未写入目标"));
        assertEquals(1,((DraftReceiptFailureApplication)RuntimeEnvironment.getApplication()).rejectedCommits);
        assertEquals("Failed durable receipt must stop before opening the destination",0,opens.get());
        assertArrayEquals(prior,target.toByteArray());
        assertEquals(original,runtime.repository.draft(slot));
        assertEquals(0,runtime.repository.snapshot().getJSONArray("operations").length());
    }

    @Test public void selectedRetainedJsonUsesShownHistoryAcrossRepositoryChangesAndPickerRotation() throws Exception {
        NativeWorkbenchActivity activity=launch(null);OfflineRuntime runtime=ready(activity);drain(runtime);
        JSONObject first=retainedConflict("same-history-op","Unselected older history");
        JSONObject selected=retainedConflict("same-history-op","Selected historical text 😀\r\n")
                .put("labels_remote",new JSONObject().put("labels",new JSONArray().put("线上标签")))
                .put("labels_remote_verified",true).put("resolved",true)
                .put("future_extension",new JSONObject().put("exact_counter",9007199254740993L).put("empty","").put("explicit_null",JSONObject.NULL));
        seedRetainedArchive(runtime,new JSONArray().put(first).put(selected));
        AlertDialog detail=openRetainedDetail(activity,1);
        assertTrue(viewText(detail.getWindow().getDecorView()).contains("Selected historical text"));
        assertTrue(viewText(detail.getWindow().getDecorView()).contains("线上标签：线上标签"));
        assertEquals("导出这份",detail.getButton(AlertDialog.BUTTON_NEUTRAL).getText().toString());
        detail.getButton(AlertDialog.BUTTON_NEUTRAL).performClick();
        // Change and reorder the live archive before choosing a format. The visible snapshot wins.
        replaceRetainedArchive(runtime,new JSONArray().put(retainedConflict("same-history-op","New repository history")));
        runtime.local.submit(()->{runtime.repository.setDraft("edit:memo-note:unrelated-export","New private draft after selection");return null;}).get(5,TimeUnit.SECONDS);
        org.robolectric.shadows.ShadowActivity.IntentForResult picker=chooseRetainedFormat(activity,0);
        assertEquals(4002,picker.requestCode);assertEquals(Intent.ACTION_CREATE_DOCUMENT,picker.intent.getAction());
        assertTrue(picker.intent.hasCategory(Intent.CATEGORY_OPENABLE));assertEquals("application/json",picker.intent.getType());
        assertNull(picker.intent.getData());assertNull(picker.intent.getClipData());assertNull(picker.intent.getStringExtra(Intent.EXTRA_TEXT));
        assertEquals(1,picker.intent.getExtras().size());assertTrue(picker.intent.getStringExtra(Intent.EXTRA_TITLE).contains("单份保留副本"));
        String token=field(activity,"pendingDraftExport",String.class);Bundle saved=new Bundle();destroy(saved);
        assertEquals(token,saved.getString("draft_export_token"));assertFalse(saved.toString().contains("Selected historical text"));
        assertFalse(saved.containsKey("conflict"));assertFalse(saved.containsKey("archive"));
        NativeWorkbenchActivity restored=launch(saved);ready(restored);drain(runtime);JSONObject before=runtime.repository.snapshot();
        String json=finishRetainedExport(restored,picker,"selected.json");JSONObject exported=new JSONObject(json);
        assertEquals("haoduoyu-native-retained-copy-export",exported.getString("format"));assertEquals(1,exported.getInt("source_index"));
        assertFalse(exported.getBoolean("complete_backup"));assertTrue(exported.getBoolean("readonly_copy"));
        assertTrue(exported.getString("selection_id").startsWith("conflict:1:"));assertFalse(exported.has("state"));
        assertJsonEquals(selected,exported.getJSONObject("conflict"));assertTrue(json.contains("9007199254740993"));
        assertFalse(json.contains("Unselected older history"));assertFalse(json.contains("New repository history"));
        assertFalse(json.contains("New private draft after selection"));assertRetainedExcludesUnrelated(json);
        assertRetainedStateUnchanged(runtime,before);
        await("Retained export staging not cleared",()->!stagedCopy(restored,token).exists());
        await("Retained export outcome not shown",()->String.valueOf(org.robolectric.shadows.ShadowToast.getTextOfLatestToast()).contains("选定保留副本已导出"));
        assertFalse(String.valueOf(org.robolectric.shadows.ShadowToast.getTextOfLatestToast()).contains("草稿"));
    }

    @Test public void retainedTextIncludesCompleteFutureTargetHistoryWithoutChangingSQLiteOrQueue() throws Exception {
        NativeWorkbenchActivity activity=launch(null);OfflineRuntime runtime=ready(activity);drain(runtime);
        JSONObject selected=retainedFutureConflict();seedRetainedArchive(runtime,new JSONArray().put(selected).put(retainedConflict("other","Other retained text")));
        // Capture after opening the menu, whose existing UI-position save is unrelated to export.
        AlertDialog detail=openRetainedDetail(activity,0);drain(runtime);JSONObject before=runtime.repository.snapshot();int requests=attemptedMethods.size();
        assertTrue(viewText(detail.getWindow().getDecorView()).contains("排期目标本机副本"));
        detail.getButton(AlertDialog.BUTTON_NEUTRAL).performClick();org.robolectric.shadows.ShadowActivity.IntentForResult picker=chooseRetainedFormat(activity,1);
        assertEquals("text/plain",picker.intent.getType());assertTrue(picker.intent.getStringExtra(Intent.EXTRA_TITLE).endsWith(".txt"));
        String text=finishRetainedExport(activity,picker,"future.txt");assertTrue(text.contains("非完整备份"));assertTrue(text.contains("不能回导、重放"));
        assertTrue(text.contains("第 1 份"));assertTrue(text.contains("合成标签🐟"));assertTrue(text.contains("Target history"));
        String start="【完整 JSON 元数据开始】\n",end="【完整 JSON 元数据结束】";
        JSONObject exported=new JSONObject(text.substring(text.indexOf(start)+start.length(),text.indexOf(end)));
        assertJsonEquals(selected,exported.getJSONObject("conflict"));assertFalse(text.contains("Other retained text"));assertRetainedExcludesUnrelated(text);
        drain(runtime);assertJsonEquals(before,runtime.repository.snapshot());assertRetainedStateUnchanged(runtime,before);assertEquals(requests,attemptedMethods.size());
    }

    @Test public void cancellingRetainedPickerRemovesOnlyFrozenFileAndKeepsAllHistory() throws Exception {
        NativeWorkbenchActivity activity=launch(null);OfflineRuntime runtime=ready(activity);drain(runtime);
        seedRetainedArchive(runtime,new JSONArray().put(retainedConflict("cancel","Cancel retained history")));
        org.robolectric.shadows.ShadowActivity.IntentForResult picker=chooseRetainedExport(activity,0,0);JSONObject before=runtime.repository.snapshot();
        String token=field(activity,"pendingDraftExport",String.class);assertTrue(stagedCopy(activity,token).isFile());
        activity.onActivityResult(picker.requestCode,android.app.Activity.RESULT_CANCELED,null);
        assertEquals("",field(activity,"pendingDraftExport",String.class));assertFalse(stagedCopy(activity,token).exists());
        drain(runtime);assertRetainedStateUnchanged(runtime,before);assertNull(Shadows.shadowOf(activity).getNextStartedActivityForResult());
    }

    @Test public void retainedExportRejectsFileUrisStaleCallbacksAndMissingFrozenFilesWithoutWriting() throws Exception {
        NativeWorkbenchActivity activity=launch(null);OfflineRuntime runtime=ready(activity);drain(runtime);
        seedRetainedArchive(runtime,new JSONArray().put(retainedConflict("uri","Retain on invalid destination")));
        org.robolectric.shadows.ShadowActivity.IntentForResult picker=chooseRetainedExport(activity,0,0);JSONObject before=runtime.repository.snapshot();
        String token=field(activity,"pendingDraftExport",String.class);java.io.File forbidden=new java.io.File(activity.getCacheDir(),"retained-must-not-write.txt");
        activity.onActivityResult(picker.requestCode,android.app.Activity.RESULT_OK,new Intent().setData(android.net.Uri.fromFile(forbidden)));
        assertFalse(forbidden.exists());assertFalse(stagedCopy(activity,token).exists());
        java.util.concurrent.atomic.AtomicInteger opens=new java.util.concurrent.atomic.AtomicInteger();android.net.Uri stale=android.net.Uri.parse("content://synthetic-retained/stale");
        Shadows.shadowOf(activity.getContentResolver()).registerOutputStreamSupplier(stale,()->{opens.incrementAndGet();return new java.io.ByteArrayOutputStream();});
        activity.onActivityResult(picker.requestCode,android.app.Activity.RESULT_OK,new Intent().setData(stale));assertEquals(0,opens.get());
        picker=chooseRetainedExport(activity,0,0);token=field(activity,"pendingDraftExport",String.class);
        xyz.haoduoyu.personal.offline.DraftExportFile.discard(new java.io.File(activity.getCacheDir(),"draft-export-copies"),token);
        activity.onActivityResult(picker.requestCode,android.app.Activity.RESULT_OK,new Intent().setData(stale));
        await("Missing retained staging outcome not shown",()->String.valueOf(org.robolectric.shadows.ShadowToast.getTextOfLatestToast()).contains("目标文件可能不完整"));
        assertEquals(0,opens.get());assertRetainedStateUnchanged(runtime,before);assertNull(Shadows.shadowOf(activity).getNextStartedActivityForResult());
    }

    @Test public void retainedDestinationPartialFailureIsReportedOnceAfterActivityDestruction() throws Exception {
        NativeWorkbenchActivity activity=launch(null);OfflineRuntime runtime=ready(activity);drain(runtime);
        seedRetainedArchive(runtime,new JSONArray().put(retainedConflict("partial","Never consume retained original")));
        persistRetainedInputBaseline(activity,runtime);
        org.robolectric.shadows.ShadowActivity.IntentForResult picker=chooseRetainedExport(activity,0,0);JSONObject before=runtime.repository.snapshot();
        String token=field(activity,"pendingDraftExport",String.class);java.util.concurrent.atomic.AtomicInteger written=new java.util.concurrent.atomic.AtomicInteger();
        java.util.concurrent.CountDownLatch entered=new java.util.concurrent.CountDownLatch(1),release=new java.util.concurrent.CountDownLatch(1);
        android.net.Uri destination=android.net.Uri.parse("content://synthetic-retained/partial");
        Shadows.shadowOf(activity.getContentResolver()).registerOutputStream(destination,new java.io.OutputStream(){@Override public void write(int value)throws IOException{
            if(written.incrementAndGet()<=10)return;entered.countDown();try{if(!release.await(5,TimeUnit.SECONDS))throw new IOException("Test release missing");}catch(InterruptedException failure){Thread.currentThread().interrupt();}throw new IOException("SYNTHETIC_PRIVATE_FAILURE_VALUE");
        }});
        activity.onActivityResult(picker.requestCode,android.app.Activity.RESULT_OK,new Intent().setData(destination));assertTrue(entered.await(5,TimeUnit.SECONDS));
        Bundle state=new Bundle();destroy(state);release.countDown();
        await("Destroyed export outcome missing",()->String.valueOf(org.robolectric.shadows.ShadowToast.getTextOfLatestToast()).contains("目标文件可能不完整"));
        assertTrue(written.get()>10);assertFalse(String.valueOf(org.robolectric.shadows.ShadowToast.getTextOfLatestToast()).contains("SYNTHETIC_PRIVATE_FAILURE_VALUE"));
        assertFalse(String.valueOf(org.robolectric.shadows.ShadowToast.getTextOfLatestToast()).contains("草稿"));
        await("Failed retained copy not cleared",()->!stagedCopy(activity,token).exists());
        int notices=org.robolectric.shadows.ShadowToast.shownToastCount();NativeWorkbenchActivity restored=launch(state);ready(restored);drain(runtime);
        assertEquals(notices,org.robolectric.shadows.ShadowToast.shownToastCount());assertTrue(restored.getSharedPreferences("draft-export-results",Context.MODE_PRIVATE).getAll().isEmpty());
        assertRetainedStateUnchanged(runtime,before);assertNull(Shadows.shadowOf(restored).getNextStartedActivityForResult());
    }

    @Test public void retainedCredentialsAreRejectedWithoutPickerOrLeakingValuesAndUnselectedBadCopyIsIgnored() throws Exception {
        NativeWorkbenchActivity activity=launch(null);OfflineRuntime runtime=ready(activity);drain(runtime);
        JSONObject bad=retainedConflict("bad-credentials","Malformed credentials retained locally");
        bad.getJSONObject("operation").getJSONObject("wire").getJSONObject("headers").put("Authorization","SYNTHETIC_CREDENTIAL_SENTINEL");
        seedRetainedArchive(runtime,new JSONArray().put(bad).put(retainedConflict("safe-selection","Safe selected history")));
        AlertDialog detail=openRetainedDetail(activity,0);drain(runtime);JSONObject before=runtime.repository.snapshot();detail.getButton(AlertDialog.BUTTON_NEUTRAL).performClick();
        selectRetainedFormat(0);
        await("Malformed copy refusal missing",()->!field(activity,"preparingDraftExport",Boolean.class));
        assertEquals("",field(activity,"pendingDraftExport",String.class));assertNull(Shadows.shadowOf(activity).getNextStartedActivityForResult());
        String message=String.valueOf(org.robolectric.shadows.ShadowToast.getTextOfLatestToast());assertTrue(message.contains("原保留副本仍保留"));assertFalse(message.contains("SYNTHETIC_CREDENTIAL_SENTINEL"));
        java.io.File directory=new java.io.File(activity.getCacheDir(),"draft-export-copies");assertTrue(!directory.exists()||directory.list().length==0);assertRetainedStateUnchanged(runtime,before);
        String exported=finishRetainedExport(activity,chooseRetainedExport(activity,1,0),"safe.json");assertTrue(exported.contains("Safe selected history"));
        assertFalse(exported.contains("SYNTHETIC_CREDENTIAL_SENTINEL"));assertFalse(exported.contains("Malformed credentials"));assertRetainedStateUnchanged(runtime,before);
    }

    @Test public void retainedPreparationUsesLocalWorkerAndSerializesWithDraftSelection() throws Exception {
        NativeWorkbenchActivity activity=launch(null);OfflineRuntime runtime=ready(activity);drain(runtime);
        JSONObject chosen=retainedConflict("worker","Frozen on local worker");java.util.concurrent.atomic.AtomicBoolean offMain=new java.util.concurrent.atomic.AtomicBoolean();
        JSONArray archive=new JSONArray(){@Override public Object opt(int index){assertNotEquals(Looper.getMainLooper().getThread(),Thread.currentThread());offMain.set(true);return super.opt(index);}};
        archive.put(chosen);java.util.concurrent.CountDownLatch blocked=new java.util.concurrent.CountDownLatch(1),release=new java.util.concurrent.CountDownLatch(1);
        runtime.local.execute(()->{blocked.countDown();try{release.await(5,TimeUnit.SECONDS);}catch(InterruptedException failure){Thread.currentThread().interrupt();}});assertTrue(blocked.await(5,TimeUnit.SECONDS));
        try{
            beginRetainedExport(activity,archive,0,true);assertTrue(field(activity,"preparingDraftExport",Boolean.class));assertFalse(offMain.get());
            JSONObject draft=new JSONObject().put("id","composer:todo:2026-11-08").put("fields",new JSONObject().put("composer:todo:2026-11-08","Unselected draft"));
            java.lang.reflect.Method begin=NativeWorkbenchActivity.class.getDeclaredMethod("beginDraftExport",JSONObject.class,boolean.class);begin.setAccessible(true);begin.invoke(activity,draft,true);
            assertNull(Shadows.shadowOf(activity).peekNextStartedActivityForResult());
        }finally{release.countDown();}
        await("Background retained picker missing",()->Shadows.shadowOf(activity).peekNextStartedActivityForResult()!=null);assertTrue(offMain.get());
        org.robolectric.shadows.ShadowActivity.IntentForResult picker=Shadows.shadowOf(activity).getNextStartedActivityForResult();String token=field(activity,"pendingDraftExport",String.class);
        beginRetainedExport(activity,new JSONArray().put(retainedConflict("second","Not selected")),0,true);
        assertEquals(token,field(activity,"pendingDraftExport",String.class));assertNull(Shadows.shadowOf(activity).getNextStartedActivityForResult());
        activity.onActivityResult(picker.requestCode,android.app.Activity.RESULT_CANCELED,null);assertFalse(stagedCopy(activity,token).exists());
    }

    @Test public void retainedRotationBeforePickerCancelsPreparationWithoutLosingOriginal() throws Exception {
        NativeWorkbenchActivity activity=launch(null);OfflineRuntime runtime=ready(activity);drain(runtime);
        seedRetainedArchive(runtime,new JSONArray().put(retainedConflict("prepare-rotation","Retained through preparing rotation")));
        persistRetainedInputBaseline(activity,runtime);
        JSONObject before=runtime.repository.snapshot();beginRetainedExport(activity,before.getJSONArray("conflicts"),0,true);
        runtime.local.submit(()->{}).get(5,TimeUnit.SECONDS);java.io.File directory=new java.io.File(activity.getCacheDir(),"draft-export-copies");assertEquals(1,directory.list().length);
        Bundle state=new Bundle();destroy(state);assertEquals("",state.getString("draft_export_token"));Shadows.shadowOf(Looper.getMainLooper()).idle();
        assertEquals(0,directory.list().length);assertTrue(String.valueOf(org.robolectric.shadows.ShadowToast.getTextOfLatestToast()).contains("保留副本导出准备已取消"));
        NativeWorkbenchActivity restored=launch(state);ready(restored);drain(runtime);assertRetainedStateUnchanged(runtime,before);assertNull(Shadows.shadowOf(restored).getNextStartedActivityForResult());
    }

    @Test public void retainedPauseDuringPreparationCancelsWithoutPickerAndRequiresManualReselection() throws Exception {
        NativeWorkbenchActivity activity=launch(null);OfflineRuntime runtime=ready(activity);drain(runtime);
        seedRetainedArchive(runtime,new JSONArray().put(retainedConflict("prepare-pause","Retained while activity is paused")));
        persistRetainedInputBaseline(activity,runtime);JSONObject before=runtime.repository.snapshot();
        // Include both remaining in the background and resuming before the queued preparation callback.
        for(boolean resumeBeforeCallback:new boolean[]{false,true}){
            beginRetainedExport(activity,before.getJSONArray("conflicts"),0,true);
            runtime.local.submit(()->{}).get(5,TimeUnit.SECONDS);
            java.io.File directory=new java.io.File(activity.getCacheDir(),"draft-export-copies");assertEquals(1,directory.list().length);
            controller.pause();assertTrue(field(activity,"alive",Boolean.class));assertFalse(field(activity,"resumed",Boolean.class));
            if(resumeBeforeCallback)controller.resume();
            drain(runtime);
            assertEquals(0,directory.list().length);assertEquals("",field(activity,"pendingDraftExport",String.class));assertFalse(field(activity,"preparingDraftExport",Boolean.class));
            assertNull(Shadows.shadowOf(activity).getNextStartedActivityForResult());
            assertTrue(String.valueOf(org.robolectric.shadows.ShadowToast.getTextOfLatestToast()).contains("保留副本导出准备已取消"));
            assertRetainedStateUnchanged(runtime,before);
            if(!resumeBeforeCallback)controller.resume();
            drain(runtime);assertTrue(field(activity,"resumed",Boolean.class));assertNull(Shadows.shadowOf(activity).getNextStartedActivityForResult());
            assertRetainedStateUnchanged(runtime,before);
        }
        // Only a new explicit selection after returning to the activity may open SAF.
        org.robolectric.shadows.ShadowActivity.IntentForResult picker=chooseRetainedExport(activity,0,0);
        assertEquals(Intent.ACTION_CREATE_DOCUMENT,picker.intent.getAction());
        activity.onActivityResult(picker.requestCode,android.app.Activity.RESULT_CANCELED,null);drain(runtime);assertRetainedStateUnchanged(runtime,before);
    }

    @Test public void retainedFinishBeforePauseCancelsPreparedPickerWithoutChangingRepository() throws Exception {
        NativeWorkbenchActivity activity=launch(null);OfflineRuntime runtime=ready(activity);drain(runtime);
        seedRetainedArchive(runtime,new JSONArray().put(retainedConflict("prepare-finish","Retain after finish request")));
        persistRetainedInputBaseline(activity,runtime);JSONObject before=runtime.repository.snapshot();
        beginRetainedExport(activity,before.getJSONArray("conflicts"),0,true);runtime.local.submit(()->{}).get(5,TimeUnit.SECONDS);
        java.io.File directory=new java.io.File(activity.getCacheDir(),"draft-export-copies");assertEquals(1,directory.list().length);
        activity.finish();assertTrue(activity.isFinishing());assertTrue(field(activity,"alive",Boolean.class));assertTrue(field(activity,"resumed",Boolean.class));
        drain(runtime);assertEquals(0,directory.list().length);assertEquals("",field(activity,"pendingDraftExport",String.class));
        assertFalse(field(activity,"preparingDraftExport",Boolean.class));assertNull(Shadows.shadowOf(activity).getNextStartedActivityForResult());
        assertTrue(String.valueOf(org.robolectric.shadows.ShadowToast.getTextOfLatestToast()).contains("保留副本导出准备已取消"));assertRetainedStateUnchanged(runtime,before);
    }

    @Test public void retainedProcessUnknownOutcomeNeverClaimsSuccessOrRepeats() throws Exception {
        Context app=RuntimeEnvironment.getApplication();app.getSharedPreferences("draft-export-results",Context.MODE_PRIVATE).edit().putString("00000000-0000-4000-8000-000000000778","working-copy").commit();
        NativeWorkbenchActivity activity=launch(null);ready(activity);
        String message=String.valueOf(org.robolectric.shadows.ShadowToast.getTextOfLatestToast());assertTrue(message.contains("本机副本导出结果未确认"));assertFalse(message.contains("草稿"));assertFalse(message.contains("已导出"));
        assertTrue(app.getSharedPreferences("draft-export-results",Context.MODE_PRIVATE).getAll().isEmpty());int notices=org.robolectric.shadows.ShadowToast.shownToastCount();
        Bundle state=new Bundle();destroy(state);NativeWorkbenchActivity restored=launch(state);ready(restored);assertEquals(notices,org.robolectric.shadows.ShadowToast.shownToastCount());
    }

    private static JSONObject retainedConflict(String op,String body)throws Exception{
        String key="note-entry:synthetic-retained";
        JSONObject local=new JSONObject().put("entity_id",key).put("source","note_entry").put("text",body).put("title","").put("labels",new JSONArray().put("合成标签🐟")).put("version",9007199254740993L).put("deleted_at",JSONObject.NULL);
        JSONObject operation=new JSONObject().put("op_id",op).put("entity_id",key).put("action","update").put("status","frozen")
                .put("payload",new JSONObject(local.toString())).put("wire",new JSONObject().put("method","PUT").put("path","/synthetic/never-requested")
                        .put("headers",new JSONObject().put("X-Note-Labels-Version","3")).put("body",new JSONObject().put("text",body)).put("account_id","synthetic-archive-account").put("scope_id","synthetic-archive-scope"));
        return new JSONObject().put("entity_id",key).put("op_id",op).put("created_at","2026-11-08T10:11:12Z").put("reason","Synthetic retained history")
                .put("resolved",false).put("baseline",JSONObject.NULL).put("local",local).put("remote",JSONObject.NULL).put("operation",operation);
    }

    private static JSONObject retainedFutureConflict()throws Exception{
        JSONObject copy=retainedConflict("future-history","Future source original");String key=copy.getString("entity_id"),target="todo:synthetic-target-history";
        copy.getJSONObject("local").put("source","unscheduled_todo");copy.getJSONObject("operation").put("action","assign_date");
        copy.getJSONObject("operation").getJSONObject("payload").put("source","unscheduled_todo").put("target_key",target).put("date","2026-11-19");
        JSONObject targetRow=new JSONObject().put("entity_id",target).put("source","todo").put("text","Target history 😀").put("date","2026-11-19").put("deleted_at",JSONObject.NULL);
        JSONObject sourceOp=new JSONObject().put("op_id","source-retained-op").put("entity_id",key).put("action","update").put("status","queued").put("payload",new JSONObject(copy.getJSONObject("local").toString())).put("wire",JSONObject.NULL);
        JSONObject targetOp=new JSONObject().put("op_id","target-retained-op").put("entity_id",target).put("action","complete").put("status","queued").put("payload",new JSONObject(targetRow.toString()).put("completed",true)).put("wire",JSONObject.NULL);
        return copy.put("retained_operations",new JSONArray().put(sourceOp)).put("transition_target_local",targetRow).put("transition_remote_target",JSONObject.NULL).put("transition_target_operations",new JSONArray().put(targetOp));
    }

    /** Establish the ordinary onPause draft save before measuring export-only changes. */
    private static void persistRetainedInputBaseline(NativeWorkbenchActivity activity,OfflineRuntime runtime)throws Exception{
        java.lang.reflect.Method persist=NativeWorkbenchActivity.class.getDeclaredMethod("persistPosition");persist.setAccessible(true);persist.invoke(activity);drain(runtime);
        assertEquals(field(activity,"composer",EditText.class).getText().toString(),runtime.repository.snapshot().getJSONObject("drafts").getString(field(activity,"slot",String.class)));
    }

    private static void seedRetainedArchive(OfflineRuntime runtime,JSONArray archive)throws Exception{
        runtime.local.submit(()->{
            runtime.repository.discoverPublicTarget(ApiClient.ORIGIN,"UNRELATED_AUTH_SCOPE_SENTINEL");
            runtime.repository.create("todo","",beijingToday(),new JSONObject().put("text","UNRELATED_ENTITY_AND_QUEUE_SENTINEL"));
            runtime.repository.setDraft("edit:memo-note:unrelated-export","UNRELATED_DRAFT_SENTINEL");return null;
        }).get(5,TimeUnit.SECONDS);replaceRetainedArchive(runtime,archive);drain(runtime);
    }

    /** Install synthetic archive history durably and reload it through the production SQLite reader. */
    private static void replaceRetainedArchive(OfflineRuntime runtime,JSONArray archive)throws Exception{
        runtime.local.submit(()->{
            synchronized(runtime.repository){
                JSONObject candidate=runtime.repository.snapshot();candidate.put("conflicts",new JSONArray(archive.toString()));
                SqliteStateStore store=field(runtime.repository,"store",SqliteStateStore.class);store.write(candidate);
                Field state=LocalRepository.class.getDeclaredField("state");state.setAccessible(true);state.set(runtime.repository,new LocalRepository(store).snapshot());
            }return null;
        }).get(5,TimeUnit.SECONDS);
    }

    private static AlertDialog openRetainedDetail(NativeWorkbenchActivity activity,int index){
        button(activity,"设置").performClick();assertTrue(clickSettingsAction(activity,2));
        AlertDialog archive=ShadowAlertDialog.getLatestAlertDialog();assertTrue(viewText(archive.getWindow().getDecorView()).contains("保留副本"));
        assertTrue(archive.getListView().getAdapter().getItem(index).toString().startsWith("第 "+(index+1)+" 份"));
        archive.getListView().performItemClick(null,index,index);return ShadowAlertDialog.getLatestAlertDialog();
    }

    private static void selectRetainedFormat(int format){
        // AlertDialog buttons dispatch their listeners through the main Handler.
        Shadows.shadowOf(Looper.getMainLooper()).idle();
        AlertDialog formats=ShadowAlertDialog.getLatestAlertDialog();
        assertNotNull("Retained export format dialog not shown",formats.getListView());
        assertEquals(2,formats.getListView().getAdapter().getCount());
        assertEquals("JSON · 完整单份原值与保留历史",formats.getListView().getAdapter().getItem(0).toString());
        formats.getListView().performItemClick(null,format,format);
    }

    private static org.robolectric.shadows.ShadowActivity.IntentForResult chooseRetainedFormat(NativeWorkbenchActivity activity,int format)throws Exception{
        selectRetainedFormat(format);
        await("Retained file picker not launched",()->Shadows.shadowOf(activity).peekNextStartedActivityForResult()!=null);
        return Shadows.shadowOf(activity).getNextStartedActivityForResult();
    }

    private static org.robolectric.shadows.ShadowActivity.IntentForResult chooseRetainedExport(NativeWorkbenchActivity activity,int index,int format)throws Exception{
        openRetainedDetail(activity,index).getButton(AlertDialog.BUTTON_NEUTRAL).performClick();return chooseRetainedFormat(activity,format);
    }

    private static void beginRetainedExport(NativeWorkbenchActivity activity,JSONArray archive,int index,boolean json)throws Exception{
        java.lang.reflect.Method begin=NativeWorkbenchActivity.class.getDeclaredMethod("beginRetainedCopyExport",JSONArray.class,int.class,boolean.class);begin.setAccessible(true);begin.invoke(activity,archive,index,json);
    }

    private static String finishRetainedExport(NativeWorkbenchActivity activity,org.robolectric.shadows.ShadowActivity.IntentForResult picker,String name)throws Exception{
        android.net.Uri destination=android.net.Uri.parse("content://synthetic-retained/"+name);java.io.ByteArrayOutputStream bytes=new java.io.ByteArrayOutputStream();java.util.concurrent.atomic.AtomicBoolean closed=new java.util.concurrent.atomic.AtomicBoolean();
        Shadows.shadowOf(activity.getContentResolver()).registerOutputStream(destination,new java.io.FilterOutputStream(bytes){@Override public void close()throws IOException{super.close();closed.set(true);}});
        activity.onActivityResult(picker.requestCode,android.app.Activity.RESULT_OK,new Intent().setData(destination));await("Retained file not written",closed::get);
        return new String(bytes.toByteArray(),java.nio.charset.StandardCharsets.UTF_8);
    }

    private static java.io.File stagedCopy(NativeWorkbenchActivity activity,String token){return new java.io.File(activity.getCacheDir(),"draft-export-copies/"+token+".json");}
    private static void assertJsonEquals(Object expected,Object actual){assertEquals(xyz.haoduoyu.personal.offline.JsonUtil.canonical(expected),xyz.haoduoyu.personal.offline.JsonUtil.canonical(actual));}
    private static void assertRetainedExcludesUnrelated(String output){for(String sentinel:new String[]{"UNRELATED_DRAFT_SENTINEL","UNRELATED_ENTITY_AND_QUEUE_SENTINEL","UNRELATED_AUTH_SCOPE_SENTINEL"})assertFalse(sentinel,output.contains(sentinel));}
    private static void assertRetainedStateUnchanged(OfflineRuntime runtime,JSONObject before)throws Exception{
        JSONObject after=runtime.repository.snapshot();for(String section:new String[]{"conflicts","operations","entities","drafts","workspace"})assertJsonEquals(before.get(section),after.get(section));
        JSONObject persisted=runtime.local.submit(()->field(runtime.repository,"store",SqliteStateStore.class).read()).get(5,TimeUnit.SECONDS);
        for(String section:new String[]{"conflicts","operations","entities","drafts","workspace"})assertJsonEquals(before.get(section),persisted.get(section));
    }

    private static org.robolectric.shadows.ShadowActivity.IntentForResult chooseDraftExport(NativeWorkbenchActivity activity,String preview,int format)throws Exception{
        button(activity,"设置").performClick();assertTrue(clickSettingsAction(activity,5));
        AlertDialog drafts=ShadowAlertDialog.getLatestAlertDialog();ListView list=drafts.getListView();int selected=-1;for(int i=0;i<recordAdapter(list).getCount();i++)if(recordAdapter(list).getItem(i).toString().contains(preview)){selected=i;break;}assertTrue("Expected draft not listed: "+preview,selected>=0);
        list.performItemClick(null,selected,selected);AlertDialog detail=ShadowAlertDialog.getLatestAlertDialog();assertTrue(viewText(detail.getWindow().getDecorView()).contains("非完整备份"));detail.getButton(AlertDialog.BUTTON_NEUTRAL).performClick();Shadows.shadowOf(Looper.getMainLooper()).idle();
        ShadowAlertDialog.getLatestAlertDialog().getListView().performItemClick(null,format,format);
        await("System file picker not launched",()->Shadows.shadowOf(activity).peekNextStartedActivityForResult()!=null);
        return Shadows.shadowOf(activity).getNextStartedActivityForResult();
    }

    @Test public void pausingUploadFromTheNativeDialogRetainsThePendingRecordAndQueue() throws Exception {
        NativeWorkbenchActivity activity = launch(null);
        OfflineRuntime runtime = ready(activity);
        runtime.local.submit(() -> {
            runtime.repository.discoverPublicTarget(ApiClient.ORIGIN, "native-ui-synthetic-scope");
            runtime.repository.consentPublicUpload(ApiClient.ORIGIN, "native-ui-synthetic-scope");
            runtime.repository.create("todo", "", java.time.LocalDate.now(java.time.ZoneId.of("Asia/Shanghai")).toString(),
                    new JSONObject().put("text", "Keep this local record when upload is paused"));
            return null;
        }).get(5, TimeUnit.SECONDS);
        String originalQueue = runtime.repository.snapshot().getJSONArray("operations").toString();
        assertTrue(runtime.repository.workspace().getBoolean("upload_consented"));
        button(activity, "设置").performClick();
        clickSettingsAction(activity,1);
        AlertDialog workspace = ShadowAlertDialog.getLatestAlertDialog();
        Button pause = workspace.getButton(AlertDialog.BUTTON_NEUTRAL);
        assertNotNull(pause);
        assertEquals("暂停上传", pause.getText().toString());
        assertTrue(pause.performClick());
        await("Upload consent was not paused", () -> !runtime.repository.workspace().optBoolean("upload_consented"));
        drain(runtime);
        assertFalse(runtime.repository.workspace().getBoolean("upload_consented"));
        assertTrue(runtime.repository.workspace().has("paused_at"));
        assertEquals(originalQueue, runtime.repository.snapshot().getJSONArray("operations").toString());
        assertEquals("Keep this local record when upload is paused",
                sourceRows(runtime.repository.snapshot(), "todo").get(0).getString("text"));
        await("Paused state is not visible", () -> field(activity, "status", android.widget.TextView.class)
                .getContentDescription().toString().contains("上传已暂停"));
    }

    @Test public void futureDraftStaysSeparateAndCreatesAnUndatedRecordAfterRecreation() throws Exception {
        NativeWorkbenchActivity activity=launch(null);OfflineRuntime runtime=ready(activity);
        field(activity,"composer",EditText.class).setText("Daily draft must remain here");
        openFuture(activity);
        field(activity,"composer",EditText.class).setText("Unscheduled draft survives recreation");
        Bundle state=new Bundle();destroy(state);NativeWorkbenchActivity restored=launch(state);ready(restored);
        assertEquals("future",field(restored,"todoPanel",String.class));
        assertEquals("Unscheduled draft survives recreation",field(restored,"composer",EditText.class).getText().toString());
        openDaily(restored);
        assertEquals("Daily draft must remain here",field(restored,"composer",EditText.class).getText().toString());
        openFuture(restored);saveButton(restored).performClick();
        await("Future record not committed",()->sourceRows(runtime.repository.snapshot(),"unscheduled_todo").size()==1&&field(restored,"save",Button.class).isEnabled());
        JSONObject future=sourceRows(runtime.repository.snapshot(),"unscheduled_todo").get(0);
        assertTrue(future.isNull("date"));assertTrue(future.getString("entity_id").startsWith("unscheduled_todo:"));
        assertEquals("Unscheduled draft survives recreation",future.getString("text"));
        assertEquals("",field(restored,"composer",EditText.class).getText().toString());
    }

    @Test public void futureCanBeScheduledAndKeepsItsPendingSourceVisible() throws Exception {
        NativeWorkbenchActivity activity=launch(null);OfflineRuntime runtime=ready(activity);
        openFuture(activity);field(activity,"composer",EditText.class).setText("Schedule safely without duplicating IDs");saveButton(activity).performClick();
        WorkbenchList list=field(activity,"list",WorkbenchList.class);await("Future not shown",()->recordAdapter(list).getCount()==1&&field(activity,"save",Button.class).isEnabled());
        JSONObject future=sourceRows(runtime.repository.snapshot(),"unscheduled_todo").get(0);String futureKey=future.getString("entity_id");
        recordAdapter(list).getView(0,null,list).performLongClick();AlertDialog actions=ShadowAlertDialog.getLatestAlertDialog();actions.getListView().performItemClick(null,0,0);
        DatePickerDialog picker=(DatePickerDialog)ShadowAlertDialog.getLatestAlertDialog();java.time.LocalDate chosen=java.time.LocalDate.now(java.time.ZoneId.of("Asia/Shanghai")).plusDays(3);
        picker.getDatePicker().updateDate(chosen.getYear(),chosen.getMonthValue()-1,chosen.getDayOfMonth());picker.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
        await("Local move not committed",()->runtime.repository.snapshot().getJSONObject("entities").getJSONObject(futureKey).optJSONObject("pending_transition")!=null);
        JSONObject state=runtime.repository.snapshot(),source=state.getJSONObject("entities").getJSONObject(futureKey),transition=source.getJSONObject("pending_transition");
        JSONObject target=state.getJSONObject("entities").getJSONObject(transition.getString("target_key"));
        assertEquals("todo:"+future.getString("source_id"),transition.getString("target_key"));
        assertEquals(chosen.toString(),target.getJSONObject("local").getString("date"));assertEquals(futureKey,target.getString("transition_source"));
        await("Pending move must remain inspectable",()->recordAdapter(list).getCount()==1&&viewText(recordAdapter(list).getView(0,null,list)).contains("排期待同步"));
        assertTrue(deleted(source.getJSONObject("local")));assertTrue(field(activity,"count",android.widget.TextView.class).getText().toString().contains("排期待确认"));
        recordAdapter(list).getView(0,null,list).performLongClick();AlertDialog pending=ShadowAlertDialog.getLatestAlertDialog();
        pending.getListView().performItemClick(null,0,0);
        await("Dated target not visible",()->"daily".equals(field(activity,"todoPanel",String.class))&&chosen.toString().equals(field(activity,"date",String.class))&&recordAdapter(list).getCount()==1);
    }

    @Test public void completingFutureCreatesTodayCompletedTargetWithoutClaimingServerSuccess() throws Exception {
        NativeWorkbenchActivity activity=launch(null);OfflineRuntime runtime=ready(activity);
        openFuture(activity);field(activity,"composer",EditText.class).setText("Finish this and record it today");saveButton(activity).performClick();
        WorkbenchList list=field(activity,"list",WorkbenchList.class);await("Future not shown",()->recordAdapter(list).getCount()==1&&field(activity,"save",Button.class).isEnabled());
        Button completion=findAction(recordAdapter(list).getView(0,null,list),"完成并移入今天");assertNotNull(completion);completion.performClick();
        await("Today target not committed",()->sourceRows(runtime.repository.snapshot(),"todo").size()==1);
        JSONObject target=sourceRows(runtime.repository.snapshot(),"todo").get(0);
        assertEquals(java.time.LocalDate.now(java.time.ZoneId.of("Asia/Shanghai")).toString(),target.getString("date"));assertTrue(target.getBoolean("completed"));
        await("Pending state not shown",()->viewText(recordAdapter(list).getView(0,null,list)).contains("排期待同步"));
        assertTrue(field(activity,"status",android.widget.TextView.class).getContentDescription().toString().contains("待处理"));
    }

    @Test public void deletedFutureCanBeRestoredFromTheSameNativeTrash() throws Exception {
        NativeWorkbenchActivity activity=launch(null);OfflineRuntime runtime=ready(activity);
        openFuture(activity);field(activity,"composer",EditText.class).setText("Keep the undated task recoverable");saveButton(activity).performClick();
        WorkbenchList list=field(activity,"list",WorkbenchList.class);await("Future not shown",()->recordAdapter(list).getCount()==1&&field(activity,"save",Button.class).isEnabled());
        recordAdapter(list).getView(0,null,list).performLongClick();AlertDialog actions=ShadowAlertDialog.getLatestAlertDialog();actions.getListView().performItemClick(null,3,3);
        ShadowAlertDialog.getLatestAlertDialog().getButton(AlertDialog.BUTTON_POSITIVE).performClick();
        await("Future soft delete not committed",()->deleted(sourceRows(runtime.repository.snapshot(),"unscheduled_todo").get(0)));
        button(activity,"设置").performClick();clickSettingsAction(activity,3);
        AlertDialog trash=ShadowAlertDialog.getLatestAlertDialog();assertEquals(1,trash.getListView().getAdapter().getCount());trash.getListView().performItemClick(null,0,0);
        ShadowAlertDialog.getLatestAlertDialog().getButton(AlertDialog.BUTTON_POSITIVE).performClick();
        await("Future restore not committed",()->!deleted(sourceRows(runtime.repository.snapshot(),"unscheduled_todo").get(0)));
        assertTrue(sourceRows(runtime.repository.snapshot(),"unscheduled_todo").get(0).isNull("date"));
    }

    @Test public void chosenNoteLabelsAndBodyDraftSurviveRecreationAndCommitTogether() throws Exception {
        NativeWorkbenchActivity activity=launch(null);OfflineRuntime runtime=ready(activity);installLocalLabels(runtime,false);NativeNotesPanel notes=openNotes(activity,"life");notes.start();notes.editor.setText("Preserve this body and its explicit labels");
        notes.chooseLabels();AlertDialog picker=ShadowAlertDialog.getLatestAlertDialog();selectLabel(picker,"旅行",true);selectLabel(picker,"工作",true);picker.getButton(AlertDialog.BUTTON_POSITIVE).performClick();String slot=notes.activeDraftSlot();
        Bundle state=new Bundle();destroy(state);NativeWorkbenchActivity restored=launch(state);ready(restored);NativeNotesPanel restoredNotes=notes(restored);await("Body and labels did not recover",()->restoredNotes.hasOpenEditor());assertEquals("Preserve this body and its explicit labels",restoredNotes.editor.getText().toString());
        advanceNotesSave();await("Labeled note was not committed",()->sourceRows(runtime.repository.snapshot(),"note_entry").size()==1&&!restoredNotes.isSaving());drain(runtime);
        JSONObject note=sourceRows(runtime.repository.snapshot(),"note_entry").get(0);assertEquals("life",note.getString("category"));assertEquals("[\"工作\",\"旅行\"]",note.getJSONArray("labels").toString());assertFalse(runtime.repository.containsDraft(slot));assertFalse(runtime.repository.containsDraft(slot+":labels"));assertEquals("Preserve this body and its explicit labels",restoredNotes.editor.getText().toString());assertTrue(restoredNotes.collapse.isEnabled());
        assertEquals("No local label choice may fabricate a remote workspace","",runtime.repository.snapshot().optString("scope_id"));
    }

    @Test public void explicitEmptyLabelsAreSavedAsAChoiceWithoutInventingTheCategoryLabel() throws Exception {
        NativeWorkbenchActivity activity=launch(null);OfflineRuntime runtime=ready(activity);NativeNotesPanel notes=openNotes(activity,"life");notes.start();notes.editor.setText("A deliberately unlabelled note");notes.chooseLabels();ShadowAlertDialog.getLatestAlertDialog().getButton(AlertDialog.BUTTON_POSITIVE).performClick();advanceNotesSave();await("Empty labels note not committed",()->sourceRows(runtime.repository.snapshot(),"note_entry").size()==1&&!notes.isSaving());JSONObject note=sourceRows(runtime.repository.snapshot(),"note_entry").get(0);assertEquals("life",note.getString("category"));assertEquals(0,note.getJSONArray("labels").length());
    }

    @Test public void editingLabelsRetainsHiddenHistoricalAssociationsUntilExplicitlyUnchecked() throws Exception {
        NativeWorkbenchActivity activity=launch(null);OfflineRuntime runtime=ready(activity);installLocalLabels(runtime,true);runtime.local.submit(()->runtime.repository.create("note_entry","life",beijingToday(),new JSONObject().put("text","Keep hidden associations").put("labels",new JSONArray().put("生活").put("旅行")))).get(5,TimeUnit.SECONDS);
        NativeNotesPanel notes=openNotes(activity,"life");await("Note not shown",()->findAction(notes,"编辑碎碎念：Keep hidden associations")!=null);findAction(notes,"编辑碎碎念：Keep hidden associations").performClick();notes.chooseLabels();AlertDialog picker=ShadowAlertDialog.getLatestAlertDialog();materializeChoices(picker);assertTrue(picker.getListView().isItemChecked(labelIndex(picker,"生活")));selectLabel(picker,"工作",true);picker.getButton(AlertDialog.BUTTON_POSITIVE).performClick();advanceNotesSave();
        await("Edited tags not committed",()->sourceRows(runtime.repository.snapshot(),"note_entry").get(0).getJSONArray("labels").length()==3&&!notes.isSaving());JSONObject note=sourceRows(runtime.repository.snapshot(),"note_entry").get(0);assertEquals("life",note.getString("category"));assertEquals("Keep hidden associations",note.getString("text"));assertEquals("[\"工作\",\"旅行\",\"生活\"]",note.getJSONArray("labels").toString());
    }

    @Test public void unknownLabelsAllowBodyOnlyEditingWithoutSubmittingAnEmptyReplacement() throws Exception {
        NativeWorkbenchActivity activity=launch(null);OfflineRuntime runtime=ready(activity);
        String id="11111111-1111-4111-8111-111111111111",key="note-entry:"+id,day=beijingToday();
        JSONObject remote=new JSONObject().put("entity_id",key).put("source_id",id).put("source","note_entry").put("entity_type","life_note")
                .put("category","life").put("date",day).put("text","Old projected note").put("version",1).put("change_seq",1)
                .put("created_at",day+"T08:00:00Z").put("updated_at",day+"T08:00:00Z").put("deleted_at",JSONObject.NULL);
        remote.put("content_hash",xyz.haoduoyu.personal.offline.JsonUtil.sha256(remote));
        runtime.local.submit(()->{runtime.repository.applyRemote("synthetic-unknown-labels","synthetic-label-scope",new JSONArray().put(remote),
                new JSONObject().put("complete",true).put("scope_id","synthetic-label-scope").put("snapshot_format","haoduoyu-workbench-snapshot-v2"));return null;}).get(5,TimeUnit.SECONDS);
        assertNotNull(runtime.repository.confirmed(key));assertEquals(1,runtime.repository.confirmed(key).getLong("version"));
        assertFalse(new xyz.haoduoyu.personal.offline.LabelRepository(runtime.repository).labelsForNote(key).getBoolean("known"));
        NativeNotesPanel notes=openNotes(activity,"life");await("Unknown note not shown",()->findAction(notes,"编辑碎碎念：Old projected note")!=null);findAction(notes,"编辑碎碎念：Old projected note").performClick();
        notes.chooseLabels();AlertDialog unknown=ShadowAlertDialog.getLatestAlertDialog();assertTrue(viewText(unknown.getWindow().getDecorView()).contains("不能把它当成空标签"));unknown.dismiss();notes.editor.setText("Edited body without guessing labels");advanceNotesSave();await("Body edit not committed",()->"Edited body without guessing labels".equals(sourceRows(runtime.repository.snapshot(),"note_entry").get(0).optString("text"))&&!notes.isSaving());JSONArray operations=runtime.repository.snapshot().getJSONArray("operations");for(int i=0;i<operations.length();i++)assertFalse(operations.getJSONObject(i).getJSONObject("payload").has("labels"));
    }

    @Test public void localLabelCatalogSupportsArchiveRestoreWithoutRemoteScopeOrPrimaryFilters() throws Exception {
        NativeWorkbenchActivity activity=launch(null);OfflineRuntime runtime=ready(activity);installLocalLabels(runtime,false);NativeNotesPanel notes=openNotes(activity,"life");
        assertNull(findButton(notes,"标签：全部 ▾"));assertNull(findButton(notes,"历史日历"));notes.showLabelManager();AlertDialog manager=ShadowAlertDialog.getLatestAlertDialog();int travel=labelIndex(manager,"旅行");manager.getListView().performItemClick(null,travel,travel);ShadowAlertDialog.getLatestAlertDialog().getButton(AlertDialog.BUTTON_POSITIVE).performClick();drain(runtime);
        xyz.haoduoyu.personal.offline.LocalFeatureRepository catalog=new xyz.haoduoyu.personal.offline.LocalFeatureRepository(runtime.repository);assertFalse(catalog.availableLabelNames().toString().contains("旅行"));assertTrue(catalog.labels().toString().contains("旅行"));
        notes.showLabelManager();AlertDialog archived=ShadowAlertDialog.getLatestAlertDialog();int restored=labelIndex(archived,"旅行 · 已归档");archived.getListView().performItemClick(null,restored,restored);ShadowAlertDialog.getLatestAlertDialog().getButton(AlertDialog.BUTTON_POSITIVE).performClick();drain(runtime);assertTrue(catalog.availableLabelNames().toString().contains("旅行"));assertTrue(new xyz.haoduoyu.personal.offline.LabelRepository(runtime.repository).snapshot().optJSONObject("namespaces")==null||new xyz.haoduoyu.personal.offline.LabelRepository(runtime.repository).snapshot().getJSONObject("namespaces").length()==0);assertEquals(0,runtime.repository.snapshot().getJSONArray("operations").length());
    }

    @Test public void changedLabelBaselineDoesNotSilentlyApplyAnOldSelectionDraft() throws Exception {
        NativeWorkbenchActivity activity=launch(null);OfflineRuntime runtime=ready(activity);installLocalLabels(runtime,false);String key=runtime.local.submit(()->runtime.repository.create("note_entry","life",beijingToday(),new JSONObject().put("text","Original body").put("labels",new JSONArray().put("生活")))).get(5,TimeUnit.SECONDS);NativeNotesPanel notes=openNotes(activity,"life");await("Note not shown",()->findAction(notes,"编辑碎碎念：Original body")!=null);findAction(notes,"编辑碎碎念：Original body").performClick();notes.chooseLabels();AlertDialog picker=ShadowAlertDialog.getLatestAlertDialog();selectLabel(picker,"工作",true);picker.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
        runtime.local.submit(()->{runtime.repository.edit(key,new JSONObject().put("labels",new JSONArray().put("旅行")));return null;}).get(5,TimeUnit.SECONDS);runtime.changed();notes.editor.setText("Do not apply stale labels with this body");advanceNotesSave();await("Rejected save did not report retained draft",()->viewText(notes).contains("标签版本已变化")&&!notes.isSaving());
        JSONObject current=runtime.repository.snapshot().getJSONObject("entities").getJSONObject(key).getJSONObject("local");assertEquals("Original body",current.getString("text"));assertEquals("[\"旅行\"]",current.getJSONArray("labels").toString());assertTrue(notes.hasOpenEditor());assertFalse(notes.collapse.isEnabled());assertTrue(runtime.repository.containsDraft("edit:"+key+":labels"));
    }

    @Test public void mergedNotesStillRecoverIndependentLegacyDrafts() throws Exception {
        NativeWorkbenchActivity activity = launch(null);
        OfflineRuntime runtime = ready(activity);
        String day = beijingToday();
        String earlier = java.time.LocalDate.parse(day).minusDays(1).toString();
        String life = "composer:life:" + day, work = "composer:work:" + day, previous = "composer:life:" + earlier;
        runtime.local.submit(() -> {
            runtime.repository.create("note_entry", "life", day, new JSONObject().put("text", "Life record"));
            runtime.repository.create("note_entry", "work", day, new JSONObject().put("text", "Work record"));
            runtime.repository.setDraft(life, "Life creation draft");
            runtime.repository.setDraft(work, "Work creation draft");
            runtime.repository.setDraft(previous, "Earlier life draft");
            return null;
        }).get(5, TimeUnit.SECONDS);
        NativeNotesPanel notes = openNotes(activity, "life");
        assertNotNull(findAction(notes, "编辑碎碎念：Life record"));
        assertNotNull(findAction(notes, "编辑碎碎念：Work record"));
        assertEquals("Life creation draft", notes.editor.getText().toString());
        assertTrue(notes.findViewWithTag("notes-draft:life:" + earlier).performClick());
        await("Earlier draft not recovered", () -> "Earlier life draft".contentEquals(notes.editor.getText()));
        assertTrue(notes.findViewWithTag("notes-draft:work:" + day).performClick());
        await("Work draft not recovered", () -> "Work creation draft".contentEquals(notes.editor.getText()));
        advanceNotesSave();
        await("Only selected work draft should commit", () -> sourceRows(runtime.repository.snapshot(), "note_entry").size() == 3 && !notes.isSaving());
        drain(runtime);
        assertEquals("Life creation draft", runtime.repository.draft(life));
        assertEquals("Earlier life draft", runtime.repository.draft(previous));
        assertFalse(runtime.repository.containsDraft(work));
        assertEquals("work", sourceRows(runtime.repository.snapshot(), "note_entry").stream()
                .filter(row -> "Work creation draft".equals(row.optString("text"))).findFirst().get().getString("category"));
    }

    @Test public void historyNavigationSelectsTheDateAndCategoryWithoutOpeningAnUnverifiedEditor() throws Exception {
        String chosen=java.time.LocalDate.now(java.time.ZoneId.of("Asia/Shanghai")).minusDays(2).toString();
        Intent history=new Intent(RuntimeEnvironment.getApplication(),NativeWorkbenchActivity.class).putExtra("open_note_date",chosen).putExtra("open_note_category","work").putExtra("open_note_source_id","11111111-1111-4111-8111-111111111111");
        NativeWorkbenchActivity activity=launch(null,history);OfflineRuntime runtime=ready(activity);
        assertEquals(chosen,field(activity,"date",String.class));assertEquals("work",field(activity,"tab",String.class));assertNull(field(activity,"activeEditor",AlertDialog.class));assertEquals(0,sourceRows(runtime.repository.snapshot(),"note_entry").size());
        assertTrue(field(activity,"composer",EditText.class).isEnabled());assertEquals(0,webViews(activity.getWindow().getDecorView()));
    }

    @Test public void nativeFeatureEntrypointsReceiveTheCurrentlySelectedDateAndMonth() throws Exception {
        NativeWorkbenchActivity activity=launch(null);ready(activity);String selected=field(activity,"date",String.class);
        button(activity,"管理常用").performClick();AlertDialog features=ShadowAlertDialog.getLatestAlertDialog();assertEquals("管理常用",Shadows.shadowOf(features).getTitle().toString());features.dismiss();assertNull(Shadows.shadowOf(activity).getNextStartedActivity());
        NativeNotesPanel notes = openNotes(activity, "life");
        field(activity,"settingsButton",Button.class).performClick();clickSettingsAction(activity,17);
        NativeNotesHistoryPanel history = field(notes, "history", NativeNotesHistoryPanel.class);
        assertEquals(View.VISIBLE, history.getVisibility());
        assertNotNull(findButton(history, selected.substring(0, 7)));
        assertNull(Shadows.shadowOf(activity).getNextStartedActivity());
    }

    @Test public void hidingCompletedTodosChangesOnlyTheViewAndCanBeReversed() throws Exception {
        NativeWorkbenchActivity activity=launch(null);OfflineRuntime runtime=ready(activity);
        String key=runtime.local.submit(()->{runtime.repository.discoverPublicTarget(ApiClient.ORIGIN,"aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa");String created=runtime.repository.create("todo","",beijingToday(),new JSONObject().put("text","Completed task remains durable"));runtime.repository.setComplete(created,true);return created;}).get(5,TimeUnit.SECONDS);
        runtime.changed();WorkbenchList list=field(activity,"list",WorkbenchList.class);expandCompleted(activity);await("Completed todo not shown initially",()->recordAdapter(list).getCount()==1);
        String operations=runtime.repository.snapshot().getJSONArray("operations").toString();
        runtime.local.submit(()->{new xyz.haoduoyu.personal.offline.TodoFeatures(runtime.repository).setLocalCompletedMode("hide");return null;}).get(5,TimeUnit.SECONDS);runtime.changed();
        await("Completed view filter not applied",()->recordAdapter(list).getCount()==0);assertTrue(field(activity,"count",android.widget.TextView.class).getText().toString().contains("1 项已完成（已隐藏）"));
        JSONObject row=runtime.repository.snapshot().getJSONObject("entities").getJSONObject(key).getJSONObject("local");assertFalse(deleted(row));assertTrue(row.getBoolean("completed"));assertEquals(operations,runtime.repository.snapshot().getJSONArray("operations").toString());
        runtime.local.submit(()->{new xyz.haoduoyu.personal.offline.TodoFeatures(runtime.repository).setLocalCompletedMode("strike");return null;}).get(5,TimeUnit.SECONDS);runtime.changed();await("Strike view did not return",()->recordAdapter(list).getCount()==1);
    }

    @Test public void tagConflictComparisonDistinguishesUnverifiedRemoteLabelsFromVerifiedEmptyLabels() throws Exception {
        NativeWorkbenchActivity activity=launch(null);OfflineRuntime runtime=ready(activity);
        String op=runtime.local.submit(()->{runtime.repository.create("note_entry","life",beijingToday(),new JSONObject().put("text","Preserved tagged conflict body").put("labels",new JSONArray().put("生活")));String id=runtime.repository.snapshot().getJSONArray("operations").getJSONObject(0).getString("op_id");runtime.repository.markNoteLabelsConflict(id,null,null,false,"Synthetic v3 tag conflict");return id;}).get(5,TimeUnit.SECONDS);
        openFirstConflict(activity);android.app.Dialog comparison=field(activity,"conflictSheet",android.app.Dialog.class);String text=viewText(comparison.getWindow().getDecorView());assertTrue(text.contains("本机标签选择：生活"));assertTrue(text.contains("线上标签尚未核实"));assertFalse(text.contains("线上标签：无标签"));comparison.dismiss();
        runtime.local.submit(()->{runtime.repository.markNoteLabelsConflict(op,null,new JSONObject().put("labels",new JSONArray()),true,"Synthetic verified empty labels");return null;}).get(5,TimeUnit.SECONDS);
        openFirstConflict(activity);String verified=viewText(field(activity,"conflictSheet",android.app.Dialog.class).getWindow().getDecorView());assertTrue(verified.contains("线上标签：无标签"));assertTrue(verified.contains("Preserved tagged conflict body"));
    }

    private static void openFirstConflict(NativeWorkbenchActivity activity){button(activity,"设置").performClick();clickSettingsAction(activity,2);AlertDialog list=ShadowAlertDialog.getLatestAlertDialog();list.getListView().performItemClick(null,0,0);}

    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE) @Config(sdk=35,qualifiers="w360dp-h800dp-port-notnight-mdpi")
    public void captureP0Light() throws Exception { captureP0("light"); }

    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE) @Config(sdk=35,qualifiers="w360dp-h800dp-port-night-mdpi")
    public void captureP0Dark() throws Exception { captureP0("dark"); }

    @Test @Config(sdk=35,qualifiers="w360dp-h800dp-port-mdpi")
    public void largeFontKeepsCaptureAndNavigationReachable() throws Exception {
        org.robolectric.RuntimeEnvironment.setFontScale(2f);
        try {
            NativeWorkbenchActivity activity=launch(null);
            ready(activity);
            measureWorkbench(activity,360,800);
            View fab=workbenchRoot(activity).findViewWithTag("quick_capture");
            assertTrue(fab.getWidth()>=48 && fab.getHeight()>=48);
            LinearLayout tabs=field(activity,"tabs",LinearLayout.class);
            for (int i=0; i<tabs.getChildCount(); i++) {
                View item=tabs.getChildAt(i);
                assertTrue(item.getHeight()>=100);
                assertTrue(item.getContentDescription().length()>0);
            }
            fab.performClick();
            QuickCaptureSheet sheet=field(activity,"quickCapture",QuickCaptureSheet.class);
            sheet.editor.setText("大字号草稿");
            sheet.note.performClick();
            assertEquals("大字号草稿",sheet.editor.getText().toString());
            assertNotNull(findButton(sheet.dialog.getWindow().getDecorView(),"保存"));
        } finally {
            org.robolectric.RuntimeEnvironment.setFontScale(1f);
        }
    }

    @Test public void noteGhostPreservesHistoricalDateAndCategoryOnSave() throws Exception {
        NativeWorkbenchActivity activity=launch(null);OfflineRuntime runtime=ready(activity);
        NativeNotesPanel notes=openNotes(activity,"work");dateAction(activity,"前一天").performClick();
        String historical=field(activity,"date",String.class);
        notes.add.performClick();QuickCaptureSheet sheet=field(activity,"quickCapture",QuickCaptureSheet.class);
        assertTrue(sheet.note.isChecked());sheet.editor.setText("合成历史工作记录");
        findButton(sheet.dialog.getWindow().getDecorView(),"保存").performClick();
        await("Historical capture not saved",()->!sheet.dialog.isShowing());
        JSONObject row=sourceRows(runtime.repository.snapshot(),"note_entry").get(0);
        assertEquals("work",row.getString("category"));assertEquals(historical,row.getString("date"));
        assertEquals("合成历史工作记录",row.getString("text"));assertTrue(attemptedMethods.isEmpty());
    }
    @Test public void scrollChangesLargeToolbarAndFabTogether() throws Exception {
        NativeWorkbenchActivity activity=launch(null);OfflineRuntime runtime=ready(activity);
        for(int i=0;i<24;i++)runtime.repository.create("todo",null,beijingToday(),new JSONObject().put("text","滚动检查 "+i));
        runtime.changed();WorkbenchList list=field(activity,"list",WorkbenchList.class);
        await("Scroll fixture not ready",()->list.records.getCount()==24);
        list.setSelection(0);measureWorkbench(activity,360,800);list.scrollBy(0,-1000);
        assertEquals(0,list.layout.findFirstVisibleItemPosition());
        Button fab=workbenchRoot(activity).findViewWithTag("quick_capture");
        assertEquals("记一条",fab.getText().toString());list.scrollBy(0,320);
        assertEquals("",fab.getText().toString());assertEquals(View.GONE,field(activity,"dateButton",Button.class).getVisibility());
        list.scrollBy(0,-1000);assertEquals("记一条",fab.getText().toString());
        assertEquals(View.VISIBLE,field(activity,"dateButton",Button.class).getVisibility());
    }

    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE) @Config(sdk=35,qualifiers="w360dp-h800dp-port-mdpi")
    public void releasedSwipesOfferUndoForCompletionPostponeAndDelete() throws Exception {
        NativeWorkbenchActivity activity=launch(null);OfflineRuntime runtime=ready(activity);
        String key=runtime.repository.create("todo",null,beijingToday(),new JSONObject().put("text","手势撤销样本"));
        runtime.changed();WorkbenchList list=field(activity,"list",WorkbenchList.class);
        await("Swipe fixture missing",()->list.records.getCount()==1);
        for(int offset:new int[]{150,-150,-275}){
            measureWorkbench(activity,360,800);
            View row=list.findViewHolderForAdapterPosition(1).itemView;
            long down=android.os.SystemClock.uptimeMillis();
            float x=offset>0?30:320,y=(row.getTop()+row.getBottom())/2f;
            dispatchSwipeEvent(list,down,0,android.view.MotionEvent.ACTION_DOWN,x,y);
            dispatchSwipeEvent(list,down,25,android.view.MotionEvent.ACTION_MOVE,x+Math.signum(offset)*40,y);
            dispatchSwipeEvent(list,down,70,android.view.MotionEvent.ACTION_MOVE,x+offset,y);
            dispatchSwipeEvent(list,down,90,android.view.MotionEvent.ACTION_UP,x+offset,y);
            Shadows.shadowOf(Looper.getMainLooper()).idleFor(400,TimeUnit.MILLISECONDS);
            String expected=offset>0?"已完成":offset<-234?"即将移到回收站":"即将推迟一天";
            await("Release should offer "+expected,()->{
                TextView message=activity.findViewById(com.google.android.material.R.id.snackbar_text);
                return message!=null && expected.contentEquals(message.getText());
            });
            Button undo=activity.findViewById(com.google.android.material.R.id.snackbar_action);
            assertEquals("撤销",undo.getText().toString());undo.performClick();
            Shadows.shadowOf(Looper.getMainLooper()).idleFor(400,TimeUnit.MILLISECONDS);
            drain(runtime);
            JSONObject kept=runtime.repository.snapshot().getJSONObject("entities").getJSONObject(key).getJSONObject("local");
            assertFalse(deleted(kept));assertFalse(kept.optBoolean("completed"));assertEquals(beijingToday(),kept.getString("date"));
            await("Undo should leave the task in the list",()->list.records.getCount()==1);
        }
    }
    @Test public void swipeThresholdsReserveShortLeftForPostponeAndLongLeftForDelete() {
        assertEquals(WorkbenchList.Action.NONE,WorkbenchList.gesture(-89,360));
        assertEquals(WorkbenchList.Action.COMPLETE,WorkbenchList.gesture(90,360));
        assertEquals(WorkbenchList.Action.POSTPONE,WorkbenchList.gesture(-90,360));
        assertEquals(WorkbenchList.Action.POSTPONE,WorkbenchList.gesture(-233,360));
        assertEquals(WorkbenchList.Action.DELETE,WorkbenchList.gesture(-234,360));
    }
    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE) @Config(sdk=35,qualifiers="w360dp-h800dp-port-notnight-mdpi")
    public void largeTextLight() throws Exception {captureLarge("light");}
    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE) @Config(sdk=35,qualifiers="w360dp-h800dp-port-night-mdpi")
    public void largeTextDark() throws Exception {captureLarge("dark");}
    private void captureLarge(String mode) throws Exception {
        org.robolectric.RuntimeEnvironment.setFontScale(2f);
        try{
            NativeWorkbenchActivity activity=launch(null);OfflineRuntime runtime=ready(activity);
            runtime.repository.create("todo",null,beijingToday(),new JSONObject().put("text","整理今天的采访提纲"));
            runtime.repository.create("todo",null,beijingToday(),new JSONObject().put("text","核对周报数据"));runtime.changed();
            WorkbenchList list=field(activity,"list",WorkbenchList.class);await("Large type fixture not shown",()->list.records.getCount()==2);
            measureWorkbench(activity,360,800);assertNoHorizontalOverflow(workbenchRoot(activity));captureView(activity,workbenchRoot(activity),mode+"-today-200");
        }finally{org.robolectric.RuntimeEnvironment.setFontScale(1f);}
    }

    private void captureP0(String mode) throws Exception {
        NativeWorkbenchActivity activity=launch(null);
        OfflineRuntime runtime=ready(activity);
        measureWorkbench(activity,360,800);
        captureView(activity,workbenchRoot(activity),mode+"-empty");
        String key=runtime.repository.create("todo",null,beijingToday(),new JSONObject().put("text","整理今天的采访提纲"));
        runtime.repository.create("todo",null,beijingToday(),new JSONObject().put("text","核对周报数据"));
        runtime.repository.create("note_entry","life",beijingToday(),new JSONObject().put("text","傍晚散步时，记下了一个新的选题。"));
        new xyz.haoduoyu.personal.offline.LocalFeatureRepository(runtime.repository).createLabel("采访");
        String completed=runtime.repository.create("todo",null,beijingToday(),new JSONObject().put("text","归档采访录音"));
        runtime.repository.setComplete(completed,true);
        runtime.changed();
        WorkbenchList list=field(activity,"list",WorkbenchList.class);
        await("Daily rows not rendered",()->list.records.getCount()==2);
        measureWorkbench(activity,360,800);
        captureView(activity,workbenchRoot(activity),mode+"-today");
        android.widget.FrameLayout itemBox=(android.widget.FrameLayout)list.findViewHolderForAdapterPosition(1).itemView;
        assertTrue(itemBox.getChildAt(0).performLongClick());
        measureWorkbench(activity,360,800);
        android.widget.FrameLayout second=(android.widget.FrameLayout)list.findViewHolderForAdapterPosition(2).itemView;
        assertTrue(second.getChildAt(0).performClick());
        assertTrue(field(activity,"selectionMenu",Button.class).getText().toString().contains("2 项"));
        measureWorkbench(activity,360,800);captureView(activity,workbenchRoot(activity),mode+"-multiselect");
        activity.onBackPressed();measureWorkbench(activity,360,800);
        renderWidget(activity, runtime.repository.snapshot(), mode, false);
        renderWidget(activity, runtime.repository.snapshot(), mode, true);
        View first=list.findViewHolderForAdapterPosition(1).itemView;
        long down=android.os.SystemClock.uptimeMillis();
        float startX=40f, y=(first.getTop()+first.getBottom())/2f;
        dispatchSwipeEvent(list,down,0,android.view.MotionEvent.ACTION_DOWN,startX,y);
        dispatchSwipeEvent(list,down,30,android.view.MotionEvent.ACTION_MOVE,startX+36,y);
        dispatchSwipeEvent(list,down,70,android.view.MotionEvent.ACTION_MOVE,startX+128,y);
        captureView(activity,workbenchRoot(activity),mode+"-today-swipe");
        assertTrue("A real gesture must translate the task",first.getTranslationX()>0);
        dispatchSwipeEvent(list,down,100,android.view.MotionEvent.ACTION_CANCEL,startX+128,y);
        Shadows.shadowOf(Looper.getMainLooper()).idleFor(300,TimeUnit.MILLISECONDS);
        measureWorkbench(activity,360,800);
        first=list.findViewHolderForAdapterPosition(1).itemView;
        down=android.os.SystemClock.uptimeMillis();y=(first.getTop()+first.getBottom())/2f;
        dispatchSwipeEvent(list,down,0,android.view.MotionEvent.ACTION_DOWN,320,y);
        dispatchSwipeEvent(list,down,30,android.view.MotionEvent.ACTION_MOVE,280,y);
        dispatchSwipeEvent(list,down,70,android.view.MotionEvent.ACTION_MOVE,40,y);
        captureView(activity,workbenchRoot(activity),mode+"-today-delete");
        assertTrue("Delete threshold should be crossed",first.getTranslationX()<=-list.getWidth()*.65f);
        dispatchSwipeEvent(list,down,100,android.view.MotionEvent.ACTION_CANCEL,40,y);
        Shadows.shadowOf(Looper.getMainLooper()).idleFor(300,TimeUnit.MILLISECONDS);
        drain(runtime);
        assertFalse("Cancelling a threshold swipe must retain the open task",runtime.repository.snapshot().getJSONObject("entities").getJSONObject(key).getJSONObject("local").optBoolean("completed"));
        assertEquals(2,list.records.getCount());
        expandCompleted(activity);
        assertEquals(3,list.records.getCount());
        assertEquals(-1,list.recordIndex(3));assertEquals(2,list.recordIndex(4));
        field(activity,"completedToggle",Button.class).performClick();
        View fab=workbenchRoot(activity).findViewWithTag("quick_capture");
        fab.performClick();
        QuickCaptureSheet sheet=field(activity,"quickCapture",QuickCaptureSheet.class);
        assertTrue(sheet.dialog.isShowing());
        sheet.note.setChecked(true);
        for(int i=0;i<sheet.labels.getChildCount();i++){android.widget.CheckBox tag=(android.widget.CheckBox)sheet.labels.getChildAt(i);if("采访".contentEquals(tag.getText()))tag.setChecked(true);}
        sheet.editor.setText("读完访谈后，先整理三个问题");
        captureView(activity,sheet.dialog.getWindow().getDecorView(),mode+"-capture");
        findButton(sheet.dialog.getWindow().getDecorView(),"保存").performClick();
        await("Capture was not saved",()->!sheet.dialog.isShowing());
        button(activity,"碎碎念").performClick();
        await("Saved note not visible",()->viewText(workbenchRoot(activity)).contains("读完访谈后"));
        measureWorkbench(activity,360,800);
        captureView(activity,workbenchRoot(activity),mode+"-notes");
        NativeNotesPanel timeline=field(activity,"nativeNotes",NativeNotesPanel.class);
        assertTrue(findButton(timeline,"读完访谈后，先整理三个问题").performLongClick());
        assertTrue(findButton(timeline,"傍晚散步时，记下了一个新的选题。").performClick());
        assertTrue(field(timeline,"selectionBar",Button.class).getText().toString().contains("2 条"));
        captureView(activity,workbenchRoot(activity),mode+"-notes-multiselect");
        String secondNote=(String)field(timeline,"noteOrder",List.class).get(1);
        findButton(timeline,"☰").performClick();
        AlertDialog orderMenu=ShadowAlertDialog.getLatestAlertDialog();
        orderMenu.getListView().performItemClick(null,1,1);
        String orderKey="note-order:"+runtime.repository.snapshot().optString("scope_id")+":"+beijingToday();
        await("本机时间轴顺序应写入并保留",()->runtime.repository.uiState(orderKey,"").startsWith("[\""+secondNote+"\""));
        activity.onBackPressed();
        JSONObject state=runtime.repository.snapshot();
        JSONObject op=state.getJSONArray("operations").getJSONObject(0);
        JSONObject remote=new JSONObject(state.getJSONObject("entities").getJSONObject(key).getJSONObject("local").toString());
        remote.put("text","补上采访时间与地点").put("version",2);
        runtime.repository.markConflict(op.getString("op_id"),remote,"另一台设备已更新");
        runtime.changed(); drain(runtime);
        field(activity,"status",TextView.class).performClick();
        findButton(field(activity,"statusSheet",android.app.Dialog.class).getWindow().getDecorView(),"处理冲突").performClick();
        AlertDialog conflicts=ShadowAlertDialog.getLatestAlertDialog();
        conflicts.getListView().performItemClick(null,0,0);
        android.app.Dialog compare=field(activity,"conflictSheet",android.app.Dialog.class);
        View comparison=compare.getWindow().getDecorView();
        Button confirm=findButton(comparison,"确认选择");assertFalse(confirm.isEnabled());
        comparison.findViewWithTag("web").performClick();assertTrue(confirm.isEnabled());
        comparison.findViewWithTag("phone").performClick();assertFalse(comparison.findViewWithTag("web").isSelected());
        assertEquals("conflict",runtime.repository.snapshot().getJSONArray("operations").getJSONObject(0).getString("status"));
        assertTrue(viewText(compare.getWindow().getDecorView()).contains("补上采访时间与地点"));
        captureView(activity,compare.getWindow().getDecorView(),mode+"-conflict");
    }

    private static void dispatchSwipeEvent(View view,long down,long elapsed,int action,float x,float y) {
        android.view.MotionEvent event=android.view.MotionEvent.obtain(down,down+elapsed,action,x,y,0);
        view.dispatchTouchEvent(event);
        event.recycle();
    }

    @Test public void shortWidgetKeepsCheckboxDateAndCaptureInsideTwoRows() throws Exception {
        NativeWorkbenchActivity activity = launch(null);
        OfflineRuntime runtime = ready(activity);
        runtime.repository.create("todo", null, beijingToday(), new JSONObject().put("text", "读完本周选题"));
        android.widget.FrameLayout host = new android.widget.FrameLayout(activity);
        View widget = TodayWidget.views(activity, runtime.repository.snapshot(), beijingToday(), false, true).apply(activity, host);
        int width = WorkbenchTheme.dp(activity, 140), height = WorkbenchTheme.dp(activity,110);
        widget.measure(View.MeasureSpec.makeMeasureSpec(width,View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(height,View.MeasureSpec.EXACTLY));
        widget.layout(0,0,width,height);
        TextView title = widget.findViewById(R.id.widget_title);
        assertTrue(title.getText().toString().contains("余 1 项"));
        View check = widget.findViewById(R.id.widget_check), note = widget.findViewById(R.id.widget_note);
        assertTrue(check.hasOnClickListeners());
        assertTrue(note.hasOnClickListeners());
        assertTrue(note.getBottom() <= height);
        assertNoWebsiteRequests();
    }

    private static void renderWidget(NativeWorkbenchActivity activity, JSONObject state, String mode, boolean wide) throws Exception {
        android.widget.FrameLayout host = new android.widget.FrameLayout(activity);
        View widget = TodayWidget.views(activity, state, beijingToday(), wide, false).apply(activity, host);
        host.setBackgroundColor(activity.getColor(R.color.color_background));
        int width = wide ? 336 : 160;
        int height = 168;
        android.widget.FrameLayout.LayoutParams bounds = new android.widget.FrameLayout.LayoutParams(width,height);
        bounds.leftMargin = 8; bounds.topMargin = 8;
        host.addView(widget, bounds);
        host.measure(View.MeasureSpec.makeMeasureSpec(width+16,View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(height+16,View.MeasureSpec.EXACTLY));
        host.layout(0,0,width+16,height+16);
        TextView title = widget.findViewById(R.id.widget_title);
        assertTrue(title.getText().toString(), title.getText().toString().contains("余 2 项"));
        assertTrue(((TextView)widget.findViewById(R.id.widget_date)).getText().toString().contains("周"));
        LinearLayout tasks = widget.findViewById(R.id.widget_tasks);
        assertEquals(wide ? 2 : 1, tasks.getChildCount());
        for (int i = 0; i < tasks.getChildCount(); i++) {
            View check = tasks.getChildAt(i).findViewById(R.id.widget_check);
            assertTrue(check.hasOnClickListeners());
            assertTrue(check.getContentDescription().toString().startsWith("标记完成"));
            assertTrue(check.getWidth() >= 48 && check.getHeight() >= 48);
        }
        assertTrue(widget.findViewById(R.id.widget_note).hasOnClickListeners());
        assertTrue(widget.findViewById(R.id.widget_note).getBottom() <= height);
        Bitmap bitmap = Bitmap.createBitmap(width+16,height+16,Bitmap.Config.ARGB_8888);
        host.draw(new Canvas(bitmap));
        File dir = new File("../../../validation/polish");
        assertTrue(dir.isDirectory() || dir.mkdirs());
        try (FileOutputStream out = new FileOutputStream(new File(dir, mode+(wide ? "-widget-4x2.png" : "-widget-2x2.png")))) {
            assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG,100,out));
        } finally { bitmap.recycle(); }
    }

    private static void captureView(NativeWorkbenchActivity activity, View root, String name) throws Exception {
        int width=360, height=800;
        Shadows.shadowOf(Looper.getMainLooper()).idle();
        int windowWidth=width;
        root.measure(View.MeasureSpec.makeMeasureSpec(windowWidth,View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(height,View.MeasureSpec.EXACTLY));
        int windowHeight=root.getMeasuredHeight();
        root.layout(0,0,windowWidth,windowHeight);
        Bitmap bitmap=Bitmap.createBitmap(width,height,Bitmap.Config.ARGB_8888);
        Canvas canvas=new Canvas(bitmap);
        if (root!=workbenchRoot(activity)) {
            workbenchRoot(activity).draw(canvas);
            canvas.drawColor(0x66000000);
        }
        root.draw(canvas);
        File dir=new File("../../../validation/p0");
        assertTrue(dir.isDirectory()||dir.mkdirs());
        try(FileOutputStream out=new FileOutputStream(new File(dir,name+".png"))) {
            assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG,100,out));
        }
        bitmap.recycle();
    }

    private static String beijingToday(){return java.time.LocalDate.now(java.time.ZoneId.of("Asia/Shanghai")).toString();}
    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE) @Config(sdk=35,qualifiers="w360dp-h800dp-port-mdpi")
    public void notesLiveInputWaitsForCompositionAndDebouncesWithoutDuplicatingItsRecord() throws Exception {
        NativeWorkbenchActivity activity=launch(null);OfflineRuntime runtime=ready(activity);NativeNotesPanel notes=openNotes(activity,"life");
        workbenchRoot(activity).dispatchApplyWindowInsets(new WindowInsets.Builder().setInsets(WindowInsets.Type.systemBars()|WindowInsets.Type.displayCutout()|WindowInsets.Type.ime(),Insets.NONE).build());measureWorkbench(activity,360,800);
        notes.start();notes.start();assertEquals(0,sourceRows(runtime.repository.snapshot(),"note_entry").size());assertEquals("碎碎念内容",notes.editor.getContentDescription());
        notes.editor.requestFocus();android.view.inputmethod.InputConnection input=notes.editor.onCreateInputConnection(new android.view.inputmethod.EditorInfo());assertNotNull(input);input.setComposingText("还在输入的中文",1);advanceNotesSave();drain(runtime);assertEquals("IME composition must not create a partial note",0,sourceRows(runtime.repository.snapshot(),"note_entry").size());assertFalse(notes.collapse.isEnabled());
        input.commitText("已经完成的中文",1);Shadows.shadowOf(Looper.getMainLooper()).idle();Shadows.shadowOf(Looper.getMainLooper()).idleFor(399,TimeUnit.MILLISECONDS);assertEquals(0,sourceRows(runtime.repository.snapshot(),"note_entry").size());Shadows.shadowOf(Looper.getMainLooper()).idleFor(2,TimeUnit.MILLISECONDS);
        await("Committed Chinese input was not saved",()->sourceRows(runtime.repository.snapshot(),"note_entry").size()==1&&!notes.isSaving());String key=sourceRows(runtime.repository.snapshot(),"note_entry").get(0).getString("entity_id");
        notes.editor.setText("已经完成的中文\n第二行仍属于同一条记录。");advanceNotesSave();await("Second edit was not saved",()->sourceRows(runtime.repository.snapshot(),"note_entry").get(0).optString("text").contains("第二行")&&!notes.isSaving());assertEquals(1,sourceRows(runtime.repository.snapshot(),"note_entry").size());assertEquals(key,sourceRows(runtime.repository.snapshot(),"note_entry").get(0).getString("entity_id"));
        assertTrue(notes.collapse.isEnabled());notes.collapse.performClick();assertFalse(notes.hasOpenEditor());await("Compact saved card not shown",()->findAction(notes,"编辑碎碎念：已经完成的中文")!=null);assertEquals(View.GONE,notes.pageStatus.getVisibility());assertEquals(0,webViews(notes));
    }

    @Test public void notesPauseAndRecreationDuringFirstCommitCannotResurrectOrDuplicateTheConsumedDraft() throws Exception {
        NativeWorkbenchActivity activity=launch(null);OfflineRuntime runtime=ready(activity);NativeNotesPanel notes=openNotes(activity,"life");notes.start();
        java.util.concurrent.CountDownLatch blocked=new java.util.concurrent.CountDownLatch(1),release=new java.util.concurrent.CountDownLatch(1);
        runtime.local.execute(()->{blocked.countDown();try{release.await(10,TimeUnit.SECONDS);}catch(InterruptedException interrupted){Thread.currentThread().interrupt();}});assertTrue(blocked.await(5,TimeUnit.SECONDS));
        String slot=notes.activeDraftSlot();Bundle saved=new Bundle();try{notes.editor.setText("A first create held behind a local FIFO barrier");advanceNotesSave();assertTrue(notes.isSaving());destroy(saved);}finally{release.countDown();}
        NativeWorkbenchActivity restored=launch(saved);ready(restored);NativeNotesPanel newNotes=notes(restored);await("First local commit did not complete",()->sourceRows(runtime.repository.snapshot(),"note_entry").size()==1&&newNotes.hasOpenEditor());drain(runtime);assertEquals("A first create held behind a local FIFO barrier",newNotes.editor.getText().toString());assertFalse(runtime.repository.containsDraft(slot));
        advanceNotesSave();drain(runtime);assertEquals("A stale Bundle must not create a second note",1,sourceRows(runtime.repository.snapshot(),"note_entry").size());assertFalse(runtime.repository.containsDraft(slot));assertTrue(newNotes.collapse.isEnabled());
    }

    @Test public void notesBackAndCollapseKeepDirtyBodyAndCancelKeepsTheLabelChoiceUntouched() throws Exception {
        NativeWorkbenchActivity activity=launch(null);OfflineRuntime runtime=ready(activity);installLocalLabels(runtime,false);NativeNotesPanel notes=openNotes(activity,"life");notes.start();notes.editor.setText("Recover this note before its debounce fires");String slot=notes.activeDraftSlot();notes.chooseLabels();AlertDialog picker=ShadowAlertDialog.getLatestAlertDialog();selectLabel(picker,"旅行",true);picker.getButton(AlertDialog.BUTTON_NEGATIVE).performClick();
        assertFalse(runtime.repository.containsDraft(slot+":labels"));assertFalse(notes.collapse.isEnabled());activity.onBackPressed();drain(runtime);
        // Back may hide the keyboard or finish the local save. In either case there is a durable copy.
        boolean draft=runtime.repository.draft(slot).equals("Recover this note before its debounce fires"),record=sourceRows(runtime.repository.snapshot(),"note_entry").stream().anyMatch(row->"Recover this note before its debounce fires".equals(row.optString("text")));assertTrue(draft||record);
        Bundle saved = new Bundle();
        destroy(saved);
        NativeWorkbenchActivity restored = launch(saved);
        ready(restored);
        advanceNotesSave();
        drain(runtime);
        List<JSONObject> rows = sourceRows(runtime.repository.snapshot(), "note_entry");
        assertTrue("Body must be recoverable or durably committed", rows.size() == 1
                || runtime.repository.draft(slot).contains("Recover this note"));
        assertFalse(runtime.repository.containsDraft(slot + ":labels"));
        for (JSONObject row : rows) {
            assertEquals("A cancelled selection leaves the new note unlabelled", 0, row.getJSONArray("labels").length());
        }
    }

    @Test public void notesFrozenSaveIsReadOnlyReconciledAndNeverReplayedByAutoSaveOrCollapse() throws Exception {
        NativeWorkbenchActivity activity=launch(null);OfflineRuntime runtime=ready(activity);String key=runtime.local.submit(()->{String created=runtime.repository.create("note_entry","life",beijingToday(),new JSONObject().put("text","Frozen original note"));String op=runtime.repository.nextOperation().getString("op_id");runtime.repository.freezeOperation(op,new JSONObject().put("synthetic_request","immutable-original"));return created;}).get(5,TimeUnit.SECONDS);
        NativeNotesPanel notes=openNotes(activity,"life");await("Frozen note not shown",()->findAction(notes,"编辑碎碎念：Frozen original note")!=null);findAction(notes,"编辑碎碎念：Frozen original note").performClick();assertFalse(notes.collapse.isEnabled());assertTrue(viewText(notes).contains("保存结果待核对"));String frozen=runtime.repository.nextOperation().toString();notes.editor.setText("A newer body retained while the first result is unknown");advanceNotesSave();drain(runtime);assertEquals(frozen,runtime.repository.nextOperation().toString());assertEquals("Frozen original note",runtime.repository.snapshot().getJSONObject("entities").getJSONObject(key).getJSONObject("local").getString("text"));assertEquals("A newer body retained while the first result is unknown",runtime.repository.draft("edit:"+key));
        button(activity,"核对保存结果").performClick();notes.requestCollapse();drain(runtime);assertTrue(notes.hasOpenEditor());assertEquals(frozen,runtime.repository.nextOperation().toString());assertEquals(1,runtime.repository.snapshot().getJSONArray("operations").length());
    }

    @Test public void legacyDailyNotesAndTheirRetainedDraftStayReadOnlyAndCanUseTheExistingExportFlow() throws Exception {
        NativeWorkbenchActivity activity=launch(null);OfflineRuntime runtime=ready(activity);String day=beijingToday(),key="legacy-life:"+day;
        JSONObject old=new JSONObject().put("entity_id",key).put("source_id",day).put("source","legacy_daily_note").put("entity_type","life_note").put("category","life").put("date",day).put("version",2).put("created_at","2026-11-01T02:00:00Z").put("updated_at","2026-11-01T02:00:00Z").put("deleted_at",JSONObject.NULL).put("text","Original daily-note text");
        runtime.local.submit(()->{runtime.repository.applyRemote("synthetic-legacy","synthetic-scope",new JSONArray().put(old),new JSONObject().put("complete",true).put("scope_id","synthetic-scope").put("snapshot_format","haoduoyu-workbench-snapshot-v1"));runtime.repository.setDraft("edit:"+key,"Retained legacy draft\nOnly for reading and export");return null;}).get(5,TimeUnit.SECONDS);
        NativeNotesPanel notes=openNotes(activity,"life");await("Legacy read-only card missing",()->findAction(notes,"查看原有记录：")!=null);assertTrue(viewText(notes).contains("原有记录 · 只读"));assertTrue(viewText(notes).contains("Retained legacy draft"));findAction(notes,"查看原有记录：").performClick();assertNull(notes.editor.getKeyListener());assertEquals("原有记录或保留草稿，只读",notes.editor.getContentDescription());assertEquals("Retained legacy draft\nOnly for reading and export",notes.editor.getText().toString());assertEquals(View.GONE,findButton(notes,"删除").getVisibility());
        button(activity,"导出保留的原有草稿").performClick();AlertDialog format=ShadowAlertDialog.getLatestAlertDialog();assertEquals("导出这份草稿副本",Shadows.shadowOf(format).getTitle());format.dismiss();advanceNotesSave();drain(runtime);assertEquals(0,runtime.repository.snapshot().getJSONArray("operations").length());assertEquals("Retained legacy draft\nOnly for reading and export",runtime.repository.draft("edit:"+key));assertEquals("Original daily-note text",runtime.repository.snapshot().getJSONObject("entities").getJSONObject(key).getJSONObject("local").getString("text"));
    }

    @Test public void notesInlineDeleteConfirmationCancelsAndSoftDeletionRetainsTheLastCompleteBody() throws Exception {
        NativeWorkbenchActivity activity=launch(null);OfflineRuntime runtime=ready(activity);String key=runtime.local.submit(()->runtime.repository.create("note_entry","life",beijingToday(),new JSONObject().put("text","A complete body before a recoverable deletion"))).get(5,TimeUnit.SECONDS);NativeNotesPanel notes=openNotes(activity,"life");await("Note missing",()->findAction(notes,"编辑碎碎念：A complete body")!=null);findAction(notes,"编辑碎碎念：A complete body").performClick();findButton(notes,"删除").performClick();assertEquals(View.VISIBLE,field(notes,"confirmation",LinearLayout.class).getVisibility());findButton(notes,"取消").performClick();assertEquals(View.GONE,field(notes,"confirmation",LinearLayout.class).getVisibility());assertFalse(deleted(runtime.repository.snapshot().getJSONObject("entities").getJSONObject(key).getJSONObject("local")));
        findButton(notes,"删除").performClick();findButton(notes,"确认删除").performClick();await("Soft delete did not finish",()->deleted(runtime.repository.snapshot().getJSONObject("entities").getJSONObject(key).getJSONObject("local")));JSONObject entry=runtime.repository.snapshot().getJSONObject("entities").getJSONObject(key);assertEquals("A complete body before a recoverable deletion",entry.getJSONObject("deleted_local_copy").getString("text"));assertEquals(1,sourceRows(runtime.repository.snapshot(),"note_entry").size());
    }

    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE) @Config(sdk=35,qualifiers="w360dp-h800dp-port-mdpi")
    public void notesLongMultilineCardsRemainReadableAndDateControlsWrapWithNotesViews() throws Exception {
        NativeWorkbenchActivity activity=launch(null);OfflineRuntime runtime=ready(activity);StringBuilder full=new StringBuilder();for(int i=1;i<=35;i++)full.append("第 ").append(i).append(" 行：长篇碎碎念的完整文字，不应被省略。\n");String body=full.toString();runtime.local.submit(()->runtime.repository.create("note_entry","life",beijingToday(),new JSONObject().put("text",body))).get(5,TimeUnit.SECONDS);NativeNotesPanel notes=openNotes(activity,"life");await("Long note missing",()->viewText(notes).contains("第 35 行"));
        workbenchRoot(activity).dispatchApplyWindowInsets(new WindowInsets.Builder().setInsets(WindowInsets.Type.systemBars()|WindowInsets.Type.displayCutout()|WindowInsets.Type.ime(),Insets.NONE).build());measureWorkbench(activity,320,740);assertNoHorizontalOverflow(workbenchRoot(activity));assertNull(findButton(notes,"前一天"));assertTouchTarget(field(activity,"dateButton",Button.class));assertTouchTarget(notes.add);
        android.widget.TextView reader=findTextValue(notes,body);assertNotNull(reader);assertNull(reader.getEllipsize());assertTrue(reader.getLineCount()>=35);assertTrue(reader.getLineHeight()>=16);
        assertTouchTarget(findButton(notes, "今日碎碎念"));
        assertTouchTarget(findButton(notes, "历史"));
        assertTouchTarget(findButton(notes, "标签"));
        assertFalse(dateAction(activity,"后一天").isEnabled());field(activity,"dateSheet",android.app.Dialog.class).dismiss();
        dateAction(activity,"前一天").performClick();assertNotEquals(beijingToday(),field(activity,"date",String.class));
        dateAction(activity,"回到今天").performClick();assertEquals(beijingToday(),field(activity,"date",String.class));

    }

    @Test public void malformedNoteLabelDraftBlocksSavingAndCollapseWithoutReplacingUnknownLabels() throws Exception {
        NativeWorkbenchActivity activity=launch(null);OfflineRuntime runtime=ready(activity);String slot="composer:life:"+beijingToday();runtime.local.submit(()->{runtime.repository.setDraft(slot,"A body with a malformed label draft");runtime.repository.setDraft(slot+":labels","{not-json");return null;}).get(5,TimeUnit.SECONDS);NativeNotesPanel notes=openNotes(activity,"life");assertTrue(notes.hasOpenEditor());assertEquals("A body with a malformed label draft",notes.editor.getText().toString());assertTrue(viewText(notes).contains("标签草稿待核对"));advanceNotesSave();drain(runtime);assertEquals(0,sourceRows(runtime.repository.snapshot(),"note_entry").size());assertFalse(notes.collapse.isEnabled());notes.requestCollapse();assertTrue(notes.hasOpenEditor());assertEquals("{not-json",runtime.repository.draft(slot+":labels"));
    }

    @Test public void noteSaveCallbackCannotReplaceOrClearTextTypedAfterItsCapturedRevision() throws Exception {
        NativeWorkbenchActivity activity=launch(null);OfflineRuntime runtime=ready(activity);NativeNotesPanel notes=openNotes(activity,"life");notes.start();
        java.util.concurrent.CountDownLatch entered=new java.util.concurrent.CountDownLatch(1),release=new java.util.concurrent.CountDownLatch(1);runtime.local.execute(()->{entered.countDown();try{release.await(10,TimeUnit.SECONDS);}catch(InterruptedException interrupted){Thread.currentThread().interrupt();}});assertTrue(entered.await(5,TimeUnit.SECONDS));
        String slot=notes.activeDraftSlot();try{notes.editor.setText("Revision A captured by first create");advanceNotesSave();assertTrue(notes.isSaving());notes.editor.setText("Revision B typed before the A callback");}finally{release.countDown();}
        await("Revision A did not finish",()->sourceRows(runtime.repository.snapshot(),"note_entry").size()==1&&!notes.isSaving());drain(runtime);assertEquals("Revision B typed before the A callback",notes.editor.getText().toString());assertEquals("Revision B typed before the A callback",runtime.repository.draft(slot));assertEquals("Revision A captured by first create",sourceRows(runtime.repository.snapshot(),"note_entry").get(0).getString("text"));
        advanceNotesSave();await("Revision B not saved to the same entity",()->"Revision B typed before the A callback".equals(sourceRows(runtime.repository.snapshot(),"note_entry").get(0).optString("text"))&&!notes.isSaving());drain(runtime);assertEquals(1,sourceRows(runtime.repository.snapshot(),"note_entry").size());assertFalse(runtime.repository.containsDraft(slot));
    }

    @Test public void pendingNoteWriteKeepsLaterBodyAndOtherCategoryAndDateDraftsAcrossRecreation() throws Exception {
        NativeWorkbenchActivity activity=launch(null);OfflineRuntime runtime=ready(activity);NativeNotesPanel notes=openNotes(activity,"life");notes.start();
        java.util.concurrent.CountDownLatch entered=new java.util.concurrent.CountDownLatch(1),release=new java.util.concurrent.CountDownLatch(1);runtime.local.execute(()->{entered.countDown();try{release.await(10,TimeUnit.SECONDS);}catch(InterruptedException interrupted){Thread.currentThread().interrupt();}});assertTrue(entered.await(5,TimeUnit.SECONDS));String life=notes.activeDraftSlot(),work,earlier;
        try{notes.editor.setText("Life A pending");advanceNotesSave();assertTrue(notes.isSaving());notes.editor.setText("Life B must survive the first callback");openLegacyNoteContext(activity,"work");notes.start();notes.editor.setText("Independent work today draft");work=notes.activeDraftSlot();dateAction(activity,"前一天").performClick();await("Earlier work date not opened",()->!beijingToday().equals(field(activity,"date",String.class)));notes.start();notes.editor.setText("Independent earlier work draft");earlier=notes.activeDraftSlot();}finally{release.countDown();}
        await("First life write not committed",()->sourceRows(runtime.repository.snapshot(),"note_entry").size()==1);drain(runtime);assertEquals("Life B must survive the first callback",runtime.repository.draft(life));assertEquals("Independent work today draft",runtime.repository.draft(work));assertEquals("Independent earlier work draft",runtime.repository.draft(earlier));assertEquals("Independent earlier work draft",notes.editor.getText().toString());
        Bundle saved=new Bundle();destroy(saved);NativeWorkbenchActivity restored=launch(saved);ready(restored);NativeNotesPanel recovered=notes(restored);await("Earlier work draft not restored",()->"Independent earlier work draft".contentEquals(recovered.editor.getText()));dateAction(restored,"回到今天").performClick();await("Today's work draft not restored",()->"Independent work today draft".contentEquals(recovered.editor.getText()));openLegacyNoteContext(restored,"life");await("Later life revision not restored",()->"Life B must survive the first callback".contentEquals(recovered.editor.getText()));advanceNotesSave();await("Life B not saved as an edit",()->"Life B must survive the first callback".equals(sourceRows(runtime.repository.snapshot(),"note_entry").get(0).optString("text"))&&!recovered.isSaving());drain(runtime);assertEquals(1,sourceRows(runtime.repository.snapshot(),"note_entry").size());assertEquals("Independent work today draft",runtime.repository.draft(work));assertEquals("Independent earlier work draft",runtime.repository.draft(earlier));
    }

    @Test public void failedAtomicNoteCreateRollsBackItsMarkerAndReusesTheSameTokenAfterRecreation() throws Exception {
        NativeWorkbenchActivity activity=launch(null);OfflineRuntime runtime=ready(activity);NativeNotesPanel notes=openNotes(activity,"life");notes.start();drain(runtime);
        Field storage=LocalRepository.class.getDeclaredField("store");storage.setAccessible(true);LocalRepository.Store actual=(LocalRepository.Store)storage.get(runtime.repository);java.util.concurrent.atomic.AtomicBoolean rejectCompletedMarker=new java.util.concurrent.atomic.AtomicBoolean(true);
        LocalRepository.Store failMarker=new LocalRepository.Store(){public JSONObject read()throws Exception{return actual.read();}public void write(JSONObject state)throws Exception{String raw=state.getJSONObject("ui").optString("notes_active:life:"+beijingToday());if(!raw.isEmpty()){JSONObject marker=new JSONObject(raw);if(!marker.optString("key").isEmpty()&&rejectCompletedMarker.compareAndSet(true,false))throw new IOException("Synthetic completed-marker write failure");}actual.write(state);}};
        java.util.concurrent.CountDownLatch entered=new java.util.concurrent.CountDownLatch(1),release=new java.util.concurrent.CountDownLatch(1);Bundle saved=new Bundle();
        try{storage.set(runtime.repository,failMarker);runtime.local.execute(()->{entered.countDown();try{release.await(10,TimeUnit.SECONDS);}catch(InterruptedException interrupted){Thread.currentThread().interrupt();}});assertTrue(entered.await(5,TimeUnit.SECONDS));notes.editor.setText("Committed body with a lost UI marker");advanceNotesSave();assertTrue(notes.isSaving());destroy(saved);release.countDown();NativeWorkbenchActivity restored=launch(saved);ready(restored);NativeNotesPanel recovered=notes(restored);await("Atomic failure did not retain the draft",()->recovered.hasOpenEditor());assertEquals(0,sourceRows(runtime.repository.snapshot(),"note_entry").size());assertEquals("Committed body with a lost UI marker",runtime.repository.draft("composer:life:"+beijingToday()));advanceNotesSave();await("Same action did not retry after known rollback",()->sourceRows(runtime.repository.snapshot(),"note_entry").size()==1&&!recovered.isSaving());drain(runtime);assertEquals(1,sourceRows(runtime.repository.snapshot(),"note_entry").size());assertEquals("Committed body with a lost UI marker",recovered.editor.getText().toString());assertFalse(runtime.repository.containsDraft("composer:life:"+beijingToday()));assertFalse(rejectCompletedMarker.get());}
        finally{release.countDown();drain(runtime);storage.set(runtime.repository,actual);}
    }

    @Test public void notesDraftListIncludesTheVisibleBodyBeforeItsQueuedDiskWriteCompletes() throws Exception {
        NativeWorkbenchActivity activity=launch(null);OfflineRuntime runtime=ready(activity);NativeNotesPanel notes=openNotes(activity,"life");notes.start();
        java.util.concurrent.CountDownLatch entered=new java.util.concurrent.CountDownLatch(1),release=new java.util.concurrent.CountDownLatch(1);runtime.local.execute(()->{entered.countDown();try{release.await(10,TimeUnit.SECONDS);}catch(InterruptedException interrupted){Thread.currentThread().interrupt();}});assertTrue(entered.await(5,TimeUnit.SECONDS));
        try{notes.editor.setText("Visible notes body before the disk write");field(activity,"settingsButton",Button.class).performClick();clickSettingsAction(activity,5);AlertDialog drafts=ShadowAlertDialog.getLatestAlertDialog();assertTrue(drafts.getListView().getAdapter().getItem(0).toString().contains("Visible notes body"));drafts.getListView().performItemClick(null,0,0);AlertDialog preview=ShadowAlertDialog.getLatestAlertDialog();assertTrue(viewText(preview.getWindow().getDecorView()).contains("Visible notes body before the disk write"));preview.dismiss();}finally{release.countDown();}
        drain(runtime);assertEquals("Visible notes body before the disk write",runtime.repository.draft(notes.activeDraftSlot()));assertEquals(0,sourceRows(runtime.repository.snapshot(),"note_entry").size());
    }

    @Test public void uncertainLocalCreateNeverAdoptsAnUnrelatedRemoteNoteWithTheSameBody() throws Exception {
        NativeWorkbenchActivity activity=launch(null);OfflineRuntime runtime=ready(activity);String day=beijingToday(),slot="composer:life:"+day,key="note-entry:unrelated-remote";String body="Same text does not establish ownership of a create";JSONObject stale=runtime.repository.snapshot();
        JSONObject remote=new JSONObject().put("entity_id",key).put("source_id","unrelated-remote").put("source","note_entry").put("entity_type","life_note").put("category","life").put("date",day).put("text",body).put("version",1).put("created_at","2026-11-01T02:00:00Z").put("updated_at","2026-11-01T02:00:00Z").put("deleted_at",JSONObject.NULL);
        runtime.local.submit(()->{runtime.repository.applyRemote("synthetic-other-note","synthetic-other-scope",new JSONArray().put(remote),new JSONObject().put("complete",true).put("scope_id","synthetic-other-scope").put("snapshot_format","haoduoyu-workbench-snapshot-v1"));runtime.repository.setDraft(slot,body);runtime.repository.setUiState("notes_active:life:"+day,new JSONObject().put("key","").put("slot",slot).put("creating",true).put("before",new JSONArray()).put("text",body).toString());return null;}).get(5,TimeUnit.SECONDS);
        // Force the old render/new journal interleaving, instead of relying on thread timing.
        notes(activity).bind(runtime,stale,"life",day);
        NativeNotesPanel notes=openNotes(activity,"life");
        assertTrue("The journal body must remain recoverable",notes.hasOpenEditor());
        assertTrue("A stale snapshot must not prove a create unexecuted: "+viewText(notes),viewText(notes).contains("上次本机保存结果待核对"));
        assertFalse("Unknown local create cannot collapse as saved",notes.collapse.isEnabled());notes.editor.setText("Retain my newer draft without touching that remote note");advanceNotesSave();button(activity,"核对保存结果").performClick();drain(runtime);assertEquals(1,sourceRows(runtime.repository.snapshot(),"note_entry").size());assertEquals(body,runtime.repository.snapshot().getJSONObject("entities").getJSONObject(key).getJSONObject("local").getString("text"));assertEquals(0,runtime.repository.snapshot().getJSONArray("operations").length());assertEquals("Retain my newer draft without touching that remote note",runtime.repository.draft(slot));
    }

    @Test public void startingAnotherNoteCannotResurrectAConsumedDraftFromACachedRender() throws Exception {
        NativeWorkbenchActivity activity=launch(null);OfflineRuntime runtime=ready(activity);NativeNotesPanel notes=openNotes(activity,"life");notes.start();notes.editor.setText("The saved first note must not become another new draft");drain(runtime);JSONObject stale=runtime.repository.snapshot();String slot=notes.activeDraftSlot();
        advanceNotesSave();await("First note not saved",()->sourceRows(runtime.repository.snapshot(),"note_entry").size()==1&&!notes.isSaving());drain(runtime);assertFalse(runtime.repository.containsDraft(slot));
        // Deliberately repaint the already-consumed composer slot from an old snapshot.
        notes.bind(runtime,stale,"life",beijingToday());notes.start();assertEquals("A new writer must read the current draft transaction","",notes.editor.getText().toString());advanceNotesSave();drain(runtime);assertEquals(1,sourceRows(runtime.repository.snapshot(),"note_entry").size());assertFalse(runtime.repository.containsDraft(slot));
    }

    @Test public void anOlderOpenMarkerCannotReopenAnEditorWhileItsCollapseCheckpointIsQueued() throws Exception {
        NativeWorkbenchActivity activity=launch(null);OfflineRuntime runtime=ready(activity);NativeNotesPanel notes=openNotes(activity,"life");notes.start();notes.editor.setText("Saved before the collapse checkpoint");advanceNotesSave();await("Note not saved",()->sourceRows(runtime.repository.snapshot(),"note_entry").size()==1&&!notes.isSaving());drain(runtime);
        java.util.concurrent.CountDownLatch entered=new java.util.concurrent.CountDownLatch(1),release=new java.util.concurrent.CountDownLatch(1);runtime.local.execute(()->{entered.countDown();try{release.await(10,TimeUnit.SECONDS);}catch(InterruptedException interrupted){Thread.currentThread().interrupt();}});assertTrue(entered.await(5,TimeUnit.SECONDS));
        try{assertTrue(notes.collapse.isEnabled());notes.collapse.performClick();assertFalse(notes.hasOpenEditor());notes.bind(runtime,runtime.repository.snapshot(),"life",beijingToday());assertFalse("The pending close marker must win over its older open marker",notes.hasOpenEditor());}finally{release.countDown();}
        drain(runtime);assertFalse(notes.hasOpenEditor());assertEquals(1,sourceRows(runtime.repository.snapshot(),"note_entry").size());
    }

    @Test public void oldCreatingJournalNeverClaimsAnUnrelatedNewLocalRowWithTheSameBody() throws Exception {
        NativeWorkbenchActivity activity=launch(null);OfflineRuntime runtime=ready(activity);String day=beijingToday(),slot="composer:life:"+day,body="Same local body is not an action receipt";
        String other=runtime.local.submit(()->{String key=runtime.repository.create("note_entry","life",day,new JSONObject().put("text",body));runtime.repository.setDraft(slot,body);runtime.repository.setUiState("notes_active:life:"+day,new JSONObject().put("key","").put("slot",slot).put("creating",true).put("before",new JSONArray()).put("text",body).toString());return key;}).get(5,TimeUnit.SECONDS);
        NativeNotesPanel notes=openNotes(activity,"life");assertTrue(notes.hasOpenEditor());assertTrue(viewText(notes).contains("上次本机保存结果待核对"));notes.editor.setText("My newer draft must not overwrite that other local row");advanceNotesSave();button(activity,"核对保存结果").performClick();drain(runtime);assertEquals(1,sourceRows(runtime.repository.snapshot(),"note_entry").size());assertEquals(body,runtime.repository.snapshot().getJSONObject("entities").getJSONObject(other).getJSONObject("local").getString("text"));assertEquals("My newer draft must not overwrite that other local row",runtime.repository.draft(slot));assertFalse(notes.collapse.isEnabled());
    }

    @Test public void noteCreationFreezesTheOwnerAtSessionStartAndDoesNotAdoptALaterScope() throws Exception {
        NativeWorkbenchActivity activity=launch(null);OfflineRuntime runtime=ready(activity);NativeNotesPanel notes=openNotes(activity,"life");notes.start();notes.editor.setText("Input belongs to the original local session");String slot=notes.activeDraftSlot();runtime.local.submit(()->{runtime.repository.bindAccount("synthetic-later-owner");runtime.repository.bindScope("synthetic-later-scope");return null;}).get(5,TimeUnit.SECONDS);advanceNotesSave();await("Owner change did not block create",()->viewText(notes).contains("工作台身份或范围已变化")&&!notes.isSaving());drain(runtime);assertEquals(0,sourceRows(runtime.repository.snapshot(),"note_entry").size());assertEquals("Input belongs to the original local session",runtime.repository.draft(slot));
        Bundle state=new Bundle();destroy(state);NativeWorkbenchActivity restored=launch(state);ready(restored);NativeNotesPanel recovered=notes(restored);await("Old-owner draft not recovered",()->recovered.hasOpenEditor());advanceNotesSave();drain(runtime);assertEquals(0,sourceRows(runtime.repository.snapshot(),"note_entry").size());assertFalse(recovered.collapse.isEnabled());assertEquals("Input belongs to the original local session",recovered.editor.getText().toString());
    }

    @Test public void editingACreatedNoteAfterCollapseAndRecreationKeepsItsOwnDraftAndReceiptIdentity() throws Exception {
        NativeWorkbenchActivity activity=launch(null);OfflineRuntime runtime=ready(activity);NativeNotesPanel notes=openNotes(activity,"life");notes.start();notes.editor.setText("Atomic first body");advanceNotesSave();await("First body not created",()->sourceRows(runtime.repository.snapshot(),"note_entry").size()==1&&!notes.isSaving());drain(runtime);String key=sourceRows(runtime.repository.snapshot(),"note_entry").get(0).getString("entity_id");notes.collapse.performClick();await("Saved edit button missing",()->findAction(notes,"编辑碎碎念：Atomic first body")!=null);findAction(notes,"编辑碎碎念：Atomic first body").performClick();notes.editor.setText("Body edited after reopening its saved card");String slot=notes.activeDraftSlot();assertEquals("edit:"+key,slot);Bundle saved=new Bundle();destroy(saved);NativeWorkbenchActivity restored=launch(saved);ready(restored);NativeNotesPanel recovered=notes(restored);await("Reopened edit draft not restored",()->recovered.hasOpenEditor());assertEquals("Body edited after reopening its saved card",recovered.editor.getText().toString());advanceNotesSave();await("Existing note edit not committed",()->"Body edited after reopening its saved card".equals(sourceRows(runtime.repository.snapshot(),"note_entry").get(0).optString("text"))&&!recovered.isSaving());drain(runtime);assertEquals(1,sourceRows(runtime.repository.snapshot(),"note_entry").size());assertFalse(runtime.repository.containsDraft(slot));
    }

    @Test public void noteOutcomeCheckKeepsItsFrozenActionWhenThePageMarkerPointsToAnotherCreate() throws Exception {
        NativeWorkbenchActivity activity=launch(null);OfflineRuntime runtime=ready(activity);String day=beijingToday(),slot="composer:life:"+day;
        String first=runtime.local.submit(()->runtime.repository.createNativeNoteFromDraft("life",day,new JSONObject().put("text","Action A"),slot,java.util.UUID.randomUUID().toString(),"","")).get(5,TimeUnit.SECONDS);
        NativeNotesPanel notes=openNotes(activity,"life");await("Action A editor not recovered",()->notes.hasOpenEditor());Object session=field(notes,"active",Object.class);assertEquals(first,field(session,"key",String.class));
        String second=runtime.local.submit(()->runtime.repository.createNativeNoteFromDraft("life",day,new JSONObject().put("text","Action B"),slot,java.util.UUID.randomUUID().toString(),"","")).get(5,TimeUnit.SECONDS);
        java.lang.reflect.Method check=NativeNotesPanel.class.getDeclaredMethod("reconcileLocalCreate",session.getClass());check.setAccessible(true);check.invoke(notes,session);drain(runtime);
        assertEquals("Checking A must not adopt B's newer page marker",first,field(session,"key",String.class));assertEquals("Action A",notes.editor.getText().toString());assertEquals("Action A",runtime.repository.snapshot().getJSONObject("entities").getJSONObject(first).getJSONObject("local").getString("text"));assertEquals("Action B",runtime.repository.snapshot().getJSONObject("entities").getJSONObject(second).getJSONObject("local").getString("text"));assertEquals(2,runtime.repository.snapshot().getJSONArray("operations").length());
    }

    private static android.widget.TextView findTextValue(View view,String value){if(view instanceof android.widget.TextView&&value.contentEquals(((android.widget.TextView)view).getText()))return (android.widget.TextView)view;if(view instanceof ViewGroup)for(int i=0;i<((ViewGroup)view).getChildCount();i++){android.widget.TextView found=findTextValue(((ViewGroup)view).getChildAt(i),value);if(found!=null)return found;}return null;}

    @Test public void dailyTodoMenuSavesEditsAndClearsLocalRemarkWithoutRemoteMutation() throws Exception {
        NativeWorkbenchActivity activity=launch(null);OfflineRuntime runtime=ready(activity);String key=remarkFixture(runtime,"有备注的每日事项");
        runtime.changed();WorkbenchList records=field(activity,"list",WorkbenchList.class);await("Todo missing",()->recordAdapter(records).getCount()==1);
        AlertDialog editor=openRemark(activity,"有备注的每日事项","添加备注");EditText input=remarkInput(editor);assertEquals("备注或未完成原因",input.getHint().toString());
        input.setText(" \t等对方回复🐟\n  ");drain(runtime);JSONObject before=runtime.repository.snapshot();editor.getButton(AlertDialog.BUTTON_POSITIVE).performClick();drain(runtime);
        assertFalse(editor.isShowing());xyz.haoduoyu.personal.offline.LocalFeatureRepository features=new xyz.haoduoyu.personal.offline.LocalFeatureRepository(runtime.repository);
        assertEquals(" \t等对方回复🐟\n  ",features.todoRemark(key,beijingToday()).getString("text"));
        for(String section:new String[]{"entities","operations","account_id","scope_id","workspace"})assertTrue(section,xyz.haoduoyu.personal.offline.JsonUtil.equal(before.get(section),runtime.repository.snapshot().get(section)));
        View row=recordAdapter(records).getView(0,null,records);assertTrue(viewText(row).contains("本机备注： \t等对方回复🐟\n  "));
        editor=openRemark(activity,"有备注的每日事项","编辑备注");assertEquals(" \t等对方回复🐟\n  ",remarkInput(editor).getText().toString());remarkInput(editor).setText("");editor.getButton(AlertDialog.BUTTON_POSITIVE).performClick();drain(runtime);
        assertEquals(2,features.todoRemark(key,beijingToday()).getLong("version"));assertFalse(viewText(recordAdapter(records).getView(0,null,records)).contains("本机备注："));
    }

    @Test public void remarkRejectsOversizeAndInvalidUnicodeWithoutTruncationAndRecreatesExactDraft() throws Exception {
        NativeWorkbenchActivity activity=launch(null);OfflineRuntime runtime=ready(activity);String key=remarkFixture(runtime,"保留无损备注草稿");runtime.changed();await("Todo missing",()->recordAdapter(field(activity,"list",WorkbenchList.class)).getCount()==1);
        AlertDialog editor=openRemark(activity,"保留无损备注草稿","添加备注");EditText input=remarkInput(editor);
        String oversized=new String(new char[4001]).replace('\0','字');input.setText(oversized);editor.getButton(AlertDialog.BUTTON_POSITIVE).performClick();assertEquals(oversized,input.getText().toString());assertTrue(editor.isShowing());assertTrue(viewText(editor.getWindow().getDecorView()).contains("4000"));
        String invalid="输入不能被替换\ud800\u0000";input.setText(invalid);editor.getButton(AlertDialog.BUTTON_POSITIVE).performClick();drain(runtime);assertEquals(invalid,input.getText().toString());
        String slot="todo-remark:"+key+"@"+beijingToday();assertEquals(invalid,xyz.haoduoyu.personal.offline.TodoRemarks.Draft.decode(runtime.repository.draft(slot)).text);
        Bundle state=new Bundle();destroy(state);NativeWorkbenchActivity restored=launch(state);ready(restored);AlertDialog recovered=ShadowAlertDialog.getLatestAlertDialog();assertTrue(recovered.isShowing());assertEquals(invalid,remarkInput(recovered).getText().toString());
        assertEquals(0,new xyz.haoduoyu.personal.offline.LocalFeatureRepository(runtime.repository).todoRemark(key,beijingToday()).getLong("version"));
    }

    @Test public void remarkSaveKeepsTypingEnabledAndNeverClosesOrClearsNewerInput() throws Exception {
        NativeWorkbenchActivity activity=launch(null);OfflineRuntime runtime=ready(activity);String key=remarkFixture(runtime,"保存时继续输入");runtime.changed();await("Todo missing",()->recordAdapter(field(activity,"list",WorkbenchList.class)).getCount()==1);
        AlertDialog editor=openRemark(activity,"保存时继续输入","添加备注");EditText input=remarkInput(editor);input.setText("第一份备注");drain(runtime);
        java.util.concurrent.CountDownLatch entered=new java.util.concurrent.CountDownLatch(1),release=new java.util.concurrent.CountDownLatch(1);
        runtime.local.execute(()->{entered.countDown();try{release.await(10,TimeUnit.SECONDS);}catch(InterruptedException e){Thread.currentThread().interrupt();}});assertTrue(entered.await(5,TimeUnit.SECONDS));
        editor.getButton(AlertDialog.BUTTON_POSITIVE).performClick();assertFalse(editor.getButton(AlertDialog.BUTTON_POSITIVE).isEnabled());assertTrue(input.isEnabled());input.setText("保存后又输入的第二份");editor.getButton(AlertDialog.BUTTON_POSITIVE).performClick();release.countDown();drain(runtime);
        xyz.haoduoyu.personal.offline.LocalFeatureRepository features=new xyz.haoduoyu.personal.offline.LocalFeatureRepository(runtime.repository);assertEquals("第一份备注",features.todoRemark(key,beijingToday()).getString("text"));assertTrue(editor.isShowing());assertEquals("保存后又输入的第二份",input.getText().toString());
        String slot="todo-remark:"+key+"@"+beijingToday();xyz.haoduoyu.personal.offline.TodoRemarks.Draft draft=xyz.haoduoyu.personal.offline.TodoRemarks.Draft.decode(runtime.repository.draft(slot));assertEquals(1,draft.version);assertEquals(input.getText().toString(),draft.text);
        editor.getButton(AlertDialog.BUTTON_POSITIVE).performClick();drain(runtime);assertFalse(editor.isShowing());assertEquals(2,features.todoRemark(key,beijingToday()).getLong("version"));assertFalse(runtime.repository.containsDraft(slot));
    }

    @Test public void remarkRecreationDuringSaveReconcilesOldCommitAndRebasesNewerDraft() throws Exception {
        NativeWorkbenchActivity activity=launch(null);OfflineRuntime runtime=ready(activity);String key=remarkFixture(runtime,"旋转时不丢新备注");runtime.changed();await("Todo missing",()->recordAdapter(field(activity,"list",WorkbenchList.class)).getCount()==1);
        AlertDialog editor=openRemark(activity,"旋转时不丢新备注","添加备注");remarkInput(editor).setText("提交版本");drain(runtime);
        java.util.concurrent.CountDownLatch entered=new java.util.concurrent.CountDownLatch(1),release=new java.util.concurrent.CountDownLatch(1);
        runtime.local.execute(()->{entered.countDown();try{release.await(10,TimeUnit.SECONDS);}catch(InterruptedException e){Thread.currentThread().interrupt();}});assertTrue(entered.await(5,TimeUnit.SECONDS));
        editor.getButton(AlertDialog.BUTTON_POSITIVE).performClick();remarkInput(editor).setText("旋转前的新输入");Bundle state=new Bundle();destroy(state);release.countDown();
        NativeWorkbenchActivity restored=launch(state);ready(restored);AlertDialog recovered=ShadowAlertDialog.getLatestAlertDialog();assertTrue(recovered.isShowing());assertEquals("旋转前的新输入",remarkInput(recovered).getText().toString());drain(runtime);
        assertEquals("提交版本",new xyz.haoduoyu.personal.offline.LocalFeatureRepository(runtime.repository).todoRemark(key,beijingToday()).getString("text"));
        recovered.getButton(AlertDialog.BUTTON_POSITIVE).performClick();drain(runtime);assertFalse(recovered.isShowing());assertEquals("旋转前的新输入",new xyz.haoduoyu.personal.offline.LocalFeatureRepository(runtime.repository).todoRemark(key,beijingToday()).getString("text"));assertEquals(2,new xyz.haoduoyu.personal.offline.LocalFeatureRepository(runtime.repository).todoRemark(key,beijingToday()).getLong("version"));
    }

    @Test public void failedRemarkSaveKeepsInputAndCloseReopensOnlyTheOriginalTodoDraft() throws Exception {
        NativeWorkbenchActivity activity=launch(null);OfflineRuntime runtime=ready(activity);String key=remarkFixture(runtime,"失败时保留备注");runtime.changed();await("Todo missing",()->recordAdapter(field(activity,"list",WorkbenchList.class)).getCount()==1);
        AlertDialog editor=openRemark(activity,"失败时保留备注","添加备注");remarkInput(editor).setText("写入失败也不能丢失");drain(runtime);
        SqliteStateStore store=repositoryStore(runtime);store.getWritableDatabase().execSQL("CREATE TRIGGER synthetic_remark_ui_abort BEFORE UPDATE ON native_state BEGIN SELECT RAISE(ABORT,'synthetic remark disk failure'); END");
        editor.getButton(AlertDialog.BUTTON_POSITIVE).performClick();drain(runtime);assertTrue(editor.isShowing());assertEquals("写入失败也不能丢失",remarkInput(editor).getText().toString());assertTrue(editor.getButton(AlertDialog.BUTTON_POSITIVE).isEnabled());assertTrue(viewText(editor.getWindow().getDecorView()).contains("输入已保留"));
        store.getWritableDatabase().execSQL("DROP TRIGGER synthetic_remark_ui_abort");editor.getButton(AlertDialog.BUTTON_NEGATIVE).performClick();drain(runtime);
        AlertDialog reopened=openRemark(activity,"失败时保留备注","添加备注");assertEquals("写入失败也不能丢失",remarkInput(reopened).getText().toString());reopened.getButton(AlertDialog.BUTTON_POSITIVE).performClick();drain(runtime);
        assertEquals("写入失败也不能丢失",new xyz.haoduoyu.personal.offline.LocalFeatureRepository(runtime.repository).todoRemark(key,beijingToday()).getString("text"));
    }

    @Test public void staleRemarkDraftNeedsExplicitReviewBeforeUpdatingNewerLocalText() throws Exception {
        NativeWorkbenchActivity activity=launch(null);OfflineRuntime runtime=ready(activity);String key=remarkFixture(runtime,"旧窗口备注必须核对");runtime.changed();await("Todo missing",()->recordAdapter(field(activity,"list",WorkbenchList.class)).getCount()==1);
        AlertDialog editor=openRemark(activity,"旧窗口备注必须核对","添加备注");remarkInput(editor).setText("这个窗口的草稿");drain(runtime);
        runtime.local.submit(()->{new xyz.haoduoyu.personal.offline.LocalFeatureRepository(runtime.repository).saveTodoRemark(new xyz.haoduoyu.personal.offline.TodoRemarks.Draft(key,beijingToday(),"","",0,"另一个窗口刚保存的备注"));return null;}).get(5,TimeUnit.SECONDS);
        editor.getButton(AlertDialog.BUTTON_POSITIVE).performClick();drain(runtime);assertTrue(editor.isShowing());Button review=editor.getWindow().getDecorView().findViewWithTag("todo-remark-review");assertEquals(View.VISIBLE,review.getVisibility());review.performClick();AlertDialog confirmation=ShadowAlertDialog.getLatestAlertDialog();assertTrue(viewText(confirmation.getWindow().getDecorView()).contains("另一个窗口刚保存的备注"));assertTrue(viewText(confirmation.getWindow().getDecorView()).contains("这个窗口的草稿"));
        confirmation.getButton(AlertDialog.BUTTON_POSITIVE).performClick();drain(runtime);assertFalse(editor.isShowing());xyz.haoduoyu.personal.offline.LocalFeatureRepository features=new xyz.haoduoyu.personal.offline.LocalFeatureRepository(runtime.repository);assertEquals(2,features.todoRemark(key,beijingToday()).getLong("version"));assertEquals("这个窗口的草稿",features.todoRemark(key,beijingToday()).getString("text"));
    }

    @Test public void remarkCloseAndBackKeepInputVisibleUntilItsDraftIsDurable() throws Exception {
        NativeWorkbenchActivity activity=launch(null);OfflineRuntime runtime=ready(activity);remarkFixture(runtime,"草稿不能落盘时不隐藏输入");runtime.changed();await("Todo missing",()->recordAdapter(field(activity,"list",WorkbenchList.class)).getCount()==1);
        AlertDialog editor=openRemark(activity,"草稿不能落盘时不隐藏输入","添加备注");SqliteStateStore store=repositoryStore(runtime);
        store.getWritableDatabase().execSQL("CREATE TRIGGER synthetic_remark_close_abort BEFORE UPDATE ON native_state BEGIN SELECT RAISE(ABORT,'synthetic remark draft failure'); END");remarkInput(editor).setText("保留失败时仍要看得见的原输入");drain(runtime);
        editor.getButton(AlertDialog.BUTTON_NEGATIVE).performClick();drain(runtime);assertTrue(editor.isShowing());assertEquals("保留失败时仍要看得见的原输入",remarkInput(editor).getText().toString());assertTrue(viewText(editor.getWindow().getDecorView()).contains("草稿尚未落盘"));
        activity.onBackPressed();drain(runtime);assertTrue(editor.isShowing());
        store.getWritableDatabase().execSQL("DROP TRIGGER synthetic_remark_close_abort");activity.onBackPressed();drain(runtime);assertFalse(editor.isShowing());
        AlertDialog reopened=openRemark(activity,"草稿不能落盘时不隐藏输入","添加备注");assertEquals("保留失败时仍要看得见的原输入",remarkInput(reopened).getText().toString());
    }

    @Test public void deletedTodoCannotReceiveRemarkButRecreationKeepsItsDraftCopyable() throws Exception {
        NativeWorkbenchActivity activity=launch(null);OfflineRuntime runtime=ready(activity);String key=remarkFixture(runtime,"被删除的备注目标");runtime.changed();await("Todo missing",()->recordAdapter(field(activity,"list",WorkbenchList.class)).getCount()==1);
        AlertDialog editor=openRemark(activity,"被删除的备注目标","添加备注");remarkInput(editor).setText("原目标的未完成原因");drain(runtime);runtime.local.submit(()->{runtime.repository.remove(key);return null;}).get(5,TimeUnit.SECONDS);
        editor.getButton(AlertDialog.BUTTON_POSITIVE).performClick();drain(runtime);assertTrue(editor.isShowing());assertTrue(viewText(editor.getWindow().getDecorView()).contains("原日期的待办已不可编辑"));
        Bundle state=new Bundle();destroy(state);NativeWorkbenchActivity restored=launch(state);ready(restored);AlertDialog recovered=ShadowAlertDialog.getLatestAlertDialog();assertTrue(recovered.isShowing());assertEquals("原目标的未完成原因",remarkInput(recovered).getText().toString());
        recovered.getButton(AlertDialog.BUTTON_NEUTRAL).performClick();android.content.ClipboardManager clipboard=(android.content.ClipboardManager)restored.getSystemService(Context.CLIPBOARD_SERVICE);assertEquals("原目标的未完成原因",clipboard.getPrimaryClip().getItemAt(0).getText().toString());
    }

    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE) @Config(sdk=35,qualifiers="w360dp-h800dp-port-mdpi")
    public void rendersLocalTodoRemarksWithNativeViewsAt360And320WithoutChanging301Shell() throws Exception {
        NativeWorkbenchActivity activity=launch(null);OfflineRuntime runtime=ready(activity);String key=remarkFixture(runtime,"整理今天的素材");
        runtime.local.submit(()->{xyz.haoduoyu.personal.offline.LocalFeatureRepository features=new xyz.haoduoyu.personal.offline.LocalFeatureRepository(runtime.repository);features.saveTodoRemark(new xyz.haoduoyu.personal.offline.TodoRemarks.Draft(key,beijingToday(),"","",0,"材料还差一份，等同事回复后继续。\n已整理的内容留在这里。"));return null;}).get(5,TimeUnit.SECONDS);
        runtime.changed();await("Todo missing",()->recordAdapter(field(activity,"list",WorkbenchList.class)).getCount()==1);drain(runtime);
        workbenchRoot(activity).dispatchApplyWindowInsets(new WindowInsets.Builder().setInsets(WindowInsets.Type.systemBars()|WindowInsets.Type.displayCutout()|WindowInsets.Type.ime(),Insets.NONE).build());
        measureWorkbench(activity,360,800);assertNoHorizontalOverflow(workbenchRoot(activity));writeNativeScreenshot(activity,"r26-todo-remark-360x800.png",360,800);
        measureWorkbench(activity,320,740);assertNoHorizontalOverflow(workbenchRoot(activity));writeNativeScreenshot(activity,"r26-todo-remark-320x740.png",320,740);assertEquals(0,webViews(workbenchRoot(activity)));
        AlertDialog editor=openRemark(activity,"整理今天的素材","编辑备注");EditText input=remarkInput(editor);assertEquals(0,input.getFilters().length);assertEquals(2,new xyz.haoduoyu.personal.offline.LocalFeatureRepository(runtime.repository).labels().length());assertEquals(5,field(activity,"tabs",LinearLayout.class).getChildCount());
        writeRemarkEditorScreenshot(editor,"native-todo-remark-editor-360dp.png",360,800);writeRemarkEditorScreenshot(editor,"native-todo-remark-editor-320dp.png",320,740);
    }

    private static JSONObject websiteRemarkRow(String note,long version,boolean deleted)throws Exception {
        JSONObject row=new JSONObject().put("entity_id","todo:00000000-0000-4000-8000-000000000017").put("source_id","00000000-0000-4000-8000-000000000017")
            .put("source","todo").put("entity_type","todo").put("date",beijingToday()).put("text","核对今天的资料").put("completed",0).put("version",version)
            .put("created_at","2026-11-09T01:00:00Z").put("updated_at","2026-11-09T01:00:00Z").put("deleted_at",deleted?"2026-11-09T02:00:00Z":JSONObject.NULL);
        if(note!=null)row.put("note",note);return row;
    }
    private static void applyWebsiteRemark(OfflineRuntime runtime,JSONObject row)throws Exception {
        runtime.local.submit(()->{runtime.repository.applyRemote("synthetic-website-notes","synthetic-website-scope",new JSONArray().put(row),new JSONObject().put("complete",true).put("scope_id","synthetic-website-scope").put("snapshot_format","haoduoyu-workbench-snapshot-v2"));return null;}).get(5,TimeUnit.SECONDS);runtime.changed();drain(runtime);
    }
    @Test public void websiteRemarkRefreshAndClearKeepIndependentLocalTextWithoutWritingRemote()throws Exception {
        NativeWorkbenchActivity activity=launch(null);OfflineRuntime runtime=ready(activity);JSONObject row=websiteRemarkRow("网页第一版",1,false);String key=row.getString("entity_id");applyWebsiteRemark(runtime,row);
        await("Website todo missing",()->recordAdapter(field(activity,"list",WorkbenchList.class)).getCount()==1);
        WorkbenchList list=field(activity,"list",WorkbenchList.class);android.widget.ListAdapter adapter=recordAdapter(list);
        assertTrue(viewText(adapter.getView(0,null,list)).contains("网页备注（上次读取）：网页第一版"));
        runtime.local.submit(()->{JSONObject state=runtime.repository.snapshot();new xyz.haoduoyu.personal.offline.LocalFeatureRepository(runtime.repository).saveTodoRemark(new xyz.haoduoyu.personal.offline.TodoRemarks.Draft(key,beijingToday(),state.getString("account_id"),state.getString("scope_id"),0,"仅存本机的说明"));return null;}).get(5,TimeUnit.SECONDS);runtime.changed();drain(runtime);
        String both=viewText(adapter.getView(0,null,list));assertTrue(both.contains("网页第一版"));assertTrue(both.contains("本机备注：仅存本机的说明"));
        applyWebsiteRemark(runtime,websiteRemarkRow("网页第二版",2,false));String changed=viewText(adapter.getView(0,null,list));assertTrue(changed.contains("网页第二版"));assertFalse(changed.contains("网页第一版"));
        applyWebsiteRemark(runtime,websiteRemarkRow(null,3,false));String cleared=viewText(adapter.getView(0,null,list));assertFalse(cleared.contains("网页备注"));assertTrue(cleared.contains("仅存本机的说明"));
        assertEquals(0,runtime.repository.snapshot().getJSONArray("operations").length());assertFalse(attemptedMethods.contains("PATCH"));assertFalse(attemptedMethods.contains("POST"));
    }
    @Test public void websiteRemarkDeletionAndRestoreDoNotDropLocalRemark()throws Exception {
        NativeWorkbenchActivity activity=launch(null);OfflineRuntime runtime=ready(activity);JSONObject row=websiteRemarkRow("网页保留原文",1,false);String key=row.getString("entity_id");applyWebsiteRemark(runtime,row);
        runtime.local.submit(()->{JSONObject state=runtime.repository.snapshot();new xyz.haoduoyu.personal.offline.LocalFeatureRepository(runtime.repository).saveTodoRemark(new xyz.haoduoyu.personal.offline.TodoRemarks.Draft(key,beijingToday(),state.getString("account_id"),state.getString("scope_id"),0,"本机保留原文"));return null;}).get(5,TimeUnit.SECONDS);
        applyWebsiteRemark(runtime,websiteRemarkRow(null,2,true));assertEquals(0,recordAdapter(field(activity,"list",WorkbenchList.class)).getCount());
        applyWebsiteRemark(runtime,websiteRemarkRow("网页恢复原文",3,false));WorkbenchList list=field(activity,"list",WorkbenchList.class);assertEquals(1,recordAdapter(list).getCount());String visible=viewText(recordAdapter(list).getView(0,null,list));assertTrue(visible.contains("网页恢复原文"));assertTrue(visible.contains("本机保留原文"));
    }
    @Test public void websiteTodoFeaturesSettingsEntryKeepsSelectedDateAndNeverChangesLocalCatalog()throws Exception {
        NativeWorkbenchActivity activity=launch(null);OfflineRuntime runtime=ready(activity);String before=new xyz.haoduoyu.personal.offline.LocalFeatureRepository(runtime.repository).snapshot().toString();
        field(activity,"settingsButton",Button.class).performClick();clickSettingsAction(activity,NativeSettingsSheet.WEBSITE_TODO_FEATURES);
        android.content.Intent intent=Shadows.shadowOf(activity).getNextStartedActivity();assertNotNull(intent);assertEquals("xyz.haoduoyu.personal.modules.TodoFeaturesActivity",intent.getComponent().getClassName());assertEquals(field(activity,"date",String.class),intent.getStringExtra("date"));
        assertEquals(before,new xyz.haoduoyu.personal.offline.LocalFeatureRepository(runtime.repository).snapshot().toString());assertNull(Shadows.shadowOf(activity).getNextStartedActivity());
    }
    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE) @Config(sdk=35,qualifiers="w360dp-h800dp-port-mdpi")
    public void rendersWebsiteAndNativeRemarksAsSeparateSources()throws Exception {
        NativeWorkbenchActivity activity=launch(null);OfflineRuntime runtime=ready(activity);JSONObject row=websiteRemarkRow("已核对网页上的材料，明天继续补充。",1,false);String key=row.getString("entity_id");applyWebsiteRemark(runtime,row);
        runtime.local.submit(()->{JSONObject state=runtime.repository.snapshot();new xyz.haoduoyu.personal.offline.LocalFeatureRepository(runtime.repository).saveTodoRemark(new xyz.haoduoyu.personal.offline.TodoRemarks.Draft(key,beijingToday(),state.getString("account_id"),state.getString("scope_id"),0,"这一份说明只留在手机，不覆盖网页。"));return null;}).get(5,TimeUnit.SECONDS);runtime.changed();drain(runtime);
        workbenchRoot(activity).dispatchApplyWindowInsets(new WindowInsets.Builder().setInsets(WindowInsets.Type.systemBars()|WindowInsets.Type.displayCutout()|WindowInsets.Type.ime(),Insets.NONE).build());
        measureWorkbench(activity,360,800);assertNoHorizontalOverflow(workbenchRoot(activity));writeNativeScreenshot(activity,"native-release17-website-and-local-remarks-360x800.png",360,800);
        measureWorkbench(activity,320,740);assertNoHorizontalOverflow(workbenchRoot(activity));writeNativeScreenshot(activity,"native-release17-website-and-local-remarks-320x740.png",320,740);assertEquals(0,webViews(workbenchRoot(activity)));
    }

    private static void writeRemarkEditorScreenshot(AlertDialog dialog,String name,int width,int height)throws Exception {
        dialog.getWindow().setLayout(width,ViewGroup.LayoutParams.WRAP_CONTENT);
        View decor=dialog.getWindow().getDecorView();decor.measure(View.MeasureSpec.makeMeasureSpec(width,View.MeasureSpec.EXACTLY),View.MeasureSpec.makeMeasureSpec(height,View.MeasureSpec.AT_MOST));decor.layout(0,0,decor.getMeasuredWidth(),decor.getMeasuredHeight());assertEquals(width,decor.getMeasuredWidth());assertNoHorizontalOverflow(decor);
        Bitmap bitmap=Bitmap.createBitmap(decor.getMeasuredWidth(),decor.getMeasuredHeight(),Bitmap.Config.ARGB_8888);decor.draw(new Canvas(bitmap));
        File directory=new File(System.getProperty("native.workbench.screenshotDir","../../../validation/native-r26-current-renders"));assertTrue(directory.isDirectory()||directory.mkdirs());File file=new File(directory,name);try(FileOutputStream output=new FileOutputStream(file)){assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG,100,output));}bitmap.recycle();assertTrue(file.length()>1024);
        JSONObject receipt=new JSONObject().put("image",name).put("renderer","Robolectric 4.14.1 GraphicsMode.NATIVE / Android AlertDialog decor.draw and Skia").put("api",android.os.Build.VERSION.SDK_INT).put("width",decor.getMeasuredWidth()).put("height",decor.getMeasuredHeight()).put("viewport_limit_width",width).put("viewport_limit_height",height).put("synthetic_data_only",true).put("actual_device_acceptance",false).put("viewport","Actual native modal decor only, measured within the stated phone viewport; no cropping or HTML mockup.");Files.write(new File(directory,name+".json").toPath(),(receipt.toString(2)+"\n").getBytes(StandardCharsets.UTF_8));
    }

    private static String remarkFixture(OfflineRuntime runtime,String text)throws Exception{return runtime.local.submit(()->runtime.repository.create("todo",null,beijingToday(),new JSONObject().put("text",text))).get(5,TimeUnit.SECONDS);}
    private static AlertDialog openRemark(NativeWorkbenchActivity activity,String todo,String action)throws Exception {
        recordAction(field(activity,"list",WorkbenchList.class),"记录操作："+todo).performClick();AlertDialog menu=ShadowAlertDialog.getLatestAlertDialog();int index=labelIndex(menu,action);menu.getListView().performItemClick(null,index,index);Shadows.shadowOf(Looper.getMainLooper()).idle();AlertDialog editor=ShadowAlertDialog.getLatestAlertDialog();assertTrue(editor.isShowing());assertNotNull(remarkInput(editor));return editor;
    }
    private static EditText remarkInput(AlertDialog editor){EditText input=editor.getWindow().getDecorView().findViewWithTag("todo-remark-input");assertNotNull("Remark native editor missing",input);return input;}
    private static SqliteStateStore repositoryStore(OfflineRuntime runtime)throws Exception{Field field=LocalRepository.class.getDeclaredField("store");field.setAccessible(true);return (SqliteStateStore)field.get(runtime.repository);}

    private static NativeNotesPanel notes(NativeWorkbenchActivity activity)throws Exception{return field(activity,"nativeNotes",NativeNotesPanel.class);}
    private static NativeNotesPanel openNotes(NativeWorkbenchActivity activity,String category)throws Exception{
        button(activity,"碎碎念").performClick();NativeNotesPanel notes=notes(activity);await("Notes page not shown",()->notes.getVisibility()==View.VISIBLE);
        if ("work".equals(category)) openLegacyNoteContext(activity, category);
        assertEquals("碎碎念", field(activity, "heading", TextView.class).getText().toString());
        return notes;
    }
    private static void openLegacyNoteContext(NativeWorkbenchActivity activity, String category) throws Exception {
        String date = field(activity, "date", String.class);
        activity.onNewIntent(new Intent(activity, NativeWorkbenchActivity.class)
                .putExtra("open_note_category", category).putExtra("open_note_date", date));
        NativeNotesPanel notes = notes(activity);
        await("Legacy note context not restored", () -> category.equals(field(notes, "category", String.class)));
    }
    private static void advanceNotesSave(){Shadows.shadowOf(Looper.getMainLooper()).idleFor(401,TimeUnit.MILLISECONDS);}
    private static void installLocalLabels(OfflineRuntime runtime,boolean archiveLife)throws Exception{
        runtime.local.submit(()->{xyz.haoduoyu.personal.offline.LocalFeatureRepository features=new xyz.haoduoyu.personal.offline.LocalFeatureRepository(runtime.repository);features.createLabel("旅行");if(archiveLife)features.archiveLabel("生活");return null;}).get(5,TimeUnit.SECONDS);runtime.changed();
    }
    private static int labelIndex(AlertDialog dialog,String label){for(int i=0;i<dialog.getListView().getAdapter().getCount();i++)if(label.equals(dialog.getListView().getAdapter().getItem(i).toString()))return i;throw new AssertionError("Missing label option "+label);}
    /** AlertController applies its initial checked array while its real adapter binds visible rows. */
    private static void materializeChoices(AlertDialog dialog){
        Shadows.shadowOf(Looper.getMainLooper()).idle();ListView choices=dialog.getListView();int width=Math.max(320,dialog.getContext().getResources().getDisplayMetrics().widthPixels);int height=Math.round(600*dialog.getContext().getResources().getDisplayMetrics().density);
        choices.measure(View.MeasureSpec.makeMeasureSpec(width,View.MeasureSpec.EXACTLY),View.MeasureSpec.makeMeasureSpec(height,View.MeasureSpec.AT_MOST));choices.layout(0,0,choices.getMeasuredWidth(),choices.getMeasuredHeight());Shadows.shadowOf(Looper.getMainLooper()).idle();
    }
    private static void selectLabel(AlertDialog dialog,String label,boolean selected){int index=labelIndex(dialog,label);if(dialog.getListView().isItemChecked(index)!=selected)dialog.getListView().performItemClick(null,index,index);}
    private static EditText findEditor(View view){if(view instanceof EditText)return (EditText)view;if(view instanceof ViewGroup)for(int i=0;i<((ViewGroup)view).getChildCount();i++){EditText found=findEditor(((ViewGroup)view).getChildAt(i));if(found!=null)return found;}return null;}

    private static Button saveButton(NativeWorkbenchActivity activity) throws Exception {return field(activity,"save",Button.class);}
    private static View settingsView(NativeWorkbenchActivity activity){
        try{NativeSettingsSheet sheet=field(activity,"settingsSheet",NativeSettingsSheet.class);
        assertNotNull("Expected real native settings",sheet);assertTrue(sheet.isShowing());
        return field(sheet,"dialog",android.app.Dialog.class).getWindow().getDecorView();}catch(Exception failure){throw new AssertionError(failure);}
    }
    private static void openTodoSettings(NativeWorkbenchActivity activity) {
        button(activity, "设置").performClick();
        View home = settingsView(activity);
        assertNull(home.findViewWithTag(NativeSettingsSheet.ACTION_TAG + NativeSettingsSheet.COMPLETED_MODE));
        View entry = home.findViewWithTag("native_settings_page_todo");
        assertNotNull(entry);
        assertTrue(entry.performClick());
    }
    private static void closeTodoSettings(NativeWorkbenchActivity activity) throws Exception {
        NativeSettingsSheet sheet = field(activity, "settingsSheet", NativeSettingsSheet.class);
        assertTrue(sheet.handleBack());
        assertTrue(sheet.isShowing());
        assertTrue(sheet.handleBack());
        assertFalse(sheet.isShowing());
    }

    private static boolean clickSettingsAction(NativeWorkbenchActivity activity,int id){
        View root=settingsView(activity);View action=root.findViewWithTag(NativeSettingsSheet.ACTION_TAG+id);
        if(action==null){String group=(id==0||id==1||id==2||id==16)?"sync":(id==3||id==5||id==7||id==11)?"recovery":(id==4||id==9||id==10||id==12||id==101)?"backup":"tools";
            View category=root.findViewWithTag("native_settings_page_"+group);assertNotNull("Missing settings group "+group,category);assertTrue(category.performClick());
            action=root.findViewWithTag(NativeSettingsSheet.ACTION_TAG+id);
        }
        assertNotNull("Missing functional settings control "+id,action);return action.performClick();
    }
    private static void openDaily(NativeWorkbenchActivity activity){assertTrue(button(activity,"今日").performClick());}
    private static Button dateAction(NativeWorkbenchActivity activity,String label)throws Exception{
        field(activity,"dateButton",Button.class).performClick();
        Button action=findButton(field(activity,"dateSheet",android.app.Dialog.class).getWindow().getDecorView(),label);
        assertNotNull(action);return action;
    }
    private static void expandCompleted(NativeWorkbenchActivity activity) throws Exception {
        Button fold=field(activity,"completedToggle",Button.class);
        await("Completed section is missing",()->fold.getVisibility()==View.VISIBLE && fold.getText().toString().contains("已完成"));
        fold.performClick();Shadows.shadowOf(Looper.getMainLooper()).idle();
    }
    private static void openFuture(NativeWorkbenchActivity activity){assertTrue(button(activity,"未来").performClick());}
    private static android.widget.ListAdapter recordAdapter(ListView list){android.widget.ListAdapter adapter=list.getAdapter();return adapter instanceof android.widget.HeaderViewListAdapter?((android.widget.HeaderViewListAdapter)adapter).getWrappedAdapter():adapter;}
    private static android.widget.ListAdapter recordAdapter(WorkbenchList list){ return list.records; }
    private static Button recordAction(WorkbenchList records,String description){
        for(int i=0;i<recordAdapter(records).getCount();i++){
            Button result=findAction(recordAdapter(records).getView(i,null,records),description);if(result!=null)return result;
        }
        return null;
    }
    private static void assertNativeIntent(NativeWorkbenchActivity activity,String component){
        Shadows.shadowOf(Looper.getMainLooper()).idle();
        Intent opened=Shadows.shadowOf(activity).getNextStartedActivity();assertNotNull(opened);
        assertNotNull(opened.getComponent());assertEquals(component,opened.getComponent().getClassName());
        assertNull("A native module must not use a web URI",opened.getData());assertNull(opened.getAction());
    }
    private static LinearLayout workbenchRoot(NativeWorkbenchActivity activity){
        return (LinearLayout)((ViewGroup)activity.findViewById(android.R.id.content)).getChildAt(0);
    }
    private static void measureWorkbench(NativeWorkbenchActivity activity,int widthDp,int heightDp){
        Shadows.shadowOf(Looper.getMainLooper()).idle();LinearLayout root=workbenchRoot(activity);
        float density=activity.getResources().getDisplayMetrics().density;
        int width=Math.round(widthDp*density),height=Math.round(heightDp*density);
        root.measure(View.MeasureSpec.makeMeasureSpec(width,View.MeasureSpec.EXACTLY),View.MeasureSpec.makeMeasureSpec(height,View.MeasureSpec.EXACTLY));
        root.layout(0,0,width,height);Shadows.shadowOf(Looper.getMainLooper()).idle();
    }
    private static void measureRow(View row,int width){
        row.measure(View.MeasureSpec.makeMeasureSpec(width,View.MeasureSpec.EXACTLY),View.MeasureSpec.makeMeasureSpec(0,View.MeasureSpec.UNSPECIFIED));
        row.layout(0,0,width,row.getMeasuredHeight());
    }
    private static EditText findFirstInput(View view){if(view instanceof EditText)return (EditText)view;if(view instanceof ViewGroup)for(int i=0;i<((ViewGroup)view).getChildCount();i++){EditText input=findFirstInput(((ViewGroup)view).getChildAt(i));if(input!=null)return input;}return null;}
    private static void touchNativeView(LinearLayout root,View target){
        android.graphics.Rect bounds=new android.graphics.Rect(0,0,target.getWidth(),target.getHeight());root.offsetDescendantRectToMyCoords(target,bounds);
        assertTrue("Native touch target must be inside the viewport",bounds.centerY()>=0&&bounds.centerY()<root.getHeight());long time=android.os.SystemClock.uptimeMillis();
        android.view.MotionEvent down=android.view.MotionEvent.obtain(time,time,android.view.MotionEvent.ACTION_DOWN,bounds.exactCenterX(),bounds.exactCenterY(),0),up=android.view.MotionEvent.obtain(time,time+16,android.view.MotionEvent.ACTION_UP,bounds.exactCenterX(),bounds.exactCenterY(),0);
        try{assertTrue(root.dispatchTouchEvent(down));assertTrue(root.dispatchTouchEvent(up));}finally{down.recycle();up.recycle();}Shadows.shadowOf(Looper.getMainLooper()).idle();
    }
    private static boolean isDescendant(View child,ViewGroup parent){for(android.view.ViewParent p=child.getParent();p!=null;p=p.getParent())if(p==parent)return true;return false;}
    private static void assertTouchTarget(View view){
        assertNotNull("Expected a native control",view);float density=view.getResources().getDisplayMetrics().density;
        assertTrue("Touch target too narrow: "+view.getContentDescription()+" "+view.getMeasuredWidth()/density+"dp",view.getMeasuredWidth()>=Math.round(44*density));
        assertTrue("Touch target too short: "+view.getContentDescription()+" "+view.getMeasuredHeight()/density+"dp",view.getMeasuredHeight()>=Math.round(44*density));
    }
    private static void assertNoHorizontalOverflow(View view){
        if(!(view instanceof ViewGroup))return;ViewGroup group=(ViewGroup)view;
        for(int i=0;i<group.getChildCount();i++){
            View child=group.getChildAt(i);if(child.getVisibility()==View.GONE)continue;
            assertTrue("Native child extends left of its parent: "+child.getClass().getSimpleName(),child.getLeft()>=0);
            assertTrue("Native child extends right of its parent: "+child.getClass().getSimpleName(),child.getRight()<=group.getMeasuredWidth());
            assertNoHorizontalOverflow(child);
        }
    }
    private static void writeNativeScreenshot(NativeWorkbenchActivity activity,String name,int width,int height)throws Exception{
        LinearLayout root=workbenchRoot(activity);assertEquals(width,root.getMeasuredWidth());assertEquals(height,root.getMeasuredHeight());
        Bitmap bitmap=Bitmap.createBitmap(width,height,Bitmap.Config.ARGB_8888);root.draw(new Canvas(bitmap));
        assertTrue("Real native rendering must contain the warm shell, not a blank bitmap",bitmap.getPixel(width/2,10)!=Color.TRANSPARENT);
        File directory=new File(System.getProperty("native.workbench.screenshotDir","../../../validation/native-r26-current-renders"));
        assertTrue(directory.isDirectory()||directory.mkdirs());File file=new File(directory,name);
        try(FileOutputStream output=new FileOutputStream(file)){assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG,100,output));}
        bitmap.recycle();assertTrue(file.length()>1024);
        JSONObject receipt=new JSONObject().put("image",name).put("renderer","Robolectric 4.14.1 GraphicsMode.NATIVE / Android native View.draw and Skia")
                .put("api",android.os.Build.VERSION.SDK_INT).put("width",width).put("height",height).put("synthetic_data_only",true)
                .put("visual_basis","Current r26 native layout: verified 3.0.2 native header and user-confirmed completed-mode setting placement; other historical 3.0.2 webpage layout and pixels unverified").put("webview_count",webViews(root)).put("actual_device_acceptance",false).put("theme","Theme.Material.Light.NoActionBar, production AppTheme framework parent").put("viewport","App content only; system-bar, cutout and IME insets explicitly zero. No image cropping.").put("root_padding_top",root.getPaddingTop()).put("action_bar_present",activity.getActionBar()!=null).put("attached_root_system_bars_top",root.getRootWindowInsets()==null?JSONObject.NULL:root.getRootWindowInsets().getInsets(WindowInsets.Type.systemBars()).top).put("content_parent",root.getParent().getClass().getName()).put("limitation","Cloud framework render only; no emulator, physical phone, real IME or OPPO acceptance exercised.");
        Files.write(new File(directory,name+".json").toPath(),(receipt.toString(2)+"\n").getBytes(StandardCharsets.UTF_8));
    }

    private NativeWorkbenchActivity launch(Bundle state) {
        return launch(state,null);
    }
    NativeWorkbenchActivity launch(Bundle state,Intent intent) {
        long started = hostMillis();
        System.err.println("[native-startup] launch begin hostUptimeMs=" + started);
        controller = intent==null?Robolectric.buildActivity(NativeWorkbenchActivity.class):Robolectric.buildActivity(NativeWorkbenchActivity.class,intent);
        // manifest=--none is deliberate in this JVM harness. Apply the real AppTheme's
        // framework parent before onCreate so Android does not reserve a host ActionBar.
        controller.get().setTheme(R.style.AppTheme);
        if (state == null) controller.create().start().resume().visible();
        else controller.create(state).start().restoreInstanceState(state).resume().visible();
        System.err.println("[native-startup] launch returned hostElapsedMs=" + (hostMillis() - started));
        return controller.get();
    }
    private void destroy(Bundle saved) throws Exception {
        NativeWorkbenchActivity activity = controller.get();
        controller.pause();
        if (saved != null) controller.saveInstanceState(saved);
        controller.stop().destroy(); controller = null;
        assertTrue(field(activity, "startupAndLogin", ExecutorService.class).awaitTermination(5, TimeUnit.SECONDS));
    }
    static OfflineRuntime ready(NativeWorkbenchActivity activity) throws Exception {
        long started = hostMillis();
        System.err.println("[native-startup] ready begin hostUptimeMs=" + started);
        try {
            await("Local startup did not complete", () -> field(activity, "runtime", OfflineRuntime.class) != null
                    && field(activity, "save", Button.class).isEnabled());
        } catch (AssertionError failure) {
            System.err.println("[native-startup] ready failed hostElapsedMs=" + (hostMillis() - started));
            System.err.println(startupDiagnostics(activity));
            throw failure;
        }
        System.err.println("[native-startup] ready complete hostElapsedMs=" + (hostMillis() - started));
        return field(activity, "runtime", OfflineRuntime.class);
    }
    /** Host JVM uptime remains separate from Android's controllable test clock. */
    private static long hostMillis() { return java.util.concurrent.TimeUnit.NANOSECONDS.toMillis(System.nanoTime()); }
    private static String startupDiagnostics(NativeWorkbenchActivity activity) {
        StringBuilder details = new StringBuilder("[native-startup] failure diagnostics\n");
        try {
            details.append("status=").append(field(activity, "status", android.widget.TextView.class).getText()).append('\n');
            details.append("activityRuntimePresent=").append(field(activity, "runtime", OfflineRuntime.class) != null)
                    .append(" singletonPresent=").append(singleton() != null)
                    .append(" saveEnabled=").append(field(activity, "save", Button.class).isEnabled()).append('\n');
            ExecutorService startup = field(activity, "startupAndLogin", ExecutorService.class);
            details.append("startupExecutor=").append(startup.getClass().getName())
                    .append(" shutdown=").append(startup.isShutdown()).append(" terminated=").append(startup.isTerminated()).append('\n');
            OfflineRuntime runtime = singleton();
            if (runtime != null) {
                details.append("localExecutorShutdown=").append(runtime.local.isShutdown())
                        .append(" localExecutorTerminated=").append(runtime.local.isTerminated()).append('\n');
            }
            java.io.File db = activity.getApplicationContext().getDatabasePath("haoduoyu-offline.db");
            for (String suffix : new String[]{"", "-journal", "-wal", "-shm"}) {
                java.io.File path = new java.io.File(db.getAbsolutePath() + suffix);
                details.append("databasePath=").append(path.getAbsolutePath()).append(" chars=")
                        .append(path.getAbsolutePath().length()).append(" exists=").append(path.exists()).append('\n');
            }
            details.append("javaIoTmpdir=").append(System.getProperty("java.io.tmpdir")).append('\n');
            for (java.util.Map.Entry<Thread, StackTraceElement[]> entry : Thread.getAllStackTraces().entrySet()) {
                boolean relevant = false;
                for (StackTraceElement frame : entry.getValue()) {
                    String owner = frame.getClassName();
                    if (owner.startsWith("xyz.haoduoyu.personal.") || owner.startsWith("org.robolectric.nativeruntime.")
                            || owner.contains("SQLite") || owner.contains("NativeRuntimeLoader")) { relevant = true; break; }
                }
                if (!relevant) continue;
                details.append("thread=").append(entry.getKey().getName()).append(" state=").append(entry.getKey().getState()).append('\n');
                for (StackTraceElement frame : entry.getValue()) details.append("  at ").append(frame).append('\n');
            }
        } catch (Exception diagnosticFailure) {
            details.append("diagnosticFailure=").append(diagnosticFailure.getClass().getName()).append(':')
                    .append(diagnosticFailure.getMessage()).append('\n');
        }
        return details.toString();
    }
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
        drain(runtime);runtime.local.shutdown();ExecutorService network=field(runtime,"network",ExecutorService.class);network.shutdown();
        if(!runtime.local.awaitTermination(5,TimeUnit.SECONDS))runtime.local.shutdownNow();
        if(!network.awaitTermination(5,TimeUnit.SECONDS))network.shutdownNow();
        Field store=LocalRepository.class.getDeclaredField("store");store.setAccessible(true);((SqliteStateStore)store.get(runtime.repository)).close();
    }
    private static Field runtimeField(String name) throws Exception {Field f=OfflineRuntime.class.getDeclaredField(name);f.setAccessible(true);return f;}
    private static OfflineRuntime singleton() throws Exception {return (OfflineRuntime)runtimeField("instance").get(null);}
    private static <T> T field(Object target,String name,Class<T> type)throws Exception {Field f=target.getClass().getDeclaredField(name);f.setAccessible(true);return type.cast(f.get(target));}
    private static List<JSONObject> sourceRows(JSONObject state,String source)throws Exception {List<JSONObject> result=new ArrayList<>();JSONObject entities=state.getJSONObject("entities");for(java.util.Iterator<String> it=entities.keys();it.hasNext();){JSONObject row=entities.getJSONObject(it.next()).getJSONObject("local");if(source.equals(row.optString("source")))result.add(row);}return result;}
    private static boolean deleted(JSONObject row){return !row.isNull("deleted_at")&&!row.optString("deleted_at").isEmpty()||row.optBoolean("remote_missing");}
    private static Button button(NativeWorkbenchActivity activity,String label){Button result=findButton(activity.getWindow().getDecorView(),label);if(result==null)try{result=findButton(field(activity,"pageHeader",LinearLayout.class),label);}catch(Exception missingHeader){throw new AssertionError(missingHeader);}assertNotNull("Native button missing: "+label,result);return result;}
    private static Button findButton(View view,String label){if(view instanceof Button&&(label.contentEquals(((Button)view).getText())||label.contentEquals(view.getContentDescription()==null?"":view.getContentDescription())))return (Button)view;if(view instanceof ViewGroup)for(int i=0;i<((ViewGroup)view).getChildCount();i++){Button found=findButton(((ViewGroup)view).getChildAt(i),label);if(found!=null)return found;}return null;}
    private static int webViews(View view){int count=view instanceof WebView?1:0;if(view instanceof ViewGroup)for(int i=0;i<((ViewGroup)view).getChildCount();i++)count+=webViews(((ViewGroup)view).getChildAt(i));return count;}
    private static Button findAction(View view,String description){if(view instanceof Button&&view.getContentDescription()!=null&&view.getContentDescription().toString().contains(description))return (Button)view;if(view instanceof ViewGroup)for(int i=0;i<((ViewGroup)view).getChildCount();i++){Button result=findAction(((ViewGroup)view).getChildAt(i),description);if(result!=null)return result;}return null;}
    private static String viewText(View view){StringBuilder text=new StringBuilder();if(view instanceof android.widget.TextView)text.append(((android.widget.TextView)view).getText()).append('\n');if(view instanceof ViewGroup)for(int i=0;i<((ViewGroup)view).getChildCount();i++)text.append(viewText(((ViewGroup)view).getChildAt(i)));return text.toString();}
    private static TextView findExactText(View view,String value){if(view instanceof TextView&&value.contentEquals(((TextView)view).getText()))return (TextView)view;if(view instanceof ViewGroup)for(int i=0;i<((ViewGroup)view).getChildCount();i++){TextView found=findExactText(((ViewGroup)view).getChildAt(i),value);if(found!=null)return found;}return null;}
}
