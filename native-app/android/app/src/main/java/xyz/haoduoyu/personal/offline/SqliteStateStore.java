package xyz.haoduoyu.personal.offline;

import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteDatabaseCorruptException;
import android.database.sqlite.SQLiteException;
import android.database.sqlite.SQLiteOpenHelper;
import org.json.JSONArray;
import org.json.JSONObject;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/**
 * Durable local authority. Schema 2 replaces individual entities, drafts and
 * operations, rather than deleting/reinserting the whole state on every edit.
 * Values are chunked to avoid CursorWindow limits. Schema-1 bytes are retained.
 */
public final class SqliteStateStore extends SQLiteOpenHelper implements LegacyMigrationCoordinator.Source {
    private static final int CHUNK_BYTES = 256 * 1024;
    private static final int MAX_BYTES = 32 * 1024 * 1024;
    private static final int MAX_CHUNKS = MAX_BYTES / CHUNK_BYTES;
    private Loaded cached;
    private long cachedDataVersion = -1, cachedChanges = -1;

    public SqliteStateStore(Context context) {
        super(context.getApplicationContext(), "haoduoyu-offline.db", null, 2, database -> {
            throw new SQLiteDatabaseCorruptException("本机数据库无法安全读取；原 DB/WAL/SHM 文件保留，未清空或重新初始化");
        });
        setWriteAheadLoggingEnabled(false);
    }

    @Override public void onConfigure(SQLiteDatabase database) {
        database.disableWriteAheadLogging();
        database.setForeignKeyConstraintsEnabled(true);
        try (Cursor mode = database.rawQuery("PRAGMA journal_mode=DELETE", null)) {
            if (!mode.moveToFirst() || !"delete".equalsIgnoreCase(mode.getString(0)))
                throw new SQLiteException("Durable local journal mode could not be configured; existing data preserved");
        }
        database.execSQL("PRAGMA synchronous=FULL");
        if (scalar(database, "PRAGMA synchronous") != 2)
            throw new SQLiteException("FULL local synchronization could not be configured; existing data preserved");
    }

    @Override public void onCreate(SQLiteDatabase database) {
        database.execSQL("CREATE TABLE offline_manifest (id INTEGER PRIMARY KEY CHECK(id=1), "
                + "length_bytes INTEGER NOT NULL CHECK(length_bytes BETWEEN 1 AND 33554432), "
                + "sha256 TEXT NOT NULL CHECK(length(sha256)=64), "
                + "chunk_count INTEGER NOT NULL CHECK(chunk_count BETWEEN 1 AND 128))");
        database.execSQL("CREATE TABLE offline_chunks (chunk_index INTEGER PRIMARY KEY CHECK(chunk_index>=0), "
                + "payload BLOB NOT NULL CHECK(length(payload) BETWEEN 1 AND 262144))");
        createNativeTables(database);
    }

    private static void createNativeTables(SQLiteDatabase database) {
        database.execSQL("CREATE TABLE native_state (id INTEGER PRIMARY KEY CHECK(id=1), "
                + "length_bytes INTEGER NOT NULL CHECK(length_bytes BETWEEN 2 AND 33554432), "
                + "sha256 TEXT NOT NULL CHECK(length(sha256)=64), generation INTEGER NOT NULL CHECK(generation>0), "
                + "legacy_sha256 TEXT, legacy_canonical_sha256 TEXT)");
        database.execSQL("CREATE TABLE native_sections (section TEXT PRIMARY KEY, kind TEXT NOT NULL "
                + "CHECK(kind IN ('object','array','value')), entry_count INTEGER NOT NULL CHECK(entry_count>=0))");
        database.execSQL("CREATE TABLE native_items (section TEXT NOT NULL, item_key TEXT NOT NULL, "
                + "ordinal INTEGER NOT NULL CHECK(ordinal>=0), length_bytes INTEGER NOT NULL CHECK(length_bytes BETWEEN 1 AND 33554432), "
                + "sha256 TEXT NOT NULL CHECK(length(sha256)=64), chunk_count INTEGER NOT NULL CHECK(chunk_count BETWEEN 1 AND 128), "
                + "PRIMARY KEY(section,item_key), FOREIGN KEY(section) REFERENCES native_sections(section) ON DELETE CASCADE)");
        database.execSQL("CREATE TABLE native_chunks (section TEXT NOT NULL, item_key TEXT NOT NULL, "
                + "chunk_index INTEGER NOT NULL CHECK(chunk_index>=0), payload BLOB NOT NULL CHECK(length(payload) BETWEEN 1 AND 262144), "
                + "PRIMARY KEY(section,item_key,chunk_index), FOREIGN KEY(section,item_key) REFERENCES native_items(section,item_key) ON DELETE CASCADE)");
    }

