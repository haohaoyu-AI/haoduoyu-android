package xyz.haoduoyu.personal.offline;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import java.net.URI;
import java.time.Instant;
import java.util.UUID;

/** Label-v3 sidecar and registry outbox. Never edits note bodies or the core CAS queue. */
public final class LabelRepository {
    public static final long CONFIRMATION_MILLIS = 60_000L;
    private final LocalRepository repository;

    public LabelRepository(LocalRepository repository) {
        if (repository == null) throw new IllegalArgumentException("Repository required");
        this.repository = repository;
    }

    public JSONObject snapshot() { synchronized (repository) { try { return normalized(repository.noteLabelsState()); } catch (JSONException bad) { throw invalidState(bad); } } }

    public JSONObject registry() { synchronized (repository) { return registry(repository.snapshot()); } }

    /** Read one already-detached core snapshot once per UI render, rather than copying the database per row. */
    public JSONObject registry(JSONObject core) {
        try {
        JSONObject ns = namespaceForRead(core), catalog = ns == null ? null : ns.optJSONObject("registry");
        if (catalog == null) return unknownRegistry();
        return JsonUtil.copy(catalog).put("known", true).put("fetched_at", ns.optLong("fetched_at", 0))
                .put("stale", ns.optBoolean("stale", true));
        } catch (JSONException bad) { throw invalidState(bad); }
    }

    public JSONObject labelsForNote(String key) { synchronized (repository) { return labelsForNote(repository.snapshot(), key); } }
    public JSONObject labelsForNote(String key, JSONObject core) { return labelsForNote(core, key); }

    public JSONObject labelsForNote(JSONObject core, String key) {
        try {
        JSONObject entities = core.optJSONObject("entities"), entry = entities == null ? null : entities.optJSONObject(key);
        JSONObject local = entry == null ? null : entry.optJSONObject("local"), server = entry == null ? null : entry.optJSONObject("server");
        Object version = local != null && local.has("version") ? local.opt("version") : JSONObject.NULL;
        JSONObject result = new JSONObject().put("known", false).put("labels", new JSONArray()).put("version", version).put("stale", true);
        if (local == null || !"note_entry".equals(local.optString("source"))) return result;
        // No remote row has ever existed for this unattempted local create. The server's v3
        // labelsForView defaults to the category builtin when no explicit label set was saved.
        // This is a read-only projection: do not add labels to the row, queue or frozen request.
        if (!local.has("labels") && pristineLocalCreate(core, entry, key, local, server))
            return result.put("known", true).put("labels", new JSONArray().put("work".equals(local.optString("category")) ? "工作" : "生活"))
                    .put("stale", false);
        JSONObject ns = namespaceForRead(core);
        JSONObject notes = ns == null ? null : ns.optJSONObject("notes"), cached = notes == null ? null : notes.optJSONObject(key);
        // An acknowledged write can retain a labels hint while its current remote set is unknown.
        // Only a still-pending explicit label write overrides that marker; a text-only dirty edit cannot.
        boolean explicitLocal = !entry.optBoolean("labels_unknown", false)
                || entry.optBoolean("dirty", false) && (entry.has("labels_pending_explicit")
                    ? entry.optBoolean("labels_pending_explicit", false) : hasExplicitLabelWrite(core, key));
        if (local.optJSONArray("labels") != null && explicitLocal) {
            try {
                return result.put("known", true).put("labels", NoteLabelsProtocol.normalizeLabels(local.getJSONArray("labels")))
                        .put("stale", ns != null && ns.optBoolean("notes_stale", false) && (cached == null || cached.optBoolean("stale", false)));
            } catch (IllegalArgumentException invalid) { return result; }
        }
        if (cached == null || cached.optBoolean("stale", false) || server == null
                || local.optLong("version", -1) != cached.optLong("version", -2)
                || server.optLong("version", -1) != cached.optLong("version", -2)
                || !JsonUtil.sha256(server).equals(cached.optString("canonical_hash"))) return result;
        return result.put("known", true).put("labels", JsonUtil.copy(cached.getJSONArray("labels"))).put("stale", false);
        } catch (JSONException bad) { throw invalidState(bad); }
    }

    public void cacheRegistry(String scope, JSONObject validatedRegistry, long fetchedAt) throws Exception {
        final JSONObject checked = NoteLabelsProtocol.validateRegistry(validatedRegistry);
        if (fetchedAt < 0) throw new IllegalArgumentException("Invalid fetch time");
        synchronized (repository) {
            JSONObject core = repository.snapshot(); requireScope(core, scope);
            repository.mutateLabelState(state -> namespace(normalized(state), core, scope)
                    .put("registry", checked).put("fetched_at", fetchedAt).put("stale", false));
        }
    }

