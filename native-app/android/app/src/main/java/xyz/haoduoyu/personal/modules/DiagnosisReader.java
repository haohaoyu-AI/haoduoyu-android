package xyz.haoduoyu.personal.modules;

import org.json.JSONArray;
import org.json.JSONObject;
import xyz.haoduoyu.personal.offline.JsonUtil;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** GET-only import of the exact runView contract. Never submits or releases a run. */
public final class DiagnosisReader {
    public static final String FORMAT = "haoduoyu-diagnosis-runs-v1";
    public static final String CACHE_KEY = "ai-diagnosis:runs:v1";
    public static final ZoneId BEIJING = ZoneId.of("Asia/Shanghai");
    public static final int MAX_ROWS = 50000;
    public static final long MAX_BYTES = 16L * 1024 * 1024;
    private static final String UUID = "[a-f0-9]{8}-(?:[a-f0-9]{4}-){3}[a-f0-9]{12}";
    private final int maxPages;
    private final long maxBytes;

    public DiagnosisReader() { this(1000, MAX_BYTES); }
    DiagnosisReader(int maxPages, long maxBytes) {
        if (maxPages < 1 || maxBytes < 1 || maxBytes > MAX_BYTES) throw new IllegalArgumentException("Invalid read budget");
        this.maxPages = maxPages; this.maxBytes = maxBytes;
    }

    public ModuleData fetch(ModuleApi api) throws Exception {
        JSONArray rows = new JSONArray();
        Set<String> seen = new HashSet<>();
        long bytes = 0;
        int offset = 0;
        for (int pages = 0; pages < maxPages; pages++) {
            interrupted();
            JSONObject page = api.object("/api/v1/openai-review/runs?offset=" + offset);
            interrupted();
            if (page == null || !(page.opt("items") instanceof JSONArray) || !(page.opt("has_more") instanceof Boolean))
                throw bad("诊断分页格式无效，未导入任何记录");
            JSONArray items = page.getJSONArray("items");
            boolean more = page.getBoolean("has_more");
            // Exact current server uses LIMIT 51, exposes 50 rows and a Boolean continuation.
            if (items.length() > 50 || more && items.length() != 50) throw bad("诊断分页不完整，未导入任何记录");
            for (int i = 0; i < items.length(); i++) {
                interrupted();
                JSONObject row = validateRow(items.optJSONObject(i));
                if (!seen.add(row.getString("id"))) throw bad("诊断记录在分页时发生变化，请重新只读导入");
                bytes += utf8(row.toString());
                if (bytes > maxBytes || rows.length() >= MAX_ROWS) throw bad("诊断记录超过本次完整读取容量，旧资料保留");
                rows.put(row);
            }
            if (!more) return ModuleData.complete(envelope(rows));
            offset += items.length();
        }
        throw bad("诊断分页尚未读完，未把部分结果存为完整资料");
    }

    public static JSONObject envelope(JSONArray rows) throws Exception {
        return new JSONObject().put("format", FORMAT).put("complete", true).put("items", rows);
    }

    /** Reject the whole payload before it can enter a transaction, including corrupt local copies. */
    public static JSONObject validate(JSONObject payload) throws Exception {
        if (payload == null || !FORMAT.equals(payload.optString("format")) || !Boolean.TRUE.equals(payload.opt("complete"))
                || !(payload.opt("items") instanceof JSONArray) || utf8(payload.toString()) > MAX_BYTES)
            throw bad("诊断资料未完整验证，旧资料保留");
        JSONObject detached = JsonUtil.copy(payload);
        JSONArray rows = detached.getJSONArray("items");
        if (rows.length() > MAX_ROWS) throw bad("诊断记录数量超过安全容量");
        Set<String> ids = new HashSet<>();
        for (int i = 0; i < rows.length(); i++) {
            interrupted(); JSONObject row = validateRow(rows.optJSONObject(i));
            if (!ids.add(row.getString("id"))) throw bad("诊断资料含重复运行标识");
        }
        return detached;
    }