    @Override public void onUpgrade(SQLiteDatabase database, int oldVersion, int newVersion) {
        if (oldVersion != 1 || newVersion != 2)
            throw new SQLiteException("Unsupported local database version; data was preserved");
        // SQLiteOpenHelper owns the transaction and version update. A rejected
        // migration rolls back new tables and leaves every original byte intact.
        try {
            createNativeTables(database);
            byte[] original = readLegacy(database);
            if (original != null) {
                Encoded initial = encode(new JSONObject(strictUtf8(original)));
                persist(database, initial, null, digest(original), initial.hash);
                loadNative(database);
            }
        } catch (Exception failure) {
            SQLiteException error = new SQLiteException("本机资料升级未完成，旧数据库与版本保留；" + failure.getMessage());
            error.initCause(failure);
            throw error;
        }
    }

    @Override public synchronized JSONObject read() throws Exception {
        SQLiteDatabase database = getReadableDatabase();
        Loaded loaded;
        long dataVersion, changes;
        database.beginTransactionNonExclusive();
        try {
            loaded = ensureLoaded(database);
            dataVersion = scalar(database, "PRAGMA data_version");
            changes = scalar(database, "SELECT total_changes()");
            database.setTransactionSuccessful();
        } finally { database.endTransaction(); }
        remember(loaded, dataVersion, changes);
        return loaded == null ? null : loaded.document;
    }

    /** Current authoritative state, not a stale pre-upgrade queue. */
    @Override public synchronized byte[] readRawPayload() throws Exception {
        SQLiteDatabase database = getReadableDatabase();
        Loaded loaded;
        byte[] result;
        long dataVersion, changes;
        database.beginTransactionNonExclusive();
        try {
            loaded = ensureLoaded(database);
            result = loaded == null ? null : canonicalBytes(loaded.document);
            if (loaded != null && loaded.header.hash.equals(loaded.header.legacyCanonicalHash)) {
                byte[] original = readLegacy(database);
                if (original == null || !digest(original).equals(loaded.header.legacyHash))
                    throw invalid("升级前原始资料摘要不一致");
                result = original;
            }
            dataVersion = scalar(database, "PRAGMA data_version");
            changes = scalar(database, "SELECT total_changes()");
            database.setTransactionSuccessful();
        } finally { database.endTransaction(); }
        remember(loaded, dataVersion, changes);
        return result;
    }

    /** Exact schema-1 source bytes for an explicit original-data export. */
    public synchronized byte[] readLegacyRawPayload() throws Exception {
        SQLiteDatabase database = getReadableDatabase();
        database.beginTransactionNonExclusive();
        try {
            byte[] result = readLegacy(database);
            database.setTransactionSuccessful();
            return result;
        } finally { database.endTransaction(); }
    }

    @Override public synchronized void write(JSONObject document) throws Exception {
        if (document == null) throw new IllegalArgumentException("本机数据不能为空");
        Encoded next = encode(document);
        SQLiteDatabase database = getWritableDatabase();
        Loaded previous, committed;
        long dataVersion, changes;
        database.beginTransaction();
        try {
            Header actual = header(database);
            if (cached != null && actual != null && actual.generation == cached.header.generation
                    && actual.hash.equals(cached.header.hash)
                    && cachedDataVersion == scalar(database, "PRAGMA data_version")
                    && cachedChanges == scalar(database, "SELECT total_changes()")) previous = cached;
            else previous = ensureLoaded(database);
            if (previous == null || !previous.header.hash.equals(next.hash))
                persist(database, next, previous, previous == null ? null : previous.header.legacyHash,
                        previous == null ? null : previous.header.legacyCanonicalHash);
            Header saved = header(database);
            if (saved == null || !saved.hash.equals(next.hash)) throw invalid("本机状态清单未确认");
            committed = next.loaded(saved);
            dataVersion = scalar(database, "PRAGMA data_version");
            changes = scalar(database, "SELECT total_changes()");
            database.setTransactionSuccessful();
        } finally { database.endTransaction(); }
        remember(committed, dataVersion, changes);
    }

