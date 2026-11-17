package xyz.haoduoyu.personal.modules;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;

/** A complete, independent daily read. No workbench snapshot or mutation API is used. */
public final class RemindersReader {
    private static final ZoneId BEIJING = ZoneId.of("Asia/Shanghai");
    private RemindersReader() { }

    public static ModuleData fetch(ModuleApi api, String day) throws Exception {
        requireDay(day);
        return new ModuleData(validateDay(api.object("/api/v1/work-reminders?date=" + day), day), true, "");
    }

    public static JSONObject validateDay(JSONObject payload, String day) throws JSONException {
        requireDay(day);
        if (payload == null || !day.equals(payload.opt("date"))
                || !(payload.opt("can_edit") instanceof Boolean) || !(payload.opt("items") instanceof JSONArray))
            throw new JSONException("提醒日期或响应格式不完整，未替换已有副本");
        JSONArray items = payload.getJSONArray("items");
        if (items.length() > 100) throw new JSONException("提醒响应超过完整读取上限，未替换已有副本");
        Set<String> ids = new HashSet<>();
        for (int i = 0; i < items.length(); i++) {
            JSONObject row = items.optJSONObject(i);
            if (row == null || !(row.opt("id") instanceof String)
                    || !row.getString("id").matches("[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}")
                    || !ids.add(row.getString("id").toLowerCase(Locale.ROOT))
                    || !day.equals(row.opt("date")) || !(row.opt("summary") instanceof String)
                    || row.getString("summary").getBytes(StandardCharsets.UTF_8).length > 16384
                    || !(row.opt("source_key") instanceof String)
                    || !row.getString("source_key").matches("[A-Za-z0-9_.:-]{1,100}")
                    || !Boolean.FALSE.equals(row.opt("deleted")) || !row.isNull("deleted_at")
                    || !(row.opt("can_edit") instanceof Boolean)
                    || !(row.opt("content_hash") instanceof String)
                    || !row.getString("content_hash").matches("[a-f0-9]{64}"))
                throw new JSONException("提醒条目不完整或重复，未替换已有副本");
        }
        // Unknown fields and original text are intentionally retained. The server hash is opaque.
        return new JSONObject(payload.toString());
    }

    public static JSONArray matching(JSONObject day, String query) throws JSONException {
        JSONArray matches = new JSONArray();
        String needle = query == null ? "" : query.toLowerCase(Locale.ROOT);
        JSONArray items = day.getJSONArray("items");
        for (int i = 0; i < items.length(); i++) {
            JSONObject row = items.getJSONObject(i);
            String haystack = row.getString("summary") + "\n" + row.getString("source_key") + "\n" + row.getString("date");
            if (haystack.toLowerCase(Locale.ROOT).contains(needle)) matches.put(row);
        }
        return matches;
    }

    public static String today(long now) { return Instant.ofEpochMilli(now).atZone(BEIJING).toLocalDate().toString(); }
    public static String shifted(String day, int delta) {
        requireDay(day);
        String next = LocalDate.parse(day).plusDays(delta).toString();
        requireDay(next);
        return next;
    }
    public static void requireDay(String day) {
        if (day == null || !day.matches("[0-9]{4}-[0-9]{2}-[0-9]{2}")) throw new IllegalArgumentException("请选择有效日期");
        try {
            if (!LocalDate.parse(day).toString().equals(day)) throw new IllegalArgumentException("请选择有效日期");
        } catch (java.time.DateTimeException invalid) { throw new IllegalArgumentException("请选择有效日期", invalid); }
    }
}
