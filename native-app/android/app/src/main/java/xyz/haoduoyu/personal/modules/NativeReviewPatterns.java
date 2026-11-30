package xyz.haoduoyu.personal.modules;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.json.JSONArray;
import org.json.JSONObject;

/** Names for article pattern controls and labels, derived without changing the recorded tags. */
final class NativeReviewPatterns {
    static final String DATA_KEY = "articleTags";
    static final int TITLE = 0, ARTICLE = 1;
    static final String[] LABELS = {"标题套路", "文章套路"};

    private static final String[][][] ALIASES = {
            {{"谁跟谁较劲", "中外交锋"}, {"谁做了什么", "身份反差"},
                    {"一件小事引出大事", "细节引大案"}},
            {{"双方怎么争", "历史名场面与暗战纪实", "脑洞怪题与硬核剥笋流"},
                    {"一个人怎么走到这一步", "市井切片与江湖高人传"},
                    {"事情怎么搞砸的", "商业败局与作死复盘流"}}
    };

    private final JSONObject tags;
    private final String[] dimensions = {"", ""};

    NativeReviewPatterns(JSONObject data, String account) {
        JSONObject source = data.optJSONObject(DATA_KEY);
        if (!validSource(source, account)) {
            tags = new JSONObject();
            return;
        }
        tags = source.optJSONObject("tags");
        JSONArray names = source.optJSONArray("dimensions");
        for (int i = 0; i < names.length(); i++) {
            Object raw = names.opt(i);
            if (!(raw instanceof String)) continue;
            String name = (String) raw;
            if (dimensions[TITLE].isEmpty() && name.contains("标题")) dimensions[TITLE] = name;
            if (dimensions[ARTICLE].isEmpty() && !name.contains("标题")
                    && (name.contains("文章") || name.contains("正文") || name.contains("篇章"))) dimensions[ARTICLE] = name;
        }
        if (dimensions[TITLE].isEmpty() && dimensions[ARTICLE].isEmpty() && names.length() == 2) {
            dimensions[TITLE] = names.optString(0);
            dimensions[ARTICLE] = names.optString(1);
        }
    }

    static boolean validSource(JSONObject source, String account) {
        if (source == null || !account.equals(source.opt("account")) || source.optJSONObject("tags") == null) return false;
        JSONArray names = source.optJSONArray("dimensions");
        if (names == null || names.length() > 8) return false;
        for (int i = 0; i < names.length(); i++) {
            Object raw = names.opt(i);
            if (!(raw instanceof String) || ((String) raw).trim().isEmpty() || ((String) raw).length() > 12) return false;
        }
        return true;
    }

    private String rawName(JSONObject row, int kind) {
        if (dimensions[kind].isEmpty()) return "";
        JSONObject entry = tags.optJSONObject(row.optString("id"));
        Object name = entry == null ? null : entry.opt(dimensions[kind]);
        return name instanceof String ? ((String) name).trim() : "";
    }

    String name(JSONObject row, int kind) {
        return displayName(kind, rawName(row, kind));
    }

    static String displayName(int kind, String raw) {
        for (String[] entry : ALIASES[kind])
            for (int i = 1; i < entry.length; i++) if (entry[i].equals(raw)) return entry[0];
        return raw;
    }

    List<Group> groups(List<JSONObject> rows, int kind) {
        Map<String, Group> groups = new LinkedHashMap<>();
        for (JSONObject row : rows) {
            String raw = rawName(row, kind);
            String name = raw.isEmpty() ? "未分类" : displayName(kind, raw);
            Group group = groups.computeIfAbsent(name, key -> new Group(key, kind));
            group.count++;
            if (!name.equals(raw) && !raw.isEmpty() && !group.legacyNames.contains(raw)) group.legacyNames.add(raw);
        }
        if (groups.size() == 1 && groups.containsKey("未分类")) return new ArrayList<>();
        List<Group> result = new ArrayList<>(groups.values());
        result.sort(Comparator.comparingInt((Group group) -> "未分类".equals(group.name) ? 2 : "其他".equals(group.name) ? 1 : 0)
                .thenComparing(Comparator.comparingInt((Group group) -> group.count).reversed())
                .thenComparing(group -> group.name, java.text.Collator.getInstance(java.util.Locale.SIMPLIFIED_CHINESE)));
        return result;
    }

    static final class Group {
        final String name;
        final List<String> legacyNames = new ArrayList<>();
        final String note;
        int count;

        Group(String name, int kind) {
            this.name = name;
            if (kind == TITLE && "败局揭底".equals(name)) note = "旧名，按内容归谁跟谁较劲或谁做了什么";
            else if (kind == ARTICLE && ("赛博罪案与猫鼠博弈流".equals(name)
                    || "草根江湖与赛博淘金流".equals(name) || "隐形冠军与暴利商战流".equals(name))) note = "备用";
            else note = "";
        }

        String details() {
            List<String> labels = new ArrayList<>();
            if (!legacyNames.isEmpty()) labels.add("含旧名：" + String.join("、", legacyNames));
            if (!note.isEmpty()) labels.add(note);
            return String.join(" · ", labels);
        }
    }
}
