package xyz.haoduoyu.personal.offline;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import static org.junit.Assert.*;

/** Synthetic-only proof that a native label read cannot submit either outbox or alter drafts. */
public final class NativeNoteLabelsReadTest {
    public static final String SCOPE = String.join("", java.util.Collections.nCopies(64, "a"));
    public static final String KEY = "note-entry:11111111-1111-4111-8111-111111111111";
    public static final String DAY = "2026-11-04", TIME = DAY + "T08:00:00Z";
    public static JSONObject rawFixture() throws Exception {
        JSONObject raw = new JSONObject().put("id", KEY.substring(11)).put("category", "life").put("date", DAY)
                .put("text", "Synthetic retained body").put("version", 1).put("change_seq", 1)
                .put("created_at", TIME).put("updated_at", TIME).put("deleted_at", JSONObject.NULL)
                .put("deleted", false).put("can_edit", true).put("labels_version", 3)
                .put("labels", new JSONArray().put("旅行").put("生活"));
        JSONObject hash = new JSONObject();
        for (String field : new String[]{"id","category","date","text","version","change_seq","created_at","updated_at","deleted_at"}) hash.put(field, raw.get(field));
        return raw.put("content_hash", JsonUtil.sha256(hash));
    }
    public static JSONObject canonicalFixture() throws Exception {
        JSONObject raw = rawFixture(), row = new JSONObject().put("entity_id", KEY).put("entity_type", "life_note")
                .put("source", "note_entry").put("source_id", raw.getString("id"));
        for (String field : new String[]{"category","date","text","version","change_seq","created_at","updated_at","deleted_at"}) row.put(field, raw.get(field));
        return row.put("content_hash", JsonUtil.sha256(row));
    }
    public static void installRemote(LocalRepository core) throws Exception {
        core.discoverPublicTarget(ApiClient.ORIGIN, SCOPE);
        JSONObject manifest = new JSONObject().put("snapshot_format", "haoduoyu-workbench-snapshot-v2").put("scope_id", SCOPE).put("complete", true);
        core.applyRemote(core.workspace().getString("account_id"), SCOPE, new JSONArray().put(canonicalFixture()), manifest);
    }
    public static JSONObject indexFixture(String scope) throws Exception {
        JSONObject canonical = canonicalFixture();
        JSONArray descriptors = new JSONArray().put(new JSONObject().put("entity_id", KEY)
                .put("entity_type", "life_note").put("date", DAY).put("updated_at", TIME)
                .put("deleted_at", JSONObject.NULL).put("content_hash", canonical.getString("content_hash")));
        JSONObject index = new JSONObject().put("snapshot_format", "haoduoyu-workbench-snapshot-v2").put("scope_id", scope)
                .put("entities", descriptors);
        String hash = JsonUtil.sha256(index);
        String dateHash = JsonUtil.sha256(new JSONObject().put("scope_id", scope).put("entities", descriptors));
        String globalHash = JsonUtil.sha256(new JSONObject().put("scope_id", scope).put("entities", new JSONArray()));
        return index.put("complete", true).put("projection", "current").put("timezone", "Asia/Shanghai")
                .put("manifest_hash", hash).put("index_hash", hash).put("global_content_hash", globalHash)
                .put("dates", new JSONArray().put(new JSONObject().put("date", DAY).put("content_hash", dateHash)));
    }
    private static final class Memory implements LocalRepository.Store {
        JSONObject saved;
        public JSONObject read() { return JsonUtil.copy(saved); }
        public void write(JSONObject value) { saved = JsonUtil.copy(value); }
    }
    private interface Checked { void run() throws Exception; }
    private static void rejects(Checked run) throws Exception { try { run.run(); fail("Must fail closed"); } catch (IOException | IllegalStateException expected) { } }
    private static LocalRepository core() throws Exception { LocalRepository core = new LocalRepository(new Memory()); installRemote(core); return core; }
    private static String account(LocalRepository core) { return core.snapshot().optString("account_id"); }
    private static JSONObject outsideCache(LocalRepository core) { JSONObject result = core.snapshot(); result.remove("note_labels_v3"); return result; }
    public static class GetOnly implements ApiClient.Transport {
        public final List<String> calls = new ArrayList<>();
        public int indexes, authReads, authStatus, detailStatus;
        public boolean differentScope, changeLastIndex, changeFinalIdentity;
        public Runnable duringDetail, afterFinalIndex;
        public JSONObject raw;
        public ApiClient.Response send(String method, String path, JSONObject body) { throw new AssertionError("Protocol-aware transport required"); }
        public ApiClient.Response send(String method, String path, JSONObject body, JSONObject headers) throws Exception {
            calls.add(method + " " + path); assertEquals("Read must never submit pending work", "GET", method); assertNull(body);
            if ("/api/v1/auth/me".equals(path)) {
                authReads++;
                return authStatus > 0 ? error(authStatus) : ok(new JSONObject().put("id", changeFinalIdentity && authReads > 1 ? "different-synthetic-owner" : ApiClient.PUBLIC_BUSINESS_ID).put("publicBusiness", !changeFinalIdentity || authReads == 1));
            }
            if ((ApiClient.PREFIX + WorkbenchScope.PATH).equals(path)) return error(404);
            if ("/api/v1/workbench-snapshot/index?version=2".equals(path)) {
                indexes++;
                JSONObject value = indexFixture(differentScope || changeLastIndex && indexes > 1 ? SCOPE.replace('a', 'b') : SCOPE);
                if (indexes > 1 && afterFinalIndex != null) afterFinalIndex.run();
                return ok(value);
            }
            assertEquals("/api/v1/note-entries/" + KEY.substring(11), path);
            assertEquals("3", headers.getString("X-Note-Labels-Version")); assertEquals("1", headers.getString("X-Note-Labels-Archive"));
            if (duringDetail != null) duringDetail.run();
            return detailStatus > 0 ? error(detailStatus) : ok(raw == null ? rawFixture() : raw);
        }
        private static ApiClient.Response ok(JSONObject value) throws Exception { return new ApiClient.Response(200, new JSONObject().put("data", value)); }
        private static ApiClient.Response error(int code) throws Exception { return new ApiClient.Response(code, new JSONObject().put("error", new JSONObject().put("code", "SYNTHETIC").put("message", "Synthetic failure")), code == 429 ? 60000 : 0); }
    }
    private static void read(LocalRepository core, GetOnly remote, LabelSyncEngine.ReadCancellation token) throws Exception {
        LabelSyncEngine.Result result = new LabelSyncEngine(core, new ApiClient(remote)).readOnly(KEY, account(core), SCOPE, token);
        assertEquals(1, result.hydrated); assertEquals(0, result.committed); assertFalse(result.more);
    }

