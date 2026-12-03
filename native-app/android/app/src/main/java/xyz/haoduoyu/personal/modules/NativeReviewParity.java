package xyz.haoduoyu.personal.modules;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.json.JSONArray;
import org.json.JSONObject;
import xyz.haoduoyu.personal.offline.ApiClient;

final class NativeReviewParity {
    static final String[][] SECTIONS = {
            {"cockpit", "驾驶舱", "articles"}, {"articles", "文章详情", "articles"},
            {"benchmarks", "对标账号", "benchmarkAccounts"}, {"library", "爆文库", "benchmarkArticles"},
            {"rules", "规则", "playbooks"}, {"prompts", "提示词", "prompts"}
    };
    private static final Pattern OPEN_FENCE = Pattern.compile("^\\s*(`{3,}|~{3,})(.*)$");
    private static final Pattern CLOSE_FENCE = Pattern.compile("^(`{3,}|~{3,})$");
    private static final Pattern HEADING = Pattern.compile("^(#{1,6})\\s+(.+?)\\s*$");
    private static final Pattern DIVIDER = Pattern.compile("^\\s*[-*_]{3,}\\s*$");

    private NativeReviewParity() { }

    static ModuleData read(ModuleApi api, String account) throws Exception {
        for (int attempt = 0; ; attempt++) {
            ModuleData review = ReviewReader.read(api, account);
            JSONObject payload = review.payload;
            try {
                payload.put("prompts", readPrompts(api, account, payload.getLong("read_revision")));
            } catch (ApiClient.ApiException failure) {
                if (failure.status != 404) {
                    if (attempt > 0 || !"READ_REVISION_CHANGED".equals(failure.code)) throw failure;
                    continue;
                }
            }
            if (payload.getJSONArray("articles").length() > 0) readArticlePatterns(api, account, payload);
            return ModuleData.complete(payload);
        }
    }

    private static void readArticlePatterns(ModuleApi api, String account, JSONObject payload) throws Exception {
        try {
            JSONObject source = api.object(ApiClient.PREFIX + "/review/ai/tags?account=" + URLEncoder.encode(account, "UTF-8"));
            if (NativeReviewPatterns.validSource(source, account)) payload.put(NativeReviewPatterns.DATA_KEY, source);
        } catch (ApiClient.ApiException failure) {
            // Older servers and read-only roles may expose the review collections without AI tags.
            if (failure.status != 404 && failure.status != 403) throw failure;
        }
    }

    private static JSONArray readPrompts(ModuleApi api, String account, long revision) throws Exception {
        String base = ApiClient.PREFIX + "/review/prompts/current?account=" + URLEncoder.encode(account, "UTF-8")
                + "&read_revision=" + revision + "&offset=";
        JSONArray result = new JSONArray();
        Set<String> seen = new HashSet<>();
        long bytes = 0;
        for (int offset = 0; offset < ContentReviewLocalStore.MAX_ROWS; offset += 100) {
            if (Thread.currentThread().isInterrupted()) throw new InterruptedIOException("提示词读取已取消");
            JSONObject page = api.object(base + offset);
            JSONArray items = page == null ? null : page.optJSONArray("items");
            if (items == null || !(page.opt("has_more") instanceof Boolean)
                    || !(page.opt("read_revision") instanceof Number) || page.optDouble("read_revision") != revision
                    || items.length() > 100 || page.getBoolean("has_more") && items.length() != 100)
                throw new IOException("提示词分页、版本或数量不符合复盘副本");
            for (int i = 0; i < items.length(); i++) {
                JSONObject row = items.optJSONObject(i);
                if (!visiblePrompt(row, account) || !seen.add(row.optString("id"))
                        || !row.optString("id").matches("(?i)[a-f0-9]{8}(?:-[a-f0-9]{4}){3}-[a-f0-9]{12}")
                        || !row.optString("content_hash").matches("(?i)[a-f0-9]{64}"))
                    throw new IOException("提示词来源、范围或版本标记无法核实");
                bytes += row.toString().getBytes(StandardCharsets.UTF_8).length + 4;
                if (bytes > ContentReviewLocalStore.MAX_BYTES) throw new IOException("提示词超过完整复盘读取预算");
                result.put(row);
            }
            if (!page.getBoolean("has_more")) return result;
        }
        throw new IOException("提示词超过完整复盘分页预算");
    }

