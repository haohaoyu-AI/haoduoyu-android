package xyz.haoduoyu.personal.modules;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.text.DecimalFormat;
import java.text.DecimalFormatSymbols;
import java.time.DateTimeException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Pure port of the current browser's review-overview-metrics, review-list-observation,
 * review-list-metrics and shared enrichArticles functions. No transport, storage or hash mutation.
 * Rates are percentage values: 5 is 5%, not .05. A missing metric remains JSON null.
 */
public final class ReviewMetrics {
    private static final ZoneId SHANGHAI = ZoneId.of("Asia/Shanghai");
    private static final Pattern DATE = Pattern.compile("\\d{4}-\\d{2}-\\d{2}");
    private static final Pattern INSTANT = Pattern.compile(
            "^(\\d{4}-\\d{2}-\\d{2})T(\\d{2}):(\\d{2}):(\\d{2})(?:\\.(\\d{1,9}))?(Z|[+-]\\d{2}:\\d{2})$");
    private static final String[] LIST_METRICS = {"reads", "impressions", "fan_impressions", "fan_reads",
            "ctr", "avg_read_seconds", "completion_rate"};
    private ReviewMetrics() {}

    /** Counts publication cohorts by Shanghai date and drafts by their recorded save time. */
    public static JSONObject overview(JSONObject data, String account, String range, String nowIso)
            throws JSONException {
        return overview(enrichArticles(data, account), range, nowIso, false);
    }

    static JSONObject overview(JSONArray enriched, String range, String nowIso, boolean compare)
            throws JSONException {
        Long now = instant(nowIso);
        if (now == null) throw new IllegalArgumentException("now must be an explicit ISO timestamp");
        if (range == null) range = "24h";
        LocalDate today = LocalDate.parse(day(nowIso));
        LocalDate monday = today.minusDays(today.getDayOfWeek().getValue() - 1);
        String start, end = today.toString();
        switch (range) {
            case "24h": case "this": start = monday.toString(); break;
            case "last": start = monday.minusDays(7).toString(); end = monday.minusDays(1).toString(); break;
            case "30d": start = today.minusDays(29).toString(); break;
            default: throw new IllegalArgumentException("Unknown review time range");
        }
        List<JSONObject> rows = new ArrayList<>();
        int pendingCount = 0, unmatchedCount = 0;
        List<JSONObject> previous = new ArrayList<>();
        LocalDate from = LocalDate.parse(start);
        String priorStart = from.minusDays("30d".equals(range) ? 30 : 7).toString();
        for (JSONObject row : objects(enriched)) {
            if ("unmatched".equals(row.optString("publish_status"))) {
                unmatchedCount++;
                continue;
            }
            boolean pending = "pending".equals(row.optString("publish_status"));
            String when = string(row.opt("published_at"));
            if (pending) {
                when = string(row.opt("draft_saved_at"));
                if (when.isEmpty()) when = string(row.opt("created_at"));
            }
            String publishedDay = day(when);
            if (compare && !pending && publishedDay.compareTo(priorStart) >= 0 && publishedDay.compareTo(start) < 0)
                previous.add(row);
            Long published = instant(when);
            boolean include = "24h".equals(range)
                    ? published != null && published >= now - 86400000L && published <= now
                    : !publishedDay.isEmpty() && publishedDay.compareTo(start) >= 0
                        && publishedDay.compareTo(end) <= 0
                        && ("last".equals(range) || published == null || published <= now);
            if (include) {
                if (pending) pendingCount++;
                else rows.add(row);
            }
        }
        JSONObject current = summarize(rows).put("pendingCount", pendingCount).put("unmatchedCount", unmatchedCount);
        if (compare) current.put("previous", summarize(previous)).put("start", start).put("end", end)
                .put("comparisonLabel", "30d".equals(range) ? "较前30天" : "last".equals(range) ? "较上上周" : "较上周");
        return current;
    }

