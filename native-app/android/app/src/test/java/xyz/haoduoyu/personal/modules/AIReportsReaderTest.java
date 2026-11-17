package xyz.haoduoyu.personal.modules;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;

import static org.junit.Assert.*;

/** Real contract Golden values with a pure synthetic GET-only transport. */
public final class AIReportsReaderTest {
    @Test public void goldenRawRecordsAndDerivedDatesRemainUnchanged() throws Exception {
        JSONObject golden = fixture();
        JSONObject response = golden.getJSONObject("response").getJSONObject("data");
        String original = response.toString();
        FakeApi api = new FakeApi(response);
        ModuleData result = AIReportsReader.read(api);
        assertTrue(result.complete);
        assertEquals(1, api.paths.size());
        assertEquals("/api/v1/ai-reports?offset=0", api.paths.get(0));
        JSONArray source = response.getJSONArray("items"), items = result.payload.getJSONArray("items");
        JSONObject expected = golden.getJSONObject("expected");
        for (int i = 0; i < source.length(); i++) {
            JSONObject raw = source.getJSONObject(i), actual = items.getJSONObject(i);
            for (String field : new String[]{"id", "author", "content", "created_at", "content_hash"})
                assertEquals(raw.getString(field), actual.getString(field));
            assertEquals(expected.getJSONArray("work_dates").getString(i), AIReportsReader.workDate(actual));
            assertEquals(expected.getJSONArray("display_bodies").getString(i), AIReportsReader.content(actual.getString("content")).displayBody);
        }
        assertEquals(original, response.toString());
        assertFalse(items.getJSONObject(1).getString("content").equals("保留原文 不是HTML"));
        assertTrue(items.getJSONObject(1).getString("content").contains("<b>不是HTML</b>"));
    }

    @Test public void offsetAdvancesBy100AndTheFirstObservedDuplicateWins() throws Exception {
        JSONObject scenario = fixture().getJSONArray("pagination_cases").getJSONObject(0);
        JSONObject first = scenario.getJSONArray("pages").getJSONObject(0).getJSONObject("response").getJSONObject("data");
        JSONObject second = new JSONObject(scenario.getJSONArray("pages").getJSONObject(1).getJSONObject("response").getJSONObject("data").toString());
        String duplicateId = first.getJSONArray("items").getJSONObject(99).getString("id");
        second.getJSONArray("items").getJSONObject(0).put("content", "Later duplicate must not replace the earlier record");
        FakeApi api = new FakeApi(first, second);
        ModuleData result = AIReportsReader.read(api);
        assertTrue(result.complete);
        assertEquals(101, result.payload.getJSONArray("items").length());
        assertEquals("/api/v1/ai-reports?offset=0", api.paths.get(0));
        assertEquals("/api/v1/ai-reports?offset=100", api.paths.get(1));
        assertEquals(2, api.paths.size());
        assertEquals(first.getJSONArray("items").getJSONObject(99).getString("content"), find(result.payload.getJSONArray("items"), duplicateId).getString("content"));
        assertTrue(result.payload.isNull("next_offset"));
    }

    @Test public void fullTerminalPageAndEmptyTerminalPageAreBothComplete() throws Exception {
        JSONObject golden = fixture();
        JSONObject first = golden.getJSONArray("pagination_cases").getJSONObject(0).getJSONArray("pages").getJSONObject(0).getJSONObject("response").getJSONObject("data");
        JSONObject terminal = new JSONObject(first.toString()).put("has_more", false);
        FakeApi hundred = new FakeApi(terminal);
        assertEquals(100, AIReportsReader.read(hundred).payload.getJSONArray("items").length());
        assertEquals(1, hundred.paths.size());
        ModuleData empty = AIReportsReader.read(new FakeApi(golden.getJSONObject("empty_page").getJSONObject("response").getJSONObject("data")));
        assertTrue(empty.complete);
        assertEquals(0, empty.payload.getJSONArray("items").length());
    }

    @Test public void laterNetworkFailureReturnsExplicitPartialInsteadOfSuccessfulEmpty() throws Exception {
        JSONObject first = fixture().getJSONArray("pagination_cases").getJSONObject(0).getJSONArray("pages").getJSONObject(0).getJSONObject("response").getJSONObject("data");
        FakeApi api = new FakeApi(first);
        ModuleData partial = AIReportsReader.read(api);
        assertFalse(partial.complete);
        assertEquals(100, partial.payload.getJSONArray("items").length());
        assertEquals(100, partial.payload.getLong("next_offset"));
        assertTrue(partial.note.contains("未完成"));
        assertTrue(partial.note.contains("未替换上次完整副本"));
    }

