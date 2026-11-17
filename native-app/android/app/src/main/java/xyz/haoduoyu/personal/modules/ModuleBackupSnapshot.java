package xyz.haoduoyu.personal.modules;

import android.content.Context;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Arrays;
import org.json.JSONArray;
import org.json.JSONObject;

/** Detached, bounded copies of committed device-owned modules. Never reads HTTP,
 * auth preferences, ModuleCache, notification schedules, or the legacy WebView.
 * Each store is internally consistent, not a cross-store transaction. */
public final class ModuleBackupSnapshot {
    public static final String FORMAT = "haoduoyu-native-module-copies";
    private ModuleBackupSnapshot() { }
    public static JSONObject capture(Context context) throws Exception {
        Budget budget = new Budget();
        JSONObject result = new JSONObject().put("format", FORMAT).put("version", 1)
                .put("capture_started_at", Instant.now().toString());
        result.put("review", new ContentReviewLocalStore(context).backupSnapshot(budget));
        result.put("ai_reports", new LocalAiReportsStore(context).backupSnapshot(budget));
        result.put("reminders", new LocalRemindersStore(context).backupSnapshot(budget));
        try (LocalDiagnosisStore store = new LocalDiagnosisStore(context)) {
            result.put("diagnosis", store.backupSnapshot(budget));
        }
        return result.put("capture_completed_at", Instant.now().toString());
    }
    static JSONObject section(boolean present, JSONArray entries) throws Exception {
        return new JSONObject().put("status", present ? "present" : "absent").put("entries", entries).put("captured_at", Instant.now().toString());
    }
    static JSONObject entry(String identity, long at, JSONObject provenance, JSONObject data) throws Exception {
        return new JSONObject().put("identity", identity).put("saved_at", at).put("provenance", provenance).put("data", data);
    }
    static final class Budget {
        private long bytes;
        void add(JSONObject value) throws IOException {
            interrupted();
            long length = value.toString().getBytes(StandardCharsets.UTF_8).length;
            if (length > 40L * 1024 * 1024 - bytes) throw new IOException("独立模块超过合并备份预算；没有跳过、截断或导出部分资料");
            bytes += length;
        }
    }
    /** Do not use AtomicFile recovery during backup: even its openRead may modify files.
     * Under each store's own lock, reject unfinished sidecars before normal validation. */
    static boolean stableFile(File file, File owner) throws IOException {
        if (Files.isSymbolicLink(file.toPath()) || !file.getCanonicalFile().getParentFile().equals(owner.getCanonicalFile()))
            throw new IOException("模块备份路径异常；原文件保留");
        for (String suffix : new String[]{".bak", ".new"}) {
            File sidecar = new File(file.getPath() + suffix);
            if (Files.exists(sidecar.toPath(), java.nio.file.LinkOption.NOFOLLOW_LINKS))
                throw new IOException("模块含未完成的原子文件；备份未执行恢复或清理，请先核对模块资料");
        }
        if (!file.exists()) return false;
        if (!file.isFile()) throw new IOException("模块资料不是普通文件");
        return true;
    }
    static File[] stableDirectory(File directory, File owner) throws IOException {
        interrupted();
        if (Files.isSymbolicLink(directory.toPath()) || !directory.getCanonicalFile().getParentFile().equals(owner.getCanonicalFile()))
            throw new IOException("模块目录路径异常；原文件保留");
        if (!directory.exists()) return null;
        if (!directory.isDirectory()) throw new IOException("模块资料目录无法核对");
        File[] files = directory.listFiles();
        if (files == null || files.length > 10000) throw new IOException("模块目录无法完整读取或超过上限");
        Arrays.sort(files, (a, b) -> a.getName().compareTo(b.getName()));
        for (File file : files) {
            if (!file.getName().endsWith(".json") || !stableFile(file, directory))
                throw new IOException("模块目录含未完成或未知文件；原资料保留，未跳过");
        }
        return files;
    }
    static void interrupted() throws IOException {
        if (Thread.currentThread().isInterrupted()) throw new IOException("模块备份已取消；原资料保留");
    }
}