    static String change(Object current, Object previous) {
        Double value = finiteNumber(current), before = finiteNumber(previous);
        if (value == null || before == null) return "—";
        if (value.doubleValue() == before.doubleValue()) return "持平";
        if (before == 0) return "—";
        double pct = (value - before) / Math.abs(before) * 100;
        if (!Double.isFinite(pct)) return "—";
        long rounded = Math.round(pct);
        return rounded == 0 ? "持平" : (rounded > 0 ? "+" : "") + rounded + "%";
    }

    private static JSONObject summarize(List<JSONObject> rows) throws JSONException {
        int hits = 0, middle = 0, flops = 0, observed = 0;
        for (JSONObject row : rows) {
            if ("爆".equals(row.optString("verdict"))) hits++;
            if ("中".equals(row.optString("verdict"))) middle++;
            if ("扑".equals(row.optString("verdict"))) flops++;
            if (row.optJSONObject("sample24h") != null) observed++;
        }
        boolean unknown = !rows.isEmpty() && hits + middle + flops == 0;
        MetricSample reads = sample(rows, "reads_24h", false, Double.POSITIVE_INFINITY);
        MetricSample ctr = sample(rows, "ctr_24h", false, 100);
        MetricSample seconds = sample(rows, "avg_read_seconds", true, Double.POSITIVE_INFINITY);
        MetricSample completion = sample(rows, "completion_24h", false, 100);
        MetricSample judged = sample(rows, "judged", false, Double.POSITIVE_INFINITY);
        return new JSONObject().put("count", rows.size()).put("observedCount", observed)
                .put("hits", nullable(unknown ? null : hits)).put("middle", nullable(unknown ? null : middle))
                .put("flops", nullable(unknown ? null : flops)).put("readsMedian", nullable(median(reads.values)))
                .put("ctrMedian", nullable(median(ctr.values))).put("avgReadSeconds", nullable(average(seconds.values)))
                .put("completion", nullable(average(completion.values)))
                .put("samples", new JSONObject().put("judged", judged.coverage()).put("readsMedian", reads.coverage())
                        .put("ctrMedian", ctr.coverage()).put("avgReadSeconds", seconds.coverage())
                        .put("completion", completion.coverage()));
    }

    /** Recomputes browser display enrichment from recorded snapshots; preserves opaque content_hash. */
    public static JSONArray enrichArticles(JSONObject data, String account) throws JSONException {
        List<JSONObject> rows = new ArrayList<>();
        JSONArray snapshots = collection(data, "snapshots");
        for (JSONObject article : objects(collection(data, "articles"))) {
            if (account != null && !account.equals(string(article.opt("account")))) continue;
            JSONObject row = copy(article), selected = select24hSnapshot(snapshots, article.opt("id"));
            row.put("sample24h", nullable(selected == null ? null : copy(selected)))
                    .put("reads_24h", nullable(nonnegative(selected == null ? null : selected.opt("reads"))))
                    .put("ctr_24h", nullable(rate(selected == null ? null : selected.opt("ctr"))))
                    .put("completion_24h", nullable(rate(selected == null ? null : selected.opt("completion_rate"))))
                    .put("applied_rules", appliedRules(article, collection(data, "playbooks")));
            rows.add(row);
        }
        Map<String, List<JSONObject>> cohorts = new HashMap<>();
        for (JSONObject row : rows) {
            String key = string(row.opt("account"));
            if (!cohorts.containsKey(key)) {
                List<JSONObject> members = new ArrayList<>();
                for (JSONObject other : rows)
                    if (key.equals(string(other.opt("account"))) && finiteNumber(other.opt("reads_24h")) != null
                            && !"pending".equals(other.optString("publish_status")) && !"unmatched".equals(other.optString("publish_status")))
                        members.add(other);
                Collections.sort(members, RECENT);
                cohorts.put(key, new ArrayList<>(members.subList(0, Math.min(30, members.size()))));
            }
            List<JSONObject> cohort = cohorts.get(key);
            List<Double> values = new ArrayList<>();
            JSONArray sampleIds = new JSONArray();
            for (JSONObject member : cohort) { values.add(finiteNumber(member.opt("reads_24h"))); sampleIds.put(member.opt("id")); }
            Collections.sort(values);
            boolean reliable = cohort.size() >= 10 && finiteNumber(row.opt("reads_24h")) != null;
            double high = cohort.size() >= 10 ? values.get((int) Math.ceil(values.size() * .8) - 1) : 1000;
            double low = cohort.size() >= 10 ? values.get((int) Math.ceil(values.size() * .3) - 1) : 100;
            Double reads = finiteNumber(row.opt("reads_24h"));
            String verdict = reads == null ? null : reliable
                    ? reads > high ? "爆" : reads <= low && reads < high ? "扑" : "中"
                    : reads >= 1000 ? "爆" : reads <= 100 ? "扑" : "中";
            row.put("verdict", nullable(verdict)).put("reliable", reliable).put("verdict_reliable", reliable)
                    .put("verdict_basis", new JSONObject().put("method", cohort.size() >= 10 ? "recent30_quantiles" : "fixed_thresholds")
                            .put("sample_count", cohort.size()).put("sample_ids", sampleIds).put("high_threshold", high)
                            .put("low_threshold", low).put("high_inclusive", cohort.size() < 10)
                            .put("low_inclusive", true).put("ties", "never_split").put("missing_reads", reads == null));
        }
        Collections.sort(rows, RECENT);
        return array(rows);
    }

