package xyz.haoduoyu.personal.modules;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;
import xyz.haoduoyu.personal.offline.ApiClient;
import static org.junit.Assert.*;

public final class AuditReaderTest {
    static JSONObject row(int n) throws Exception {
        return new JSONObject().put("id", String.format(java.util.Locale.ROOT, "00000000-0000-4000-8000-%012d", n))
                .put("actor", "user:synthetic-owner").put("action", "article.update").put("entity_id", "synthetic-article")
                .put("entity_label", "SYNTHETIC 标题🐟 " + n).put("created_at", "2026-11-09T01:02:03.000Z")
                .put("detail", new JSONObject().put("sensitive", "NEVER_CACHE_DETAIL"));
    }
    static JSONObject envelope(JSONArray rows) throws Exception {
        return new JSONObject().put("format", "haoduoyu-audit-summary-v1").put("coverage", "latest-up-to-200").put("complete", true).put("rows", rows);
    }
    private static final class Fake implements ModuleApi {
        final List<String> paths = new ArrayList<>();JSONArray rows;Exception failure;boolean interrupt;
        Fake(JSONArray rows) {this.rows = rows;}
        public JSONObject object(String path) {throw new AssertionError("Audit must not request identity, keys or object endpoints through this reader");}
        public JSONArray array(String path) throws Exception {paths.add(path);if (failure != null) throw failure;if (interrupt) Thread.currentThread().interrupt();return rows;}
    }
    @Test public void singleArrayGetHasExplicitBoundedCoverageAndNoPaginationOrKeys() throws Exception {
        Fake api = new Fake(new JSONArray().put(row(1)));ModuleData data = AuditReader.read(api);
        assertTrue(data.complete);assertEquals(1, api.paths.size());assertEquals("/api/v1/audit", api.paths.get(0));
        assertEquals("latest-up-to-200", data.payload.getString("coverage"));assertEquals(4, data.payload.length());
        assertFalse(data.payload.has("has_more"));assertFalse(data.payload.has("total"));assertTrue(data.note.contains("不是全部历史"));
    }
    @Test public void emptyAndExactlyTwoHundredAreValidButNotFullHistory() throws Exception {
        assertEquals(0, AuditReader.read(new Fake(new JSONArray())).payload.getJSONArray("rows").length());
        JSONArray rows = new JSONArray();for (int i = 1; i <= 200; i++) rows.put(row(i));
        assertEquals(200, AuditReader.validate(envelope(rows)).getJSONArray("rows").length());rows.put(row(201));JSONObject oversized = envelope(rows);
        assertThrows(IOException.class, () -> AuditReader.validate(oversized));
    }
    @Test public void projectsOnlyAllowedFieldsAndNeverCachesDetailOrCredentialMetadata() throws Exception {
        JSONObject raw = envelope(new JSONArray().put(row(1).put("token", "DO_NOT_KEEP").put("workspace", "NO_WORKSPACE"))).put("unexpected", "NO_TOP_LEVEL_DATA");
        JSONObject clean = AuditReader.validate(raw);String encoded = clean.toString();
        for (String secret : new String[]{"NEVER_CACHE_DETAIL","DO_NOT_KEEP","NO_WORKSPACE","NO_TOP_LEVEL_DATA"}) assertFalse(encoded.contains(secret));
        JSONObject projected = clean.getJSONArray("rows").getJSONObject(0);assertEquals(6, projected.length());
        for (String field : new String[]{"id","actor","action","entity_id","entity_label","created_at"}) assertTrue(projected.has(field));
    }
    @Test public void returnedOrderAndUnicodeAreExactAndInputRemainsUntouched() throws Exception {
        String title = "  原始🐟\n  保留空格\u2028结尾 ";JSONObject first = row(2).put("entity_label", title), second = row(1);
        JSONObject raw = envelope(new JSONArray().put(first).put(second));String before = raw.toString();JSONObject clean = AuditReader.validate(raw);
        assertEquals(before, raw.toString());assertEquals(first.getString("id"), clean.getJSONArray("rows").getJSONObject(0).getString("id"));
        assertEquals(title, clean.getJSONArray("rows").getJSONObject(0).getString("entity_label"));first.put("entity_label", "later change");
        assertEquals(title, clean.getJSONArray("rows").getJSONObject(0).getString("entity_label"));
    }
    @Test public void nullableEntityFieldsArePreservedButMissingIsRejected() throws Exception {
        JSONObject item = row(1).put("entity_id", JSONObject.NULL).put("entity_label", JSONObject.NULL);
        JSONObject clean = AuditReader.validate(envelope(new JSONArray().put(item))).getJSONArray("rows").getJSONObject(0);
        assertTrue(clean.isNull("entity_id"));assertTrue(clean.isNull("entity_label"));item.remove("entity_label");JSONObject raw = envelope(new JSONArray().put(item));
        assertThrows(IOException.class, () -> AuditReader.validate(raw));
    }
    @Test public void duplicatesIncludingCaseVariantsAreRejected() throws Exception {
        JSONObject a = row(1).put("id", "aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa"), b = row(2).put("id", "AAAAAAAA-AAAA-4AAA-8AAA-AAAAAAAAAAAA");
        JSONObject raw = envelope(new JSONArray().put(a).put(b));assertThrows(IOException.class, () -> AuditReader.validate(raw));
    }
    @Test public void invalidEnvelopeOrRowsCannotLookComplete() throws Exception {
        for (Object[] bad : new Object[][]{{"format","wrong"},{"coverage","all-history"},{"complete",false},{"complete","true"},{"rows",new JSONObject()}}) {
            JSONObject raw = envelope(new JSONArray()).put((String)bad[0],bad[1]);assertThrows(IOException.class, () -> AuditReader.validate(raw));
        }
        JSONObject raw = envelope(new JSONArray().put("not a row"));assertThrows(IOException.class, () -> AuditReader.validate(raw));assertThrows(IOException.class, () -> AuditReader.validate(null));
    }
    @Test public void typeUuidTimeAndUnicodeFailuresAreNotCoerced() throws Exception {
        Object[][] failures = {{"id","bad"},{"id",42},{"actor",true},{"actor"," "},{"action",new JSONArray()},{"action",""},{"entity_id",42},{"entity_label",false},
                {"entity_label","\uD800"},{"actor","bad\u0000actor"},{"created_at","2026-02-30T01:02:03Z"},{"created_at","2026-11-09"},{"created_at","0000-01-01T00:00:00Z"}};
        for (Object[] bad : failures) {JSONObject raw = envelope(new JSONArray().put(row(1).put((String)bad[0],bad[1])));assertThrows("field " + bad[0], IOException.class, () -> AuditReader.validate(raw));}
    }
    @Test public void boundedTextAndWholeResponseBudgetsFailClosed() throws Exception {
        JSONObject title = envelope(new JSONArray().put(row(1).put("entity_label", new String(new char[4097]).replace('\0','x'))));assertThrows(IOException.class, () -> AuditReader.validate(title));
        JSONObject huge = envelope(new JSONArray().put(row(1).put("detail", new String(new char[AuditReader.MAX_BYTES]).replace('\0','x'))));assertThrows(IOException.class, () -> AuditReader.validate(huge));
    }
    @Test public void unknownActionsAndActorKindsAreKeptWithoutGuessingNames() throws Exception {
        JSONObject item = row(1).put("actor", "public-openai-review:synthetic-owner").put("action", "future.module.action");
        JSONObject clean = AuditReader.validate(envelope(new JSONArray().put(item))).getJSONArray("rows").getJSONObject(0);
        assertEquals(item.getString("actor"), clean.getString("actor"));assertEquals(item.getString("action"), clean.getString("action"));
    }
    @Test public void authorizationAndRateLimitsPropagateWithoutRetries() throws Exception {
        for (int status : new int[]{401,403,429,503}) {Fake api = new Fake(new JSONArray());api.failure = new ApiClient.ApiException(status,"DENIED","synthetic",12345);
            assertSame(api.failure, assertThrows(ApiClient.ApiException.class, () -> AuditReader.read(api)));assertEquals(1, api.paths.size());}
    }
    @Test public void cancellationBeforeOrAfterReadPreventsPublication() throws Exception {
        Fake api = new Fake(new JSONArray());Thread.currentThread().interrupt();try {assertThrows(InterruptedException.class, () -> AuditReader.read(api));assertTrue(api.paths.isEmpty());} finally {Thread.interrupted();}
        api.interrupt = true;try {assertThrows(InterruptedException.class, () -> AuditReader.read(api));assertEquals(1, api.paths.size());} finally {Thread.interrupted();}
    }
}
