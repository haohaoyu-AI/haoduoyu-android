package xyz.haoduoyu.personal.modules;

import android.content.Context;
import android.util.AtomicFile;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.util.HashSet;
import java.util.Set;
import org.json.JSONArray;
import org.json.JSONObject;
import org.json.JSONTokener;

/** Independent device review data. Startup does not consult an online identity, cookies or HTTP. */
public final class ContentReviewLocalStore {
    public static final String FORMAT = "haoduoyu-native-review-v1";
    public static final String[] KEYS = {"articles", "snapshots", "reports", "playbooks",
            "benchmarkAccounts", "benchmarkArticles", "notes", "accountHealth"};
    public static final int MAX_BYTES = 12 * 1024 * 1024, MAX_ROWS = 20000;
    private static final long MAX_FILE = MAX_BYTES * 2L + 16384, MAX_DIRECTORY = 96L * 1024 * 1024;
    private static final Object LOCK = new Object();
    private final File owner, directory;

    public static final class Entry {
        public final ModuleData data;
        public final long savedAt;
        public final String source;
        public final String verifiedSourceScope;
        private Entry(JSONObject payload, long savedAt, String source, String scope) {
            this.data = ModuleData.complete(payload); this.savedAt = savedAt; this.source = source; this.verifiedSourceScope = scope;
        }
    }
    public ContentReviewLocalStore(Context context) {
        owner = context.getApplicationContext().getNoBackupFilesDir();
        directory = new File(owner, "native-content-review-v1");
    }

    /** Local validation preserves all recorded fields; it never enriches, rewrites or creates metrics. */
    public static JSONObject validate(JSONObject input, String account) throws Exception {
        String selected = ReviewReader.account(account);
        if (input == null || !selected.equals(input.opt("account"))) throw invalid("复盘账号不匹配");
        validateText(input, 0);
        if (input.toString().getBytes(StandardCharsets.UTF_8).length > MAX_BYTES) throw invalid("复盘资料超过 12 MiB 完整读取预算");
        Object revision = input.opt("read_revision");
        if (!(revision instanceof Number)) throw invalid("复盘副本缺少读取版本");
        double n = ((Number) revision).doubleValue();
        if (!Double.isFinite(n) || n < 0 || n > 9007199254740991d || n != Math.floor(n)) throw invalid("复盘读取版本无效");
        Set<String> articles = new HashSet<>(), benchmarks = new HashSet<>();
        int count = 0;
        for (String key : KEYS) {
            Object raw = input.opt(key);
            if (!(raw instanceof JSONArray)) throw invalid("缺少完整复盘集合：" + key);
            JSONArray rows = (JSONArray) raw; Set<String> ids = new HashSet<>();
            for (int i = 0; i < rows.length(); i++) {
                if (Thread.currentThread().isInterrupted()) throw new InterruptedException("复盘核验已取消");
                JSONObject row = rows.optJSONObject(i);
                if (row == null || !uuid(row.opt("id")) || !ids.add(row.getString("id"))) throw invalid("复盘条目标识无效或重复");
                if (!(row.opt("content_hash") instanceof String) || !row.getString("content_hash").matches("[a-fA-F0-9]{64}"))
                    throw invalid("复盘条目缺少原始版本标记");
                if (!row.isNull("deleted_at") && !row.optString("deleted_at").isEmpty()) throw invalid("已删除条目不能作为当前完整清单导入");
                if (!"snapshots".equals(key) && !selected.equals(row.opt("account"))) throw invalid("复盘集合混入其他账号");
                if (++count > MAX_ROWS) throw invalid("复盘资料超过 20,000 条完整读取预算");
            }
            if ("articles".equals(key)) articles = ids;
            if ("benchmarkAccounts".equals(key)) benchmarks = ids;
        }
        JSONArray snapshots = input.getJSONArray("snapshots");
        for (int i = 0; i < snapshots.length(); i++)
            if (!articles.contains(snapshots.getJSONObject(i).optString("article_id"))) throw invalid("快照缺少当前账号文章关联");
        JSONArray references = input.getJSONArray("benchmarkArticles");
        for (int i = 0; i < references.length(); i++)
            if (!benchmarks.contains(references.getJSONObject(i).optString("benchmark_account_id"))) throw invalid("爆文缺少当前账号对标关联");
        return new JSONObject(input.toString());
    }