    /** Recorded integer ages only: 12..72 inclusive, closest to 24, then lower age/date/id. */
    public static JSONObject select24hSnapshot(JSONArray snapshots, Object articleId) {
        List<JSONObject> candidates = new ArrayList<>();
        for (JSONObject snapshot : objects(snapshots)) {
            Double age = finiteNumber(snapshot.opt("age_hours"));
            if ((articleId == null || id(articleId).equals(id(snapshot.opt("article_id"))))
                    && age != null && age == Math.rint(age) && age >= 12 && age <= 72) candidates.add(snapshot);
        }
        Collections.sort(candidates, (a, b) -> {
            double x = finiteNumber(a.opt("age_hours")), y = finiteNumber(b.opt("age_hours"));
            int result = Double.compare(Math.abs(x - 24), Math.abs(y - 24));
            if (result == 0) result = Double.compare(x, y);
            if (result == 0) result = id(a.opt("snapshot_date")).compareTo(id(b.opt("snapshot_date")));
            return result == 0 ? id(a.opt("id")).compareTo(id(b.opt("id"))) : result;
        });
        return candidates.isEmpty() ? null : candidates.get(0);
    }

    /** List-only fallback. Long-tail observations never enter overview metrics or verdicts. */
    public static JSONObject observation(JSONObject row, JSONArray snapshots, String nowIso) throws JSONException {
        JSONObject selected = row.optJSONObject("sample24h");
        if (selected != null) return observationResult("sample", copy(selected), finiteNumber(row.opt("reads_24h")), finiteNumber(selected.opt("age_hours")));
        Long published = instant(string(row.opt("published_at")));
        List<Observation> candidates = new ArrayList<>();
        for (JSONObject snapshot : objects(snapshots)) {
            if (!id(snapshot.opt("article_id")).equals(id(row.opt("id")))) continue;
            Double explicit = finiteNumber(snapshot.opt("age_hours"));
            Long observed = instant(string(snapshot.opt("observed_at")));
            if (observed == null) observed = instant(string(snapshot.opt("snapshot_date")));
            Double computed = published != null && observed != null ? (observed - published) / 3600000.0 : null;
            Double hours = explicit != null && explicit == Math.rint(explicit) && explicit >= 0 ? explicit
                    : explicit == null ? computed : null;
            if (hours != null && hours > 72) candidates.add(new Observation(snapshot, hours, observed, nonnegative(snapshot.opt("reads"))));
        }
        Collections.sort(candidates, (a, b) -> {
            int result = Double.compare(a.hours, b.hours);
            if (result == 0) result = Long.compare(a.observed == null ? Long.MAX_VALUE : a.observed, b.observed == null ? Long.MAX_VALUE : b.observed);
            return result == 0 ? id(a.snapshot.opt("id")).compareTo(id(b.snapshot.opt("id"))) : result;
        });
        Observation first = candidates.isEmpty() ? null : candidates.get(0);
        for (Observation candidate : candidates) if (candidate.reads != null) { first = candidate; break; }
        if (first != null) return observationResult("longtail", copy(first.snapshot), first.reads, first.hours);
        Long now = instant(nowIso);
        if (published != null && now != null && now >= published && now - published < 12 * 3600000L)
            return observationResult("immature", null, null, null);
        return observationResult("missing", null, null, null);
    }

