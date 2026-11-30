package xyz.haoduoyu.personal.modules;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.util.ArrayList;
import java.util.List;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;

public class NativeReviewParityTest {
    private static JSONObject funnelArticle(String id, Object ctr, Object completion, Object impressions) throws Exception {
        return new JSONObject().put("id", id).put("published_at", "2026-11-20T00:00:00Z")
                .put("sample24h", new JSONObject().put("age_hours", 24).put("ctr", ctr)
                        .put("completion_rate", completion).put("impressions", impressions));
    }

    @Test public void articleFunnelUsesTheFilteredPublishedMedianAndStrictThresholds() throws Exception {
        JSONObject low = funnelArticle("low", 6.9, JSONObject.NULL, 49);
        JSONObject boundary = funnelArticle("equal", 7, 40, 50);
        List<JSONObject> rows = new ArrayList<>();
        rows.add(low);
        rows.add(boundary);
        for (int i = 0; i < 3; i++) rows.add(funnelArticle("ref" + i, 10, 50, 100));
        for (int i = 0; i < 6; i++) rows.add(funnelArticle("draft" + i, 0, 0, 0)
                .put("publish_status", i % 2 == 0 ? "pending" : "unmatched"));
        JSONObject late = new JSONObject().put("id", "a").put("article_id", "low")
                .put("age_hours", 48).put("snapshot_date", "2026-11-22").put("completion_rate", 60);
        JSONObject newer = new JSONObject(late.toString()).put("id", "b").put("completion_rate", 39.5);
        JSONArray snapshots = new JSONArray().put(newer).put(late);
        NativeArticleFunnel all = new NativeArticleFunnel(rows, snapshots, "2026-11-30T00:00:00Z");
        assertEquals("点击低 · 完读低 · 展现少", all.diagnosis(low));
        assertEquals("正常", all.diagnosis(boundary));
        assertEquals("—", all.diagnosis(rows.get(5)));
        JSONObject value = NativeArticleFunnel.metricObservation(all.observation(low), "completion_rate");
        assertEquals(39.5, value.getJSONObject("snapshot").getDouble("completion_rate"), 0);
        assertEquals(48, value.getInt("hours"));
        assertTrue(low.getJSONObject("sample24h").isNull("completion_rate"));
        NativeArticleFunnel filtered = new NativeArticleFunnel(java.util.Collections.singletonList(low), snapshots,
                "2026-11-30T00:00:00Z");
        assertEquals("正常", filtered.diagnosis(low));
    }

    @Test public void articleFunnelKeepsZerosAndDistinguishesImmatureMissingAndInvalidMetrics() throws Exception {
        JSONObject zero = funnelArticle("zero", 0, 0, 0);
        JSONObject missing = new JSONObject().put("id", "missing").put("published_at", "2026-11-01T00:00:00Z");
        JSONObject immature = new JSONObject().put("id", "new").put("published_at", "2026-11-30T00:00:00Z");
        JSONObject invalid = funnelArticle("bad", -1, 101, -1);
        JSONArray snapshots = new JSONArray().put(new JSONObject().put("article_id", "new").put("age_hours", 1)
                .put("completion_rate", 10)).put(new JSONObject().put("article_id", "bad").put("age_hours", 48)
                .put("completion_rate", 10));
        NativeArticleFunnel empty = new NativeArticleFunnel(java.util.Arrays.asList(zero, missing, invalid), snapshots,
                "2026-11-30T01:00:00Z");
        assertEquals("正常", empty.diagnosis(zero));
        assertEquals("—", empty.diagnosis(invalid));
        assertEquals("—", empty.diagnosis(missing));
        NativeArticleFunnel early = new NativeArticleFunnel(java.util.Arrays.asList(zero, immature), snapshots,
                "2026-11-30T01:00:00Z");
        assertEquals("—", early.diagnosis(immature));
    }

