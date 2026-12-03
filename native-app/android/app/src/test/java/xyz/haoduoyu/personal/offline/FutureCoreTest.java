package xyz.haoduoyu.personal.offline;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;
import java.io.IOException;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import static org.junit.Assert.*;

/** Synthetic v2/CAS transitions. Uses no Android runtime, live endpoint or user database. */
public final class FutureCoreTest {
    private static final String SCOPE = "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa";
    private static final String STAMP = "2026-11-04T08:00:00.000Z";
    private static final String DATE = "2031-07-18";
    private static final class Memory implements LocalRepository.Store {
        JSONObject state; boolean fail;
        public JSONObject read() { return JsonUtil.copy(state); }
        public void write(JSONObject value) throws Exception { if (fail) throw new IOException("synthetic disk failure"); state = JsonUtil.copy(value); }
    }
    private static LocalRepository repository(Memory memory) throws Exception {
        LocalRepository result = new LocalRepository(memory); result.discoverPublicTarget(ApiClient.ORIGIN, SCOPE);
        result.consentPublicUpload(ApiClient.ORIGIN, SCOPE); return result;
    }
    private static String create(LocalRepository repository, String text) throws Exception {
        return repository.create("unscheduled_todo", null, null, new JSONObject().put("text", text));
    }
    private static JSONObject entry(LocalRepository repository, String key) throws Exception { return repository.snapshot().getJSONObject("entities").getJSONObject(key); }
    private static void sync(LocalRepository repository, Server server) throws Exception { new SyncEngine(repository, new ApiClient(server)).run(); }
    private static JSONObject hashed(JSONObject row) throws Exception { row.remove("content_hash"); return row.put("content_hash", SyncEngine.hash(row)); }

