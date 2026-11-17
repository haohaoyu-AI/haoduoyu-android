package xyz.haoduoyu.personal.offline;

import java.util.Iterator;
import java.util.Map;
import java.util.TreeMap;
import java.util.regex.Pattern;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/** Read-only, detached exports of one local draft, never a record or workspace backup. */
public final class LocalDraftExport {
    private static final String UUID = "[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}";
    private static final Pattern COMPOSER = Pattern.compile("composer:(?:(?:todo|life|work|memo):[0-9]{4}-[0-9]{2}-[0-9]{2}|unscheduled_todo)(?::(?:copy|launch)-" + UUID + ")*");
    private static final String NOTICE = "仅本机草稿 · 非完整备份。不包含已保存记录、工作台授权或同步队列。";
    private LocalDraftExport() { }

    /** Each returned object and fields object is detached from state and all other items. */
    public static JSONArray list(JSONObject state) {
        JSONArray result = new JSONArray();
        if (state == null || !state.has("drafts")) return result;
        JSONObject drafts = state.optJSONObject("drafts");
        if (drafts == null) throw new IllegalArgumentException("本机草稿结构无法核对");
        Map<String, TreeMap<String, String>> groups = new TreeMap<>();
        for (Iterator<String> it = drafts.keys(); it.hasNext();) {
            String slot = it.next(), id = groupId(slot);
            Object value = drafts.opt(slot);
            if (!(value instanceof String)) throw new IllegalArgumentException("草稿不是原始文本：" + slot);
            groups.computeIfAbsent(id, ignored -> new TreeMap<>()).put(slot, (String) value);
        }
        for (Map.Entry<String, TreeMap<String, String>> group : groups.entrySet()) {
            String id = group.getKey();
            Map<String, String> fields = group.getValue();
            // Whitespace is content. Empty edits, titles, labels and unknown slots remain recoverable.
            if (COMPOSER.matcher(id).matches() && fields.size() == 1 && "".equals(fields.get(id))) continue;
            try {
                result.put(new JSONObject().put("id", id).put("label", label(id, fields)).put("fields", object(fields)));
            } catch (JSONException invalid) { throw new IllegalArgumentException("无法整理草稿", invalid); }
        }
        return result;
    }

    public static String text(JSONObject draft) {
        String id = id(draft);
        TreeMap<String, String> fields = fields(draft, id);
        StringBuilder out = new StringBuilder("好多鱼 · 本机草稿导出\n").append(NOTICE)
                .append("\n分类：").append(category(id)).append("\n主槽：").append(id).append('\n');
        for (Map.Entry<String, String> field : fields.entrySet()) {
            String slot = field.getKey();
            String kind = slot.equals(id) ? "正文原文" : slot.startsWith("edit-title:") ? "标题原文"
                    : slot.equals(id + ":labels") ? "标签原文（未解析或修复）" : "草稿原文";
            out.append("\n【").append(kind).append("】\n槽：").append(slot)
                    .append("\n原文开始\n").append(field.getValue()).append("\n原文结束\n");
        }
        return out.toString();
    }

    public static String json(JSONObject draft, String exportedAt) {
        String id = id(draft);
        TreeMap<String, String> fields = fields(draft, id);
        if (exportedAt == null) throw new IllegalArgumentException("缺少导出时间");
        StringBuilder out = new StringBuilder("{\n  \"format\": \"haoduoyu-native-draft-export\",\n  \"version\": 1,\n  \"exported_at\": ")
                .append(JSONObject.quote(exportedAt)).append(",\n  \"complete_backup\": false,\n  \"draft\": {\n    \"id\": ")
                .append(JSONObject.quote(id)).append(",\n    \"fields\": {");
        boolean first = true;
        for (Map.Entry<String, String> field : fields.entrySet()) {
            if (!first) out.append(',');
            first = false;
            out.append("\n      ").append(JSONObject.quote(field.getKey())).append(": ").append(JSONObject.quote(field.getValue()));
        }
        return out.append("\n    }\n  }\n}\n").toString();
    }

    private static String id(JSONObject draft) {
        Object id = draft == null ? null : draft.opt("id");
        if (!(id instanceof String) || ((String) id).isEmpty()) throw new IllegalArgumentException("缺少草稿槽");
        return (String) id;
    }
    private static TreeMap<String, String> fields(JSONObject draft, String id) {
        JSONObject source = draft.optJSONObject("fields");
        if (source == null || source.length() == 0) throw new IllegalArgumentException("缺少草稿原文");
        TreeMap<String, String> result = new TreeMap<>();
        for (Iterator<String> it = source.keys(); it.hasNext();) {
            String slot = it.next(); Object value = source.opt(slot);
            if (!groupId(slot).equals(id) || !(value instanceof String))
                throw new IllegalArgumentException("导出中包含不属于所选草稿的字段");
            result.put(slot, (String) value);
        }
        return result;
    }
    private static JSONObject object(Map<String, String> values) throws JSONException {
        JSONObject result = new JSONObject();
        for (Map.Entry<String, String> entry : values.entrySet()) result.put(entry.getKey(), entry.getValue());
        return result;
    }
    private static String groupId(String slot) {
        if (slot.startsWith("edit-title:") && slot.length() > "edit-title:".length())
            return "edit:" + slot.substring("edit-title:".length());
        if (slot.endsWith(":labels")) {
            String base = slot.substring(0, slot.length() - ":labels".length());
            if (COMPOSER.matcher(base).matches() || base.startsWith("edit:") && base.length() > 5) return base;
        }
        return slot;
    }
    private static String category(String id) {
        if (COMPOSER.matcher(id).matches()) {
            if (id.startsWith("composer:unscheduled_todo")) return "未来待办";
            String[] parts = id.split(":", 4);
            String type = "todo".equals(parts[1]) ? "每日待办" : "life".equals(parts[1]) ? "生活碎碎念"
                    : "work".equals(parts[1]) ? "工作碎碎念" : "备忘录";
            return type + " · " + parts[2] + (id.contains(":copy-") ? " · 独立复制草稿" : "");
        }
        if (id.startsWith("edit:") && id.length() > 5) {
            String entity = id.substring(5);
            String type = entity.startsWith("memo-note:") ? "备忘录编辑" : entity.startsWith("todo:") ? "待办编辑"
                    : entity.startsWith("note-entry:") ? "碎碎念编辑" : entity.startsWith("legacy-life:") ? "生活日记编辑"
                    : entity.startsWith("legacy-work:") ? "工作日记编辑" : "记录编辑";
            return type + " · " + entity;
        }
        return "其他本机草稿 · " + id;
    }
    private static String label(String id, Map<String, String> fields) {
        String preview = fields.get(id);
        if (preview == null || preview.isEmpty()) {
            preview = "";
            for (String value : fields.values()) if (!value.isEmpty()) { preview = value; break; }
        }
        preview = preview.replace('\r', ' ').replace('\n', ' ').replace('\t', ' ');
        int length = preview.codePointCount(0, preview.length());
        if (length > 36) preview = preview.substring(0, preview.offsetByCodePoints(0, 36)) + "…";
        return category(id) + " · " + (preview.isEmpty() ? "空文本草稿" : preview);
    }
}
