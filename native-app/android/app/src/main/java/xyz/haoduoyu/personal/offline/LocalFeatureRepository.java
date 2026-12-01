package xyz.haoduoyu.personal.offline;

import org.json.JSONArray;
import org.json.JSONObject;

import java.time.Instant;
import java.time.LocalDate;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;

/**
 * Standalone native catalogs, deliberately separate from the verified remote
 * label/template protocols. No transport, account binding or upload permission
 * lives here. Every write uses the same core SQLite owner and commit boundary.
 */
public final class LocalFeatureRepository {
    public static final String NAMESPACE = "native_local_features_v1";
    private static final String LIFE = "生活", WORK = "工作";
    private static final int MAX_CUSTOM_LABELS = 200, MAX_TEMPLATES = 2000, MAX_USES = 10000;
    private static final long MAX_VERSION = 9007199254740991L;
    private final LocalRepository core;

    private interface Mutation { void apply(JSONObject features) throws Exception; }

    public LocalFeatureRepository(LocalRepository repository) {
        if (repository == null) throw new IllegalArgumentException("Repository required");
        core = repository;
    }

    /** A detached local view. Merely opening it does not write a database section. */
    public JSONObject snapshot() throws Exception {
        synchronized (core) { return normalized(core.nativeFeaturesState()); }
    }

    /** Both built-ins first, then custom labels in stable UTF-16 order; includes archives. */
    public JSONArray labels() throws Exception {
        JSONObject catalog = snapshot().getJSONObject("labels");
        JSONArray result = new JSONArray().put(JsonUtil.copy(catalog.getJSONObject(LIFE)))
                .put(JsonUtil.copy(catalog.getJSONObject(WORK)));
        for (String name : JsonUtil.keys(catalog))
            if (!builtin(name)) result.put(JsonUtil.copy(catalog.getJSONObject(name)));
        return result;
    }

    /** Only active choices; archiving never edits existing note label associations. */
    public JSONArray availableLabelNames() throws Exception {
        JSONObject catalog = snapshot().getJSONObject("labels");
        JSONArray result = new JSONArray();
        for (String name : JsonUtil.keys(catalog))
            if (!catalog.getJSONObject(name).getBoolean("archived")) result.put(name);
        return result;
    }

    public String createLabel(String value) throws Exception {
        String name = NoteLabelsProtocol.normalizeCustomName(value);
        synchronized (core) {
            JSONObject catalog = snapshot().getJSONObject("labels");
            JSONObject existing = catalog.optJSONObject(name);
            if (existing != null) {
                if (existing.getBoolean("archived")) throw new IllegalStateException("该标签已归档，请恢复原标签");
                return name;
            }
            mutate(features -> {
                JSONObject labels = features.getJSONObject("labels");
                if (labels.length() - 2 >= MAX_CUSTOM_LABELS)
                    throw new IllegalStateException("本机自建标签最多 200 个，归档标签也保留在目录内");
                labels.put(name, labelRow(name, false, Instant.now().toString()));
            });
            return name;
        }
    }

    public void archiveLabel(String value) throws Exception { setLabelArchived(value, true); }
    public void restoreLabel(String value) throws Exception { setLabelArchived(value, false); }

    private void setLabelArchived(String value, boolean archived) throws Exception {
        String name = labelName(value);
        synchronized (core) {
            JSONObject before = snapshot().getJSONObject("labels").optJSONObject(name);
            if (before == null) throw new IllegalArgumentException("本机标签不存在");
            if (before.getBoolean("archived") == archived) return;
            mutate(features -> {
                JSONObject row = features.getJSONObject("labels").getJSONObject(name);
                String now = Instant.now().toString();
                row.put("archived", archived).put("version", nextVersion(row))
                        .put("updated_at", now).put("archived_at", archived ? now : JSONObject.NULL);
            });
        }
    }

