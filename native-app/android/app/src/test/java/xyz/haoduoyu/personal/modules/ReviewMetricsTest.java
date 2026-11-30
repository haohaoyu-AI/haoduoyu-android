package xyz.haoduoyu.personal.modules;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.Iterator;

import static org.junit.Assert.*;

/** Real browser/handler synthetic Golden plus boundary cases; no network, Android SDK or user data. */
public final class ReviewMetricsTest {
    private static final String NOW = "2026-11-04T08:00:00Z";
    private static final String ACCOUNT = "V字";

    private JSONObject contract() throws Exception {
        String path = System.getProperty("review.contract", "native-app/verification/modules-read-contracts.synthetic.json");
        JSONObject fixture = new JSONObject(new String(Files.readAllBytes(Paths.get(path)), StandardCharsets.UTF_8));
        assertTrue(fixture.getBoolean("synthetic"));
        assertFalse(fixture.getBoolean("contains_production_data"));
        assertTrue(fixture.getJSONObject("execution").getBoolean("actual_browser_pure_functions"));
        return fixture;
    }
    private JSONObject fixtureData(JSONObject fixture) throws Exception {
        JSONObject data = new JSONObject();
        JSONArray examples = fixture.getJSONArray("golden");
        for (int i = 0; i < examples.length(); i++) {
            JSONObject example = examples.getJSONObject(i);
            String label = example.getString("label");
            for (String key : new String[]{"articles", "snapshots", "reports", "playbooks"})
                if ((key + "_list").equals(label)) data.put(key, example.getJSONObject("body").getJSONObject("data").getJSONArray("items"));
        }
        assertEquals(4, data.getJSONArray("articles").length());
        return data;
    }
    private static JSONObject article(String id, String date) throws Exception {
        return new JSONObject().put("id", id).put("account", ACCOUNT).put("published_at", date).put("title", "SYNTHETIC " + id);
    }
    private static JSONObject snapshot(String id, String article, Object hours, Object reads, Object ctr) throws Exception {
        return new JSONObject().put("id", id).put("article_id", article).put("snapshot_date", "2026-11-04")
                .put("age_hours", hours == null ? JSONObject.NULL : hours).put("reads", reads == null ? JSONObject.NULL : reads)
                .put("ctr", ctr == null ? JSONObject.NULL : ctr);
    }
    private static JSONObject data(JSONArray articles, JSONArray snapshots) throws Exception {
        return new JSONObject().put("articles", articles).put("snapshots", snapshots).put("reports", new JSONArray()).put("playbooks", new JSONArray());
    }
    private static JSONObject find(JSONArray rows, String id) throws Exception {
        for (int i = 0; i < rows.length(); i++) if (id.equals(rows.getJSONObject(i).optString("id"))) return rows.getJSONObject(i);
        throw new AssertionError("Missing article " + id);
    }
    private static void equalJson(Object expected, Object actual) throws Exception { equalJson("$", expected, actual); }
    private static void equalJson(String path, Object expected, Object actual) throws Exception {
        if (expected == JSONObject.NULL || expected == null) { assertTrue(path, actual == JSONObject.NULL || actual == null); return; }
        if (expected instanceof JSONObject) {
            assertTrue(path, actual instanceof JSONObject);
            JSONObject left = (JSONObject) expected, right = (JSONObject) actual;
            assertEquals(path + " keys", left.length(), right.length());
            for (Iterator<String> keys = left.keys(); keys.hasNext();) { String key = keys.next(); assertTrue(path + "." + key, right.has(key)); equalJson(path + "." + key, left.get(key), right.get(key)); }
        } else if (expected instanceof JSONArray) {
            assertTrue(path, actual instanceof JSONArray);
            JSONArray left = (JSONArray) expected, right = (JSONArray) actual;
            assertEquals(path + " length", left.length(), right.length());
            for (int i = 0; i < left.length(); i++) equalJson(path + "[" + i + "]", left.get(i), right.get(i));
        } else if (expected instanceof Number) {
            assertTrue(path, actual instanceof Number);
            assertEquals(path, ((Number) expected).doubleValue(), ((Number) actual).doubleValue(), 1e-10);
        } else assertEquals(path, expected, actual);
    }

