package xyz.haoduoyu.personal.offline;

import android.app.job.JobScheduler;
import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.system.Os;
import android.system.OsConstants;

import org.json.JSONObject;

import java.io.File;
import java.io.FileDescriptor;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.util.Set;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CopyOnWriteArraySet;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Supplier;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/** Read-only recovery/export. OfflineRuntime alone owns native edits and synchronization. */
public final class LegacyRecoveryRuntime {
    private static LegacyRecoveryRuntime instance;
    // Historical test injection seam; the read-only viewer never invokes it.
    private static Supplier<ApiClient.Transport> transportFactory = AndroidApiTransport::new;
    private final Context context;
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Set<Runnable> listeners = new CopyOnWriteArraySet<>();
    private final AtomicBoolean running = new AtomicBoolean(), again = new AtomicBoolean();
    private final LegacyArchiveFiles archives;
    private final LegacyMigrationCoordinator.Backup checkpoint;
    private final LegacyRestoredDraftFiles restoredDrafts;
    private SqliteStateStore source;
    private volatile LegacyMigrationCoordinator.Result result;
    public interface Callback<T> { void finished(T value, Exception failure); }

    private LegacyRecoveryRuntime(Context supplied) {
        context = supplied.getApplicationContext();
        File retained = new File(context.getNoBackupFilesDir(), "legacy-recovery");
        archives = new LegacyArchiveFiles(retained, LegacyRecoveryRuntime::syncDirectory);
        checkpoint = archives;
        restoredDrafts = new LegacyRestoredDraftFiles(new File(retained, "restored-drafts"), LegacyRecoveryRuntime::syncDirectory);
    }
    private static void syncDirectory(File directory) throws Exception {
        FileDescriptor descriptor = Os.open(directory.getAbsolutePath(), OsConstants.O_RDONLY, 0);
        try {
            if (!OsConstants.S_ISDIR(Os.fstat(descriptor).st_mode)) throw new IOException("备份目录已改变，未确认持久保存");
            Os.fsync(descriptor);
        } finally { Os.close(descriptor); }
    }
    public static synchronized LegacyRecoveryRuntime get(Context context) {
        if (instance == null) instance = new LegacyRecoveryRuntime(context);
        return instance;
    }
    public static void cancelOldJobs(Context context) {
        JobScheduler scheduler = (JobScheduler) context.getSystemService(Context.JOB_SCHEDULER_SERVICE);
        if (scheduler != null) { scheduler.cancel(27260); scheduler.cancel(27261); }
    }
    public boolean hasLegacyDatabase() { return context.getDatabasePath("haoduoyu-offline.db").isFile(); }
    public boolean hasLegacyRecords() {
        return hasLegacyDatabase() || new File(context.getNoBackupFilesDir(), "legacy-recovery/restored-drafts").exists();
    }
    public LegacyRestoredDraft retainRestoredDraft(LegacyRestoredDraft value) throws Exception {
        LegacyRestoredDraft saved = restoredDrafts.save(value);
        for (Runnable listener : listeners) main.post(listener);
        return saved;
    }
    public List<LegacyRestoredDraft> restoredDrafts() throws Exception { return restoredDrafts.list(); }
    public LegacyMigrationCoordinator.Result result() { return result; }
    public void listen(Runnable listener) { listeners.add(listener); }
    public void unlisten(Runnable listener) { listeners.remove(listener); }

