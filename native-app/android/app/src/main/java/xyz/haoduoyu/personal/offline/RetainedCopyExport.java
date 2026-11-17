package xyz.haoduoyu.personal.offline;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Read-only export of exactly one entry of state.conflicts, not a state backup.
 *
 * <p>at freezes only the explicitly selected slot; list freezes the entire archive
 * with stricter aggregate limits. Both create immutable JSON strings and never
 * looks up entities, drafts, workspace, or the live operation queue. The original
 * operation and the retained source/target operations already INSIDE that entry
 * are historical evidence, not a queue to execute. No import, replay, resolution,
 * deletion, file, network, or Android API is provided here.
 *
 * <p>Unknown JSON members, nulls, empty strings, array order, and all well-formed
 * Unicode are retained. Object keys are sorted only for deterministic output.
 * This preserves JSONObject values, not the original file's whitespace or number
 * spelling before parsing. Numbers are not converted through double or reparsed.
 * Explicit credential/whole-state fields and unsupported values cause rejection
 * of the entire selection, never redaction or repair. The key checks are a safety
 * guard, NOT a general secret detector: user-written prose may itself be private.
 *
 * <p>The current repository keeps Cookie/CSRF in AndroidApiTransport. Its normal
 * wire headers are only the two note-label protocol selectors. freezeOperation
 * accepts an arbitrary JSONObject, so malformed/history data can still contain
 * credentials in operation.wire.headers or the retained operations' wire headers.
 * These are rejected with their field path, without exposing their values.
 *
 * <p>Callers must pass a stable repository snapshot, not mutate it concurrently
 * with at/list. The selected index must belong to that same snapshot, not a new
 * snapshot obtained after a list has changed. Thereafter Copy has no mutable
 * reference back to the snapshot.
 * Limits fail explicitly; they never truncate the exported original.
 */
public final class RetainedCopyExport {
    public static final int MAX_COPY_BYTES = 4 * 1024 * 1024;
    public static final int MAX_ARCHIVE_BYTES = 16 * 1024 * 1024;
    public static final int MAX_EXPORT_BYTES = 8 * 1024 * 1024;
    public static final int MAX_COPIES = 4096;
    public static final int MAX_DEPTH = 64;
    public static final int MAX_NODES = 100000;
    public static final String FORMAT = "haoduoyu-native-retained-copy-export";
    private static final String NOTICE = "只读保留副本 · 非完整备份。仅含选中的一份冲突及其已保留历史，不含其他冲突、草稿、整库记录、工作台授权或实时同步队列。不能回导、重放或据此自动处理冲突。";

    private RetainedCopyExport() { }

    /** Immutable selection. Keep this object, rather than re-finding by entity_id. */
    public static final class Copy {
        private final String id, label, originalJson, readableSummary;
        private final int sourceIndex;
        private Copy(int sourceIndex, String originalJson, String label, String readableSummary) {
            this.sourceIndex = sourceIndex;
            this.originalJson = originalJson;
            this.id = "conflict:" + sourceIndex + ":" + sha256(originalJson);
            this.label = "第 " + (sourceIndex + 1) + " 份 · " + label;
            this.readableSummary = readableSummary;
        }
        /** Snapshot index + complete-content digest distinguishes same-entity history. */
        public String id() { return id; }
        public String label() { return label; }
        public int sourceIndex() { return sourceIndex; }
        /** Full, validated, immutable JSON; no lossy parse/copy round trip. */
        public String originalJson() { return originalJson; }
    }

    /**
     * Freeze one explicitly selected slot of the same snapshot shown by the UI.
     * Validates the array, index, and selected complete object only. No other slot
     * is read, validated or copied. Full-list count/aggregate limits do not apply;
     * the selected copy still has every per-copy safety, size and shape check.
     * This is not an archive validation result, and never silently skips a slot.
     */
    public static Copy at(JSONObject state, int sourceIndex) {
        return freeze(archive(state), sourceIndex);
    }