    public void cacheEntry(String scope, String key, JSONObject canonicalServer, JSONObject validatedRaw) throws Exception {
        final JSONObject checked = NoteLabelsProtocol.validateEntry(validatedRaw, canonicalServer);
        synchronized (repository) {
            JSONObject core = repository.snapshot(); requireScope(core, scope);
            JSONObject entry = core.getJSONObject("entities").optJSONObject(key), current = entry == null ? null : entry.optJSONObject("server");
            if (current == null || !key.equals(current.optString("entity_id")) || !JsonUtil.equal(current, canonicalServer)
                    || current.optLong("version", -1) != checked.optLong("version", -2))
                throw new IllegalStateException("记录版本已变化，标签未覆盖，请重新读取");
            repository.mutateLabelState(state -> {
                JSONObject ns = namespace(normalized(state), core, scope);
                ns.getJSONObject("notes").put(key, new JSONObject().put("labels", JsonUtil.copy(checked.getJSONArray("labels")))
                        .put("version", current.getLong("version")).put("canonical_hash", JsonUtil.sha256(current)).put("stale", false));
            });
        }
    }

    public String enqueueCreate(String name) throws Exception {
        return enqueue("create", NoteLabelsProtocol.normalizeCustomName(name), 0);
    }

    /** Caller must obtain an immediate online UI confirmation; enqueueing itself never performs HTTP. */
    public String enqueueConfirmed(String action, String name, long now) throws Exception {
        if (!oneOf(action, "archive", "restore", "delete")) throw new IllegalArgumentException("Invalid confirmed action");
        return enqueue(action, validName(name), now);
    }

    private String enqueue(String action, String name, long now) throws Exception {
        if (now < 0) throw new IllegalArgumentException("Invalid confirmation time");
        synchronized (repository) {
            JSONObject core = repository.snapshot(); String scope = core.optString("scope_id"); requireScope(core, scope);
            String id = UUID.randomUUID().toString();
            repository.mutateLabelState(state -> {
                normalized(state); namespace(state, core, scope);
                JSONArray operations = state.getJSONArray("operations");
                if (operations.length() >= 1000) throw new IllegalStateException("标签待处理操作过多，请先处理现有操作");
                for (int i = 0; i < operations.length(); i++) {
                    JSONObject existing = operations.getJSONObject(i);
                    if (sameTarget(existing, core) && name.equals(existing.optString("name")))
                        throw new IllegalStateException("该标签已有待处理操作，请先核实原操作");
                }
                operations.put(new JSONObject().put("id", id).put("op_id", id).put("save_id", id)
                        .put("action", action).put("name", name).put("scope_id", scope)
                        .put("account_id", core.optString("account_id")).put("origin", origin(core))
                        .put("status", "queued").put("attempted", false).put("retry_authorized", false)
                        .put("confirmed_until", "create".equals(action) ? 0 : deadline(now)));
            });
            return id;
        }
    }

    public JSONObject nextOperation(long now) {
        synchronized (repository) {
            try {
            JSONObject core = repository.snapshot(); JSONArray operations = snapshot().getJSONArray("operations");
            for (int i = 0; i < operations.length(); i++) {
                JSONObject op = operations.getJSONObject(i);
                if (sameTarget(op, core) && eligible(op, now)) return JsonUtil.copy(op);
            }
            return null;
            } catch (JSONException bad) { throw invalidState(bad); }
        }
    }