    private Loaded ensureLoaded(SQLiteDatabase database) throws Exception {
        if (header(database) != null) return loadNative(database);
        if (scalar(database, "SELECT count(*) FROM native_sections") != 0
                || scalar(database, "SELECT count(*) FROM native_items") != 0
                || scalar(database, "SELECT count(*) FROM native_chunks") != 0)
            throw invalid("缺少本机行级清单");
        byte[] original = readLegacy(database);
        if (original == null) return null;
        Encoded initial = encode(new JSONObject(strictUtf8(original)));
        persist(database, initial, null, digest(original), initial.hash);
        return loadNative(database);
    }

    private void remember(Loaded loaded, long dataVersion, long changes) {
        cached = loaded;
        // Capture these before releasing the transaction. A concurrent helper
        // committing immediately afterwards must invalidate, not bless, this cache.
        cachedDataVersion = dataVersion;
        cachedChanges = changes;
    }

    private static final class Key {
        final String section, name;
        Key(String section, String name) { this.section = section; this.name = name; }
        String[] args() { return new String[]{section, name}; }
        @Override public boolean equals(Object value) {
            return value instanceof Key && section.equals(((Key) value).section) && name.equals(((Key) value).name);
        }
        @Override public int hashCode() { return 31 * section.hashCode() + name.hashCode(); }
    }
    private static final class Section {
        final String kind; final int count;
        Section(String kind, int count) { this.kind = kind; this.count = count; }
    }
    private static final class Item {
        final Key key; final int ordinal, length, chunks; final String hash; final byte[] bytes;
        Item(Key key, int ordinal, int length, int chunks, String hash, byte[] bytes) {
            this.key = key; this.ordinal = ordinal; this.length = length; this.chunks = chunks; this.hash = hash; this.bytes = bytes;
        }
        Item metadata() { return new Item(key, ordinal, length, chunks, hash, null); }
    }
    private static final class Header {
        final int length; final String hash, legacyHash, legacyCanonicalHash; final long generation;
        Header(int length, String hash, long generation, String legacyHash, String legacyCanonicalHash) {
            this.length = length; this.hash = hash; this.generation = generation;
            this.legacyHash = legacyHash; this.legacyCanonicalHash = legacyCanonicalHash;
        }
    }
    private static final class Loaded {
        final JSONObject document; final Header header;
        final Map<String, Section> sections; final Map<Key, Item> items;
        Loaded(JSONObject document, Header header, Map<String, Section> sections, Map<Key, Item> items) {
            this.document = document; this.header = header; this.sections = sections; this.items = items;
        }
    }
    private static final class Encoded {
        final JSONObject document; final int length; final String hash;
        final Map<String, Section> sections = new LinkedHashMap<>();
        final Map<Key, Item> items = new LinkedHashMap<>();
        Encoded(JSONObject document, byte[] raw) throws Exception {
            this.document = document; length = raw.length; hash = digest(raw);
        }
        Loaded loaded(Header header) {
            Map<Key, Item> metadata = new HashMap<>();
            for (Item item : items.values()) metadata.put(item.key, item.metadata());
            return new Loaded(document, header, sections, metadata);
        }
    }

    private static Encoded encode(JSONObject document) throws Exception {
        byte[] encoded = canonicalBytes(document);
        if (encoded.length < 2 || encoded.length > MAX_BYTES) throw invalid("本机数据超过存储安全容量");
        Encoded result = new Encoded(new JSONObject(strictUtf8(encoded)), encoded);
        for (String section : JsonUtil.keys(result.document)) {
            Object value = result.document.get(section);
            if (value instanceof JSONObject) {
                JSONObject object = (JSONObject) value;
                result.sections.put(section, new Section("object", object.length()));
                int order = 0;
                for (String name : JsonUtil.keys(object)) add(result, section, name, order++, object.get(name));
            } else if (value instanceof JSONArray) {
                JSONArray array = (JSONArray) value;
                result.sections.put(section, new Section("array", array.length()));
                Set<String> used = new HashSet<>();
                for (int index = 0; index < array.length(); index++) {
                    Object element = array.get(index);
                    add(result, section, stableKey(element, index, used), index, element);
                }
            } else {
                result.sections.put(section, new Section("value", 1));
                add(result, section, "", 0, value);
            }
        }
        return result;
    }
    private static String stableKey(Object value, int index, Set<String> used) {
        if (value instanceof JSONObject) {
            JSONObject object = (JSONObject) value;
            for (String field : new String[]{"op_id", "conflict_id", "id"}) {
                Object id = object.opt(field);
                if (id instanceof String && !((String) id).isEmpty() && ((String) id).length() <= 512) {
                    String key = field + ":" + id;
                    if (used.add(key)) return key;
                }
            }
        }
        String key = "index:" + index; used.add(key); return key;
    }
    private static void add(Encoded encoded, String section, String name, int ordinal, Object value) throws Exception {
        byte[] bytes = canonicalBytes(value); Key key = new Key(section, name);
        encoded.items.put(key, new Item(key, ordinal, bytes.length, (bytes.length + CHUNK_BYTES - 1) / CHUNK_BYTES, digest(bytes), bytes));
    }