    /** Fail closed on any malformed archive slot; never silently skip an entry. */
    public static List<Copy> list(JSONObject state) {
        JSONArray archive = archive(state);
        if (archive.length() > MAX_COPIES) throw invalid("state.conflicts", "超过 4096 份上限");
        List<Copy> copies = new ArrayList<>();
        int total = 0;
        for (int i = 0; i < archive.length(); i++) {
            Copy copy = freeze(archive, i);
            total += utf8Length(copy.originalJson);
            if (total > MAX_ARCHIVE_BYTES) throw invalid("state.conflicts", "冻结副本合计超过 16 MiB");
            copies.add(copy);
        }
        return Collections.unmodifiableList(copies);
    }

    private static JSONArray archive(JSONObject state) {
        if (state == null) throw invalid("state", "缺少本机快照");
        if (!state.has("conflicts")) throw invalid("state.conflicts", "缺少保留副本列表");
        JSONArray archive = state.optJSONArray("conflicts");
        if (archive == null) throw invalid("state.conflicts", "必须是数组");
        return archive;
    }

    private static Copy freeze(JSONArray archive, int sourceIndex) {
        String path = "state.conflicts[" + sourceIndex + "]";
        if (sourceIndex < 0 || sourceIndex >= archive.length()) throw invalid(path, "所选槽超出快照范围，请重新选择");
        Object raw = archive.opt(sourceIndex);
        if (!(raw instanceof JSONObject)) throw invalid(path, "必须是完整冲突对象");
        JSONObject conflict = (JSONObject) raw;
        // Serialize first: bounded traversal rejects cycles, invalid Unicode,
        // unsupported Java values, credentials and accidental whole-state data.
        String frozen = new JsonWriter(MAX_COPY_BYTES).value(conflict, path, 0).finish();
        validateConflict(conflict, path);
        String label = (Boolean.TRUE.equals(conflict.opt("resolved")) ? "已处理" : "待处理")
                + " · " + preview((String) conflict.opt("entity_id"))
                + " · 操作 " + preview((String) conflict.opt("op_id"));
        return new Copy(sourceIndex, frozen, label, summary(conflict));
    }

    /** Select from the same frozen list. Never searches by entity identity. */
    public static Copy select(List<Copy> copies, String selectionId) {
        if (copies == null || selectionId == null || selectionId.isEmpty())
            throw invalid("selection_id", "缺少冻结副本标识");
        Copy found = null;
        for (Copy copy : copies) {
            if (copy == null) throw invalid("selection", "存在空副本");
            if (selectionId.equals(copy.id)) {
                if (found != null) throw invalid("selection_id", "重复标识，不能确定所选副本");
                found = copy;
            }
        }
        if (found == null) throw invalid("selection_id", "此冻结列表没有所选副本，请重新选择");
        return found;
    }

    public static String json(Copy copy, String exportedAt) {
        if (copy == null) throw invalid("selection", "缺少冻结副本");
        validTime(exportedAt);
        String time = new JsonWriter(256).value(exportedAt, "exported_at", 0).finish();
        String output = "{\n  \"format\": \"" + FORMAT + "\",\n  \"version\": 1,\n  \"exported_at\": " + time
                + ",\n  \"complete_backup\": false,\n  \"readonly_copy\": true,\n  \"selection_id\": \"" + copy.id
                + "\",\n  \"source_index\": " + copy.sourceIndex + ",\n  \"conflict\": " + copy.originalJson + "\n}\n";
        return boundedExport(output);
    }

    /** Convenience overload; use text(copy, time) to share one timestamp with JSON. */
    public static String text(Copy copy) { return text(copy, Instant.now().toString()); }

