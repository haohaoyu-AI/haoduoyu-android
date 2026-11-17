package xyz.haoduoyu.personal.modules;

import java.io.IOException;
import java.time.Instant;
import java.util.HashSet;
import java.util.Iterator;
import java.util.Set;
import org.json.JSONArray;
import org.json.JSONObject;
import xyz.haoduoyu.personal.offline.JsonUtil;

/** Inert, selected-unit export contract. No store, identity, transport or filesystem access.
 * A complete selected unit is not a complete module/device backup. */
public final class SelectedModuleBackup {
    public static final String FORMAT = "haoduoyu-native-module-backup";
    private static final String EXCLUDED = "not_included_not_checked";
    private SelectedModuleBackup() { }

    public static JSONObject document(String module, String identity, JSONObject section, String exportedAt) throws Exception {
        JSONObject coverage = new JSONObject().put("kind", "selected_unit").put("core", "not_included")
                .put("module", module).put("identity", identity).put("other_units", EXCLUDED).put("other_modules", EXCLUDED);
        JSONObject result = new JSONObject().put("format", FORMAT).put("version", 1).put("exported_at", exportedAt)
                .put("coverage", coverage).put("module_copy", copy(section, 0, new int[1]));
        validate(result);
        return result;
    }

    /** Validates without changing the input. Unknown outer metadata remains inert and retainable. */
    public static void validate(JSONObject document) throws Exception {
        interrupted();
        if (document == null || !FORMAT.equals(document.opt("format")) || !Integer.valueOf(1).equals(document.opt("version"))
                || document.has("state") || document.has("independent_modules")) throw invalid("所选模块备份格式不支持");
        for (String key : new String[]{"review", "ai_reports", "reminders", "diagnosis"})
            if (document.has(key)) throw invalid("所选模块备份不能混入其他模块容器");
        stamp(document.opt("exported_at"));
        JSONObject coverage = document.optJSONObject("coverage");
        if (coverage == null || coverage.length() != 6 || !"selected_unit".equals(coverage.opt("kind"))
                || !"not_included".equals(coverage.opt("core")) || !EXCLUDED.equals(coverage.opt("other_units"))
                || !EXCLUDED.equals(coverage.opt("other_modules")) || !(coverage.opt("module") instanceof String)
                || !(coverage.opt("identity") instanceof String)) throw invalid("所选范围与未包含范围无法核验");
        validateSection(coverage.getString("module"), coverage.getString("identity"), document.optJSONObject("module_copy"));
    }

    static void validateSection(String module, String identity, JSONObject section) throws Exception {
        interrupted();
        if (!knownModule(module) || identity == null || identity.isEmpty() || identity.length() > 4096
                || section == null || !"present".equals(section.opt("status"))) throw invalid("所选单元缺失或类型不支持");
        stamp(section.opt("captured_at"));
        for (String key : new String[]{"state", "independent_modules", "review", "ai_reports", "reminders", "diagnosis"})
            if (section.has(key)) throw invalid("所选单元不能混入其他模块容器");
        JSONArray entries = section.optJSONArray("entries");
        if (entries == null || entries.length() != 1) throw invalid("必须完整保留一个实际存在的所选单元");
        JSONObject entry = entries.optJSONObject(0);
        if (entry == null || !identity.equals(entry.opt("identity")) || !(entry.opt("provenance") instanceof JSONObject)
                || !(entry.opt("data") instanceof JSONObject)) throw invalid("所选单元与副本标识不一致");
        integer(entry.opt("saved_at"));
        JSONObject data = entry.getJSONObject("data");
        switch (module) {
            case "review":
                if (!identity.equals(ReviewReader.account(identity))) throw invalid("复盘账号标识不规范");
                ContentReviewLocalStore.validate(data, identity); break;
            case "ai_reports":
                if (!"ai_reports".equals(identity)) throw invalid("日报集合标识不一致");
                AiDailyPresentation.validateReports(ModuleData.complete(data)); break;
            case "reminders":
                RemindersReader.requireDay(identity); ReminderPresentation.cards(ModuleData.complete(data), identity); break;
            case "diagnosis":
                if (!identity.matches("[a-f0-9]{64}") || !(section.opt("selected_scope") instanceof String)
                        || !section.getString("selected_scope").matches("[a-f0-9]{64}")
                        || !(section.opt("selected_scope_included") instanceof Boolean)
                        || section.getBoolean("selected_scope_included") != identity.equals(section.getString("selected_scope")))
                    throw invalid("诊断历史来源选择无法核验");
                validateDiagnosisData(data); break;
            default: throw invalid("所选模块不支持");
        }
        if (!"diagnosis".equals(module) && (section.has("selected_scope") || section.has("selected_scope_included")))
            throw invalid("非诊断单元不能携带诊断来源选择");
    }

