package xyz.haoduoyu.personal.modules;

import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteDatabaseCorruptException;
import android.database.sqlite.SQLiteOpenHelper;
import org.json.JSONArray;
import org.json.JSONObject;
import xyz.haoduoyu.personal.offline.JsonUtil;
import java.io.IOException;

/** Device-owned report copies, separate from the core/outbox and remote ModuleCache.
 * Every scope is isolated. Absent remote rows and older exact revisions are never deleted. */
public final class LocalDiagnosisStore extends SQLiteOpenHelper {
    public static final String DATABASE = "haoduoyu-diagnosis.db";
    private static final int MAX_SOURCES = 8;
    private static final long MAX_STORED_BYTES = 64L * 1024 * 1024;
    private final long storageBudget;
    private final java.io.File databaseFile;

    public LocalDiagnosisStore(Context context) { this(context, MAX_STORED_BYTES); }
    LocalDiagnosisStore(Context context, long storageBudget) {
        // Android's default corruption handler deletes the DB and its sidecars.
        // These independent device-owned reports must fail without a destructive reset.
        super(context.getApplicationContext(), DATABASE, null, 1, database -> {
            throw new SQLiteDatabaseCorruptException("本机诊断资料库无法安全读取；未清空或重新初始化，原资料保留");
        });
        if (storageBudget < 1) throw new IllegalArgumentException("Invalid local storage budget");
        this.storageBudget = storageBudget;
        this.databaseFile = context.getApplicationContext().getDatabasePath(DATABASE);
    }
    @Override public void onCreate(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE diagnosis_sources(source_no INTEGER PRIMARY KEY AUTOINCREMENT,scope TEXT NOT NULL UNIQUE,imported_at INTEGER NOT NULL,imported_count INTEGER NOT NULL)");
        db.execSQL("CREATE TABLE diagnosis_runs(scope TEXT NOT NULL,run_id TEXT NOT NULL,payload TEXT NOT NULL,sha256 TEXT NOT NULL,PRIMARY KEY(scope,run_id))");
        db.execSQL("CREATE TABLE diagnosis_revisions(scope TEXT NOT NULL,run_id TEXT NOT NULL,sha256 TEXT NOT NULL,payload TEXT NOT NULL,imported_at INTEGER NOT NULL,PRIMARY KEY(scope,run_id,sha256))");
        db.execSQL("CREATE TABLE diagnosis_selection(slot INTEGER PRIMARY KEY CHECK(slot=1),scope TEXT NOT NULL)");
    }
    @Override public void onUpgrade(SQLiteDatabase db, int oldVersion, int newVersion) {
        throw new IllegalStateException("诊断资料库需要无损升级，未清空资料");
    }

    /** Call only from a fresh complete ModuleRuntime.scopedLoaded result, never readLast/cached.
     * Validation, all rows, provenance, revisions and source selection commit together. */
    public synchronized ModuleData importVerified(String scope, ModuleData incoming, long importedAt) throws Exception {
        validScope(scope);
        if (incoming == null || !incoming.complete || importedAt < 0) throw new IOException("未取得完整且身份已核实的诊断资料");
        JSONObject checked = DiagnosisReader.validate(incoming.payload);
        JSONArray rows = checked.getJSONArray("items");
        DiagnosisReader.interrupted();
        SQLiteDatabase db = getWritableDatabase();
        db.beginTransaction();
        try {
            boolean exists = exists(db, scope);
            if (!exists && sourceCount(db) >= MAX_SOURCES) throw new IOException("本机诊断来源已达容量，现有资料保留");
            ContentValues source = new ContentValues(); source.put("scope", scope); source.put("imported_at", importedAt); source.put("imported_count", rows.length());
            if (exists) {
                if (db.update("diagnosis_sources", source, "scope=?", new String[]{scope}) != 1) throw new IOException("本机来源更新未确认");
            } else if (db.insertOrThrow("diagnosis_sources", null, source) < 0) throw new IOException("本机来源保存失败");
            for (int i = 0; i < rows.length(); i++) {
                DiagnosisReader.interrupted();
                JSONObject row = rows.getJSONObject(i);
                String id = row.getString("id"), payload = row.toString(), hash = JsonUtil.sha256(row);
                ContentValues saved = new ContentValues(); saved.put("scope", scope); saved.put("run_id", id); saved.put("payload", payload); saved.put("sha256", hash);
                ContentValues revision = new ContentValues(saved); revision.put("imported_at", importedAt);
                db.insertWithOnConflict("diagnosis_revisions", null, revision, SQLiteDatabase.CONFLICT_IGNORE);
                if (db.update("diagnosis_runs", saved, "scope=? AND run_id=?", new String[]{scope, id}) == 0) db.insertOrThrow("diagnosis_runs", null, saved);
            }
            if (storedBytes(db) > storageBudget) throw new IOException("本机诊断存储容量不足，本次未导入，既有资料保留");
            ContentValues choice = new ContentValues(); choice.put("slot", 1); choice.put("scope", scope);
            db.insertWithOnConflict("diagnosis_selection", null, choice, SQLiteDatabase.CONFLICT_REPLACE);
            DiagnosisReader.interrupted();
            // Validate the complete committed projection before declaring this transaction successful.
            ModuleData result = read(db, scope);
            DiagnosisReader.interrupted();
            db.setTransactionSuccessful();
            return result;
        } finally { db.endTransaction(); }
    }