    /** Readable preface followed by the exact complete JSON export, not a projection. */
    public static String text(Copy copy, String exportedAt) {
        String metadata = json(copy, exportedAt);
        return boundedExport("好多鱼 · 单份冲突／保留副本导出\n" + NOTICE + "\n\n" + copy.label
                + "\n选择标识：" + copy.id + "\n导出时间：" + exportedAt
                + "\n\n【便于核对的摘要，字段值使用 JSON 表示】\n" + copy.readableSummary
                + "\n\n下方 JSON 是完整原值。null 表示显式空值，\"\" 表示空文本；未出现的字段仍未出现。"
                + "\n字符串中的换行和控制字符使用 JSON 转义，中文与 emoji 保留。预览标识可能缩短，JSON 原值不缩短。"
                + "\n操作和 wire 仅供核对，不代表授权，也不是待执行指令。\n\n【完整 JSON 元数据开始】\n"
                + metadata + "【完整 JSON 元数据结束】\n");
    }

    private static void validateConflict(JSONObject c, String p) {
        String entity = requiredString(c, "entity_id", p, true);
        String op = requiredString(c, "op_id", p, true);
        requiredString(c, "created_at", p, false);
        requiredString(c, "reason", p, false);
        if (!(c.opt("resolved") instanceof Boolean)) throw invalid(p + ".resolved", "必须是布尔值");
        record(c, "baseline", p, entity, true, true);
        record(c, "local", p, entity, false, true);
        record(c, "remote", p, entity, true, true);
        JSONObject operation = requiredObject(c, "operation", p);
        validateOperation(operation, p + ".operation", entity);
        if (!op.equals(operation.opt("op_id"))) throw invalid(p + ".operation.op_id", "与冲突操作标识不一致");
        if (c.has("labels_remote") && c.opt("labels_remote") != JSONObject.NULL && c.optJSONObject("labels_remote") == null)
            throw invalid(p + ".labels_remote", "必须是对象或显式 null");
        if (c.has("labels_remote_verified") && !(c.opt("labels_remote_verified") instanceof Boolean))
            throw invalid(p + ".labels_remote_verified", "必须是布尔值，不能猜测核实状态");
        operations(c, "retained_operations", p, entity);
        JSONObject payload = operation.optJSONObject("payload");
        String target = null;
        if (payload.has("target_key")) target = requiredString(payload, "target_key", p + ".operation.payload", true);
        JSONObject localTarget = record(c, "transition_target_local", p, target, false, false);
        if (localTarget != null) target = (String) localTarget.opt("entity_id");
        JSONObject remoteTarget = record(c, "transition_remote_target", p, target, true, false);
        if (target == null && remoteTarget != null) target = (String) remoteTarget.opt("entity_id");
        if (c.has("transition_target_operations") && target == null)
            throw invalid(p + ".transition_target_operations", "缺少可核对的目标标识");
        operations(c, "transition_target_operations", p, target);
    }

    private static JSONObject record(JSONObject owner, String name, String path, String entity, boolean nullable, boolean required) {
        if (!owner.has(name)) {
            if (required) throw invalid(path + "." + name, "字段缺失，不能伪造 null");
            return null;
        }
        if (nullable && owner.opt(name) == JSONObject.NULL) return null;
        JSONObject row = requiredObject(owner, name, path);
        String identity = requiredString(row, "entity_id", path + "." + name, true);
        if (entity != null && !entity.equals(identity)) throw invalid(path + "." + name + ".entity_id", "副本身份不一致");
        return row;
    }

    private static void validateOperation(JSONObject operation, String path, String entity) {
        requiredString(operation, "op_id", path, true);
        String identity = requiredString(operation, "entity_id", path, true);
        if (entity != null && !entity.equals(identity)) throw invalid(path + ".entity_id", "操作不属于所选源或目标");
        requiredString(operation, "action", path, true);
        requiredString(operation, "status", path, true);
        JSONObject payload = requiredObject(operation, "payload", path);
        if (!identity.equals(requiredString(payload, "entity_id", path + ".payload", true)))
            throw invalid(path + ".payload.entity_id", "操作内容身份不一致");
        // enqueue stores wire:null before the first request. A conflict can be
        // detected locally before transport, and retained queued work is valid.
        if (operation.has("wire") && operation.opt("wire") != JSONObject.NULL && operation.optJSONObject("wire") == null
                || "frozen".equals(operation.opt("status")) && operation.optJSONObject("wire") == null)
            throw invalid(path + ".wire", "原请求必须是对象；未冻结操作可保留显式 null");
    }

