package xyz.haoduoyu.personal.offline;

import java.time.LocalDate;
import java.time.YearMonth;
import java.time.temporal.IsoFields;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.json.JSONObject;

/** Keeps the website's per-copy UUID semantics while presenting one row per repeat. */
public final class FutureTodoTimes {
    public static final int MAX_TIMES = 7;
    private static final Pattern COUNTED = Pattern.compile(
            "(每周|一周|每个?礼拜|一个?礼拜|每个?星期|一个?星期|每个?月|一个?月)"
            + "\\s*([1-7一两二三四五六七])\\s*(?:次|回|遍)");
    private static final String COUNT_DIGITS = "一两三四五六七";

    public static final class Counted {
        public final String text, repeat;
        public final int times;
        private Counted(String text, String repeat, int times) {
            this.text = text;
            this.repeat = repeat;
            this.times = times;
        }
    }

    public static Counted read(String sentence) {
        Matcher match = COUNTED.matcher(sentence);
        if (!match.find()) return null;
        String span = match.group(1), digit = match.group(2);
        int times = "二".equals(digit) ? 2 : COUNT_DIGITS.indexOf(digit) + 1;
        if (times == 0) times = Integer.parseInt(digit);
        String text = (sentence.substring(0, match.start()) + (span.startsWith("每") ? span : "")
                + sentence.substring(match.end())).replaceAll("\\s+", " ")
                .replaceAll("^[\\s,，.。、;；:：!！~～-]+|[\\s,，.。、;；:：!！~～-]+$", "");
        return new Counted(text.isEmpty() ? sentence : text, span.contains("月") ? "month" : "week", times);
    }

    public static String period(String repeat, LocalDate date) {
        if ("week".equals(repeat))
            return String.format(Locale.ROOT, "%04d-W%02d", date.get(IsoFields.WEEK_BASED_YEAR), date.get(IsoFields.WEEK_OF_WEEK_BASED_YEAR));
        return YearMonth.from(date).toString();
    }

    static boolean validPeriod(String value) {
        if (value.matches("[0-9]{4}-W[0-9]{2}")) {
            int year = Integer.parseInt(value.substring(0, 4));
            int week = Integer.parseInt(value.substring(6));
            return year > 0 && week >= 1 && week <= LocalDate.of(year, 12, 28).get(IsoFields.WEEK_OF_WEEK_BASED_YEAR);
        }
        return value.compareTo("2000-01") >= 0 && value.matches("[0-9]{4}-(0[1-9]|1[0-2])");
    }

    static boolean fits(String period, String repeat) {
        return validPeriod(period) && ("week".equals(repeat) && period.contains("-W")
                || "month".equals(repeat) && !period.contains("-W"));
    }

    public static boolean completed(JSONObject row) {
        return row.optBoolean("completed", row.optInt("completed") == 1);
    }

    public static final class Group {
        public final String key, text, repeat, current;
        public final List<JSONObject> copies = new ArrayList<>();
        public final List<JSONObject> open = new ArrayList<>();
        public final List<JSONObject> done = new ArrayList<>();
        public final List<JSONObject> extras = new ArrayList<>();
        public boolean pending, incomplete;
        public int extra;

        private Group(String key, String text, String repeat, String current) {
            this.key = key;
            this.text = text;
            this.repeat = repeat;
            this.current = current;
        }

        public JSONObject lead() { return open.isEmpty() ? copies.get(0) : open.get(0); }
        public String interval() { return "week".equals(repeat) ? "每周" : "每月"; }
        public String span() { return "week".equals(repeat) ? "本周" : "本月"; }

        public String label() {
            int times = copies.size();
            if (!open.isEmpty()) return span() + " " + done.size() + "/" + times;
            if (extra > 0) return span() + " " + (times + extra) + "/" + times + "，多做了 " + extra + " 次";
            return span() + "做够了 " + times + "/" + times;
        }

