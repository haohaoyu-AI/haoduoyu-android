package xyz.haoduoyu.personal.modules;

import android.content.Context;
import android.util.AtomicFile;
import org.json.JSONException;
import org.json.JSONObject;
import org.json.JSONTokener;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import xyz.haoduoyu.personal.offline.JsonUtil;

/** Device-owned reminder copies explicitly imported by the user, never an implicit remote cache. */
public final class LocalRemindersStore {
    public enum Origin { VERIFIED_ONLINE, EXPLICIT_OFFLINE_CHOICE }
    public static final long MAX_BYTES = 2L * 1024 * 1024;
    private static final Object LOCK = new Object();
    private final File directory;
    public static final class Entry {
        public final ModuleData data;
        public final long importedAt;
        public final Origin origin;
        public final String sourceScope;
        private Entry(ModuleData data, long importedAt, Origin origin, String sourceScope) {
            this.data = data; this.importedAt = importedAt; this.origin = origin; this.sourceScope = sourceScope;
        }
    }
    public LocalRemindersStore(Context context) {
        directory = new File(context.getApplicationContext().getNoBackupFilesDir(), "native-local-reminders-v1");
    }
    /** Null means no device-owned copy exists. A damaged copy throws and is never treated as empty. */
    public Entry readDay(String day) throws IOException {
        RemindersReader.requireDay(day);
        synchronized (LOCK) {
            File file = file(day);
            if (!file.exists() && !new File(file.getPath() + ".bak").exists()) return null;
            byte[] bytes;
            try (FileInputStream input = new AtomicFile(file).openRead(); ByteArrayOutputStream output = new ByteArrayOutputStream()) {
                byte[] buffer = new byte[8192]; int count;
                while ((count = input.read(buffer)) != -1) {
                    if (output.size() + (long) count > MAX_BYTES) throw new IOException("本机提醒副本超过读取上限");
                    output.write(buffer, 0, count);
                }
                bytes = output.toByteArray();
            }
            try {
                String text = StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                        .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes)).toString();
                JSONTokener tokener = new JSONTokener(text); Object parsed = tokener.nextValue();
                if (!(parsed instanceof JSONObject) || tokener.nextClean() != 0) throw new JSONException("Invalid local envelope");
                JSONObject envelope = (JSONObject) parsed;
                if (!Integer.valueOf(1).equals(envelope.opt("format_version")) || !day.equals(envelope.opt("date"))
                        || !(envelope.opt("imported_at") instanceof Number) || !(envelope.opt("origin") instanceof String)
                        || !(envelope.opt("sha256") instanceof String) || !(envelope.opt("data") instanceof JSONObject))
                    throw new JSONException("Incomplete local envelope");
                long at = envelope.getLong("imported_at");
                if (at <= 0 || ((Number) envelope.opt("imported_at")).doubleValue() != at) throw new JSONException("Invalid import time");
                JSONObject payload = envelope.getJSONObject("data");
                if (!JsonUtil.sha256(payload).equals(envelope.getString("sha256"))) throw new JSONException("Local checksum changed");
                ModuleData data = ModuleData.complete(payload); ReminderPresentation.cards(data, day);
                Object scope=envelope.opt("source_scope");
                if(scope!=null&&(!(scope instanceof String)||((String)scope).length()>1024))throw new JSONException("Invalid source scope");
                return new Entry(data, at, Origin.valueOf(envelope.getString("origin")),scope instanceof String?(String)scope:"");
            } catch (Exception invalid) { throw new IOException("本机提醒副本无法验证；原文件保留", invalid); }
        }
    }
    /** Called only by a distinct import/adoption action, never by ordinary reads or remote cache fallback. */
    public Entry importCompleteDay(String day, ModuleData data, long importedAt, Origin origin) throws IOException {
        return importCompleteDay(day,data,importedAt,origin,"");
    }
    public Entry importCompleteDay(String day, ModuleData data, long importedAt, Origin origin, String sourceScope) throws IOException {
        RemindersReader.requireDay(day);
        if(sourceScope==null||sourceScope.length()>1024)throw new IllegalArgumentException("Invalid import source scope");
        if (importedAt <= 0 || origin == null) throw new IllegalArgumentException("Explicit import provenance required");
        final byte[] bytes;
        try {
            ReminderPresentation.cards(data, day);
            bytes = new JSONObject().put("format_version", 1).put("date", day).put("imported_at", importedAt)
                    .put("origin", origin.name()).put("source_scope",sourceScope).put("sha256", JsonUtil.sha256(data.payload)).put("data", data.payload)
                    .toString().getBytes(StandardCharsets.UTF_8);
        } catch (Exception invalid) { throw new IOException("仅能导入完整、日期一致且时间可验证的提醒", invalid); }
        if (bytes.length > MAX_BYTES) throw new IOException("提醒副本超过本机保存上限");
        synchronized (LOCK) {
            if (Thread.currentThread().isInterrupted()) throw new IOException("本机导入已取消");
            if (!directory.isDirectory() && !directory.mkdirs()) throw new IOException("本机提醒目录不可写");
            AtomicFile atomic = new AtomicFile(file(day)); FileOutputStream output = null;
            try {
                output = atomic.startWrite(); output.write(bytes);
                if (Thread.currentThread().isInterrupted()) throw new IOException("本机导入已取消");
                atomic.finishWrite(output); output = null;
            } catch (Exception failure) {
                if (output != null) atomic.failWrite(output);
                throw new IOException("本机提醒未保存；原副本保留", failure);
            }
            return readDay(day);
        }
    }
    JSONObject backupSnapshot(ModuleBackupSnapshot.Budget budget) throws Exception {
        synchronized (LOCK) {
            File[] files = ModuleBackupSnapshot.stableDirectory(directory, directory.getParentFile());
            org.json.JSONArray entries = new org.json.JSONArray();
            if (files != null) for (File file : files) {
                ModuleBackupSnapshot.interrupted();
                String day = file.getName().substring(0, file.getName().length() - 5);
                RemindersReader.requireDay(day);
                Entry entry = readDay(day);
                if (entry == null) throw new IOException("提醒资料在冻结期间改变");
                JSONObject row = ModuleBackupSnapshot.entry(day, entry.importedAt,
                        new JSONObject().put("origin", entry.origin.name()).put("source_scope", entry.sourceScope), entry.data.payload);
                budget.add(row); entries.put(row);
            }
            return ModuleBackupSnapshot.section(files != null, entries);
        }
    }
    java.util.List<String> backupDays() throws Exception {
        synchronized(LOCK){
            File[] files=ModuleBackupSnapshot.stableDirectory(directory,directory.getParentFile());java.util.List<String> result=new java.util.ArrayList<>();
            if(files!=null)for(File file:files){ModuleBackupSnapshot.interrupted();String day=file.getName().substring(0,file.getName().length()-5);RemindersReader.requireDay(day);result.add(day);}return result;
        }
    }
    JSONObject backupSnapshot(ModuleBackupSnapshot.Budget budget,String day) throws Exception {
        synchronized(LOCK){
            RemindersReader.requireDay(day);
            if(java.nio.file.Files.isSymbolicLink(directory.toPath())||!directory.getCanonicalFile().getParentFile().equals(directory.getParentFile().getCanonicalFile())||!directory.isDirectory())throw new IOException("提醒目录无法核对");
            if(!ModuleBackupSnapshot.stableFile(file(day),directory))throw new IOException("所选日期的提醒已不在本机；未导出空副本");
            Entry entry=readDay(day);if(entry==null)throw new IOException("所选提醒在冻结期间改变");
            JSONObject row=ModuleBackupSnapshot.entry(day,entry.importedAt,new JSONObject().put("origin",entry.origin.name()).put("source_scope",entry.sourceScope),entry.data.payload);
            budget.add(row);return ModuleBackupSnapshot.section(true,new org.json.JSONArray().put(row));
        }
    }
    private File file(String day) { return new File(directory, day + ".json"); }
}