    @Test public void visibleOverviewMatchesActualBrowserGoldenForAllThreeRanges() throws Exception {
        JSONObject fixture = contract(), data = fixtureData(fixture);
        JSONObject expected = fixture.getJSONObject("browser_computed_golden").getJSONObject("overview");
        for (String range : new String[]{"24h", "this", "last"}) {
            JSONObject golden = expected.getJSONObject(range);
            // These historical fixtures contain only published articles.
            golden.put("pendingCount", 0).put("unmatchedCount", 0);
            equalJson(golden, ReviewMetrics.overview(data, ACCOUNT, range, NOW));
        }
        assertFalse(ReviewMetrics.overview(data, ACCOUNT, "this", NOW).has("hit_rate"));
    }

    @Test public void rollingThirtyDaysSeparatesPublishedPendingAndUnmatched() throws Exception {
        JSONArray articles = new JSONArray()
                .put(article("start", "2026-10-05T16:00:00Z"))
                .put(article("before", "2026-10-05T15:59:59Z"))
                .put(article("today", NOW))
                .put(article("future", "2026-11-04T08:00:01Z"))
                .put(article("draft", "").put("publish_status", "pending").put("created_at", NOW))
                .put(article("old-draft", NOW).put("publish_status", "pending").put("created_at", NOW)
                        .put("draft_saved_at", "2026-09-01"))
                .put(article("unknown", "2024-01-01").put("publish_status", "unmatched"));
        JSONArray snapshots = new JSONArray().put(snapshot("s1", "today", 24, 100, 1))
                .put(snapshot("s2", "draft", 24, 10000, 30)).put(snapshot("s3", "unknown", 24, 99, 2));
        JSONObject fixture = data(articles, snapshots);
        JSONObject result = ReviewMetrics.overview(fixture, ACCOUNT, "30d", NOW);
        assertEquals(2, result.getInt("count"));
        assertEquals(1, result.getInt("pendingCount"));
        assertEquals(1, result.getInt("unmatchedCount"));
        assertEquals(100, result.getInt("readsMedian"));
        JSONObject basis = find(ReviewMetrics.enrichArticles(fixture, ACCOUNT), "today").getJSONObject("verdict_basis");
        assertEquals(1, basis.getInt("sample_count"));
        assertEquals("today", basis.getJSONArray("sample_ids").getString(0));
    }

    @Test public void previousWeeksAndThirtyDaysKeepTheirOwnClosedPublicationCohorts() throws Exception {
        JSONArray articles = new JSONArray().put(article("current", NOW))
                .put(article("last1", "2026-10-26")).put(article("last2", "2026-11-01"))
                .put(article("earlier", "2026-10-19")).put(article("previous30", "2026-09-30"))
                .put(article("pending", "2026-11-01").put("publish_status", "pending"));
        JSONArray rows = ReviewMetrics.enrichArticles(data(articles, new JSONArray()), ACCOUNT);
        JSONObject week = ReviewMetrics.overview(rows, "this", NOW, true);
        assertEquals(1, week.getInt("count"));
        assertEquals(2, week.getJSONObject("previous").getInt("count"));
        assertEquals("较上周", week.getString("comparisonLabel"));
        assertEquals(1, ReviewMetrics.overview(rows, "last", NOW, true).getJSONObject("previous").getInt("count"));
        assertEquals(1, ReviewMetrics.overview(rows, "30d", NOW, true).getJSONObject("previous").getInt("count"));
        assertEquals("-50%", ReviewMetrics.change(1, 2));
        assertEquals("+25%", ReviewMetrics.change(5, 4));
        assertEquals("持平", ReviewMetrics.change(0, 0));
        assertEquals("持平", ReviewMetrics.change(1.001, 1));
        assertEquals("—", ReviewMetrics.change(12, 0));
        assertEquals("—", ReviewMetrics.change(JSONObject.NULL, 2));
    }

