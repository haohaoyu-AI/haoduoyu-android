package xyz.haoduoyu.personal.offline;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;
import java.io.IOException;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import static org.junit.Assert.*;

/** Explicit v3 labels extend, rather than reinterpret, the original immutable core outbox. */
public final class NoteLabelsCoreTest {
    private static final String SCOPE = "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa";
    private static final String DATE = "2026-10-26";
    private static final class Memory implements LocalRepository.Store {
        JSONObject value; boolean fail;
        public JSONObject read() { return JsonUtil.copy(value); }
        public void write(JSONObject next) throws Exception { if (fail) throw new IOException("synthetic disk failure"); value = JsonUtil.copy(next); }
    }
    private static LocalRepository repository(Memory memory) throws Exception {
        LocalRepository repository = new LocalRepository(memory);
        repository.discoverPublicTarget(ApiClient.ORIGIN, SCOPE); repository.consentPublicUpload(ApiClient.ORIGIN, SCOPE);
        return repository;
    }
    private static JSONObject content(String text, JSONArray labels) throws Exception {
        JSONObject result = new JSONObject().put("text", text); if (labels != null) result.put("labels", labels); return result;
    }
    private static JSONObject wire(JSONObject operation, boolean labels) throws Exception {
        JSONObject payload = operation.getJSONObject("payload");
        JSONObject body = new JSONObject().put("text", payload.getString("text")).put("save_id", operation.getString("op_id"));
        JSONObject result = new JSONObject().put("identity_mode", "public").put("origin", ApiClient.ORIGIN)
                .put("scope_id", SCOPE).put("account_id", LocalRepository.publicAccountId(ApiClient.ORIGIN, SCOPE))
                .put("method", "PUT").put("body", body);
        if (labels) { body.put("labels", payload.getJSONArray("labels")); result.put("headers", new JSONObject().put("X-Note-Labels-Version", "3")); }
        return result;
    }

    @Test public void explicitLabelsNormalizeAndInvalidSelectionKeepsTheDraftAndState() throws Exception {
        Memory memory = new Memory(); LocalRepository repository = repository(memory);
        repository.setDraft("draft", "recoverable body");
        repository.setDraft("draft:labels", "[\"工作\",\"生活\"]");
        JSONArray supplied = new JSONArray().put(" 工作 ").put("生活").put("工作");
        String key = repository.createFromDraft("note_entry", "work", DATE, content("body", supplied), "draft");
        assertFalse(repository.containsDraft("draft")); assertFalse(repository.containsDraft("draft:labels")); assertEquals(3, supplied.length());
        assertEquals(2, repository.snapshot().getJSONObject("entities").getJSONObject(key).getJSONObject("local").getJSONArray("labels").length());
        repository.setDraft("invalid", "must remain"); JSONObject before = repository.snapshot();
        assertThrows(IllegalArgumentException.class, () -> repository.createFromDraft("note_entry", "life", DATE,
                content("new", new JSONArray().put("bad\nname")), "invalid"));
        assertTrue(JsonUtil.equal(before, repository.snapshot())); assertTrue(repository.containsDraft("invalid"));
    }

    @Test public void editingLabelsCannotRewriteAnAlreadyFrozenLegacyRequest() throws Exception {
        LocalRepository repository = repository(new Memory());
        String key = repository.create("note_entry", "life", DATE, content("original", null));
        JSONObject operation = repository.nextOperation(), originalWire = wire(operation, false);
        repository.freezeOperation(operation.getString("op_id"), originalWire);
        repository.editNoteWithLabels(key, "new body", new JSONArray().put("工作"));
        assertTrue(JsonUtil.equal(originalWire, repository.nextOperation().getJSONObject("wire")));
        assertFalse(repository.nextOperation().getJSONObject("wire").has("headers"));
        JSONArray operations = repository.snapshot().getJSONArray("operations"); assertEquals(2, operations.length());
        assertEquals("工作", operations.getJSONObject(1).getJSONObject("payload").getJSONArray("labels").getString(0));
    }