    private static final class Server implements ApiClient.Transport {
        final SyncEngineTest.Server original = new SyncEngineTest.Server();
        final Map<String, JSONObject> futures = new LinkedHashMap<>();
        int creates, deletes, restores, moves, schedules;
        boolean loseScheduleReply;
        boolean v2 = true, loseReply, beforeCommit, laterTargetChange;
        @Override public ApiClient.Response send(String method, String path, JSONObject body) throws Exception {
            if (path.equals(ApiClient.PREFIX + "/workbench-snapshot/index?version=2")) return v2 ? ok(index()) : error(404, "VERSION_UNAVAILABLE");
            if (path.startsWith(ApiClient.PREFIX + "/workbench-snapshot?date=") && path.endsWith("&version=2"))
                return ok(day(path.substring(path.indexOf("date=") + 5, path.indexOf("&version=2"))));
            String prefix = ApiClient.PREFIX + "/unscheduled-todos";
            if (!path.startsWith(prefix)) return original.send(method, path, body);
            if ("POST".equals(method) && path.equals(prefix)) {
                assertEquals(new HashSet<>(Arrays.asList("id", "text")), new HashSet<>(JsonUtil.keys(body)));
                creates++; String id = body.getString("id");
                if (!futures.containsKey(id)) futures.put(id, future(id, body.getString("text"), 1));
                else if (!futures.get(id).getString("text").equals(body.getString("text"))) return error(409, "ID_CONFLICT");
                loseIfRequested(); return ok(raw(futures.get(id)));
            }
            String[] parts = path.substring(prefix.length() + 1).split("/"); String id = parts[0];
            JSONObject source = futures.get(id); if (source == null) return error(404, "NOT_FOUND");
            String action = parts.length == 1 ? "" : parts[1];
            if ("GET".equals(method) && action.isEmpty()) return ok(raw(source));
            if ("PATCH".equals(method) && "period".equals(action)) {
                assertEquals(new HashSet<>(Arrays.asList("period", "recurrence", "version")), new HashSet<>(JsonUtil.keys(body)));
                if (source.getLong("version") != body.getLong("version")) return error(409, "VERSION_CONFLICT");
                source.put("version", source.getLong("version") + 1).put("period", body.get("period"))
                        .put("recurrence", body.get("recurrence"));
                schedules++;
                if (loseScheduleReply) { loseScheduleReply = false; throw new IOException("lost committed schedule reply"); }
                return ok(raw(source));
            }
            if ("DELETE".equals(method) || "restore".equals(action)) {
                if ("DELETE".equals(method)) deletes++; else restores++;
                if (beforeCommit) { beforeCommit = false; throw new IOException("lost before commit"); }
                if (source.getLong("version") != body.getLong("version")) return error(409, "VERSION_CONFLICT");
                source.put("version", source.getLong("version") + 1).put("updated_at", STAMP)
                        .put("deleted_at", "DELETE".equals(method) ? STAMP : JSONObject.NULL);
                loseIfRequested(); return ok(raw(source));
            }
            if ("move".equals(action) || "complete-today".equals(action)) {
                assertEquals(new HashSet<>(Arrays.asList("date", "version")), new HashSet<>(JsonUtil.keys(body)));
                moves++;
                if (beforeCommit) { beforeCommit = false; throw new IOException("lost transition before commit"); }
                if (source.getLong("version") != body.getLong("version") || !source.isNull("deleted_at")) return error(409, "VERSION_CONFLICT");
                String date = body.getString("date"); boolean complete = "complete-today".equals(action);
                if (complete && !today().equals(date)) return error(400, "VALIDATION_ERROR");
                JSONObject target = new JSONObject().put("entity_id", "todo:" + id).put("source", "todo").put("entity_type", "todo")
                        .put("source_id", id).put("date", date).put("text", source.getString("text"))
                        .put("completed", complete || source.optInt("completed", 0) == 1 ? 1 : 0).put("version", 1)
                        .put("created_at", STAMP).put("updated_at", STAMP).put("deleted_at", JSONObject.NULL);
                original.rows.put("todo:" + id, hashed(target));
                source.put("completed", complete ? 1 : source.getInt("completed")).put("version", source.getInt("version") + 1).put("deleted_at", STAMP);
                if (!source.isNull("recurrence")) {
                    String nextId = java.util.UUID.randomUUID().toString();
                    LocalDate nextDay = "week".equals(source.optString("recurrence"))
                            ? LocalDate.parse(today()).plusWeeks(1) : LocalDate.parse(today()).plusMonths(1);
                    JSONObject next = future(nextId, source.getString("text"), 1)
                            .put("period", FutureTodoTimes.period(source.getString("recurrence"), nextDay))
                            .put("recurrence", source.getString("recurrence"));
                    futures.put(nextId, next);
                }
                if (laterTargetChange) { target.put("version", 2).put("completed", target.getInt("completed") == 1 ? 0 : 1); original.rows.put("todo:" + id, hashed(target)); }
                loseIfRequested(); return ok(new JSONObject().put("source", raw(source)).put("todo", raw(target)));
            }
            throw new AssertionError("Unexpected future route " + method + " " + path);
        }
        private void loseIfRequested() throws IOException { if (loseReply) { loseReply = false; throw new IOException("lost committed response"); } }
        private static JSONObject raw(JSONObject row) throws Exception { return JsonUtil.copy(row).put("id", row.getString("source_id")); }
        private static JSONObject future(String id, String text, int version) throws Exception {
            return new JSONObject().put("entity_id", "unscheduled_todo:" + id).put("source", "unscheduled_todo")
                    .put("entity_type", "unscheduled_todo").put("source_id", id).put("date", JSONObject.NULL)
                    .put("text", text).put("completed", 0).put("version", version).put("created_at", STAMP)
                    .put("updated_at", STAMP).put("deleted_at", JSONObject.NULL);
        }
        private Map<String, JSONObject> rows() throws Exception {
            Map<String, JSONObject> result = new TreeMap<>();
            for (JSONObject row : original.rows.values()) result.put(row.getString("entity_id"), JsonUtil.copy(row));
            for (JSONObject row : futures.values()) {
                JSONObject canonical = JsonUtil.copy(row);
                for (String field : new String[]{"period", "recurrence", "due_date", "note"}) canonical.remove(field);
                if (!canonical.isNull("deleted_at")) { canonical.remove("text"); canonical.remove("completed"); }
                result.put(canonical.getString("entity_id"), hashed(canonical));
            }
            return result;
        }
        private JSONObject envelope() throws Exception {
            JSONArray descriptors = new JSONArray(), globals = new JSONArray();
            for (JSONObject row : rows().values()) {
                JSONObject descriptor = new JSONObject();
                for (String key : new String[]{"entity_id", "entity_type", "date", "updated_at", "deleted_at", "content_hash"}) descriptor.put(key, row.get(key));
                descriptors.put(descriptor); if (descriptor.isNull("date")) globals.put(descriptor);
            }
            String manifest = SyncEngine.hash(new JSONObject().put("snapshot_format", SyncEngine.FORMAT_V2).put("scope_id", SCOPE).put("entities", descriptors));
            return new JSONObject().put("snapshot_format", SyncEngine.FORMAT_V2).put("scope_id", SCOPE).put("projection", "current")
                    .put("complete", true).put("timezone", "Asia/Shanghai").put("entities", descriptors).put("manifest_hash", manifest)
                    .put("global_content_hash", SyncEngine.hash(new JSONObject().put("scope_id", SCOPE).put("entities", globals)));
        }
        private JSONObject index() throws Exception {
            JSONObject result = envelope(); Map<String, JSONArray> days = new TreeMap<>();
            JSONArray descriptors = result.getJSONArray("entities");
            for (int i = 0; i < descriptors.length(); i++) {
                JSONObject d = descriptors.getJSONObject(i); if (d.isNull("date")) continue;
                String date = d.getString("date"); if (!days.containsKey(date)) days.put(date, new JSONArray()); days.get(date).put(d);
            }
            JSONArray dates = new JSONArray();
            for (Map.Entry<String, JSONArray> day : days.entrySet()) dates.put(new JSONObject().put("date", day.getKey())
                    .put("content_hash", SyncEngine.hash(new JSONObject().put("scope_id", SCOPE).put("entities", day.getValue()))));
            return result.put("dates", dates).put("index_hash", result.getString("manifest_hash"));
        }
        private JSONObject day(String date) throws Exception {
            JSONObject result = envelope(), data = new JSONObject(); JSONArray selected = new JSONArray();
            for (String collection : SyncEngine.COLLECTIONS_V2) data.put(collection, new JSONArray());
            for (JSONObject row : rows().values()) if (row.isNull("date") || date.equals(row.optString("date"))) {
                String collection = "unscheduled_todo".equals(row.getString("source")) ? "unscheduled_todos" : "todos";
                data.getJSONArray(collection).put(row);
            }
            JSONArray descriptors = result.getJSONArray("entities");
            for (int i = 0; i < descriptors.length(); i++) { JSONObject d = descriptors.getJSONObject(i); if (date.equals(d.optString("date"))) selected.put(d); }
            return result.put("date", date).put("data", data)
                    .put("date_content_hash", SyncEngine.hash(new JSONObject().put("scope_id", SCOPE).put("entities", selected)))
                    .put("content_hash", SyncEngine.hash(new JSONObject().put("snapshot_format", SyncEngine.FORMAT_V2).put("scope_id", SCOPE)
                            .put("date", date).put("timezone", "Asia/Shanghai").put("data", data)));
        }
        private static ApiClient.Response ok(JSONObject value) throws Exception { return new ApiClient.Response(200, new JSONObject().put("data", value)); }
        private static ApiClient.Response error(int status, String code) throws Exception { return new ApiClient.Response(status, new JSONObject().put("error", new JSONObject().put("code", code))); }
    }
    private static String today() { return LocalDate.now(ZoneId.of("Asia/Shanghai")).toString(); }