    public static String formatListMetric(JSONObject observation, String key) {
        boolean known = false;
        for (String metric : LIST_METRICS) if (metric.equals(key)) known = true;
        if (!known) return "—";
        if (observation != null && "immature".equals(observation.optString("kind")) && "reads".equals(key)) return "未满24h";
        JSONObject snapshot = observation == null ? null : observation.optJSONObject("snapshot");
        Double number = finiteNumber(snapshot == null ? null : snapshot.opt(key));
        if (number == null || number < 0) return "—";
        if ("ctr".equals(key) || "completion_rate".equals(key)) return number <= 100 ? fixed(number, 1) + "%" : "—";
        if ("avg_read_seconds".equals(key)) return reviewDuration(number);
        if (number >= 10000) return fixed(number / 10000, 1) + " 万";
        DecimalFormat format = new DecimalFormat("#,##0.#", DecimalFormatSymbols.getInstance(Locale.CHINA));
        format.setRoundingMode(java.math.RoundingMode.HALF_UP);
        // Intl.NumberFormat rounds the shortest decimal representation, unlike JS toFixed.
        if (number == 0) return format.format(number); // Preserve Intl's explicit negative zero.
        return format.format(java.math.BigDecimal.valueOf(number).setScale(1, java.math.RoundingMode.HALF_UP));
    }

    public static String reviewDuration(Object value) {
        Double number = finiteNumber(value);
        if (number == null || number < 0) return "—";
        long seconds = (long) Math.floor(number + .5);
        return seconds / 60 + "分" + String.format(Locale.ROOT, "%02d", seconds % 60) + "秒";
    }

    public static String day(String value) {
        LocalDate date = calendar(value);
        if (date != null) return value;
        Long stamp = instant(value);
        return stamp == null ? "" : Instant.ofEpochMilli(stamp).atZone(SHANGHAI).toLocalDate().toString();
    }

    public static String dateTime(String value) {
        if (calendar(value) != null) return value;
        Long stamp = instant(value);
        return stamp == null ? "" : java.time.format.DateTimeFormatter.ofPattern("uuuu-MM-dd HH:mm", Locale.ROOT)
                .format(Instant.ofEpochMilli(stamp).atZone(SHANGHAI));
    }

    public static String observationHours(Object value) {
        Double number = finiteNumber(value);
        if (number == null) return "";
        return new java.math.BigDecimal(number).setScale(4, java.math.RoundingMode.HALF_UP)
                .stripTrailingZeros().toPlainString();
    }

    public static Double finiteNumber(Object value) {
        if (!(value instanceof Number) && !(value instanceof String)) return null;
        try {
            String text = value.toString().replaceAll("^[\\x09-\\x0D \\u00A0\\u1680\\u2000-\\u200A\\u2028\\u2029\\u202F\\u205F\\u3000\\uFEFF]+|[\\x09-\\x0D \\u00A0\\u1680\\u2000-\\u200A\\u2028\\u2029\\u202F\\u205F\\u3000\\uFEFF]+$", "");
            if (text.isEmpty()) return null;
            double number;
            if (text.matches("0[xX][0-9a-fA-F]+")) number = new java.math.BigInteger(text.substring(2), 16).doubleValue();
            else if (text.matches("0[bB][01]+")) number = new java.math.BigInteger(text.substring(2), 2).doubleValue();
            else if (text.matches("0[oO][0-7]+")) number = new java.math.BigInteger(text.substring(2), 8).doubleValue();
            else {
                if (!text.matches("[+-]?(?:\\d+(?:\\.\\d*)?|\\.\\d+)(?:[eE][+-]?\\d+)?")) return null;
                number = Double.parseDouble(text);
            }
            return Double.isFinite(number) ? number : null;
        } catch (NumberFormatException error) { return null; }
    }

