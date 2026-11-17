package xyz.haoduoyu.personal.offline;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/** A complete projection only within the server's explicit date coverage. */
final class WorkbenchWindow {
    private static final String PATH = "/workbench-snapshot?window=";
    private static final ZoneId BEIJING = ZoneId.of("Asia/Shanghai");
    final JSONObject index;
    final JSONArray rows;
    final String from, to;

    private WorkbenchWindow(JSONObject index, JSONArray rows, String from, String to) {
        this.index = index;
        this.rows = rows;
        this.from = from;
        this.to = to;
    }

    static boolean historical(String date) {
        return validDate(date) && LocalDate.parse(date).isBefore(LocalDate.now(BEIJING).minusDays(59));
    }

    static boolean recentCoverage(JSONObject coverage, String scope, long now) {
        long age = now - coverage.optLong("read_at");
        LocalDate date = Instant.ofEpochMilli(now).atZone(BEIJING).toLocalDate();
        return scope.equals(coverage.optString("scope_id")) && age >= 0 && age < 15 * 60 * 1000L
                && date.toString().equals(coverage.optString("to"))
                && date.minusDays(59).toString().equals(coverage.optString("from"));
    }

    static WorkbenchWindow negotiate(SnapshotDownload.Read get, String scope, String date) throws Exception {
        try {
            return read(get, scope, date);
        } catch (ApiClient.ApiException failure) {
            if (failure.status == 404 || failure.status == 400 && "VALIDATION_ERROR".equals(failure.code)) return null;
            throw failure;
        }
    }

    static WorkbenchWindow read(SnapshotDownload.Read get, String scope, String date) throws Exception {
        if (date != null && !validDate(date)) throw new JSONException("无效的历史日期");
        JSONObject value = get.get(PATH + (date == null ? "recent" : "date&date=" + date) + "&version=2");
        check("haoduoyu-workbench-window-v1".equals(value.optString("batch_format")), "快照窗口协议不匹配");
        for (String cursor : new String[]{"next_cursor", "nextCursor", "cursor"}) {
            check(value.isNull(cursor), "窗口响应包含未验证的分页游标");
        }
        check(!value.has("has_more") || Boolean.FALSE.equals(value.opt("has_more")), "窗口响应未完整返回");
        JSONObject coverage = value.getJSONObject("coverage"), index = value.getJSONObject("index");
        String from = coverage.getString("from"), to = coverage.getString("to");
        check(coverage.length() == 2 && validDate(from) && validDate(to), "窗口日期无效");
        if (date == null) {
            LocalDate day;
            try { day = Instant.parse(index.getString("generated_at")).atZone(BEIJING).toLocalDate(); }
            catch (java.time.DateTimeException invalid) { throw new JSONException("窗口生成时间无效"); }
            check(to.equals(day.toString()) && from.equals(day.minusDays(59).toString()), "近期窗口日期与服务端生成时间不符");
        } else {
            check(date.equals(from) && date.equals(to), "历史窗口与所选日期不符");
        }
        check(Boolean.TRUE.equals(index.opt("complete")) && SyncEngine.FORMAT_V2.equals(index.optString("snapshot_format"))
                && scope.equals(index.optString("scope_id")), "快照窗口身份或协议变化");
        SyncEngine.verifyEnvelope(index, true);

        JSONArray descriptors = index.getJSONArray("entities");
        Map<String, JSONObject> expected = new HashMap<>();
        for (int i = 0; i < descriptors.length(); i++) {
            JSONObject descriptor = descriptors.getJSONObject(i);
            if (!descriptor.isNull("date")) {
                String day = descriptor.getString("date");
                check(day.compareTo(from) >= 0 && day.compareTo(to) <= 0, "清单包含窗口外记录");
            }
            expected.put(descriptor.getString("entity_id"), descriptor);
        }
        JSONObject data = value.getJSONObject("data");
        check(data.length() == SyncEngine.COLLECTIONS_V2.length, "快照正文集合不完整");
        JSONArray rows = new JSONArray();
        Set<String> seen = new HashSet<>();
        for (String collection : SyncEngine.COLLECTIONS_V2) {
            JSONArray entries = data.getJSONArray(collection);
            String previous = "";
            for (int i = 0; i < entries.length(); i++) {
                JSONObject row = entries.getJSONObject(i);
                String key = row.getString("entity_id");
                check(key.compareTo(previous) > 0 && seen.add(key) && rows.length() < 4000, "窗口正文重复或超出预算");
                previous = key;
                SyncEngine.verifyRow(row, expected.get(key));
                check(collection.equals(SyncEngine.collectionFor(row)), "窗口正文集合不匹配");
                rows.put(row);
            }
        }
        check(seen.equals(expected.keySet()), "窗口清单缺少正文");
        return new WorkbenchWindow(index, rows, from, to);
    }

    private static boolean validDate(String date) {
        try { return date != null && date.matches("(?!0000)\\d{4}-\\d{2}-\\d{2}") && date.equals(LocalDate.parse(date).toString()); }
        catch (java.time.DateTimeException invalid) { return false; }
    }

    private static void check(boolean condition, String message) throws JSONException {
        if (!condition) throw new JSONException(message);
    }
}