    @Test public void futureCreateTrimsLikeJsAndRecoversUnknownCommitWithoutDuplicate() throws Exception {
        Memory memory = new Memory(); LocalRepository repository = repository(memory); Server server = new Server();
        String key = create(repository, "\u00a0\ufeff未来原文🐟\u3000"); server.loseReply = true; sync(repository, server);
        assertEquals("frozen", repository.nextOperation().getString("status")); JSONObject original = repository.nextOperation().getJSONObject("wire");
        repository = new LocalRepository(memory); sync(repository, server);
        assertNull(repository.nextOperation()); assertEquals(1, server.creates);
        assertEquals("未来原文🐟", entry(repository, key).getJSONObject("local").getString("text"));
        assertTrue(original.getJSONObject("body").has("id")); assertFalse(original.getJSONObject("body").has("save_id"));
    }

    @Test public void existingFutureSchedulesOnceAfterLostReplyAndMoveKeepsExactlyOneSuccessor() throws Exception {
        Memory memory = new Memory();
        LocalRepository repo = repository(memory);
        Server server = new Server();
        String key = create(repo, "Synthetic monthly task");
        sync(repo, server);
        LocalDate day = LocalDate.parse(today());
        JSONObject row = repo.confirmed(key);
        JSONObject original = server.futures.get(row.getString("source_id"));
        original.put("due_date", day.plusDays(3).toString()).put("note", "synthetic note");
        repo.mutateTodoFeatures(features -> FutureTodoSchedule.save(features, key,
                FutureTodoSchedule.verifiedDetail(row, Server.raw(original)).put("scope", SCOPE)));
        assertThrows(IllegalStateException.class,
                () -> repo.setFutureRecurrence(key, 0, row.getString("text"), SCOPE, "month", day));
        repo.setFutureRecurrence(key, 1, row.getString("text"), SCOPE, "month", day);
        server.loseScheduleReply = true;
        sync(repo, server);
        assertEquals("frozen", repo.nextOperation().getString("status"));
        LocalRepository reopened = new LocalRepository(memory);
        sync(reopened, server);
        assertNull(reopened.nextOperation());
        assertEquals(1, server.schedules);
        JSONObject details = FutureTodoSchedule.cached(reopened.snapshot(), key);
        assertEquals("month", details.getString("recurrence"));
        assertEquals(day.plusDays(3).toString(), details.getString("due_date"));
        assertEquals("synthetic note", details.getString("note"));
        String dated = reopened.moveFutureTodo(key, day.toString());
        server.loseReply = true;
        sync(reopened, server);
        sync(reopened, server);
        assertEquals(1, server.moves);
        assertNull(reopened.nextOperation());
        assertEquals(2, server.futures.size());
        assertEquals(day.toString(), reopened.confirmed(dated).getString("date"));
        for (JSONObject future : server.futures.values()) if (future.isNull("deleted_at")) {
            assertEquals(FutureTodoTimes.period("month", day.plusMonths(1)), future.getString("period"));
            assertNotNull(reopened.confirmed(future.getString("entity_id")));
        }
    }

