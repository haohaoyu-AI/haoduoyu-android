package xyz.haoduoyu.personal.offline;

import android.app.job.JobInfo;
import android.app.job.JobScheduler;
import android.content.ComponentName;
import android.content.Context;
import android.net.ConnectivityManager;
import android.net.Network;
import android.os.Handler;
import android.os.Looper;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArraySet;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Supplier;
import java.util.function.Consumer;
import org.json.JSONObject;

/** Process-wide ownership: UI storage writes never wait behind network requests. */
public final class OfflineRuntime {
    private static OfflineRuntime instance;
    private static Supplier<ApiClient.Transport> transportFactory = AndroidApiTransport::new;
    private static final int PERIODIC_JOB = 27260, RECOVERY_JOB = 27261;
    public final LocalRepository repository;
    public final ApiClient api;
    public final ExecutorService local;
    private final DraftWriteExecutor draftWrites;
    private final ExecutorService network = Executors.newSingleThreadExecutor();
    private final AtomicBoolean running = new AtomicBoolean();
    private final AtomicBoolean again = new AtomicBoolean();
    private final AtomicBoolean discoveryRequested = new AtomicBoolean();
    private final AtomicBoolean websiteReading = new AtomicBoolean();
    private volatile ReadOnlyWebsiteImport.Cancellation websiteCancellation;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Set<Runnable> listeners = new CopyOnWriteArraySet<>();
    private final Context context;

    private OfflineRuntime(Context source) throws Exception {
        context = source.getApplicationContext();
        repository = new LocalRepository(new SqliteStateStore(context));
        draftWrites = new DraftWriteExecutor(Executors.newSingleThreadExecutor(), repository::setDraft, callback -> main.post(callback));
        local = draftWrites;
        api = new ApiClient(transportFactory.get());
        schedulePeriodic();
        ConnectivityManager connectivity = (ConnectivityManager) context.getSystemService(Context.CONNECTIVITY_SERVICE);
        if (connectivity != null) connectivity.registerDefaultNetworkCallback(new ConnectivityManager.NetworkCallback() {
            @Override public void onAvailable(Network network) { changed(); requestSync(); }
            @Override public void onLost(Network network) { changed(); }
        });
    }

    public static synchronized OfflineRuntime get(Context context) throws Exception {
        if (instance == null) instance = new OfflineRuntime(context);
        return instance;
    }

    /** A non-creating check used to keep raw forensic exports away from live database writes. */
    public static synchronized boolean isInitialized() { return instance != null; }

    public void listen(Runnable listener) { listeners.add(listener); }
    public void unlisten(Runnable listener) { listeners.remove(listener); }
    public void changed() { local.execute(()->xyz.haoduoyu.personal.TodayWidget.refresh(context)); for (Runnable listener : listeners) main.post(listener); }

    /** Keep only the latest unsaved text per editor, while preserving FIFO with committed actions. */
    public void queueDraft(String slot, String value, Runnable failed) {
        draftWrites.queueDraft(slot, value, failed);
    }

    /** Startup, local saves, reconnects and jobs never opt a new local database into remote discovery. */
    public void requestSync() { requestSync(false); }

    /** A user-requested sync may verify the existing public target; upload still requires its own consent. */
    public void requestSyncExplicit() { requestSync(true); }

    private void requestSync(boolean allowDiscovery) {
        if (!syncAllowed(allowDiscovery)) return;
        // Visiting the preserved 3.x recovery screen may cancel legacy job IDs;
        // returning to the native workspace restores its own periodic schedule.
        schedulePeriodic();
        scheduleRecovery(5000);
        if (allowDiscovery) discoveryRequested.set(true);
        again.set(true);
        if (!running.compareAndSet(false, true)) return;
        changed();
        network.execute(() -> {
            try {
                for (int pass = 0; pass < 2 && again.getAndSet(false); pass++)
                    performSync(discoveryRequested.getAndSet(false));
            } finally {
                running.set(false);
                changed();
                if (again.get()) scheduleRecovery(10000);
            }
        });
    }

    private void performSync(boolean allowDiscovery) {
        if (!syncAllowed(allowDiscovery)) return;
        if (!LegacyMigrationCoordinator.OWNER.tryAcquire()) { scheduleRecovery(30000); return; }
        try { performOwnedSync(allowDiscovery); }
        finally { LegacyMigrationCoordinator.OWNER.release(); }
    }