    static boolean visiblePrompt(JSONObject row, String account) {
        if (row == null || !"active".equals(row.optString("status"))) return false;
        String scope = row.optString("scope"), ownScope = normalizedScope(account);
        if ("vzi".equals(ownScope) || "yujian".equals(ownScope))
            return Arrays.asList("global", "toutiao", ownScope).contains(scope);
        if ("wechat".equals(ownScope)) return "wechat".equals(scope);
        return "global".equals(scope) || ownScope.equals(scope);
    }

    private static String normalizedScope(String account) {
        switch (account) {
            case "整体": return "global";
            case "头条": return "toutiao";
            case "V字": return "vzi";
            case "鱼见": return "yujian";
            case "公众号": return "wechat";
            default: return account;
        }
    }

    static Instant updateTime(JSONObject row) {
        if (row == null) return null;
        String updated = row.isNull("updated_at") ? "" : row.optString("updated_at");
        String value = updated.isEmpty() ? row.optString("created_at", "") : updated;
        try { return Instant.parse(value); }
        catch (DateTimeParseException invalid) { return null; }
    }

    static String updateLine(JSONObject data, String selected) {
        Instant overall = null, sectionTime = null;
        String latestLabel = "";
        for (String[] section : SECTIONS) {
            Instant newest = null;
            if ("prompts".equals(section[0])) {
                for (PromptCard card : displayedPrompts(data, data.optString("account"))) {
                    newest = newer(newest, updateTime(card.source));
                }
            } else {
                JSONArray rows = data.optJSONArray(section[2]);
                if (rows != null) for (int i = 0; i < rows.length(); i++) {
                    newest = newer(newest, updateTime(rows.optJSONObject(i)));
                }
            }
            if (section[0].equals(selected)) sectionTime = newest;
            if (newest != null && (overall == null || newest.isAfter(overall))) {
                overall = newest;
                latestLabel = section[1];
            }
        }
        if (overall == null) return "";
        String result = "内容复盘最近更新 " + ReviewMetrics.dateTime(overall.toString()) + "（" + latestLabel + "）";
        if (sectionTime != null) result += "\n本页最近更新 " + ReviewMetrics.dateTime(sectionTime.toString());
        return result + " · 北京时间";
    }

    private static Instant newer(Instant latest, Instant candidate) {
        return candidate != null && (latest == null || candidate.isAfter(latest)) ? candidate : latest;
    }

    static List<PromptCard> displayedPrompts(JSONObject data, String account) {
        List<JSONObject> rows = new ArrayList<>();
        JSONArray stored = data.optJSONArray("prompts");
        if (stored != null) for (int i = 0; i < stored.length(); i++) {
            JSONObject row = stored.optJSONObject(i);
            if (visiblePrompt(row, account) && !"article_diagnosis".equals(row.optString("prompt_key"))
                    && !row.isNull("content_md") && !row.optString("content_md").trim().isEmpty()) {
                rows.add(row);
            }
        }
        rows.sort(Comparator.comparing(NativeReviewParity::updateTime, Comparator.nullsLast(Comparator.reverseOrder()))
                .thenComparingInt(row -> promptOrder(row.optString("prompt_key")))
                .thenComparing(row -> row.optString("prompt_key")));
        Set<String> shown = new HashSet<>();
        List<PromptCard> cards = new ArrayList<>();
        for (JSONObject row : rows) {
            String content = row.optString("content_md");
            shown.add(content.trim());
            cards.add(new PromptCard(promptTitle(row), content, row, false));
        }
        JSONArray books = data.optJSONArray("playbooks");
        if (books != null) for (int i = 0; i < books.length(); i++) {
            JSONObject book = books.optJSONObject(i);
            if (book == null || !"active".equals(book.optString("status"))) continue;
            for (PromptBlock block : promptBlocks(book.optString("content_md", ""))) {
                if (!shown.contains(block.content)) cards.add(new PromptCard(block.title, block.content, book, true));
            }
        }
        return cards;
    }