    @Test public void rollingMediansReachBeforeTheWindowAndSkipFutureIneligibleOrMissingSamples() throws Exception {
        JSONArray articles = new JSONArray(), snapshots = new JSONArray();
        String now = "2026-11-10T12:00:00Z";
        for (int i = 1; i <= 6; i++) articles.put(article("p" + i, "2026-11-0" + i + "T00:00:00Z"));
        articles.put(article("draft", "2026-11-03").put("publication_status", "draft_saved"));
        snapshots.put(snapshot("1", "p1", 24, 0, 4).put("snapshot_date", "2026-11-02"));
        snapshots.put(snapshot("2", "p2", 24, 20, 8).put("snapshot_date", "2026-11-03"));
        snapshots.put(snapshot("3", "p3", 24, 10, null).put("snapshot_date", "2026-11-04"));
        snapshots.put(snapshot("4", "p4", 24, 8000, 95).put("snapshot_date", "2026-11-11"));
        snapshots.put(snapshot("5", "p5", 24, 8000, 95).put("snapshot_date", "2026-11-04"));
        snapshots.put(snapshot("6", "p6", 12, 100, 0).put("snapshot_date", "2026-11-07"));
        snapshots.put(snapshot("draft", "draft", 24, 8000, 95));
        JSONArray enriched = ReviewMetrics.enrichArticles(data(articles, snapshots), ACCOUNT);
        ReviewTrends series = new ReviewTrends(enriched, snapshots, java.time.LocalDate.parse("2026-11-03"),
                java.time.LocalDate.parse("2026-11-10"), now);
        assertEquals(4, series.points.size());
        assertEquals(8, series.days.size());
        assertEquals(10, series.days.get(0).reads, 0);
        assertNull(series.days.get(0).ctr);
        assertNull(series.points.get(1).reads);
        assertNull(series.points.get(2).reads);
        assertTrue(series.points.get(3).provisional);
        assertEquals(0, series.points.get(3).ctr, 0);
        assertEquals(4, series.days.get(3).ctr, 0);
        assertNull(series.days.get(7).reads);
        assertTrue(series.priorGuide);
        assertEquals(6, series.ctrGuide, 0);
    }

    @Test public void articleEnrichmentObservationAndFormattingMatchActualBrowserGolden() throws Exception {
        JSONObject fixture = contract(), data = fixtureData(fixture);
        JSONArray rows = ReviewMetrics.enrichArticles(data, ACCOUNT);
        JSONArray golden = fixture.getJSONObject("browser_computed_golden").getJSONArray("articles");
        assertEquals(golden.length(), rows.length());
        for (int i = 0; i < golden.length(); i++) {
            JSONObject expected = golden.getJSONObject(i), row = rows.getJSONObject(i);
            assertEquals(expected.getString("id"), row.getString("id"));
            for (String key : new String[]{"sample24h", "verdict", "verdict_basis"}) equalJson(expected.get(key), row.get(key));
            JSONObject observation = ReviewMetrics.observation(row, data.getJSONArray("snapshots"), NOW);
            equalJson(expected.getJSONObject("list_observation"), observation);
            JSONObject metrics = expected.getJSONObject("list_formatted_metrics");
            for (Iterator<String> keys = metrics.keys(); keys.hasNext();) { String key = keys.next(); assertEquals(key, metrics.getString(key), ReviewMetrics.formatListMetric(observation, key)); }
        }
    }

    @Test public void calculationsLeaveAllInputAndOpaqueServerHashesUntouched() throws Exception {
        JSONObject data = fixtureData(contract()); String original = data.toString();
        JSONArray rows = ReviewMetrics.enrichArticles(data, ACCOUNT);
        ReviewMetrics.overview(data, ACCOUNT, "this", NOW);
        for (int i = 0; i < rows.length(); i++) {
            JSONObject row = rows.getJSONObject(i), source = find(data.getJSONArray("articles"), row.getString("id"));
            assertEquals(source.getString("content_hash"), row.getString("content_hash"));
            ReviewMetrics.observation(row, data.getJSONArray("snapshots"), NOW);
        }
        assertEquals(original, data.toString());
        rows.getJSONObject(0).put("title", "local display modification");
        assertEquals(original, data.toString());
    }

    @Test public void shanghaiMondayBoundaryAndFutureInstantsFollowVisibleOverview() throws Exception {
        JSONObject data = data(new JSONArray().put(article("sun", "2026-11-01T15:59:59Z"))
                .put(article("mon", "2026-11-01T16:00:00Z")).put(article("date", "2026-11-02"))
                .put(article("future", "2026-11-01T16:00:01Z")).put(article("friday", "2026-11-06")), new JSONArray());
        assertEquals("2026-11-02", ReviewMetrics.day("2026-11-01T16:00:00Z"));
        assertEquals(2, ReviewMetrics.overview(data, ACCOUNT, "this", "2026-11-01T16:00:00Z").getInt("count"));
        assertEquals(1, ReviewMetrics.overview(data, ACCOUNT, "last", "2026-11-01T16:00:00Z").getInt("count"));
        assertEquals(1, ReviewMetrics.overview(data, ACCOUNT, "this", "2026-11-01T15:59:59Z").getInt("count"));
    }

