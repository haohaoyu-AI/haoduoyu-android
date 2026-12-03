package xyz.haoduoyu.personal.offline;

import static org.junit.Assert.*;

import java.io.IOException;
import java.time.LocalDate;
import java.time.ZoneId;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;

public final class FutureTodoTimesTest {
    private static final String GROUP_TEXT = "练习口语";
    private static final String WEEK_KEY = "week|" + GROUP_TEXT;
    private static final String SCOPE = "c".repeat(64);

    @Test public void parsesCountedTitlesAndUsesBeijingIsoPeriodBoundaries() {
        FutureTodoTimes.Counted counted = FutureTodoTimes.read("每周两次总结数据");
        assertEquals("每周总结数据", counted.text);
        assertEquals("week", counted.repeat);
        assertEquals(2, counted.times);
        assertEquals("总结数据", FutureTodoTimes.read("一周 3 回总结数据").text);
        assertEquals("month", FutureTodoTimes.read("每月七遍练习").repeat);
        assertNull(FutureTodoTimes.read("看两次电影"));
        assertEquals("2026-W53", FutureTodoTimes.period("week", LocalDate.parse("2027-01-01")));
        assertEquals("2027-W01", FutureTodoTimes.period("week", LocalDate.parse("2027-01-04")));
        assertFalse(FutureTodoTimes.validPeriod("2027-W53"));
    }

    @Test public void groupsByPeriodKindAndTrimmedTextKeepsOldExtrasAndChecksNudges() throws Exception {
        LocalDate friday = LocalDate.parse("2026-11-27");
        LocalRepository repo = repository(new Memory(), friday,
                new Fixture(1, "week", friday.minusWeeks(1), false),
                new Fixture(2, "week", friday, false),
                new Fixture(3, "week", friday.plusWeeks(1), false),
                new Fixture(4, "", friday.minusWeeks(1), true),
                new Fixture(5, "", friday, true),
                new Fixture(6, "month", friday, false));
        FutureTodoTimes.Group group = group(repo, friday);
        assertEquals(id(1), group.lead().getString("source_id"));
        assertEquals(3, group.copies.size());
        assertEquals(2, group.extras.size());
        assertEquals(1, group.extra);
        assertEquals("本周 1/3", group.label());
        assertFalse(group.nudge(friday));
        assertTrue(group.nudge(friday.plusDays(1)));
        assertTrue(FutureTodoTimes.groups(repo.snapshot(), friday).get("month|" + GROUP_TEXT).nudge(friday.plusDays(1)));
    }

    @Test public void countUsesOldestUuidAndStaleTapCannotScheduleAnotherCopy() throws Exception {
        LocalDate day = LocalDate.now(ZoneId.of("Asia/Shanghai"));
        LocalRepository repo = repository(new Memory(), day,
                new Fixture(1, "week", day, false),
                new Fixture(2, "week", day.minusWeeks(1), false));
        FutureTodoTimes.Group group = group(repo, day);
        repo.countFutureTodo(WEEK_KEY, group.signature(), day);
        assertThrows(IllegalStateException.class, () -> repo.countFutureTodo(WEEK_KEY, group.signature(), day));
        assertEquals(1, repo.snapshot().getJSONArray("operations").length());
        assertEquals("complete_today", repo.nextOperation().getString("action"));
        assertEquals(id(2), repo.nextOperation().getJSONObject("payload").getString("source_id"));
        JSONObject rows = repo.snapshot().getJSONObject("entities");
        assertTrue(rows.getJSONObject("todo:" + id(2)).getJSONObject("local").getBoolean("completed"));
        assertTrue(rows.getJSONObject("unscheduled_todo:" + id(1)).getJSONObject("local").isNull("deleted_at"));
    }

    @Test public void commitsExtraAndItsTodayTaskOnceWithIndependentIdentityAcrossReopen() throws Exception {
        LocalDate day = LocalDate.now(ZoneId.of("Asia/Shanghai"));
        Memory store = new Memory();
        LocalRepository repo = repository(store, day,
                new Fixture(1, "week", day.plusWeeks(1), false),
                new Fixture(2, "week", day.plusWeeks(1), false),
                new Fixture(3, "", day.minusWeeks(1), true));
        String oldSignature = group(repo, day).signature();
        store.failNext = true;
        assertThrows(IOException.class, () -> repo.countFutureTodo(WEEK_KEY, oldSignature, day));
        assertEquals(3, repo.snapshot().getJSONObject("entities").length());
        assertNull(repo.nextOperation());
        repo.countFutureTodo(WEEK_KEY, oldSignature, day);
        LocalRepository reopened = new LocalRepository(store);
        assertEquals("本周 3/2，多做了 1 次", group(reopened, day).label());
        assertThrows(IllegalStateException.class, () -> reopened.countFutureTodo(WEEK_KEY, oldSignature, day));
        JSONArray queued = reopened.snapshot().getJSONArray("operations");
        assertEquals(5, queued.length());
        assertEquals("schedule", queued.getJSONObject(1).getString("action"));
        assertEquals("complete", queued.getJSONObject(2).getString("action"));
        assertEquals("complete", queued.getJSONObject(4).getString("action"));
        String extra = queued.getJSONObject(2).getJSONObject("payload").getString("source_id");
        String dated = queued.getJSONObject(4).getJSONObject("payload").getString("source_id");
        assertNotEquals(extra, dated);
        assertEquals(day.toString(), queued.getJSONObject(4).getJSONObject("payload").getString("date"));
        assertEquals(2, group(reopened, day).copies.size());
    }