    /** Deleted templates remain recoverable in snapshot(), but are not offered as choices. */
    public JSONArray templates(boolean includeArchived) throws Exception {
        JSONObject templates = snapshot().getJSONObject("templates");
        JSONArray result = new JSONArray();
        for (String id : JsonUtil.keys(templates)) {
            JSONObject row = templates.getJSONObject(id);
            if (!row.getBoolean("deleted") && (includeArchived || !row.getBoolean("archived")))
                result.put(JsonUtil.copy(row));
        }
        return result;
    }

    /** Includes a recoverable tombstone when this id was deleted. */
    public JSONObject template(String id) throws Exception {
        uuid(id);
        return JsonUtil.copy(snapshot().getJSONObject("templates").optJSONObject(id));
    }

    public String createTemplate(String value) throws Exception {
        String text = todoText(value), id = UUID.randomUUID().toString();
        mutate(features -> {
            addTemplate(features,id,text);
        });
        return id;
    }

    static void addTemplate(JSONObject features,String id,String text) throws Exception {
            JSONObject templates = features.getJSONObject("templates");
            if (templates.length() >= MAX_TEMPLATES)
                throw new IllegalStateException("本机常用事项已达安全容量，原归档和删除记录保留");
            String now = Instant.now().toString();
            templates.put(id, new JSONObject().put("id", id).put("text", text).put("version", 1)
                    .put("archived", false).put("deleted", false).put("created_at", now).put("updated_at", now)
                    .put("archived_at", JSONObject.NULL).put("deleted_at", JSONObject.NULL));
    }

    public void renameTemplate(String id, String value, long expectedVersion) throws Exception {
        uuid(id); version(expectedVersion);
        String text = todoText(value);
        mutate(features -> {
            JSONObject row = templateIn(features, id, expectedVersion);
            if (row.getBoolean("deleted")) throw new IllegalStateException("常用事项已删除，请先恢复");
            if (text.equals(row.getString("text"))) return;
            row.put("text", text).put("version", nextVersion(row)).put("updated_at", Instant.now().toString());
        });
    }

    public void archiveTemplate(String id, long expectedVersion) throws Exception {
        changeTemplateState(id, expectedVersion, "archive");
    }

    /** Restore uses the same identity, including after recoverable deletion. */
    public void restoreTemplate(String id, long expectedVersion) throws Exception {
        changeTemplateState(id, expectedVersion, "restore");
    }

    /** Local tombstone only. Previously created todos and their history are never deleted. */
    public void deleteTemplate(String id, long expectedVersion) throws Exception {
        changeTemplateState(id, expectedVersion, "delete");
    }

    private void changeTemplateState(String id, long expectedVersion, String action) throws Exception {
        uuid(id); version(expectedVersion);
        mutate(features -> {
            JSONObject row = templateIn(features, id, expectedVersion);
            boolean archived = row.getBoolean("archived"), deleted = row.getBoolean("deleted");
            if ("archive".equals(action) && deleted) throw new IllegalStateException("常用事项已删除，请先恢复");
            if ("archive".equals(action) && archived || "delete".equals(action) && deleted
                    || "restore".equals(action) && !archived && !deleted) return;
            String now = Instant.now().toString();
            row.put("version", nextVersion(row)).put("updated_at", now);
            if ("archive".equals(action)) row.put("archived", true).put("archived_at", now);
            else if ("delete".equals(action)) row.put("deleted", true).put("deleted_at", now);
            else row.put("archived", false).put("deleted", false)
                    .put("archived_at", JSONObject.NULL).put("deleted_at", JSONObject.NULL);
        });
    }

