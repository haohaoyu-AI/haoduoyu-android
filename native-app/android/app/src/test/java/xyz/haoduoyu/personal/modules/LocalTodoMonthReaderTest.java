package xyz.haoduoyu.personal.modules;

import java.io.IOException;
import java.time.YearMonth;
import java.util.Locale;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;
import xyz.haoduoyu.personal.offline.JsonUtil;
import xyz.haoduoyu.personal.offline.LocalRepository;
import static org.junit.Assert.*;

/** Synthetic pure projections and repository reads; this provider has no transport dependency. */
public final class LocalTodoMonthReaderTest {
    static final class Store implements LocalRepository.Store {
        String saved;int reads, writes;
        public JSONObject read() throws Exception {reads++;return saved == null ? null : new JSONObject(saved);}
        public void write(JSONObject state) {writes++;saved = state.toString();}
    }
    static String key(int n) {return String.format(Locale.ROOT, "todo:00000000-0000-4000-8000-%012d", n);}
    static JSONObject row(String date, int n) throws Exception {
        return new JSONObject().put("entity_id", key(n)).put("source", "todo").put("date", date).put("text", "合成待办🙂 " + n)
                .put("completed", false).put("version", 0).put("created_at", "2026-01-01T00:00:00Z")
                .put("updated_at", "2026-01-02T00:00:00Z").put("deleted_at", JSONObject.NULL);
    }
    static JSONObject entry(JSONObject row) throws Exception {return new JSONObject().put("local", row).put("server", JSONObject.NULL).put("dirty", true);}
    static JSONObject snapshot(JSONObject... rows) throws Exception {
        JSONObject entities = new JSONObject();for (JSONObject row : rows) entities.put(row.getString("entity_id"), entry(row));
        return new JSONObject().put("entities", entities).put("operations", new JSONArray());
    }
    static JSONArray items(JSONObject value, int day) throws Exception {return value.getJSONArray("days").getJSONObject(day - 1).getJSONArray("items");}
    static JSONObject only(JSONObject value, int day) throws Exception {return items(value, day).getJSONObject(0);}
    private static void reject(JSONObject payload) {assertThrows(Exception.class, () -> LocalTodoMonthReader.validate(payload, "2026-11"));}

    @Test public void malformedUnclassifiableDatesCannotSilentlyDisappearFromACompleteMonth() throws Exception {
        for(String date:new String[]{"not-a-date","2026-10-40","0000-11-04"}){
            JSONObject state=snapshot(row(date,1));String before=state.toString();
            assertThrows(Exception.class,()->LocalTodoMonthReader.project(state,"2026-11"));assertEquals(before,state.toString());
        }
    }