    /** No remote identity, HTTP, session or network cache is consulted on a local open. */
    public synchronized ModuleData readSelected() throws Exception {
        DiagnosisReader.interrupted();
        SQLiteDatabase db = getReadableDatabase();
        String scope = "";
        try (Cursor cursor = db.rawQuery("SELECT scope FROM diagnosis_selection WHERE slot=1", null)) {
            if (cursor.moveToFirst()) scope = cursor.getString(0);
        }
        if (scope.isEmpty()) {
            if (sourceCount(db) != 0) throw new IOException("本机诊断来源选择缺失，未自动认领其他来源");
            return ModuleData.complete(new JSONObject().put("local_only", true).put("has_source", false).put("items", new JSONArray()).put("sources", new JSONArray()));
        }
        return read(db, scope);
    }

    public synchronized ModuleData selectSource(String scope) throws Exception {
        validScope(scope);
        SQLiteDatabase db = getWritableDatabase();
        ModuleData result = read(db, scope); // A damaged source never becomes the selected fallback.
        ContentValues selected = new ContentValues(); selected.put("slot", 1); selected.put("scope", scope);
        DiagnosisReader.interrupted();
        db.insertWithOnConflict("diagnosis_selection", null, selected, SQLiteDatabase.CONFLICT_REPLACE);
        return result;
    }