    /**
     * Repeated use on the same date returns the original todo key, even after a
     * rename/archive/delete or a todo soft deletion. It never invents a second
     * entity. An intentional new use on another date captures the current text.
     */
    public String useTemplate(String id, String date) throws Exception {
        uuid(id); day(date);
        synchronized (core) {
            JSONObject features = snapshot();
            String logicalKey = useKey(id, date);
            JSONObject existing = features.getJSONObject("uses").optJSONObject(logicalKey);
            if (existing != null) {
                String key = existing.getString("todo_key");
                JSONObject entry = core.snapshot().getJSONObject("entities").optJSONObject(key);
                if (entry == null || !"todo".equals(entry.getJSONObject("local").optString("source"))
                        || !date.equals(entry.getJSONObject("local").optString("date")))
                    throw new IllegalStateException("原常用关联的待办无法核实，未重复新建");
                return key;
            }
            JSONObject template = templateIn(features, id, -1);
            if (template.getBoolean("deleted") || template.getBoolean("archived"))
                throw new IllegalStateException("请先恢复该常用事项，再加入新的日期");
            if (features.getJSONObject("uses").length() >= MAX_USES)
                throw new IllegalStateException("本机常用事项历史已达安全容量，原关联保留");
            final String text = template.getString("text");
            final long templateVersion = template.getLong("version");
            return core.createTodoWithNativeFeatures(date, text, (raw, key) -> {
                JSONObject next = normalized(raw);
                next.getJSONObject("uses").put(logicalKey, new JSONObject().put("template_id", id)
                        .put("date", date).put("todo_key", key).put("text", text)
                        .put("template_version", templateVersion).put("created_at", Instant.now().toString()));
                validate(next);
            });
        }
    }

    public JSONObject associationForTodo(String todoKey) throws Exception {
        if (todoKey == null) return null;
        JSONObject uses = snapshot().getJSONObject("uses");
        for (String key : JsonUtil.keys(uses)) {
            JSONObject row = uses.getJSONObject(key);
            if (todoKey.equals(row.getString("todo_key"))) return JsonUtil.copy(row);
        }
        return null;
    }

    public JSONArray associationsForDate(String date) throws Exception {
        day(date);
        JSONObject uses = snapshot().getJSONObject("uses");
        JSONArray result = new JSONArray();
        for (String key : JsonUtil.keys(uses)) {
            JSONObject row = uses.getJSONObject(key);
            if (date.equals(row.getString("date"))) result.put(JsonUtil.copy(row));
        }
        return result;
    }

    /** Standalone daily-todo notes, intentionally never sent through the older remote protocol. */
    public JSONObject todoRemark(String todoKey, String date) throws Exception {
        return TodoRemarks.read(snapshot(), todoKey, date);
    }

    /** The live target, local CAS, note and frozen-draft consumption share one owner lock/commit. */
    public TodoRemarks.Saved saveTodoRemark(TodoRemarks.Draft draft) throws Exception {
        if (draft == null) throw new IllegalArgumentException("备注草稿无效");
        TodoRemarks.requireText(draft.text);
        synchronized (core) {
            TodoRemarks.requireLiveTarget(core.snapshot(), draft);
            final long[] savedVersion = new long[1];
            boolean consumed = core.mutateNativeFeaturesFromDraft(draft.slot(), draft.encode(), raw -> {
                JSONObject features = normalized(raw);
                savedVersion[0] = TodoRemarks.saveIn(features, draft);
                validate(features);
            });
            return new TodoRemarks.Saved(savedVersion[0], consumed);
        }
    }

    public String completedMode() throws Exception { return snapshot().getString("completed_mode"); }

    /** A catalog default must not replace an existing legacy display preference. */
    public boolean hasExplicitCompletedMode() throws Exception { return snapshot().optBoolean("completed_mode_explicit", false); }

    public void setCompletedMode(String mode) throws Exception {
        if (!mode(mode)) throw new IllegalArgumentException("本机完成项显示方式无效");
        mutate(features -> features.put("completed_mode", mode).put("completed_mode_explicit", true));
    }

    private void mutate(Mutation mutation) throws Exception {
        synchronized (core) {
            core.mutateNativeFeatures(raw -> {
                JSONObject features = normalized(raw);
                mutation.apply(features);
                validate(features);
            });
        }
    }