    private static void persist(SQLiteDatabase database, Encoded next, Loaded previous,
                                String legacyHash, String legacyCanonicalHash) throws Exception {
        Map<String, Section> oldSections = previous == null ? new HashMap<>() : previous.sections;
        Map<Key, Item> oldItems = previous == null ? new HashMap<>() : previous.items;
        Set<String> replacedSections = new HashSet<>();
        for (Map.Entry<String, Section> entry : oldSections.entrySet()) {
            Section target = next.sections.get(entry.getKey());
            if (target == null || !target.kind.equals(entry.getValue().kind)) {
                database.delete("native_sections", "section=?", new String[]{entry.getKey()});
                replacedSections.add(entry.getKey());
            }
        }
        for (Map.Entry<String, Section> entry : next.sections.entrySet()) {
            Section old = replacedSections.contains(entry.getKey()) ? null : oldSections.get(entry.getKey());
            if (old == null || old.count != entry.getValue().count) {
                ContentValues values = new ContentValues(); values.put("section", entry.getKey());
                values.put("kind", entry.getValue().kind); values.put("entry_count", entry.getValue().count);
                if (old == null) database.insertOrThrow("native_sections", null, values);
                else if (database.update("native_sections", values, "section=?", new String[]{entry.getKey()}) != 1)
                    throw invalid("本机分类写入失败");
            }
        }
        for (Item old : oldItems.values()) {
            if (!replacedSections.contains(old.key.section) && !next.items.containsKey(old.key))
                database.delete("native_items", "section=? AND item_key=?", old.key.args());
        }
        for (Item item : next.items.values()) {
            Item old = replacedSections.contains(item.key.section) ? null : oldItems.get(item.key);
            boolean contentChanged = old == null || old.length != item.length || !old.hash.equals(item.hash);
            if (!contentChanged && old.ordinal == item.ordinal) continue;
            ContentValues values = new ContentValues();
            values.put("section", item.key.section); values.put("item_key", item.key.name); values.put("ordinal", item.ordinal);
            values.put("length_bytes", item.length); values.put("sha256", item.hash); values.put("chunk_count", item.chunks);
            if (old == null) database.insertOrThrow("native_items", null, values);
            else if (database.update("native_items", values, "section=? AND item_key=?", item.key.args()) != 1)
                throw invalid("本机条目写入失败");
            if (contentChanged) {
                if (old != null) database.delete("native_chunks", "section=? AND item_key=?", item.key.args());
                for (int index = 0; index < item.chunks; index++) {
                    int start = index * CHUNK_BYTES;
                    ContentValues chunk = new ContentValues(); chunk.put("section", item.key.section); chunk.put("item_key", item.key.name);
                    chunk.put("chunk_index", index);
                    chunk.put("payload", Arrays.copyOfRange(item.bytes, start, Math.min(item.length, start + CHUNK_BYTES)));
                    database.insertOrThrow("native_chunks", null, chunk);
                }
            }
        }
        ContentValues header = new ContentValues(); header.put("id", 1); header.put("length_bytes", next.length);
        header.put("sha256", next.hash); header.put("generation", previous == null ? 1 : previous.header.generation + 1);
        if (legacyHash == null) header.putNull("legacy_sha256"); else header.put("legacy_sha256", legacyHash);
        if (legacyCanonicalHash == null) header.putNull("legacy_canonical_sha256"); else header.put("legacy_canonical_sha256", legacyCanonicalHash);
        if (previous == null) database.insertOrThrow("native_state", null, header);
        else if (database.update("native_state", header, "id=1", null) != 1) throw invalid("本机状态清单写入失败");
    }