    static Long instant(String value) {
        if (value == null) return null;
        Matcher match = INSTANT.matcher(value);
        if (!match.matches()) return null;
        LocalDate date = calendar(match.group(1));
        int hour = Integer.parseInt(match.group(2)), minute = Integer.parseInt(match.group(3)), second = Integer.parseInt(match.group(4));
        String zone = match.group(6);
        int offsetHour = "Z".equals(zone) ? 0 : Integer.parseInt(zone.substring(1, 3));
        int offsetMinute = "Z".equals(zone) ? 0 : Integer.parseInt(zone.substring(4, 6));
        if (date == null || hour > 23 || minute > 59 || second > 59 || offsetHour > 23 || offsetMinute > 59) return null;
        int millis = match.group(5) == null ? 0 : Integer.parseInt((match.group(5) + "000").substring(0, 3));
        long offset = (offsetHour * 60L + offsetMinute) * 60000 * (zone.startsWith("-") ? -1 : 1);
        return date.atStartOfDay().toInstant(ZoneOffset.UTC).toEpochMilli() + hour * 3600000L + minute * 60000L + second * 1000L + millis - offset;
    }

    private static LocalDate calendar(String value) {
        if (value == null || !DATE.matcher(value).matches()) return null;
        try { return LocalDate.parse(value); } catch (DateTimeException error) { return null; }
    }

    private static final Comparator<JSONObject> RECENT = (a, b) -> {
        String aDate = string(a.opt("published_at")), bDate = string(b.opt("published_at"));
        int result = day(bDate).compareTo(day(aDate));
        if (result != 0) return result;
        Long aStamp = instant(aDate), bStamp = instant(bDate);
        result = aStamp != null && bStamp != null ? Long.compare(bStamp, aStamp)
                : Boolean.compare(bStamp != null, aStamp != null);
        return result == 0 ? id(a.opt("id")).compareTo(id(b.opt("id"))) : result;
    };

    private static JSONArray appliedRules(JSONObject article, JSONArray playbooks) throws JSONException {
        Double version = finiteNumber(article.opt("playbook_version_used"));
        Object specified = parsed(article.opt("applied_rule_ids"));
        if (version == null || !(specified instanceof JSONArray)) return new JSONArray();
        List<JSONObject> books = new ArrayList<>();
        for (JSONObject book : objects(playbooks))
            if (string(book.opt("account")).equals(string(article.opt("account")))
                    && version.equals(finiteNumber(book.opt("version")))) books.add(book);
        Collections.sort(books, (a, b) -> id(a.opt("id")).compareTo(id(b.opt("id"))));
        if (books.isEmpty()) return new JSONArray();
        JSONObject book = books.get(0);
        Object rules = parsed(book.isNull("rules") ? book.opt("rules_json") : book.opt("rules"));
        JSONArray result = new JSONArray();
        for (JSONObject rule : objects(list(rules))) {
            boolean included = false;
            JSONArray ids = (JSONArray) specified;
            for (int i = 0; i < ids.length(); i++) if (rule.opt("rule_id") != null && rule.opt("rule_id").equals(ids.opt(i))) included = true;
            if (included) { JSONObject normalized = copy(rule); if (normalized.isNull("status")) normalized.put("status", "candidate"); result.put(normalized); }
        }
        return result;
    }

