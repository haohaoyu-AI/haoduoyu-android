package xyz.haoduoyu.personal.offline;

import static org.junit.Assert.*;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;

public final class FutureTodoScheduleTest {
    private static final String SCOPE = "a".repeat(64);
    private static final String OTHER = "b".repeat(64);
    private static final String ID = "20000000-0000-4000-8000-000000000732";
    private static final String KEY = "unscheduled_todo:" + ID;
    private static final class Memory implements LocalRepository.Store {
        JSONObject value;
        public JSONObject read() { return value == null ? null : JsonUtil.copy(value); }
        public void write(JSONObject state) { value = JsonUtil.copy(state); }
    }

    private static LocalRepository repository(Memory memory) throws Exception {
        LocalRepository repository = new LocalRepository(memory);
        repository.discoverPublicTarget(ApiClient.ORIGIN, SCOPE);
        apply(repository, 1);
        return repository;
    }

    private static void apply(LocalRepository repository, int version) throws Exception {
        JSONObject row = new JSONObject().put("entity_id", KEY).put("source_id", ID).put("version", version)
                .put("source", "unscheduled_todo").put("entity_type", "unscheduled_todo")
                .put("text", "Synthetic future todo").put("date", JSONObject.NULL)
                .put("completed", 0).put("deleted_at", JSONObject.NULL);
        repository.applyRemote(LocalRepository.publicAccountId(ApiClient.ORIGIN, SCOPE), SCOPE, new JSONArray().put(row),
                new JSONObject().put("scope_id", SCOPE).put("snapshot_format", SyncEngine.FORMAT_V2).put("complete", true));
    }

    @Test public void deadlinesOverridePeriodsAtShanghaiWeekAndYearBoundaries() throws Exception {
        java.time.LocalDate today=java.time.LocalDate.of(2026,12,31);
        JSONObject detail=new JSONObject().put("period","2027-05");
        assertEquals(3,FutureTodoSchedule.group(detail,today));
        assertEquals(0,FutureTodoSchedule.group(detail.put("due_date","2027-01-03"),today));
        assertEquals(1,FutureTodoSchedule.group(detail.put("due_date","2027-01-04"),today));
        assertEquals(3,FutureTodoSchedule.group(detail.put("due_date","2027-01-11"),today));
        assertEquals(4,FutureTodoSchedule.group(null,today));
    }

    @Test public void deadlineWritesSurviveRestartAndKeepRecurrence() throws Exception {
        for (String due : new String[]{"2026-12-31", ""}) {
            Memory memory = new Memory();
            LocalRepository repository = repository(memory);
            FutureTodoSchedule.refresh(repository,new ApiClient(new Server()),KEY);
            repository.setFutureDueDate(KEY,1,SCOPE,due);
            JSONObject payload=new LocalRepository(memory).nextOperation().getJSONObject("payload");
            assertEquals(due,payload.getString("due_date"));
            assertEquals("week",payload.getString("recurrence"));
            assertThrows(IllegalStateException.class,()->repository.setFutureDueDate(KEY,1,SCOPE,due));
        }
    }

    @Test public void localDeadlineIsVisibleWhileCreationWaitsForItsFirstReceipt() throws Exception {
        Memory memory = new Memory();
        LocalRepository repo = new LocalRepository(memory);
        String key = repo.create("unscheduled_todo", null, null, new JSONObject().put("text", "Synthetic reminder"));
        JSONObject state = repo.snapshot();
        repo.setFutureDueDate(key, 0, state.optString("scope_id"), "2026-12-15");
        JSONObject restarted = new LocalRepository(memory).snapshot();
        assertEquals("2026-12-15", FutureTodoSchedule.forDisplay(restarted, key).getString("due_date"));
        assertEquals(2, restarted.getJSONArray("operations").length());
    }