    @Test public void emptyFirstOfflineMonthIsCompleteAndNeverBindsIdentityOrWrites() throws Exception {
        Store store = new Store();LocalRepository repo = new LocalRepository(store);String before = store.saved;int writes = store.writes, reads = store.reads;
        ModuleData data = LocalTodoMonthReader.read(repo, "2024-02");assertTrue(data.complete);assertTrue(data.note.contains("本机快照"));
        assertEquals(29, data.payload.getJSONArray("days").length());assertTrue(data.payload.getBoolean("local_only"));
        for (int d = 1; d <= 29; d++) assertEquals(0, items(data.payload, d).length());
        assertEquals(before, store.saved);assertEquals(writes, store.writes);assertEquals(reads, store.reads);
        assertEquals("", repo.snapshot().getString("account_id"));assertEquals("", repo.snapshot().getString("scope_id"));assertEquals(0, repo.workspace().length());
        for (String field : new String[]{"scope", "scope_id", "account_id", "server", "fetched_at"}) assertFalse(data.payload.has(field));
    }
    @Test public void unsyncedCreateEditCompletionAndDeleteReflectLocalRowsWithoutInventedServerVersion() throws Exception {
        Store store = new Store();LocalRepository repo = new LocalRepository(store);
        String key = repo.create("todo", null, "2026-11-04", new JSONObject().put("text", "未同步新待办"));
        repo.editTodoText(key, "本机编辑立即可见🐟");repo.setComplete(key, true);
        String before = store.saved;JSONObject value = LocalTodoMonthReader.read(repo, "2026-11").payload, item = only(value, 4);
        assertEquals(key, item.getString("entity_id"));assertEquals("本机编辑立即可见🐟", item.getString("text"));assertTrue(item.getBoolean("completed"));
        assertEquals(0, item.getLong("local_version"));assertTrue(item.getBoolean("local_unsynced"));
        for (String field : new String[]{"version", "id", "source_id", "content_hash", "can_edit", "server", "wire"}) assertFalse(item.has(field));
        assertEquals(before, store.saved);assertEquals(before, repo.snapshot().toString());
        repo.remove(key);assertEquals(0, items(LocalTodoMonthReader.read(repo, "2026-11").payload, 4).length());
    }
    @Test public void rawTextNoteVersionsAndDetachedSnapshotArePreservedExactly() throws Exception {
        String text = "  原文 <b>🐟</b>\r\n保留空格  ", note = "备注\t原文\r\n🙂";
        JSONObject source = row("2026-11-04", 1).put("text", text).put("note", note).put("version", 7).put("completed", 1);
        JSONObject state = snapshot(source);state.getJSONObject("entities").getJSONObject(key(1)).put("dirty", false).put("local_only_retained", true);
        String before = state.toString();JSONObject value = LocalTodoMonthReader.project(state, "2026-11"), item = only(value, 4);
        assertEquals(text, item.getString("text"));assertEquals(note, item.getString("note"));assertEquals(7, item.getLong("local_version"));
        assertTrue(item.getBoolean("completed"));assertFalse(item.getBoolean("local_unsynced"));assertTrue(item.getBoolean("local_retained"));assertEquals(before, state.toString());
        source.put("text", "later snapshot mutation");assertEquals(text, item.getString("text"));item.put("note", "view-only mutation");
        assertEquals(note, source.getString("note"));JSONObject validated = LocalTodoMonthReader.validate(value, "2026-11");
        item.put("text", "later output mutation");assertEquals(text, only(validated, 4).getString("text"));
    }
    @Test public void allDatesShareOneSuppliedSnapshotAndIgnoreOtherMonthsSourcesAndArchives() throws Exception {
        JSONObject state = snapshot(row("2026-11-01", 1), row("2026-11-30", 2), row("2026-12-01", 3),
                row("2026-11-05", 4).put("deleted_at", "2026-11-06T00:00:00Z"), row("2026-11-06", 5).put("remote_missing", true));
        JSONObject entities = state.getJSONObject("entities");entities.getJSONObject(key(2)).put("transition_archive_source", "unscheduled_todo:any");
        entities.put("unrelated-note", entry(new JSONObject().put("source", "note_entry").put("date", "2026-11-04")));
        entities.put("undated-source", entry(new JSONObject().put("source", "unscheduled_todo").put("date", JSONObject.NULL)));
        JSONObject value = LocalTodoMonthReader.project(state, "2026-11");assertEquals(30, value.getJSONArray("days").length());
        for (int d = 1; d <= 30; d++) {assertEquals(YearMonth.of(2026,11).atDay(d).toString(), value.getJSONArray("days").getJSONObject(d - 1).getString("date"));assertEquals(d == 1 ? 1 : 0, items(value, d).length());}
    }
    @Test public void localFutureTransitionRetainsQueuedFrozenConflictAndUnknownStatusWithoutRequests() throws Exception {
        Store store = new Store();LocalRepository repo = new LocalRepository(store);
        String source = repo.create("unscheduled_todo", null, null, new JSONObject().put("text", "未来事项原文"));
        String target = repo.moveFutureTodo(source, "2026-11-04");JSONObject state = repo.snapshot();String before = state.toString();
        JSONObject projected = only(LocalTodoMonthReader.project(state, "2026-11"), 4), transition = projected.getJSONObject("local_transition");
        assertEquals(target, projected.getString("entity_id"));assertEquals(source, transition.getString("source_entity_id"));assertEquals("move", transition.getString("action"));
        assertEquals("queued", transition.getString("status"));assertEquals(0, projected.getLong("local_version"));assertEquals(before, state.toString());
        for (String status : new String[]{"frozen", "conflict"}) {
            JSONArray operations = state.getJSONArray("operations");operations.getJSONObject(operations.length() - 1).put("status", status);
            assertEquals(status, only(LocalTodoMonthReader.project(state, "2026-11"), 4).getJSONObject("local_transition").getString("status"));
        }
        state.put("operations", new JSONArray());assertEquals("unknown", only(LocalTodoMonthReader.project(state, "2026-11"), 4).getJSONObject("local_transition").getString("status"));
        assertFalse(transition.has("op_id"));assertFalse(transition.has("wire"));
        assertEquals(1, items(LocalTodoMonthReader.read(repo, "2026-11").payload, 4).length());
    }
    @Test public void oneDetachedGenerationCoversBothMonthEndsDespiteLaterRepositoryEdits() throws Exception {
        Store store = new Store();LocalRepository repo = new LocalRepository(store);
        String first = repo.create("todo",null,"2026-11-01",new JSONObject().put("text","月初原文"));
        String last = repo.create("todo",null,"2026-11-30",new JSONObject().put("text","月末原文"));
        JSONObject detached = repo.snapshot();String before = detached.toString();
        repo.editTodoText(first,"月初之后修改");repo.setComplete(last,true);
        JSONObject projected = LocalTodoMonthReader.project(detached,"2026-11");
        assertEquals("月初原文",only(projected,1).getString("text"));assertFalse(only(projected,30).getBoolean("completed"));assertEquals(before,detached.toString());
        JSONObject current = LocalTodoMonthReader.read(repo,"2026-11").payload;
        assertEquals("月初之后修改",only(current,1).getString("text"));assertTrue(only(current,30).getBoolean("completed"));
    }
    @Test public void malformedLocalFlagsAndUnrelatedTransitionOperationsNeverBecomeVerifiedStatus() throws Exception {
        for (String flag : new String[]{"local_only_deleted","local_only_retained"}) {
            JSONObject state = snapshot(row("2026-11-04",1));state.getJSONObject("entities").getJSONObject(key(1)).put(flag,"true");
            assertThrows(IOException.class,()->LocalTodoMonthReader.project(state,"2026-11"));
        }
        Store store = new Store();LocalRepository repo = new LocalRepository(store);
        String source = repo.create("unscheduled_todo",null,null,new JSONObject().put("text","保留排期来源"));repo.moveFutureTodo(source,"2026-11-04");
        JSONObject state = repo.snapshot();JSONArray operations = state.getJSONArray("operations");
        operations.getJSONObject(operations.length()-1).put("entity_id","unrelated-source").put("status","conflict");
        assertEquals("unknown",only(LocalTodoMonthReader.project(state,"2026-11"),4).getJSONObject("local_transition").getString("status"));
    }
    @Test public void localAndRemoteFormatsCannotSubstituteForEachOther() throws Exception {
        JSONObject value = LocalTodoMonthReader.project(snapshot(row("2026-11-04", 1)), "2026-11");
        reject(JsonUtil.copy(value).put("format", "haoduoyu-todo-month-v1"));reject(JsonUtil.copy(value).put("local_only", false));
        reject(JsonUtil.copy(value).put("complete", false));reject(JsonUtil.copy(value).put("month", "2026-10"));
        assertThrows(IOException.class, () -> TodoMonthReader.validate(value, "2026-11"));
        assertThrows(IOException.class, () -> LocalTodoMonthReader.validate(TodoMonthReaderTest.complete("2026-11"), "2026-11"));
    }
    @Test public void incompleteDuplicateCrossDayAndMalformedStatesNeverBecomeComplete() throws Exception {
        JSONObject value = LocalTodoMonthReader.project(snapshot(row("2026-11-04", 1)), "2026-11");
        JSONObject missing = JsonUtil.copy(value);missing.getJSONArray("days").remove(29);reject(missing);
        JSONObject duplicate = JsonUtil.copy(value);items(duplicate, 5).put(JsonUtil.copy(only(duplicate,4)).put("date", "2026-11-05"));reject(duplicate);
        JSONObject cross = JsonUtil.copy(value);only(cross, 4).put("date", "2026-11-03");reject(cross);
        JSONObject day = JsonUtil.copy(value);day.getJSONArray("days").getJSONObject(0).put("date", "2026-11-02");reject(day);
        for (Object[] invalid : new Object[][]{{"entity_id", "not-identity"},{"local_version", -1},{"local_version", 0.5},{"local_version", "0"},{"local_version", 9007199254740992L},
                {"local_unsynced", "true"},{"completed", 1},{"local_retained", 0},{"text", 42},{"text", " "},{"text", "\uD800"},{"text", "bad\u0000"},{"note", "\uDC00"},{"note", "bad\u0007"},
                {"created_at", "2026-02-30T00:00:00Z"},{"updated_at", "2025-01-01T00:00:00Z"}}) {
            JSONObject bad = JsonUtil.copy(value);only(bad,4).put((String)invalid[0], invalid[1]);reject(bad);
        }
        JSONObject partial = snapshot(row("2026-11-04", 1));partial.getJSONObject("entities").put("damaged", 17);
        assertThrows(IOException.class, () -> LocalTodoMonthReader.project(partial, "2026-11"));
    }
    @Test public void safeLimitsRejectRatherThanTruncateRowsBytesAndText() throws Exception {
        JSONObject value = LocalTodoMonthReader.project(snapshot(row("2026-11-04",1)), "2026-11"), sample = only(value,4);JSONArray many = items(value,4);
        for (int n = 2; n <= LocalTodoMonthReader.MAX_ROWS + 1; n++) many.put(JsonUtil.copy(sample).put("entity_id", key(n)));
        reject(value);
        JSONObject huge = LocalTodoMonthReader.project(snapshot(row("2026-11-04",1)), "2026-11");huge.put("unknown_large", new String(new char[LocalTodoMonthReader.MAX_BYTES]).replace('\0','x'));reject(huge);
        for (String field : new String[]{"text", "note"}) {
            JSONObject bad = LocalTodoMonthReader.project(snapshot(row("2026-11-04",1)), "2026-11");only(bad,4).put(field, new String(new char["text".equals(field) ? 501 : 4001]).replace('\0','x'));reject(bad);
        }
        JSONObject bigState = snapshot();JSONObject entities = bigState.getJSONObject("entities");String note = new String(new char[4000]).replace('\0','鱼');
        for (int n = 1; n <= 400; n++) entities.put(key(n), entry(row("2026-11-04",n).put("note", note)));
        assertThrows(IOException.class, () -> LocalTodoMonthReader.project(bigState, "2026-11"));
    }
    @Test public void cancellationAndInvalidMonthsDoNotWriteOrReturnPartialMonths() throws Exception {
        Store store = new Store();LocalRepository repo = new LocalRepository(store);String before = store.saved;
        for (String month : new String[]{"0000-01", "2026-13", "2026-1", "2026-11&x=1", null}) assertThrows(IllegalArgumentException.class, () -> LocalTodoMonthReader.read(repo,month));
        Thread.currentThread().interrupt();try {assertThrows(InterruptedException.class, () -> LocalTodoMonthReader.read(repo,"2026-11"));} finally {Thread.interrupted();}
        assertEquals(before, store.saved);
    }
}