    @Test public void localTransitionAndDraftAreAtomicAndCreateMayBeQueuedBeforeMove() throws Exception {
        Memory memory = new Memory(); LocalRepository repository = repository(memory); String source = create(repository, "offline chain");
        JSONObject before = repository.snapshot(); memory.fail = true;
        assertThrows(IOException.class, () -> repository.moveFutureTodo(source, DATE));
        assertTrue(JsonUtil.equal(before, repository.snapshot())); memory.fail = false;
        String target = repository.moveFutureTodo(source, DATE);
        assertEquals(2, repository.snapshot().getJSONArray("operations").length());
        assertTrue(entry(repository, source).has("pending_transition")); assertEquals(source, entry(repository, target).getString("transition_source"));
        Server server = new Server(); sync(repository, server);
        assertNull(repository.nextOperation()); assertEquals(1, server.creates); assertEquals(1, server.moves);
        assertTrue(entry(repository, source).has("transition_completed")); assertFalse(entry(repository, target).has("transition_source"));
        assertThrows(IllegalStateException.class, () -> repository.restore(source));
    }

    @Test public void moveUnknownCommitRecoversBothRowsAndPreservesLaterTargetDelete() throws Exception {
        LocalRepository repository = repository(new Memory()); Server server = new Server(); String source = create(repository, "retain body"); sync(repository, server);
        String target = repository.moveFutureTodo(source, DATE); server.loseReply = true; sync(repository, server);
        JSONObject original = repository.nextOperation().getJSONObject("wire"); repository.remove(target);
        assertEquals("delete", repository.snapshot().getJSONArray("operations").getJSONObject(1).getString("action"));
        sync(repository, server);
        assertNull(repository.nextOperation()); assertEquals(1, server.moves);
        assertFalse(entry(repository, source).getJSONObject("local").isNull("deleted_at"));
        assertFalse(entry(repository, target).getJSONObject("local").isNull("deleted_at"));
        assertEquals(DATE, original.getJSONObject("body").getString("date"));
    }