    @Test public void rollingWindowIsInclusiveAndNeverInventsAnInstantForDateOnly() throws Exception {
        JSONObject data = data(new JSONArray().put(article("boundary", "2026-11-03T08:00:00Z"))
                .put(article("old", "2026-11-03T07:59:59.999Z")).put(article("now", NOW))
                .put(article("future", "2026-11-04T08:00:00.001Z")).put(article("date", "2026-11-04"))
                .put(article("invalid", "2026-02-30T08:00:00Z")), new JSONArray());
        assertEquals(2, ReviewMetrics.overview(data, ACCOUNT, "24h", NOW).getInt("count"));
        assertEquals("", ReviewMetrics.day("2026-02-30"));
        assertEquals("", ReviewMetrics.day("2026-11-04T25:00:00Z"));
        assertEquals("2026-11-04 16:00", ReviewMetrics.dateTime(NOW));
        assertEquals("2026-11-04", ReviewMetrics.dateTime("2026-11-04"));
    }

    @Test public void samplesUseRecordedIntegerAgeNearest24ThenLowerAgeDateAndId() throws Exception {
        JSONArray snapshots = new JSONArray().put(snapshot("outside", "a", 73, 800, 8))
                .put(snapshot("fractional", "a", 24.5, 900, 9)).put(snapshot("missingAge", "a", null, 900, 9))
                .put(snapshot("upper", "a", 30, 800, 8)).put(snapshot("lowerZ", "a", 18, 700, 7))
                .put(snapshot("lowerB", "a", 18, 600, 6).put("snapshot_date", "2026-11-03"))
                .put(snapshot("lowerA", "a", 18, 500, 5).put("snapshot_date", "2026-11-03"));
        assertEquals("lowerA", ReviewMetrics.select24hSnapshot(snapshots, "a").getString("id"));
        assertNotNull(ReviewMetrics.select24hSnapshot(new JSONArray().put(snapshot("min", "a", 12, 0, 0)), "a"));
        assertNotNull(ReviewMetrics.select24hSnapshot(new JSONArray().put(snapshot("max", "a", "72", 0, 0)), "a"));
        assertNull(ReviewMetrics.select24hSnapshot(new JSONArray().put(snapshot("early", "a", 11, 0, 0)), "a"));
    }

    @Test public void fewerThanTenValidSamplesUseFixedThresholdsIncludingBoundaries() throws Exception {
        JSONArray articles = new JSONArray(), snapshots = new JSONArray();
        double[] reads = {1000, 100, 101, 999, 0};
        for (int i = 0; i < reads.length; i++) { articles.put(article("a" + i, "2026-11-02")); snapshots.put(snapshot("s" + i, "a" + i, 24, reads[i], 5)); }
        JSONArray rows = ReviewMetrics.enrichArticles(data(articles, snapshots), ACCOUNT);
        assertEquals("爆", find(rows, "a0").getString("verdict"));
        assertEquals("扑", find(rows, "a1").getString("verdict"));
        assertEquals("中", find(rows, "a2").getString("verdict"));
        assertFalse(find(rows, "a0").getBoolean("reliable"));
        assertEquals(5, find(rows, "a0").getJSONObject("verdict_basis").getInt("sample_count"));
    }