    @Test public void invalidFirstPageAndInvalidRowsFailWithoutInventedEmptySuccess() throws Exception {
        for (JSONObject malformed : new JSONObject[]{
                new JSONObject().put("items", new JSONArray()).put("has_more", true),
                new JSONObject().put("items", new JSONArray()).put("has_more", "false"),
                new JSONObject().put("items", new JSONObject()).put("has_more", false),
                new JSONObject().put("items", new JSONArray().put(new JSONObject().put("id", "broken"))).put("has_more", false)}) {
            try { AIReportsReader.read(new FakeApi(malformed)); fail("Protocol error must not become a complete empty collection"); }
            catch (IOException expected) { assertFalse(expected.getMessage().isEmpty()); }
        }
        FakeApi denied = new FakeApi();
        try { AIReportsReader.read(denied); fail("First-page failure must be preserved for cache/auth handling"); }
        catch (IOException expected) { assertEquals("Synthetic next-page failure", expected.getMessage()); }
    }

    @Test public void safetyBudgetsArePartialAndCancellationNeverBecomesSuccess() throws Exception {
        JSONObject first = fixture().getJSONArray("pagination_cases").getJSONObject(0).getJSONArray("pages").getJSONObject(0).getJSONObject("response").getJSONObject("data");
        ModuleData pageBudget = new AIReportsReader(1, Long.MAX_VALUE).fetch(new FakeApi(first));
        assertFalse(pageBudget.complete);
        assertEquals(100, pageBudget.payload.getJSONArray("items").length());
        ModuleData byteBudget = new AIReportsReader(1, 1).fetch(new FakeApi(first));
        assertFalse(byteBudget.complete);
        assertEquals(0, byteBudget.payload.getJSONArray("items").length());
        FakeApi cancelled = new FakeApi(first);
        Thread.currentThread().interrupt();
        try { AIReportsReader.read(cancelled); fail("Cancelled request must not render or cache a result"); }
        catch (InterruptedException expected) { assertEquals(0, cancelled.paths.size()); }
        finally { Thread.interrupted(); }
    }

    @Test public void midPageAuthenticationAndRetryAfterRemainStructuredFailures() throws Exception {
        JSONObject first = fixture().getJSONArray("pagination_cases").getJSONObject(0).getJSONArray("pages").getJSONObject(0).getJSONObject("response").getJSONObject("data");
        for (int status : new int[]{401, 403, 503}) {
            xyz.haoduoyu.personal.offline.ApiClient.ApiException rejected = new xyz.haoduoyu.personal.offline.ApiClient.ApiException(status, "SYNTHETIC", "Synthetic access or backoff", 1000);
            ModuleApi api = new ModuleApi() {
                @Override public JSONObject object(String path) throws Exception { if (path.endsWith("offset=0")) return new JSONObject(first.toString()); throw rejected; }
                @Override public JSONArray array(String path) { throw new AssertionError("Not a report endpoint"); }
            };
            try { AIReportsReader.read(api); fail("Auth/backoff must reach the shared page unchanged"); }
            catch (xyz.haoduoyu.personal.offline.ApiClient.ApiException expected) { assertSame(rejected, expected); assertEquals(1000, expected.retryAfterMillis); }
        }
    }

    @Test public void isoDateLineUsesProlepticGregorianAndRemovesOnlyOneDelimiter() {
        assertEquals("0000-02-29", AIReportsReader.content("0000-02-29\nYear zero").workDate);
        assertEquals("2000-02-29", AIReportsReader.content("2000-02-29\nLeap day").workDate);
        for (String bad : new String[]{"1900-02-29", "2026-02-30", "2026-02-29", " 2026-11-03", "2026-11-03 ", "26-11-03"}) {
            String raw = bad + "\n  Keep whitespace  ";
            assertEquals("", AIReportsReader.content(raw).workDate);
            assertEquals(raw, AIReportsReader.content(raw).displayBody);
        }
        assertEquals("", AIReportsReader.content("2026-11-03").displayBody);
        assertEquals("\r\nBody  text", AIReportsReader.content("2026-11-03\r\n\r\nBody  text").displayBody);
        assertEquals("2026-11-03\rBody", AIReportsReader.content("2026-11-03\rBody").displayBody);
    }

