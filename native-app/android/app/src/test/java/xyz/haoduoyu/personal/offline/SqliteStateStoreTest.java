package xyz.haoduoyu.personal.offline;

import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteException;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.SQLiteMode;
import java.io.File;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import static org.junit.Assert.*;

/** Real SQLite migration, data-loss prevention and selective-write regressions. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 28)
@SQLiteMode(SQLiteMode.Mode.NATIVE)
public final class SqliteStateStoreTest {
    private static final String DATABASE = "haoduoyu-offline.db";
    private static final int CHUNK_BYTES = 256 * 1024;
    private Context context;
    private SqliteStateStore store;

    @Before public void setUp() {
        context = RuntimeEnvironment.getApplication();
        assertFalse("Every fixture must use an isolated database", context.getDatabasePath(DATABASE).exists());
        store = new SqliteStateStore(context);
    }
    @After public void close() { if (store != null) store.close(); }
    @Test public void auxiliaryDomainsRoundTrip() throws Exception {
        JSONObject original=fixture();
        String oldWire=JsonUtil.sha256(original.getJSONArray("operations").getJSONObject(0).getJSONObject("wire"));
        JSONObject wire=new JSONObject().put("method","POST").put("path","/api/v1/note-entries/labels")
                .put("body",new JSONObject().put("name","保存标签🐟").put("save_id","00000000-0000-4000-8000-000000000123"))
                .put("headers",new JSONObject().put("X-Note-Labels-Version","3").put("X-Note-Labels-Archive","1"));
        original.put("note_labels_v3",new JSONObject().put("schema",1).put("namespaces",new JSONObject())
                .put("operations",new JSONArray().put(new JSONObject().put("status","uncertain").put("attempted",true).put("wire",wire)))
                .put("wanted_date","2026-11-04"));
        original.put("todo_features_v1",new JSONObject().put("desired_mode","hide").put("pending",new JSONObject()
                .put("id","00000000-0000-4000-8000-000000000456").put("body",new JSONObject().put("version",3).put("text","原意图"))));
        store.write(original);reopen();JSONObject restored=store.read();
        assertEquals(JsonUtil.sha256(original),JsonUtil.sha256(restored));
        assertEquals(oldWire,JsonUtil.sha256(restored.getJSONArray("operations").getJSONObject(0).getJSONObject("wire")));
        assertEquals("3",restored.getJSONObject("note_labels_v3").getJSONArray("operations").getJSONObject(0).getJSONObject("wire").getJSONObject("headers").getString("X-Note-Labels-Version"));
        assertEquals("hide",restored.getJSONObject("todo_features_v1").getString("desired_mode"));
        assertEquals("中文草稿，不能丢",restored.getJSONObject("drafts").getString("composer:life:2026-11-04"));
        assertEquals(2,scalar("PRAGMA user_version"));
    }
    private void reopen() { store.close(); store = new SqliteStateStore(context); }
    private long scalar(String sql) {
        try (Cursor result = store.getReadableDatabase().rawQuery(sql, null)) {
            assertTrue(result.moveToFirst()); return result.getLong(0);
        }
    }
    private String text(String sql) {
        try (Cursor result = store.getReadableDatabase().rawQuery(sql, null)) {
            assertTrue(result.moveToFirst()); return result.getString(0);
        }
    }
    private byte[] blob(String sql) {
        try (Cursor result = store.getReadableDatabase().rawQuery(sql, null)) {
            assertTrue(result.moveToFirst()); return result.getBlob(0);
        }
    }
    private static String hash(byte[] raw) throws Exception {
        byte[] digest = MessageDigest.getInstance("SHA-256").digest(raw); StringBuilder result = new StringBuilder();
        for (byte item : digest) result.append(String.format(java.util.Locale.ROOT, "%02x", item & 255));
        return result.toString();
    }
    private static JSONObject fixture() throws Exception {
        LocalRepository.Store memory = new LocalRepository.Store() {
            public JSONObject read() { return null; }
            public void write(JSONObject value) { }
        };
        LocalRepository repository = new LocalRepository(memory);
        repository.create("note_entry", "life", "2026-11-04", new JSONObject().put("text", "未同步正文🐟"));
        repository.setDraft("composer:life:2026-11-04", "中文草稿，不能丢");
        repository.setDraft("empty", "");
        JSONObject result = repository.snapshot();
        JSONObject operation = result.getJSONArray("operations").getJSONObject(0);
        operation.put("status", "frozen").put("wire", new JSONObject().put("save_id", operation.getString("op_id")).put("text", "原请求"));
        result.getJSONArray("conflicts").put(new JSONObject().put("op_id", operation.getString("op_id")).put("local", "冲突副本").put("resolved", false));
        result.getJSONObject("status").put("retry_at", 1780000000000L);
        result.put("unknown_extension", new JSONObject().put("null", JSONObject.NULL).put("list", new JSONArray().put(1).put("保留未知字段")));
        return result;
    }
    private static JSONObject largeDocument() throws Exception {
        StringBuilder value = new StringBuilder(2600000);
        while (value.length() < 2600000) value.append("0123456789 中文🐟 /\n");
        return new JSONObject().put("schema", 1).put("payload", value.toString())
                .put("operations", new JSONArray().put(new JSONObject().put("op_id", "stable-operation")
                        .put("wire", new JSONObject().put("version", 7).put("text", "original request"))));
    }
    private void seedV1(byte[] raw) throws Exception {
        store.close();
        File file = context.getDatabasePath(DATABASE);
        assertTrue(file.getParentFile().isDirectory() || file.getParentFile().mkdirs());
        try (SQLiteDatabase database = SQLiteDatabase.openOrCreateDatabase(file, null)) {
            database.execSQL("CREATE TABLE offline_manifest (id INTEGER PRIMARY KEY CHECK(id=1),length_bytes INTEGER NOT NULL,sha256 TEXT NOT NULL,chunk_count INTEGER NOT NULL)");
            database.execSQL("CREATE TABLE offline_chunks (chunk_index INTEGER PRIMARY KEY,payload BLOB NOT NULL)");
            int count = (raw.length + CHUNK_BYTES - 1) / CHUNK_BYTES;
            for (int index = 0; index < count; index++) {
                ContentValues chunk = new ContentValues(); chunk.put("chunk_index", index);
                chunk.put("payload", Arrays.copyOfRange(raw, index * CHUNK_BYTES, Math.min(raw.length, (index + 1) * CHUNK_BYTES)));
                database.insertOrThrow("offline_chunks", null, chunk);
            }
            ContentValues header = new ContentValues(); header.put("id", 1); header.put("length_bytes", raw.length);
            header.put("chunk_count", count); header.put("sha256", hash(raw));
            database.insertOrThrow("offline_manifest", null, header); database.setVersion(1);
        }
        store = new SqliteStateStore(context);
    }
    private void auditChunkWrites() {
        SQLiteDatabase database = store.getWritableDatabase();
        database.execSQL("CREATE TEMP TABLE write_audit(section TEXT,item_key TEXT,action TEXT)");
        database.execSQL("CREATE TEMP TRIGGER audit_insert AFTER INSERT ON native_chunks BEGIN INSERT INTO write_audit VALUES(NEW.section,NEW.item_key,'insert'); END");
        database.execSQL("CREATE TEMP TRIGGER audit_delete AFTER DELETE ON native_chunks BEGIN INSERT INTO write_audit VALUES(OLD.section,OLD.item_key,'delete'); END");
    }

    @Test public void upgradePreservesFrozenQueueConflictsDraftsIdentityAndExactOriginalBytes() throws Exception {
        JSONObject expected = fixture(); byte[] raw = (" \n" + expected.toString(2) + "\n ").getBytes(StandardCharsets.UTF_8);
        seedV1(raw);
        assertTrue(JsonUtil.equal(expected, store.read()));
        assertEquals(2, scalar("PRAGMA user_version"));
        assertArrayEquals(raw, store.readRawPayload());
        assertArrayEquals(raw, store.readLegacyRawPayload());
        assertEquals(hash(raw), text("SELECT sha256 FROM offline_manifest WHERE id=1"));
        assertTrue(JsonUtil.equal(expected, new LocalRepository(store).snapshot()));
        JSONObject edited = store.read(); edited.getJSONObject("drafts").put("empty", "后来继续写"); store.write(edited);
        assertEquals("后来继续写", new JSONObject(new String(store.readRawPayload(), StandardCharsets.UTF_8)).getJSONObject("drafts").getString("empty"));
        assertArrayEquals(raw, store.readLegacyRawPayload());
        reopen(); assertTrue(JsonUtil.equal(edited, store.read())); assertArrayEquals(raw, store.readLegacyRawPayload());
    }

    @Test public void largeUtf8ValueReopensWithBoundedCursorRowsAndFullDurability() throws Exception {
        assertNull(store.read()); JSONObject expected = largeDocument(); store.write(expected);
        assertTrue(scalar("SELECT count(*) FROM native_chunks WHERE section='payload'") > 8);
        assertTrue(scalar("SELECT max(length(payload)) FROM native_chunks") <= CHUNK_BYTES);
        assertEquals(0, scalar("SELECT count(*) FROM offline_chunks"));
        assertEquals(2, scalar("PRAGMA synchronous")); assertEquals("delete", text("PRAGMA journal_mode"));
        assertFalse(store.getReadableDatabase().isWriteAheadLoggingEnabled());
        reopen(); assertTrue(JsonUtil.equal(expected, store.read()));
        assertEquals(2, scalar("PRAGMA synchronous"));
    }

    @Test public void draftEditDoesNotRewriteLargeUnchangedEntitiesOrOperations() throws Exception {
        JSONObject state = fixture().put("large_cache", largeDocument().getString("payload")); store.write(state);
        auditChunkWrites();
        state.getJSONObject("drafts").put("empty", "one input change"); store.write(state);
        assertEquals(0, scalar("SELECT count(*) FROM write_audit WHERE section<>'drafts'"));
        assertEquals(2, scalar("SELECT count(*) FROM write_audit"));
        long generation = scalar("SELECT generation FROM native_state WHERE id=1");
        store.write(state);
        assertEquals(generation, scalar("SELECT generation FROM native_state WHERE id=1"));
        assertEquals(2, scalar("SELECT count(*) FROM write_audit"));
        reopen(); assertEquals("one input change", store.read().getJSONObject("drafts").getString("empty"));
    }

    @Test public void removingFirstQueuedOperationOnlyReordersSurvivorsWithoutRewritingTheirPayloads() throws Exception {
        JSONObject state = new JSONObject().put("operations", new JSONArray()
                .put(new JSONObject().put("op_id", "a").put("text", "first"))
                .put(new JSONObject().put("op_id", "b").put("text", "second"))
                .put(new JSONObject().put("op_id", "c").put("text", "third")));
        store.write(state); auditChunkWrites(); state.getJSONArray("operations").remove(0); store.write(state);
        assertEquals(0, scalar("SELECT count(*) FROM write_audit WHERE item_key IN ('op_id:b','op_id:c')"));
        reopen(); assertEquals("b", store.read().getJSONArray("operations").getJSONObject(0).getString("op_id"));
    }

    @Test public void midWriteAbortRestoresAllItemsAndRootManifestTogether() throws Exception {
        JSONObject before = fixture(); store.write(before); byte[] raw = store.readRawPayload();
        long generation = scalar("SELECT generation FROM native_state WHERE id=1");
        store.getWritableDatabase().execSQL("CREATE TEMP TRIGGER reject_draft BEFORE INSERT ON native_chunks WHEN NEW.section='drafts' "
                + "BEGIN SELECT RAISE(ABORT,'synthetic full disk'); END");
        JSONObject after = JsonUtil.copy(before); after.getJSONObject("drafts").put("empty", "rejected");
        after.getJSONObject("status").put("retry_at", 99);
        assertThrows(SQLiteException.class, () -> store.write(after));
        assertEquals(generation, scalar("SELECT generation FROM native_state WHERE id=1"));
        assertArrayEquals(raw, store.readRawPayload()); reopen(); assertTrue(JsonUtil.equal(before, store.read()));
    }

    @Test public void corruptV1MigrationRollsBackSchemaAndPreservesSourceBytes() throws Exception {
        byte[] raw = fixture().toString().getBytes(StandardCharsets.UTF_8); seedV1(raw);
        try (SQLiteDatabase original = SQLiteDatabase.openDatabase(context.getDatabasePath(DATABASE).getPath(), null, SQLiteDatabase.OPEN_READWRITE)) {
            ContentValues corrupt = new ContentValues(); corrupt.put("sha256", "0000000000000000000000000000000000000000000000000000000000000000");
            original.update("offline_manifest", corrupt, "id=1", null);
        }
        assertThrows(SQLiteException.class, () -> store.read()); store.close();
        try (SQLiteDatabase original = SQLiteDatabase.openDatabase(context.getDatabasePath(DATABASE).getPath(), null, SQLiteDatabase.OPEN_READONLY)) {
            assertEquals(1, original.getVersion());
            try (Cursor tables = original.rawQuery("SELECT count(*) FROM sqlite_master WHERE name LIKE 'native_%'", null)) {
                assertTrue(tables.moveToFirst()); assertEquals(0, tables.getInt(0));
            }
            try (Cursor bytes = original.rawQuery("SELECT payload FROM offline_chunks WHERE chunk_index=0", null)) {
                assertTrue(bytes.moveToFirst()); assertArrayEquals(raw, bytes.getBlob(0));
            }
        }
    }

    @Test public void missingNativeChunkIsRejectedWithoutReinitializingOrFallingBackToLegacy() throws Exception {
        byte[] original = fixture().toString().getBytes(StandardCharsets.UTF_8); seedV1(original); store.read();
        JSONObject changed = store.read(); changed.getJSONObject("drafts").put("empty", "new unsynced input"); store.write(changed);
        assertEquals(1, store.getWritableDatabase().delete("native_chunks", "section='drafts' AND item_key='empty'", null));
        reopen(); assertThrows(IOException.class, () -> store.read());
        assertTrue(context.getDatabasePath(DATABASE).exists()); assertArrayEquals(original, store.readLegacyRawPayload());
        assertThrows(IOException.class, () -> new LocalRepository(store));
    }

    @Test public void externallyCorruptedChunkInvalidatesWriteCacheAndCannotBeOverwrittenSilently() throws Exception {
        JSONObject state = fixture(); store.write(state);
        ContentValues corrupt = new ContentValues(); corrupt.put("payload", "bad".getBytes(StandardCharsets.UTF_8));
        assertEquals(1, store.getWritableDatabase().update("native_chunks", corrupt, "section='drafts' AND item_key='empty'", null));
        state.getJSONObject("status").put("retry_at", 99);
        assertThrows(IOException.class, () -> store.write(state));
        assertArrayEquals("bad".getBytes(StandardCharsets.UTF_8), blob("SELECT payload FROM native_chunks WHERE section='drafts' AND item_key='empty'"));
    }

    @Test public void orphanedNativeRowsCannotBeMistakenForNewInstall() throws Exception {
        store.getWritableDatabase().execSQL("INSERT INTO native_sections(section,kind,entry_count) VALUES('drafts','object',0)");
        assertThrows(IOException.class, () -> store.read()); assertEquals(1, scalar("SELECT count(*) FROM native_sections"));
    }

    @Test public void anotherConnectionCorruptingDataInvalidatesTheMetadataCache() throws Exception {
        JSONObject state = fixture(); store.write(state);
        try (SQLiteDatabase other = SQLiteDatabase.openDatabase(context.getDatabasePath(DATABASE).getPath(), null, SQLiteDatabase.OPEN_READWRITE)) {
            ContentValues corrupt = new ContentValues(); corrupt.put("payload", "broken".getBytes(StandardCharsets.UTF_8));
            assertEquals(1, other.update("native_chunks", corrupt, "section='drafts' AND item_key='empty'", null));
        }
        state.getJSONObject("drafts").put("empty", "new input must not erase corruption evidence");
        assertThrows(IOException.class, () -> store.write(state));
        assertArrayEquals("broken".getBytes(StandardCharsets.UTF_8), blob("SELECT payload FROM native_chunks WHERE section='drafts' AND item_key='empty'"));
    }

    @Test public void malformedUtf8LegacyBytesAreRejectedEvenWithMatchingChecksum() throws Exception {
        byte[] bad = new byte[]{'{','"','x','"',':','"',(byte)0xc3,0x28,'"','}'}; seedV1(bad);
        assertThrows(SQLiteException.class, () -> store.read());
        assertTrue(context.getDatabasePath(DATABASE).exists());
    }

    @Test public void unknownTypesEmptyContainersNullsAndUnpairedSurrogatesRemainLossless() throws Exception {
        JSONObject expected = new JSONObject().put("empty_object", new JSONObject()).put("empty_array", new JSONArray())
                .put("null", JSONObject.NULL).put("scalar", false).put("text", "unpaired:" + (char)0xd800)
                .put("mixed", new JSONArray().put(1).put(JSONObject.NULL).put(new JSONObject().put("x", true)));
        store.write(expected); reopen(); JSONObject actual = store.read();
        assertTrue(JsonUtil.equal(expected, actual)); assertEquals((char)0xd800, actual.getString("text").charAt(9));
    }

    @Test public void fullSynchronizationAppliesAcrossExecutorThreads() throws Exception {
        store.write(new JSONObject().put("draft", "durable across executors"));
        ExecutorService reader = Executors.newSingleThreadExecutor();
        try {
            assertEquals(Long.valueOf(2), reader.submit(() -> scalar("PRAGMA synchronous")).get(10, TimeUnit.SECONDS));
            assertEquals("durable across executors", reader.submit(() -> store.read().getString("draft")).get(10, TimeUnit.SECONDS));
        } finally { reader.shutdownNow(); }
    }

    @Test public void physicalSqliteCorruptionNeverDeletesTheDatabase() throws Exception {
        store.write(new JSONObject().put("draft", "physical corruption must retain this file")); store.close(); store = null;
        File file = context.getDatabasePath(DATABASE); long originalLength = file.length();
        byte[] broken = "not a sqlite header - retain".getBytes(StandardCharsets.US_ASCII);
        try (RandomAccessFile output = new RandomAccessFile(file, "rw")) { output.write(broken); }
        store = new SqliteStateStore(context); assertThrows(SQLiteException.class, () -> store.read());
        assertTrue(file.exists()); assertEquals(originalLength, file.length()); byte[] retained = new byte[broken.length];
        try (RandomAccessFile input = new RandomAccessFile(file, "r")) { input.readFully(retained); }
        assertArrayEquals(broken, retained);
    }
    /** Injection is after a real delegate commit; it does not claim SQLite spontaneously failed. */
    private static final class NoteCommitStore implements LocalRepository.Store {
        final SqliteStateStore delegate;boolean after,unreadable;int attempts;
        NoteCommitStore(SqliteStateStore delegate){this.delegate=delegate;}
        public JSONObject read()throws Exception{if(unreadable)throw new IOException("synthetic read unavailable");return delegate.read();}
        public void write(JSONObject value)throws Exception{attempts++;delegate.write(value);if(after){after=false;throw new IOException("injected IOException after real SQLite commit");}}
    }
    private static final String NOTE_DATE="2026-11-04",NOTE_SLOT="composer:life:"+NOTE_DATE;
    private static String createNote(LocalRepository repo,String token,String value)throws Exception{return repo.createNativeNoteFromDraft("life",NOTE_DATE,new JSONObject().put("text",value),NOTE_SLOT,token,"","");}

    @Test public void realSqliteCommitThenInjectedExceptionIsReadOnlyAdoptedAndKeepsOriginalIdentityAcrossReopen()throws Exception{
        NoteCommitStore wrapper=new NoteCommitStore(store);LocalRepository repo=new LocalRepository(wrapper);String token=java.util.UUID.randomUUID().toString();repo.setDraft(NOTE_SLOT,"A");long generation=scalar("SELECT generation FROM native_state WHERE id=1");int attempts=wrapper.attempts;wrapper.after=true;String key=createNote(repo,token,"A");
        assertEquals(generation+1,scalar("SELECT generation FROM native_state WHERE id=1"));assertEquals(attempts+1,wrapper.attempts);assertTrue(JsonUtil.equal(repo.snapshot(),store.read()));assertEquals(key,repo.nativeNoteCreateResult("life",NOTE_DATE,NOTE_SLOT,token,"",""));assertEquals(key,createNote(repo,token,"A"));assertEquals(attempts+1,wrapper.attempts);
        repo.setDraft(NOTE_SLOT,"B typed after the commit");JSONObject operations= new JSONObject().put("operations",repo.snapshot().getJSONArray("operations"));reopen();LocalRepository reopened=new LocalRepository(store);assertEquals(key,createNote(reopened,token,"A"));assertEquals("B typed after the commit",reopened.draft(NOTE_SLOT));assertTrue(JsonUtil.equal(operations.getJSONArray("operations"),reopened.snapshot().getJSONArray("operations")));assertEquals(1,reopened.snapshot().getJSONObject("entities").length());
    }

    @Test public void realCommittedButTemporarilyUnreadableNoteFencesLaterDraftsWithoutOverwritingEntityOrOperation()throws Exception{
        NoteCommitStore wrapper=new NoteCommitStore(store);LocalRepository repo=new LocalRepository(wrapper);String token=java.util.UUID.randomUUID().toString();repo.setDraft(NOTE_SLOT,"A");wrapper.after=true;wrapper.unreadable=true;
        try{createNote(repo,token,"A");fail("Unknown outcome");}catch(IOException expected){}JSONObject committed=store.read();String key=LocalRepository.nativeNoteCreateResult(committed,"life",NOTE_DATE,NOTE_SLOT,token,"","");long generation=scalar("SELECT generation FROM native_state WHERE id=1");int attempts=wrapper.attempts;
        try{repo.setDraft(NOTE_SLOT,"B queued later");fail("Must not replace committed A with stale owner memory");}catch(IOException expected){}try{repo.setUiState("later","blocked");fail();}catch(IOException expected){}assertEquals(attempts,wrapper.attempts);assertEquals(generation,scalar("SELECT generation FROM native_state WHERE id=1"));assertTrue(JsonUtil.equal(committed,store.read()));
        wrapper.unreadable=false;assertEquals(key,repo.nativeNoteCreateResult("life",NOTE_DATE,NOTE_SLOT,token,"",""));assertEquals(attempts,wrapper.attempts);assertEquals(generation,scalar("SELECT generation FROM native_state WHERE id=1"));repo.setDraft(NOTE_SLOT,"B queued later");assertEquals(key,createNote(repo,token,"A"));assertEquals("B queued later",repo.draft(NOTE_SLOT));assertTrue(JsonUtil.equal(committed.getJSONArray("operations"),repo.snapshot().getJSONArray("operations")));reopen();assertEquals(key,new LocalRepository(store).nativeNoteCreateResult("life",NOTE_DATE,NOTE_SLOT,token,"",""));
    }

    @Test public void sqliteTriggerRollbackIsConfirmedAsOldStateAndPermitsOnlyTheSameIntentRetry()throws Exception{
        LocalRepository repo=new LocalRepository(store);String token=java.util.UUID.randomUUID().toString();repo.setDraft(NOTE_SLOT,"A");JSONObject before=repo.snapshot();long generation=scalar("SELECT generation FROM native_state WHERE id=1");store.getWritableDatabase().execSQL("CREATE TRIGGER synthetic_note_abort BEFORE UPDATE ON native_state BEGIN SELECT RAISE(ABORT,'synthetic note rollback'); END");
        try{createNote(repo,token,"A");fail("Expected rollback");}catch(SQLiteException expected){}assertTrue(JsonUtil.equal(before,repo.snapshot()));assertTrue(JsonUtil.equal(before,store.read()));assertEquals("",repo.nativeNoteCreateResult("life",NOTE_DATE,NOTE_SLOT,token,"",""));assertEquals(generation,scalar("SELECT generation FROM native_state WHERE id=1"));store.getWritableDatabase().execSQL("DROP TRIGGER synthetic_note_abort");String key=createNote(repo,token,"A");assertEquals(key,createNote(repo,token,"A"));assertEquals(1,repo.snapshot().getJSONObject("entities").length());
    }

}
