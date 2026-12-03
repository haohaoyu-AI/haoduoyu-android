package xyz.haoduoyu.personal.offline;

import static org.junit.Assert.*;

import java.time.LocalDate;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;

/** 未来待办 wording and the 大概什么时候 write, checked against the website's shared/todo-period.mjs. */
public final class FutureTodoPeriodTest {
    private static final LocalDate WEDNESDAY = LocalDate.of(2026, 12, 2); // ISO 2026-W49
    private static final String SCOPE = "c".repeat(64);
    private static final String ID = "30000000-0000-4000-8000-000000000049";
    private static final String KEY = "unscheduled_todo:" + ID;

    private static final class Memory implements LocalRepository.Store {
        JSONObject value;
        public JSONObject read() { return value == null ? null : JsonUtil.copy(value); }
        public void write(JSONObject state) { value = JsonUtil.copy(state); }
    }

    private static JSONObject detail(String period, String repeat, String due) throws Exception {
        return new JSONObject().put("period", period).put("recurrence", repeat).put("due_date", due);
    }

    @Test public void rowBadgesUseWebsiteWordsAndNeverStoredCodes() throws Exception {
        assertEquals("", FutureTodoSchedule.badges(null, WEDNESDAY));
        assertEquals("", FutureTodoSchedule.badges(detail("2026-W50", "", ""), WEDNESDAY));
        assertEquals("", FutureTodoSchedule.badges(detail("2026-12", "", ""), WEDNESDAY));
        assertEquals("", FutureTodoSchedule.badges(detail("", "", ""), WEDNESDAY));
        assertEquals("每周重复", FutureTodoSchedule.badges(detail("2026-W49", "week", ""), WEDNESDAY));
        assertEquals("每月重复", FutureTodoSchedule.badges(detail("2026-11", "month", ""), WEDNESDAY));
        assertEquals("12/5 截止 · 还剩 3 天", FutureTodoSchedule.badges(detail("", "", "2026-12-05"), WEDNESDAY));
        assertEquals("今天截止", FutureTodoSchedule.badges(detail("", "", "2026-12-02"), WEDNESDAY));
        assertEquals("12/1 截止 · 已过期 1 天", FutureTodoSchedule.badges(detail("", "", "2026-12-01"), WEDNESDAY));
        assertEquals("上周没做完", FutureTodoSchedule.badges(detail("2026-W48", "", ""), WEDNESDAY));
        assertEquals("上个月没做完", FutureTodoSchedule.badges(detail("2026-11", "", ""), WEDNESDAY));
        assertEquals("每周重复", FutureTodoSchedule.badges(detail("2026-W48", "week", ""), WEDNESDAY));
        assertEquals("12/9 截止 · 还剩 7 天", FutureTodoSchedule.badges(detail("2026-W48", "", "2026-12-09"), WEDNESDAY));
        assertEquals("每周重复 · 12/4 截止 · 还剩 2 天", FutureTodoSchedule.badges(detail("2026-W49", "week", "2026-12-04"), WEDNESDAY));
        assertEquals("1/2 截止 · 还剩 2 天", FutureTodoSchedule.dueLabel("2027-01-02", LocalDate.of(2026, 12, 31)));
        for (String period : new String[]{"2026-W48", "2026-W49", "2026-W50", "2026-11", "2026-12", "2027-01"})
            for (String repeat : new String[]{"", "week", "month"}) {
                String shown = FutureTodoSchedule.badges(detail(period, repeat, ""), WEDNESDAY);
                assertFalse(shown, shown.contains("-W") || shown.contains("2026") || shown.contains("2027"));
            }
    }

    @Test public void periodChoicesMatchTheWebsiteAndRespectRepeats() throws Exception {
        assertChoices(FutureTodoSchedule.periodChoices("", WEDNESDAY),
                "本周", "2026-W49", "下周", "2026-W50", "本月", "2026-12", "下个月", "2027-01", "不定", "");
        assertChoices(FutureTodoSchedule.periodChoices("week", WEDNESDAY), "本周", "2026-W49", "下周", "2026-W50");
        assertChoices(FutureTodoSchedule.periodChoices("month", WEDNESDAY), "本月", "2026-12", "下个月", "2027-01");
        // 2026 has 53 ISO weeks; its last Monday still belongs to 2026 and the next week opens 2027.
        assertChoices(FutureTodoSchedule.periodChoices("", LocalDate.of(2026, 12, 28)),
                "本周", "2026-W53", "下周", "2027-W01", "本月", "2026-12", "下个月", "2027-01", "不定", "");
    }

    private static void assertChoices(String[][] actual, String... expected) {
        assertEquals(expected.length / 2, actual.length);
        for (int i = 0; i < actual.length; i++) {
            assertEquals(expected[i * 2], actual[i][0]);
            assertEquals(expected[i * 2 + 1], actual[i][1]);
        }
    }

    @Test public void scheduleDetailSaysTheRealDays() throws Exception {
        assertEquals("大概时间：下周（12/7–12/13）\n重复：不重复\n截止日：未设",
                FutureTodoSchedule.describe(detail("2026-W50", "", ""), WEDNESDAY));
        assertEquals("大概时间：下个月（2027 年 1 月）\n重复：每月\n截止日：1/15 截止 · 还剩 44 天",
                FutureTodoSchedule.describe(detail("2027-01", "month", "2027-01-15"), WEDNESDAY));
        assertEquals("大概时间：11/23–11/29 · 上周没做完\n重复：不重复\n截止日：未设",
                FutureTodoSchedule.describe(detail("2026-W48", "", ""), WEDNESDAY));
        assertEquals("大概时间：不定\n重复：不重复\n截止日：今天截止",
                FutureTodoSchedule.describe(detail("", "", "2026-12-02"), WEDNESDAY));
    }