    private static Header header(SQLiteDatabase database) throws Exception {
        try (Cursor cursor = database.query("native_state", new String[]{"length_bytes", "sha256", "generation", "legacy_sha256", "legacy_canonical_sha256"},
                "id=1", null, null, null, null)) {
            if (!cursor.moveToFirst()) return null;
            long length = cursor.getLong(0), generation = cursor.getLong(2);
            String hash = cursor.getString(1), legacy = cursor.isNull(3) ? null : cursor.getString(3), canonical = cursor.isNull(4) ? null : cursor.getString(4);
            if (length < 2 || length > MAX_BYTES || generation < 1 || !validHash(hash)
                    || (legacy == null) != (canonical == null) || legacy != null && (!validHash(legacy) || !validHash(canonical)) || cursor.moveToNext())
                throw invalid("本机行级清单无效");
            return new Header((int) length, hash, generation, legacy, canonical);
        }
    }

    private static Loaded loadNative(SQLiteDatabase database) throws Exception {
        Header header = header(database);
        if (header == null) throw invalid("缺少本机行级清单");
        JSONObject document = new JSONObject();
        Map<String, Section> sections = new LinkedHashMap<>(); Map<Key, Item> items = new HashMap<>();
        long totalPayload = 0;
        try (Cursor cursor = database.query("native_sections", new String[]{"section", "kind", "entry_count"}, null, null, null, null, "section ASC")) {
            while (cursor.moveToNext()) {
                String section = cursor.getString(0), kind = cursor.getString(1); long rawCount = cursor.getLong(2);
                if (rawCount < 0 || rawCount > MAX_BYTES || !("object".equals(kind) || "array".equals(kind) || "value".equals(kind))
                        || "value".equals(kind) && rawCount != 1) throw invalid("本机分类清单无效");
                int expected = (int) rawCount; sections.put(section, new Section(kind, expected));
                JSONObject object = new JSONObject(); JSONArray array = new JSONArray(); Object scalar = null; int order = 0;
                try (Cursor rows = database.query("native_items", new String[]{"item_key", "ordinal", "length_bytes", "sha256", "chunk_count"},
                        "section=?", new String[]{section}, null, null, "ordinal ASC, item_key ASC")) {
                    while (rows.moveToNext()) {
                        String name = rows.getString(0), hash = rows.getString(3);
                        long rawLength = rows.getLong(2), rawChunks = rows.getLong(4);
                        if (order >= expected || rows.getLong(1) != order || rawLength < 1 || rawLength > MAX_BYTES
                                || rawChunks != (rawLength + CHUNK_BYTES - 1) / CHUNK_BYTES || rawChunks > MAX_CHUNKS || !validHash(hash))
                            throw invalid("本机条目清单无效");
                        totalPayload += rawLength;
                        if (totalPayload > MAX_BYTES) throw invalid("本机条目总长度无效");
                        Key key = new Key(section, name);
                        byte[] bytes = readItem(database, key, (int) rawLength, (int) rawChunks, hash);
                        JSONArray wrapper = new JSONArray("[" + strictUtf8(bytes) + "]");
                        if (wrapper.length() != 1) throw invalid("本机条目JSON格式无效");
                        Object value = wrapper.get(0);
                        if ("object".equals(kind)) object.put(name, value);
                        else if ("array".equals(kind)) array.put(value);
                        else { if (!name.isEmpty()) throw invalid("本机标量键无效"); scalar = value; }
                        items.put(key, new Item(key, order, (int) rawLength, (int) rawChunks, hash, null)); order++;
                    }
                }
                if (order != expected) throw invalid("本机条目缺失");
                document.put(section, "object".equals(kind) ? object : "array".equals(kind) ? array : scalar);
            }
        }
        long chunks = 0; for (Item item : items.values()) chunks += item.chunks;
        if (scalar(database, "SELECT count(*) FROM native_items") != items.size()
                || scalar(database, "SELECT count(*) FROM native_chunks") != chunks) throw invalid("本机存在无主条目或分块");
        byte[] bytes = canonicalBytes(document);
        if (bytes.length != header.length || !digest(bytes).equals(header.hash)) throw invalid("本机完整状态摘要不一致");
        return new Loaded(document, header, sections, items);
    }