    @Test public void transitionBeforeCommitReplaysOriginalRequestAndTodayCompletesDatedTarget() throws Exception {
        LocalRepository repository = repository(new Memory()); Server server = new Server(); String source = create(repository, "today"); sync(repository, server);
        String target = repository.completeFutureTodoToday(source); server.beforeCommit = true; sync(repository, server);
        JSONObject wire = repository.nextOperation().getJSONObject("wire"); sync(repository, server);
        assertNull(repository.nextOperation()); assertEquals(2, server.moves);
        assertEquals(today(), entry(repository, target).getJSONObject("local").getString("date"));
        assertEquals(1, entry(repository, target).getJSONObject("local").getInt("completed"));
        assertEquals(wire.getJSONObject("body").getString("date"), today());
    }

    @Test public void laterWebTargetVersionPreservesBothCopiesAndAllTargetOperationsOnResolution() throws Exception {
        LocalRepository repository = repository(new Memory()); Server server = new Server(); String source = create(repository, "two copies"); sync(repository, server);
        String target = repository.moveFutureTodo(source, DATE); repository.setComplete(target, true);
        server.loseReply = true; server.laterTargetChange = true; sync(repository, server); sync(repository, server);
        JSONObject pending = repository.snapshot().getJSONArray("operations").getJSONObject(0);
        assertEquals("conflict", pending.getString("status")); String op = pending.getString("op_id");
        JSONObject conflict = repository.snapshot().getJSONArray("conflicts").getJSONObject(0);
        assertEquals("two copies", conflict.getJSONObject("transition_target_local").getString("text"));
        assertEquals(1, conflict.getJSONArray("transition_target_operations").length());
        repository.resolveUsingServer(op);
        assertNull(repository.nextOperation()); assertFalse(entry(repository, source).has("pending_transition"));
        assertTrue(entry(repository, source).has("transition_completed"));
        assertThrows(IllegalStateException.class, () -> repository.restore(source));
        assertEquals(2, entry(repository, target).getJSONObject("local").getInt("version"));
        assertEquals(1, repository.snapshot().getJSONArray("conflicts").getJSONObject(0).getJSONArray("transition_target_operations").length());
    }

    @Test public void crossMidnightCompleteIntentIsNotSilentlyRetargeted() throws Exception {
        Memory memory = new Memory(); LocalRepository repository = repository(memory); Server server = new Server(); String source = create(repository, "yesterday intent"); sync(repository, server);
        String target = repository.completeFutureTodoToday(source);
        String yesterday = LocalDate.now(ZoneId.of("Asia/Shanghai")).minusDays(1).toString();
        memory.state.getJSONArray("operations").getJSONObject(0).getJSONObject("payload").put("target_date", yesterday);
        memory.state.getJSONObject("entities").getJSONObject(source).getJSONObject("pending_transition").put("date", yesterday);
        memory.state.getJSONObject("entities").getJSONObject(target).getJSONObject("local").put("date", yesterday);
        repository = new LocalRepository(memory); sync(repository, server);
        JSONObject pending = repository.snapshot().getJSONArray("operations").getJSONObject(0);
        assertEquals("conflict", pending.getString("status")); assertEquals(0, server.moves);
        assertEquals(yesterday, pending.getJSONObject("wire").getJSONObject("body").getString("date"));
        assertTrue(repository.snapshot().getJSONArray("conflicts").getJSONObject(0).getString("reason").startsWith("FUTURE_COMPLETE_TODAY_ONLY"));
    }