    /** Returns the exact persisted wire; subsequent freezes cannot change identity, body, or headers. */
    public JSONObject freeze(String id, String origin, String scope, long now) throws Exception {
        final String normalizedOrigin = checkedOrigin(origin);
        synchronized (repository) {
            JSONObject core = repository.snapshot(); requireScope(core, scope); final JSONObject[] result = new JSONObject[1];
            repository.mutateLabelState(state -> {
                normalized(state); JSONObject op = operation(state, id);
                if (!sameTarget(op, core) || !scope.equals(op.optString("scope_id"))
                        || !origin(core).isEmpty() && !normalizedOrigin.equals(origin(core))
                        || !op.optString("origin").isEmpty() && !normalizedOrigin.equals(op.optString("origin")))
                    throw new IllegalStateException("标签操作目标已变化，原请求保留");
                if (!eligible(op, now)) throw new IllegalStateException("请重新联网确认此标签操作");
                JSONObject wire = op.optJSONObject("wire");
                if (wire == null) {
                    JSONObject body = new JSONObject().put("name", op.getString("name")).put("save_id", op.getString("save_id"));
                    if (!"create".equals(op.getString("action"))) body.put("action", op.getString("action"));
                    wire = new JSONObject().put("method", "POST").put("path", "/api/v1/note-entries/labels")
                            .put("body", body).put("headers", NoteLabelsProtocol.headers())
                            .put("origin", normalizedOrigin).put("scope_id", scope);
                    op.put("wire", wire).put("origin", normalizedOrigin).put("status", "frozen");
                } else if (!normalizedOrigin.equals(wire.optString("origin")) || !scope.equals(wire.optString("scope_id")))
                    throw new IllegalStateException("不能更换已冻结标签请求的目标");
                result[0] = JsonUtil.copy(wire);
            });
            return result[0];
        }
    }

    public void markAttempted(String id) throws Exception { markAttempted(id, System.currentTimeMillis()); }

    public void markAttempted(String id, long now) throws Exception {
        synchronized (repository) {
            JSONObject core = repository.snapshot();
            repository.mutateLabelState(state -> {
                normalized(state); JSONObject op = operation(state, id);
                if (op.optJSONObject("wire") == null || !sameTarget(op, core) || !eligible(op, now))
                    throw new IllegalStateException("标签请求尚未冻结或需要重新确认");
                op.put("attempted", true).put("retry_authorized", false).put("attempted_at", now);
                // Consume non-create permission before HTTP, including process death or a lost response.
                if (!"create".equals(op.getString("action"))) op.put("status", "uncertain");
            });
        }
    }

    public void markUncertain(String id, String message) throws Exception { setError(id, message, false); }
    public void reject(String id, String message) throws Exception { setError(id, message, true); }

    private void setError(String id, String message, boolean rejected) throws Exception {
        synchronized (repository) { repository.mutateLabelState(state -> {
            normalized(state); JSONObject op = operation(state, id);
            op.put("error", limited(message)).put("retry_authorized", false);
            op.put("status", rejected ? "rejected" : "create".equals(op.getString("action")) ?
                    op.has("wire") ? "frozen" : "queued" : "uncertain");
        }); }
    }

    public void reconfirm(String id, long now) throws Exception {
        synchronized (repository) {
            JSONObject core = repository.snapshot();
            repository.mutateLabelState(state -> {
                normalized(state); JSONObject op = operation(state, id);
                if (!sameTarget(op, core)) throw new IllegalStateException("原操作属于其他工作台范围");
                if ("create".equals(op.getString("action"))) throw new IllegalArgumentException("创建操作不需要再次确认");
                op.put("confirmed_until", deadline(now)).put("retry_authorized", true)
                        .put("status", op.has("wire") ? "frozen" : "queued");
            });
        }
    }

    /** Cancellation cannot undo an attempted network mutation or discard its immutable wire. */
    public void cancel(String id) throws Exception {
        synchronized (repository) { repository.mutateLabelState(state -> {
            normalized(state); JSONObject op = operation(state, id);
            if (op.optBoolean("attempted")) throw new IllegalStateException("原请求已提交，需核实结果，不能取消并丢弃");
            removeOperation(state, id);
        }); }
    }

    public void acknowledge(String id, JSONObject response) throws Exception {
        final JSONObject detached = JsonUtil.copy(response);
        synchronized (repository) { repository.mutateLabelState(state -> {
            normalized(state); JSONObject op = operation(state, id);
            if (!op.optBoolean("attempted") || op.optJSONObject("wire") == null) throw new IllegalStateException("标签操作未提交");
            validateReceipt(op, detached);
            JSONObject ns = state.getJSONObject("namespaces").optJSONObject(op.getString("scope_id"));
            if (ns != null) {
                ns.put("stale", true);
                if ("delete".equals(op.getString("action")) && !builtin(op.getString("name"))) {
                    JSONObject notes = ns.getJSONObject("notes");
                    for (String key : JsonUtil.keys(notes)) notes.getJSONObject(key).put("stale", true);
                    ns.put("notes_stale", true);
                }
            }
            JSONArray receipts = state.getJSONArray("receipts");
            receipts.put(new JSONObject().put("id", id).put("operation", JsonUtil.copy(op)).put("response", detached));
            while (receipts.length() > 20) receipts.remove(0);
            removeOperation(state, id);
        }); }
    }