        public boolean nudge(LocalDate today) {
            boolean weekly = "week".equals(repeat);
            int days = weekly ? 8 - today.getDayOfWeek().getValue() : today.lengthOfMonth() - today.getDayOfMonth() + 1;
            return !pending && !incomplete && !open.isEmpty() && (days <= (weekly ? 2 : 3) || open.size() >= days);
        }

        public String signature() {
            StringBuilder value = new StringBuilder(current);
            for (JSONObject row : copies) value.append('|').append(row.optString("entity_id"))
                    .append(':').append(row.optLong("version")).append(':').append(row.optString("period"));
            for (JSONObject row : extras) value.append('|').append(row.optString("entity_id"))
                    .append(':').append(row.optLong("version")).append(':').append(row.optString("period"));
            return value.append('|').append(pending).append(incomplete).toString();
        }
    }

    public static Map<String, Group> groups(JSONObject state, LocalDate today) {
        Map<String, Group> groups = new LinkedHashMap<>();
        Map<String, List<JSONObject>> singles = new HashMap<>();
        JSONObject entities = state.optJSONObject("entities");
        if (entities == null) return groups;
        java.util.Set<String> conflicts = new java.util.HashSet<>();
        org.json.JSONArray operations = state.optJSONArray("operations");
        for (int index = 0; operations != null && index < operations.length(); index++) {
            JSONObject operation = operations.optJSONObject(index);
            if (operation != null && "conflict".equals(operation.optString("status")))
                conflicts.add(operation.optString("entity_id"));
        }
        List<JSONObject> rows = new ArrayList<>();
        for (Iterator<String> keys = entities.keys(); keys.hasNext();) {
            JSONObject entry = entities.optJSONObject(keys.next());
            JSONObject row = entry == null ? null : entry.optJSONObject("local");
            if (row == null || !"unscheduled_todo".equals(row.optString("source"))) continue;
            boolean pending = entry.has("pending_transition");
            if (row.optBoolean("remote_missing") || (!pending && !row.isNull("deleted_at"))) continue;
            JSONObject schedule = FutureTodoSchedule.effective(state, row.optString("entity_id"));
            JSONObject view = JsonUtil.copy(row);
            try {
                boolean conflict = conflicts.contains(row.optString("entity_id"));
                view.put("pending", pending || conflict).put("conflict", conflict).put("schedule_known", schedule != null);
                if (schedule != null) view.put("period", schedule.optString("period"))
                        .put("recurrence", schedule.optString("recurrence"));
            } catch (org.json.JSONException invalid) {
                throw new IllegalStateException(invalid);
            }
            rows.add(view);
        }
        rows.sort(Comparator.comparing((JSONObject row) -> row.optString("created_at"))
                .thenComparing(row -> row.optString("entity_id")));
        for (JSONObject row : rows) {
            String text = LocalRepository.webTrim(row.optString("text"));
            String repeat = row.optString("recurrence"), period = row.optString("period");
            if (!fits(period, repeat)) {
                singles.computeIfAbsent(text, ignored -> new ArrayList<>()).add(row);
                continue;
            }
            String key = repeat + "|" + text;
            Group group = groups.computeIfAbsent(key, ignored -> new Group(key, text, repeat, period(repeat, today)));
            group.copies.add(row);
            group.pending |= row.optBoolean("pending");
            (period.compareTo(group.current) > 0 ? group.done : group.open).add(row);
        }
        for (Group group : groups.values()) {
            group.open.sort(Comparator.comparing(row -> row.optString("period")));
            List<JSONObject> candidates = singles.get(group.text);
            if (candidates == null) continue;
            for (JSONObject row : candidates) {
                String period = row.optString("period");
                if (!row.optBoolean("schedule_known") || row.optBoolean("conflict")) {
                    group.incomplete = true;
                } else if (!row.optBoolean("pending") && row.optString("recurrence").isEmpty()
                        && completed(row) && fits(period, group.repeat)) {
                    group.extras.add(row);
                    if (group.current.equals(period)) group.extra++;
                }
            }
        }
        return groups;
    }

    private FutureTodoTimes() { }
}