    private void performOwnedSync(boolean allowDiscovery) {
        if (!syncAllowed(allowDiscovery)) return;
        try {
            JSONObject state = repository.snapshot();
            JSONObject status = state.optJSONObject("status");
            if (!allowDiscovery && status != null && "upgrade_required".equals(status.optString("code"))) return;
            if (status != null && status.optLong("retry_at", 0) > System.currentTimeMillis()) {
                scheduleRecovery(status.optLong("retry_at") - System.currentTimeMillis());
                return;
            }
            // Only an explicit action may discover an unconfigured target. Existing
            // target/account/scope bindings keep the same protocol and consent gates.
            new SyncEngine(repository, new ApiClient(transportFactory.get())).run();
            schedulePeriodic();
            if (repository.noteLabelsState().optBoolean("enabled", false)) {
                String code = repository.snapshot().getJSONObject("status").optString("code");
                if ("synced".equals(code) || "synced_articles_stale".equals(code)
                        || "public_consent_required".equals(code)) {
                    try {
                        LabelSyncEngine.Result labels = new LabelSyncEngine(repository, new ApiClient(transportFactory.get())).run();
                        if (labels.more) scheduleRecovery(10000);
                        if (labels.committed > 0) again.set(true);
                    } catch (Exception labelFailure) { labelFailure(labelFailure); }
                }
            }
            JSONObject after = repository.snapshot().optJSONObject("status");
            if (after != null && after.optLong("retry_at", 0) > 0) {
                scheduleRecovery(Math.max(5000, after.optLong("retry_at") - System.currentTimeMillis()));
            }
        } catch (Exception failure) {
            try { repository.status("retry", "同步暂未完成，本机内容保留，稍后重试", System.currentTimeMillis() + 60000); }
            catch (Exception ignored) { /* Do not erase a database that cannot currently be written. */ }
            scheduleRecovery(60000);
        } finally { changed(); }
    }

    public Future<?> runJob(Runnable finished) {
        return network.submit(() -> {
            try { performSync(false); }
            finally { main.post(() -> { finished.run(); schedulePendingRecovery(); }); }
        });
    }

    public boolean isSyncRunning() { return running.get(); }
    public boolean websiteReadRunning() { return websiteReading.get(); }

    /** Explicit connection has no route to SyncEngine, label writes, jobs or upload consent. */
    public void requestWebsiteRead() { requestWebsiteRead(null); }

    public void requestWebsiteRead(String selectedDate) {
        if (!websiteReading.compareAndSet(false, true)) return;
        ReadOnlyWebsiteImport.Cancellation token = new ReadOnlyWebsiteImport.Cancellation();
        websiteCancellation = token;
        changed();
        network.execute(() -> {
            boolean owned = false;
            try {
                owned = LegacyMigrationCoordinator.OWNER.tryAcquire();
                if (!owned) {
                    repository.mutateWebsiteReadState(state -> state.put("code", "busy")
                            .put("message", "本机恢复任务正在处理，未开始网站读取；请稍后重试").put("retry_at", 0));
                    return;
                }
                ReadOnlyWebsiteImport importer = new ReadOnlyWebsiteImport(repository,
                        new ApiClient(transportFactory.get()), token, this::changed, selectedDate);
                for (int pass = 0; pass < 64; pass++) {
                    ReadOnlyWebsiteImport.Result result = importer.run();
                    if (!result.more) return;
                }
                repository.mutateWebsiteReadState(state -> state.put("code", "paused")
                        .put("message", "已保存本轮核验进度，可再次读取继续完成").put("retry_at", 0));
            } catch (Exception failure) {
                // Do not retry an uncertain storage result or overwrite a read-only owner fence.
                try { repository.mutateWebsiteReadState(state -> state.put("code", "storage_error")
                        .put("message", "读取保存结果暂无法核实，本机内容保留；未重复提交").put("retry_at", 0)); }
                catch (Exception ignored) { /* Existing durable data stays untouched. */ }
            } finally {
                if (owned) LegacyMigrationCoordinator.OWNER.release();
                websiteCancellation = null;
                websiteReading.set(false);
                changed();
            }
        });
    }

    public void cancelWebsiteRead() {
        ReadOnlyWebsiteImport.Cancellation token = websiteCancellation;
        if (token != null) token.cancel();
    }

    public interface OwnedNetworkTask { void run(ApiClient client) throws Exception; }

    /** Label controls share the exact network executor and migration ownership gate with core sync. */
    public Future<?> runOwnedNetworkTask(OwnedNetworkTask task, Runnable success, Consumer<Exception> failure) {
        return network.submit(() -> {
            if (!LegacyMigrationCoordinator.OWNER.tryAcquire()) {
                main.post(() -> failure.accept(new IllegalStateException("本机恢复任务正在处理，请稍后再试")));
                return;
            }
            try {
                ApiClient client = new ApiClient(transportFactory.get());
                task.run(client);
                if (!Thread.currentThread().isInterrupted()) main.post(success);
            } catch (Exception problem) {
                respectNetworkRetry(problem);
                if (!Thread.currentThread().isInterrupted()) main.post(() -> failure.accept(problem));
            } finally {
                LegacyMigrationCoordinator.OWNER.release();
                changed();
            }
        });
    }