    private static LocalRepository synced(Memory memory, String period, String repeat, String due) throws Exception {
        LocalRepository repository = new LocalRepository(memory);
        repository.discoverPublicTarget(ApiClient.ORIGIN, SCOPE);
        JSONObject row = new JSONObject().put("entity_id", KEY).put("source_id", ID).put("version", 1)
                .put("source", "unscheduled_todo").put("entity_type", "unscheduled_todo")
                .put("text", "Synthetic rough-time todo").put("date", JSONObject.NULL)
                .put("completed", 0).put("deleted_at", JSONObject.NULL);
        repository.applyRemote(LocalRepository.publicAccountId(ApiClient.ORIGIN, SCOPE), SCOPE, new JSONArray().put(row),
                new JSONObject().put("scope_id", SCOPE).put("snapshot_format", SyncEngine.FORMAT_V2).put("complete", true));
        JSONObject cached = detail(period, repeat, due).put("version", 1).put("scope", SCOPE).put("note", "");
        repository.mutateTodoFeatures(features -> FutureTodoSchedule.save(features, KEY, cached));
        assertNotNull(FutureTodoSchedule.cached(repository.snapshot(), KEY));
        return repository;
    }

    @Test public void roughTimeIsOneVersionedScheduleWriteThatKeepsRepeatAndDeadline() throws Exception {
        Memory memory = new Memory();
        LocalRepository repository = synced(memory, "", "", "2026-12-20");
        repository.setFuturePeriod(KEY, 1, SCOPE, "2026-W50");
        LocalRepository restarted = new LocalRepository(memory);
        JSONObject operation = restarted.nextOperation();
        assertEquals("schedule", operation.getString("action"));
        JSONObject payload = operation.getJSONObject("payload");
        assertEquals("2026-W50", payload.getString("period"));
        assertEquals("", payload.getString("recurrence"));
        assertEquals("2026-12-20", payload.getString("due_date"));
        JSONObject shown = FutureTodoSchedule.forDisplay(restarted.snapshot(), KEY);
        assertEquals("2026-W50", shown.getString("period"));
        assertEquals("2026-12-20", shown.getString("due_date"));
        assertEquals(1, restarted.snapshot().getJSONArray("operations").length());
        // Like a deadline, a second change waits until the first is confirmed by the website.
        assertThrows(IllegalStateException.class, () -> restarted.setFuturePeriod(KEY, 1, SCOPE, "2026-12"));
    }

    @Test public void roughTimeRefusesStaleInvalidAndRepeatMismatchesWithoutQueueing() throws Exception {
        LocalRepository repository = synced(new Memory(), "2026-W49", "week", "");
        assertThrows(IllegalArgumentException.class, () -> repository.setFuturePeriod(KEY, 1, SCOPE, "2026-W99"));
        assertThrows(IllegalArgumentException.class, () -> repository.setFuturePeriod(KEY, 1, SCOPE, "2026-12"));
        assertThrows(IllegalArgumentException.class, () -> repository.setFuturePeriod(KEY, 1, SCOPE, ""));
        assertThrows(IllegalStateException.class, () -> repository.setFuturePeriod(KEY, 2, SCOPE, "2026-W50"));
        assertThrows(IllegalStateException.class, () -> repository.setFuturePeriod(KEY, 1, "d".repeat(64), "2026-W50"));
        repository.setFuturePeriod(KEY, 1, SCOPE, "2026-W49");
        assertNull("Choosing the current rough time is not a change", repository.nextOperation());
        repository.setFuturePeriod(KEY, 1, SCOPE, "2026-W50");
        JSONObject payload = repository.nextOperation().getJSONObject("payload");
        assertEquals("2026-W50", payload.getString("period"));
        assertEquals("week", payload.getString("recurrence"));
    }

    @Test public void roughTimeCanBeClearedToUndecidedWithItsDeadlineKept() throws Exception {
        LocalRepository repository = synced(new Memory(), "2026-12", "", "2026-12-24");
        repository.setFuturePeriod(KEY, 1, SCOPE, "");
        JSONObject payload = repository.nextOperation().getJSONObject("payload");
        assertEquals("", payload.getString("period"));
        assertEquals("2026-12-24", payload.getString("due_date"));
        assertEquals(1, FutureTodoSchedule.group(FutureTodoSchedule.forDisplay(repository.snapshot(), KEY), LocalDate.of(2026, 12, 17)));
    }

    @Test public void anOfflineNewItemGetsItsRoughTimeBeforeItsFirstReceipt() throws Exception {
        Memory memory = new Memory();
        LocalRepository repository = new LocalRepository(memory);
        String key = repository.create("unscheduled_todo", null, null, new JSONObject().put("text", "Offline rough-time todo"));
        repository.setFuturePeriod(key, 0, repository.snapshot().optString("scope_id"), "2026-W50");
        JSONObject restarted = new LocalRepository(memory).snapshot();
        assertEquals("2026-W50", FutureTodoSchedule.forDisplay(restarted, key).getString("period"));
        assertEquals(1, FutureTodoSchedule.group(FutureTodoSchedule.forDisplay(restarted, key), WEDNESDAY));
        assertEquals(2, restarted.getJSONArray("operations").length());
    }
}