    private static void operations(JSONObject c, String name, String path, String entity) {
        if (!c.has(name)) return;
        JSONArray values = c.optJSONArray(name);
        if (values == null) throw invalid(path + "." + name, "必须是已保留操作数组");
        for (int i = 0; i < values.length(); i++) {
            JSONObject value = values.optJSONObject(i);
            if (value == null) throw invalid(path + "." + name + "[" + i + "]", "必须是操作对象");
            validateOperation(value, path + "." + name + "[" + i + "]", entity);
        }
    }

    private static String requiredString(JSONObject value, String name, String path, boolean nonempty) {
        Object item = value.opt(name);
        if (!(item instanceof String) || nonempty && ((String) item).isEmpty())
            throw invalid(path + "." + name, nonempty ? "必须是非空原始字符串" : "必须是原始字符串");
        return (String) item;
    }
    private static JSONObject requiredObject(JSONObject value, String name, String path) {
        JSONObject object = value.optJSONObject(name);
        if (object == null) throw invalid(path + "." + name, "必须是对象");
        return object;
    }
    private static void validTime(String time) {
        if (time == null || time.isEmpty() || time.length() > 64) throw invalid("exported_at", "缺少有效导出时间");
        try { Instant.parse(time); }
        catch (DateTimeParseException bad) { throw invalid("exported_at", "必须是 ISO-8601 时间"); }
    }
    private static String boundedExport(String text) {
        if (utf8Length(text) > MAX_EXPORT_BYTES) throw invalid("export", "导出超过 8 MiB");
        return text;
    }
    private static int utf8Length(String text) { return text.getBytes(StandardCharsets.UTF_8).length; }
    private static String sha256(String value) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8));
            StringBuilder out = new StringBuilder(64);
            for (byte b : digest) out.append(String.format(Locale.ROOT, "%02x", b & 255));
            return out.toString();
        } catch (NoSuchAlgorithmException impossible) { throw new IllegalStateException("SHA-256 unavailable", impossible); }
    }
    private static String preview(String value) {
        StringBuilder out = new StringBuilder();
        int index = 0, count = 0;
        while (index < value.length() && count++ < 36) {
            int cp = value.codePointAt(index); index += Character.charCount(cp);
            if (Character.isISOControl(cp) || Character.getType(cp) == Character.FORMAT) out.append(' ');
            else out.appendCodePoint(cp);
        }
        if (index < value.length()) out.append('…');
        return out.toString();
    }
    private static IllegalArgumentException invalid(String path, String reason) {
        return new IllegalArgumentException("不能导出保留副本：" + path + "：" + reason + "；原数据未改变");
    }

    /** Bounded lossless JSON writer. JSONObject.toString can swallow errors or coerce arbitrary objects. */
    private static final class JsonWriter {
        final int limit;
        int bytes, nodes;
        final StringBuilder out = new StringBuilder();
        final IdentityHashMap<Object, Boolean> ancestors = new IdentityHashMap<>();
        JsonWriter(int limit) { this.limit = limit; }
        String finish() { return out.toString(); }
        JsonWriter value(Object value, String path, int depth) {
            if (++nodes > MAX_NODES) throw invalid(path, "超过 100000 个 JSON 值");
            if (depth > MAX_DEPTH) throw invalid(path, "嵌套超过 64 层");
            if (value == JSONObject.NULL) append("null", path);
            else if (value instanceof String) string((String) value, path);
            else if (value instanceof Boolean) append(value.toString(), path);
            else if (value instanceof Number) number((Number) value, path);
            else if (value instanceof JSONObject || value instanceof JSONArray) {
                if (ancestors.put(value, Boolean.TRUE) != null) throw invalid(path, "存在循环引用");
                if (value instanceof JSONObject) object((JSONObject) value, path, depth);
                else array((JSONArray) value, path, depth);
                ancestors.remove(value);
            } else throw invalid(path, "不是可完整保留的 JSON 值");
            return this;
        }
        void object(JSONObject object, String path, int depth) {
            if (object.length() > MAX_NODES - nodes) throw invalid(path, "JSON 字段过多");
            List<String> keys = new ArrayList<>();
            for (Iterator<String> it = object.keys(); it.hasNext();) keys.add(it.next());
            Collections.sort(keys);
            append("{", path);
            boolean comma = false;
            for (String key : keys) {
                String field = path + "[" + safePathKey(key) + "]";
                checkField(key, field);
                if (comma) append(",", path);
                string(key, field); append(":", path);
                if ("headers".equalsIgnoreCase(key) && path.endsWith("[\"wire\"]")) checkHeaders(object.opt(key), field);
                value(object.opt(key), field, depth + 1);
                comma = true;
            }
            append("}", path);
        }
        void array(JSONArray array, String path, int depth) {
            if (array.length() > MAX_NODES - nodes) throw invalid(path, "JSON 数组过长");
            append("[", path);
            for (int i = 0; i < array.length(); i++) {
                if (i > 0) append(",", path);
                value(array.opt(i), path + "[" + i + "]", depth + 1);
            }
            append("]", path);
        }
        void number(Number value, String path) {
            Class<?> type = value.getClass();
            if (!(type == Byte.class || type == Short.class || type == Integer.class || type == Long.class
                    || type == BigInteger.class || type == BigDecimal.class || type == Double.class || type == Float.class))
                throw invalid(path, "不支持的数字类型");
            if (type == Double.class && !Double.isFinite(value.doubleValue())
                    || type == Float.class && !Float.isFinite(value.floatValue())) throw invalid(path, "非有限数字");
            append(value.toString(), path);
        }
        void string(String text, String path) {
            if (text.length() > limit - bytes) throw invalid(path, "副本超过字节上限");
            append("\"", path);
            for (int i = 0; i < text.length(); i++) {
                char ch = text.charAt(i);
                switch (ch) {
                    case '"': append("\\\"", path); break;
                    case '\\': append("\\\\", path); break;
                    case '\b': append("\\b", path); break;
                    case '\f': append("\\f", path); break;
                    case '\n': append("\\n", path); break;
                    case '\r': append("\\r", path); break;
                    case '\t': append("\\t", path); break;
                    default:
                        if (ch < 0x20) append(String.format(Locale.ROOT, "\\u%04x", (int) ch), path);
                        else if (Character.isHighSurrogate(ch)) {
                            if (i + 1 >= text.length() || !Character.isLowSurrogate(text.charAt(i + 1)))
                                throw invalid(path, "Unicode 代理对不完整");
                            room(4, path); out.append(ch).append(text.charAt(++i));
                        } else if (Character.isLowSurrogate(ch)) throw invalid(path, "Unicode 代理对不完整");
                        else { room(ch <= 0x7f ? 1 : ch <= 0x7ff ? 2 : 3, path); out.append(ch); }
                }
            }
            append("\"", path);
        }
        void append(String text, String path) { room(utf8Length(text), path); out.append(text); }
        void room(int count, String path) {
            if (count > limit - bytes) throw invalid(path, "副本超过字节上限");
            bytes += count;
        }
    }

    private static String summary(JSONObject conflict) {
        StringBuilder out = new StringBuilder();
        summaryField(out, "原因", conflict, "reason");
        summaryField(out, "建立时间", conflict, "created_at");
        summaryField(out, "已处理", conflict, "resolved");
        summaryField(out, "标签核实状态", conflict, "labels_remote_verified");
        summaryField(out, "处理方式", conflict, "resolution");
        for (String name : new String[]{"baseline", "local", "remote", "transition_target_local", "transition_remote_target"}) {
            out.append('\n').append(name).append("：");
            if (!conflict.has(name)) { out.append("字段未出现\n"); continue; }
            if (conflict.opt(name) == JSONObject.NULL) { out.append("null\n"); continue; }
            out.append("记录对象（完整字段见下方 JSON）\n");
            JSONObject row = conflict.optJSONObject(name);
            for (String field : new String[]{"entity_id", "title", "text", "body"})
                if (row.has(field)) summaryField(out, "  " + field, row, field);
        }
        return out.toString();
    }
    private static void summaryField(StringBuilder out, String label, JSONObject value, String key) {
        out.append(label).append("：");
        if (!value.has(key)) { out.append("字段未出现\n"); return; }
        String json = new JsonWriter(MAX_COPY_BYTES).value(value.opt(key), "summary", 0).finish();
        if (json.codePointCount(0, json.length()) > 600)
            out.append(json, 0, json.offsetByCodePoints(0, 600)).append("…〔摘要已缩短，完整原值见 JSON〕");
        else out.append(json);
        out.append('\n');
    }

    private static String safePathKey(String key) {
        // Diagnostics never contain values; key previews escape control/format chars.
        if (key == null) throw invalid("JSON key", "空字段名");
        StringBuilder out = new StringBuilder("\"");
        int end = Math.min(80, key.length());
        for (int i = 0; i < end; i++) {
            char c = key.charAt(i);
            if (c < 0x20 || Character.isSurrogate(c) || Character.getType(c) == Character.FORMAT)
                out.append(String.format(Locale.ROOT, "\\u%04x", (int) c));
            else if (c == '"' || c == '\\') out.append('\\').append(c);
            else out.append(c);
        }
        return out.append(key.length() > end ? "…\"" : "\"").toString();
    }
    private static void checkField(String key, String path) {
        if (key.length() > MAX_COPY_BYTES) throw invalid(path, "字段名超过字节上限");
        String normalized = key.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]", "");
        if (normalized.endsWith("password") || normalized.endsWith("passwd") || normalized.endsWith("passphrase")
                || normalized.endsWith("credential") || normalized.endsWith("credentials") || normalized.endsWith("secret")
                || normalized.equals("secrets") || normalized.endsWith("secretkey")
                || normalized.endsWith("authorization") || normalized.endsWith("cookie") || normalized.endsWith("cookies")
                || normalized.equals("csrf") || normalized.endsWith("csrftoken") || normalized.endsWith("xsrftoken")
                || normalized.equals("token") || normalized.endsWith("accesstoken") || normalized.endsWith("refreshtoken")
                || normalized.endsWith("sessiontoken") || normalized.endsWith("authtoken") || normalized.endsWith("idtoken")
                || normalized.endsWith("bearertoken") || normalized.endsWith("apitoken") || normalized.endsWith("recoverytoken")
                || normalized.endsWith("recoverycode") || normalized.endsWith("recoverycodes") || normalized.endsWith("authenticationpin")
                || normalized.endsWith("apikey") || normalized.endsWith("privatekey") || normalized.equals("session")
                || normalized.equals("sessionid") || normalized.equals("auth") || normalized.equals("authentication"))
            throw invalid(path, "疑似凭据或授权字段，不允许夹带；请单独核对");
        if (normalized.equals("workspace") || normalized.equals("uploadconsented") || normalized.equals("entities")
                || normalized.equals("drafts") || normalized.equals("conflicts") || normalized.equals("operations")
                || normalized.equals("outbox") || normalized.equals("queue") || normalized.equals("syncstage"))
            throw invalid(path, "包含超出单份副本范围的状态或授权字段");
    }
    private static void checkHeaders(Object value, String path) {
        if (!(value instanceof JSONObject)) throw invalid(path, "无法核对原请求头");
        JSONObject headers = (JSONObject) value;
        for (Iterator<String> it = headers.keys(); it.hasNext();) {
            String name = it.next(); Object header = headers.opt(name);
            if (!("X-Note-Labels-Version".equals(name) && "3".equals(header)
                    || "X-Note-Labels-Archive".equals(name) && "1".equals(header)))
                throw invalid(path + "[" + safePathKey(name) + "]", "不是已核实的非凭据协议头");
        }
    }
}