    /** One consistent SQLite transaction containing SELECTs only, including every source and historical revision.
     * API26-34 public transaction methods use BEGIN IMMEDIATE, even on OPEN_READONLY.
     * Open only the EXISTING DB, without CREATE_IF_NECESSARY, not through SQLiteOpenHelper.
     * SQLite may perform normal WAL/journal bookkeeping; no arbitrary physical-byte promise.
     * Never initializes a missing database, changes selection, or restores/upload schedules. */
    synchronized JSONObject backupSnapshot(ModuleBackupSnapshot.Budget budget) throws Exception {return backupSnapshot(budget,null,false);}
    synchronized JSONObject backupSnapshot(ModuleBackupSnapshot.Budget budget,String scope) throws Exception {validScope(scope);return backupSnapshot(budget,scope,false);}
    synchronized JSONArray backupSources() throws Exception {return backupSnapshot(new ModuleBackupSnapshot.Budget(),null,true).getJSONArray("sources");}
    private JSONObject backupSnapshot(ModuleBackupSnapshot.Budget budget,String filter,boolean inventoryOnly) throws Exception {
        ModuleBackupSnapshot.interrupted();
        if (java.nio.file.Files.isSymbolicLink(databaseFile.toPath())) throw new IOException("诊断数据库路径异常");
        for (String suffix : new String[]{"-wal", "-shm", "-journal"})
            if (java.nio.file.Files.isSymbolicLink(new java.io.File(databaseFile.getPath() + suffix).toPath()))
                throw new IOException("诊断数据库恢复文件路径异常");
        if (!databaseFile.exists()) {
            for (String suffix : new String[]{"-wal", "-shm", "-journal"})
                if (new java.io.File(databaseFile.getPath() + suffix).exists()) throw new IOException("诊断库缺失但保留恢复文件；未初始化空库");
            if(filter!=null)throw new IOException("所选诊断来源已不在本机；未导出空副本");
            JSONObject missing=ModuleBackupSnapshot.section(false,new JSONArray());return inventoryOnly?missing.put("sources",new JSONArray()):missing;
        }
        if (!databaseFile.isFile() || databaseFile.length() < 100) throw new IOException("诊断数据库不完整；未创建或初始化空库");
        SQLiteDatabase db = SQLiteDatabase.openDatabase(databaseFile.getPath(), null,
                SQLiteDatabase.OPEN_READWRITE | SQLiteDatabase.NO_LOCALIZED_COLLATORS,
                damaged -> { throw new SQLiteDatabaseCorruptException("诊断备份读取失败；原数据库保留"); });
        try {
            if (db.getVersion() != 1) throw new IOException("诊断数据库版本不支持；未迁移或重置");
            db.beginTransactionNonExclusive();
            try {
                validateBackupColumns(db);
                JSONArray sourceRows = sources(db), entries = new JSONArray();
                String selected = "";
                try (Cursor cursor = db.rawQuery("SELECT scope FROM diagnosis_selection WHERE slot=1", null)) {
                    if (cursor.moveToFirst()) selected = cursor.getString(0);
                }
                java.util.Set<String> knownScopes = new java.util.HashSet<>();
                for (int i = 0; i < sourceRows.length(); i++) {
                    JSONObject source = sourceRows.getJSONObject(i); String scope = source.getString("scope"); knownScopes.add(scope);
                    if(inventoryOnly||filter!=null&&!filter.equals(scope))continue;
                    ModuleData current = read(db, scope); JSONArray revisions = new JSONArray();
                    java.util.Set<String> currentIds = new java.util.HashSet<>();
                    JSONArray currentItems = current.payload.getJSONArray("items");
                    for (int j = 0; j < currentItems.length(); j++) currentIds.add(currentItems.getJSONObject(j).getString("id"));
                    java.util.Set<String> savedRevisions = new java.util.HashSet<>();
                    try (Cursor cursor = db.rawQuery("SELECT run_id,sha256,payload,imported_at FROM diagnosis_revisions WHERE scope=? ORDER BY run_id,imported_at,sha256", new String[]{scope})) {
                        while (cursor.moveToNext()) {
                            ModuleBackupSnapshot.interrupted();
                            JSONObject row = DiagnosisReader.validateRow(new JSONObject(cursor.getString(2)));
                            String id = cursor.getString(0), hash = cursor.getString(1); long at = cursor.getLong(3);
                            if (!currentIds.contains(id) || !id.equals(row.getString("id")) || !hash.equals(JsonUtil.sha256(row)) || at < 0)
                                throw new IOException("诊断历史修订校验失败；没有跳过旧版本");
                            JSONObject revision = new JSONObject().put("run_id", id).put("sha256", hash).put("imported_at", at).put("data", row);
                            budget.add(revision); revisions.put(revision); savedRevisions.add(id + ":" + hash);
                        }
                    }
                    JSONArray items = current.payload.getJSONArray("items");
                    for (int j = 0; j < items.length(); j++) {
                        JSONObject row = items.getJSONObject(j);
                        if (!savedRevisions.contains(row.getString("id") + ":" + JsonUtil.sha256(row)))
                            throw new IOException("诊断当前记录缺少对应历史修订");
                        budget.add(row);
                    }
                    JSONObject data = new JSONObject().put("items", items).put("revisions", revisions);
                    entries.put(ModuleBackupSnapshot.entry(scope, source.getLong("imported_at"), source, data));
                }
                if (sourceRows.length() == 0 && !selected.isEmpty() || sourceRows.length() != 0 && !knownScopes.contains(selected))
                    throw new IOException("诊断来源选择无法核验");
                for (String table : new String[]{"diagnosis_runs", "diagnosis_revisions"})
                    try (Cursor cursor = db.rawQuery("SELECT DISTINCT scope FROM " + table, null)) {
                        while (cursor.moveToNext()) if (!knownScopes.contains(cursor.getString(0))) throw new IOException("诊断资料存在未归属来源；未跳过");
                    }
                ModuleBackupSnapshot.interrupted();
                if(filter!=null&&!knownScopes.contains(filter))throw new IOException("所选诊断来源已不在本机；未导出空副本");
                JSONObject result=ModuleBackupSnapshot.section(true,entries).put("selected_scope",selected);
                if(filter!=null)result.put("selected_scope_included",filter.equals(selected));
                return inventoryOnly?result.put("sources",sourceRows):result;
            } finally { db.endTransaction(); }
        } finally { db.close(); }
    }

    private static void validateBackupColumns(SQLiteDatabase db) throws Exception {
        String[][] tables = {
                {"diagnosis_sources", "source_no,scope,imported_at,imported_count", "typeof(source_no)!='integer' OR typeof(scope)!='text' OR typeof(imported_at)!='integer' OR typeof(imported_count)!='integer' OR imported_count<0 OR imported_count>" + DiagnosisReader.MAX_ROWS},
                {"diagnosis_runs", "scope,run_id,payload,sha256", "typeof(scope)!='text' OR typeof(run_id)!='text' OR typeof(payload)!='text' OR typeof(sha256)!='text'"},
                {"diagnosis_revisions", "scope,run_id,sha256,payload,imported_at", "typeof(scope)!='text' OR typeof(run_id)!='text' OR typeof(payload)!='text' OR typeof(sha256)!='text' OR typeof(imported_at)!='integer'"},
                {"diagnosis_selection", "slot,scope", "typeof(slot)!='integer' OR slot!=1 OR typeof(scope)!='text'"}
        };
        for (String[] table : tables) {
            java.util.Set<String> names = new java.util.HashSet<>();
            try (Cursor cursor = db.rawQuery("PRAGMA table_info(" + table[0] + ")", null)) {
                while (cursor.moveToNext()) names.add(cursor.getString(1));
            }
            if (!names.equals(new java.util.HashSet<>(java.util.Arrays.asList(table[1].split(",")))))
                throw new IOException("诊断表结构不支持；未跳过未知列或迁移资料");
            try (Cursor cursor = db.rawQuery("SELECT count(*),sum(CASE WHEN " + table[2] + " THEN 1 ELSE 0 END) FROM " + table[0], null)) {
                if (!cursor.moveToFirst() || cursor.getLong(0) > 100000 || cursor.getLong(1) > 0)
                    throw new IOException("诊断字段类型异常或记录超限；未转换或截断");
            }
        }
    }