    public static JSONObject validateRow(JSONObject row) throws Exception {
        if (row == null || utf8(row.toString()) > 2 * 1024 * 1024) throw bad("诊断记录格式或容量无效");
        validateJson(row, 0);
        if (!string(row, "id").matches(UUID) || !"V字".equals(string(row, "account"))) throw bad("诊断运行标识或账号不符合已核实契约");
        String status = string(row, "status"), stage = string(row, "stage");
        if (!oneOf(status, "running", "succeeded", "failed", "uncertain", "cancelled")) throw bad("未知诊断状态，保留原资料");
        if ("running".equals(status) ? !oneOf(stage, "preparing", "awaiting_provider") : !stage.equals(status))
            throw bad("诊断状态与阶段不一致");
        if (!oneOf(string(row, "mode"), "full", "incremental")) throw bad("未知诊断模式");
        integer(row, "elapsed_ms"); integer(row, "provider_calls"); integer(row, "instruction_version");
        nullableUuid(row, "baseline_run_id");
        String day = string(row, "beijing_date");
        if (!validDay(day)) throw bad("诊断归档日期无效");
        timestamp(row, "created_at", false);
        timestamp(row, "completed_at", true); timestamp(row, "released_at", true);
        if (!day.equals(day(row))) throw bad("诊断创建时间与北京时间归档日期不一致");
        string(row, "report_markdown"); string(row, "model");
        // The deployed read contract omits error_code when there is no provider error.
        // Preserve absence rather than inventing a null field or changing the stored original.
        if (row.has("error_code")) nullableString(row, "error_code");
        nullableString(row, "error_message");
        if ("succeeded".equals(status) && string(row, "report_markdown").trim().isEmpty()) throw bad("成功诊断缺少完整报告正文");
        if ("succeeded".equals(status) && row.isNull("completed_at")) throw bad("成功诊断缺少完成时间");
        return JsonUtil.copy(row); // Unknown fields and all original strings are retained, never projected away.
    }