    @Test public void promptHeadingsInsideDifferentFencesKeepTheEntireSource() {
        String content = "````markdown\n# 代码中的提示词\n```\n## 第 7 条\n正文\n````\n结尾";
        String second = "~~~\n# 另一个代码标题\n~~~\n完整正文";
        String book = "# 手册\r\n导言\r\n## 写作提示词\r\n" + content + "\n## 配图提示词\n" + second + "\n## 其他\n无关段落";
        List<NativeReviewParity.PromptBlock> blocks = NativeReviewParity.promptBlocks(book);
        assertEquals(2, blocks.size());
        assertEquals("写作提示词", blocks.get(0).title);
        assertEquals(content, blocks.get(0).content);
        assertEquals(second, blocks.get(1).content);
        assertEquals("导言", NativeReviewParity.rulesIntro(book));
    }

    @Test public void reviewAndSelectedSectionUseRecordedUpdatesInBeijingTime() throws Exception {
        JSONObject article = new JSONObject().put("created_at", "2026-11-22T00:00:00Z");
        JSONObject book = new JSONObject().put("created_at", "2026-11-22T01:00:00Z").put("updated_at", "2026-11-22T03:00:00Z");
        JSONObject data = new JSONObject().put("articles", new JSONArray().put(article)).put("playbooks", new JSONArray().put(book));
        String label = NativeReviewParity.updateLine(data, "cockpit");
        assertTrue(label.contains("内容复盘最近更新 2026-11-22 11:00（规则）"));
        assertTrue(label.contains("本页最近更新 2026-11-22 08:00"));
        assertEquals("", NativeReviewParity.updateLine(new JSONObject(), "cockpit"));
    }

    @Test public void currentPromptsUseTheReviewRevisionAndKeepTheirScope() throws Exception {
        JSONObject prompt = new JSONObject().put("id", "20000000-0000-4000-8000-000000000001")
                .put("status", "active").put("scope", "vzi")
                .put("content_hash", "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa");
        List<String> paths = new ArrayList<>();
        ModuleApi api = new ModuleApi() {
            public JSONObject object(String path) throws Exception {
                paths.add(path);
                JSONArray items = new JSONArray();
                if (path.contains("/prompts/current?")) items.put(prompt);
                return new JSONObject().put("items", items).put("has_more", false).put("read_revision", 42);
            }
            public JSONArray array(String path) { throw new AssertionError(path); }
        };
        ModuleData data = NativeReviewParity.read(api, "V字");
        assertTrue(data.complete);
        assertEquals(9, paths.size());
        assertEquals("/api/v1/review/prompts/current?account=V%E5%AD%97&read_revision=42&offset=0", paths.get(8));
        assertEquals(prompt.getString("id"), data.payload.getJSONArray("prompts").getJSONObject(0).getString("id"));
        assertFalse(NativeReviewParity.visiblePrompt(prompt, "鱼见"));
    }

    @Test public void retiredAndDuplicatePromptMaterialsDoNotAdvanceTheSectionTimestamp() throws Exception {
        JSONObject standalone = new JSONObject().put("status", "active").put("scope", "vzi")
                .put("prompt_key", "longform_write").put("content_md", "真实显示")
                .put("created_at", "2026-11-22T02:00:00Z");
        JSONObject diagnosis = new JSONObject(standalone.toString()).put("prompt_key", "article_diagnosis")
                .put("content_md", "不再展示").put("updated_at", "2026-11-25T02:00:00Z");
        JSONObject duplicate = new JSONObject().put("status", "active").put("content_md", "## 写作提示词\n真实显示")
                .put("updated_at", "2026-11-24T03:00:00Z");
        JSONObject data = new JSONObject().put("account", "V字")
                .put("prompts", new JSONArray().put(standalone).put(diagnosis))
                .put("playbooks", new JSONArray().put(duplicate));
        assertEquals(1, NativeReviewParity.displayedPrompts(data, "V字").size());
        assertTrue(NativeReviewParity.updateLine(data, "prompts").contains("本页最近更新 2026-11-22 10:00"));
        duplicate.put("content_md", "## 配图提示词\n独立的手册摘录");
        List<NativeReviewParity.PromptCard> cards = NativeReviewParity.displayedPrompts(data, "V字");
        assertEquals(2, cards.size());
        assertEquals("独立的手册摘录", cards.get(1).content);
        assertTrue(cards.get(1).fromHandbook);
        assertTrue(NativeReviewParity.updateLine(data, "prompts").contains("本页最近更新 2026-11-24 11:00"));
        data.remove("prompts");
        assertTrue(NativeReviewParity.updateLine(data, "prompts").contains("本页最近更新 2026-11-24 11:00"));
    }