    public Entry read(String account) throws Exception {
        String selected = ReviewReader.account(account);
        synchronized (LOCK) {
            File file = file(selected, false); if (file == null) return null;
            if (!file.isFile() && !new File(file.getPath() + ".bak").isFile()) return null;
            restoreLegacyBackup(file);
            JSONObject record;
            try (InputStream input = new AtomicFile(file).openRead()) { record = parse(input, MAX_FILE); }
            if (!FORMAT.equals(record.opt("format")) || !selected.equals(record.opt("account"))
                    || !(record.opt("payload_json") instanceof String) || !(record.opt("saved_at") instanceof Number))
                throw invalid("本机复盘副本格式无法核对");
            String encoded = record.getString("payload_json"), source = record.optString("source");
            String sourceScope = record.optString("verified_source_scope");
            if (!source.matches("user_import|explicit_remote_read") || record.getLong("saved_at") < 0
                    || sourceScope.length() > 4096 || "explicit_remote_read".equals(source) && sourceScope.isEmpty()
                    || !sha(encoded).equals(record.opt("sha256"))) throw invalid("本机复盘副本校验失败");
            return new Entry(validate(new JSONObject(encoded), selected), record.getLong("saved_at"), source, sourceScope);
        }
    }

    public Entry save(String account, ModuleData data, long savedAt, String source) throws Exception {
        return save(account, data, savedAt, source, "");
    }
    /** A remote identity is recorded only from ModuleRuntime's fresh scopedLoaded callback. */
    public Entry save(String account, ModuleData data, long savedAt, String source, String verifiedScope) throws Exception {
        String selected = ReviewReader.account(account);
        if (data == null || !data.complete || savedAt < 0 || source == null || !source.matches("user_import|explicit_remote_read")
                || verifiedScope == null || verifiedScope.length() > 4096 || "explicit_remote_read".equals(source) && verifiedScope.isEmpty())
            throw invalid("只保存明确取得的完整复盘数据");
        String encoded = validate(data.payload, selected).toString();
        JSONObject record = new JSONObject().put("format", FORMAT).put("account", selected).put("source", source)
                .put("saved_at", savedAt).put("payload_json", encoded).put("sha256", sha(encoded)).put("verified_source_scope", verifiedScope);
        byte[] bytes = record.toString().getBytes(StandardCharsets.UTF_8);
        if (bytes.length > MAX_FILE) throw invalid("本机复盘副本超出保存预算");
        synchronized (LOCK) {
            File file = file(selected, true); long occupied = 0; File[] children = directory.listFiles();
            if (children == null) throw invalid("无法核对本机复盘目录");
            for (File child : children) {
                if (!child.isFile() || !child.getCanonicalFile().getParentFile().equals(directory.getCanonicalFile()))
                    throw invalid("本机复盘目录包含异常路径");
                occupied += child.length();
            }
            if (occupied > MAX_DIRECTORY - bytes.length) throw invalid("本机复盘空间已满，原资料保留");
            restoreLegacyBackup(file);
            File pending = new File(file.getPath() + ".new");
            try {
                if (Thread.currentThread().isInterrupted()) throw new InterruptedException("复盘保存已取消");
                try (FileOutputStream stream = new FileOutputStream(pending)) {
                    stream.write(bytes); stream.getFD().sync();
                }
                if (Thread.currentThread().isInterrupted()) throw new InterruptedException("复盘保存已取消");
                // AtomicFile.finishWrite only logs a failed rename. Require a successful same-directory replacement.
                replace(pending, file);
                Entry result = read(selected);
                if (result == null || result.savedAt != savedAt || !source.equals(result.source) || !verifiedScope.equals(result.verifiedSourceScope)
                        || !sha(result.data.payload.toString()).equals(sha(encoded)))
                    throw invalid("本机复盘保存结果未通过核验");
                return result;
            } catch (Exception failure) {
                try { Files.deleteIfExists(pending.toPath()); }
                catch (IOException cleanup) { failure.addSuppressed(cleanup); }
                throw failure;
            }
        }
    }