    static JSONObject normalized(JSONObject raw) throws Exception {
        if (raw.length() == 0) {
            raw.put("schema", 1).put("labels", new JSONObject()
                            .put(LIFE, labelRow(LIFE, true, null)).put(WORK, labelRow(WORK, true, null)))
                    .put("templates", new JSONObject()).put("uses", new JSONObject()).put("completed_mode", "strike").put("completed_mode_explicit", false);
        }
        validate(raw);
        return raw;
    }

    private static JSONObject labelRow(String name, boolean builtin, String now) throws Exception {
        return new JSONObject().put("name", name).put("builtin", builtin).put("archived", false).put("version", 1)
                .put("created_at", now == null ? JSONObject.NULL : now).put("updated_at", now == null ? JSONObject.NULL : now)
                .put("archived_at", JSONObject.NULL);
    }

    /** Fail closed on an unknown or malformed local namespace; do not reset it or touch other domains. */
    private static void validate(JSONObject features) throws Exception {
        if (!(features.opt("schema") instanceof Integer) || features.getInt("schema") != 1
                || features.optJSONObject("labels") == null || features.optJSONObject("templates") == null
                || features.optJSONObject("uses") == null || !mode(features.optString("completed_mode"))
                || features.has("completed_mode_explicit") && !(features.opt("completed_mode_explicit") instanceof Boolean))
            throw invalid();
        TodoRemarks.validate(features);
        JSONObject labels = features.getJSONObject("labels"), templates = features.getJSONObject("templates"), uses = features.getJSONObject("uses");
        if (labels.length() > MAX_CUSTOM_LABELS + 2 || !labels.has(LIFE) || !labels.has(WORK)
                || templates.length() > MAX_TEMPLATES || uses.length() > MAX_USES) throw invalid();
        for (String name : JsonUtil.keys(labels)) {
            JSONObject row = labels.optJSONObject(name);
            if (row == null || !name.equals(labelName(name)) || !name.equals(row.opt("name"))
                    || !(row.opt("builtin") instanceof Boolean) || row.getBoolean("builtin") != builtin(name)
                    || !(row.opt("archived") instanceof Boolean)) throw invalid();
            integer(row.opt("version"));
            timestamp(row, "created_at", builtin(name)); timestamp(row, "updated_at", builtin(name));
            timestamp(row, "archived_at", !row.getBoolean("archived"));
            if (!row.getBoolean("archived") && !row.isNull("archived_at")) throw invalid();
        }
        for (String id : JsonUtil.keys(templates)) {
            uuid(id);
            JSONObject row = templates.optJSONObject(id);
            if (row == null || !id.equals(row.opt("id")) || !(row.opt("text") instanceof String)
                    || !row.getString("text").equals(todoText(row.getString("text")))
                    || !(row.opt("archived") instanceof Boolean) || !(row.opt("deleted") instanceof Boolean)) throw invalid();
            integer(row.opt("version"));
            timestamp(row, "created_at", false); timestamp(row, "updated_at", false);
            timestamp(row, "archived_at", !row.getBoolean("archived"));
            timestamp(row, "deleted_at", !row.getBoolean("deleted"));
            if (!row.getBoolean("archived") && !row.isNull("archived_at")
                    || !row.getBoolean("deleted") && !row.isNull("deleted_at")) throw invalid();
        }
        Set<String> todos = new HashSet<>();
        for (String key : JsonUtil.keys(uses)) {
            JSONObject row = uses.optJSONObject(key);
            if (row == null || !(row.opt("template_id") instanceof String) || !(row.opt("date") instanceof String)
                    || !(row.opt("todo_key") instanceof String) || !(row.opt("text") instanceof String)) throw invalid();
            String id = row.getString("template_id"), date = row.getString("date"), todo = row.getString("todo_key");
            day(date);
            if (!templates.has(id) || !useKey(id, date).equals(key) || !todo.startsWith("todo:")
                    || !todos.add(todo) || !row.getString("text").equals(todoText(row.getString("text")))) throw invalid();
            uuid(todo.substring(5)); integer(row.opt("template_version")); timestamp(row, "created_at", false);
        }
    }