    /** The shared current/history relationship validator also serves the retained catalogue. */
    static JSONArray validateDiagnosisData(JSONObject data) throws Exception {
        JSONArray current = DiagnosisReader.validate(DiagnosisReader.envelope(data.getJSONArray("items"))).getJSONArray("items");
        JSONArray revisions = data.getJSONArray("revisions"), historic = new JSONArray();
        Set<String> ids = new HashSet<>(), hashes = new HashSet<>();
        for (int i = 0; i < current.length(); i++) ids.add(current.getJSONObject(i).getString("id"));
        for (int i = 0; i < revisions.length(); i++) {
            interrupted(); JSONObject revision = revisions.getJSONObject(i);
            JSONObject row = DiagnosisReader.validateRow(revision.getJSONObject("data"));
            String run = revision.getString("run_id"), hash = revision.getString("sha256");
            if (!ids.contains(run) || !run.equals(row.getString("id")) || !hash.equals(JsonUtil.sha256(row)) || !hashes.add(run + ":" + hash))
                throw invalid("诊断历史修订或关联无法核验");
            integer(revision.opt("imported_at")); historic.put(row);
        }
        for (int i = 0; i < current.length(); i++) {
            JSONObject row = current.getJSONObject(i);
            if (!hashes.contains(row.getString("id") + ":" + JsonUtil.sha256(row))) throw invalid("诊断当前记录缺少对应历史版本");
        }
        return historic;
    }
    public static boolean knownModule(String module) {
        return "review".equals(module) || "ai_reports".equals(module) || "reminders".equals(module) || "diagnosis".equals(module);
    }
    private static long integer(Object value) throws IOException {
        if (!(value instanceof Integer) && !(value instanceof Long) || ((Number)value).longValue() < 0) throw invalid("副本时间需要非负整数");
        return ((Number)value).longValue();
    }
    private static void stamp(Object value) throws IOException {
        if (!(value instanceof String) || ((String)value).length() > 64) throw invalid("副本时间类型不支持");
        try { Instant.parse((String)value); } catch (RuntimeException bad) { throw invalid("副本时间格式无效"); }
    }
    /** Clone JSON containers without reparsing numeric values through Android's lossy parser. */
    private static Object copy(Object value, int depth, int[] nodes) throws Exception {
        interrupted(); if (depth > 64 || ++nodes[0] > 1000000) throw invalid("所选副本超过结构预算");
        if (value instanceof JSONObject) {
            JSONObject out = new JSONObject(), object = (JSONObject)value;
            for (Iterator<String> keys = object.keys(); keys.hasNext();) { String key = keys.next(); out.put(key, copy(object.opt(key), depth + 1, nodes)); }
            return out;
        }
        if (value instanceof JSONArray) {
            JSONArray out = new JSONArray(), array = (JSONArray)value;
            for (int i = 0; i < array.length(); i++) out.put(copy(array.opt(i), depth + 1, nodes));
            return out;
        }
        if (value == null || value == JSONObject.NULL || value instanceof String || value instanceof Boolean
                || value instanceof Byte || value instanceof Short || value instanceof Integer || value instanceof Long
                || value instanceof Float || value instanceof Double || value instanceof java.math.BigInteger || value instanceof java.math.BigDecimal) return value;
        throw invalid("副本含不支持的原值");
    }
    private static IOException invalid(String message) { return new IOException(message + "；未恢复、未执行队列或继承授权"); }
    private static void interrupted() throws IOException { if (Thread.currentThread().isInterrupted()) throw invalid("所选副本核验已取消"); }
}
