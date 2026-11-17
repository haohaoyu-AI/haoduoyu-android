package xyz.haoduoyu.personal.modules;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.YearMonth;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.json.JSONArray;
import org.json.JSONObject;
import xyz.haoduoyu.personal.offline.JsonUtil;
import xyz.haoduoyu.personal.offline.LocalRepository;

/** A read-only month projected from one detached device snapshot, never a server response. */
public final class LocalTodoMonthReader {
    public static final String FORMAT = "haoduoyu-local-todo-month-v1";
    public static final String NOTICE = "本机待办月历，包含尚未同步的编辑、完成和排期；整月来自同一份本机快照，无需联网。";
    public static final int MAX_ROWS = 5000, MAX_BYTES = 4 * 1024 * 1024;
    private LocalTodoMonthReader() { }

    public static ModuleData read(LocalRepository repository, String month) throws Exception {
        if (repository == null) throw new IllegalArgumentException("Local repository required");
        TodoMonthReader.month(month);
        interrupted();
        // The sole repository read: every day, completion and transition status uses this generation.
        JSONObject snapshot = repository.snapshot();
        return new ModuleData(project(snapshot, month), true, NOTICE);
    }

    public static JSONObject project(JSONObject snapshot, String month) throws Exception {
        String selected = TodoMonthReader.month(month);YearMonth ym = YearMonth.parse(selected);
        if (snapshot == null || snapshot.optJSONObject("entities") == null || snapshot.optJSONArray("operations") == null)
            throw bad("本机待办快照不可读，原资料保留");
        JSONObject entities = snapshot.getJSONObject("entities");
        Map<String, JSONObject> transitions = transitions(snapshot.getJSONArray("operations"));
        JSONArray days = new JSONArray();
        for (int d = 1; d <= ym.lengthOfMonth(); d++) days.put(new JSONObject().put("date", ym.atDay(d).toString()).put("items", new JSONArray()));
        Budget budget = new Budget();
        for (String key : JsonUtil.keys(entities)) {
            interrupted();
            JSONObject entry = entities.optJSONObject(key), row = entry == null ? null : entry.optJSONObject("local");
            if (row == null) throw bad("本机实体不可读，未计算不完整月份");
            if (!"todo".equals(row.opt("source")) || entry.has("transition_archive_source")) continue;
            Object dateValue = row.opt("date");
            if (!(dateValue instanceof String)) throw bad("本机待办日期无效");
            String date = (String) dateValue;
            validDate(date);
            if (!date.startsWith(selected + "-")) continue;
            if (deleted(row) || optionalBool(entry, "local_only_deleted") || optionalBool(row, "remote_missing")) continue;
            if (!key.equals(row.opt("entity_id"))) throw bad("本机待办标识不一致");
            JSONObject item = new JSONObject().put("entity_id", row.get("entity_id")).put("date", date)
                    .put("text", row.get("text")).put("completed", completion(row.opt("completed")))
                    .put("local_version", row.get("version")).put("local_unsynced", entry.get("dirty"))
                    .put("local_retained", optionalBool(entry, "local_only_retained"))
                    .put("created_at", row.get("created_at")).put("updated_at", row.get("updated_at"));
            if (row.has("note")) item.put("note", row.get("note"));
            if (entry.has("transition_source")) {
                String sourceKey = string(entry, "transition_source");
                JSONObject sourceEntry = entities.optJSONObject(sourceKey);
                JSONObject pending = sourceEntry == null ? null : sourceEntry.optJSONObject("pending_transition");
                String action = "unknown", status = "unknown";
                if (pending != null && key.equals(pending.opt("target_key")) && date.equals(pending.opt("date"))) {
                    action = string(pending, "action");
                    JSONObject operation = transitions.get(string(pending, "op_id"));
                    if (operation != null && sourceKey.equals(operation.opt("entity_id")) && action.equals(operation.opt("action"))
                            && operation.optJSONObject("payload") != null && key.equals(operation.getJSONObject("payload").opt("target_key")))
                        status = string(operation, "status");
                }
                // Display-only metadata, without an operation ID, wire request or upload authority.
                item.put("local_transition", new JSONObject().put("source_entity_id", sourceKey).put("action", action).put("status", status));
            }
            JSONObject clean = item(item, date, budget);
            days.getJSONObject(LocalDate.parse(date).getDayOfMonth() - 1).getJSONArray("items").put(clean);
        }
        return validate(new JSONObject().put("format", FORMAT).put("local_only", true).put("complete", true)
                .put("month", selected).put("days", days), selected);
    }