    private static final List<String> PROMPT_ORDER = Arrays.asList("longform_write", "image", "weitoutiao_write", "transfer_chat");
    private static final List<String> PROMPT_LABELS = Arrays.asList("写文章", "配图", "微头条", "转写");

    private static int promptOrder(String key) {
        int position = PROMPT_ORDER.indexOf(key);
        return position < 0 ? PROMPT_ORDER.size() : position;
    }

    private static String promptTitle(JSONObject row) {
        int position = promptOrder(row.optString("prompt_key"));
        return position < PROMPT_LABELS.size() ? PROMPT_LABELS.get(position) : row.optString("title", "提示词");
    }

    static final class PromptCard {
        final String title, content;
        final JSONObject source;
        final boolean fromHandbook;

        PromptCard(String title, String content, JSONObject source, boolean fromHandbook) {
            this.title = title;
            this.content = content;
            this.source = source;
            this.fromHandbook = fromHandbook;
        }
    }

    static String rulesIntro(String markdown) {
        StringBuilder result = new StringBuilder();
        String fence = "";
        for (String line : lines(markdown)) {
            boolean inside = !fence.isEmpty();
            fence = fenceAfter(fence, line);
            if (!inside && fence.isEmpty()) {
                Matcher heading = HEADING.matcher(line);
                if (heading.matches()) {
                    if (heading.group(1).length() == 2 || heading.group(2).contains("提示词")) break;
                    if (heading.group(1).length() == 1) continue;
                }
                if (DIVIDER.matcher(line).matches()) continue;
            }
            result.append(line).append('\n');
        }
        return result.toString().trim();
    }

    static final class PromptBlock {
        final String title, content;
        PromptBlock(String title, String content) {
            this.title = title;
            this.content = content;
        }
    }

    static List<PromptBlock> promptBlocks(String markdown) {
        List<PromptBlock> blocks = new ArrayList<>();
        String title = "", fence = "";
        StringBuilder content = new StringBuilder();
        for (String line : lines(markdown)) {
            boolean inside = !fence.isEmpty();
            fence = fenceAfter(fence, line);
            Matcher heading = HEADING.matcher(line);
            if (!inside && fence.isEmpty() && heading.matches()) {
                addPrompt(blocks, title, content);
                title = heading.group(2).contains("提示词") ? heading.group(2) : "";
                content.setLength(0);
            } else if (!title.isEmpty()) content.append(line).append('\n');
        }
        addPrompt(blocks, title, content);
        return blocks;
    }

    private static void addPrompt(List<PromptBlock> blocks, String title, StringBuilder content) {
        String value = content.toString().trim();
        if (!title.isEmpty() && !value.isEmpty()) blocks.add(new PromptBlock(title, value));
    }

    private static String[] lines(String markdown) {
        return markdown.replace("\r\n", "\n").replace('\r', '\n').split("\n", -1);
    }

    private static String fenceAfter(String current, String line) {
        if (!current.isEmpty()) {
            Matcher close = CLOSE_FENCE.matcher(line.trim());
            return close.matches() && close.group(1).charAt(0) == current.charAt(0)
                    && close.group(1).length() >= current.length() ? "" : current;
        }
        Matcher open = OPEN_FENCE.matcher(line);
        if (!open.matches()) return "";
        String marker = open.group(1);
        return marker.charAt(0) == '`' && open.group(2).contains("`") ? "" : marker;
    }
}