    private static byte[] readItem(SQLiteDatabase database, Key key, int length, int count, String hash) throws Exception {
        ByteArrayOutputStream output = new ByteArrayOutputStream(length); int index = 0;
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        try (Cursor cursor = database.query("native_chunks", new String[]{"chunk_index", "payload"},
                "section=? AND item_key=?", key.args(), null, null, "chunk_index ASC")) {
            while (cursor.moveToNext()) {
                if (index >= count || cursor.getLong(0) != index) throw invalid("本机条目分块缺失或乱序");
                byte[] chunk = cursor.getBlob(1);
                if (chunk == null || chunk.length != Math.min(CHUNK_BYTES, length - index * CHUNK_BYTES)) throw invalid("本机条目分块长度无效");
                output.write(chunk); digest.update(chunk); index++;
            }
        }
        if (index != count || output.size() != length || !hex(digest.digest()).equals(hash)) throw invalid("本机条目分块摘要不一致");
        return output.toByteArray();
    }

    private static byte[] readLegacy(SQLiteDatabase database) throws Exception {
        final int length, expectedChunks; final String expectedHash;
        try (Cursor cursor = database.query("offline_manifest", new String[]{"length_bytes", "sha256", "chunk_count"}, "id=1", null, null, null, null)) {
            if (!cursor.moveToFirst()) {
                if (scalar(database, "SELECT count(*) FROM offline_chunks") != 0) throw invalid("缺少旧版分块清单");
                return null;
            }
            long rawLength = cursor.getLong(0), rawCount = cursor.getLong(2); expectedHash = cursor.getString(1);
            if (rawLength < 1 || rawLength > MAX_BYTES || rawCount < 1 || rawCount > MAX_CHUNKS
                    || rawCount != (rawLength + CHUNK_BYTES - 1) / CHUNK_BYTES || !validHash(expectedHash) || cursor.moveToNext())
                throw invalid("旧版分块清单无效");
            length = (int) rawLength; expectedChunks = (int) rawCount;
        }
        ByteArrayOutputStream output = new ByteArrayOutputStream(length); int index = 0;
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        try (Cursor cursor = database.query("offline_chunks", new String[]{"chunk_index", "payload"}, null, null, null, null, "chunk_index ASC")) {
            while (cursor.moveToNext()) {
                if (index >= expectedChunks || cursor.getLong(0) != index) throw invalid("旧版分块缺失、重复或乱序");
                byte[] chunk = cursor.getBlob(1);
                if (chunk == null || chunk.length != Math.min(CHUNK_BYTES, length - index * CHUNK_BYTES)) throw invalid("旧版分块长度不一致");
                output.write(chunk); digest.update(chunk); index++;
            }
        }
        if (index != expectedChunks || output.size() != length || !hex(digest.digest()).equals(expectedHash)) throw invalid("旧版分块摘要不一致");
        byte[] bytes = output.toByteArray(); new JSONObject(strictUtf8(bytes)); return bytes;
    }

    private static long scalar(SQLiteDatabase database, String sql) {
        try (Cursor cursor = database.rawQuery(sql, null)) {
            if (!cursor.moveToFirst()) throw new SQLiteException("本机存储状态无法读取"); return cursor.getLong(0);
        }
    }
    private static byte[] canonicalBytes(Object value) {
        String text = JsonUtil.canonical(value); StringBuilder safe = new StringBuilder(text.length());
        for (int index = 0; index < text.length(); index++) {
            char ch = text.charAt(index);
            if (Character.isHighSurrogate(ch) && index + 1 < text.length() && Character.isLowSurrogate(text.charAt(index + 1))) {
                safe.append(ch).append(text.charAt(++index));
            } else if (Character.isSurrogate(ch)) safe.append(String.format(java.util.Locale.ROOT, "\\u%04x", (int) ch));
            else safe.append(ch);
        }
        return safe.toString().getBytes(StandardCharsets.UTF_8);
    }
    private static String strictUtf8(byte[] payload) throws Exception {
        return StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(payload)).toString();
    }
    private static boolean validHash(String hash) { return hash != null && hash.matches("[a-f0-9]{64}"); }
    private static String digest(byte[] bytes) throws Exception { return hex(MessageDigest.getInstance("SHA-256").digest(bytes)); }
    private static IOException invalid(String reason) { return new IOException(reason + "；原本机数据保留，未清空或重新初始化"); }
    private static String hex(byte[] bytes) {
        char[] alphabet = "0123456789abcdef".toCharArray(), encoded = new char[bytes.length * 2];
        for (int index = 0; index < bytes.length; index++) {
            encoded[index * 2] = alphabet[(bytes[index] & 255) >>> 4]; encoded[index * 2 + 1] = alphabet[bytes[index] & 15];
        }
        return new String(encoded);
    }
}