    public static JSONObject validate(JSONObject raw, String month) throws Exception {
        String selected = TodoMonthReader.month(month);YearMonth ym = YearMonth.parse(selected);
        if (raw == null || !FORMAT.equals(raw.opt("format")) || !Boolean.TRUE.equals(raw.opt("local_only"))
                || !Boolean.TRUE.equals(raw.opt("complete")) || !selected.equals(raw.opt("month")))
            throw bad("未取得完整本机月份，不会代用在线缓存");
        if (bytes(raw) > MAX_BYTES) throw bad("本机月份超过 4 MiB，原资料保留");
        JSONArray input = raw.optJSONArray("days"), days = new JSONArray();
        if (input == null || input.length() != ym.lengthOfMonth()) throw bad("本机月份日期覆盖不完整");
        Budget budget = new Budget();
        for (int d = 0; d < input.length(); d++) {
            interrupted();String date = ym.atDay(d + 1).toString();JSONObject day = input.optJSONObject(d);
            if (day == null || !date.equals(day.opt("date")) || day.optJSONArray("items") == null) throw bad("本机月份日期缺失或不匹配");
            JSONArray rows = day.getJSONArray("items"), items = new JSONArray();
            for (int r = 0; r < rows.length(); r++) {interrupted();items.put(item(rows.optJSONObject(r), date, budget));}
            days.put(new JSONObject().put("date", date).put("items", items));
        }
        return new JSONObject().put("format", FORMAT).put("local_only", true).put("complete", true).put("month", selected).put("days", days);
    }

