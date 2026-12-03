package xyz.haoduoyu.personal.modules;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Publication-time points and trailing seven-day medians from recorded article observations. */
final class ReviewTrends {
    private static final List<String> UNPUBLISHED = Arrays.asList("draft", "drafting", "illustrated", "draft_saved",
            "scheduled", "pending", "failed", "unpublished", "deleted", "retracted", "unmatched");

    static final class Point {
        final LocalDate date;
        final String id, title;
        final Double reads, ctr;
        final double dayFraction;
        final boolean provisional;

        Point(JSONObject row, LocalDate date, Long time, JSONObject sample, long now, LocalDate today) {
            this.date = date;
            id = row.optString("id");
            title = row.optString("title");
            dayFraction = time == null ? .5 : Math.floorMod(time + 8 * 3600000L, 86400000L) / 86400000d;
            reads = metric(sample, "reads", Double.MAX_VALUE);
            ctr = metric(sample, "ctr", 100);
            Double age = metric(sample, "age_hours", Double.MAX_VALUE);
            provisional = time != null && now - time < 86400000L || age != null && age < 24
                    || time == null && age == null && !date.isBefore(today.minusDays(1));
        }
    }

    static final class Day {
        final LocalDate date;
        final Double reads, ctr;
        Day(LocalDate date, List<Double> readings, List<Double> rates) {
            this.date = date;
            reads = readings.size() >= 3 ? ReviewMetrics.median(readings) : null;
            ctr = rates.size() >= 3 ? ReviewMetrics.median(rates) : null;
        }
    }

    final List<Point> points = new ArrayList<>();
    final List<Day> days = new ArrayList<>();
    LocalDate plotStart;
    final LocalDate end;
    Double hit, ctrGuide;
    boolean priorGuide;

    ReviewTrends(JSONArray articles, JSONArray snapshots, LocalDate start, LocalDate end, String nowIso) throws JSONException {
        this.end = end;
        long now = ReviewMetrics.instant(nowIso);
        LocalDate today = LocalDate.parse(ReviewMetrics.day(nowIso));
        long length = end.toEpochDay() - start.toEpochDay() + 1;
        LocalDate earliest = start.minusDays(Math.max(6, length));
        Map<String, JSONArray> byArticle = new HashMap<>();
        for (int i = 0; snapshots != null && i < snapshots.length(); i++) {
            JSONObject sample = snapshots.getJSONObject(i);
            byArticle.computeIfAbsent(sample.optString("article_id"), key -> new JSONArray()).put(sample);
        }
        Map<LocalDate, List<Point>> byDate = new HashMap<>();
        List<Double> previousCtr = new ArrayList<>(), currentCtr = new ArrayList<>();
        for (int i = 0; i < articles.length(); i++) {
            JSONObject row = articles.getJSONObject(i);
            String state = row.optString("status");
            if (!row.isNull("publish_status")) state = row.optString("publish_status");
            if (!row.isNull("publication_status")) state = row.optString("publication_status");
            String published = row.optString("published_at");
            String day = ReviewMetrics.day(published);
            if (day.isEmpty() || UNPUBLISHED.contains(state)) continue;
            LocalDate date = LocalDate.parse(day);
            Long time = ReviewMetrics.instant(published);
            if (date.isBefore(earliest) || date.isAfter(end) || time != null && time > now) continue;
            JSONObject basis = row.optJSONObject("verdict_basis");
            if (hit == null) hit = metric(basis, "high_threshold", Double.MAX_VALUE);
            JSONArray eligible = new JSONArray();
            JSONArray own = byArticle.get(row.optString("id"));
            for (int j = 0; own != null && j < own.length(); j++) {
                JSONObject sample = own.getJSONObject(j);
                String collected = ReviewMetrics.day(sample.optString("snapshot_date"));
                Double age = metric(sample, "age_hours", Double.MAX_VALUE);
                if (collected.compareTo(day) >= 0 && collected.compareTo(today.toString()) <= 0
                        && (time == null || age == null || age <= (now - time) / 3600000d + 1)) eligible.put(sample);
            }
            Point point = new Point(row, date, time, ReviewMetrics.select24hSnapshot(eligible, null), now, today);
            byDate.computeIfAbsent(date, key -> new ArrayList<>()).add(point);
            if (date.isBefore(start)) {
                if (point.ctr != null && !date.isBefore(start.minusDays(length))) previousCtr.add(point.ctr);
            } else {
                points.add(point);
                if (point.ctr != null) currentCtr.add(point.ctr);
            }
        }
        points.sort(Comparator.comparing((Point p) -> p.date).thenComparingDouble(p -> p.dayFraction));
        plotStart = points.isEmpty() ? start : points.get(0).date;
        priorGuide = !previousCtr.isEmpty();
        ctrGuide = ReviewMetrics.median(priorGuide ? previousCtr : currentCtr);
        for (LocalDate date = plotStart; !date.isAfter(end); date = date.plusDays(1)) {
            List<Double> readings = new ArrayList<>(), rates = new ArrayList<>();
            for (int back = 0; back < 7; back++) {
                List<Point> group = byDate.get(date.minusDays(back));
                if (group == null) continue;
                for (Point point : group) {
                    if (point.reads != null) readings.add(point.reads);
                    if (point.ctr != null) rates.add(point.ctr);
                }
            }
            days.add(new Day(date, readings, rates));
        }
    }

    private static Double metric(JSONObject record, String key, double maximum) {
        Double value = record == null ? null : ReviewMetrics.finiteNumber(record.opt(key));
        return value != null && value >= 0 && value <= maximum ? value : null;
    }
}