    @Test public void declaredDayWinsAndIsoSubmissionFallbackUsesBeijing() throws Exception {
        JSONObject row = new JSONObject().put("content", "2026-11-03\nLate report").put("created_at", "not-a-date");
        assertEquals("2026-11-03", AIReportsReader.workDate(row));
        row.put("content", "Original body").put("created_at", "2026-11-03T17:30:00.000Z");
        assertEquals("2026-11-04", AIReportsReader.workDate(row));
        row.put("created_at", "2026-11-04T01:30:00+08:00");
        assertEquals("2026-11-04", AIReportsReader.workDate(row));
        row.put("created_at", "2026-11-03");
        assertEquals("2026-11-03", AIReportsReader.workDate(row));
        row.put("created_at", "not-a-date");
        assertEquals("", AIReportsReader.workDate(row));
        Clock fixed = Clock.fixed(Instant.parse("2026-11-03T17:30:00Z"), ZoneOffset.UTC);
        assertEquals("2026-11-04", AIReportsReader.today(fixed));
        assertEquals("2026-11-03", AIReportsReader.yesterday(fixed));
        assertEquals("2026-11-04", AIReportsReader.moveDay("2026-11-04", 1, "2026-11-04"));
    }

    @Test public void authorPriorityMatchesAsciiWordBoundariesAndUtf16Ordering() throws Exception {
        assertEquals(0, AIReportsReader.authorRank("botGPT"));
        assertEquals(1, AIReportsReader.authorRank("_BOT-"));
        assertEquals(1, AIReportsReader.authorRank("中BOT文"));
        for (String other : new String[]{"mybot", "robot", "bot2", "CODEX"}) assertEquals(3, AIReportsReader.authorRank(other));
        assertEquals(2, AIReportsReader.authorRank("myGEMINIwriter"));
        JSONArray rows = new JSONArray();
        rows.put(row("e", "CODEX", "a")).put(row("d", "GEMINI", "a")).put(row("c", "BOT", "a"))
                .put(row("b", "gpt", "b")).put(row("a", "GPT", "a"));
        List<JSONObject> ordered = AIReportsReader.sorted(rows);
        assertEquals("a", ordered.get(0).getString("id"));
        assertEquals("b", ordered.get(1).getString("id"));
        assertEquals("BOT", ordered.get(2).getString("author"));
        assertEquals("GEMINI", ordered.get(3).getString("author"));
        assertEquals("CODEX", ordered.get(4).getString("author"));
    }

    private static JSONObject row(String id, String author, String stamp) throws Exception {
        return new JSONObject().put("id", id).put("author", author).put("created_at", stamp).put("content", "body").put("content_hash", "opaque");
    }
    private static JSONObject find(JSONArray rows, String id) throws Exception { for (int i = 0; i < rows.length(); i++) if (id.equals(rows.getJSONObject(i).getString("id"))) return rows.getJSONObject(i);throw new AssertionError("Missing report"); }
    private static JSONObject fixture() throws Exception {
        try (InputStream input = AIReportsReaderTest.class.getResourceAsStream("/ai-reports-read.synthetic.json")) {
            assertNotNull(input);ByteArrayOutputStream output = new ByteArrayOutputStream();byte[] bytes = new byte[8192];int read;
            while ((read = input.read(bytes)) != -1) output.write(bytes, 0, read);
            return new JSONObject(new String(output.toByteArray(), StandardCharsets.UTF_8));
        }
    }
    private static final class FakeApi implements ModuleApi {
        private final JSONObject[] pages;private final List<String> paths = new ArrayList<>();
        FakeApi(JSONObject... pages) { this.pages = pages; }
        @Override public JSONObject object(String path) throws Exception {
            int index = paths.size();paths.add(path);
            if (!path.equals("/api/v1/ai-reports?offset=" + index * 100)) throw new AssertionError("Unexpected GET path: " + path);
            if (index >= pages.length) throw new IOException("Synthetic next-page failure");
            return new JSONObject(pages[index].toString());
        }
        @Override public JSONArray array(String path) { throw new AssertionError("AI reports use only the read-only object endpoint"); }
    }
}
