package xyz.haoduoyu.personal.modules;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/** Article-list observations and medians for exactly the articles in the active filter. */
final class NativeArticleFunnel {
    private static final String[] METRICS = {"ctr", "completion_rate", "impressions"};
    private static final String[] LABELS = {"点击低", "完读低", "展现少"};
    private static final double[] RATIOS = {0.7, 0.8, 0.5};
    private final Map<String, JSONObject> observations = new HashMap<>();
    private final Double[] medians = new Double[METRICS.length];

    NativeArticleFunnel(List<JSONObject> rows, JSONArray snapshots, String now) throws JSONException {
        Map<String, JSONArray> byArticle = new HashMap<>();
        if (snapshots != null) for (int i = 0; i < snapshots.length(); i++) {
            JSONObject snapshot = snapshots.optJSONObject(i);
            if (snapshot != null) byArticle.computeIfAbsent(snapshot.optString("article_id"), id -> new JSONArray()).put(snapshot);
        }
        List<List<Double>> samples = new ArrayList<>();
        for (String metric : METRICS) samples.add(new ArrayList<>());
        for (JSONObject row : rows) {
            String id = row.optString("id");
            JSONArray own = byArticle.get(id);
            JSONObject observation = ReviewMetrics.observation(row, own, now);
            JSONObject latest = latest(own);
            if (latest != null) observation.put("latest", new JSONObject().put("snapshot", latest).put("hours", latest.opt("age_hours")));
            observations.put(id, observation);
            if (!published(row)) continue;
            for (int i = 0; i < METRICS.length; i++) {
                Double metric = value(observation, METRICS[i]);
                if (metric == null && "ctr".equals(METRICS[i])) metric = ReviewMetrics.finiteNumber(row.opt("ctr_24h"));
                if (metric != null) samples.get(i).add(metric);
            }
        }
        for (int i = 0; i < METRICS.length; i++) medians[i] = ReviewMetrics.median(samples.get(i));
    }

    JSONObject observation(JSONObject row) { return observations.get(row.optString("id")); }

    String diagnosis(JSONObject row) {
        JSONObject observation = observation(row);
        if (!published(row) || observation == null || "immature".equals(observation.optString("kind"))) return "—";
        boolean checked = false;
        List<String> weak = new ArrayList<>();
        for (int i = 0; i < METRICS.length; i++) {
            Double value = value(observation, METRICS[i]);
            if (value == null || medians[i] == null) continue;
            checked = true;
            if (value < medians[i] * RATIOS[i]) weak.add(LABELS[i]);
        }
        if (!checked) return "—";
        return weak.isEmpty() ? "正常" : String.join(" · ", weak);
    }

    private static boolean published(JSONObject row) {
        String status = row.optString("publish_status");
        return !"pending".equals(status) && !"unmatched".equals(status);
    }

    static JSONObject metricObservation(JSONObject observation, String key) {
        if (!key.equals("completion_rate") && !key.equals("avg_read_seconds")) return observation;
        JSONObject selected = observation.optJSONObject("snapshot");
        if (selected != null && ReviewMetrics.finiteNumber(selected.opt(key)) != null) return observation;
        JSONObject latest = observation.optJSONObject("latest");
        return latest == null ? observation : latest;
    }

    private static Double value(JSONObject observation, String key) {
        JSONObject snapshot = metricObservation(observation, key).optJSONObject("snapshot");
        Double value = snapshot == null ? null : ReviewMetrics.finiteNumber(snapshot.opt(key));
        if (value == null || value < 0 || (!"impressions".equals(key) && value > 100)) return null;
        return value;
    }

    private static JSONObject latest(JSONArray snapshots) {
        JSONObject best = null;
        for (int i = 0; snapshots != null && i < snapshots.length(); i++) {
            JSONObject snapshot = snapshots.optJSONObject(i);
            if (snapshot == null || (ReviewMetrics.finiteNumber(snapshot.opt("completion_rate")) == null
                    && ReviewMetrics.finiteNumber(snapshot.opt("avg_read_seconds")) == null)) continue;
            if (best == null || compareLatest(snapshot, best) > 0) best = snapshot;
        }
        return best;
    }

    private static int compareLatest(JSONObject left, JSONObject right) {
        Double a = ReviewMetrics.finiteNumber(left.opt("age_hours")), b = ReviewMetrics.finiteNumber(right.opt("age_hours"));
        int order = Double.compare(a == null ? -1 : a, b == null ? -1 : b);
        if (order == 0) order = left.optString("snapshot_date", "").compareTo(right.optString("snapshot_date", ""));
        if (order == 0) order = left.optString("id", "").compareTo(right.optString("id", ""));
        return order;
    }
}