    @Test public void legacyPatternsMergeByDimensionAndPreserveOldAndReservedSourceNames() throws Exception {
        JSONObject one = ReviewReaderTest.row(1), two = ReviewReaderTest.row(2), three = ReviewReaderTest.row(3);
        JSONObject source = new JSONObject().put("account", "V字")
                .put("dimensions", new JSONArray().put("标题套路").put("正文套路"))
                .put("tags", new JSONObject()
                        .put(one.getString("id"), new JSONObject().put("标题套路", "中外交锋").put("正文套路", "脑洞怪题与硬核剥笋流"))
                        .put(two.getString("id"), new JSONObject().put("标题套路", "谁跟谁较劲").put("正文套路", "双方怎么争"))
                        .put(three.getString("id"), new JSONObject().put("标题套路", "败局揭底").put("正文套路", "赛博罪案与猫鼠博弈流")));
        JSONObject data = new JSONObject().put(NativeReviewPatterns.DATA_KEY, source);
        String original = data.toString();
        NativeReviewPatterns patterns = new NativeReviewPatterns(data, "V字");
        List<JSONObject> articles = java.util.Arrays.asList(one, two, three, ReviewReaderTest.row(4));
        List<NativeReviewPatterns.Group> title = patterns.groups(articles, NativeReviewPatterns.TITLE);
        assertEquals("谁跟谁较劲", title.get(0).name);
        assertEquals(2, title.get(0).count);
        assertEquals("含旧名：中外交锋", title.get(0).details());
        assertEquals("败局揭底", title.get(1).name);
        assertTrue(title.get(1).details().startsWith("旧名"));
        assertEquals("未分类", title.get(2).name);
        List<NativeReviewPatterns.Group> body = patterns.groups(articles, NativeReviewPatterns.ARTICLE);
        assertEquals("双方怎么争", body.get(0).name);
        assertEquals("备用", body.get(1).details());
        assertEquals(original, data.toString());
        assertEquals("", new NativeReviewPatterns(data, "鱼见").name(one, NativeReviewPatterns.TITLE));
    }

    @Test public void optionalTagReadMatchesTheSelectedAccountAndPreservesRawNames() throws Exception {
        JSONObject raw = new JSONObject().put("account", "V字")
                .put("dimensions", new JSONArray().put("标题套路"))
                .put("tags", new JSONObject().put(ReviewReaderTest.id(1), new JSONObject().put("标题套路", "中外交锋")));
        ReviewReaderTest.Fake api = new ReviewReaderTest.Fake((path, call) -> {
            if (path.contains("/ai/tags?")) return raw;
            JSONArray rows = path.contains("/articles?") ? ReviewReaderTest.rows(1, 1) : new JSONArray();
            return ReviewReaderTest.page(rows, 31, false);
        });
        JSONObject payload = NativeReviewParity.read(api, "V字").payload;
        assertEquals("/api/v1/review/ai/tags?account=V%E5%AD%97", api.paths.get(9));
        assertEquals(raw.toString(), payload.getJSONObject(NativeReviewPatterns.DATA_KEY).toString());
        raw.put("account", "鱼见");
        assertFalse(NativeReviewParity.read(api, "V字").payload.has(NativeReviewPatterns.DATA_KEY));
    }
}
