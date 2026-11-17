package xyz.haoduoyu.personal.modules;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import org.junit.Test;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.TimeZone;
import static org.junit.Assert.*;

/** Actual-handler synthetic golden; no HTTP, alarm or notification operation. */
public final class RemindersReaderTest {
    private static final String DAY = "2026-11-04";

    @Test public void actualHandlerGoldenRemainsReadableWhenCanEditIsFalse() throws Exception {
        JSONObject fixture = fixture();
        assertTrue(fixture.getBoolean("synthetic"));
        JSONArray cases = fixture.getJSONArray("cases");
        assertEquals(2, cases.length());
        for (int i = 0; i < cases.length(); i++) {
            JSONObject original = cases.getJSONObject(i).getJSONObject("body").getJSONObject("data");
            JSONObject read = RemindersReader.validateDay(original, DAY);
            assertEquals(original.toString(), read.toString());
            assertEquals(1, read.getJSONArray("items").length());
            assertEquals(original.getBoolean("can_edit"), read.getBoolean("can_edit"));
        }
        assertFalse(cases.getJSONObject(1).getJSONObject("body").getJSONObject("data").getBoolean("can_edit"));
    }

    @Test public void rawWhitespaceHtmlAndUnknownFieldsSurviveAndSearchUsesTheWholeSummary() throws Exception {
        JSONObject day = golden();
        String body = "  <b>文本而非HTML</b>\n\n" + new String(new char[900]).replace('\0', 'x') + "\nTAIL 原文  ";
        day.getJSONArray("items").getJSONObject(0).put("summary", body)
                .put("future_metadata", new JSONObject().put("unknown", new JSONArray().put(1).put(JSONObject.NULL)));
        String before = day.toString();
        JSONObject parsed = RemindersReader.validateDay(day, DAY);
        assertEquals(body, parsed.getJSONArray("items").getJSONObject(0).getString("summary"));
        assertEquals(1, RemindersReader.matching(parsed, "tail 原文").length());
        assertEquals(1, RemindersReader.matching(parsed, "SYNTHETIC:MORNING").length());
        assertEquals(0, RemindersReader.matching(parsed, "not-present").length());
        assertEquals(before, day.toString());
        parsed.getJSONArray("items").getJSONObject(0).put("summary", "detached");
        assertEquals(body, day.getJSONArray("items").getJSONObject(0).getString("summary"));
    }

    @Test public void emptyDateAndExactlyOneHundredAreCompleteButOneHundredOneIsRejected() throws Exception {
        JSONObject day = golden(); day.put("items", new JSONArray());
        assertEquals(0, RemindersReader.validateDay(day, DAY).getJSONArray("items").length());
        JSONArray rows = new JSONArray();
        for (int i = 0; i < 100; i++) rows.put(new JSONObject(row().toString())
                .put("id", String.format(java.util.Locale.ROOT, "00000000-0000-4000-8000-%012d", i)));
        day.put("items", rows);
        assertEquals(100, RemindersReader.validateDay(day, DAY).getJSONArray("items").length());
        rows.put(new JSONObject(row().toString()).put("id", "00000000-0000-4000-8000-000000000101"));
        reject(day);
    }

    @Test public void duplicateWrongDayAndDeletedRowsCannotBecomeACompleteSnapshot() throws Exception {
        JSONObject duplicate = golden(); duplicate.getJSONArray("items").put(row()); reject(duplicate);
        JSONObject wrongDay = golden(); wrongDay.getJSONArray("items").getJSONObject(0).put("date", "2026-11-03"); reject(wrongDay);
        JSONObject wrongEnvelope = golden().put("date", "2026-11-03"); reject(wrongEnvelope);
        JSONObject deleted = golden(); deleted.getJSONArray("items").getJSONObject(0).put("deleted", true); reject(deleted);
        JSONObject tombstone = golden(); tombstone.getJSONArray("items").getJSONObject(0).put("deleted_at", "2026-11-04T08:00:00Z"); reject(tombstone);
    }

    @Test public void malformedShapeSourceAndUtf8OverLimitAreRejectedRatherThanDisplayedAsEmpty() throws Exception {
        reject(golden().put("items", JSONObject.NULL));
        reject(golden().put("can_edit", "false"));
        JSONObject brokenRow = golden(); brokenRow.getJSONArray("items").put(0, JSONObject.NULL); reject(brokenRow);
        JSONObject source = golden(); source.getJSONArray("items").getJSONObject(0).put("source_key", "source/with/slashes"); reject(source);
        JSONObject oversize = golden(); oversize.getJSONArray("items").getJSONObject(0).put("summary", new String(new char[5462]).replace('\0', '鱼')); reject(oversize);
        JSONObject max = golden(); max.getJSONArray("items").getJSONObject(0).put("summary", new String(new char[16384]).replace('\0', 'a'));
        assertEquals(16384, RemindersReader.validateDay(max, DAY).getJSONArray("items").getJSONObject(0).getString("summary").length());
    }

    @Test public void beijingTodayAndDateNavigationIgnoreTheDeviceTimeZone() {
        TimeZone prior = TimeZone.getDefault();
        try {
            TimeZone.setDefault(TimeZone.getTimeZone("America/Los_Angeles"));
            assertEquals("2026-11-05", RemindersReader.today(Instant.parse("2026-11-04T16:00:00Z").toEpochMilli()));
            assertEquals("2026-11-04", RemindersReader.today(Instant.parse("2026-11-04T15:59:59Z").toEpochMilli()));
            assertEquals("2028-02-29", RemindersReader.shifted("2028-02-28", 1));
            assertEquals("2025-12-31", RemindersReader.shifted("2026-01-01", -1));
            for (String invalid : new String[]{"2026-02-29", "2026-11-4", "2026-13-01", "2026-11-04\n", "today"}) {
                try { RemindersReader.requireDay(invalid); fail(invalid); } catch (IllegalArgumentException expected) { }
            }
        } finally { TimeZone.setDefault(prior); }
    }

    private static void reject(JSONObject data) throws Exception {
        try { RemindersReader.validateDay(data, DAY); fail("Incomplete response became complete"); }
        catch (JSONException expected) { }
    }
    private static JSONObject row() throws Exception { return golden().getJSONArray("items").getJSONObject(0); }
    private static JSONObject golden() throws Exception { return fixture().getJSONArray("cases").getJSONObject(1).getJSONObject("body").getJSONObject("data"); }
    private static JSONObject fixture() throws Exception {
        try (InputStream input = RemindersReaderTest.class.getResourceAsStream("/reminders-read.synthetic.json")) {
            assertNotNull("Missing synthetic reminder contract", input);
            ByteArrayOutputStream bytes = new ByteArrayOutputStream(); byte[] buffer = new byte[4096]; int n;
            while ((n = input.read(buffer)) != -1) bytes.write(buffer, 0, n);
            return new JSONObject(new String(bytes.toByteArray(), StandardCharsets.UTF_8));
        }
    }
}