    private static Object parsed(Object value) {
        if (!(value instanceof String)) return value;
        try { return new org.json.JSONTokener((String) value).nextValue(); } catch (JSONException error) { return null; }
    }
    private static JSONArray collection(JSONObject parent, String key) { return list(parent == null ? null : parent.opt(key)); }
    private static JSONArray list(Object value) {
        if (value instanceof JSONArray) return (JSONArray) value;
        if (value instanceof JSONObject) { JSONArray items = ((JSONObject) value).optJSONArray("items"); if (items != null) return items; }
        return new JSONArray();
    }
    private static List<JSONObject> objects(JSONArray value) {
        List<JSONObject> result = new ArrayList<>();
        if (value != null) for (int i = 0; i < value.length(); i++) { JSONObject object = value.optJSONObject(i); if (object != null) result.add(object); }
        return result;
    }
    private static JSONArray array(List<JSONObject> values) { JSONArray result = new JSONArray(); for (JSONObject value : values) result.put(value); return result; }
    private static JSONObject copy(JSONObject value) throws JSONException { return new JSONObject(value.toString()); }
    private static Object nullable(Object value) { return value == null ? JSONObject.NULL : value; }
    private static String string(Object value) { return value instanceof String ? (String) value : ""; }
    private static String id(Object value) { return value == null || value == JSONObject.NULL ? "" : String.valueOf(value); }
    private static Double nonnegative(Object value) { Double number = finiteNumber(value); return number != null && number >= 0 ? number : null; }
    private static Double rate(Object value) { Double number = nonnegative(value); return number != null && number <= 100 ? number : null; }
    private static String fixed(double number, int digits) {
        // JS toFixed operates on the actual binary value: (2.55).toFixed(1) is "2.5".
        return new java.math.BigDecimal(number).setScale(digits, java.math.RoundingMode.HALF_UP).toPlainString();
    }
    static Double median(List<Double> values) {
        if (values.isEmpty()) return null;
        List<Double> sorted = new ArrayList<>(values); Collections.sort(sorted);
        int middle = sorted.size() / 2;
        return sorted.size() % 2 == 1 ? sorted.get(middle) : (sorted.get(middle - 1) + sorted.get(middle)) / 2;
    }
    private static Double average(List<Double> values) {
        if (values.isEmpty()) return null;
        double sum = 0; for (Double value : values) sum += value;
        return sum / values.size();
    }
    private static MetricSample sample(List<JSONObject> rows, String field, boolean fromSnapshot, double maximum) {
        MetricSample result = new MetricSample();
        for (JSONObject row : rows) {
            JSONObject snapshot = row.optJSONObject("sample24h");
            Double hours = finiteNumber(snapshot == null ? null : snapshot.opt("age_hours"));
            Object raw = fromSnapshot ? snapshot == null ? null : snapshot.opt(field)
                    : "judged".equals(field) ? row.isNull("verdict") ? null : row.opt("reads_24h") : row.opt(field);
            Double value = finiteNumber(raw);
            if (value != null && value >= 0 && value <= maximum && hours != null) { result.values.add(value); result.hours.add(hours); }
        }
        return result;
    }
    private static JSONObject observationResult(String kind, JSONObject snapshot, Double reads, Double hours) throws JSONException {
        return new JSONObject().put("kind", kind).put("snapshot", nullable(snapshot)).put("reads", nullable(reads)).put("hours", nullable(hours));
    }
    private static final class MetricSample {
        final List<Double> values = new ArrayList<>(), hours = new ArrayList<>();
        JSONObject coverage() throws JSONException {
            return new JSONObject().put("count", values.size()).put("minHours", nullable(hours.isEmpty() ? null : Collections.min(hours)))
                    .put("maxHours", nullable(hours.isEmpty() ? null : Collections.max(hours)));
        }
    }
    private static final class Observation {
        final JSONObject snapshot; final double hours; final Long observed; final Double reads;
        Observation(JSONObject snapshot, double hours, Long observed, Double reads) { this.snapshot = snapshot; this.hours = hours; this.observed = observed; this.reads = reads; }
    }
}