    @Test public void bodyOnlyEditsDoNotTurnHydrationHintsIntoANewLabelsWrite() throws Exception {
        LocalRepository repository = repository(new Memory());
        String key = repository.create("note_entry", "life", DATE, content("first", new JSONArray().put("生活")));
        // Before transport, a later body save still preserves the explicitly selected unsent labels.
        repository.edit(key, content("second", null));
        JSONObject first = repository.nextOperation(); assertTrue(first.getJSONObject("payload").has("labels"));
        repository.freezeOperation(first.getString("op_id"), wire(first, true));
        repository.edit(key, content("third", null));
        JSONObject tail = repository.snapshot().getJSONArray("operations").getJSONObject(1);
        assertFalse("A frozen earlier selection must not be silently reapplied by a body-only edit", tail.getJSONObject("payload").has("labels"));
        assertTrue(repository.snapshot().getJSONObject("entities").getJSONObject(key).getJSONObject("local").has("labels"));
        repository.setDraft("edit", "body"); repository.setDraft("edit:labels", "[]");
        repository.editFromDraft(key, content("fourth", new JSONArray()), "edit", null);
        assertFalse(repository.containsDraft("edit:labels"));
        assertEquals(0, repository.snapshot().getJSONArray("operations").getJSONObject(1).getJSONObject("payload").getJSONArray("labels").length());
    }

    @Test public void auxiliaryLabelChangesAreDetachedAndRollBackWithCoreStoreFailures() throws Exception {
        Memory memory = new Memory(); LocalRepository repository = repository(memory);
        JSONObject[] leaked = {null};
        repository.mutateLabelState(labels -> { labels.put("queue", new JSONArray()); leaked[0] = labels; });
        leaked[0].put("after_commit_mutation", true);
        assertFalse(repository.noteLabelsState().has("after_commit_mutation"));
        repository.mutateTodoFeatures(features -> features.put("completed_mode", "show"));
        assertEquals("show", repository.todoFeaturesState().getString("completed_mode"));
        assertFalse(repository.noteLabelsState().has("completed_mode"));
        repository.todoFeaturesState().put("caller", true);
        assertFalse(repository.todoFeaturesState().has("caller"));
        JSONObject before = repository.snapshot(); memory.fail = true;
        assertThrows(IOException.class, () -> repository.mutateLabelState(labels -> labels.put("changed", true)));
        assertThrows(IOException.class, () -> repository.mutateTodoFeatures(features -> features.put("completed_mode", "hide")));
        assertTrue(JsonUtil.equal(before, repository.snapshot())); memory.fail = false;
        JSONObject detached = repository.noteLabelsState(); detached.put("caller", true);
        assertFalse(repository.noteLabelsState().has("caller"));
    }

    @Test public void onlyWhitelistedProtocolHeadersReachAnExplicitlySupportingTransport() throws Exception {
        AtomicInteger calls = new AtomicInteger(); JSONObject[] observed = {null};
        ApiClient api = new ApiClient(new ApiClient.Transport() {
            public ApiClient.Response send(String method, String path, JSONObject body) { throw new AssertionError("Expected explicit header overload"); }
            public ApiClient.Response send(String method, String path, JSONObject body, JSONObject headers) throws Exception {
                calls.incrementAndGet(); observed[0] = headers;
                return new ApiClient.Response(200, new JSONObject().put("data", new JSONObject()));
            }
        });
        JSONObject headers = NoteLabelsProtocol.headers(); api.object("GET", ApiClient.PREFIX + "/note-entries/labels", null, headers);
        headers.put("caller_mutation", true); assertEquals(2, observed[0].length());
        assertThrows(IllegalArgumentException.class, () -> api.object("GET", ApiClient.PREFIX + "/note-entries/labels", null,
                new JSONObject().put("Cookie", "must-never-be-forwarded")));
        assertThrows(IllegalArgumentException.class, () -> ApiClient.checkedProtocolHeaders(new JSONObject().put("X-Note-Labels-Version", "0")));
        assertEquals(1, calls.get());
    }