    public static List<JSONObject> forDay(JSONArray rows, String selected) {
        List<JSONObject> result = new ArrayList<>();
        for (int i = 0; rows != null && i < rows.length(); i++) {
            JSONObject row = rows.optJSONObject(i);
            if (row != null && selected.equals(day(row))) result.add(row);
        }
        result.sort((a, b) -> {
            int order = b.optString("created_at").compareTo(a.optString("created_at"));
            return order != 0 ? order : b.optString("id").compareTo(a.optString("id"));
        });
        return result;
    }
    public static String day(JSONObject row) {
        try { return Instant.parse(row.getString("created_at")).atZone(BEIJING).toLocalDate().toString(); }
        catch (Exception invalid) { return ""; }
    }
    public static String today() { return LocalDate.now(BEIJING).toString(); }
    public static boolean validDay(String value) {
        if (value == null || !value.matches("(?!0000)[0-9]{4}-[0-9]{2}-[0-9]{2}")) return false;
        try { return value.equals(LocalDate.parse(value).toString()); } catch (RuntimeException invalid) { return false; }
    }
    public static String stamp(String value) {
        try { return DateTimeFormatter.ofPattern("uuuu-MM-dd HH:mm:ss").withZone(BEIJING).format(Instant.parse(value)) + "（北京时间）"; }
        catch (RuntimeException invalid) { return "时间未知"; }
    }
    public static String status(JSONObject row) {
        switch (row.optString("status")) {
            case "succeeded": return "分析完成";
            case "failed": return "本次分析未完成";
            case "cancelled": return "本次分析已取消";
            case "running": return "导入时正在分析";
            default: return "结果待确认";
        }
    }
    public static String mode(JSONObject row) {
        if ("incremental".equals(row.optString("mode"))) return "累计复盘";
        return row.isNull("baseline_run_id") ? "首次全量分析" : "全量重查";
    }
    public static String elapsed(JSONObject row) {
        // A running row's elapsed_ms is only a historical observation, never a live progress clock.
        if (!oneOf(row.optString("status"), "succeeded", "failed", "cancelled") || !(row.opt("elapsed_ms") instanceof Number)) return "";
        long seconds = row.optLong("elapsed_ms") / 1000;
        return seconds < 60 ? seconds + "秒" : seconds / 60 + "分" + seconds % 60 + "秒";
    }
    private static void validateJson(Object value, int depth) throws IOException {
        if (depth > 32) throw bad("诊断资料嵌套过深");
        if (value instanceof String) {
            String text = (String) value;
            for (int i = 0; i < text.length(); i++) {
                char c = text.charAt(i);
                if (Character.isHighSurrogate(c)) { if (++i >= text.length() || !Character.isLowSurrogate(text.charAt(i))) throw bad("诊断文本编码不完整"); }
                else if (Character.isLowSurrogate(c)) throw bad("诊断文本编码不完整");
                else if (c < 0x20 && c != '\n' && c != '\r' && c != '\t' || c == 0x7f) throw bad("诊断文本含无效控制字符");
            }
        } else if (value instanceof JSONObject) {
            JSONObject object = (JSONObject) value;
            for (String key : JsonUtil.keys(object)) { validateJson(key, depth + 1); validateJson(object.opt(key), depth + 1); }
        } else if (value instanceof JSONArray) {
            JSONArray array = (JSONArray) value;
            for (int i = 0; i < array.length(); i++) validateJson(array.opt(i), depth + 1);
        } else if (value instanceof Number && !Double.isFinite(((Number) value).doubleValue())) throw bad("诊断数值无效");
    }
    private static String string(JSONObject row, String name) throws IOException {
        if (!(row.opt(name) instanceof String)) throw bad("诊断字段缺失或类型无效：" + name);
        return (String) row.opt(name);
    }
    private static void nullableString(JSONObject row, String name) throws IOException {
        if (!row.has(name) || !row.isNull(name) && !(row.opt(name) instanceof String)) throw bad("诊断字段缺失或类型无效：" + name);
    }
    private static void nullableUuid(JSONObject row, String name) throws IOException {
        nullableString(row, name);
        if (!row.isNull(name) && !string(row, name).matches(UUID)) throw bad("诊断基线标识无效");
    }
    private static void integer(JSONObject row, String name) throws IOException {
        Object raw = row.opt(name);
        if (!(raw instanceof Number)) throw bad("诊断数值缺失：" + name);
        double number = ((Number) raw).doubleValue();
        if (!Double.isFinite(number) || number < 0 || number > 9007199254740991L || number != Math.rint(number)) throw bad("诊断数值无效：" + name);
    }
    private static void timestamp(JSONObject row, String name, boolean nullable) throws IOException {
        if (nullable) { nullableString(row, name); if (row.isNull(name)) return; }
        String value = string(row, name);
        try {
            if (!value.matches("(?!0000)[0-9]{4}-[0-9]{2}-[0-9]{2}T[0-9]{2}:[0-9]{2}:[0-9]{2}(?:\\.[0-9]{1,9})?Z")) throw bad("诊断时间格式无效：" + name);
            OffsetDateTime.parse(value);
        } catch (RuntimeException invalid) { throw bad("诊断时间无效：" + name); }
    }
    private static boolean oneOf(String value, String... options) { for (String option : options) if (option.equals(value)) return true; return false; }
    private static int utf8(String value) { return value.getBytes(StandardCharsets.UTF_8).length; }
    static void interrupted() throws InterruptedException { if (Thread.currentThread().isInterrupted()) throw new InterruptedException("诊断资料读取已取消"); }
    private static IOException bad(String message) { return new IOException(message); }
}
