package xyz.haoduoyu.personal.offline;

import java.io.IOException;
import java.time.LocalDate;
import java.util.Iterator;
import org.json.JSONArray;
import org.json.JSONObject;

/** A read-only extension for fields missing from the verified workbench window. */
public final class FutureTodoSchedule {
    private static final String CACHE = "future_schedule_details";
    private static final String SOURCE = "unscheduled_todo";
    private static final String KEY_PREFIX = SOURCE + ":";
    private static final String UUID = "[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}";
    private static final int MAX_CACHED = 4000;

    private FutureTodoSchedule() { }

    public static final String[] GROUP_NAMES = {"本周","下周","本月","下个月","不定"};

    public static int group(JSONObject detail, LocalDate today) {
        if (detail == null) return 4;
        String due = detail.optString("due_date"), period = detail.optString("period");
        String thisWeek = FutureTodoTimes.period("week",today);
        String nextWeek = FutureTodoTimes.period("week",today.plusWeeks(1));
        if (!due.isEmpty()) {
            LocalDate day=LocalDate.parse(due);
            String week=FutureTodoTimes.period("week",day);
            if (week.compareTo(thisWeek)<=0) return 0;
            if (week.equals(nextWeek)) return 1;
            return java.time.YearMonth.from(day).compareTo(java.time.YearMonth.from(today))<=0 ? 2 : 3;
        }
        if (period.isEmpty()) return 4;
        if (period.contains("W")) return period.compareTo(thisWeek)<=0 ? 0 : period.equals(nextWeek) ? 1 : 2;
        return period.compareTo(FutureTodoTimes.period("month",today))<=0 ? 2 : 3;
    }

    /** The website's 大概什么时候 choices for today; a repeating item keeps only periods its repeat fits. */
    public static String[][] periodChoices(String recurrence, LocalDate today) {
        String[][] all = {
                {GROUP_NAMES[0], FutureTodoTimes.period("week", today)},
                {GROUP_NAMES[1], FutureTodoTimes.period("week", today.plusWeeks(1))},
                {GROUP_NAMES[2], FutureTodoTimes.period("month", today)},
                {GROUP_NAMES[3], FutureTodoTimes.period("month", today.plusMonths(1))},
                {GROUP_NAMES[4], ""}};
        String repeat = recurrence == null ? "" : recurrence;
        java.util.List<String[]> fitting = new java.util.ArrayList<>();
        for (String[] choice : all) if (repeat.isEmpty() || FutureTodoTimes.fits(choice[1], repeat)) fitting.add(choice);
        return fitting.toArray(new String[0][]);
    }

    /**
     * The website's row badges: repeat, deadline countdown, or an unfinished past week or month.
     * The group heading already says 本周 / 下周 …, so stored codes such as 2026-W49 are never shown.
     */
    public static String badges(JSONObject detail, LocalDate today) {
        if (detail == null) return "";
        java.util.List<String> values = new java.util.ArrayList<>();
        String period = detail.optString("period"), repeat = detail.optString("recurrence"), due = detail.optString("due_date");
        if ("week".equals(repeat)) values.add("每周重复");
        else if ("month".equals(repeat)) values.add("每月重复");
        if (!due.isEmpty()) values.add(dueLabel(due, today));
        else if (repeat.isEmpty() && periodPast(period, today)) values.add(period.contains("-W") ? "上周没做完" : "上个月没做完");
        return String.join(" · ", values);
    }

    /** Same wording as the website: 12/5 截止 · 还剩 3 天, 今天截止, 12/1 截止 · 已过期 1 天. */
    public static String dueLabel(String due, LocalDate today) {
        LocalDate day;
        try { day = LocalDate.parse(due); } catch (RuntimeException invalid) { return "截止日待核对"; }
        long days = java.time.temporal.ChronoUnit.DAYS.between(today, day);
        String shown = day.getMonthValue() + "/" + day.getDayOfMonth();
        return days > 0 ? shown + " 截止 · 还剩 " + days + " 天" : days == 0 ? "今天截止" : shown + " 截止 · 已过期 " + (-days) + " 天";
    }

    /** 排期详情 in words: the rough time with its real days, the repeat and the deadline. */
    public static String describe(JSONObject detail, LocalDate today) {
        String period = detail.optString("period"), repeat = detail.optString("recurrence"), due = detail.optString("due_date");
        String when = GROUP_NAMES[4];
        if (FutureTodoTimes.validPeriod(period)) {
            String name = "";
            for (String[] choice : periodChoices("", today)) if (choice[1].equals(period)) name = choice[0];
            String span = span(period);
            when = name.isEmpty() ? span : name + "（" + span + "）";
            if (repeat.isEmpty() && due.isEmpty() && periodPast(period, today)) when += " · " + (period.contains("-W") ? "上周没做完" : "上个月没做完");
        }
        return "大概时间：" + when + "\n重复：" + ("week".equals(repeat) ? "每周" : "month".equals(repeat) ? "每月" : "不重复")
                + "\n截止日：" + (due.isEmpty() ? "未设" : dueLabel(due, today));
    }