    private static void restoreLegacyBackup(File file) throws IOException {
        File backup = new File(file.getPath() + ".bak");
        if (backup.isFile()) replace(backup, file);
    }

    private static void replace(File from, File to) throws IOException {
        Files.move(from.toPath(), to.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
    }

    JSONObject backupSnapshot(ModuleBackupSnapshot.Budget budget) throws Exception {
        synchronized (LOCK) {
            File[] files = ModuleBackupSnapshot.stableDirectory(directory, owner);
            JSONArray entries = new JSONArray(); Set<String> accounts = new HashSet<>();
            if (files != null) for (File file : files) {
                ModuleBackupSnapshot.interrupted();
                JSONObject record;
                try (InputStream input = new FileInputStream(file)) { record = parse(input, MAX_FILE); }
                if (!(record.opt("account") instanceof String)) throw invalid("复盘备份无法识别账号");
                String account = record.getString("account");
                if (!file.getName().equals(sha(account) + ".json") || !accounts.add(account))
                    throw invalid("复盘文件与账号不一致或重复；未跳过");
                Entry entry = read(account);
                if (entry == null) throw invalid("复盘资料在冻结期间改变");
                JSONObject row = ModuleBackupSnapshot.entry(account, entry.savedAt,
                        new JSONObject().put("source", entry.source).put("verified_source_scope", entry.verifiedSourceScope), entry.data.payload);
                budget.add(row); entries.put(row);
            }
            return ModuleBackupSnapshot.section(files != null, entries);
        }
    }

    /** Enumerate identifiers only; do not materialize or validate all account payloads together. */
    java.util.List<String> backupAccounts() throws Exception {
        synchronized(LOCK) {
            File[] files=ModuleBackupSnapshot.stableDirectory(directory,owner);
            java.util.List<String> result=new java.util.ArrayList<>();Set<String> seen=new HashSet<>();
            if(files!=null)for(File file:files){ModuleBackupSnapshot.interrupted();JSONObject record;
                try(InputStream input=new FileInputStream(file)){record=parse(input,MAX_FILE);}
                if(!(record.opt("account") instanceof String))throw invalid("复盘账号清单无法核对");
                String account=ReviewReader.account(record.getString("account"));
                if(!file.getName().equals(sha(account)+".json")||!seen.add(account))throw invalid("复盘账号与文件不匹配");result.add(account);
            }return result;
        }
    }
    JSONObject backupSnapshot(ModuleBackupSnapshot.Budget budget,String account) throws Exception {
        synchronized(LOCK){
            String selected=ReviewReader.account(account);File file=file(selected,false);
            if(file==null||!ModuleBackupSnapshot.stableFile(file,directory))throw invalid("所选复盘账号已不在本机；未导出空副本");
            Entry entry=read(selected);if(entry==null)throw invalid("所选复盘资料在冻结期间改变");
            JSONObject row=ModuleBackupSnapshot.entry(selected,entry.savedAt,new JSONObject().put("source",entry.source).put("verified_source_scope",entry.verifiedSourceScope),entry.data.payload);
            budget.add(row);return ModuleBackupSnapshot.section(true,new JSONArray().put(row));
        }
    }

    /** Only an explicitly selected SAF stream is accepted. No URI, fetch, upload or permission side effect here. */
    public static ModuleData importData(InputStream input, String account) throws Exception {
        JSONObject envelope = parse(input, MAX_BYTES + 16384L);
        if (!FORMAT.equals(envelope.opt("format")) || !ReviewReader.account(account).equals(envelope.opt("account"))
                || !(envelope.opt("data") instanceof JSONObject)) throw invalid("请选择该账号的完整原生复盘 JSON");
        return ModuleData.complete(validate(envelope.getJSONObject("data"), account));
    }
    public static JSONObject exportData(ModuleData data, String account) throws Exception {
        if (data == null || !data.complete) throw invalid("不能导出未完成的复盘读取");
        return new JSONObject().put("format", FORMAT).put("account", ReviewReader.account(account))
                .put("data", validate(data.payload, account));
    }
    private static JSONObject parse(InputStream input, long limit) throws Exception {
        if (input == null) throw invalid("无法打开所选复盘文件");
        ByteArrayOutputStream output = new ByteArrayOutputStream(); byte[] buffer = new byte[8192]; int n;
        while ((n = input.read(buffer)) != -1) {
            if (Thread.currentThread().isInterrupted()) throw new InterruptedException("本机复盘读取已取消");
            if (output.size() > limit - n) throw invalid("复盘文件超出完整读取预算");
            output.write(buffer, 0, n);
        }
        String text = StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(output.toByteArray())).toString();
        boolean quoted=false, escaped=false; int depth=0;
        for(int i=0;i<text.length();i++){char ch=text.charAt(i);if(quoted){if(escaped)escaped=false;else if(ch=='\\')escaped=true;else if(ch=='"')quoted=false;}
            else if(ch=='"')quoted=true;else if(ch=='{'||ch=='['){if(++depth>64)throw invalid("复盘 JSON 嵌套超过安全读取上限");}else if(ch=='}'||ch==']')depth--;}
        JSONTokener parser = new JSONTokener(text); Object result = parser.nextValue();
        if (!(result instanceof JSONObject) || parser.nextClean() != 0) throw invalid("复盘文件不是完整 JSON 对象");
        return (JSONObject) result;
    }
    private File file(String account, boolean create) throws Exception {
        if (!directory.exists()) { if (!create) return null; if (!directory.mkdirs()) throw invalid("无法创建本机复盘目录"); }
        if (!directory.isDirectory() || java.nio.file.Files.isSymbolicLink(directory.toPath())
                || !directory.getCanonicalFile().getParentFile().equals(owner.getCanonicalFile()))
            throw invalid("本机复盘目录路径异常");
        File target = new File(directory, sha(account) + ".json");
        for (String suffix : new String[]{"", ".bak", ".new"}) {
            File item = new File(target.getPath() + suffix);
            if (java.nio.file.Files.isSymbolicLink(item.toPath()) || item.exists()
                    && (!item.isFile() || !item.getCanonicalFile().getParentFile().equals(directory.getCanonicalFile())))
                throw invalid("本机复盘文件路径异常");
        }
        return target;
    }
    private static boolean uuid(Object value) { return value instanceof String && ((String) value).matches("[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}"); }
    private static void validateText(Object value,int depth)throws Exception {
        if(depth>64)throw invalid("复盘资料嵌套超过安全上限");
        if(value instanceof String){String text=(String)value;for(int i=0;i<text.length();i++){char ch=text.charAt(i);if(Character.isHighSurrogate(ch)){if(++i>=text.length()||!Character.isLowSurrogate(text.charAt(i)))throw invalid("复盘文字包含无法完整保留的字符");}else if(Character.isLowSurrogate(ch))throw invalid("复盘文字包含无法完整保留的字符");}}
        else if(value instanceof JSONObject){JSONObject object=(JSONObject)value;java.util.Iterator<String> keys=object.keys();while(keys.hasNext()){String key=keys.next();validateText(key,depth+1);validateText(object.opt(key),depth+1);}}
        else if(value instanceof JSONArray){JSONArray array=(JSONArray)value;for(int i=0;i<array.length();i++)validateText(array.opt(i),depth+1);}
    }
    private static IOException invalid(String message) { return new IOException(message); }
    private static String sha(String text) throws Exception {
        byte[] bytes = MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8));
        StringBuilder out = new StringBuilder(); for (byte b : bytes) out.append(String.format(java.util.Locale.ROOT, "%02x", b & 255)); return out.toString();
    }
}
