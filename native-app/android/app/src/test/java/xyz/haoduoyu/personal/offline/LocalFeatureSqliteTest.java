package xyz.haoduoyu.personal.offline;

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

import static org.junit.Assert.*;

/** Real native SQLite transactions and reopen checks on isolated synthetic data only. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 28)
@SQLiteMode(SQLiteMode.Mode.NATIVE)
public final class LocalFeatureSqliteTest {
    private static final String DATE = "2026-11-09", DATABASE = "haoduoyu-offline.db";
    private Context context;
    private SqliteStateStore store;

    @Before public void setUp() {
        context = RuntimeEnvironment.getApplication();
        assertFalse("The synthetic test database must be isolated", context.getDatabasePath(DATABASE).exists());
        store = new SqliteStateStore(context);
    }
    @After public void close() { if (store != null) store.close(); }
    private void reopen() { store.close(); store = new SqliteStateStore(context); }
    private long scalar(String sql) {
        try (Cursor cursor = store.getReadableDatabase().rawQuery(sql, null)) {
            assertTrue(cursor.moveToFirst()); return cursor.getLong(0);
        }
    }
    private static JSONObject row(LocalRepository core, String key) throws Exception {
        return core.snapshot().getJSONObject("entities").getJSONObject(key).getJSONObject("local");
    }

    @Test public void firstOfflineCatalogAndTemplateUseSurviveCloseAndReopen() throws Exception {
        LocalRepository core = new LocalRepository(store); LocalFeatureRepository features = new LocalFeatureRepository(core);
        features.createLabel("阅读🐟"); features.archiveLabel("工作"); features.setCompletedMode("hide");
        String id = features.createTemplate("每天读两页书"), key = features.useTemplate(id, DATE);
        JSONObject committed = core.snapshot(); long generation = scalar("SELECT generation FROM native_state WHERE id=1");
        reopen(); core = new LocalRepository(store); features = new LocalFeatureRepository(core);
        assertTrue(JsonUtil.equal(committed, core.snapshot()));
        assertEquals("hide", features.completedMode()); assertEquals(3, features.labels().length());
        assertEquals(2, features.availableLabelNames().length());
        assertEquals(key, features.useTemplate(id, DATE));
        assertEquals(generation, scalar("SELECT generation FROM native_state WHERE id=1"));
        assertEquals(1, core.snapshot().getJSONObject("entities").length());
        assertEquals(1, core.snapshot().getJSONArray("operations").length());
        assertEquals(id, features.associationForTodo(key).getString("template_id"));
        assertEquals("", core.snapshot().getString("account_id")); assertEquals("", core.snapshot().getString("scope_id"));
        assertEquals(0, core.workspace().length()); assertEquals(2, scalar("PRAGMA user_version"));
    }

    @Test public void triggerFailureAfterTodoAndAssociationWritesRollsBackTheWholeTransaction() throws Exception {
        LocalRepository core = new LocalRepository(store); LocalFeatureRepository features = new LocalFeatureRepository(core);
        String id = features.createTemplate("中途故障不得留下半条记录");
        JSONObject before = core.snapshot(); long generation = scalar("SELECT generation FROM native_state WHERE id=1");
        long items = scalar("SELECT count(*) FROM native_items"), chunks = scalar("SELECT count(*) FROM native_chunks");
        // The encoded owner orders entities and the native catalog before operations.
        // Aborting this final queue insert exercises rollback of already-written rows.
        SQLiteDatabase db = store.getWritableDatabase();
        db.execSQL("CREATE TRIGGER synthetic_fail_use BEFORE INSERT ON native_items "
                + "WHEN NEW.section='operations' BEGIN SELECT RAISE(ABORT, 'synthetic queue disk failure'); END");
        try { features.useTemplate(id, DATE); fail("Expected native SQLite abort"); }
        catch (SQLiteException expected) { assertTrue(expected.getMessage().contains("synthetic")); }
        assertTrue(JsonUtil.equal(before, core.snapshot())); assertTrue(JsonUtil.equal(before, store.read()));
        assertEquals(generation, scalar("SELECT generation FROM native_state WHERE id=1"));
        assertEquals(items, scalar("SELECT count(*) FROM native_items")); assertEquals(chunks, scalar("SELECT count(*) FROM native_chunks"));
        db.execSQL("DROP TRIGGER synthetic_fail_use");
        reopen(); core = new LocalRepository(store); features = new LocalFeatureRepository(core);
        assertTrue(JsonUtil.equal(before, core.snapshot())); assertEquals(0, features.associationsForDate(DATE).length());
        String key = features.useTemplate(id, DATE); assertEquals(key, features.useTemplate(id, DATE));
        assertEquals(1, core.snapshot().getJSONObject("entities").length());
        assertEquals(1, core.snapshot().getJSONArray("operations").length());
    }

    @Test public void labelChunkFailureRollsBackArchivesWithoutChangingExistingNotes() throws Exception {
        LocalRepository core = new LocalRepository(store); LocalFeatureRepository features = new LocalFeatureRepository(core);
        features.createLabel("不可半归档");
        String note = core.create("note_entry", "life", DATE, new JSONObject().put("text", "标签原关联")
                .put("labels", new JSONArray().put("生活").put("不可半归档")));
        JSONObject before = core.snapshot(); long generation = scalar("SELECT generation FROM native_state WHERE id=1");
        store.getWritableDatabase().execSQL("CREATE TRIGGER synthetic_fail_labels BEFORE INSERT ON native_chunks "
                + "WHEN NEW.section='native_local_features_v1' AND NEW.item_key='labels' "
                + "BEGIN SELECT RAISE(ABORT, 'synthetic label disk failure'); END");
        try { features.archiveLabel("不可半归档"); fail("Expected native SQLite abort"); }
        catch (SQLiteException expected) { assertTrue(expected.getMessage().contains("synthetic")); }
        assertTrue(JsonUtil.equal(before, core.snapshot())); assertTrue(JsonUtil.equal(before, store.read()));
        assertEquals(generation, scalar("SELECT generation FROM native_state WHERE id=1"));
        store.getWritableDatabase().execSQL("DROP TRIGGER synthetic_fail_labels");
        reopen(); core = new LocalRepository(store); features = new LocalFeatureRepository(core);
        assertTrue(JsonUtil.equal(before, core.snapshot())); features.archiveLabel("不可半归档");
        assertEquals(2, row(core, note).getJSONArray("labels").length()); assertEquals(2, features.availableLabelNames().length());
    }

    @Test public void remoteIdentityConsentFrozenRequestsAndSidecarsSurviveLocalCatalogWrites() throws Exception {
        LocalRepository core = new LocalRepository(store);
        core.discoverPublicTarget("https://synthetic.example", "synthetic-scope");
        core.setDraft("synthetic-editor", "原草稿");
        String note = core.create("note_entry", "work", DATE, new JSONObject().put("text", "既有正文")
                .put("labels", new JSONArray().put("工作").put("原关联")));
        // Existing synthetic public consent/wire is a sentinel, not granted by the local component.
        core.consentPublicUpload("https://synthetic.example", "synthetic-scope");
        JSONObject workspace = core.workspace();
        JSONObject frozen = new JSONObject().put("identity_mode", "public").put("origin", "https://synthetic.example")
                .put("scope_id", "synthetic-scope").put("account_id", workspace.getString("account_id"))
                .put("body", new JSONObject().put("text", "原冻结正文"));
        core.freezeOperation(core.nextOperation().getString("op_id"), frozen);
        core.pausePublicUpload();
        core.mutateLabelState(raw -> raw.put("operations", new JSONArray().put(new JSONObject()
                .put("attempted", true).put("wire", "uncertain synthetic label wire"))));
        core.mutateTodoFeatures(raw -> raw.put("pending", new JSONObject().put("status", "uncertain").put("body", "remote template intent")));
        JSONObject before = core.snapshot();
        LocalFeatureRepository features = new LocalFeatureRepository(core);
        features.createLabel("原关联"); features.archiveLabel("原关联"); features.restoreLabel("原关联");
        String id = features.createTemplate("真正本机待办"), key = features.useTemplate(id, DATE);
        features.renameTemplate(id, "新常用标题", 1); features.archiveTemplate(id, 2); features.restoreTemplate(id, 3);
        reopen(); core = new LocalRepository(store); features = new LocalFeatureRepository(core);
        JSONObject after = core.snapshot();
        for (String field : JsonUtil.keys(before)) {
            if (!"entities".equals(field) && !"operations".equals(field))
                assertTrue("Unrelated field changed: " + field, JsonUtil.equal(before.get(field), after.get(field)));
        }
        assertTrue(JsonUtil.equal(before.getJSONObject("entities").getJSONObject(note), after.getJSONObject("entities").getJSONObject(note)));
        assertTrue(JsonUtil.equal(before.getJSONArray("operations").getJSONObject(0), after.getJSONArray("operations").getJSONObject(0)));
        assertFalse(core.workspace().getBoolean("upload_consented")); assertEquals(2, after.getJSONArray("operations").length());
        assertEquals("真正本机待办", row(core, key).getString("text"));
        assertEquals(key, features.useTemplate(id, DATE));
    }

    @Test public void archiveDeleteRestoreAndHistoricalTextPersistWithoutTodoRewrites() throws Exception {
        LocalRepository core = new LocalRepository(store); LocalFeatureRepository features = new LocalFeatureRepository(core);
        String id = features.createTemplate("最初标题"), first = features.useTemplate(id, DATE);
        JSONObject originalTodo = row(core, first);
        features.renameTemplate(id, "新标题", 1); features.archiveTemplate(id, 2); features.deleteTemplate(id, 3);
        reopen(); core = new LocalRepository(store); features = new LocalFeatureRepository(core);
        assertEquals(0, features.templates(true).length()); assertEquals(first, features.useTemplate(id, DATE));
        assertEquals("最初标题", features.associationForTodo(first).getString("text"));
        features.restoreTemplate(id, 4);
        String second = features.useTemplate(id, "2026-11-10");
        assertTrue(JsonUtil.equal(originalTodo, row(core, first))); assertEquals("新标题", row(core, second).getString("text"));
        reopen(); core = new LocalRepository(store); features = new LocalFeatureRepository(core);
        assertEquals(first, features.useTemplate(id, DATE)); assertEquals(second, features.useTemplate(id, "2026-11-10"));
        assertEquals(2, core.snapshot().getJSONObject("entities").length());
        assertEquals(2, core.snapshot().getJSONArray("operations").length());
    }

    @Test public void malformedNamespaceIsPreservedOnDiskInsteadOfBeingReinitialized() throws Exception {
        LocalRepository core = new LocalRepository(store);
        JSONObject damaged = core.snapshot().put(LocalFeatureRepository.NAMESPACE, new JSONObject()
                .put("schema", 99).put("synthetic_unknown_data", new JSONObject().put("keep", "原样保留🐟")));
        store.write(damaged); reopen(); core = new LocalRepository(store);
        LocalFeatureRepository features = new LocalFeatureRepository(core);
        long generation = scalar("SELECT generation FROM native_state WHERE id=1");
        try { features.createTemplate("不能覆盖未知目录"); fail("Expected unknown schema rejection"); }
        catch (IllegalStateException expected) { assertTrue(expected.getMessage().contains("保留")); }
        assertTrue(JsonUtil.equal(damaged, core.snapshot())); assertTrue(JsonUtil.equal(damaged, store.read()));
        assertEquals(generation, scalar("SELECT generation FROM native_state WHERE id=1"));
        reopen(); assertTrue(JsonUtil.equal(damaged, store.read()));
    }
}