    private static JSONObject templateIn(JSONObject features, String id, long expectedVersion) throws Exception {
        JSONObject row = features.getJSONObject("templates").optJSONObject(id);
        if (row == null) throw new IllegalArgumentException("本机常用事项不存在");
        if (expectedVersion >= 0 && row.getLong("version") != expectedVersion)
            throw new IllegalStateException("常用事项版本已变化，请重新读取；原资料未覆盖");
        return row;
    }

    private static long nextVersion(JSONObject row) throws Exception {
        long value = row.getLong("version");
        if (value >= MAX_VERSION) throw new IllegalStateException("本机目录版本已达安全上限，原记录保留");
        return value + 1;
    }

    private static void integer(Object value) {
        if (!(value instanceof Integer || value instanceof Long || value instanceof Short || value instanceof Byte)) throw invalid();
        version(((Number) value).longValue());
    }

    private static void version(long value) {
        if (value < 1 || value > MAX_VERSION) throw new IllegalArgumentException("本机目录版本无效");
    }

    private static void timestamp(JSONObject row, String field, boolean nullable) {
        if (!row.has(field)) throw invalid();
        if (nullable && row.isNull(field)) return;
        Object value = row.opt(field);
        if (!(value instanceof String)) throw invalid();
        try { Instant.parse((String) value); } catch (RuntimeException malformed) { throw invalid(); }
    }

    private static String labelName(String value) {
        return NoteLabelsProtocol.normalizeLabels(new JSONArray().put(value)).optString(0, "");
    }

    private static boolean builtin(String name) { return LIFE.equals(name) || WORK.equals(name); }
    private static String useKey(String id, String date) { return id + "@" + date; }
    private static boolean mode(String value) { return "strike".equals(value) || "hide".equals(value); }

    private static void uuid(String value) {
        try { if (value == null || !UUID.fromString(value).toString().equals(value)) throw invalid(); }
        catch (RuntimeException bad) { throw new IllegalArgumentException("本机常用事项标识无效", bad); }
    }

    private static void day(String value) {
        try {
            LocalDate parsed = LocalDate.parse(value);
            if (parsed.getYear() < 1 || parsed.getYear() > 9999 || !parsed.toString().equals(value)) throw invalid();
        } catch (RuntimeException bad) { throw new IllegalArgumentException("日期需为有效的 YYYY-MM-DD", bad); }
    }

    /** Same editable text bounds/Unicode rules as a new core todo, without a server dependency. */
    private static String todoText(String value) {
        if (value == null) throw new IllegalArgumentException("请输入 1–500 字的常用事项");
        for (int index = 0; index < value.length(); index++) {
            char ch = value.charAt(index);
            if (ch < 0x20 && ch != '\n' && ch != '\r' && ch != '\t' || ch == 0x7f)
                throw new IllegalArgumentException("常用事项包含不支持的控制字符");
            if (Character.isHighSurrogate(ch)) {
                if (index + 1 >= value.length() || !Character.isLowSurrogate(value.charAt(++index)))
                    throw new IllegalArgumentException("文字编码不完整");
            } else if (Character.isLowSurrogate(ch)) throw new IllegalArgumentException("文字编码不完整");
        }
        String text = value.replaceAll("^[\\x09-\\x0D\\x20\\u00A0\\u1680\\u2000-\\u200A\\u2028\\u2029\\u202F\\u205F\\u3000\\uFEFF]+|[\\x09-\\x0D\\x20\\u00A0\\u1680\\u2000-\\u200A\\u2028\\u2029\\u202F\\u205F\\u3000\\uFEFF]+$", "");
        if (text.isEmpty() || text.length() > 500) throw new IllegalArgumentException("请输入 1–500 字的常用事项");
        return text;
    }

    private static IllegalStateException invalid() {
        return new IllegalStateException("本机功能目录格式无法识别，原资料保留，未重置");
    }
}