    private static final class Server implements ApiClient.Transport {
        final List<String> calls = new ArrayList<>();
        int scopeCount, version = 1;
        boolean movesScope;
        public ApiClient.Response send(String method, String path, JSONObject body) throws Exception {
            assertEquals("GET", method);
            assertNull(body);
            calls.add(path);
            JSONObject data;
            if (path.equals(ApiClient.PREFIX + "/auth/me"))
                data = new JSONObject().put("id", ApiClient.PUBLIC_BUSINESS_ID).put("publicBusiness", true);
            else if (path.equals(ApiClient.PREFIX + WorkbenchScope.PATH)) {
                scopeCount++;
                data = new JSONObject().put("scope_id", movesScope && scopeCount > 1 ? OTHER : SCOPE)
                        .put("scope_only", true).put("complete", true).put("projection", "current");
            } else if (path.equals(ApiClient.PREFIX + "/unscheduled-todos/" + ID)) data = future();
            else if (path.equals(ApiClient.PREFIX + "/unscheduled-todos"))
                data = new JSONObject().put("items", new JSONArray().put(future()));
            else throw new AssertionError("Unexpected endpoint " + path);
            return new ApiClient.Response(200, new JSONObject().put("data", data));
        }
        private JSONObject future() throws Exception {
            return new JSONObject().put("id", ID).put("version", version).put("text", "Synthetic future todo")
                    .put("period", "2026-W48").put("recurrence", "week").put("due_date", "2026-11-27")
                    .put("note", "Synthetic note").put("completed", false).put("deleted_at", JSONObject.NULL);
        }
    }

    @Test public void bulkDetailsAreMatchedToTheCanonicalRevisionAndScope() throws Exception {
        LocalRepository repository = repository(new Memory());
        assertFalse(FutureTodoSchedule.missingDetails(repository.snapshot()).isEmpty());
        Server changed = new Server();
        changed.movesScope = true;
        assertThrows(IOException.class, () -> FutureTodoSchedule.refreshAll(repository, new ApiClient(changed)));
        assertNull(FutureTodoSchedule.cached(repository.snapshot(), KEY));
        Server mismatch = new Server();
        mismatch.version = 2;
        FutureTodoSchedule.refreshAll(repository, new ApiClient(mismatch));
        assertNull(FutureTodoSchedule.cached(repository.snapshot(), KEY));
        Server server = new Server();
        FutureTodoSchedule.refreshAll(repository, new ApiClient(server));
        assertTrue(FutureTodoSchedule.missingDetails(repository.snapshot()).isEmpty());
        assertEquals("week", FutureTodoSchedule.cached(repository.snapshot(), KEY).getString("recurrence"));
        assertEquals(ApiClient.PREFIX + "/unscheduled-todos", server.calls.get(2));
        assertNull(repository.nextOperation());
    }

    @Test public void onlyTheSelectedReadIsCachedAndInvalidatedByAChangedRevision() throws Exception {
        Memory memory = new Memory();
        LocalRepository repository = repository(memory);
        Server server = new Server();
        JSONObject detail = FutureTodoSchedule.refresh(repository, new ApiClient(server), KEY);
        assertEquals("2026-W48", detail.getString("period"));
        assertEquals("week", detail.getString("recurrence"));
        assertEquals("2026-11-27", detail.getString("due_date"));
        assertEquals("Synthetic note", detail.getString("note"));
        assertEquals(4, server.calls.size());
        assertEquals(ApiClient.PREFIX + "/unscheduled-todos/" + ID, server.calls.get(2));
        assertFalse(repository.publicUploadAllowed(ApiClient.ORIGIN, SCOPE));
        assertNull(repository.nextOperation());
        LocalRepository reopened = new LocalRepository(memory);
        assertEquals("week", FutureTodoSchedule.cached(reopened.snapshot(), KEY).getString("recurrence"));
        apply(reopened, 2);
        assertNull(FutureTodoSchedule.cached(reopened.snapshot(), KEY));
    }

    @Test public void revisedRowOrChangedScopeCannotPopulateTheCache() throws Exception {
        LocalRepository repository = repository(new Memory());
        Server revision = new Server();
        revision.version = 2;
        assertThrows(IOException.class, () -> FutureTodoSchedule.refresh(repository, new ApiClient(revision), KEY));
        Server changed = new Server();
        changed.movesScope = true;
        assertThrows(IOException.class, () -> FutureTodoSchedule.refresh(repository, new ApiClient(changed), KEY));
        assertNull(FutureTodoSchedule.cached(repository.snapshot(), KEY));
        assertNull(repository.nextOperation());
    }
}