    @Test public void recentThirtyQuantilesUseNearestRankAndNeverSplitAllEqualTies() throws Exception {
        JSONArray articles = new JSONArray(), snapshots = new JSONArray();
        for (int i = 0; i < 35; i++) { articles.put(article(String.format("%02d", i), "2026-11-02")); snapshots.put(snapshot("s" + i, String.format("%02d", i), 24, i + 1, 5)); }
        JSONArray rows = ReviewMetrics.enrichArticles(data(articles, snapshots), ACCOUNT);
        JSONObject basis = rows.getJSONObject(0).getJSONObject("verdict_basis");
        assertEquals("recent30_quantiles", basis.getString("method"));
        assertEquals(30, basis.getInt("sample_count"));
        assertEquals(9, basis.getDouble("low_threshold"), 0);
        assertEquals(24, basis.getDouble("high_threshold"), 0);
        assertEquals("中", find(rows, "23").getString("verdict"));
        assertEquals("爆", find(rows, "24").getString("verdict"));
        for (int i = 0; i < snapshots.length(); i++) snapshots.getJSONObject(i).put("reads", 50);
        rows = ReviewMetrics.enrichArticles(data(articles, snapshots), ACCOUNT);
        for (int i = 0; i < rows.length(); i++) assertEquals("中", rows.getJSONObject(i).getString("verdict"));
    }

    @Test public void accountCohortsAndRulesStayIsolatedAndLegacyRuleStatusIsCandidate() throws Exception {
        JSONObject article = article("a", "2026-11-02").put("playbook_version_used", 1).put("applied_rule_ids", "[\"r\"]");
        JSONObject data = data(new JSONArray().put(article).put(article("other", "2026-11-02").put("account", "OTHER")),
                new JSONArray().put(snapshot("a", "a", 24, 1000, 5)).put(snapshot("other", "other", 24, 10, 1)));
        data.put("playbooks", new JSONArray().put(new JSONObject().put("id", "book").put("account", ACCOUNT)
                .put("version", 1).put("rules_json", "[{\"rule_id\":\"r\",\"text\":\"SYNTHETIC\"}]")));
        JSONArray rows = ReviewMetrics.enrichArticles(data, ACCOUNT);
        assertEquals(1, rows.length());
        assertEquals(1, rows.getJSONObject(0).getJSONObject("verdict_basis").getInt("sample_count"));
        assertEquals("candidate", rows.getJSONObject(0).getJSONArray("applied_rules").getJSONObject(0).getString("status"));
        assertEquals(2, ReviewMetrics.enrichArticles(data, null).length());
    }

    @Test public void invalidMetricIsNullButARecordedSampleAndOtherMetricsRemainAvailable() throws Exception {
        JSONObject data = data(new JSONArray().put(article("a", "2026-11-02")), new JSONArray()
                .put(snapshot("s", "a", 24, -1, 101).put("completion_rate", 60).put("avg_read_seconds", "94")));
        JSONObject result = ReviewMetrics.overview(data, ACCOUNT, "this", NOW);
        assertEquals(1, result.getInt("observedCount"));
        assertTrue(result.isNull("hits")); assertTrue(result.isNull("readsMedian")); assertTrue(result.isNull("ctrMedian"));
        assertEquals(94, result.getDouble("avgReadSeconds"), 0);
        assertEquals(60, result.getDouble("completion"), 0);
        assertEquals(0, result.getJSONObject("samples").getJSONObject("judged").getInt("count"));
        assertEquals(1, result.getJSONObject("samples").getJSONObject("completion").getInt("count"));
    }

    @Test public void emptyAccountHasZeroArticlesButMissingAggregatesAreNull() throws Exception {
        JSONObject result = ReviewMetrics.overview(fixtureData(contract()), "SYNTHETIC-NO-ROWS", "this", NOW);
        assertEquals(0, result.getInt("count")); assertEquals(0, result.getInt("hits"));
        for (String field : new String[]{"readsMedian", "ctrMedian", "avgReadSeconds", "completion"}) assertTrue(field, result.isNull(field));
        assertTrue(result.getJSONObject("samples").getJSONObject("readsMedian").isNull("minHours"));
    }

    @Test public void longtailChoosesEarliestActualReadingAndNeverFeedsOverview() throws Exception {
        JSONObject data = data(new JSONArray().put(article("a", "2026-11-02T00:00:00Z")), new JSONArray()
                .put(snapshot("first-no-reading", "a", 73, null, 3)).put(snapshot("first-reading", "a", 80, 200, 2))
                .put(snapshot("later-reading", "a", 90, 500, 5)));
        JSONObject row = ReviewMetrics.enrichArticles(data, ACCOUNT).getJSONObject(0);
        JSONObject observation = ReviewMetrics.observation(row, data.getJSONArray("snapshots"), NOW);
        assertEquals("longtail", observation.getString("kind"));
        assertEquals("first-reading", observation.getJSONObject("snapshot").getString("id"));
        assertEquals(200, observation.getDouble("reads"), 0);
        assertTrue(row.isNull("reads_24h")); assertTrue(row.isNull("verdict"));
        assertTrue(ReviewMetrics.overview(data, ACCOUNT, "this", NOW).isNull("readsMedian"));
    }