    private ModuleData read(SQLiteDatabase db, String scope) throws Exception {
        validScope(scope);
        JSONArray sources = sources(db);
        JSONObject selected = null;
        for (int i = 0; i < sources.length(); i++) if (scope.equals(sources.getJSONObject(i).getString("scope"))) selected = sources.getJSONObject(i);
        if (selected == null) throw new IOException("本机诊断来源不可读，未代用其他身份资料");
        JSONArray rows = new JSONArray();
        try (Cursor cursor = db.rawQuery("SELECT run_id,payload,sha256 FROM diagnosis_runs WHERE scope=? ORDER BY run_id", new String[]{scope})) {
            while (cursor.moveToNext()) {
                DiagnosisReader.interrupted();
                JSONObject row;
                try { row = new JSONObject(cursor.getString(1)); }
                catch (Exception failure) { throw new IOException("本机诊断记录损坏，原数据未清除", failure); }
                if (!cursor.getString(0).equals(row.optString("id")) || !JsonUtil.sha256(row).equals(cursor.getString(2))) throw new IOException("本机诊断记录完整性校验未通过");
                rows.put(DiagnosisReader.validateRow(row));
            }
        }
        // Same whole-set constraints apply to offline reading. No partial corrupt display.
        JSONObject checked = DiagnosisReader.validate(DiagnosisReader.envelope(rows));
        return ModuleData.complete(checked.put("local_only", true).put("has_source", true).put("scope", scope)
                .put("source_no", selected.getLong("source_no")).put("imported_at", selected.getLong("imported_at"))
                .put("imported_count", selected.getInt("imported_count")).put("sources", sources));
    }
    private static JSONArray sources(SQLiteDatabase db) throws Exception {
        JSONArray result = new JSONArray();
        try (Cursor cursor = db.rawQuery("SELECT source_no,scope,imported_at,imported_count,(SELECT count(*) FROM diagnosis_runs r WHERE r.scope=s.scope) FROM diagnosis_sources s ORDER BY source_no", null)) {
            while (cursor.moveToNext()) {
                String scope = cursor.getString(1); validScope(scope);
                if (cursor.getLong(0) < 1 || cursor.getLong(2) < 0 || cursor.getInt(3) < 0 || cursor.getInt(3) > DiagnosisReader.MAX_ROWS || cursor.getInt(4) < cursor.getInt(3)) throw new IOException("本机诊断来源信息无效");
                result.put(new JSONObject().put("source_no", cursor.getLong(0)).put("scope", scope).put("imported_at", cursor.getLong(2))
                        .put("imported_count", cursor.getInt(3)).put("saved_count", cursor.getInt(4)));
            }
        }
        if (result.length() > MAX_SOURCES) throw new IOException("本机诊断来源数量无效");
        return result;
    }
    private static boolean exists(SQLiteDatabase db, String scope) {
        try (Cursor cursor = db.rawQuery("SELECT source_no FROM diagnosis_sources WHERE scope=?", new String[]{scope})) { return cursor.moveToFirst(); }
    }
    private static int sourceCount(SQLiteDatabase db) {
        try (Cursor cursor = db.rawQuery("SELECT count(*) FROM diagnosis_sources", null)) { if (!cursor.moveToFirst()) throw new IllegalStateException("Source count unavailable"); return cursor.getInt(0); }
    }
    private static long storedBytes(SQLiteDatabase db) {
        try (Cursor cursor = db.rawQuery("SELECT (SELECT coalesce(sum(length(cast(payload AS BLOB))),0) FROM diagnosis_runs)+(SELECT coalesce(sum(length(cast(payload AS BLOB))),0) FROM diagnosis_revisions)", null)) {
            if (!cursor.moveToFirst()) throw new IllegalStateException("Storage budget unavailable"); return cursor.getLong(0);
        }
    }
    private static void validScope(String scope) throws IOException {
        if (scope == null || !scope.matches("[a-f0-9]{64}")) throw new IOException("缺少已验证的诊断资料来源");
    }
}
