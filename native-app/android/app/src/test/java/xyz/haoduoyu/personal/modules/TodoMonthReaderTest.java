package xyz.haoduoyu.personal.modules;

import java.io.IOException;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.List;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;
import xyz.haoduoyu.personal.offline.ApiClient;
import static org.junit.Assert.*;

public final class TodoMonthReaderTest {
    static JSONObject row(String date, int number) throws Exception {
        return new JSONObject().put("id", String.format(java.util.Locale.ROOT, "00000000-0000-4000-8000-%012d", number)).put("date", date)
                .put("text", "SYNTHETIC 待办🐟 " + number).put("completed", false).put("version", 1)
                .put("created_at", "2026-01-01T00:00:00.000Z").put("updated_at", "2026-01-01T00:00:00.000Z").put("deleted_at", JSONObject.NULL);
    }
    static JSONObject day(String date) throws Exception {
        return new JSONObject().put("date", date).put("today", "2026-11-09").put("completed_mode", "strike").put("preferences_version", 0).put("items", new JSONArray());
    }
    static JSONObject complete(String month) throws Exception {
        JSONArray days = new JSONArray();YearMonth ym = YearMonth.parse(month);
        for (int i = 1; i <= ym.lengthOfMonth(); i++) days.put(day(ym.atDay(i).toString()));
        return new JSONObject().put("format", "haoduoyu-todo-month-v1").put("month", month).put("complete", true).put("days", days);
    }
    private static final class Fake implements ModuleApi {
        final List<String> paths = new ArrayList<>();int failAt;Exception failure;boolean interruptAfterFirst;boolean mismatch;
        public JSONObject object(String path) throws Exception {
            paths.add(path);if (paths.size() == failAt) throw failure;
            if (interruptAfterFirst) Thread.currentThread().interrupt();
            String date = path.substring(path.indexOf('=') + 1);return day(mismatch ? "2026-11-30" : date);
        }
        public JSONArray array(String path) {throw new AssertionError("No array or invented month endpoint");}
    }
    @Test public void leapMonthReadsEveryDateExactlyOnceInOrder() throws Exception {
        Fake api = new Fake();ModuleData data = TodoMonthReader.read(api, "2024-02");assertTrue(data.complete);assertEquals(29, api.paths.size());
        assertEquals("/api/v1/todos?date=2024-02-01", api.paths.get(0));assertEquals("/api/v1/todos?date=2024-02-29", api.paths.get(28));
        assertEquals(29, data.payload.getJSONArray("days").length());assertTrue(data.note.contains("并非同一时刻"));
    }
    @Test public void validMonthBoundariesAndNonLeapCoverage() throws Exception {
        assertEquals("0001-01", TodoMonthReader.month("0001-01"));assertEquals("9999-12", TodoMonthReader.month("9999-12"));
        assertEquals(28, TodoMonthReader.read(new Fake(), "2026-02").payload.getJSONArray("days").length());
        for (String value : new String[]{"0000-01","2026-13","2026-00","26-01","2026-1"," 2026-01","+2026-01"}) assertThrows(IllegalArgumentException.class, () -> TodoMonthReader.month(value));
        assertThrows(IllegalArgumentException.class, () -> TodoMonthReader.month(null));
    }
    @Test public void missingDuplicateWrongMonthAndCrossDayRowsAreRejected() throws Exception {
        JSONObject raw = complete("2026-11");raw.getJSONArray("days").remove(29);assertThrows(IOException.class, () -> TodoMonthReader.validate(raw, "2026-11"));
        JSONObject duplicate = complete("2026-11");duplicate.getJSONArray("days").getJSONObject(1).put("date", "2026-11-01");assertThrows(IOException.class, () -> TodoMonthReader.validate(duplicate, "2026-11"));
        JSONObject other = complete("2026-11");other.put("month", "2026-10");assertThrows(IOException.class, () -> TodoMonthReader.validate(other, "2026-11"));
        JSONObject cross = complete("2026-11");cross.getJSONArray("days").getJSONObject(0).getJSONArray("items").put(row("2026-11-02", 1));assertThrows(IOException.class, () -> TodoMonthReader.validate(cross, "2026-11"));
    }
    @Test public void partialAndMissingArraysCannotBecomeComplete() throws Exception {
        JSONObject partial = complete("2026-11");partial.put("complete", false);assertThrows(IOException.class, () -> TodoMonthReader.validate(partial, "2026-11"));
        JSONObject missing = complete("2026-11");missing.getJSONArray("days").getJSONObject(2).remove("items");assertThrows(IOException.class, () -> TodoMonthReader.validate(missing, "2026-11"));
    }
    @Test public void rejectsDuplicateUuidAcrossDatesAndCase() throws Exception {
        JSONObject raw = complete("2026-11");JSONArray days = raw.getJSONArray("days");
        days.getJSONObject(0).getJSONArray("items").put(row("2026-11-01", 1).put("id", "aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa"));
        days.getJSONObject(1).getJSONArray("items").put(row("2026-11-02", 2).put("id", "AAAAAAAA-AAAA-4AAA-8AAA-AAAAAAAAAAAA"));
        assertThrows(IOException.class, () -> TodoMonthReader.validate(raw, "2026-11"));
    }
    @Test public void rejectsMalformedRowFieldsRatherThanCoercingThem() throws Exception {
        Object[][] bad = {{"id","not-uuid"},{"id","00000000-0000-0000-0000-000000000001"},{"completed",1},{"completed","false"},{"text",123},{"text"," "},{"text","\uD800"},
                {"version",0},{"version",1.5},{"version","1"},{"version",9007199254740992L},{"created_at","2026-02-30T00:00:00Z"},{"updated_at","2025-01-01T00:00:00Z"},{"deleted_at","2026-11-01T00:00:00Z"},{"note",42}};
        for (Object[] pair : bad) {
            JSONObject raw = complete("2026-11");raw.getJSONArray("days").getJSONObject(0).getJSONArray("items").put(row("2026-11-01",1).put((String)pair[0],pair[1]));
            assertThrows("field " + pair[0], IOException.class, () -> TodoMonthReader.validate(raw,"2026-11"));
        }
    }
    @Test public void rejectsMalformedDayPreferencesAndIncompleteTemplateLinks() throws Exception {
        for (Object[] pair : new Object[][]{{"today","2026-02-30"},{"completed_mode","unknown"},{"preferences_version",-1},{"preferences_version","0"}}) {
            JSONObject raw = complete("2026-11");raw.getJSONArray("days").getJSONObject(0).put((String)pair[0],pair[1]);assertThrows(IOException.class, () -> TodoMonthReader.validate(raw,"2026-11"));
        }
        JSONObject raw = complete("2026-11");raw.getJSONArray("days").getJSONObject(0).getJSONArray("items").put(row("2026-11-01",1).put("template_id","00000000-0000-4000-8000-000000000002"));
        assertThrows(IOException.class, () -> TodoMonthReader.validate(raw,"2026-11"));
    }
    @Test public void validTextNoteMetadataAndDetachedCacheSurviveExactly() throws Exception {
        JSONObject raw = complete("2026-11");String text = "  合成🐟\n保留空格  ", note = "literal <b>正文</b>\r\n备注";
        JSONObject row = row("2026-11-01",1).put("text",text).put("note",note).put("template_id","00000000-0000-4000-8000-000000000002").put("template_version",2).put("template_active",false);
        raw.getJSONArray("days").getJSONObject(0).getJSONArray("items").put(row);String before = raw.toString();JSONObject validated = TodoMonthReader.validate(raw,"2026-11");assertEquals(before,raw.toString());
        row.put("text","later");JSONObject copied = validated.getJSONArray("days").getJSONObject(0).getJSONArray("items").getJSONObject(0);
        assertEquals(text,copied.getString("text"));assertEquals(note,copied.getString("note"));assertFalse(copied.getBoolean("template_active"));
    }
    @Test public void malformedEarlyResponseStopsFurtherRequests() throws Exception {
        Fake api = new Fake();api.mismatch=true;assertThrows(IOException.class, () -> TodoMonthReader.read(api,"2026-11"));assertEquals(1,api.paths.size());
    }
    @Test public void cancellationBeforeAndAfterRequestStopsWithoutRetry() throws Exception {
        Fake api = new Fake();Thread.currentThread().interrupt();try {assertThrows(InterruptedException.class, () -> TodoMonthReader.read(api,"2026-11"));assertEquals(0,api.paths.size());} finally {Thread.interrupted();}
        api.interruptAfterFirst=true;try {assertThrows(InterruptedException.class, () -> TodoMonthReader.read(api,"2026-11"));assertEquals(1,api.paths.size());} finally {Thread.interrupted();}
    }
    @Test public void authorizationAndRateLimitExceptionsPropagateUnchangedWithoutRetry() throws Exception {
        for (int status : new int[]{401,403,429}) {Fake api=new Fake();api.failAt=3;api.failure=new ApiClient.ApiException(status,"DENIED","synthetic",12345);
            Exception actual=assertThrows(ApiClient.ApiException.class,()->TodoMonthReader.read(api,"2026-11"));assertSame(api.failure,actual);assertEquals(3,api.paths.size());assertEquals(12345,((ApiClient.ApiException)actual).retryAfterMillis);}
    }
    @Test public void recordAndByteBudgetsAreEnforced() throws Exception {
        JSONObject raw=complete("2026-11");JSONArray items=raw.getJSONArray("days").getJSONObject(0).getJSONArray("items");
        for(int i=1;i<=TodoMonthReader.MAX_ROWS+1;i++)items.put(row("2026-11-01",i));assertThrows(IOException.class,()->TodoMonthReader.validate(raw,"2026-11"));
        JSONObject huge=complete("2026-11");huge.put("oversized",new String(new char[TodoMonthReader.MAX_BYTES]).replace('\0','x'));assertThrows(IOException.class,()->TodoMonthReader.validate(huge,"2026-11"));
    }
}