    @Test public void deleteAndRestoreUnknownRepliesNeverBlankOrDuplicateTheOriginal() throws Exception {
        LocalRepository repository = repository(new Memory()); Server server = new Server(); String key = create(repository, "preserve original"); sync(repository, server);
        repository.remove(key); server.loseReply = true; sync(repository, server); sync(repository, server);
        assertEquals(1, server.deletes); assertNull(repository.nextOperation());
        repository.restore(key); server.loseReply = true; sync(repository, server); sync(repository, server);
        assertEquals(1, server.restores); assertNull(repository.nextOperation());
        assertEquals("preserve original", entry(repository, key).getJSONObject("local").getString("text"));
    }

    @Test public void v1FallbackDoesNotDeleteFutureBaselineOrDispatchItsPendingWrites() throws Exception {
        LocalRepository repository = repository(new Memory()); Server server = new Server(); String key = create(repository, "keep across fallback"); sync(repository, server);
        JSONObject baseline = entry(repository, key).getJSONObject("server"); server.v2 = false; sync(repository, server);
        assertTrue(JsonUtil.equal(baseline, entry(repository, key).getJSONObject("server")));
        assertTrue(entry(repository, key).getJSONObject("local").isNull("deleted_at"));
        repository.remove(key); sync(repository, server);
        assertEquals("queued", repository.nextOperation().getString("status")); assertEquals(0, server.deletes);
        assertEquals("future_sync_unavailable", repository.snapshot().getJSONObject("status").getString("code"));
    }

    @Test public void futureDataNeverUploadsBeforeTheExistingScopeConsent() throws Exception {
        LocalRepository repository = new LocalRepository(new Memory()); Server server = new Server(); create(repository, "not public yet");
        sync(repository, server); assertEquals(0, server.creates); assertNotNull(repository.nextOperation());
        repository.consentPublicUpload(ApiClient.ORIGIN, SCOPE); sync(repository, server);
        assertEquals(1, server.creates); assertNull(repository.nextOperation());
    }

    @Test public void firstPullOfAWebsiteMoveMarksItsSourceAndCannotRestoreADuplicateFuture() throws Exception {
        Server server = new Server(); LocalRepository author = repository(new Memory());
        String source = create(author, "website conversion original"); sync(author, server);
        String id = source.substring(source.indexOf(':') + 1);
        // A different client performs the real atomic operation; this installation has no local marker.
        server.send("POST", ApiClient.PREFIX + "/unscheduled-todos/" + id + "/move",
                new JSONObject().put("date", DATE).put("version", 1));
        Memory freshMemory = new Memory(); LocalRepository fresh = repository(freshMemory); sync(fresh, server);
        JSONObject retained = entry(fresh, source);
        assertTrue(retained.has("transition_completed")); assertFalse(retained.has("pending_transition"));
        assertEquals("todo:" + id, retained.getJSONObject("transition_completed").getString("target_key"));
        assertEquals("remote_transition", retained.getJSONObject("transition_completed").getString("action"));
        assertEquals("website conversion original", entry(fresh, "todo:" + id).getJSONObject("local").getString("text"));
        JSONObject before = fresh.snapshot();
        IllegalStateException failure = assertThrows(IllegalStateException.class, () -> fresh.restore(source));
        assertTrue(failure.getMessage().contains("日期待办")); assertTrue(JsonUtil.equal(before, fresh.snapshot()));
        LocalRepository reopened = new LocalRepository(freshMemory);
        assertThrows(IllegalStateException.class, () -> reopened.restore(source));
        assertNull(reopened.nextOperation()); assertEquals(1, server.moves);
    }