    static boolean periodPast(String period, LocalDate today) {
        if (period == null || !FutureTodoTimes.validPeriod(period)) return false;
        return period.contains("-W") ? period.compareTo(FutureTodoTimes.period("week", today)) < 0
                : period.compareTo(FutureTodoTimes.period("month", today)) < 0;
    }

    private static String span(String period) {
        if (period.contains("-W")) {
            LocalDate monday = LocalDate.of(Integer.parseInt(period.substring(0, 4)), 1, 4)
                    .with(java.time.temporal.IsoFields.WEEK_OF_WEEK_BASED_YEAR, Integer.parseInt(period.substring(6)))
                    .with(java.time.DayOfWeek.MONDAY);
            LocalDate sunday = monday.plusDays(6);
            return monday.getMonthValue() + "/" + monday.getDayOfMonth() + "–" + sunday.getMonthValue() + "/" + sunday.getDayOfMonth();
        }
        return period.substring(0, 4) + " 年 " + Integer.parseInt(period.substring(5)) + " 月";
    }

    public static JSONObject cached(JSONObject state, String key) {
        JSONObject entities = state.optJSONObject("entities");
        JSONObject entry = entities == null ? null : entities.optJSONObject(key);
        if (entry != null && entry.has("pending_transition")) return null;
        return confirmed(state, key, entry);
    }

    public static JSONObject forDisplay(JSONObject state, String key) {
        JSONObject entry = state.optJSONObject("entities").optJSONObject(key);
        if (entry == null || entry.has("pending_transition")) return null;
        JSONObject baseline = cached(state, key);
        JSONObject pending = entry.optJSONObject("future_schedule_pending");
        if (pending == null) return baseline;
        JSONObject display = baseline == null ? new JSONObject() : JsonUtil.copy(baseline);
        try {
            for (String field : new String[]{"period", "recurrence", "due_date"})
                if (pending.has(field)) display.put(field, pending.getString(field));
        } catch (org.json.JSONException invalid) {
            return baseline;
        }
        return display;
    }

    static JSONObject effective(JSONObject state, String key) {
        JSONObject entities = state.optJSONObject("entities");
        JSONObject entry = entities == null ? null : entities.optJSONObject(key);
        if (entry == null) return null;
        JSONObject intended = entry.optJSONObject("future_schedule_pending");
        if (intended != null) return intended;
        if (entry.isNull("server")) return new JSONObject();
        return confirmed(state, key, entry);
    }

    static JSONObject confirmed(JSONObject state, String key, JSONObject entry) {
        JSONObject record = entry == null ? null : entry.optJSONObject("server");
        JSONObject cache = state.optJSONObject("todo_features_v1");
        JSONObject rows = cache == null ? null : cache.optJSONObject(CACHE);
        JSONObject value = rows == null ? null : rows.optJSONObject(key);
        if (record == null || value == null || !record.isNull("deleted_at")
                || value.optLong("version", -1) != record.optLong("version", -2)
                || !value.optString("scope").equals(state.optString("scope_id"))) return null;
        return value;
    }

    public static JSONObject refresh(LocalRepository repository, ApiClient api, String key) throws Exception {
        JSONObject workspace = repository.workspace();
        String scope = workspace.optString("scope_id");
        JSONObject baseline = repository.confirmed(key);
        if (!"public".equals(workspace.optString("mode")) || !ApiClient.ORIGIN.equals(workspace.optString("origin"))
                || !scope.matches("[a-f0-9]{64}") || !validBaseline(key, baseline))
            throw new IOException("待办尚未与工作台核对");
        String sourceId = baseline.getString("source_id");
        if (!ApiClient.isPublicBusiness(api.me()) || !scope.equals(WorkbenchScope.readId(api)))
            throw new IOException("工作台范围已变化，未读取排期");
        JSONObject raw = api.object("GET", ApiClient.PREFIX + "/unscheduled-todos/" + sourceId, null);
        JSONObject detail = verifiedDetail(baseline, raw).put("scope", scope);
        if (!scope.equals(WorkbenchScope.readId(api))) throw new IOException("工作台范围已变化，未保存排期");
        synchronized (repository) {
            if (!scope.equals(repository.workspace().optString("scope_id"))
                    || !JsonUtil.equal(baseline, repository.confirmed(key)))
                throw new IOException("待办版本已变化，未保存旧排期");
            repository.mutateTodoFeatures(features -> save(features, key, detail));
        }
        return detail;
    }

    public static String missingDetails(JSONObject state) {
        StringBuilder keys = new StringBuilder(state.optString("scope_id"));
        JSONObject entities = state.optJSONObject("entities");
        if (entities == null) return "";
        java.util.List<String> missing = new java.util.ArrayList<>();
        for (Iterator<String> it = entities.keys(); it.hasNext();) {
            String key = it.next();
            JSONObject entry = entities.optJSONObject(key);
            JSONObject row = entry == null ? null : entry.optJSONObject("server");
            if (validBaseline(key, row) && effective(state, key) == null)
                missing.add(key + ":" + row.optLong("version"));
        }
        if (missing.isEmpty()) return "";
        java.util.Collections.sort(missing);
        for (String item : missing) keys.append('|').append(item);
        return keys.toString();
    }