    private static final class LabelsServer implements ApiClient.Transport {
        final SyncEngineTest.Server core = new SyncEngineTest.Server();
        final Map<String, JSONArray> labels = new HashMap<>();
        JSONObject lastNoteHeaders;
        public ApiClient.Response send(String method, String path, JSONObject body) throws Exception { return send(method, path, body, new JSONObject()); }
        public ApiClient.Response send(String method, String path, JSONObject body, JSONObject headers) throws Exception {
            if ("GET".equals(method) && path.startsWith(ApiClient.PREFIX + "/note-entries/") && !path.contains("/operations/")) {
                assertEquals("3", headers.getString("X-Note-Labels-Version"));
                String id = path.substring(path.lastIndexOf('/') + 1);
                JSONObject canonical = core.rows.get("note-entry:" + id); assertNotNull(canonical);
                JSONObject raw = new JSONObject().put("id", id);
                for (String field : new String[]{"category", "date", "text", "version", "change_seq", "created_at", "updated_at", "deleted_at"}) raw.put(field, canonical.get(field));
                raw.put("content_hash", JsonUtil.sha256(raw));
                raw.put("labels_version", 3).put("labels", labels.get(id) == null ? new JSONArray() : JsonUtil.copy(labels.get(id)))
                        .put("deleted", !canonical.isNull("deleted_at")).put("can_edit", true);
                return new ApiClient.Response(200, new JSONObject().put("data", raw));
            }
            if ("PUT".equals(method) && path.startsWith(ApiClient.PREFIX + "/note-entries/")) {
                lastNoteHeaders = JsonUtil.copy(headers); assertEquals("3", headers.getString("X-Note-Labels-Version"));
                String id = path.substring(path.lastIndexOf('/') + 1);
                try { return core.send(method, path, body); }
                finally { if (core.rows.containsKey("note-entry:" + id)) labels.put(id, JsonUtil.copy(body.getJSONArray("labels"))); }
            }
            return core.send(method, path, body);
        }
    }

    @Test public void successfulV3WriteChecksRawLabelsWithoutChangingCanonicalHashProjection() throws Exception {
        LocalRepository repository = repository(new Memory()); LabelsServer server = new LabelsServer();
        String key = repository.create("note_entry", "work", DATE, content("v3 body", new JSONArray().put("工作").put("生活")));
        new SyncEngine(repository, new ApiClient(server)).run();
        assertNull(repository.nextOperation()); assertEquals("3", server.lastNoteHeaders.getString("X-Note-Labels-Version"));
        JSONObject entry = repository.snapshot().getJSONObject("entities").getJSONObject(key);
        assertFalse(entry.getJSONObject("server").has("labels"));
        assertEquals(2, entry.getJSONObject("local").getJSONArray("labels").length()); assertTrue(entry.getBoolean("labels_unknown"));
    }

    @Test public void committedReceiptAndUnchangedBodyHashDoNotProveTheCurrentLabels() throws Exception {
        LocalRepository repository = repository(new Memory()); LabelsServer server = new LabelsServer(); server.core.lostReply = true;
        String key = repository.create("note_entry", "life", DATE, content("same body", new JSONArray().put("生活")));
        new SyncEngine(repository, new ApiClient(server)).run();
        JSONObject originalWire = repository.nextOperation().getJSONObject("wire");
        String id = key.substring(key.indexOf(':') + 1); server.labels.put(id, new JSONArray().put("工作"));
        repository.setUiState("server_retry_until", "0");
        new SyncEngine(repository, new ApiClient(server)).run();
        JSONObject pending = repository.snapshot().getJSONArray("operations").getJSONObject(0);
        assertEquals("conflict", pending.getString("status"));
        assertTrue(JsonUtil.equal(originalWire, pending.getJSONObject("wire")));
        JSONObject conflict = repository.snapshot().getJSONArray("conflicts").getJSONObject(0);
        assertTrue(conflict.getBoolean("labels_remote_verified"));
        assertEquals("工作", conflict.getJSONObject("labels_remote").getJSONArray("labels").getString(0));
        assertEquals("生活", conflict.getJSONObject("local").getJSONArray("labels").getString(0));
        assertEquals(1, server.core.puts);
    }
}
