package xyz.haoduoyu.personal.offline;

import android.content.Context;
import android.database.Cursor;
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

import java.io.IOException;
import java.util.UUID;

import static org.junit.Assert.*;

/** Synthetic local data only; transactions exercise the real native SQLite engine. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 28)
@SQLiteMode(SQLiteMode.Mode.NATIVE)
public final class NativeMemoRepositoryTest {
    private Context context;
    private SqliteStateStore store;
    private LocalRepository repository;

    @Before public void setUp() throws Exception {
        context = RuntimeEnvironment.getApplication();
        assertFalse("No pre-existing user database may be used", context.getDatabasePath("haoduoyu-offline.db").exists());
        store = new SqliteStateStore(context);
        repository = new LocalRepository(store);
    }
    @After public void close() { if (store != null) store.close(); }
    private void reopen() throws Exception {
        store.close(); store = new SqliteStateStore(context); repository = new LocalRepository(store);
    }
    private static String token() { return UUID.randomUUID().toString(); }
    private String create() throws Exception { return repository.createNativeMemo("", token(), account(), scope()); }
    private String account() { return repository.snapshot().optString("account_id"); }
    private String scope() { return repository.snapshot().optString("scope_id"); }
    private JSONObject row(String key) throws Exception { return repository.snapshot().getJSONObject("entities").getJSONObject(key).getJSONObject("local"); }
    private long scalar(String sql) {
        try (Cursor cursor = store.getReadableDatabase().rawQuery(sql, null)) {
            assertTrue(cursor.moveToFirst()); return cursor.getLong(0);
        }
    }
    private String group(String title, long position) throws Exception {
        return repository.create("memo_group", null, null, new JSONObject().put("title", title).put("position", position));
    }
    private String memo(String group, String title, long position) throws Exception {
        return repository.create("memo_note", null, null, new JSONObject().put("title", title).put("body", "body " + title)
                .put("group_id", row(group).getString("source_id")).put("position", position));
    }
    private String slot(String key) { return "native-memo:v1:" + xyz.haoduoyu.personal.memos.MemoDraftJournal.hash(account() + "\n" + scope()) + ":" + key; }
    private String frozen(String key, String baseline, String title, String body) throws Exception {
        return new JSONObject().put("key", key).put("account", account()).put("scope", scope())
                .put("title", title).put("body", body).put("baseline", baseline).put("revision", 1).put("sequence", 1).toString();
    }
    private JSONObject save(String key, String baseline, String slot, String frozen, String title, String body) throws Exception {
        return repository.saveNativeMemoDraft(key, baseline, slot, frozen, title, body, account(), scope());
    }
    private void assertUnchanged(JSONObject expected) throws Exception {
        assertTrue("No partial in-memory commit", JsonUtil.equal(expected, repository.snapshot()));
        assertTrue("No partial durable commit", JsonUtil.equal(expected, store.read()));
    }

    @Test public void firstCreateCommitsInvisibleGroupMemoQueueAndSelectionAcrossReopen() throws Exception {
        String action = token(), key = repository.createNativeMemo("", action, "", "");
        JSONObject note = row(key), group = row("memo-group:" + note.getString("group_id"));
        assertEquals("笔记", group.getString("title"));
        assertEquals("未命名笔记", note.getString("title")); assertEquals("", note.getString("body"));
        assertEquals(0, note.getLong("position"));
        assertEquals(2, repository.snapshot().getJSONObject("entities").length());
        JSONArray queue = repository.snapshot().getJSONArray("operations");
        assertEquals(2, queue.length());
        assertEquals(group.getString("entity_id"), queue.getJSONObject(0).getString("entity_id"));
        assertEquals(key, queue.getJSONObject(1).getString("entity_id"));
        assertEquals("editor", repository.uiState("native_memo_pane", ""));
        assertEquals(key, repository.uiState("native_memo_key", ""));
        JSONObject committed = repository.snapshot(); reopen(); assertUnchanged(committed);
        assertEquals(key, repository.createNativeMemo("missing-preference", action, "", ""));
        assertUnchanged(committed);
    }

    @Test public void retryingOlderCreateTokenAfterAnotherActionReusesOriginalRecordAcrossReopen() throws Exception {
        String firstToken = token(), secondToken = token();
        String first = repository.createNativeMemo("", firstToken, "", "");
        String second = repository.createNativeMemo("", secondToken, "", "");
        assertNotEquals(first, second); JSONObject beforeRetry = repository.snapshot();
        reopen(); assertEquals(first, repository.createNativeMemo("", firstToken, "", ""));
        assertEquals(3, repository.snapshot().getJSONObject("entities").length());
        assertEquals(3, repository.snapshot().getJSONArray("operations").length());
        assertTrue(JsonUtil.equal(beforeRetry.getJSONObject("entities"), repository.snapshot().getJSONObject("entities")));
    }

    @Test public void queueInsertAbortRollsBackBothDefaultGroupAndMemoAndAllowsSameTokenRetry() throws Exception {
        JSONObject before = repository.snapshot(); long generation = scalar("SELECT generation FROM native_state WHERE id=1");
        String action = token();
        store.getWritableDatabase().execSQL("CREATE TRIGGER synthetic_memo_abort BEFORE INSERT ON native_items "
                + "WHEN NEW.section='operations' BEGIN SELECT RAISE(ABORT, 'synthetic memo queue failure'); END");
        SQLiteException failure = assertThrows(SQLiteException.class, () -> repository.createNativeMemo("", action, "", ""));
        assertTrue(failure.getMessage().contains("synthetic")); assertUnchanged(before);
        assertEquals(generation, scalar("SELECT generation FROM native_state WHERE id=1"));
        store.getWritableDatabase().execSQL("DROP TRIGGER synthetic_memo_abort");
        reopen(); assertUnchanged(before);
        String key = repository.createNativeMemo("", action, "", "");
        assertEquals(key, repository.createNativeMemo("", action, "", ""));
        assertEquals(2, repository.snapshot().getJSONObject("entities").length());
        assertEquals(2, repository.snapshot().getJSONArray("operations").length());
    }

    @Test public void preferredGroupAndGlobalAppendPreserveEveryExistingAssociationAndOrder() throws Exception {
        String a = group("A", 9), b = group("B", 2);
        String a1 = memo(a, "A first", 2), b1 = memo(b, "B last", 37), a2 = memo(a, "A middle", 8);
        JSONObject before = repository.snapshot().getJSONObject("entities");
        String key = repository.createNativeMemo(row(a).getString("source_id"), token(), "", "");
        assertEquals(row(a).getString("source_id"), row(key).getString("group_id"));
        assertEquals(38, row(key).getLong("position"));
        for (String existing : new String[]{a, b, a1, b1, a2})
            assertTrue(JsonUtil.equal(before.getJSONObject(existing), repository.snapshot().getJSONObject("entities").getJSONObject(existing)));
        JSONObject committed = repository.snapshot(); reopen(); assertUnchanged(committed);
    }

    @Test public void unavailablePreferredGroupFallsBackByPositionThenStableIdWithoutResurrection() throws Exception {
        String a = group("A", 4), b = group("B", 4), dead = group("Deleted", 0);
        repository.remove(dead);
        String expected = row(a).getString("source_id").compareTo(row(b).getString("source_id")) < 0 ? a : b;
        String key = repository.createNativeMemo(row(dead).getString("source_id"), token(), "", "");
        assertEquals(row(expected).getString("source_id"), row(key).getString("group_id"));
        assertFalse(row(dead).isNull("deleted_at"));
        assertEquals(4, repository.snapshot().getJSONObject("entities").length());
    }

    @Test public void conflictedPreferredGroupIsNeverReusedForNewMemo() throws Exception {
        String conflict = group("Conflict", 0), usable = group("Usable", 7);
        repository.markConflict(repository.nextOperation().getString("op_id"), null, "synthetic unresolved group conflict");
        JSONArray conflicts = repository.snapshot().getJSONArray("conflicts");
        String key = repository.createNativeMemo(row(conflict).getString("source_id"), token(), "", "");
        assertEquals(row(usable).getString("source_id"), row(key).getString("group_id"));
        assertTrue(JsonUtil.equal(conflicts, repository.snapshot().getJSONArray("conflicts")));
    }

    @Test public void invalidTokensAndWrongIdentityCannotCreateAnything() throws Exception {
        repository.bindAccount("synthetic-account"); repository.bindScope("synthetic-scope");
        JSONObject before = repository.snapshot();
        for (String invalid : new String[]{null, "", "short", "../../unsafe"}) {
            assertThrows(IllegalArgumentException.class, () -> repository.createNativeMemo("", invalid, account(), scope()));
            assertUnchanged(before);
        }
        assertThrows(IllegalStateException.class, () -> repository.createNativeMemo("", token(), "other", scope()));
        assertThrows(IllegalStateException.class, () -> repository.createNativeMemo("", token(), account(), "other"));
        assertThrows(IllegalStateException.class, () -> repository.createNativeMemo("", token(), null, scope()));
        assertUnchanged(before);
    }

    @Test public void localCreateAndSaveNeverGrantConsentOrRewriteUnrelatedFrozenWireAndSidecars() throws Exception {
        repository.discoverPublicTarget("https://synthetic.example", "test-scope");
        String unrelated = repository.create("note_entry", "life", "2026-11-09", new JSONObject().put("text", "sentinel"));
        repository.consentPublicUpload("https://synthetic.example", "test-scope");
        JSONObject wire = new JSONObject().put("identity_mode", "public").put("origin", "https://synthetic.example")
                .put("account_id", account()).put("scope_id", scope()).put("body", "exact frozen synthetic bytes");
        repository.freezeOperation(repository.nextOperation().getString("op_id"), wire); repository.pausePublicUpload();
        repository.setDraft("other-editor", "unrelated draft");
        repository.mutateNativeFeatures(features -> features.put("synthetic_sentinel", "unchanged"));
        JSONObject before = repository.snapshot(), frozenOperation = repository.nextOperation();
        String key = create(), baseline = LocalRepository.nativeMemoBaseline(row(key));
        String frozen = frozen(key, baseline, "Local title", "Local body"); repository.setDraft(slot(key), frozen);
        save(key, baseline, slot(key), frozen, "Local title", "Local body");
        JSONObject after = repository.snapshot();
        for (String section : new String[]{"account_id", "scope_id", "workspace", "status", "native_local_features_v1"})
            assertTrue(section, JsonUtil.equal(before.get(section), after.get(section)));
        assertFalse(repository.workspace().getBoolean("upload_consented"));
        assertTrue(JsonUtil.equal(frozenOperation, repository.nextOperation()));
        assertTrue(JsonUtil.equal(before.getJSONObject("entities").getJSONObject(unrelated), after.getJSONObject("entities").getJSONObject(unrelated)));
        assertEquals("unrelated draft", repository.draft("other-editor")); reopen(); assertTrue(JsonUtil.equal(after, repository.snapshot()));
    }

    @Test public void exactFrozenDraftAndMemoBodyCommitTogetherWithoutChangingGroupOrPosition() throws Exception {
        String key = create(); JSONObject before = row(key); String baseline = LocalRepository.nativeMemoBaseline(before);
        String frozen = frozen(key, baseline, "  标题🐟\u3000", "第一行\r\n第二行\r末行");
        repository.setDraft(slot(key), frozen); repository.setDraft("other", "keep");
        JSONObject saved = save(key, baseline, slot(key), frozen, "  标题🐟\u3000", "第一行\r\n第二行\r末行");
        assertEquals("标题🐟", saved.getString("title")); assertEquals("第一行\n第二行\n末行", saved.getString("body"));
        assertEquals(before.getString("group_id"), saved.getString("group_id")); assertEquals(before.getLong("position"), saved.getLong("position"));
        assertFalse(repository.containsDraft(slot(key))); assertEquals("keep", repository.draft("other"));
        assertEquals(2, repository.snapshot().getJSONArray("operations").length());
        JSONObject committed = repository.snapshot(); reopen(); assertUnchanged(committed);
    }

    @Test public void saveCannotClearNewerOrDifferentRecordDraft() throws Exception {
        String key = create(), baseline = LocalRepository.nativeMemoBaseline(row(key));
        String earlier = frozen(key, baseline, "Saved earlier", "earlier body");
        repository.setDraft(slot(key), "newer snapshot"); repository.setDraft("other", "other record snapshot");
        save(key, baseline, slot(key), earlier, "Saved earlier", "earlier body");
        assertEquals("newer snapshot", repository.draft(slot(key))); assertEquals("other record snapshot", repository.draft("other"));
        assertEquals("earlier body", row(key).getString("body")); reopen();
        assertEquals("newer snapshot", repository.draft(slot(key))); assertEquals("other record snapshot", repository.draft("other"));
    }

    @Test public void staleContentOrPositionBaselineCannotOverwriteOrConsumeDraft() throws Exception {
        String key = create(), baseline = LocalRepository.nativeMemoBaseline(row(key));
        String frozen = frozen(key, baseline, "Stale", "overwrite"); repository.setDraft(slot(key), frozen);
        repository.edit(key, new JSONObject().put("body", "newer other editor content").put("position", 73));
        JSONObject before = repository.snapshot();
        IllegalStateException failure = assertThrows(IllegalStateException.class, () -> save(key, baseline, slot(key), frozen, "Stale", "overwrite"));
        assertTrue(failure.getMessage().contains("改变")); assertUnchanged(before);
        assertEquals(frozen, repository.draft(slot(key)));
    }

    @Test public void baselineIncludesIdentityAssociationOrderContentAndDeletionButNotReceiptMetadata() throws Exception {
        JSONObject original = row(create()); String baseline = LocalRepository.nativeMemoBaseline(original);
        JSONObject metadata = JsonUtil.copy(original).put("version", 99).put("updated_at", "synthetic later timestamp");
        assertEquals(baseline, LocalRepository.nativeMemoBaseline(metadata));
        for (String field : new String[]{"entity_id", "source_id", "group_id", "title", "body"})
            assertNotEquals(field, baseline, LocalRepository.nativeMemoBaseline(JsonUtil.copy(original).put(field, "different")));
        assertNotEquals(baseline, LocalRepository.nativeMemoBaseline(JsonUtil.copy(original).put("position", 99)));
        assertNotEquals(baseline, LocalRepository.nativeMemoBaseline(JsonUtil.copy(original).put("deleted_at", "2026-11-09T01:00:00Z")));
    }

    @Test public void frozenMemoWriteIsNeverReplacedBySaveAndItsDraftSurvives() throws Exception {
        String key = create(); JSONObject parentOp = repository.nextOperation();
        repository.freezeOperation(parentOp.getString("op_id"), new JSONObject().put("synthetic", "parent receipt"));
        repository.acknowledge(parentOp.getString("op_id"), row(parentOp.getString("entity_id")).put("version", 1));
        JSONObject wire = new JSONObject().put("method", "POST").put("body", "exact attempted memo body");
        repository.freezeOperation(repository.nextOperation().getString("op_id"), wire);
        String baseline = LocalRepository.nativeMemoBaseline(row(key)), frozen = frozen(key, baseline, "New", "must not replace");
        repository.setDraft(slot(key), frozen); JSONObject before = repository.snapshot();
        assertThrows(IllegalStateException.class, () -> save(key, baseline, slot(key), frozen, "New", "must not replace"));
        assertUnchanged(before); reopen(); assertUnchanged(before);
        assertTrue(JsonUtil.equal(wire, repository.nextOperation().getJSONObject("wire")));
    }

    @Test public void wrongSaveAccountOrScopeIsAtomicAndCannotConsumeDraft() throws Exception {
        repository.bindAccount("synthetic-account"); repository.bindScope("synthetic-scope");
        String key = create(), baseline = LocalRepository.nativeMemoBaseline(row(key));
        String original = frozen(key, baseline, "T", "B"); repository.setDraft(slot(key), original);
        JSONObject before = repository.snapshot();
        assertThrows(IllegalStateException.class, () -> repository.saveNativeMemoDraft(key, baseline, slot(key), original, "T", "B", "other", scope()));
        assertThrows(IllegalStateException.class, () -> repository.saveNativeMemoDraft(key, baseline, slot(key), original, "T", "B", account(), "other"));
        assertUnchanged(before);
    }

    @Test public void invalidTitleBodyControlEncodingAndUtf8OverflowRetainExactDraft() throws Exception {
        String key = create(), baseline = LocalRepository.nativeMemoBaseline(row(key));
        String[] titles = {" ", "line\nbreak", "x".repeat(121), "valid", "valid", "valid"};
        String[] bodies = {"body", "body", "body", "nul\u0000body", "incomplete\ud800", "鱼".repeat(21846)};
        for (int i = 0; i < titles.length; i++) {
            String title = titles[i], body = bodies[i]; String raw = frozen(key, baseline, title, body);
            repository.setDraft(slot(key), raw); JSONObject before = repository.snapshot();
            assertThrows(IllegalArgumentException.class, () -> save(key, baseline, slot(key), raw, title, body));
            assertUnchanged(before); assertEquals(raw, repository.draft(slot(key)));
        }
        reopen(); assertTrue(repository.containsDraft(slot(key))); assertEquals("", row(key).getString("body"));
    }

    @Test public void failedCommitAfterDraftDeletionRollsBackMemoQueueAndDraftTogether() throws Exception {
        String key = create(), baseline = LocalRepository.nativeMemoBaseline(row(key));
        String frozen = frozen(key, baseline, "New", "New body"); repository.setDraft(slot(key), frozen); JSONObject before = repository.snapshot();
        long generation = scalar("SELECT generation FROM native_state WHERE id=1");
        store.getWritableDatabase().execSQL("CREATE TRIGGER synthetic_final_header_failure BEFORE UPDATE ON native_state "
                + "BEGIN SELECT RAISE(ABORT, 'synthetic full disk at final header'); END");
        assertThrows(SQLiteException.class, () -> save(key, baseline, slot(key), frozen, "New", "New body"));
        assertUnchanged(before); assertEquals(generation, scalar("SELECT generation FROM native_state WHERE id=1"));
        store.getWritableDatabase().execSQL("DROP TRIGGER synthetic_final_header_failure"); reopen(); assertUnchanged(before);
        save(key, baseline, slot(key), frozen, "New", "New body");
        assertFalse(repository.containsDraft(slot(key))); assertEquals("New body", row(key).getString("body"));
    }

    @Test public void realSqlitePageLimitFailureKeepsDraftAndAllowsRecoveryAfterCapacityReturns() throws Exception {
        String key = create(), baseline = LocalRepository.nativeMemoBaseline(row(key));
        repository.setDraft(slot(key), "retained short draft"); JSONObject before = repository.snapshot();
        long pages = scalar("PRAGMA page_count"); scalar("PRAGMA max_page_count=" + pages);
        String body = "0123456789abcdef".repeat(4096), frozen = frozen(key, baseline, "Big", body);
        assertThrows(SQLiteException.class, () -> save(key, baseline, slot(key), frozen, "Big", body));
        assertUnchanged(before); scalar("PRAGMA max_page_count=1073741823"); reopen(); assertUnchanged(before);
        save(key, baseline, slot(key), frozen, "Big", body);
        reopen(); assertEquals(body, row(key).getString("body")); assertEquals("retained short draft", repository.draft(slot(key)));
    }


    @Test public void crossRecordSlotAndMismatchedFrozenEnvelopeCannotSaveOrConsumeAnyDraft() throws Exception {
        String key = create(), other = create(), baseline = LocalRepository.nativeMemoBaseline(row(key));
        String raw = frozen(key, baseline, "Target", "Target body");
        repository.setDraft(slot(key), raw); repository.setDraft(slot(other), "Other draft");
        JSONObject before = repository.snapshot();
        assertThrows(IllegalArgumentException.class, () -> save(key, baseline, slot(other), raw, "Target", "Target body"));
        for (String field : new String[]{"key", "account", "scope", "baseline", "title", "body"}) {
            String mismatch = new JSONObject(raw).put(field, "mismatched").toString();
            assertThrows(IllegalArgumentException.class, () -> save(key, baseline, slot(key), mismatch, "Target", "Target body"));
        }
        assertThrows(Exception.class, () -> save(key, baseline, slot(key), "{bad JSON", "Target", "Target body"));
        assertUnchanged(before);
    }

    @Test public void deletingOrConflictingParentPreventsMemoSaveWithoutConsumingInput() throws Exception {
        String key = create(), baseline = LocalRepository.nativeMemoBaseline(row(key));
        String raw = frozen(key, baseline, "Title", "Retained body"); repository.setDraft(slot(key), raw);
        repository.markConflict(repository.nextOperation().getString("op_id"), null, "synthetic parent conflict");
        JSONObject before = repository.snapshot();
        assertThrows(IllegalStateException.class, () -> save(key, baseline, slot(key), raw, "Title", "Retained body"));
        assertUnchanged(before);
        JSONObject state = repository.snapshot(); state.put("conflicts", new JSONArray());
        String parentKey = "memo-group:" + row(key).getString("group_id");
        state.getJSONObject("entities").getJSONObject(parentKey).getJSONObject("local").put("deleted_at", "2026-11-09T00:00:00Z");
        store.write(state); reopen(); before = repository.snapshot();
        assertThrows(IllegalStateException.class, () -> save(key, baseline, slot(key), raw, "Title", "Retained body"));
        assertUnchanged(before);
    }

    @Test public void corruptedNativeChunksAreSurfacedAcrossReopenWithoutReinitialization() throws Exception {
        String key = create(); repository.setDraft(slot(key), "recovery evidence");
        long items = scalar("SELECT count(*) FROM native_items"), chunks = scalar("SELECT count(*) FROM native_chunks");
        store.getWritableDatabase().execSQL("UPDATE native_chunks SET payload=zeroblob(length(payload)) WHERE section='entities' AND item_key=?", new Object[]{key});
        long generation = scalar("SELECT generation FROM native_state WHERE id=1");
        store.close(); store = new SqliteStateStore(context);
        IOException failure = assertThrows(IOException.class, () -> new LocalRepository(store));
        assertTrue(failure.getMessage().contains("保留"));
        assertEquals(items, scalar("SELECT count(*) FROM native_items")); assertEquals(chunks, scalar("SELECT count(*) FROM native_chunks"));
        assertEquals(generation, scalar("SELECT generation FROM native_state WHERE id=1"));
    }
}
