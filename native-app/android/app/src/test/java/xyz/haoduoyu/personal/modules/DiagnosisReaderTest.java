package xyz.haoduoyu.personal.modules;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import static org.junit.Assert.*;

public final class DiagnosisReaderTest {
    static final String SCOPE_A = "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa";
    static final String SCOPE_B = "bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb";
    static String id(int index) { return String.format(java.util.Locale.ROOT, "00000000-0000-4000-8000-%012d", index); }
    static JSONObject row(int index, String body) throws Exception {
        return new JSONObject().put("id", id(index)).put("account", "V字").put("status", "succeeded").put("stage", "succeeded")
                .put("elapsed_ms", 123456).put("provider_calls", 1).put("mode", "full").put("baseline_run_id", JSONObject.NULL)
                .put("beijing_date", "2026-11-09").put("created_at", "2026-11-08T16:01:02.000Z").put("completed_at", "2026-11-08T16:03:05.456Z")
                .put("report_markdown", body).put("model", "gpt-6.1-sol").put("instruction_version", 2).put("released_at", JSONObject.NULL)
                .put("error_code", JSONObject.NULL).put("error_message", JSONObject.NULL);
    }
    static ModuleData data(JSONObject... rows) throws Exception {
        JSONArray items = new JSONArray(); for (JSONObject row : rows) items.put(row);
        return ModuleData.complete(DiagnosisReader.envelope(items));
    }
    private static JSONObject page(JSONArray rows, boolean more) throws Exception { return new JSONObject().put("items", rows).put("has_more", more); }
    private interface Checked { void run() throws Exception; }
    private static void rejected(Checked action) throws Exception {
        try { action.run(); fail("Should reject the whole import"); } catch (IOException expected) { assertFalse(expected.getMessage().isEmpty()); }
    }
    @Test public void completePaginationUsesExactGetPathsAndOriginalStrings() throws Exception {
        List<String> paths = new ArrayList<>(); JSONArray first = new JSONArray();
        for (int i = 1; i <= 50; i++) first.put(row(i, "报告 " + i));
        String exact = "# 正文\r\n**原样**\n网址 <script>alert(1)</script>\n尾部空格  \n🌊";
        JSONObject last = row(51, exact).put("future_field", new JSONObject().put("original", "保留"));
        ModuleApi api = new ModuleApi() {
            public JSONObject object(String path) throws Exception { paths.add(path); return paths.size() == 1 ? page(first, true) : page(new JSONArray().put(last), false); }
            public JSONArray array(String path) { throw new AssertionError("No array or extra endpoint allowed"); }
        };
        ModuleData result = new DiagnosisReader().fetch(api);
        assertTrue(result.complete); assertEquals(51, result.payload.getJSONArray("items").length());
        assertEquals(java.util.Arrays.asList("/api/v1/openai-review/runs?offset=0", "/api/v1/openai-review/runs?offset=50"), paths);
        JSONObject retained = result.payload.getJSONArray("items").getJSONObject(50);
        assertEquals(exact, retained.getString("report_markdown")); assertEquals("保留", retained.getJSONObject("future_field").getString("original"));
        last.put("report_markdown", "changed after fetch"); assertEquals(exact, retained.getString("report_markdown"));
    }
    @Test public void secondPageFailureNeverReturnsPartialData() throws Exception {
        JSONArray first = new JSONArray(); for (int i = 0; i < 50; i++) first.put(row(i, "body"));
        ModuleApi api = new ModuleApi() {
            public JSONObject object(String path) throws Exception { if (path.endsWith("=0")) return page(first, true); throw new IOException("synthetic disconnect"); }
            public JSONArray array(String path) { throw new AssertionError(); }
        };
        rejected(() -> new DiagnosisReader().fetch(api));
    }
    @Test public void duplicateRunIdsRejectTheEntireSetEvenWhenContentMatches() throws Exception {
        rejected(() -> DiagnosisReader.validate(DiagnosisReader.envelope(new JSONArray().put(row(1, "same")).put(row(1, "same")))));
    }
    @Test public void deployedRowsMayOmitErrorCodeWithoutInventingAField() throws Exception {
        JSONObject original=row(1,"合成报告正文");original.remove("error_code");
        JSONObject checked=DiagnosisReader.validateRow(original);
        assertFalse(checked.has("error_code"));assertEquals("合成报告正文",checked.getString("report_markdown"));
        assertTrue(DiagnosisReader.validateRow(row(2,"合成报告").put("error_code",JSONObject.NULL)).isNull("error_code"));
        assertEquals("SYNTHETIC_ERROR",DiagnosisReader.validateRow(row(3,"合成报告").put("error_code","SYNTHETIC_ERROR")).getString("error_code"));
        rejected(()->DiagnosisReader.validateRow(row(4,"合成报告").put("error_code",17)));
        JSONObject missingRequired=row(5,"合成报告");missingRequired.remove("error_message");rejected(()->DiagnosisReader.validateRow(missingRequired));
    }
    @Test public void absentNullAndMalformedMetricsAreNeverInventedAsZero() throws Exception {
        for (String field : new String[]{"elapsed_ms", "provider_calls", "instruction_version"}) {
            JSONObject absent = row(1, "body"); absent.remove(field); rejected(() -> DiagnosisReader.validateRow(absent));
            rejected(() -> DiagnosisReader.validateRow(row(1, "body").put(field, JSONObject.NULL)));
            rejected(() -> DiagnosisReader.validateRow(row(1, "body").put(field, -1)));
            rejected(() -> DiagnosisReader.validateRow(row(1, "body").put(field, 1.5)));
        }
        JSONObject zero = row(1, "body").put("elapsed_ms", 0).put("provider_calls", 0);
        assertEquals("0秒", DiagnosisReader.elapsed(DiagnosisReader.validateRow(zero)));
    }
    @Test public void beijingArchiveDateMustMatchCreatedAtAndInvalidDatesReject() throws Exception {
        assertEquals("2026-11-09", DiagnosisReader.day(row(1, "body")));
        rejected(() -> DiagnosisReader.validateRow(row(1, "body").put("beijing_date", "2026-11-08")));
        rejected(() -> DiagnosisReader.validateRow(row(1, "body").put("created_at", "2026-02-30T01:00:00Z")));
        assertFalse(DiagnosisReader.validDay("2026-02-30")); assertFalse(DiagnosisReader.validDay("0000-01-01"));
    }
    @Test public void incompletePageShapeAndBudgetExhaustionReject() throws Exception {
        ModuleApi wrong = new ModuleApi() {
            public JSONObject object(String path) throws Exception { return page(new JSONArray().put(row(1, "body")), true); }
            public JSONArray array(String path) { throw new AssertionError(); }
        };
        rejected(() -> new DiagnosisReader().fetch(wrong));
        ModuleApi large = new ModuleApi() {
            public JSONObject object(String path) throws Exception { return page(new JSONArray().put(row(1, "body")), false); }
            public JSONArray array(String path) { throw new AssertionError(); }
        };
        rejected(() -> new DiagnosisReader(1, 10).fetch(large));
    }
    @Test public void unknownStatusWrongAccountAndInvalidUnicodeFailClosed() throws Exception {
        rejected(() -> DiagnosisReader.validateRow(row(1, "body").put("status", "success")));
        rejected(() -> DiagnosisReader.validateRow(row(1, "body").put("account", "another")));
        rejected(() -> DiagnosisReader.validateRow(row(1, "x\ud800")));
        rejected(() -> DiagnosisReader.validateRow(row(1, "x\u0000")));
        rejected(() -> DiagnosisReader.validateRow(row(1, " ")));
    }
    @Test public void runningAndUncertainStatesRemainHistoricalObservationsWithoutProgress() throws Exception {
        JSONObject running = row(1, "").put("status", "running").put("stage", "preparing").put("completed_at", JSONObject.NULL);
        assertEquals("", DiagnosisReader.elapsed(DiagnosisReader.validateRow(running)));
        assertEquals("导入时正在分析", DiagnosisReader.status(running));
        JSONObject uncertain = row(2, "").put("status", "uncertain").put("stage", "uncertain").put("error_message", "API 结果未知，可能计费");
        assertEquals("结果待确认", DiagnosisReader.status(DiagnosisReader.validateRow(uncertain)));
        assertEquals("", DiagnosisReader.elapsed(uncertain));
    }
    @Test public void dayFilteringPreservesEveryRunAndSortsNewestFirst() throws Exception {
        JSONObject a = row(1, "a"), b = row(2, "b"), other = row(3, "other").put("created_at", "2026-11-09T16:00:00Z").put("beijing_date", "2026-11-10");
        List<JSONObject> selected = DiagnosisReader.forDay(new JSONArray().put(a).put(other).put(b), "2026-11-09");
        assertEquals(2, selected.size()); assertEquals(id(2), selected.get(0).getString("id"));
        assertEquals("2分3秒", DiagnosisReader.elapsed(a)); assertEquals("首次全量分析", DiagnosisReader.mode(a));
    }
}
