package xyz.haoduoyu.personal.modules;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.OffsetDateTime;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/** One administrator audit GET, projecting only safe summary fields before caching. */
public final class AuditReader {
    public static final int MAX_ROWS = 200, MAX_BYTES = 1024 * 1024;
    public static final String COVERAGE = "latest-up-to-200";
    public static final String NOTICE = "最近最多 200 条操作摘要，不是全部历史；接口无分页，未展示原始 detail。";
    private static final String FORMAT = "haoduoyu-audit-summary-v1";
    private AuditReader() { }

    public static ModuleData read(ModuleApi api) throws Exception {
        interrupted();JSONArray rows = api.array("/api/v1/audit");interrupted();
        JSONObject envelope = new JSONObject().put("format", FORMAT).put("coverage", COVERAGE).put("complete", true).put("rows", rows);
        return new ModuleData(validate(envelope), true, NOTICE);
    }
    /** Complete means the returned bounded window, never the entire audit history. */
    public static JSONObject validate(JSONObject raw) throws IOException, JSONException {
        if (raw == null || !FORMAT.equals(raw.opt("format")) || !COVERAGE.equals(raw.opt("coverage")) || !Boolean.TRUE.equals(raw.opt("complete"))) throw invalid("审计摘要格式或覆盖范围无法核对");
        if (raw.toString().getBytes(StandardCharsets.UTF_8).length > MAX_BYTES) throw invalid("审计摘要超过 1 MiB，保留上次完整副本");
        JSONArray input = raw.optJSONArray("rows");if (input == null || input.length() > MAX_ROWS) throw invalid("审计接口需返回最多 200 条记录");
        JSONArray rows = new JSONArray();Set<String> ids = new HashSet<>();
        for (int i = 0; i < input.length(); i++) {
            JSONObject row = input.optJSONObject(i);if (row == null) throw invalid("审计记录格式无效");
            String id = string(row, "id", 36, false);
            if (!id.matches("[a-fA-F0-9]{8}-[a-fA-F0-9]{4}-[1-8][a-fA-F0-9]{3}-[89abAB][a-fA-F0-9]{3}-[a-fA-F0-9]{12}") || !ids.add(id.toLowerCase(Locale.ROOT))) throw invalid("审计标识无效或重复");
            String actor = string(row, "actor", 512, false), action = string(row, "action", 1024, false), created = string(row, "created_at", 64, false);
            try {
                if (!created.matches("(?!0000)[0-9]{4}-[0-9]{2}-[0-9]{2}T[0-9]{2}:[0-9]{2}:[0-9]{2}(?:\\.[0-9]{1,9})?(?:Z|[+-][0-9]{2}:[0-9]{2})")) throw invalid("审计时间无效");
                OffsetDateTime.parse(created);
            } catch (java.time.DateTimeException failure) { throw invalid("审计时间无效"); }
            // Explicit projection: never persist detail, token-like metadata or unrelated response fields.
            rows.put(new JSONObject().put("id", id).put("actor", actor).put("action", action)
                    .put("entity_id", nullable(row, "entity_id", 1024)).put("entity_label", nullable(row, "entity_label", 4096)).put("created_at", created));
        }
        return new JSONObject().put("format", FORMAT).put("coverage", COVERAGE).put("complete", true).put("rows", rows);
    }
    private static Object nullable(JSONObject row, String key, int limit) throws IOException {
        if (!row.has(key)) throw invalid("审计记录缺少字段：" + key);
        return row.opt(key) == JSONObject.NULL ? JSONObject.NULL : string(row, key, limit, true);
    }
    private static String string(JSONObject row, String key, int limit, boolean emptyAllowed) throws IOException {
        Object raw = row.opt(key);if (!(raw instanceof String)) throw invalid("审计文本字段无效：" + key);
        String value = (String) raw;
        if (value.length() > limit || !emptyAllowed && value.trim().isEmpty() || !wellFormed(value) || value.matches("(?s).*[\\x00-\\x08\\x0b\\x0c\\x0e-\\x1f\\x7f].*")) throw invalid("审计文本超限或格式无效：" + key);
        return value;
    }
    private static boolean wellFormed(String value) {
        for (int i = 0; i < value.length(); i++) {char c = value.charAt(i);if (Character.isHighSurrogate(c)) {if (++i >= value.length() || !Character.isLowSurrogate(value.charAt(i))) return false;} else if (Character.isLowSurrogate(c)) return false;}return true;
    }
    private static void interrupted() throws InterruptedException {if (Thread.currentThread().isInterrupted()) throw new InterruptedException("审计读取已取消");}
    private static IOException invalid(String message) {return new IOException(message);}
}