    @Test public void queuedMoveAgainstAWebsiteMoveRetainsRemoteTargetAndResolvesDependentConflictsTogether() throws Exception {
        Server server = new Server(); LocalRepository repository = repository(new Memory());
        String source = create(repository, "concurrent website move"); sync(repository, server);
        String target = repository.moveFutureTodo(source, DATE); repository.setComplete(target, true);
        String id = source.substring(source.indexOf(':') + 1), remoteDate = "2031-07-19";
        server.send("POST", ApiClient.PREFIX + "/unscheduled-todos/" + id + "/move", new JSONObject().put("date", remoteDate).put("version", 1));
        sync(repository, server);
        JSONObject operation = repository.snapshot().getJSONArray("operations").getJSONObject(0);
        assertEquals("conflict", operation.getString("status")); assertTrue(operation.isNull("wire"));
        JSONObject sourceConflict = null;
        JSONArray conflicts = repository.snapshot().getJSONArray("conflicts");
        for (int i = 0; i < conflicts.length(); i++) if (source.equals(conflicts.getJSONObject(i).getString("entity_id"))) sourceConflict = conflicts.getJSONObject(i);
        assertNotNull(sourceConflict); assertEquals(remoteDate, sourceConflict.getJSONObject("transition_remote_target").getString("date"));
        assertEquals(DATE, sourceConflict.getJSONObject("transition_target_local").getString("date"));
        repository.resolveUsingServer(operation.getString("op_id"));
        assertEquals(0, repository.snapshot().getJSONArray("operations").length());
        assertEquals(remoteDate, entry(repository, target).getJSONObject("local").getString("date"));
        assertTrue(entry(repository, target).getJSONObject("local").isNull("deleted_at"));
        for (int i = 0; i < repository.snapshot().getJSONArray("conflicts").length(); i++)
            assertTrue("Dependent target conflicts cannot become orphaned blockers", repository.snapshot().getJSONArray("conflicts").getJSONObject(i).getBoolean("resolved"));
        assertEquals(1, sourceConflict.getJSONArray("transition_target_operations").length());
        assertThrows(IllegalStateException.class, () -> repository.restore(source));
    }

    @Test public void rejectedMoveArchiveDoesNotBlockOrdinaryFutureRestoreOrAnExplicitNewMove() throws Exception {
        Server server = new Server(); LocalRepository repository = repository(new Memory());
        String source = create(repository, "retry safely"); sync(repository, server);
        String target = repository.moveFutureTodo(source, DATE), id = source.substring(source.indexOf(':') + 1);
        // A supported future completion update changes the source version, without creating a dated target.
        server.futures.get(id).put("version", 2).put("completed", 1);
        sync(repository, server);
        String operation = repository.snapshot().getJSONArray("operations").getJSONObject(0).getString("op_id");
        repository.resolveUsingServer(operation);
        assertEquals(source, entry(repository, target).getString("transition_archive_source"));
        assertThrows(IllegalStateException.class, () -> repository.restore(target));
        repository.remove(source); sync(repository, server);
        assertFalse(entry(repository, source).has("transition_completed"));
        repository.restore(source); sync(repository, server);
        assertTrue(entry(repository, source).getJSONObject("local").isNull("deleted_at"));
        String newDate = "2031-07-20"; assertEquals(target, repository.moveFutureTodo(source, newDate)); sync(repository, server);
        assertNull(repository.nextOperation()); assertEquals(newDate, entry(repository, target).getJSONObject("local").getString("date"));
        assertFalse(entry(repository, target).has("transition_archive_source"));
        assertEquals(DATE, repository.snapshot().getJSONArray("conflicts").getJSONObject(0).getJSONObject("transition_target_local").getString("date"));
    }
}