    private void labelFailure(Exception problem) {
        try {
            repository.mutateLabelState(state -> state.put("status", new JSONObject()
                    .put("code", "error").put("message", LabelSyncEngine.safe(problem)).put("updated_at", System.currentTimeMillis())));
            respectNetworkRetry(problem);
        } catch (Exception ignored) { /* A failed write must never reset existing state. */ }
    }

    private void respectNetworkRetry(Exception problem) {
        if (problem instanceof ApiClient.ApiException && ((ApiClient.ApiException) problem).retryAfterMillis > 0) try {
            long delay = Math.min(86400000L, ((ApiClient.ApiException) problem).retryAfterMillis);
            repository.setUiState("server_retry_until", Long.toString(System.currentTimeMillis() + delay));
            scheduleRecovery(delay);
        } catch(Exception ignored) { /* Domain errors never overwrite unrelated records. */ }
    }

    private void schedulePendingRecovery() {
        if (syncConfiguration() != SyncConfiguration.CONFIGURED) return;
        try {
            JSONObject status = repository.snapshot().optJSONObject("status");
            if (status != null && status.optLong("retry_at", 0) > 0)
                scheduleRecovery(Math.max(5000, status.optLong("retry_at") - System.currentTimeMillis()));
        } catch (Exception unreadable) { /* No retry is authorized by a failed state read. */ }
    }

    private enum SyncConfiguration { LOCAL_ONLY, CONFIGURED, UNREADABLE }

    /**
     * Older releases may have account/scope pins without a workspace object.
     * Those are existing sync configurations, not fresh installations. Reading
     * this policy never binds an identity, changes consent, or touches the queue.
     */
    private SyncConfiguration syncConfiguration() {
        try {
            JSONObject state = repository.snapshot();
            String account = state.getString("account_id"), scope = state.getString("scope_id");
            JSONObject workspace = state.has("workspace") ? state.getJSONObject("workspace") : null;
            // A fresh explicit read does not opt startup/reconnect/jobs into sync.
            // Existing configured upload consent is never paused or changed by a read.
            if (workspace != null && workspace.optBoolean("read_only_import", false)
                    && !workspace.optBoolean("upload_consented", false)) return SyncConfiguration.LOCAL_ONLY;
            return !account.isEmpty() || !scope.isEmpty() || workspace != null && workspace.length() > 0
                    ? SyncConfiguration.CONFIGURED : SyncConfiguration.LOCAL_ONLY;
        } catch (Exception unreadable) {
            // A failed policy read cannot grant network access or reset local data.
            return SyncConfiguration.UNREADABLE;
        }
    }

    private boolean syncAllowed(boolean allowDiscovery) {
        SyncConfiguration configuration = syncConfiguration();
        return configuration == SyncConfiguration.CONFIGURED
                || allowDiscovery && configuration == SyncConfiguration.LOCAL_ONLY;
    }

    private void schedulePeriodic() {
        if (syncConfiguration() != SyncConfiguration.CONFIGURED) return;
        JobScheduler scheduler = (JobScheduler) context.getSystemService(Context.JOB_SCHEDULER_SERVICE);
        if (scheduler == null) return;
        if(scheduler.getPendingJob(PERIODIC_JOB)!=null)return;
        JobInfo work = new JobInfo.Builder(PERIODIC_JOB, new ComponentName(context, SyncJobService.class))
                .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                .setPeriodic(15 * 60 * 1000L)
                .setPersisted(true).build();
        scheduler.schedule(work);
    }

    private void scheduleRecovery(long delay) {
        if (syncConfiguration() != SyncConfiguration.CONFIGURED) return;
        // Replacing a running job with its own ID would stop/cancel this very sync.
        if(SyncJobService.isActive(RECOVERY_JOB))return;
        JobScheduler scheduler = (JobScheduler) context.getSystemService(Context.JOB_SCHEDULER_SERVICE);
        if (scheduler == null) return;
        JobInfo work = new JobInfo.Builder(RECOVERY_JOB, new ComponentName(context, SyncJobService.class))
                .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                .setMinimumLatency(Math.max(5000, delay))
                .setBackoffCriteria(30000, JobInfo.BACKOFF_POLICY_EXPONENTIAL)
                .setPersisted(true).build();
        scheduler.schedule(work);
    }
}