    @Test public void newLocalUnattemptedNotesProjectCategoryDefaultWithoutChangingState() throws Exception {
        LocalRepository core = new LocalRepository(new Memory());
        for (String category : new String[]{"life", "work"}) {
            String key = core.create("note_entry", category, DAY, new JSONObject().put("text", "Local " + category));
            String before = core.snapshot().toString(); JSONObject info = new LabelRepository(core).labelsForNote(key);
            assertTrue(info.getBoolean("known")); assertFalse(info.getBoolean("stale")); assertEquals(0, info.getInt("version"));
            assertEquals("work".equals(category) ? "[\"工作\"]" : "[\"生活\"]", info.getJSONArray("labels").toString());
            assertEquals(before, core.snapshot().toString());
            core.edit(key, new JSONObject().put("labels", new JSONArray().put("旅行").put(info.getJSONArray("labels").get(0))));
            assertEquals(2, new LabelRepository(core).labelsForNote(key).getJSONArray("labels").length());
        }
    }
    @Test public void explicitEmptySelectionStaysEmptyAndNeverGetsDefaultBuiltin() throws Exception {
        LocalRepository core = new LocalRepository(new Memory()); String key = core.create("note_entry", "work", DAY, new JSONObject().put("text", "Empty").put("labels", new JSONArray()));
        assertTrue(new LabelRepository(core).labelsForNote(key).getBoolean("known")); assertEquals(0, new LabelRepository(core).labelsForNote(key).getJSONArray("labels").length());
    }
    @Test public void frozenAttemptedConflictedDeletedAndUnprovenLocalRowsRemainUnknown() throws Exception {
        for (String fault : new String[]{"frozen", "wire", "attempted", "attempted_at", "conflict", "deleted", "server", "version", "no_operation", "label"}) {
            LocalRepository core = new LocalRepository(new Memory()); String key = core.create("note_entry", "life", DAY, new JSONObject().put("text", "Keep"));
            JSONObject state = core.snapshot(), entry = state.getJSONObject("entities").getJSONObject(key), row = entry.getJSONObject("local"), op = state.getJSONArray("operations").getJSONObject(0);
            switch (fault) {
                case "frozen": op.put("status", "frozen"); break;
                case "wire": op.put("wire", new JSONObject()); break;
                case "attempted": op.put("attempted", true); break;
                case "attempted_at": op.put("attempted_at", 1); break;
                case "conflict": state.getJSONArray("conflicts").put(new JSONObject().put("entity_id", key).put("resolved", false)); break;
                case "deleted": row.put("deleted_at", TIME); break;
                case "server": entry.put("server", JsonUtil.copy(row)); break;
                case "version": row.put("version", 1); break;
                case "no_operation": state.put("operations", new JSONArray()); break;
                case "label": row.put("label", "legacy hint"); break;
            }
            assertFalse(fault, new LabelRepository(core).labelsForNote(state, key).getBoolean("known"));
        }
    }
    @Test public void authorizedOutboxesAndBodyAndLabelDraftsRemainByteIdenticalAfterRead() throws Exception {
        LocalRepository core = core(); core.consentPublicUpload(ApiClient.ORIGIN, SCOPE);
        core.edit(KEY, new JSONObject().put("text", "Pending body")); core.setDraft("edit:" + KEY, "Newer body draft");
        core.setDraft("edit:" + KEY + ":labels", "{retained unparsed label draft}");
        LabelRepository labels = new LabelRepository(core); labels.enqueueCreate("Queued registry label");
        JSONObject before = outsideCache(core), sidecar = labels.snapshot(); GetOnly remote = new GetOnly();
        read(core, remote, new LabelSyncEngine.ReadCancellation());
        assertTrue(JsonUtil.equal(before, outsideCache(core))); assertTrue(JsonUtil.equal(sidecar.getJSONArray("operations"), labels.snapshot().getJSONArray("operations")));
        assertFalse(core.noteLabelsState().optBoolean("enabled")); assertTrue(labels.labelsForNote(KEY).getBoolean("known"));
        assertEquals("[\"旅行\",\"生活\"]", labels.labelsForNote(KEY).getJSONArray("labels").toString()); assertEquals(7, remote.calls.size());
    }
    @Test public void staleCacheCanBeHydratedWithoutReplayingAnUncertainDelete() throws Exception {
        LocalRepository core = core(); core.consentPublicUpload(ApiClient.ORIGIN, SCOPE); LabelRepository labels = new LabelRepository(core);
        labels.cacheEntry(SCOPE, KEY, canonicalFixture(), rawFixture()); String id = labels.enqueueConfirmed("delete", "旅行", System.currentTimeMillis());
        labels.freeze(id, ApiClient.ORIGIN, SCOPE, System.currentTimeMillis()); labels.markAttempted(id); labels.markUncertain(id, "Unknown old result");
        core.mutateLabelState(state -> state.getJSONObject("namespaces").getJSONObject(SCOPE).getJSONObject("notes").getJSONObject(KEY).put("stale", true));
        String operations = labels.snapshot().getJSONArray("operations").toString(); assertFalse(labels.labelsForNote(KEY).getBoolean("known"));
        read(core, new GetOnly(), new LabelSyncEngine.ReadCancellation()); assertTrue(labels.labelsForNote(KEY).getBoolean("known")); assertEquals(operations, labels.snapshot().getJSONArray("operations").toString());
    }
    @Test public void emptyOrWrongAccountBindingNeverDiscoversOrMakesARequest() throws Exception {
        LocalRepository empty = new LocalRepository(new Memory()); GetOnly remote = new GetOnly();
        rejects(() -> read(empty, remote, new LabelSyncEngine.ReadCancellation())); assertTrue(remote.calls.isEmpty());
        LocalRepository core = core(); String before = core.snapshot().toString();
        rejects(() -> new LabelSyncEngine(core, new ApiClient(remote)).readOnly(KEY, "wrong-account", SCOPE, new LabelSyncEngine.ReadCancellation()));
        assertTrue(remote.calls.isEmpty()); assertEquals(before, core.snapshot().toString());
    }
    @Test public void wrongScopeOrChangedIndexNeverCachesPartialLabels() throws Exception {
        for (boolean finalIndex : new boolean[]{false, true}) {
            LocalRepository core = core(); String before = core.snapshot().toString(); GetOnly remote = new GetOnly();
            if (finalIndex) remote.changeLastIndex = true; else remote.differentScope = true;
            rejects(() -> read(core, remote, new LabelSyncEngine.ReadCancellation())); assertEquals(before, core.snapshot().toString());
        }
    }
    @Test public void cancellationDuringDetailOrFinalResponseNeverCommitsCache() throws Exception {
        for (boolean finalIndex : new boolean[]{false, true}) {
            LocalRepository core = core(); String before = core.snapshot().toString(); GetOnly remote = new GetOnly(); LabelSyncEngine.ReadCancellation token = new LabelSyncEngine.ReadCancellation();
            if (finalIndex) remote.afterFinalIndex = token::cancel; else remote.duringDetail = token::cancel;
            rejects(() -> read(core, remote, token)); assertEquals(before, core.snapshot().toString());
        }
    }
    @Test public void cancellationBeforeReadMakesNoRequest() throws Exception {
        LocalRepository core = core(); GetOnly remote = new GetOnly(); LabelSyncEngine.ReadCancellation token = new LabelSyncEngine.ReadCancellation(); token.cancel();
        rejects(() -> read(core, remote, token)); assertTrue(remote.calls.isEmpty());
    }
    @Test public void incompleteOrChangedNoteNeverPretendsUnknownLabelsAreEmpty() throws Exception {
        for (String fault : new String[]{"old", "missing", "body"}) {
            LocalRepository core = core(); String before = core.snapshot().toString(); GetOnly remote = new GetOnly(); remote.raw = rawFixture();
            if ("old".equals(fault)) remote.raw.put("labels_version", 2); else if ("missing".equals(fault)) remote.raw.remove("labels"); else remote.raw.put("text", "Changed remotely");
            rejects(() -> read(core, remote, new LabelSyncEngine.ReadCancellation())); assertEquals(before, core.snapshot().toString());
        }
    }
    @Test public void authFailureAndReadThrottleKeepOutboxesAndRespectNextReadDelay() throws Exception {
        for (int status : new int[]{401, 429}) {
            LocalRepository core = core(); core.edit(KEY, new JSONObject().put("text", "Pending")); LabelRepository labels = new LabelRepository(core); labels.enqueueCreate("Preserve");
            JSONObject entries = core.snapshot().getJSONObject("entities"), operations = core.snapshot().getJSONArray("operations").getJSONObject(0);
            String labelOps = labels.snapshot().getJSONArray("operations").toString(); GetOnly remote = new GetOnly();
            if (status == 401) remote.authStatus = status; else remote.detailStatus = status;
            rejects(() -> read(core, remote, new LabelSyncEngine.ReadCancellation()));
            assertTrue(JsonUtil.equal(entries, core.snapshot().getJSONObject("entities"))); assertTrue(JsonUtil.equal(operations, core.snapshot().getJSONArray("operations").getJSONObject(0)));
            assertEquals(labelOps, labels.snapshot().getJSONArray("operations").toString()); assertFalse(labels.labelsForNote(KEY).getBoolean("known"));
            if (status == 429) { int count = remote.calls.size(); rejects(() -> read(core, remote, new LabelSyncEngine.ReadCancellation())); assertEquals(count, remote.calls.size()); }
        }
    }
    @Test public void identityChangeAfterDetailPreservesTheEntireOldCacheAndDrafts() throws Exception {
        LocalRepository core = core(); LabelRepository labels = new LabelRepository(core);
        labels.cacheEntry(SCOPE, KEY, canonicalFixture(), rawFixture());
        core.setDraft("edit:" + KEY, "Retained input");
        core.mutateLabelState(state -> state.getJSONObject("namespaces").getJSONObject(SCOPE).getJSONObject("notes").getJSONObject(KEY).put("stale", true));
        String before = core.snapshot().toString(); GetOnly remote = new GetOnly(); remote.changeFinalIdentity = true;
        rejects(() -> read(core, remote, new LabelSyncEngine.ReadCancellation()));
        assertEquals(2, remote.authReads); assertEquals(7, remote.calls.size()); assertEquals(before, core.snapshot().toString());
    }
    @Test public void malformedOrMismatchedSourceIdNeverBecomesAnHttpPath() throws Exception {
        for (String id : new String[]{"../../labels?unexpected=true", "22222222-2222-4222-8222-222222222222"}) {
            Memory memory = new Memory(); LocalRepository core = new LocalRepository(memory); installRemote(core);
            JSONObject stored = core.snapshot(); stored.getJSONObject("entities").getJSONObject(KEY).getJSONObject("server").put("source_id", id);
            memory.write(stored); LocalRepository reload = new LocalRepository(memory); GetOnly remote = new GetOnly(); String before = reload.snapshot().toString();
            rejects(() -> read(reload, remote, new LabelSyncEngine.ReadCancellation()));
            assertTrue(remote.calls.isEmpty()); assertEquals(before, reload.snapshot().toString());
        }
    }
    @Test public void versionChangeWhileReadingPreservesNewBaselineAndRefusesOldLabels() throws Exception {
        LocalRepository core = core(); GetOnly remote = new GetOnly(); remote.afterFinalIndex = () -> {
            try { JSONObject row = canonicalFixture(); row.put("version", 2); row.remove("content_hash"); row.put("content_hash", JsonUtil.sha256(row));
                core.applyRemote(account(core), SCOPE, new JSONArray().put(row), new JSONObject().put("complete", true).put("snapshot_format", "haoduoyu-workbench-snapshot-v2").put("scope_id", SCOPE));
            } catch (Exception failure) { throw new AssertionError(failure); }
        };
        rejects(() -> read(core, remote, new LabelSyncEngine.ReadCancellation())); assertEquals(2, core.confirmed(KEY).getInt("version")); assertFalse(new LabelRepository(core).labelsForNote(KEY).getBoolean("known"));
    }
}
