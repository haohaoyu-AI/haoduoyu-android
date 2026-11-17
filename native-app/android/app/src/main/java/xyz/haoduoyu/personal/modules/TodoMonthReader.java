package xyz.haoduoyu.personal.modules;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.YearMonth;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/** Sequential, read-only daily API aggregation. Never an atomic server month snapshot. */
public final class TodoMonthReader {
    public static final int MAX_ROWS = 5000, MAX_BYTES = 4 * 1024 * 1024;
    public static final String NOTICE = "工作台逐日读取副本，不含本机未同步变更；逐日读取并非同一时刻快照。";
    private static final String FORMAT = "haoduoyu-todo-month-v1";
    private TodoMonthReader() { }
    public static String month(String value) {
        if (value == null || !value.matches("(?!0000)[0-9]{4}-(0[1-9]|1[0-2])")) throw new IllegalArgumentException("月份需为有效的 YYYY-MM");
        YearMonth.parse(value); return value;
    }
    public static ModuleData read(ModuleApi api, String selectedMonth) throws Exception {
        String selected = month(selectedMonth);YearMonth ym = YearMonth.parse(selected);
        JSONArray days = new JSONArray();Budget budget = new Budget();
        for (int i = 1; i <= ym.lengthOfMonth(); i++) {
            interrupted();String date = ym.atDay(i).toString();
            JSONObject raw = api.object("/api/v1/todos?date=" + date);
            interrupted();days.put(day(raw, date, budget));
        }
        JSONObject result = new JSONObject().put("format", FORMAT).put("month", selected).put("complete", true).put("days", days);
        return new ModuleData(validate(result, selected), true, NOTICE);
    }
    public static JSONObject validate(JSONObject raw, String selectedMonth) throws IOException, JSONException {
        String selected = month(selectedMonth);YearMonth ym = YearMonth.parse(selected);
        if (raw == null || !FORMAT.equals(raw.opt("format")) || !selected.equals(raw.opt("month")) || !Boolean.TRUE.equals(raw.opt("complete"))) throw bad("未取得完整月份副本");
        if (bytes(raw) > MAX_BYTES) throw bad("月份副本超过 4 MiB，保留上次完整副本");
        JSONArray input = raw.optJSONArray("days"), days = new JSONArray();
        if (input == null || input.length() != ym.lengthOfMonth()) throw bad("月份日期覆盖不完整");
        Budget budget = new Budget();
        for (int i = 0; i < input.length(); i++) days.put(day(input.optJSONObject(i), ym.atDay(i + 1).toString(), budget));
        return new JSONObject().put("format", FORMAT).put("month", selected).put("complete", true).put("days", days);
    }
    private static final class Budget { int rows;long bytes;final Set<String> ids = new HashSet<>(); }
    private static JSONObject day(JSONObject raw, String date, Budget budget) throws IOException, JSONException {
        if (raw == null || !date.equals(raw.opt("date"))) throw bad("日期响应缺失、重复或不匹配");
        budget.bytes += bytes(raw);if (budget.bytes > MAX_BYTES) throw bad("月份副本超过 4 MiB");
        String today = string(raw, "today");validDate(today);
        String mode = string(raw, "completed_mode");if (!"strike".equals(mode) && !"hide".equals(mode)) throw bad("完成显示偏好无效");
        long preferences = integer(raw, "preferences_version", 0);
        JSONArray input = raw.optJSONArray("items"), items = new JSONArray();if (input == null) throw bad("日期缺少完整待办数组");
        for (int i = 0; i < input.length(); i++) {
            if (++budget.rows > MAX_ROWS) throw bad("月份超过 5000 条待办");
            JSONObject row = input.optJSONObject(i);if (row == null) throw bad("待办记录无效");
            String id = uuid(string(row, "id"));if (!budget.ids.add(id.toLowerCase(Locale.ROOT))) throw bad("待办标识重复");
            if (!date.equals(row.opt("date"))) throw bad("待办所属日期不匹配");
            String text = string(row, "text");if (text.trim().isEmpty() || text.length() > 500 || text.indexOf(0) >= 0 || !wellFormed(text)) throw bad("待办正文无效");
            if (!(row.opt("completed") instanceof Boolean)) throw bad("完成状态必须是 Boolean");
            long version = integer(row, "version", 1);
            String created = timestamp(row, "created_at"), updated = timestamp(row, "updated_at");
            if (OffsetDateTime.parse(updated).toInstant().isBefore(OffsetDateTime.parse(created).toInstant())) throw bad("待办更新时间早于创建时间");
            if (!row.has("deleted_at") || row.opt("deleted_at") != JSONObject.NULL) throw bad("日接口含已删除或缺失删除状态的记录");
            JSONObject clean = new JSONObject().put("id", id).put("date", date).put("text", text).put("completed", row.getBoolean("completed"))
                    .put("version", version).put("created_at", created).put("updated_at", updated).put("deleted_at", JSONObject.NULL);
            if (row.has("note")) {
                String note = string(row, "note");if (note.length() > 4000 || !wellFormed(note) || note.matches("(?s).*[\\x00-\\x08\\x0b\\x0c\\x0e-\\x1f\\x7f].*")) throw bad("待办备注无效");
                clean.put("note", note);
            }
            if (row.has("template_id") || row.has("template_version") || row.has("template_active")) {
                clean.put("template_id", uuid(string(row, "template_id"))).put("template_version", integer(row, "template_version", 1));
                if (!(row.opt("template_active") instanceof Boolean)) throw bad("常用关联状态无效");clean.put("template_active", row.getBoolean("template_active"));
            }
            items.put(clean);
        }
        return new JSONObject().put("date", date).put("today", today).put("completed_mode", mode).put("preferences_version", preferences).put("items", items);
    }
    private static void interrupted() throws InterruptedException { if (Thread.currentThread().isInterrupted()) throw new InterruptedException("月份读取已取消"); }
    private static int bytes(JSONObject value) { return value.toString().getBytes(StandardCharsets.UTF_8).length; }
    private static String string(JSONObject value, String key) throws IOException { Object raw = value.opt(key);if (!(raw instanceof String)) throw bad("缺少文本字段：" + key);return (String) raw; }
    private static long integer(JSONObject value, String key, long minimum) throws IOException {
        Object raw = value.opt(key);if (!(raw instanceof Number)) throw bad("版本字段无效：" + key);
        double number = ((Number) raw).doubleValue();if (!Double.isFinite(number) || number < minimum || number > 9007199254740991L || number != Math.rint(number)) throw bad("版本字段无效：" + key);
        return ((Number) raw).longValue();
    }
    private static String uuid(String id) throws IOException { if (!id.matches("[a-fA-F0-9]{8}-[a-fA-F0-9]{4}-[1-8][a-fA-F0-9]{3}-[89abAB][a-fA-F0-9]{3}-[a-fA-F0-9]{12}")) throw bad("待办 UUID 无效");return id; }
    private static void validDate(String date) throws IOException { try { if (!date.matches("(?!0000)[0-9]{4}-[0-9]{2}-[0-9]{2}") || !LocalDate.parse(date).toString().equals(date)) throw bad("日期无效"); } catch (java.time.DateTimeException failure) { throw bad("日期无效"); } }
    private static String timestamp(JSONObject row, String key) throws IOException {
        String value = string(row, key);
        try { if (!value.matches("(?!0000)[0-9]{4}-[0-9]{2}-[0-9]{2}T[0-9]{2}:[0-9]{2}:[0-9]{2}(?:\\.[0-9]{1,9})?(?:Z|[+-][0-9]{2}:[0-9]{2})")) throw bad("时间字段无效");OffsetDateTime.parse(value); }
        catch (java.time.DateTimeException failure) { throw bad("时间字段无效"); }return value;
    }
    private static boolean wellFormed(String text) { for (int i = 0; i < text.length(); i++) { char c = text.charAt(i);if (Character.isHighSurrogate(c)) { if (++i >= text.length() || !Character.isLowSurrogate(text.charAt(i))) return false; } else if (Character.isLowSurrogate(c)) return false; }return true; }
    private static IOException bad(String message) { return new IOException(message); }
}