    private static void validateReceipt(JSONObject op, JSONObject value) throws JSONException {
        if (value == null || !JsonUtil.equal(value.opt("labels_version"), 3) || !(value.opt("name") instanceof String)
                || !op.getString("name").equals(value.optString("name")))
            throw new IllegalArgumentException("标签结果无法核实，原请求保留");
        switch (op.getString("action")) {
            case "create": if (!date(value.opt("created_at"))) throw new IllegalArgumentException("创建结果缺少有效时间"); break;
            case "archive": if (!date(value.opt("archived_at"))) throw new IllegalArgumentException("归档结果无法核实"); break;
            case "restore": if (!value.has("archived_at") || !value.isNull("archived_at")) throw new IllegalArgumentException("恢复结果无法核实"); break;
            case "delete":
                if (!Boolean.TRUE.equals(value.opt("deleted")) || !(builtin(op.getString("name")) ? "builtin-hidden" : "deleted").equals(value.optString("mode")))
                    throw new IllegalArgumentException("删除结果无法核实"); break;
            default: throw new IllegalArgumentException("Invalid action");
        }
    }

    private static JSONObject normalized(JSONObject state) throws JSONException {
        if (!state.has("schema")) state.put("schema", 1);
        if (state.optInt("schema", -1) != 1) throw new IllegalStateException("标签缓存格式无法识别，原数据保留");
        for (String key : new String[]{"namespaces"}) {
            if (!state.has(key)) state.put(key, new JSONObject());
            if (state.optJSONObject(key) == null) throw new IllegalStateException("标签缓存损坏，原数据保留");
        }
        for (String key : new String[]{"operations", "receipts"}) {
            if (!state.has(key)) state.put(key, new JSONArray());
            if (state.optJSONArray(key) == null) throw new IllegalStateException("标签队列损坏，原数据保留");
        }
        return state;
    }
    private static JSONObject namespace(JSONObject state, JSONObject core, String scope) throws JSONException {
        JSONObject spaces = state.getJSONObject("namespaces"), ns = spaces.optJSONObject(scope);
        if (ns == null) { ns = new JSONObject().put("scope_id", scope).put("origin", origin(core)).put("account_id", core.optString("account_id"))
                .put("notes", new JSONObject()).put("stale", true); spaces.put(scope, ns); }
        if (!sameTarget(ns, core)) throw new IllegalStateException("标签缓存属于其他目标，原数据保留");
        if (ns.optJSONObject("notes") == null) throw new IllegalStateException("标签记录缓存损坏，原数据保留");
        return ns;
    }
    private static JSONObject namespaceForRead(JSONObject core) {
        JSONObject sidecar = core.optJSONObject("note_labels_v3"), spaces = sidecar == null ? null : sidecar.optJSONObject("namespaces");
        JSONObject ns = spaces == null ? null : spaces.optJSONObject(core.optString("scope_id"));
        return ns != null && sameTarget(ns, core) ? ns : null;
    }
    private static boolean pristineLocalCreate(JSONObject core, JSONObject entry, String key, JSONObject local, JSONObject server) {
        if (server != null || !entry.has("server") || !entry.isNull("server") || !entry.optBoolean("dirty")
                || !JsonUtil.equal(local.opt("version"), 0) || !key.equals(local.optString("entity_id"))
                || !local.has("deleted_at") || !local.isNull("deleted_at") || local.optBoolean("remote_missing")
                || entry.optBoolean("local_only_deleted") || local.has("label")
                || !("life".equals(local.optString("category")) || "work".equals(local.optString("category")))) return false;
        JSONArray conflicts = core.optJSONArray("conflicts"), operations = core.optJSONArray("operations");
        if (conflicts == null || operations == null) return false;
        for (int i = 0; i < conflicts.length(); i++) {
            JSONObject conflict = conflicts.optJSONObject(i);
            if (conflict == null || key.equals(conflict.optString("entity_id")) && !conflict.optBoolean("resolved")) return false;
        }
        boolean found = false;
        for (int i = 0; i < operations.length(); i++) {
            JSONObject op = operations.optJSONObject(i);
            if (op == null) return false;
            if (!key.equals(op.optString("entity_id"))) continue;
            JSONObject payload = op.optJSONObject("payload");
            if (!"queued".equals(op.optString("status")) || !op.has("wire") || !op.isNull("wire")
                    || op.optBoolean("attempted") || op.has("attempted_at") || !"upsert".equals(op.optString("action"))
                    || payload == null || !JsonUtil.equal(payload.opt("version"), 0) || payload.has("labels") || payload.has("label")) return false;
            found = true;
        }
        return found;
    }
    private static boolean hasExplicitLabelWrite(JSONObject core, String key) {
        JSONArray operations = core.optJSONArray("operations");
        if (operations == null) return false;
        for (int i = 0; i < operations.length(); i++) {
            JSONObject op = operations.optJSONObject(i), payload = op == null ? null : op.optJSONObject("payload");
            if (op != null && key.equals(op.optString("entity_id")) && payload != null && payload.optJSONArray("labels") != null) return true;
        }
        return false;
    }
    private static JSONObject unknownRegistry() throws JSONException { return new JSONObject().put("known", false).put("labels_version", 3)
            .put("labels", new JSONArray()).put("archived_labels", new JSONArray()).put("fetched_at", 0).put("stale", true); }
    private static void requireScope(JSONObject core, String scope) {
        if (scope == null || scope.isEmpty() || !scope.equals(core.optString("scope_id")))
            throw new IllegalStateException("工作台范围尚未核实或已经变化，标签未跨范围迁移");
    }
    private static String origin(JSONObject core) { JSONObject target = core.optJSONObject("workspace"); return target == null ? "" : target.optString("origin"); }
    private static boolean sameTarget(JSONObject op, JSONObject core) { return !core.optString("scope_id").isEmpty()
            && core.optString("scope_id").equals(op.optString("scope_id")) && core.optString("account_id").equals(op.optString("account_id"))
            && (origin(core).isEmpty() || op.optString("origin").isEmpty() || origin(core).equals(op.optString("origin"))); }
    private static boolean eligible(JSONObject op, long now) { return now >= 0 && oneOf(op.optString("status"), "queued", "frozen")
            && ("create".equals(op.optString("action")) || now < op.optLong("confirmed_until", 0)
            && (!op.optBoolean("attempted") || op.optBoolean("retry_authorized"))); }
    private static JSONObject operation(JSONObject state, String id) throws JSONException {
        JSONArray ops = state.getJSONArray("operations");
        for (int i = 0; i < ops.length(); i++) if (ops.getJSONObject(i).getString("id").equals(id)) return ops.getJSONObject(i);
        throw new IllegalArgumentException("标签操作不存在");
    }
    private static void removeOperation(JSONObject state, String id) throws JSONException {
        JSONArray ops = state.getJSONArray("operations"); for (int i = 0; i < ops.length(); i++) if (id.equals(ops.getJSONObject(i).optString("id"))) { ops.remove(i); return; }
    }
    private static String validName(String name) { return builtin(name) ? name : NoteLabelsProtocol.normalizeCustomName(name); }
    private static boolean builtin(String name) { return "生活".equals(name) || "工作".equals(name); }
    private static boolean date(Object value) { try { return value instanceof String && Instant.parse((String)value) != null; } catch (RuntimeException bad) { return false; } }
    private static long deadline(long now) { if (now < 0 || now > Long.MAX_VALUE - CONFIRMATION_MILLIS) throw new IllegalArgumentException("Invalid confirmation time"); return now + CONFIRMATION_MILLIS; }
    private static boolean oneOf(String value, String... options) { for (String option : options) if (option.equals(value)) return true; return false; }
    private static String limited(String message) { String value = message == null ? "标签操作结果待核实" : message; return value.length() > 500 ? value.substring(0, 500) : value; }
    private static IllegalStateException invalidState(JSONException bad) { return new IllegalStateException("标签缓存格式无法识别，原数据保留", bad); }
    private static String checkedOrigin(String value) {
        try { URI uri = new URI(value); if (!"https".equals(uri.getScheme()) || uri.getHost() == null || uri.getRawUserInfo() != null
                || uri.getRawQuery() != null || uri.getRawFragment() != null || uri.getPort() != -1 && uri.getPort() != 443
                || !uri.getPath().isEmpty() && !"/".equals(uri.getPath())) throw new IllegalArgumentException("Invalid origin");
            return "https://" + uri.getHost().toLowerCase(java.util.Locale.ROOT);
        } catch (Exception invalid) { throw new IllegalArgumentException("标签目标必须是有效 HTTPS origin", invalid); }
    }
}