    /** A scoped list hydrates only rows whose UUID, version and content match the verified snapshot. */
    public static void refreshAll(LocalRepository repository, ApiClient api) throws Exception {
        JSONObject workspace = repository.workspace();
        String scope = workspace.optString("scope_id");
        if (!"public".equals(workspace.optString("mode")) || !ApiClient.ORIGIN.equals(workspace.optString("origin"))
                || !scope.matches("[a-f0-9]{64}") || !ApiClient.isPublicBusiness(api.me())
                || !scope.equals(WorkbenchScope.readId(api)))
            throw new IOException("工作台范围未核对，保留现有排期");
        JSONArray raw = api.object("GET", ApiClient.PREFIX + "/unscheduled-todos", null).getJSONArray("items");
        if (raw.length() > MAX_CACHED) throw new IOException("未来待办超出读取上限");
        JSONObject rows = new JSONObject(), seen = new JSONObject();
        for (int index = 0; index < raw.length(); index++) {
            JSONObject item = raw.getJSONObject(index);
            String id = item.getString("id");
            if (!id.matches(UUID) || seen.has(id)) throw new IOException("未来待办标识不一致");
            seen.put(id, true);
            rows.put(KEY_PREFIX + id, item);
        }
        if (!scope.equals(WorkbenchScope.readId(api))) throw new IOException("工作台范围已变化，保留现有排期");
        synchronized (repository) {
            if (!scope.equals(repository.workspace().optString("scope_id")))
                throw new IOException("工作台范围已变化，保留现有排期");
            JSONObject confirmed = new JSONObject();
            for (Iterator<String> it = rows.keys(); it.hasNext();) {
                String key = it.next();
                JSONObject baseline = repository.confirmed(key);
                if (!validBaseline(key, baseline)) continue;
                try {
                    confirmed.put(key, verifiedDetail(baseline, rows.getJSONObject(key)).put("scope", scope));
                } catch (IOException invalid) {
                    // A concurrently edited row remains unknown until a later canonical refresh.
                }
            }
            repository.mutateTodoFeatures(features -> {
                for (Iterator<String> it = confirmed.keys(); it.hasNext();) {
                    String key = it.next();
                    save(features, key, confirmed.getJSONObject(key));
                }
            });
        }
    }

    static void save(JSONObject features, String key, JSONObject detail) throws Exception {
        JSONObject rows = features.optJSONObject(CACHE);
        if (rows == null) rows = new JSONObject();
        rows.remove(key);
        if (rows.length() >= MAX_CACHED) {
            Iterator<String> keys = rows.keys();
            if (keys.hasNext()) rows.remove(keys.next());
        }
        rows.put(key, detail);
        features.put(CACHE, rows);
    }

    private static boolean validBaseline(String key, JSONObject row) {
        return row != null && SOURCE.equals(row.optString("source")) && row.isNull("deleted_at")
                && row.optString("source_id").matches(UUID)
                && key.equals(KEY_PREFIX + row.optString("source_id")) && key.equals(row.optString("entity_id"));
    }

    static JSONObject verifiedDetail(JSONObject baseline, JSONObject raw) throws Exception {
        Object rawVersion = raw.opt("version");
        if (!baseline.getString("source_id").equals(raw.optString("id"))
                || !(rawVersion instanceof Number)
                || ((Number) rawVersion).doubleValue() != baseline.getLong("version")
                || !raw.has("deleted_at") || !raw.isNull("deleted_at")
                || !baseline.getString("text").equals(raw.optString("text"))
                || !(raw.opt("completed") instanceof Boolean || raw.opt("completed") instanceof Number)
                || FutureTodoTimes.completed(baseline) != FutureTodoTimes.completed(raw))
            throw new IOException("网页版待办已变化，请同步后再读取排期");
        String period = optional(raw, "period", 8);
        String recurrence = optional(raw, "recurrence", 5);
        String due = optional(raw, "due_date", 10);
        if (!period.isEmpty() && !FutureTodoTimes.validPeriod(period)
                || !recurrence.isEmpty() && !FutureTodoTimes.fits(period, recurrence))
            throw new IOException("网页版排期格式无法核对");
        if (!due.isEmpty()) try {
            if (!due.matches("(?!0000)[0-9]{4}-[0-9]{2}-[0-9]{2}") || !due.equals(LocalDate.parse(due).toString()))
                throw new IllegalArgumentException("日期格式无效");
        } catch (RuntimeException invalid) {
            throw new IOException("网页版截止日格式无法核对");
        }
        return new JSONObject().put("version", baseline.getLong("version")).put("period", period)
                .put("recurrence", recurrence).put("due_date", due).put("note", optional(raw, "note", 4000));
    }

    private static String optional(JSONObject raw, String key, int maxLength) throws IOException {
        if (raw.isNull(key)) return "";
        Object value = raw.opt(key);
        if (!(value instanceof String) || ((String) value).length() > maxLength)
            throw new IOException("网页版排期字段格式无法核对");
        return (String) value;
    }
}