    public void request() {
        if (!hasLegacyDatabase()) {
            result = new LegacyMigrationCoordinator.Result("empty", "没有本机数据库；保留的启动草稿仍可查看和导出", null, false);
            for (Runnable listener : listeners) main.post(listener);
            return;
        }
        again.set(true); if (!running.compareAndSet(false, true)) return;
        worker.execute(() -> {
            again.set(false);
            JSONObject retained = null;
            try {
                byte[] raw = store().readRawPayload();
                if (raw == null) {
                    result = new LegacyMigrationCoordinator.Result("empty", "本机数据库尚无记录；未创建替代状态", null, false);
                } else {
                    retained = LegacyArchive.state(raw);
                    checkpoint.ensure(raw);
                    boolean consent = needsConsent(retained);
                    result = new LegacyMigrationCoordinator.Result(consent ? "needs-consent" : "retained",
                            consent ? "本机资料已保留，尚未授权向当前工作台上传；请到原生工作台统一处理"
                                    : "本机资料已核验并保留；同步与冲突请到原生工作台统一处理", retained, consent);
                }
            } catch (Exception unavailable) {
                result = new LegacyMigrationCoordinator.Result("paused", "本机资料核验或私密保全尚未完成；原库保留，可导出原始文件",
                        retained, retained != null && needsConsent(retained));
            } catch (OutOfMemoryError budget) {
                result = new LegacyMigrationCoordinator.Result("paused", "旧状态超出本机当前内存预算；原库保留，可导出原始文件", null, false);
            } finally {
                running.set(false);
                for (Runnable listener : listeners) main.post(listener);
                if (again.get()) main.post(this::request);
            }
        });
    }

    private static boolean needsConsent(JSONObject state) {
        JSONObject target = state.optJSONObject("workspace");
        if (target == null || !"public".equals(target.optString("mode"))
                || !ApiClient.ORIGIN.equals(target.optString("origin"))
                || !Boolean.TRUE.equals(target.opt("upload_consented"))) return true;
        String scope = target.optString("scope_id"), account = target.optString("account_id");
        try {
            return !scope.equals(state.optString("scope_id")) || !account.equals(state.optString("account_id"))
                    || !account.equals(LocalRepository.publicAccountId(ApiClient.ORIGIN, scope));
        } catch (IllegalArgumentException invalid) { return true; }
    }
    private synchronized SqliteStateStore store() throws IOException {
        if (!hasLegacyDatabase()) throw new IOException("没有旧数据库；未创建空替代库");
        if (source == null) source = new SqliteStateStore(context);
        return source;
    }
    public <T> void submit(Callable<T> task, Callback<T> callback) {
        worker.execute(() -> {
            T value = null; Exception failure = null;
            try { value = task.call(); }
            catch (Exception error) { failure = error; }
            catch (OutOfMemoryError budget) { failure = new IOException("内容超出当前内存预算，原库保留，请导出原始文件"); }
            final T ready = value; final Exception problem = failure; main.post(() -> callback.finished(ready, problem));
        });
    }
    public byte[] currentArchive() throws Exception {
        byte[] raw = store().readRawPayload();
        if (raw == null) throw new IOException("旧数据库没有可验证的状态，原文件保留");
        return LegacyArchive.encode(raw);
    }
    public File retainImportedArchive(byte[] archive) throws Exception { return archives.importReadOnly(archive); }

    /** Explicit local export only; includes retained WAL/SHM/journal files if corruption prevented opening. */
    public void exportOriginalFiles(OutputStream destination) throws Exception {
        if (!LegacyMigrationCoordinator.OWNER.tryAcquire()) throw new IOException("旧记录正在核对，请稍后导出原文件");
        try {
            // get()/isInitialized() use this same class monitor. Do not allow a
            // native writer to start between this check and a forensic file copy.
            synchronized (OfflineRuntime.class) {
                if (OfflineRuntime.isInitialized())
                    throw new IOException("原生工作台正在使用数据库；请导出一致的 JSON 归档，原始数据库未复制");
                try (ZipOutputStream zip = new ZipOutputStream(destination)) {
                    File database = context.getDatabasePath("haoduoyu-offline.db"); boolean found = false;
                    for (String suffix : new String[]{"", "-wal", "-shm", "-journal"}) {
                        File file = new File(database.getPath() + suffix); if (!file.isFile()) continue;
                        zip.putNextEntry(new ZipEntry("haoduoyu-offline.db" + suffix));
                        try (FileInputStream input = new FileInputStream(file)) {
                            byte[] bytes = new byte[8192]; int count;
                            while ((count = input.read(bytes)) != -1) zip.write(bytes, 0, count);
                        }
                        zip.closeEntry(); found = true;
                    }
                    if (!found) throw new IOException("未发现旧库文件，没有创建空替代库");
                }
            }
        } finally { LegacyMigrationCoordinator.OWNER.release(); }
    }
}