    @Test public void reducingTargetDropsNewestOpenCopyBeforeDoneCopiesAndCanRestoreItsIntent() throws Exception {
        LocalDate day = LocalDate.now(ZoneId.of("Asia/Shanghai"));
        LocalRepository repo = repository(new Memory(), day,
                new Fixture(1, "week", day.minusWeeks(1), false),
                new Fixture(2, "week", day.plusWeeks(1), false));
        repo.createCountedFutureTodos(GROUP_TEXT, "week", 1, "composer:unscheduled_todo");
        FutureTodoTimes.Group original = group(repo, day);
        String dropped = original.open.get(1).getString("entity_id");
        repo.resizeFutureTodo(WEEK_KEY, original.signature(), day, 2);
        FutureTodoTimes.Group resized = group(repo, day);
        assertEquals(2, resized.copies.size());
        assertEquals(id(2), resized.done.get(0).getString("source_id"));
        assertNull(repo.nextOperation());
        repo.restore(dropped);
        assertEquals(3, group(repo, day).copies.size());
        assertEquals("schedule", repo.snapshot().getJSONArray("operations").getJSONObject(1).getString("action"));
    }

    @Test public void conflictResolutionKeepsTheScheduleOnlyOnTheSelectedCopy() throws Exception {
        LocalDate day = LocalDate.now(ZoneId.of("Asia/Shanghai"));
        for (boolean useCopy : new boolean[]{false, true}) {
            LocalRepository repo = repository(new Memory(), day, new Fixture(1, "", day, false));
            String key = "unscheduled_todo:" + id(1);
            repo.setFutureRecurrence(key, 2, GROUP_TEXT, SCOPE, "week", day);
            JSONObject remote = repo.confirmed(key).put("version", 3);
            String operation = repo.nextOperation().getString("op_id");
            repo.markConflict(operation, remote, "synthetic newer version");
            assertTrue(group(repo, day).pending);
            if (useCopy) {
                String copy = repo.resolveWithCopy(operation);
                assertEquals("week", FutureTodoSchedule.effective(repo.snapshot(), copy).getString("recurrence"));
            } else {
                repo.resolveUsingServer(operation);
                assertNull(repo.nextOperation());
            }
            assertNull(FutureTodoSchedule.effective(repo.snapshot(), key));
            assertEquals("week", repo.snapshot().getJSONArray("conflicts").getJSONObject(0)
                    .getJSONObject("local_schedule").getString("recurrence"));
        }
    }

    private static FutureTodoTimes.Group group(LocalRepository repository, LocalDate day) {
        return FutureTodoTimes.groups(repository.snapshot(), day).get(WEEK_KEY);
    }

    private static final class Memory implements LocalRepository.Store {
        JSONObject value;
        boolean failNext;
        public JSONObject read() { return value == null ? null : JsonUtil.copy(value); }
        public void write(JSONObject state) throws IOException {
            if (failNext) {
                failNext = false;
                throw new IOException("synthetic storage error");
            }
            value = JsonUtil.copy(state);
        }
    }

    private static final class Fixture {
        final int serial;
        final String repeat;
        final LocalDate day;
        final boolean completed;
        Fixture(int serial, String repeat, LocalDate day, boolean completed) {
            this.serial = serial;
            this.repeat = repeat;
            this.day = day;
            this.completed = completed;
        }
    }

    private static LocalRepository repository(Memory memory, LocalDate day, Fixture... fixtures) throws Exception {
        LocalRepository repo = new LocalRepository(memory);
        JSONObject workspace = repo.discoverPublicTarget(ApiClient.ORIGIN, SCOPE);
        JSONArray rows = new JSONArray();
        JSONObject details = new JSONObject();
        for (Fixture fixture : fixtures) {
            String id = id(fixture.serial), key = "unscheduled_todo:" + id;
            rows.put(new JSONObject().put("entity_id", key).put("source_id", id).put("source", "unscheduled_todo")
                    .put("entity_type", "unscheduled_todo").put("text", fixture.serial == 2 ? " " + GROUP_TEXT + " " : GROUP_TEXT)
                    .put("date", JSONObject.NULL).put("completed", fixture.completed ? 1 : 0).put("version", 2)
                    .put("created_at", day + "T00:00:00Z").put("deleted_at", JSONObject.NULL));
            details.put(key, new JSONObject().put("version", 2).put("scope", SCOPE)
                    .put("recurrence", fixture.repeat)
                    .put("period", FutureTodoTimes.period(fixture.repeat.isEmpty() ? "week" : fixture.repeat, fixture.day)));
        }
        repo.applyRemote(workspace.getString("account_id"), SCOPE, rows,
                new JSONObject().put("complete", true).put("scope_id", SCOPE).put("snapshot_format", SyncEngine.FORMAT_V2));
        repo.mutateTodoFeatures(features -> features.put("future_schedule_details", details));
        return repo;
    }

    private static String id(int serial) {
        return "20000000-0000-4000-8000-00000000000" + serial;
    }
}