    private static final class Budget {int rows;long bytes;final Set<String> ids = new HashSet<>();}
    private static JSONObject item(JSONObject raw, String date, Budget budget) throws Exception {
        if (++budget.rows > MAX_ROWS) throw bad("本机月份超过 5000 条待办，未显示部分结果");
        if (raw == null || !date.equals(raw.opt("date"))) throw bad("本机待办所属日期不匹配");
        String key = entity(string(raw, "entity_id"), "todo:");
        if (!budget.ids.add(key.toLowerCase(Locale.ROOT))) throw bad("本机待办标识重复");
        String text = plain(string(raw, "text"), 500);
        if (text.trim().isEmpty()) throw bad("本机待办正文为空");
        boolean complete = bool(raw, "completed"), unsynced = bool(raw, "local_unsynced"), retained = bool(raw, "local_retained");
        long version = integer(raw, "local_version");
        String created = timestamp(raw, "created_at"), updated = timestamp(raw, "updated_at");
        if (OffsetDateTime.parse(updated).toInstant().isBefore(OffsetDateTime.parse(created).toInstant())) throw bad("本机待办更新时间早于创建时间");
        JSONObject clean = new JSONObject().put("entity_id", key).put("date", date).put("text", text).put("completed", complete)
                .put("local_version", version).put("local_unsynced", unsynced).put("local_retained", retained)
                .put("created_at", created).put("updated_at", updated);
        if (raw.has("note")) clean.put("note", plain(string(raw, "note"), 4000));
        if (raw.has("local_transition")) {
            JSONObject transition = raw.optJSONObject("local_transition");if (transition == null) throw bad("本机排期状态无效");
            String source = entity(string(transition, "source_entity_id"), "unscheduled_todo:");
            if (!source.substring("unscheduled_todo:".length()).equalsIgnoreCase(key.substring("todo:".length()))) throw bad("本机排期来源不匹配");
            String action = string(transition, "action"), status = string(transition, "status");
            if (!oneOf(action, "move", "complete_today", "unknown") || !oneOf(status, "queued", "frozen", "conflict", "unknown")) throw bad("本机排期状态无效");
            clean.put("local_transition", new JSONObject().put("source_entity_id", source).put("action", action).put("status", status));
        }
        budget.bytes += bytes(clean);if (budget.bytes > MAX_BYTES) throw bad("本机月份超过 4 MiB，未显示部分结果");
        return clean;
    }
    private static Map<String, JSONObject> transitions(JSONArray operations) throws Exception {
        if (operations.length() > 10000) throw bad("本机排期队列超过安全范围");
        Map<String, JSONObject> states = new HashMap<>();
        for (int i = 0; i < operations.length(); i++) {
            interrupted();JSONObject operation = operations.optJSONObject(i);
            if (operation != null && oneOf(operation.optString("action"), "move", "complete_today")) {
                String id = string(operation, "op_id"), status = string(operation, "status");
                if (!oneOf(status, "queued", "frozen", "conflict") || states.put(id, operation) != null) throw bad("本机排期队列状态无效");
            }
        }
        return states;
    }
    private static boolean deleted(JSONObject row) throws IOException {
        if (!row.has("deleted_at")) throw bad("本机待办删除状态缺失");
        if (!row.isNull("deleted_at")) {timestamp(row, "deleted_at");return true;}
        if (row.has("deleted") && !(row.opt("deleted") instanceof Boolean)) throw bad("本机删除状态无效");
        return row.optBoolean("deleted");
    }
    private static boolean completion(Object value) throws IOException {
        if (value instanceof Boolean) return (Boolean) value;
        if (value instanceof Number && (((Number) value).doubleValue() == 0 || ((Number) value).doubleValue() == 1)) return ((Number) value).doubleValue() == 1;
        throw bad("本机完成状态无效");
    }
    private static boolean optionalBool(JSONObject row, String key) throws IOException {return row.has(key) && bool(row, key);}
    private static boolean bool(JSONObject row, String key) throws IOException {if (!(row.opt(key) instanceof Boolean)) throw bad("本机状态必须为 Boolean：" + key);return (Boolean) row.opt(key);}
    private static String string(JSONObject row, String key) throws IOException {if (!(row.opt(key) instanceof String)) throw bad("本机文本字段无效：" + key);return (String) row.opt(key);}
    private static long integer(JSONObject row, String key) throws IOException {
        Object raw = row.opt(key);if (!(raw instanceof Number)) throw bad("本机版本无效");
        double value = ((Number) raw).doubleValue();
        if (!Double.isFinite(value) || value < 0 || value > 9007199254740991L || value != Math.rint(value)) throw bad("本机版本无效");
        return ((Number) raw).longValue();
    }
    private static String entity(String value, String prefix) throws IOException {
        if (!value.startsWith(prefix) || !value.substring(prefix.length()).matches("[a-fA-F0-9]{8}-[a-fA-F0-9]{4}-[1-8][a-fA-F0-9]{3}-[89abAB][a-fA-F0-9]{3}-[a-fA-F0-9]{12}")) throw bad("本机待办标识无效");return value;
    }
    private static String plain(String value, int max) throws IOException {
        if (value.length() > max) throw bad("本机待办文本超过安全长度");
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (c < 0x20 && c != '\n' && c != '\r' && c != '\t' || c == 0x7f) throw bad("本机待办含控制字符");
            if (Character.isHighSurrogate(c)) {if (++i >= value.length() || !Character.isLowSurrogate(value.charAt(i))) throw bad("本机待办文本编码不完整");}
            else if (Character.isLowSurrogate(c)) throw bad("本机待办文本编码不完整");
        }
        return value;
    }
    private static String timestamp(JSONObject row, String key) throws IOException {
        String value = string(row, key);
        try {if (!value.matches("(?!0000)[0-9]{4}-[0-9]{2}-[0-9]{2}T[0-9]{2}:[0-9]{2}:[0-9]{2}(?:\\.[0-9]{1,9})?(?:Z|[+-][0-9]{2}:[0-9]{2})")) throw bad("本机时间字段无效");OffsetDateTime.parse(value);}
        catch (java.time.DateTimeException invalid) {throw bad("本机时间字段无效");}return value;
    }
    private static void validDate(String date) throws IOException {
        try {if (!date.matches("(?!0000)[0-9]{4}-[0-9]{2}-[0-9]{2}") || !LocalDate.parse(date).toString().equals(date)) throw bad("本机日期无效");}
        catch (java.time.DateTimeException invalid) {throw bad("本机日期无效");}
    }
    private static boolean oneOf(String value, String... options) {for (String option : options) if (option.equals(value)) return true;return false;}
    private static int bytes(JSONObject value) {return value.toString().getBytes(StandardCharsets.UTF_8).length;}
    private static void interrupted() throws InterruptedException {if (Thread.currentThread().isInterrupted()) throw new InterruptedException("本机月份读取已取消");}
    private static IOException bad(String message) {return new IOException(message);}
}
