package xyz.haoduoyu.personal.offline;

import android.app.AlertDialog;
import android.app.job.JobInfo;
import android.app.job.JobScheduler;
import android.content.ComponentName;
import android.content.Context;
import android.net.ConnectivityManager;
import android.os.Looper;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.EditText;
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
import org.robolectric.shadows.ShadowAlertDialog;
import xyz.haoduoyu.personal.NativeWorkbenchActivity;
import xyz.haoduoyu.personal.NativeSettingsSheet;
import java.io.IOException;
import java.lang.reflect.Field;
import java.net.Proxy;
import java.net.ProxySelector;
import java.net.SocketAddress;
import java.net.URI;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Supplier;
import static org.junit.Assert.*;

/** Real SQLite and native widgets, with every transport replaced by a synthetic fixture. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 28)
@LooperMode(LooperMode.Mode.PAUSED)
@SQLiteMode(SQLiteMode.Mode.NATIVE)
public final class OfflineRuntimeLocalFirstTest {
    private static final String SCOPE = "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa";
    private Context context;
    private OfflineRuntime runtime;
    private ActivityController<NativeWorkbenchActivity> activity;
    private Object previousFactory;
    private ProxySelector previousProxy;
    private final List<String> requests = new CopyOnWriteArrayList<>();
    private final List<URI> escaped = new CopyOnWriteArrayList<>();
    private ApiClient.Transport responder = (method, path, body) -> {
        throw new IOException("Synthetic offline: no production transport permitted");
    };

    @Before public void isolate() throws Exception {
        context = RuntimeEnvironment.getApplication();
        assertFalse(OfflineRuntime.isInitialized());
        previousFactory = field(OfflineRuntime.class, "transportFactory").get(null);
        Supplier<ApiClient.Transport> synthetic = () -> (method, path, body) -> {
            requests.add(method + " " + path);
            return responder.send(method, path, body);
        };
        field(OfflineRuntime.class, "transportFactory").set(null, synthetic);
        previousProxy = ProxySelector.getDefault();
        ProxySelector.setDefault(new ProxySelector() {
            @Override public List<Proxy> select(URI uri) {
                escaped.add(uri);
                throw new SecurityException("Real network forbidden by local-first regression");
            }
            @Override public void connectFailed(URI uri, SocketAddress target, IOException problem) { }
        });
        // Complete host-only framework/JNI initialization before asynchronous Activity setup.
        new JobInfo.Builder(1, new ComponentName(context, SyncJobService.class))
                .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY);
        org.robolectric.nativeruntime.DefaultNativeRuntimeLoader.injectAndLoad();
        jobs().cancelAll();
    }

    @After public void close() throws Exception {
        try {
            destroyActivity();
            if (runtime != null) stopRuntime();
            jobs().cancelAll();
            Shadows.shadowOf(Looper.getMainLooper()).idle();
            assertTrue("No request may escape the synthetic transport", escaped.isEmpty());
        } finally {
            field(OfflineRuntime.class, "transportFactory").set(null, previousFactory);
            ProxySelector.setDefault(previousProxy);
        }
    }

    @Test public void freshNativeStartupSaveResumeAndRestartUseZeroRequestsAndZeroSyncJobs() throws Exception {
        NativeWorkbenchActivity screen = launch();
        member(screen, "composer", EditText.class).setText("独立本机记录，重启后仍然保留");
        assertTrue(member(screen, "save", Button.class).performClick());
        await(() -> runtime.repository.snapshot().getJSONArray("operations").length() == 1
                && member(screen, "save", Button.class).isEnabled());
        runtime.local.submit(() -> { runtime.repository.setDraft("keep-local", "本机草稿"); return null; }).get(5, TimeUnit.SECONDS);
        activity.pause().resume();
        drain();
        JSONObject before = runtime.repository.snapshot();
        assertEntirelyLocal(before);
        assertTrue(before.getJSONObject("drafts").has("keep-local"));
        destroyActivity();
        stopRuntime();
        launch();
        drain();
        JSONObject after = runtime.repository.snapshot();
        assertEntirelyLocal(after);
        assertTrue(JsonUtil.equal(before.getJSONObject("entities"), after.getJSONObject("entities")));
        assertTrue(JsonUtil.equal(before.getJSONArray("operations"), after.getJSONArray("operations")));
        assertEquals("本机草稿", runtime.repository.draft("keep-local"));
    }

    @Test public void unconfiguredReconnectAndStaleJobPreserveFrozenQueueDraftsAndLocalStatus() throws Exception {
        runtime = OfflineRuntime.get(context);
        String key = createNote(runtime.repository, "只存在本机的正文");
        runtime.repository.setDraft("retained", "不能改动的草稿");
        String operation = runtime.repository.snapshot().getJSONArray("operations").getJSONObject(0).getString("op_id");
        runtime.repository.freezeOperation(operation, new JSONObject().put("method", "PUT")
                .put("path", "/api/v1/note-entries/" + key.substring(key.indexOf(':') + 1))
                .put("body", new JSONObject().put("save_id", operation).put("text", "原始冻结正文")));
        JSONObject before = runtime.repository.snapshot();
        runtime.requestSync();
        reconnect();
        AtomicBoolean finished = new AtomicBoolean();
        runtime.runJob(() -> finished.set(true)).get(5, TimeUnit.SECONDS);
        drain();
        assertTrue(finished.get());
        assertEntirelyLocal(runtime.repository.snapshot());
        assertTrue(JsonUtil.equal(before, runtime.repository.snapshot()));
        assertTrue(JsonUtil.equal(before, store(runtime.repository).read()));
    }

    @Test public void explicitOfflineDiscoveryDoesNotOptFutureBackgroundWorkIntoAnUnboundTarget() throws Exception {
        runtime = OfflineRuntime.get(context);
        createNote(runtime.repository, "尚未授权公开上传");
        JSONObject queued = runtime.repository.snapshot();
        runtime.requestSyncExplicit();
        drain();
        assertEquals(Collections.singletonList("GET /api/v1/auth/me"), requests);
        assertTrue(jobs().getAllPendingJobs().isEmpty());
        assertEquals("", runtime.repository.snapshot().getString("account_id"));
        assertEquals(0, runtime.repository.workspace().length());
        assertTrue(JsonUtil.equal(queued.getJSONArray("operations"), runtime.repository.snapshot().getJSONArray("operations")));
        runtime.repository.status("local", "允许本机继续记录", 0);
        requests.clear();
        runtime.requestSync();
        reconnect();
        runtime.runJob(() -> { }).get(5, TimeUnit.SECONDS);
        drain();
        assertTrue(requests.isEmpty());
        assertTrue(jobs().getAllPendingJobs().isEmpty());
    }

    @Test public void explicitDiscoveryDownloadsWithoutUploadingAndExistingConsentStillControlsWrites() throws Exception {
        SyncEngineTest.Server server = new SyncEngineTest.Server();
        responder = server;
        runtime = OfflineRuntime.get(context);
        createNote(runtime.repository, "只有另行同意当前目标后才能上传");
        JSONObject queue = runtime.repository.snapshot().getJSONArray("operations").getJSONObject(0);
        runtime.requestSyncExplicit();
        drain();
        assertTrue(requests.contains("GET /api/v1/auth/me"));
        assertTrue(requests.stream().allMatch(value -> value.startsWith("GET ")));
        assertFalse(runtime.repository.workspace().getBoolean("upload_consented"));
        assertEquals("public_consent_required", runtime.repository.snapshot().getJSONObject("status").getString("code"));
        assertEquals(0, server.puts);
        assertTrue(JsonUtil.equal(queue, runtime.repository.snapshot().getJSONArray("operations").getJSONObject(0)));
        assertNotNull(jobs().getPendingJob(27260));
        runtime.repository.consentPublicUpload(ApiClient.ORIGIN, SCOPE);
        runtime.requestSync();
        drain();
        assertEquals(1, server.puts);
        assertEquals(0, runtime.repository.snapshot().getJSONArray("operations").length());
        assertTrue(runtime.repository.workspace().getBoolean("upload_consented"));
    }

    @Test public void immediateSyncMenuIsTheExplicitDiscoveryPathForAFreshDatabase() throws Exception {
        NativeWorkbenchActivity screen = launch();
        assertTrue(requests.isEmpty());
        clickSettings(screen);
        assertTrue(clickSettingsAction(screen,0));
        drain();
        assertEquals(Collections.singletonList("GET /api/v1/auth/me"), requests);
    }

    @Test public void workspaceVerificationDialogWaitsForAnExplicitDiscoveryClick() throws Exception {
        NativeWorkbenchActivity screen = launch();
        clickSettings(screen);
        assertTrue(clickSettingsAction(screen,1));
        AlertDialog dialog = ShadowAlertDialog.getLatestAlertDialog();
        assertEquals("联网核实", dialog.getButton(AlertDialog.BUTTON_POSITIVE).getText().toString());
        assertTrue(requests.isEmpty());
        assertTrue(dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick());
        Shadows.shadowOf(Looper.getMainLooper()).idle();
        drain();
        assertEquals(Collections.singletonList("GET /api/v1/auth/me"), requests);
        assertTrue(jobs().getAllPendingJobs().isEmpty());
    }

    @Test public void configuredPausedWorkspaceRetainsReconnectAndScheduledJobReads() throws Exception {
        seed(repository -> {
            repository.discoverPublicTarget(ApiClient.ORIGIN, SCOPE);
            repository.consentPublicUpload(ApiClient.ORIGIN, SCOPE);
            repository.pausePublicUpload();
            createNote(repository, "暂停上传不能丢失队列");
        });
        runtime = OfflineRuntime.get(context);
        JSONObject before = runtime.repository.snapshot();
        assertNotNull(jobs().getPendingJob(27260));
        reconnect();
        drain();
        assertEquals(Collections.singletonList("GET /api/v1/auth/me"), requests);
        assertNotNull(jobs().getPendingJob(27261));
        assertFalse(runtime.repository.workspace().getBoolean("upload_consented"));
        assertTrue(JsonUtil.equal(before.getJSONArray("operations"), runtime.repository.snapshot().getJSONArray("operations")));
        runtime.repository.status("local", "仅解除测试重试时钟", 0);
        requests.clear();
        AtomicBoolean finished = new AtomicBoolean();
        runtime.runJob(() -> finished.set(true)).get(5, TimeUnit.SECONDS);
        drain();
        assertTrue(finished.get());
        assertEquals(Collections.singletonList("GET /api/v1/auth/me"), requests);
        assertTrue(JsonUtil.equal(before.getJSONObject("workspace"), runtime.repository.workspace()));
    }

    @Test public void legacyBoundAccountWithoutWorkspaceKeepsItsSyncPathWithoutRebindingPrivateData() throws Exception {
        seed(repository -> {
            repository.bindAccount("legacy-private-owner");
            repository.bindScope(SCOPE);
            createNote(repository, "旧账号本机正文");
        });
        removeLegacyWorkspace();
        responder = new SyncEngineTest.Server();
        runtime = OfflineRuntime.get(context);
        JSONObject before = runtime.repository.snapshot();
        assertFalse(before.has("workspace"));
        assertNotNull(jobs().getPendingJob(27260));
        runtime.requestSync();
        drain();
        assertTrue(requests.contains("GET /api/v1/auth/me"));
        assertTrue(requests.stream().allMatch(value -> value.startsWith("GET ")));
        assertEquals("legacy-private-owner", runtime.repository.snapshot().getString("account_id"));
        assertEquals(SCOPE, runtime.repository.snapshot().getString("scope_id"));
        assertFalse(runtime.repository.snapshot().has("workspace"));
        assertEquals("identity_not_supported", runtime.repository.snapshot().getJSONObject("status").getString("code"));
        assertTrue(JsonUtil.equal(before.getJSONArray("operations"), runtime.repository.snapshot().getJSONArray("operations")));
    }

    @Test public void legacyAccountOnlyBindingStillSchedulesItsExistingSyncPolicy() throws Exception {
        seed(repository -> {
            repository.bindAccount("legacy-account-without-scope");
            createNote(repository, "旧账号绑定但尚未记录范围");
        });
        removeLegacyWorkspace();
        runtime = OfflineRuntime.get(context);
        JSONObject queue = runtime.repository.snapshot().getJSONArray("operations").getJSONObject(0);
        assertNotNull(jobs().getPendingJob(27260));
        runtime.requestSync();
        drain();
        assertEquals(Collections.singletonList("GET /api/v1/auth/me"), requests);
        assertEquals("legacy-account-without-scope", runtime.repository.snapshot().getString("account_id"));
        assertEquals("", runtime.repository.snapshot().getString("scope_id"));
        assertTrue(JsonUtil.equal(queue, runtime.repository.snapshot().getJSONArray("operations").getJSONObject(0)));
    }

    @Test public void upgradedUnboundDatabaseWithoutWorkspaceRemainsLocalDespiteItsPendingData() throws Exception {
        seed(repository -> {
            createNote(repository, "旧版未绑定的本机正文");
            repository.setDraft("legacy-draft", "旧版草稿");
        });
        removeLegacyWorkspace();
        runtime = OfflineRuntime.get(context);
        JSONObject before = runtime.repository.snapshot();
        runtime.requestSync();
        reconnect();
        runtime.runJob(() -> { }).get(5, TimeUnit.SECONDS);
        drain();
        assertEntirelyLocal(runtime.repository.snapshot());
        assertFalse(runtime.repository.snapshot().has("workspace"));
        assertTrue(JsonUtil.equal(before, runtime.repository.snapshot()));
    }

    @Test public void legacyScopeOnlyBindingStillCountsAsConfiguredWithoutInventingAnAccount() throws Exception {
        seed(repository -> repository.bindScope(SCOPE));
        removeLegacyWorkspace();
        runtime = OfflineRuntime.get(context);
        assertNotNull(jobs().getPendingJob(27260));
        reconnect();
        drain();
        assertEquals(Collections.singletonList("GET /api/v1/auth/me"), requests);
        assertEquals("", runtime.repository.snapshot().getString("account_id"));
        assertEquals(SCOPE, runtime.repository.snapshot().getString("scope_id"));
    }

    @Test public void legacyPublicLabelWithoutWorkspaceRetainsItsOriginalReadOnlyMigrationGate() throws Exception {
        seed(repository -> {
            repository.bindAccount(ApiClient.PUBLIC_BUSINESS_ID);
            repository.bindScope(SCOPE);
            createNote(repository, "旧公共工作台排队正文");
        });
        removeLegacyWorkspace();
        responder = new SyncEngineTest.Server();
        runtime = OfflineRuntime.get(context);
        JSONObject queue = runtime.repository.snapshot().getJSONArray("operations").getJSONObject(0);
        runtime.requestSync();
        drain();
        assertEquals(LocalRepository.publicAccountId(ApiClient.ORIGIN, SCOPE), runtime.repository.snapshot().getString("account_id"));
        assertFalse(runtime.repository.workspace().getBoolean("upload_consented"));
        assertTrue(requests.stream().allMatch(value -> value.startsWith("GET ")));
        assertTrue(JsonUtil.equal(queue, runtime.repository.snapshot().getJSONArray("operations").getJSONObject(0)));
    }

    @Test public void configuredRetryAndLegacyOwnershipStillProtectTheOriginalFrozenRequest() throws Exception {
        seed(repository -> {
            repository.discoverPublicTarget(ApiClient.ORIGIN, SCOPE);
            repository.consentPublicUpload(ApiClient.ORIGIN, SCOPE);
            String key = createNote(repository, "原请求正文不变");
            String id = repository.snapshot().getJSONArray("operations").getJSONObject(0).getString("op_id");
            repository.freezeOperation(id, new JSONObject().put("identity_mode", "public").put("origin", ApiClient.ORIGIN)
                    .put("scope_id", SCOPE).put("account_id", repository.workspace().getString("account_id"))
                    .put("method", "PUT").put("path", "/api/v1/note-entries/" + key.substring(key.indexOf(':') + 1))
                    .put("body", new JSONObject().put("save_id", id).put("version", 0).put("text", "原始冻结正文")));
            repository.status("retry", "原服务端重试门槛", System.currentTimeMillis() + 60000);
        });
        runtime = OfflineRuntime.get(context);
        JSONObject before = runtime.repository.snapshot();
        runtime.requestSync();
        runtime.runJob(() -> { }).get(5, TimeUnit.SECONDS);
        drain();
        assertTrue(requests.isEmpty());
        assertNotNull(jobs().getPendingJob(27261));
        assertTrue(JsonUtil.equal(before, runtime.repository.snapshot()));
        runtime.repository.status("local", "仅解除测试重试时钟", 0);
        JSONObject available = runtime.repository.snapshot();
        assertTrue(LegacyMigrationCoordinator.OWNER.tryAcquire());
        try {
            runtime.requestSyncExplicit();
            runtime.runJob(() -> { }).get(5, TimeUnit.SECONDS);
            drain();
            assertTrue(requests.isEmpty());
            assertTrue(JsonUtil.equal(available, runtime.repository.snapshot()));
        } finally { LegacyMigrationCoordinator.OWNER.release(); }
    }

    @Test public void failedPolicyReadFailsClosedWithoutResetAndLocalEditsStillCommitAfterRecovery() throws Exception {
        seed(repository -> repository.discoverPublicTarget(ApiClient.ORIGIN, SCOPE));
        runtime = OfflineRuntime.get(context);
        jobs().cancelAll();
        JSONObject before = runtime.repository.snapshot();
        AtomicBoolean failOnce = new AtomicBoolean(true);
        JSONObject transientReadFailure = new JSONObject(before.toString()) {
            @Override public String toString() {
                if (failOnce.getAndSet(false)) throw new IllegalStateException("Synthetic scope policy read failure");
                return super.toString();
            }
        };
        field(LocalRepository.class, "state").set(runtime.repository, transientReadFailure);
        runtime.requestSyncExplicit();
        drain();
        assertTrue(requests.isEmpty());
        assertTrue(jobs().getAllPendingJobs().isEmpty());
        assertTrue(JsonUtil.equal(before, runtime.repository.snapshot()));
        assertTrue(JsonUtil.equal(before, store(runtime.repository).read()));
        runtime.local.submit(() -> { createNote(runtime.repository, "状态读取恢复后本机仍可保存"); return null; }).get(5, TimeUnit.SECONDS);
        assertEquals(1, runtime.repository.snapshot().getJSONArray("operations").length());
        assertTrue(requests.isEmpty());
    }

    @Test public void unreadablePolicyInAStaleJobStillFinishesWithoutNetworkOrRecoveryWork() throws Exception {
        runtime = OfflineRuntime.get(context);
        JSONObject before = runtime.repository.snapshot();
        JSONObject unreadable = new JSONObject(before.toString()) {
            @Override public String toString() { throw new IllegalStateException("Synthetic unreadable policy"); }
        };
        field(LocalRepository.class, "state").set(runtime.repository, unreadable);
        AtomicBoolean finished = new AtomicBoolean();
        try {
            runtime.runJob(() -> finished.set(true)).get(5, TimeUnit.SECONDS);
            Shadows.shadowOf(Looper.getMainLooper()).idle();
            assertTrue(finished.get());
            assertTrue(requests.isEmpty());
            assertTrue(jobs().getAllPendingJobs().isEmpty());
        } finally { field(LocalRepository.class, "state").set(runtime.repository, before); }
        assertTrue(JsonUtil.equal(before, store(runtime.repository).read()));
    }

    private interface Seed { void apply(LocalRepository repository) throws Exception; }
    private void seed(Seed mutation) throws Exception {
        try (SqliteStateStore source = new SqliteStateStore(context)) { mutation.apply(new LocalRepository(source)); }
    }
    private void removeLegacyWorkspace() throws Exception {
        try (SqliteStateStore source = new SqliteStateStore(context)) {
            JSONObject state = source.read(); state.remove("workspace"); source.write(state);
        }
    }
    private static boolean clickSettingsAction(NativeWorkbenchActivity screen,int id)throws Exception{
        Field f=NativeWorkbenchActivity.class.getDeclaredField("settingsSheet");f.setAccessible(true);NativeSettingsSheet sheet=(NativeSettingsSheet)f.get(screen);assertNotNull(sheet);assertTrue(sheet.isShowing());
        Field d=NativeSettingsSheet.class.getDeclaredField("dialog");d.setAccessible(true);View root=((android.app.Dialog)d.get(sheet)).getWindow().getDecorView();
        assertTrue(root.findViewWithTag("native_settings_page_sync").performClick());
        View action=root.findViewWithTag(NativeSettingsSheet.ACTION_TAG+id);assertNotNull(action);return action.performClick();
    }

    private static String createNote(LocalRepository repository, String text) throws Exception {
        return repository.create("note_entry", "life", LocalDate.now(ZoneId.of("Asia/Shanghai")).toString(), new JSONObject().put("text", text));
    }
    private NativeWorkbenchActivity launch() throws Exception {
        activity = Robolectric.buildActivity(NativeWorkbenchActivity.class);activity.get().setTheme(xyz.haoduoyu.personal.R.style.AppTheme);activity.setup();
        NativeWorkbenchActivity screen = activity.get();
        await(() -> member(screen, "runtime", OfflineRuntime.class) != null && member(screen, "save", Button.class).isEnabled());
        runtime = member(screen, "runtime", OfflineRuntime.class);
        drain();
        return screen;
    }
    private void destroyActivity() {
        if (activity != null) { activity.pause().stop().destroy(); activity = null; }
    }
    private void stopRuntime() throws Exception {
        drain();
        ConnectivityManager manager = (ConnectivityManager) context.getSystemService(Context.CONNECTIVITY_SERVICE);
        for (ConnectivityManager.NetworkCallback callback : new ArrayList<>(Shadows.shadowOf(manager).getNetworkCallbacks()))
            manager.unregisterNetworkCallback(callback);
        for (ExecutorService executor : new ExecutorService[]{runtime.local, member(runtime, "network", ExecutorService.class)}) {
            executor.shutdown();
            assertTrue(executor.awaitTermination(5, TimeUnit.SECONDS));
        }
        store(runtime.repository).close();
        field(OfflineRuntime.class, "instance").set(null, null);
        runtime = null;
    }
    private void drain() throws Exception {
        runtime.local.submit(() -> { }).get(5, TimeUnit.SECONDS);
        member(runtime, "network", ExecutorService.class).submit(() -> { }).get(5, TimeUnit.SECONDS);
        Shadows.shadowOf(Looper.getMainLooper()).idle();
    }
    @Test public void explicitWebsiteReadCommitsRealSqliteRowsButNeverOptsFreshBackgroundIntoSync() throws Exception {
        runtime = OfflineRuntime.get(context);
        ReadOnlyWebsiteImportTest.Fixture source = ReadOnlyWebsiteImportTest.fixture();
        responder = source;
        String local = createNote(runtime.repository, "本机记录保持私有");
        runtime.repository.setDraft("keep", "未提交草稿");
        runtime.requestWebsiteRead();
        drain();
        assertFalse(runtime.websiteReadRunning());
        assertTrue(runtime.repository.hasVerifiedWebsiteRead());
        assertEquals("success", runtime.repository.websiteReadState().getString("code"));
        assertEquals("未提交草稿", runtime.repository.draft("keep"));
        assertTrue(runtime.repository.snapshot().getJSONObject("entities").has(local));
        assertTrue(runtime.repository.snapshot().getJSONObject("entities").has(ReadOnlyWebsiteImportTest.KEY));
        assertFalse(runtime.repository.publicUploadAllowed(ApiClient.ORIGIN, SCOPE));
        int reads = requests.size();
        runtime.requestSync(); reconnect();
        runtime.runJob(() -> { }).get(5, TimeUnit.SECONDS); drain();
        assertEquals(reads, requests.size()); assertTrue(jobs().getAllPendingJobs().isEmpty());
        stopRuntime();
        runtime = OfflineRuntime.get(context); runtime.requestSync(); drain();
        assertTrue(runtime.repository.hasVerifiedWebsiteRead()); assertEquals(reads, requests.size());
        runtime.requestWebsiteRead(); drain();
        assertEquals(1, source.days);
        for (String request : requests) assertTrue(request, request.startsWith("GET "));
    }

    @Test public void repeatedReadClickCancelAndRetryUseOneOwnerAndPreserveNativeInput() throws Exception {
        NativeWorkbenchActivity screen = launch();
        ReadOnlyWebsiteImportTest.Fixture source = ReadOnlyWebsiteImportTest.fixture(); responder = source;
        java.util.concurrent.CountDownLatch entered = new java.util.concurrent.CountDownLatch(1), release = new java.util.concurrent.CountDownLatch(1);
        source.before = path -> { if(path.contains("?date=")){ entered.countDown(); assertTrue(release.await(5,TimeUnit.SECONDS)); } };
        String selectedDate = member(screen,"date",String.class);
        EditText input = member(screen,"composer",EditText.class); input.setText("连接时仍在输入");
        assertTrue(member(screen,"status",View.class).performClick());
        android.app.Dialog summary=member(screen,"statusSheet",android.app.Dialog.class);
        assertTrue(summary.getWindow().getDecorView().findViewWithTag("sync_status_action").performClick());
        AlertDialog dialog = ShadowAlertDialog.getLatestAlertDialog(); assertNotNull(dialog);
        Shadows.shadowOf(Looper.getMainLooper()).idle();
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
        assertTrue(entered.await(5,TimeUnit.SECONDS));
        runtime.requestWebsiteRead();runtime.requestWebsiteRead();
        assertTrue(runtime.websiteReadRunning()); assertEquals(1,source.identities);
        dialog.getButton(AlertDialog.BUTTON_NEUTRAL).performClick();
        dialog.dismiss(); release.countDown(); drain();
        assertEquals("cancelled",runtime.repository.websiteReadState().getString("code"));
        assertFalse(runtime.repository.hasVerifiedWebsiteRead()); assertEquals(0,runtime.repository.snapshot().getJSONObject("entities").length());
        assertEquals("连接时仍在输入",input.getText().toString()); assertEquals(selectedDate,member(screen,"date",String.class));
        source.before = path -> { }; runtime.requestWebsiteRead(); drain();
        assertTrue(runtime.repository.hasVerifiedWebsiteRead()); assertEquals(selectedDate,member(screen,"date",String.class));
        assertEquals("连接时仍在输入",input.getText().toString());
        for(String request:requests)assertTrue(request,request.startsWith("GET "));
    }

    @Test public void websiteReadSurvivesNativeRecreationWithoutChangingDateOrDraft() throws Exception {
        NativeWorkbenchActivity screen = launch();
        ReadOnlyWebsiteImportTest.Fixture source = ReadOnlyWebsiteImportTest.fixture(); responder=source;
        java.util.concurrent.CountDownLatch entered = new java.util.concurrent.CountDownLatch(1), release = new java.util.concurrent.CountDownLatch(1);
        source.before = path -> {if(path.contains("?date=")){entered.countDown();assertTrue(release.await(5,TimeUnit.SECONDS));}};
        member(screen,"composer",EditText.class).setText("旋转前输入");String date=member(screen,"date",String.class);
        runtime.requestWebsiteRead();assertTrue(entered.await(5,TimeUnit.SECONDS));
        android.os.Bundle saved=new android.os.Bundle();activity.saveInstanceState(saved);destroyActivity();
        activity=Robolectric.buildActivity(NativeWorkbenchActivity.class);activity.get().setTheme(xyz.haoduoyu.personal.R.style.AppTheme);activity.create(saved).start().resume().visible();
        NativeWorkbenchActivity recreated=activity.get();
        await(()->member(recreated,"runtime",OfflineRuntime.class)!=null&&member(recreated,"save",Button.class).isEnabled());
        assertTrue(runtime.websiteReadRunning());runtime.requestWebsiteRead();release.countDown();drain();
        assertTrue(runtime.repository.hasVerifiedWebsiteRead());assertEquals(1,source.days);
        assertEquals(date,member(recreated,"date",String.class));assertEquals("旋转前输入",member(recreated,"composer",EditText.class).getText().toString());
    }

    private void reconnect() {
        ConnectivityManager manager = (ConnectivityManager) context.getSystemService(Context.CONNECTIVITY_SERVICE);
        assertFalse(Shadows.shadowOf(manager).getNetworkCallbacks().isEmpty());
        for (ConnectivityManager.NetworkCallback callback : Shadows.shadowOf(manager).getNetworkCallbacks()) callback.onAvailable(null);
    }
    private void assertEntirelyLocal(JSONObject state) throws Exception {
        assertTrue("Unconfigured local work must never invoke transport: " + requests, requests.isEmpty());
        assertTrue("Unconfigured local work must not schedule sync jobs", jobs().getAllPendingJobs().isEmpty());
        assertEquals("", state.getString("account_id"));
        assertEquals("", state.getString("scope_id"));
        assertEquals(0, runtime.repository.workspace().length());
        assertEquals("local", state.getJSONObject("status").getString("code"));
    }
    private JobScheduler jobs() { return (JobScheduler) context.getSystemService(Context.JOB_SCHEDULER_SERVICE); }
    private static void clickSettings(NativeWorkbenchActivity screen) throws Exception {
        Button settings = findButton(screen.getWindow().getDecorView(), "设置");
        if (settings == null) settings = findButton(member(screen, "pageHeader", ViewGroup.class), "设置");
        assertNotNull(settings); assertTrue(settings.performClick());
    }
    private static Button findButton(View view, String label) {
        if (view instanceof Button && (label.contentEquals(((Button) view).getText()) || label.contentEquals(view.getContentDescription() == null ? "" : view.getContentDescription()))) return (Button) view;
        if (view instanceof ViewGroup) for (int i = 0; i < ((ViewGroup) view).getChildCount(); i++) {
            Button found = findButton(((ViewGroup) view).getChildAt(i), label); if (found != null) return found;
        }
        return null;
    }
    private static void await(Callable<Boolean> condition) throws Exception {
        long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        do { Shadows.shadowOf(Looper.getMainLooper()).idle(); if (condition.call()) return; Thread.sleep(10); } while (System.nanoTime() < end);
        fail("Native operation did not finish within its bounded local timeout");
    }
    private static SqliteStateStore store(LocalRepository repository) throws Exception { return member(repository, "store", SqliteStateStore.class); }
    private static Field field(Class<?> type, String name) throws Exception { Field value = type.getDeclaredField(name); value.setAccessible(true); return value; }
    private static <T> T member(Object target, String name, Class<T> type) throws Exception { return type.cast(field(target.getClass(), name).get(target)); }
}