    @Test public void observationAgeNeverUsesDateOnlyAndTwelveHourCutoffMatchesWebsite() throws Exception {
        JSONObject row = article("a", "2026-11-04T00:00:00Z").put("sample24h", JSONObject.NULL);
        assertEquals("immature", ReviewMetrics.observation(row, new JSONArray(), NOW).getString("kind"));
        assertEquals("missing", ReviewMetrics.observation(row, new JSONArray(), "2026-11-04T12:00:00Z").getString("kind"));
        row.put("published_at", "2026-11-04");
        assertEquals("missing", ReviewMetrics.observation(row, new JSONArray().put(snapshot("s", "a", null, 500, 5)), NOW).getString("kind"));
        row.put("published_at", "2026-10-31T00:00:00Z");
        JSONArray later = new JSONArray().put(snapshot("s", "a", null, 500, 5).put("observed_at", "2026-11-04T00:00:00Z"));
        assertEquals(96, ReviewMetrics.observation(row, later, NOW).getDouble("hours"), 0);
        later.getJSONObject(0).put("age_hours", 1.5);
        assertEquals("missing", ReviewMetrics.observation(row, later, NOW).getString("kind"));
    }

    @Test public void percentageAndDurationUnitsAreDisplayValuesNotRatios() throws Exception {
        JSONObject observation = new JSONObject().put("kind", "sample").put("snapshot", new JSONObject()
                .put("ctr", 5).put("completion_rate", 60).put("avg_read_seconds", 94).put("reads", 1200));
        assertEquals("5.0%", ReviewMetrics.formatListMetric(observation, "ctr"));
        assertEquals("60.0%", ReviewMetrics.formatListMetric(observation, "completion_rate"));
        assertEquals("1分34秒", ReviewMetrics.formatListMetric(observation, "avg_read_seconds"));
        assertEquals("1,200", ReviewMetrics.formatListMetric(observation, "reads"));
        assertEquals("—", ReviewMetrics.formatListMetric(observation, "unknown"));
        assertEquals("—", ReviewMetrics.reviewDuration(null));
        assertEquals("1分00秒", ReviewMetrics.reviewDuration(59.5));
        assertNull(ReviewMetrics.finiteNumber(true)); assertNull(ReviewMetrics.finiteNumber(" "));
        assertNull(ReviewMetrics.finiteNumber("Infinity"));
        assertEquals(16, ReviewMetrics.finiteNumber("0x10"), 0);
        assertEquals(5, ReviewMetrics.finiteNumber("\uFEFF 5\u00a0"), 0);
        assertEquals("0", ReviewMetrics.observationHours(-0.0));
    }

    @Test(expected = IllegalArgumentException.class) public void overviewRejectsDateOnlyNow() throws Exception {
        ReviewMetrics.overview(new JSONObject(), ACCOUNT, "24h", "2026-11-04");
    }

    @Test public void binaryToFixedAndIntlNumberRoundingMatchTheBrowserIndependently() throws Exception {
        // Expected outputs verified with the real source browser expressions in Node, not Java rounding.
        JSONObject observation = new JSONObject().put("kind", "sample").put("snapshot", new JSONObject().put("ctr", 2.55).put("reads", 2.55));
        assertEquals("2.5%", ReviewMetrics.formatListMetric(observation, "ctr"));
        assertEquals("2.6", ReviewMetrics.formatListMetric(observation, "reads"));
        observation.getJSONObject("snapshot").put("ctr", 2.65).put("reads", 2.65);
        assertEquals("2.6%", ReviewMetrics.formatListMetric(observation, "ctr"));
        assertEquals("2.7", ReviewMetrics.formatListMetric(observation, "reads"));
        observation.getJSONObject("snapshot").put("ctr", -0.0).put("reads", -0.0);
        assertEquals("0.0%", ReviewMetrics.formatListMetric(observation, "ctr"));
        assertEquals("-0", ReviewMetrics.formatListMetric(observation, "reads"));
    }
}
