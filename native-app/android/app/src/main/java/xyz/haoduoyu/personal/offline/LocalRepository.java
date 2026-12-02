package xyz.haoduoyu.personal.offline;

import org.json.JSONArray;
import org.json.JSONObject;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDate;
import java.net.URI;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;

/**
 * The local data source is authoritative for the UI. A save and its outbox entry
 * commit together before this class exposes success. Requests become immutable
 * before transport; a lost response is never a reason to invent a new operation.
 */
public final class LocalRepository {
    public interface Store {
        JSONObject read() throws Exception;
        void write(JSONObject state) throws Exception;
    }
    public interface LabelStateChange { void apply(JSONObject state) throws Exception; }
    public interface NativeFeatureStateChange { void apply(JSONObject features) throws Exception; }
    public interface NativeFeatureTodoChange { void apply(JSONObject features, String todoKey) throws Exception; }

    private interface Change { void apply(JSONObject candidate) throws Exception; }
    private static final int MAX_STATE_BYTES = 32 * 1024 * 1024;
    private static final int MAX_OPERATIONS = 10000;
    private final Store store;
    private JSONObject state;
    // A local remark or native note candidate whose durable result is not yet known.
    private JSONObject uncertainNativeCommitCandidate;

    public LocalRepository(Store store) throws Exception {
        this.store = store;
        JSONObject loaded = store.read();
        if (loaded == null) {
            loaded = new JSONObject().put("schema", 1).put("account_id", "").put("scope_id", "")
                    .put("entities", new JSONObject()).put("operations", new JSONArray())
                    .put("conflicts", new JSONArray()).put("drafts", new JSONObject())
                    .put("ui", new JSONObject()).put("manifest", new JSONObject()).put("sync_stage", new JSONObject())
                    .put("workspace", new JSONObject())
                    .put("status", new JSONObject().put("code", "local").put("message", "本机已就绪，尚未同步").put("retry_at", 0));
            store.write(JsonUtil.copy(loaded));
        }
        validateState(loaded);
        state = JsonUtil.copy(loaded);
    }

    private static void validateState(JSONObject value) {
        if (value.optInt("schema", -1) != 1 || !(value.opt("account_id") instanceof String)
                || !(value.opt("scope_id") instanceof String) || value.optJSONObject("entities") == null
                || value.optJSONArray("operations") == null || value.optJSONArray("conflicts") == null
                || value.optJSONObject("drafts") == null || value.optJSONObject("ui") == null
                || value.optJSONObject("manifest") == null || value.optJSONObject("status") == null)
            throw new IllegalStateException("本机数据格式无法识别，原数据保留，未重置");
        Set<String> operationIds = new HashSet<>();
        JSONArray operations = value.optJSONArray("operations");
        JSONObject entities = value.optJSONObject("entities");
        for (String key : JsonUtil.keys(entities)) {
            JSONObject entry = entities.optJSONObject(key);
            if (entry == null || entry.optJSONObject("local") == null || !entry.has("server")
                    || !key.equals(entry.optJSONObject("local").optString("entity_id"))
                    || !(entry.opt("dirty") instanceof Boolean)
                    || !entry.isNull("server") && entry.optJSONObject("server") == null)
                throw new IllegalStateException("本机实体记录损坏，原数据保留");
        }
        for (int index = 0; index < operations.length(); index++) {
            JSONObject operation = operations.optJSONObject(index);
            if (operation == null || !operationIds.add(operation.optString("op_id"))
                    || operation.optString("op_id").isEmpty()
                    || !entities.has(operation.optString("entity_id"))
                    || operation.optJSONObject("payload") == null
                    || !isOneOf(operation.optString("status"), "queued", "frozen", "conflict"))
                throw new IllegalStateException("本机同步队列损坏，原数据保留");
            if ("frozen".equals(operation.optString("status")) && operation.optJSONObject("wire") == null)
                throw new IllegalStateException("已提交操作缺少原请求，原数据保留");
        }
        if (value.has("workspace")) {
            JSONObject workspace = value.optJSONObject("workspace");
            if (workspace == null) throw new IllegalStateException("本机工作台身份格式无效，原数据保留");
            if (workspace.length() > 0) {
                String mode = workspace.optString("mode");
                if (!isOneOf(mode, "public", "private")
                        || !(workspace.opt("upload_consented") instanceof Boolean)
                        || !workspace.optString("account_id").equals(value.optString("account_id"))
                        || !workspace.optString("scope_id").equals(value.optString("scope_id"))
                        || workspace.optString("scope_id").isEmpty()
                        || !normalizedOrigin(workspace.optString("origin")).equals(workspace.optString("origin"))
                        || "public".equals(mode) && !publicAccountId(workspace.optString("origin"), workspace.optString("scope_id"))
                        .equals(workspace.optString("account_id")))
                    throw new IllegalStateException("本机工作台身份不一致，原数据保留");
            }
        }
    }

    private synchronized void change(Change change) throws Exception { change(change, null); }

    /** The optional holder is set only after validation, immediately before Store.write. */
    private synchronized void change(Change change, JSONObject[] submitted) throws Exception {
        reconcileNativeCommitOutcome();
        JSONObject candidate = JsonUtil.copy(state);
        change.apply(candidate);
        validateState(candidate);
        if (candidate.toString().getBytes(StandardCharsets.UTF_8).length > MAX_STATE_BYTES)
            throw new IllegalStateException("本机数据已达安全容量，本次更改未保存；请先同步并导出保留副本");
        if (submitted != null) submitted[0] = JsonUtil.copy(candidate);
        store.write(JsonUtil.copy(candidate));
        state = candidate;
    }

    public synchronized JSONObject snapshot() { return JsonUtil.copy(state); }

    /** The label domain shares the core transaction/owner without gaining access to other core state. */
    public synchronized void mutateLabelState(LabelStateChange change) throws Exception {
        if (change == null) throw new IllegalArgumentException("Label change required");
        change(candidate -> {
            JSONObject existing = candidate.optJSONObject("note_labels_v3");
            JSONObject labels = existing == null ? new JSONObject() : JsonUtil.copy(existing);
            change.apply(labels);
            candidate.put("note_labels_v3", JsonUtil.copy(labels));
        });
    }

    public synchronized JSONObject noteLabelsState() {
        JSONObject labels = state.optJSONObject("note_labels_v3");
        return labels == null ? new JSONObject() : JsonUtil.copy(labels);
    }

    public synchronized void mutateTodoFeatures(LabelStateChange change) throws Exception {
        if (change == null) throw new IllegalArgumentException("Todo feature change required");
        change(candidate -> {
            JSONObject existing = candidate.optJSONObject("todo_features_v1");
            JSONObject features = existing == null ? new JSONObject() : JsonUtil.copy(existing);
            change.apply(features);
            candidate.put("todo_features_v1", JsonUtil.copy(features));
        });
    }

    public synchronized JSONObject todoFeaturesState() {
        JSONObject features = state.optJSONObject("todo_features_v1");
        return features == null ? new JSONObject() : JsonUtil.copy(features);
    }

    /** Independent local catalog; reading it never binds a remote workspace or grants upload consent. */
    public synchronized JSONObject nativeFeaturesState() {
        return nativeFeaturesIn(state);
    }

    /** The component can change only its detached namespace, using the existing durable owner. */
    public synchronized void mutateNativeFeatures(NativeFeatureStateChange mutation) throws Exception {
        if (mutation == null) throw new IllegalArgumentException("Native feature change required");
        change(candidate -> {
            JSONObject features = nativeFeaturesIn(candidate);
            mutation.apply(features);
            candidate.put("native_local_features_v1", JsonUtil.copy(features));
        });
    }

    /**
     * A local feature save consumes only the exact frozen draft in the same owner commit.
     * A newer queued edit survives. No entity, remote version, identity or outbox is writable here.
     * If the store reports an uncertain result, reconcile the exact whole candidate read-only;
     * never replay a semantic save against an unknown outcome.
     */
    synchronized boolean mutateNativeFeaturesFromDraft(String slot, String frozenDraft,
                                                       NativeFeatureStateChange mutation) throws Exception {
        if (slot == null || frozenDraft == null || mutation == null)
            throw new IllegalArgumentException("Frozen native draft required");
        reconcileNativeCommitOutcome();
        JSONObject candidate = JsonUtil.copy(state), features = nativeFeaturesIn(candidate);
        mutation.apply(features);
        candidate.put("native_local_features_v1", JsonUtil.copy(features));
        JSONObject drafts = candidate.getJSONObject("drafts");
        boolean consumed = drafts.has(slot) && frozenDraft.equals(drafts.opt(slot));
        if (consumed) drafts.remove(slot);
        if (JsonUtil.equal(candidate, state)) return false;
        try {
            change(next -> {
                next.put("native_local_features_v1", JsonUtil.copy(features));
                if (consumed) next.getJSONObject("drafts").remove(slot);
            });
        } catch (Exception uncertain) {
            uncertainNativeCommitCandidate = JsonUtil.copy(candidate);
            try {
                reconcileNativeCommitOutcome();
                if (!JsonUtil.equal(state, candidate)) throw uncertain;
            } catch (Exception unreadable) {
                if (unreadable != uncertain) uncertain.addSuppressed(unreadable);
                throw uncertain;
            }
        }
        return consumed;
    }

    /** Unknown native commit outcomes block later writes until one of the two exact states is read. */
    synchronized void reconcileNativeCommitOutcome() throws Exception {
        if (uncertainNativeCommitCandidate == null) return;
        JSONObject durable = store.read();
        if (durable == null || !JsonUtil.equal(durable, state)
                && !JsonUtil.equal(durable, uncertainNativeCommitCandidate))
            throw new IllegalStateException("本机提交结果尚无法核实，原资料与草稿保留；未重复提交或覆盖其他更改");
        validateState(durable);
        state = JsonUtil.copy(durable);
        uncertainNativeCommitCandidate = null;
    }

    /** A newly created local todo and its local catalog association commit or roll back together. */
    public synchronized String createTodoWithNativeFeatures(String date, String text,
                                                            NativeFeatureTodoChange mutation) throws Exception {
        if (mutation == null) throw new IllegalArgumentException("Native todo association required");
        final String[] key = new String[1];
        JSONObject[] submitted = new JSONObject[1];
        try {
            change(candidate -> {
                JSONObject features = nativeFeaturesIn(candidate);
                String source = date == null ? "unscheduled_todo" : "todo";
                key[0] = createIn(candidate, source, null, date, new JSONObject().put("text", text));
                mutation.apply(features, key[0]);
                candidate.put("native_local_features_v1", JsonUtil.copy(features));
            }, submitted);
        } catch (Exception failure) {
            if (submitted[0] == null) throw failure;
            uncertainNativeCommitCandidate = submitted[0];
            try {
                reconcileNativeCommitOutcome();
                if (!JsonUtil.equal(state, submitted[0])) throw failure;
            } catch (Exception unreadable) {
                if (unreadable != failure) failure.addSuppressed(unreadable);
                throw failure;
            }
        }
        return key[0];
    }

    private static JSONObject nativeFeaturesIn(JSONObject document) {
        if (!document.has("native_local_features_v1")) return new JSONObject();
        JSONObject features = document.optJSONObject("native_local_features_v1");
        if (features == null) throw new IllegalStateException("本机功能目录格式无效，原资料保留");
        return JsonUtil.copy(features);
    }

    /** Returns persisted target metadata, not a claim that a person is logged in. */
    public synchronized JSONObject workspace() {
        JSONObject target = state.optJSONObject("workspace");
        return target == null ? new JSONObject() : JsonUtil.copy(target);
    }

    /** Public labels such as public-business are not globally unique identities. */
    public static String publicAccountId(String origin, String scopeId) {
        String targetOrigin = normalizedOrigin(origin);
        validScope(scopeId);
        return "public:" + JsonUtil.sha256(new JSONArray().put("haoduoyu-public-workspace-v1").put(targetOrigin).put(scopeId));
    }

    /**
     * A verified anonymous public manifest may bind an unbound legacy local
     * workspace for reads. Upload consent is a separate explicit UI decision.
     * No entity, draft, queue payload or frozen wire is rewritten by migration.
     */
    public synchronized JSONObject discoverPublicTarget(String origin, String scopeId) throws Exception {
        final JSONObject[] result = new JSONObject[1];
        change(candidate -> result[0] = discoverPublicTargetIn(candidate, origin, scopeId));
        return result[0];
    }

    private static JSONObject discoverPublicTargetIn(JSONObject candidate, String origin, String scopeId) throws Exception {
        final String targetOrigin = normalizedOrigin(origin);
        final String targetAccount = publicAccountId(targetOrigin, scopeId);
        JSONObject known = candidate.optJSONObject("workspace");
        String oldAccount = candidate.getString("account_id"), oldScope = candidate.getString("scope_id");
        if (known != null && known.length() > 0) {
            if (!samePublicTarget(known, targetOrigin, scopeId, targetAccount))
                throw new IllegalStateException("工作台身份或范围不同，已暂停；原数据、草稿和队列全部保留");
            validatePublicWires(candidate, targetOrigin, scopeId, targetAccount);
            return JsonUtil.copy(known);
        }
        // A previous real owner binding is never reclassified as anonymous.
        boolean legacyPublicLabel = "public-business".equals(oldAccount) && scopeId.equals(oldScope);
        boolean sameDerivedTarget = targetAccount.equals(oldAccount) && scopeId.equals(oldScope);
        if (!oldAccount.isEmpty() && !legacyPublicLabel && !sameDerivedTarget)
            throw new IllegalStateException("本机已有其他账号身份，不能自动迁移到公开工作台；原数据保留");
        if (!oldScope.isEmpty() && !scopeId.equals(oldScope))
            throw new IllegalStateException("旧数据范围与公开工作台不同，不能改绑；原数据保留");
        JSONArray operations = candidate.getJSONArray("operations");
        for (int index = 0; index < operations.length(); index++) {
            JSONObject operation = operations.getJSONObject(index);
            if (operation.optJSONObject("wire") != null || "frozen".equals(operation.optString("status")))
                throw new IllegalStateException("存在身份尚未核实的旧冻结请求，不能迁移或重写；原操作保留");
        }
        if (!legacyPublicLabel && !sameDerivedTarget) {
            JSONObject entities = candidate.getJSONObject("entities");
            for (String key : JsonUtil.keys(entities)) {
                if (entities.getJSONObject(key).optJSONObject("server") != null)
                    throw new IllegalStateException("旧线上基线身份尚未核实，不能自动归入公开工作台；原数据保留");
            }
        }
        JSONObject target = new JSONObject().put("mode", "public").put("origin", targetOrigin)
                .put("scope_id", scopeId).put("account_id", targetAccount).put("upload_consented", false);
        candidate.put("account_id", targetAccount).put("scope_id", scopeId).put("workspace", target);
        return JsonUtil.copy(target);
    }

    public synchronized boolean publicUploadAllowed(String origin, String scopeId) {
        String targetOrigin = normalizedOrigin(origin);
        String account = publicAccountId(targetOrigin, scopeId);
        JSONObject target = state.optJSONObject("workspace");
        return samePublicTarget(target, targetOrigin, scopeId, account)
                && target.optBoolean("upload_consented", false)
                && account.equals(state.optString("account_id")) && scopeId.equals(state.optString("scope_id"));
    }

    /** Called only after the UI states the exact HTTPS target and its public visibility. */
    public synchronized void consentPublicUpload(String origin, String scopeId) throws Exception {
        String targetOrigin = normalizedOrigin(origin);
        String targetAccount = publicAccountId(targetOrigin, scopeId);
        change(candidate -> {
            JSONObject target = candidate.optJSONObject("workspace");
            if (!samePublicTarget(target, targetOrigin, scopeId, targetAccount))
                throw new IllegalStateException("待确认的公开工作台已变化；没有授权其他目标");
            validatePublicWires(candidate, targetOrigin, scopeId, targetAccount);
            target.put("upload_consented", true).put("consented_at", Instant.now().toString());
        });
    }

    /** Pauses future writes without discarding or changing any original queued request. */
    public synchronized void pausePublicUpload() throws Exception {
        change(candidate -> {
            JSONObject target = candidate.optJSONObject("workspace");
            if (target == null || !"public".equals(target.optString("mode")))
                throw new IllegalStateException("尚未连接公开工作台，本机记录继续保留");
            target.put("upload_consented", false).put("paused_at", Instant.now().toString());
            candidate.put("status", new JSONObject().put("code", "upload_paused")
                    .put("message", "上传已暂停；本机内容和原队列保留，可继续联网读取").put("retry_at", 0));
        });
    }

    private static boolean samePublicTarget(JSONObject target, String origin, String scope, String account) {
        return target != null && "public".equals(target.optString("mode"))
                && origin.equals(target.optString("origin")) && scope.equals(target.optString("scope_id"))
                && account.equals(target.optString("account_id"));
    }

    private static void validatePublicWires(JSONObject candidate, String origin, String scope, String account) throws Exception {
        JSONArray operations = candidate.getJSONArray("operations");
        for (int index = 0; index < operations.length(); index++) {
            JSONObject wire = operations.getJSONObject(index).optJSONObject("wire");
            if (wire != null && (!"public".equals(wire.optString("identity_mode"))
                    || !origin.equals(wire.optString("origin")) || !scope.equals(wire.optString("scope_id"))
                    || !account.equals(wire.optString("account_id"))))
                throw new IllegalStateException("旧冻结请求与当前公开工作台身份不一致；原请求未改变，已暂停");
        }
    }

    private static String normalizedOrigin(String value) {
        try {
            URI uri = new URI(value == null ? "" : value);
            String path = uri.getRawPath();
            if (!"https".equalsIgnoreCase(uri.getScheme()) || uri.getHost() == null || uri.getHost().isEmpty()
                    || uri.getRawUserInfo() != null || uri.getRawQuery() != null || uri.getRawFragment() != null
                    || uri.getPort() != -1 && uri.getPort() != 443 || path != null && !path.isEmpty() && !"/".equals(path))
                throw new IllegalArgumentException("工作台必须使用明确的 HTTPS origin");
            return "https://" + uri.getHost().toLowerCase(Locale.ROOT);
        } catch (java.net.URISyntaxException invalid) { throw new IllegalArgumentException("工作台 origin 无效", invalid); }
    }

    private static void validScope(String value) {
        if (value == null || value.isEmpty() || value.length() > 1024 || value.indexOf('\n') >= 0 || value.indexOf('\r') >= 0)
            throw new IllegalArgumentException("工作台范围标识无效");
    }

    public synchronized void bindAccount(String accountId) throws Exception {
        change(candidate -> pin(candidate, "account_id", accountId));
    }

    public synchronized void bindScope(String scopeId) throws Exception {
        change(candidate -> pin(candidate, "scope_id", scopeId));
    }

    private static void pin(JSONObject candidate, String field, String value) throws Exception {
        if (value == null || value.isEmpty()) throw new IllegalArgumentException("数据身份不能为空");
        String existing = candidate.getString(field);
        if (!existing.isEmpty() && !existing.equals(value))
            throw new IllegalStateException("数据身份或范围已变化，已暂停同步；本机数据和待同步操作全部保留");
        candidate.put(field, value);
    }

    /** Read-only, exact local action identity. A body match is never a creation receipt. */
    public static String nativeNoteCreateResult(JSONObject snapshot, String category, String date, String slot,
                                                 String token, String account, String scope) throws Exception {
        if (token == null || !token.equals(UUID.fromString(token).toString())
                || !isOneOf(category, "life", "work") || date == null
                || !date.equals(java.time.LocalDate.parse(date).toString())
                || slot == null || !slot.equals("composer:" + category + ":" + date))
            throw new IllegalArgumentException("碎碎念新建标识或草稿位置无效");
        if (account == null || scope == null || !account.equals(snapshot.optString("account_id"))
                || !scope.equals(snapshot.optString("scope_id")))
            throw new IllegalStateException("工作台身份或范围已变化，原草稿保留，未改写其他记录");
        String result = ""; JSONObject entities = snapshot.getJSONObject("entities");
        for (String key : JsonUtil.keys(entities)) {
            JSONObject entry = entities.getJSONObject(key);
            if (!token.equals(entry.optString("native_note_create_token"))) continue;
            JSONObject receipt = entry.optJSONObject("native_note_create_receipt"), row = entry.getJSONObject("local");
            if (receipt == null || receipt.optInt("schema") != 1 || !slot.equals(receipt.optString("slot"))
                    || !category.equals(receipt.optString("category")) || !date.equals(receipt.optString("date"))
                    || !account.equals(receipt.optString("account")) || !scope.equals(receipt.optString("scope"))
                    || !"note_entry".equals(row.optString("source")) || !category.equals(row.optString("category"))
                    || !date.equals(row.optString("date")) || !result.isEmpty())
                throw new IllegalStateException("新建凭证与目标不一致，原记录和草稿保留，未重复创建");
            result = key;
        }
        return result;
    }

    /** Owner-aware result check: reconcile a known pending commit read-only, never replay it. */
    public synchronized String nativeNoteCreateResult(String category, String date, String slot,
                                                       String token, String account, String scope) throws Exception {
        reconcileNativeCommitOutcome();
        return nativeNoteCreateResult(state, category, date, slot, token, account, scope);
    }

    /** One commit owns the entity, action receipt, completed marker, and only its frozen drafts. */
    public synchronized String createNativeNoteFromDraft(String category, String date, JSONObject content, String slot,
                                                          String token, String account, String scope) throws Exception {
        String existing = nativeNoteCreateResult(category, date, slot, token, account, scope);
        // A retry remains read-only even after another action, later edits or a soft deletion.
        if (!existing.isEmpty()) return existing;
        final String[] result = new String[1];
        final JSONObject[] submitted = new JSONObject[1];
        try {
            change(candidate -> {
            // A preceding reconciliation may have refreshed the owner. Never trust only the pre-check.
            String reconciled = nativeNoteCreateResult(candidate, category, date, slot, token, account, scope);
            if (!reconciled.isEmpty()) { result[0] = reconciled; return; }
            if (webTrim(content.getString("text")).isEmpty()) throw new IllegalArgumentException("请先写下一点内容，原草稿保留");
            String frozenBody = content.getString("text");
            String frozenLabels = content.has("labels") ? NoteLabelsProtocol.normalizeLabels(content.getJSONArray("labels")).toString() : null;
            result[0] = createIn(candidate, "note_entry", category, date, content);
            candidate.getJSONObject("entities").getJSONObject(result[0])
                    .put("native_note_create_token", token).put("native_note_create_receipt", new JSONObject()
                            .put("schema", 1).put("slot", slot).put("category", category).put("date", date)
                            .put("account", account).put("scope", scope));
            candidate.getJSONObject("ui").put("notes_active:" + category + ":" + date, new JSONObject()
                    .put("schema", 1).put("key", result[0]).put("slot", slot).put("action_token", token)
                    .put("account", account).put("scope", scope).toString());
            JSONObject drafts = candidate.getJSONObject("drafts");
            if (drafts.has(slot) && frozenBody.equals(drafts.optString(slot))) drafts.remove(slot);
            if (frozenLabels != null && frozenLabels.equals(drafts.optString(slot + ":labels"))) drafts.remove(slot + ":labels");
            }, submitted);
        } catch (Exception uncertain) {
            // Validation did not reach the store; it cannot have committed a candidate.
            if (submitted[0] == null) throw uncertain;
            uncertainNativeCommitCandidate = JsonUtil.copy(submitted[0]);
            try {
                reconcileNativeCommitOutcome();
                if (!JsonUtil.equal(state, submitted[0])) throw uncertain; // exact old state: retry is allowed
                result[0] = nativeNoteCreateResult(state, category, date, slot, token, account, scope);
            } catch (Exception unreadable) {
                if (unreadable != uncertain) uncertain.addSuppressed(unreadable);
                throw uncertain; // fence stays set for unreadable/null/third states
            }
        }
        return result[0];
    }

    public synchronized String create(String source, String category, String date, JSONObject content) throws Exception {
        final String[] key = new String[1];
        change(candidate -> key[0] = createIn(candidate, source, category, date, content));
        return key[0];
    }

    /** Composer success and clearing its recoverable draft are one database commit. */
    public synchronized String createFromDraft(String source, String category, String date, JSONObject content, String draftSlot) throws Exception {
        final String[] key = new String[1];
        change(candidate -> {
            key[0] = createIn(candidate, source, category, date, content);
            candidate.getJSONObject("drafts").remove(draftSlot);
            if (content.has("labels") && draftSlot != null) candidate.getJSONObject("drafts").remove(draftSlot + ":labels");
        });
        return key[0];
    }

    /** Flat native memo UI: its invisible default group, note and selection commit together. */
    public synchronized String createNativeMemo(String preferredGroupId, String actionToken,
                                                 String expectedAccount, String expectedScope) throws Exception {
        if (actionToken == null || !actionToken.matches("[a-f0-9-]{36}"))
            throw new IllegalArgumentException("新建笔记操作标识无效");
        final String[] result = new String[1];
        change(candidate -> {
            requireNativeMemoIdentity(candidate, expectedAccount, expectedScope);
            JSONObject ui = candidate.getJSONObject("ui");
            if (actionToken.equals(ui.optString("native_memo_create_token"))) {
                String prior = ui.optString("native_memo_create_key");
                JSONObject entry = candidate.getJSONObject("entities").optJSONObject(prior);
                if (entry == null || !"memo_note".equals(entry.getJSONObject("local").optString("source")))
                    throw new IllegalStateException("上次新建结果需核对，未重复创建");
                result[0] = prior;
                return;
            }
            JSONObject entities = candidate.getJSONObject("entities"), group = null;
            // The receipt stays with the entity, so an older interrupted action cannot duplicate it
            // merely because a different create action completed in the meantime.
            for (String key : JsonUtil.keys(entities)) {
                JSONObject known = entities.getJSONObject(key);
                if (actionToken.equals(known.optString("native_memo_create_token"))) {
                    if (!"memo_note".equals(known.getJSONObject("local").optString("source")))
                        throw new IllegalStateException("上次新建结果需核对，未重复创建");
                    result[0] = key;
                    return;
                }
            }
            for (String key : JsonUtil.keys(entities)) {
                JSONObject row = entities.getJSONObject(key).getJSONObject("local");
                if (!"memo_group".equals(row.optString("source")) || deleted(row)
                        || unresolvedConflict(candidate, key) != null) continue;
                if (group == null || row.optString("source_id").equals(preferredGroupId)
                        || !group.optString("source_id").equals(preferredGroupId)
                        && (row.optLong("position") < group.optLong("position")
                        || row.optLong("position") == group.optLong("position")
                        && row.optString("source_id").compareTo(group.optString("source_id")) < 0)) group = row;
            }
            if (group == null) {
                String key = createIn(candidate, "memo_group", null, null,
                        new JSONObject().put("title", "笔记").put("position", 0));
                group = entities.getJSONObject(key).getJSONObject("local");
            }
            long position = 0;
            for (String key : JsonUtil.keys(entities)) {
                JSONObject row = entities.getJSONObject(key).getJSONObject("local");
                if ("memo_note".equals(row.optString("source")) && !deleted(row))
                    position = Math.max(position, row.optLong("position", 0) + 1);
            }
            result[0] = createIn(candidate, "memo_note", null, null,
                    new JSONObject().put("title", "未命名笔记").put("body", "")
                            .put("position", position).put("group_id", group.getString("source_id")));
            entities.getJSONObject(result[0]).put("native_memo_create_token", actionToken);
            ui.put("native_memo_create_token", actionToken).put("native_memo_create_key", result[0])
                    .put("native_memo_key", result[0]).put("native_memo_pane", "editor");
        });
        return result[0];
    }

    /** Retain an editor envelope only inside the exact identity that produced it. */
    public synchronized void retainNativeMemoDraft(String slot, String raw, String account, String scope) throws Exception {
        change(candidate -> {
            requireNativeMemoIdentity(candidate, account, scope);
            JSONObject draft = new JSONObject(raw);
            String key = draft.getString("key");
            if (slot == null || !slot.endsWith(":" + key) || !key.startsWith("memo-note:")
                    || !account.equals(draft.optString("account")) || !scope.equals(draft.optString("scope"))
                    || !(draft.opt("title") instanceof String) || !(draft.opt("body") instanceof String))
                throw new IllegalArgumentException("草稿与工作台身份不一致，原稿保留");
            candidate.getJSONObject("drafts").put(slot, raw);
        });
    }

    /** Navigation is advisory but still cannot write a selection into a different owner. */
    public synchronized void setNativeMemoLocation(String key, String pane, String account, String scope) throws Exception {
        change(candidate -> {
            requireNativeMemoIdentity(candidate, account, scope);
            if (!isOneOf(pane, "notes", "editor")) throw new IllegalArgumentException("笔记页面无效");
            JSONObject ui = candidate.getJSONObject("ui");
            if ("editor".equals(pane)) {
                JSONObject entry = candidate.getJSONObject("entities").optJSONObject(key);
                if (entry == null || !"memo_note".equals(entry.getJSONObject("local").optString("source"))
                        || deleted(entry.getJSONObject("local"))) throw new IllegalStateException("笔记已变化，原稿保留");
                ui.put("native_memo_key", key);
            }
            ui.put("native_memo_pane", pane);
        });
    }

    /** Compare the exact memo baseline and consume only the draft this save actually froze. */
    public synchronized JSONObject saveNativeMemoDraft(String key, String baseline, String slot, String frozenDraft,
                                                        String title, String body, String account, String scope) throws Exception {
        final JSONObject[] saved = new JSONObject[1];
        change(candidate -> {
            requireNativeMemoIdentity(candidate, account, scope);
            JSONObject frozen = new JSONObject(frozenDraft);
            if (slot == null || !slot.endsWith(":" + key) || !key.equals(frozen.optString("key"))
                    || !account.equals(frozen.optString("account")) || !scope.equals(frozen.optString("scope"))
                    || !baseline.equals(frozen.optString("baseline")) || !title.equals(frozen.optString("title"))
                    || !body.equals(frozen.optString("body")))
                throw new IllegalArgumentException("草稿与目标笔记不一致，原稿保留，未清除其他记录草稿");
            JSONObject entry = editableEntry(candidate, key), row = entry.getJSONObject("local");
            if (!"memo_note".equals(row.optString("source"))) throw new IllegalArgumentException("此记录不是备忘录");
            if (!nativeMemoBaseline(row).equals(baseline))
                throw new IllegalStateException("笔记内容已在其他位置改变，草稿保留，未覆盖已有内容");
            if (hasFrozen(candidate, key)) throw new IllegalStateException("上次保存结果待核对，草稿和原请求均保留");
            JSONObject parent = editableEntry(candidate, "memo-group:" + row.getString("group_id")).getJSONObject("local");
            if (!"memo_group".equals(parent.optString("source"))) throw new IllegalStateException("所属笔记分组不可用，草稿保留");
            editIn(candidate, key, new JSONObject().put("title", title).put("body", body));
            JSONObject drafts = candidate.getJSONObject("drafts");
            if (slot != null && drafts.has(slot) && frozenDraft.equals(drafts.optString(slot))) drafts.remove(slot);
            saved[0] = JsonUtil.copy(candidate.getJSONObject("entities").getJSONObject(key).getJSONObject("local"));
        });
        return saved[0];
    }

    public static String nativeMemoBaseline(JSONObject row) {
        return JsonUtil.sha256(new JSONArray().put(row.optString("entity_id")).put(row.optString("source_id"))
                .put(row.optString("group_id")).put(row.optLong("position")).put(row.optString("title"))
                .put(row.optString("body")).put(deleted(row)));
    }

    /** Predict only a valid save using the same title/body normalization as the core transaction. */
    public static String nativeMemoSavedBaseline(JSONObject row, String title, String body) throws Exception {
        JSONObject normalized = JsonUtil.copy(row);
        if (!"memo_note".equals(normalized.optString("source"))) throw new IllegalArgumentException("此记录不是备忘录");
        normalized.put("title", title).put("body", body);
        validateRow(normalized);
        return nativeMemoBaseline(normalized);
    }

    private static void requireNativeMemoIdentity(JSONObject candidate, String account, String scope) {
        if (account == null || scope == null || !account.equals(candidate.optString("account_id"))
                || !scope.equals(candidate.optString("scope_id")))
            throw new IllegalStateException("工作台身份或范围已变化，草稿保留，未改写其他账号记录");
    }

    public synchronized JSONObject staging() {
        JSONObject stage = state.optJSONObject("sync_stage");
        return stage == null ? new JSONObject() : JsonUtil.copy(stage);
    }

    public synchronized void staging(JSONObject stage) throws Exception {
        if (stage == null) throw new IllegalArgumentException("同步暂存无效");
        change(candidate -> candidate.put("sync_stage", JsonUtil.copy(stage)));
    }

    private static String createIn(JSONObject candidate, String source, String category, String date, JSONObject content) throws Exception {
        if (!isOneOf(source, "todo", "unscheduled_todo", "note_entry", "memo_group", "memo_note"))
            throw new IllegalArgumentException("此类记录不支持本机新建");
        String id = UUID.randomUUID().toString(), key = keyFor(source, category, id);
        String time = Instant.now().toString();
        JSONObject row = new JSONObject().put("entity_id", key).put("source_id", id).put("source", source)
                .put("entity_type", typeFor(source, category)).put("date", date == null ? JSONObject.NULL : date)
                .put("version", 0).put("created_at", time).put("updated_at", time).put("deleted_at", JSONObject.NULL);
        if ("note_entry".equals(source)) row.put("category", category);
        overlayEditable(row, content, source);
        if (isOneOf(source, "todo", "unscheduled_todo")) row.put("completed", false);
        validateRow(row);
        candidate.getJSONObject("entities").put(key, new JSONObject().put("server", JSONObject.NULL).put("local", row).put("dirty", true));
        enqueue(candidate, row, "upsert");
        return key;
    }

    public synchronized void edit(String key, JSONObject content) throws Exception {
        change(candidate -> editIn(candidate, key, content));
    }

    public synchronized void editNoteWithLabels(String key, String text, JSONArray labels) throws Exception {
        if (!"note_entry".equals(editableEntry(state, key).getJSONObject("local").optString("source")))
            throw new IllegalArgumentException("完整标签仅用于独立碎碎念记录");
        edit(key, new JSONObject().put("text", text).put("labels", NoteLabelsProtocol.normalizeLabels(labels)));
    }

    public synchronized void createCountedFutureTodos(String text, String repeat, int times, String draftSlot) throws Exception {
        if (times < 1 || times > FutureTodoTimes.MAX_TIMES)
            throw new IllegalArgumentException("每个周期可以设置 1 至 7 次");
        String period = FutureTodoTimes.period(repeat, beijingToday());
        if (!FutureTodoTimes.fits(period, repeat)) throw new IllegalArgumentException("重复周期无效");
        change(candidate -> {
            for (int index = 0; index < times; index++) createScheduledFuture(candidate, text, period, repeat);
            candidate.getJSONObject("drafts").remove(draftSlot);
        });
    }

    private static String createScheduledFuture(JSONObject candidate, String text, String period, String repeat) throws Exception {
        String key = createIn(candidate, "unscheduled_todo", null, null, new JSONObject().put("text", text));
        queueFutureSchedule(candidate, key, period, repeat);
        return key;
    }

    public synchronized void setFutureRecurrence(String key, long shownVersion, String shownText,
            String shownScope, String repeat, java.time.LocalDate day) throws Exception {
        if (!isOneOf(repeat, "week", "month", "") || !beijingToday().equals(day))
            throw new IllegalArgumentException("请重新打开待办并选择重复规则");
        change(candidate -> {
            JSONObject entry = editableEntry(candidate, key), row = entry.getJSONObject("local");
            JSONObject schedule = FutureTodoSchedule.effective(candidate, key);
            if (!"unscheduled_todo".equals(row.optString("source")) || !shownScope.equals(candidate.optString("scope_id"))
                    || row.optLong("version") != shownVersion || !shownText.equals(row.optString("text"))
                    || entry.has("future_schedule_pending") || entry.has("pending_transition"))
                throw new IllegalStateException("此项或排期已变化，请重新打开待办");
            if (schedule == null) throw new IllegalStateException("请先核对网站排期");
            String oldPeriod = schedule.optString("period");
            String period = repeat.isEmpty() || FutureTodoTimes.fits(oldPeriod, repeat)
                    ? oldPeriod : FutureTodoTimes.period(repeat, day);
            if (repeat.equals(schedule.optString("recurrence")) && period.equals(oldPeriod)) return;
            queueFutureSchedule(candidate, key, period, repeat);
        });
    }

    public synchronized void setFutureDueDate(String key, long version, String scope, String due) throws Exception {
        if (!due.isEmpty() && !java.time.LocalDate.parse(due).toString().equals(due))
            throw new IllegalArgumentException("截止日无效");
        change(candidate -> {
            JSONObject entry = editableEntry(candidate, key);
            JSONObject row = entry.getJSONObject("local");
            boolean newItem = entry.isNull("server") && version == 0;
            JSONObject detail = newItem ? new JSONObject() : FutureTodoSchedule.confirmed(candidate, key, entry);
            if (!"unscheduled_todo".equals(row.optString("source")) || row.optLong("version") != version
                    || detail == null || !scope.equals(candidate.optString("scope_id"))
                    || (!newItem && (version != detail.getLong("version") || entry.optBoolean("dirty")))
                    || entry.has("future_schedule_pending") || entry.has("pending_transition"))
                throw new IllegalStateException("请先同步并重新核对排期");
            if (due.equals(detail.optString("due_date"))) return;
            JSONObject intent = new JSONObject().put("period", detail.optString("period"))
                    .put("recurrence", detail.optString("recurrence")).put("due_date", due);
            queueFutureSchedule(candidate,key,intent);
        });
    }

    /**
     * 大概什么时候 (本周 / 下周 / 本月 / 下个月 / 不定) through the same versioned schedule request as a deadline.
     * Repeat and deadline are carried unchanged; a repeat only accepts a week or a month it fits.
     */
    public synchronized void setFuturePeriod(String key, long version, String scope, String period) throws Exception {
        if (period == null || !period.isEmpty() && !FutureTodoTimes.validPeriod(period))
            throw new IllegalArgumentException("大概时间无效");
        change(candidate -> {
            JSONObject entry = editableEntry(candidate, key);
            JSONObject row = entry.getJSONObject("local");
            boolean newItem = entry.isNull("server") && version == 0;
            JSONObject detail = newItem ? new JSONObject() : FutureTodoSchedule.confirmed(candidate, key, entry);
            if (!"unscheduled_todo".equals(row.optString("source")) || row.optLong("version") != version
                    || detail == null || !scope.equals(candidate.optString("scope_id"))
                    || (!newItem && (version != detail.getLong("version") || entry.optBoolean("dirty")))
                    || entry.has("future_schedule_pending") || entry.has("pending_transition"))
                throw new IllegalStateException("请先同步并重新核对排期");
            String repeat = detail.optString("recurrence");
            if (!repeat.isEmpty() && !FutureTodoTimes.fits(period, repeat))
                throw new IllegalArgumentException("week".equals(repeat) ? "每周重复的事项只能放在本周或下周" : "每月重复的事项只能放在本月或下个月");
            if (period.equals(detail.optString("period"))) return;
            queueFutureSchedule(candidate, key, new JSONObject().put("period", period).put("recurrence", repeat)
                    .put("due_date", detail.optString("due_date")));
        });
    }

    private static void queueFutureSchedule(JSONObject candidate, String key, String period, String repeat) throws Exception {
        queueFutureSchedule(candidate,key,new JSONObject().put("period",period).put("recurrence",repeat));
    }

    private static void queueFutureSchedule(JSONObject candidate,String key,JSONObject schedule) throws Exception {
        JSONObject entry = candidate.getJSONObject("entities").getJSONObject(key);
        entry.put("dirty",true).put("future_schedule_pending",schedule);
        JSONObject payload=JsonUtil.copy(entry.getJSONObject("local"));
        for(String field : new String[]{"period","recurrence","due_date"})
            if(schedule.has(field)) payload.put(field,schedule.get(field));
        enqueue(candidate, payload, "schedule");
    }

    /** One tap either completes the oldest open copy or commits both halves of an extra completion. */
    public synchronized void countFutureTodo(String groupKey, String expected, java.time.LocalDate day) throws Exception {
        FutureTodoTimes.Group group = checkedRepeat(groupKey, expected, day);
        if (!group.open.isEmpty()) {
            transitionFutureTodo(group.lead().getString("entity_id"), day.toString(), true);
            return;
        }
        change(candidate -> {
            String extra = createScheduledFuture(candidate, group.text, group.current, "");
            setCompleteIn(candidate, extra, true, "unscheduled_todo");
            String dated = createIn(candidate, "todo", null, day.toString(), new JSONObject().put("text", group.text));
            setCompleteIn(candidate, dated, true, "todo");
        });
    }

    public synchronized void resizeFutureTodo(String groupKey, String expected, java.time.LocalDate day, int times) throws Exception {
        if (times < 1 || times > FutureTodoTimes.MAX_TIMES)
            throw new IllegalArgumentException("每个周期可以设置 1 至 7 次");
        FutureTodoTimes.Group group = checkedRepeat(groupKey, expected, day);
        int delta = times - group.copies.size();
        if (delta == 0) return;
        change(candidate -> {
            if (delta > 0) {
                for (int index = 0; index < delta; index++)
                    createScheduledFuture(candidate, group.text, group.current, group.repeat);
            } else {
                java.util.List<JSONObject> drop = new java.util.ArrayList<>(group.open);
                java.util.Collections.reverse(drop);
                java.util.List<JSONObject> done = new java.util.ArrayList<>(group.done);
                java.util.Collections.reverse(done);
                drop.addAll(done);
                for (int index = 0; index < -delta; index++)
                    removeIn(candidate, drop.get(index).getString("entity_id"));
            }
        });
    }

    private FutureTodoTimes.Group checkedRepeat(String groupKey, String expected, java.time.LocalDate day) {
        if (!beijingToday().equals(day)) throw new IllegalStateException("北京时间日期已变化，请重新打开此事项");
        FutureTodoTimes.Group group = FutureTodoTimes.groups(state, day).get(groupKey);
        if (group == null || group.pending || group.incomplete || !group.signature().equals(expected))
            throw new IllegalStateException("计次或排期已变化，请核对当前记录后再操作");
        return group;
    }

    private static java.time.LocalDate beijingToday() {
        return java.time.LocalDate.now(java.time.ZoneId.of("Asia/Shanghai"));
    }

    /** One queued server transition owns both the undated source and its dated local projection. */
    public synchronized String moveFutureTodo(String key, String date) throws Exception {
        return transitionFutureTodo(key, date, false);
    }

    public synchronized String completeFutureTodoToday(String key) throws Exception {
        return transitionFutureTodo(key, beijingToday().toString(), true);
    }

    private String transitionFutureTodo(String key, String date, boolean completeToday) throws Exception { return transitionFutureTodo(key,date,completeToday,null); }
    private String transitionFutureTodo(String key, String date, boolean completeToday,String draftSlot) throws Exception {
        final String[] targetKey = new String[1];
        change(candidate -> {
            if(draftSlot!=null)candidate.getJSONObject("drafts").remove(draftSlot);
            try {
                if (date == null || !date.matches("(?!0000)\\d{4}-\\d{2}-\\d{2}")
                        || !java.time.LocalDate.parse(date).toString().equals(date)) throw new IllegalArgumentException();
            } catch (RuntimeException invalid) { throw new IllegalArgumentException("排期日期无效", invalid); }
            JSONObject sourceEntry = editableEntry(candidate, key);
            JSONObject source = JsonUtil.copy(sourceEntry.getJSONObject("local"));
            if (!"unscheduled_todo".equals(source.optString("source"))) throw new IllegalArgumentException("此记录不是未来事项");
            if (sourceEntry.has("pending_transition")) throw new IllegalStateException("此事项已有排期待核实，原文与请求均保留");
            String destination = "todo:" + source.getString("source_id");
            JSONObject previousTarget = candidate.getJSONObject("entities").optJSONObject(destination);
            if (previousTarget != null && !isArchivedTransitionTarget(previousTarget, key))
                throw new IllegalStateException("同一事项已有日期副本，请先同步核对；不会覆盖已有待办");
            String time = Instant.now().toString();
            JSONObject target = JsonUtil.copy(source).put("entity_id", destination).put("source", "todo").put("entity_type", "todo")
                    .put("date", date).put("version", 0).put("deleted_at", JSONObject.NULL).put("updated_at", time)
                    .put("completed", completeToday || completed(source));
            target.remove("content_hash"); validateRow(target);
            JSONObject payload = JsonUtil.copy(source).put("target_date", date).put("target_key", destination)
                    .put("target_completed", completeToday || completed(source));
            String action = completeToday ? "complete_today" : "move";
            enqueue(candidate, payload, action);
            JSONObject operation = candidate.getJSONArray("operations").getJSONObject(candidate.getJSONArray("operations").length() - 1);
            sourceEntry.put("deleted_local_copy", JsonUtil.copy(source));
            source.put("deleted_at", time).put("updated_at", time);
            sourceEntry.put("local", source).put("dirty", true).put("pending_transition", new JSONObject()
                    .put("op_id", operation.getString("op_id")).put("target_key", destination).put("date", date).put("action", action));
            candidate.getJSONObject("entities").put(destination, new JSONObject().put("server", JSONObject.NULL)
                    .put("local", target).put("dirty", true).put("transition_source", key));
            targetKey[0] = destination;
        });
        return targetKey[0];
    }

    /** Only an unsent local todo can change identity-preserving text on the current API. */
    public synchronized void editTodoText(String key, String text) throws Exception {
        JSONObject entry = editableEntry(state, key);
        if (!"todo".equals(entry.getJSONObject("local").optString("source")))
            throw new IllegalArgumentException("此记录不是待办");
        edit(key, new JSONObject().put("text", text));
    }

    /** The server does not support moving an existing memo; copy explicitly and retain the original. */
    public synchronized String copyMemoToGroup(String key, String groupId) throws Exception {
        final String[] copied = new String[1];
        change(candidate -> {
            JSONObject original = editableEntry(candidate, key).getJSONObject("local");
            if (!"memo_note".equals(original.optString("source")))
                throw new IllegalArgumentException("只有备忘录笔记可以复制到分组");
            JSONObject group = editableEntry(candidate, "memo-group:" + groupId).getJSONObject("local");
            if (!"memo_group".equals(group.optString("source")))
                throw new IllegalArgumentException("目标分组不可用");
            copied[0] = createIn(candidate, "memo_note", null, null,
                    new JSONObject().put("title", original.getString("title"))
                            .put("body", original.getString("body")).put("position", original.optLong("position", 0))
                            .put("group_id", groupId));
        });
        return copied[0];
    }

    /** Commit an editor save and clearing its two recoverable draft fields atomically. */
    public synchronized void editFromDraft(String key, JSONObject content, String bodyDraftSlot, String titleDraftSlot) throws Exception {
        change(candidate -> {
            editIn(candidate, key, content);
            if (bodyDraftSlot != null) candidate.getJSONObject("drafts").remove(bodyDraftSlot);
            if (bodyDraftSlot != null && content.has("labels")) candidate.getJSONObject("drafts").remove(bodyDraftSlot + ":labels");
            if (titleDraftSlot != null) candidate.getJSONObject("drafts").remove(titleDraftSlot);
        });
    }

    private static void editIn(JSONObject candidate, String key, JSONObject content) throws Exception {
        JSONObject entry = editableEntry(candidate, key), row = JsonUtil.copy(entry.getJSONObject("local"));
        String source = row.getString("source");
        if ("memo_note".equals(source) && content.has("group_id")
                && !row.getString("group_id").equals(content.getString("group_id")))
            throw new IllegalArgumentException("已有备忘录不可直接移动分组，请保留原文并新建副本");
        if (isOneOf(source, "todo", "unscheduled_todo")) {
            if (!entry.isNull("server") || hasFrozen(candidate, key) || entry.has("transition_source"))
                throw new IllegalStateException("线上待办内容不可直接改名，请新建一条待办；原内容已保留");
            // A completion operation carries an older text too; do not reorder that dependency.
            if (hasAction(candidate, key, "complete"))
                throw new IllegalStateException("此待办已有完成操作，请同步后新建更名记录");
        }
        overlayEditable(row, content, source);
        row.put("updated_at", Instant.now().toString());
        validateRow(row);
        entry.put("local", row).put("dirty", true);
        JSONObject payload = JsonUtil.copy(row);
        // A local/UI hydration hint is not an instruction to overwrite labels.
        if ("note_entry".equals(source) && !content.has("labels")) payload.remove("labels");
        enqueue(candidate, payload, "upsert");
    }

    public synchronized void setComplete(String key, boolean completed) throws Exception {
        change(candidate -> setCompleteIn(candidate, key, completed, "todo"));
    }

    private static void setCompleteIn(JSONObject candidate, String key, boolean completed, String source) throws Exception {
        JSONObject entry = editableEntry(candidate, key), row = JsonUtil.copy(entry.getJSONObject("local"));
        if (!source.equals(row.getString("source"))) throw new IllegalArgumentException("此记录没有完成状态");
        if (completed(row) == completed) return;
        row.put("completed", completed).put("updated_at", Instant.now().toString());
        entry.put("local", row).put("dirty", true);
        enqueue(candidate, row, "complete");
    }

    public synchronized void applySuggestion(JSONObject proposal, JSONObject shown, String day, boolean future,
            String account,String scope,String slot) throws Exception {
        applySuggestion(proposal,shown,day,future,account,scope,slot,null);
    }
    public synchronized void applyNoteSuggestion(JSONObject p,String day,String account,String scope,String receipt) throws Exception {
        applySuggestion(p,null,day,false,account,scope,null,receipt);
    }
    private void applySuggestion(JSONObject proposal,JSONObject shown,String day,boolean future,String account,String scope,String slot,String receipt) throws Exception {
        if(!account.equals(state.optString("account_id"))||!scope.equals(state.optString("scope_id")))
            throw new IllegalStateException("工作台已切换，请重新读取候选");
        java.time.LocalDate.parse(day);
        if(shown!=null){
            String key=shown.getString("entity_id"),action=proposal.getString("action");
            if(!JsonUtil.equal(editableEntry(state,key).getJSONObject("local"),shown)||deleted(shown)||completed(shown)
                    ||!shown.getString("source_id").equals(proposal.getString("id")))throw new IllegalStateException("待办已变化，请重新分析");
            boolean dated="todo".equals(shown.getString("source"));
            if(!dated&&!"unscheduled_todo".equals(shown.getString("source")))throw new IllegalArgumentException("候选类型不正确");
            if(!dated && "complete".equals(action)){transitionFutureTodo(key,beijingToday().toString(),true,slot);return;}
            if(!dated && "reschedule".equals(action) && !proposal.isNull("date")){transitionFutureTodo(key,proposal.getString("date"),false,slot);return;}
            change(candidate->{
                if("complete".equals(action))setCompleteIn(candidate,key,true,"todo");
                else if("delete".equals(action))removeIn(candidate,key);
                else if("reschedule".equals(action)&&dated){
                    String target=java.time.LocalDate.parse(proposal.getString("date")).toString();
                    createIn(candidate,"todo",null,target,new JSONObject().put("text",shown.getString("text")));removeIn(candidate,key);
                }else if("reschedule".equals(action)){
                    String period=proposal.getString("period");if(!FutureTodoTimes.validPeriod(period))throw new IllegalArgumentException("周期无效");
                    JSONObject detail=FutureTodoSchedule.forDisplay(candidate,key);
                    if(detail==null)throw new IllegalStateException("请先核对这条未来待办的排期");
                    String repeat=detail.optString("recurrence","");
                    queueFutureSchedule(candidate,key,period,FutureTodoTimes.fits(period,repeat)?repeat:"");
                }else throw new IllegalArgumentException("未知指令");
                if(slot!=null)candidate.getJSONObject("drafts").remove(slot);
            });return;
        }
        change(candidate->{
            if(receipt!=null){if(candidate.getJSONObject("ui").has(receipt))throw new IllegalStateException("这条建议已转为待办");candidate.getJSONObject("ui").put(receipt,"1");}
            String text=proposal.getString("text").trim();if(text.isEmpty()||text.length()>500)throw new IllegalArgumentException("待办正文无效");
            String when=proposal.optString("when","none");
            boolean template="daily".equals(proposal.optString("kind"));
            String date=template?day:"day".equals(when)?java.time.LocalDate.parse(proposal.getString("date")).toString()
                    :!future && "none".equals(when)?day:null;
            String key=createIn(candidate,date==null?"unscheduled_todo":"todo",null,date,new JSONObject().put("text",text));
            if(date==null){
                JSONObject schedule=new JSONObject();
                if(!proposal.isNull("period")){String period=proposal.getString("period");if(!FutureTodoTimes.validPeriod(period))throw new IllegalArgumentException("周期无效");
                    schedule.put("period",period).put("recurrence",proposal.optString("recurrence",""));}
                if("deadline".equals(when))schedule.put("due_date",java.time.LocalDate.parse(proposal.getString("due_date")).toString());
                if(schedule.length()>0)queueFutureSchedule(candidate,key,schedule);
            }
            if(template||!proposal.isNull("count")){
                JSONObject features=LocalFeatureRepository.normalized(nativeFeaturesIn(candidate));
                if(template){String id=UUID.randomUUID().toString();LocalFeatureRepository.addTemplate(features,id,text);
                    features.getJSONObject("uses").put(id+"@"+day,new JSONObject().put("template_id",id).put("date",day).put("todo_key",key).put("text",text).put("template_version",1).put("created_at",Instant.now().toString()));}
                if(!proposal.isNull("count") && date!=null){String count=proposal.optString("count");
                    if(!count.matches("[1-9][0-9]{0,3}|∞"))throw new IllegalArgumentException("计次无效");
                    TodoRemarks.saveIn(features,new TodoRemarks.Draft(key,date,account,scope,0,"0/"+count+" 次"));}
                candidate.put("native_local_features_v1",features);
            }
            if(slot!=null)candidate.getJSONObject("drafts").remove(slot);
        });
    }

    public synchronized void applyTodoAction(JSONObject shown, boolean postpone) throws Exception {
        applyTodoBatch(java.util.Collections.singletonList(shown), postpone ? "postpone" : "delete");
    }

    /** Validate every displayed revision before committing any writes to the queue. */
    public synchronized void applyTodoBatch(java.util.List<JSONObject> shownRows, String action) throws Exception {
        if (!java.util.Arrays.asList("complete", "postpone", "delete").contains(action))
            throw new IllegalArgumentException("未知的待办操作");
        change(candidate -> {
            for (JSONObject shown : shownRows) {
                String key = shown.getString("entity_id");
                JSONObject row = editableEntry(candidate, key).getJSONObject("local");
                if (!"todo".equals(row.optString("source")) || deleted(row) || !JsonUtil.equal(row, shown))
                    throw new IllegalStateException("待办已变化，请重新选择");
                if ("complete".equals(action)) {
                    setCompleteIn(candidate, key, true, "todo");
                } else {
                    if ("postpone".equals(action)) {
                        String day = java.time.LocalDate.parse(row.getString("date")).plusDays(1).toString();
                        createIn(candidate, "todo", null, day, new JSONObject().put("text", row.getString("text")));
                    }
                    removeIn(candidate, key);
                }
            }
        });
    }

    public synchronized void removeSelectedNotes(java.util.List<JSONObject> shown) throws Exception {
        change(candidate->{
            for(JSONObject note:shown){
                String key=note.getString("entity_id");JSONObject local=editableEntry(candidate,key).getJSONObject("local");
                if(!"note_entry".equals(local.optString("source"))||deleted(local)||!JsonUtil.equal(local,note)||hasFrozen(candidate,key))
                    throw new IllegalStateException("所选碎碎念中有记录已经变化，请重新核对");
                removeIn(candidate,key);
            }
        });
    }

    public synchronized void remove(String key) throws Exception {
        change(candidate -> removeIn(candidate, key));
    }

    private static void removeIn(JSONObject candidate, String key) throws Exception {
        JSONObject entry = editableEntry(candidate, key), row = JsonUtil.copy(entry.getJSONObject("local"));
        if ("memo_group".equals(row.getString("source"))) {
            if (!entry.isNull("server") || hasFrozen(candidate, key))
                throw new IllegalStateException("已同步分组暂不在本机删除；分组和笔记均保留，可继续改名和编辑笔记");
            for (String otherKey : JsonUtil.keys(candidate.getJSONObject("entities"))) {
                JSONObject other = candidate.getJSONObject("entities").getJSONObject(otherKey).getJSONObject("local");
                if ("memo_note".equals(other.optString("source"))
                        && row.getString("source_id").equals(other.optString("group_id")) && !deleted(other))
                    throw new IllegalStateException("请先处理组内笔记；本机首版不批量删除备忘录组");
            }
        }
        // Keep the last actual local text even when a later server tombstone redacts its body.
        entry.put("deleted_local_copy", JsonUtil.copy(row));
        row.put("deleted_at", Instant.now().toString()).put("updated_at", Instant.now().toString());
        entry.put("local", row);
        if (entry.isNull("server") && !hasFrozen(candidate, key) && !entry.has("transition_source")) {
            removeOperations(candidate, key);
            entry.put("dirty", false).put("local_only_deleted", true);
        } else {
            entry.put("dirty", true);
            enqueue(candidate, row, "delete");
        }
    }

    /** Restore a local soft deletion or enqueue the server's explicit versioned restore operation. */
    public synchronized void restore(String key) throws Exception {
        change(candidate -> {
            JSONObject entry = candidate.getJSONObject("entities").optJSONObject(key);
            if (entry == null) throw new IllegalArgumentException("本机记录不存在");
            JSONObject current = entry.getJSONObject("local");
            if (!deleted(current)) return;
            String source = current.optString("source");
            if (!isOneOf(source, "todo", "unscheduled_todo", "note_entry", "legacy_daily_note", "memo_group", "memo_note"))
                throw new IllegalArgumentException("此类离线副本不支持恢复");
            if (entry.has("transition_archive_source") && entry.isNull("server") && entry.optBoolean("local_only_retained"))
                throw new IllegalStateException("此副本来自未完成的排期，原文已归档；请从原未来事项重新排期，未创建重复待办");
            JSONObject datedCounterpart = "unscheduled_todo".equals(source)
                    ? candidate.getJSONObject("entities").optJSONObject("todo:" + current.optString("source_id")) : null;
            if (entry.has("transition_completed") || datedCounterpart != null && !isArchivedTransitionTarget(datedCounterpart, key))
                throw new IllegalStateException("此事项已有日期副本，请到对应日期待办中查看或恢复；未来来源仍保留，未重复创建");
            if (entry.has("pending_transition") || entry.has("transition_source"))
                throw new IllegalStateException("排期结果尚待核实，请先同步处理；事项与原请求均保留");
            if (unresolvedConflict(candidate, key) != null)
                throw new IllegalStateException("请先保留并处理这条记录的冲突");
            JSONObject server = entry.optJSONObject("server");
            if ("memo_note".equals(source)) {
                String groupId = current.optString("group_id");
                JSONObject parent = candidate.getJSONObject("entities").optJSONObject("memo-group:" + groupId);
                if (parent == null || parent.optJSONObject("local") == null || deleted(parent.getJSONObject("local"))
                        || unresolvedConflict(candidate, "memo-group:" + groupId) != null)
                    throw new IllegalStateException("请先恢复或处理所属分组；笔记原文仍在回收站保留");
                JSONObject confirmedParent = parent.optJSONObject("server");
                if (server != null && (confirmedParent == null || deleted(confirmedParent)))
                    throw new IllegalStateException("所属分组尚未完成线上恢复，请先同步分组；笔记原文保留");
            }
            if (server != null && hasPending(candidate, key))
                throw new IllegalStateException("删除请求尚待核实，请联网确认后再恢复；原文仍保留");
            JSONObject retained = entry.optJSONObject("deleted_local_copy");
            JSONObject restored = JsonUtil.copy(retained == null ? current : retained);
            restored.put("deleted_at", JSONObject.NULL).put("deleted", false)
                    .put("updated_at", Instant.now().toString());
            if (server == null) {
                if (hasFrozen(candidate, key))
                    throw new IllegalStateException("旧提交结果尚未核实，不能重写原请求");
                removeOperations(candidate, key);
                validateRow(restored);
                entry.put("local", restored).put("dirty", true);
                entry.remove("local_only_deleted");
                JSONObject createPayload = JsonUtil.copy(restored);
                boolean todo = isOneOf(source, "todo", "unscheduled_todo");
                if (todo) createPayload.put("completed", false);
                enqueue(candidate, createPayload, "upsert");
                JSONObject schedule = entry.optJSONObject("future_schedule_pending");
                if ("unscheduled_todo".equals(source) && schedule != null) {
                    JSONObject payload = JsonUtil.copy(createPayload).put("period", schedule.getString("period"))
                            .put("recurrence", schedule.getString("recurrence"));
                    if (schedule.has("due_date")) payload.put("due_date",schedule.getString("due_date"));
                    enqueue(candidate, payload, "schedule");
                }
                if (todo && completed(restored)) enqueue(candidate, restored, "complete");
            } else {
                if (!deleted(server))
                    throw new IllegalStateException("线上删除尚未确认，请先同步核对；原记录仍保留");
                restored.put("version", server.getLong("version"));
                // Older tombstones may contain no body: do not fabricate a blank visible record.
                if (retained != null) entry.put("local", restored);
                entry.put("dirty", true);
                entry.remove("local_only_deleted");
                enqueue(candidate, restored, "restore");
            }
        });
    }

    public synchronized void setDraft(String slot, String text) throws Exception {
        if (slot == null || slot.isEmpty() || text == null) throw new IllegalArgumentException("草稿不能为空");
        change(candidate -> candidate.getJSONObject("drafts").put(slot, text));
    }

    public synchronized String draft(String slot) { return state.optJSONObject("drafts").optString(slot, ""); }

    /** An explicitly emptied editor is a draft too; only a successful submit consumes its slot. */
    public synchronized boolean containsDraft(String slot) {
        return slot != null && state.optJSONObject("drafts").has(slot);
    }

    public synchronized void setUiState(String key, String value) throws Exception {
        if (key == null || value == null) throw new IllegalArgumentException("界面状态无效");
        change(candidate -> candidate.getJSONObject("ui").put(key, value));
    }

    public synchronized String uiState(String key, String fallback) { return state.optJSONObject("ui").optString(key, fallback); }

    public synchronized JSONObject nextOperation() {
        JSONArray operations = state.optJSONArray("operations");
        if (operations.length() == 0) return null;
        JSONObject first = operations.optJSONObject(0);
        return "conflict".equals(first.optString("status")) ? null : JsonUtil.copy(first);
    }

    public synchronized JSONObject confirmed(String key) {
        JSONObject entry = state.optJSONObject("entities").optJSONObject(key);
        return entry == null ? null : JsonUtil.copy(entry.optJSONObject("server"));
    }

    public synchronized JSONObject freezeOperation(String opId, JSONObject wire) throws Exception {
        final JSONObject[] result = new JSONObject[1];
        if (wire == null) throw new IllegalArgumentException("同步请求不能为空");
        change(candidate -> {
            JSONObject target = candidate.optJSONObject("workspace");
            if (target != null && "public".equals(target.optString("mode"))) {
                if (!target.optBoolean("upload_consented", false))
                    throw new IllegalStateException("公开工作台上传尚未确认；本机记录和队列保留");
                if (!"public".equals(wire.optString("identity_mode"))
                        || !target.optString("origin").equals(wire.optString("origin"))
                        || !target.optString("scope_id").equals(wire.optString("scope_id"))
                        || !target.optString("account_id").equals(wire.optString("account_id")))
                    throw new IllegalStateException("公开工作台请求身份不匹配，原队列保留");
            }
            JSONArray operations = candidate.getJSONArray("operations");
            JSONObject operation = findOperation(candidate, opId);
            if (operation == null) throw new IllegalArgumentException("同步操作不存在");
            if (operations.length() == 0 || !opId.equals(operations.getJSONObject(0).getString("op_id")))
                throw new IllegalStateException("同步操作必须依次提交");
            if ("conflict".equals(operation.getString("status"))) throw new IllegalStateException("请先处理冲突");
            JSONObject existing = operation.optJSONObject("wire");
            if (existing != null && !JsonUtil.equal(existing, wire))
                throw new IllegalStateException("已尝试的同步请求不可改变；请保留原操作并核对结果");
            operation.put("wire", JsonUtil.copy(wire)).put("status", "frozen");
            result[0] = JsonUtil.copy(operation);
        });
        return result[0];
    }

    public synchronized void acknowledge(String opId, JSONObject serverRow) throws Exception {
        acknowledge(opId, serverRow, null);
    }

    public synchronized void acknowledge(String opId, JSONObject serverRow, JSONObject schedule) throws Exception {
        change(candidate -> {
            JSONObject operation = findOperation(candidate, opId);
            if (operation == null) return; // Repeated completion notifications cannot acknowledge another request.
            JSONArray queue = candidate.getJSONArray("operations");
            if (queue.length() == 0 || !opId.equals(queue.getJSONObject(0).getString("op_id"))
                    || operation.optJSONObject("wire") == null)
                throw new IllegalStateException("只可确认已冻结且依次提交的操作");
            String key = operation.getString("entity_id");
            if (serverRow == null || !key.equals(serverRow.optString("entity_id")))
                throw new IllegalArgumentException("同步收据身份不匹配");
            JSONObject entry = candidate.getJSONObject("entities").getJSONObject(key);
            if (serverRow.optLong("version", -1) < 1) throw new IllegalArgumentException("同步收据版本无效");
            long oldVersion = entry.optJSONObject("server") == null ? 0 : entry.getJSONObject("server").optLong("version");
            if (serverRow.getLong("version") < oldVersion) throw new IllegalArgumentException("同步收据比已确认数据更旧");
            JSONObject oldSchedule = FutureTodoSchedule.confirmed(candidate, key, entry);
            entry.put("server", JsonUtil.copy(serverRow));
            if ("unscheduled_todo".equals(serverRow.optString("source"))) {
                if ("schedule".equals(operation.optString("action"))) {
                    if (schedule == null || schedule.optLong("version") != serverRow.getLong("version"))
                        throw new IllegalStateException("排期结果尚未核对，原请求保留");
                    entry.remove("future_schedule_pending");
                } else if ("complete".equals(operation.optString("action")) && oldSchedule != null
                        && serverRow.getLong("version") == oldVersion + 1) {
                    // The completion PATCH can only update completion and timestamps at this version.
                    scheduleFromCompletion(candidate, key, oldSchedule, serverRow.getLong("version"));
                }
                if (schedule != null) scheduleFromCompletion(candidate, key, schedule, serverRow.getLong("version"));
            }
            JSONArray operations = candidate.getJSONArray("operations");
            for (int index = 0; index < operations.length(); index++)
                if (opId.equals(operations.getJSONObject(index).getString("op_id"))) { operations.remove(index); break; }
            boolean more = hasPending(candidate, key);
            entry.put("dirty", more);
            if (!more) {
                JSONObject local = JsonUtil.copy(serverRow);
                JSONObject wire = operation.optJSONObject("wire");
                if ("note_entry".equals(local.optString("source")) && wire != null
                        && wire.optJSONObject("headers") != null && wire.getJSONObject("headers").optString("X-Note-Labels-Version").equals("3")
                        && wire.getJSONObject("body").optJSONArray("labels") != null) {
                    local.put("labels", JsonUtil.copy(wire.getJSONObject("body").getJSONArray("labels")));
                    // The canonical server row remains byte-for-byte its authenticated projection.
                    // LabelRepository hydration owns the current registry/raw entry cache separately.
                    entry.put("labels_unknown", true);
                }
                entry.put("local", local);
            }
            refreshLabelsIntent(candidate, key);
        });
    }

    private static void scheduleFromCompletion(JSONObject candidate, String key, JSONObject detail, long version) throws Exception {
        JSONObject features = candidate.optJSONObject("todo_features_v1");
        if (features == null) features = new JSONObject();
        FutureTodoSchedule.save(features, key, JsonUtil.copy(detail).put("version", version).put("scope", candidate.getString("scope_id")));
        candidate.put("todo_features_v1", features);
    }

    /** Confirm the source tombstone and dated target in the same durable transaction. */
    public synchronized void acknowledgeFutureTransition(String opId, JSONObject sourceRow, JSONObject targetRow) throws Exception {
        acknowledgeFutureTransition(opId, sourceRow, targetRow, java.util.Collections.emptyList());
    }

    public synchronized void acknowledgeFutureTransition(String opId, JSONObject sourceRow, JSONObject targetRow,
                                                           java.util.List<JSONObject> verifiedRows) throws Exception {
        change(candidate -> {
            JSONObject operation = findOperation(candidate, opId);
            if (operation == null) return;
            if (!opId.equals(candidate.getJSONArray("operations").getJSONObject(0).getString("op_id"))
                    || operation.optJSONObject("wire") == null || !isOneOf(operation.optString("action"), "move", "complete_today"))
                throw new IllegalStateException("只能确认原已冻结的排期请求");
            String sourceKey = operation.getString("entity_id"), targetKey = operation.getJSONObject("payload").getString("target_key");
            if (sourceRow == null || targetRow == null || !sourceKey.equals(sourceRow.optString("entity_id"))
                    || !targetKey.equals(targetRow.optString("entity_id")) || !deleted(sourceRow) || deleted(targetRow)
                    || sourceRow.optLong("version", 0) < 1 || targetRow.optLong("version", 0) < 1)
                throw new IllegalArgumentException("排期确认实体不一致，原操作保留");
            JSONObject source = candidate.getJSONObject("entities").getJSONObject(sourceKey);
            JSONObject target = candidate.getJSONObject("entities").getJSONObject(targetKey);
            JSONObject oldTarget = target.optJSONObject("server");
            if (oldTarget != null && oldTarget.optLong("version") > targetRow.getLong("version"))
                throw new IllegalStateException("排期结果比已确认日期副本更旧");
            candidate.getJSONArray("operations").remove(0);
            source.put("server", JsonUtil.copy(sourceRow)).put("local", JsonUtil.copy(sourceRow)).put("dirty", hasPending(candidate, sourceKey));
            if (source.optJSONObject("pending_transition") != null)
                source.put("transition_completed", JsonUtil.copy(source.getJSONObject("pending_transition")));
            source.remove("pending_transition");
            target.put("server", JsonUtil.copy(targetRow)).put("dirty", hasPending(candidate, targetKey));
            if (!hasPending(candidate, targetKey)) target.put("local", JsonUtil.copy(targetRow));
            target.remove("transition_source");
            // The Worker creates the next repeat under a different UUID in the same transaction.
            // Recovery uses the verified snapshot too, because a replay response may omit that UUID.
            JSONObject entities = candidate.getJSONObject("entities");
            for (JSONObject row : verifiedRows) {
                String key = row.optString("entity_id");
                if ("unscheduled_todo".equals(row.optString("source")) && !deleted(row) && !entities.has(key))
                    entities.put(key, new JSONObject().put("server", JsonUtil.copy(row))
                            .put("local", JsonUtil.copy(row)).put("dirty", false));
            }
        });
    }

    public synchronized void markFutureTransitionConflict(String opId, JSONObject remoteSource, JSONObject remoteTarget, String reason) throws Exception {
        change(candidate -> {
            JSONObject operation = findOperation(candidate, opId);
            if (operation == null) return;
            markConflictIn(candidate, operation, remoteSource, reason);
            JSONObject conflict = conflictByOperation(candidate, opId);
            conflict.put("transition_remote_target", remoteTarget == null ? JSONObject.NULL : JsonUtil.copy(remoteTarget));
        });
    }

    public synchronized void markConflict(String opId, JSONObject remoteOrNull, String reason) throws Exception {
        change(candidate -> {
            JSONObject operation = findOperation(candidate, opId);
            if (operation == null) return;
            markConflictIn(candidate, operation, remoteOrNull, reason);
        });
    }

    public synchronized void markNoteLabelsConflict(String opId, JSONObject remote, JSONObject raw, boolean verified, String reason) throws Exception {
        change(candidate -> {
            JSONObject operation = findOperation(candidate, opId);
            if (operation == null) return;
            markConflictIn(candidate, operation, remote, reason);
            JSONObject conflict = conflictByOperation(candidate, opId);
            conflict.put("labels_remote", raw == null ? JSONObject.NULL : JsonUtil.copy(raw)).put("labels_remote_verified", verified);
        });
    }

    private static void markConflictIn(JSONObject candidate, JSONObject operation, JSONObject remote, String reason) throws Exception {
        String key = operation.getString("entity_id");
        JSONObject entry = candidate.getJSONObject("entities").getJSONObject(key);
        if (remote != null && !key.equals(remote.optString("entity_id")))
            throw new IllegalArgumentException("冲突数据身份不匹配");
        JSONObject conflict = unresolvedConflict(candidate, key);
        if (conflict == null) {
            conflict = new JSONObject().put("op_id", operation.getString("op_id")).put("entity_id", key)
                    .put("baseline", entry.isNull("server") ? JSONObject.NULL : JsonUtil.copy(entry.getJSONObject("server")))
                    .put("local", JsonUtil.copy(entry.getJSONObject("local"))).put("operation", JsonUtil.copy(operation))
                    .put("created_at", Instant.now().toString()).put("resolved", false);
            candidate.getJSONArray("conflicts").put(conflict);
        }
        conflict.put("remote", remote == null ? JSONObject.NULL : JsonUtil.copy(remote)).put("reason", reason == null ? "线上版本已变化" : reason);
        JSONObject transition = entry.optJSONObject("pending_transition");
        if (transition != null) {
            String targetKey = transition.getString("target_key");
            JSONObject target = candidate.getJSONObject("entities").optJSONObject(targetKey);
            if (target != null) conflict.put("transition_target_local", JsonUtil.copy(target.getJSONObject("local")))
                    .put("transition_target_operations", operationsFor(candidate, targetKey));
        }
        operation.put("status", "conflict");
        entry.put("dirty", true);
    }

    public synchronized void resolveUsingServer(String opId) throws Exception {
        change(candidate -> resolveIn(candidate, opId));
    }

    private static JSONObject resolveIn(JSONObject candidate, String opId) throws Exception {
        JSONObject conflict = conflictByOperation(candidate, opId);
        if (conflict == null || conflict.optBoolean("resolved")) throw new IllegalArgumentException("待处理冲突不存在");
        String key = conflict.getString("entity_id");
        JSONObject entry = candidate.getJSONObject("entities").getJSONObject(key);
        JSONObject desired = JsonUtil.copy(entry.getJSONObject("local"));
        conflict.put("local", JsonUtil.copy(desired)).put("retained_operations", operationsFor(candidate, key))
                .put("resolved", true).put("resolved_at", Instant.now().toString()).put("resolution", "server_with_local_archive");
        removeOperations(candidate, key);
        JSONObject schedule = entry.optJSONObject("future_schedule_pending");
        if (schedule != null) {
            conflict.put("local_schedule", JsonUtil.copy(schedule));
            entry.remove("future_schedule_pending");
        }
        JSONObject remote = conflict.optJSONObject("remote");
        JSONObject transition = entry.optJSONObject("pending_transition");
        if (transition != null) {
            String targetKey = transition.getString("target_key");
            JSONObject target = candidate.getJSONObject("entities").optJSONObject(targetKey);
            if (target != null) {
                conflict.put("transition_target_local", JsonUtil.copy(target.getJSONObject("local")))
                        .put("transition_target_operations", operationsFor(candidate, targetKey));
                JSONObject targetConflict = unresolvedConflict(candidate, targetKey);
                JSONObject remoteTarget = conflict.optJSONObject("transition_remote_target");
                if (targetConflict != null) {
                    JSONObject latestTarget = targetConflict.optJSONObject("remote");
                    if (latestTarget != null && (remoteTarget == null || latestTarget.optLong("version", 0) >= remoteTarget.optLong("version", 0)))
                        remoteTarget = latestTarget;
                    targetConflict.put("local", JsonUtil.copy(target.getJSONObject("local")))
                            .put("retained_operations", operationsFor(candidate, targetKey)).put("resolved", true)
                            .put("resolved_at", Instant.now().toString()).put("resolution", "source_transition_choice_with_local_archive")
                            .put("resolved_by_source_op", opId);
                }
                removeOperations(candidate, targetKey);
                if (remoteTarget != null) {
                    if (!targetKey.equals(remoteTarget.optString("entity_id"))) throw new IllegalArgumentException("日期冲突目标身份不一致");
                    target.put("server", JsonUtil.copy(remoteTarget)).put("local", JsonUtil.copy(remoteTarget));
                    target.remove("local_only_retained"); target.remove("transition_archive_source");
                }
                else target.put("local", JsonUtil.copy(target.getJSONObject("local")).put("deleted_at", Instant.now().toString()))
                        .put("local_only_retained", true).put("transition_archive_source", key);
                target.put("dirty", false); target.remove("transition_source");
                if (remoteTarget != null && remote != null && deleted(remote))
                    entry.put("transition_completed", JsonUtil.copy(transition));
            }
            entry.remove("pending_transition");
        }
        if (remote == null) {
            JSONObject tombstone = JsonUtil.copy(desired).put("deleted_at", Instant.now().toString()).put("remote_missing", true);
            entry.put("server", JSONObject.NULL).put("local", tombstone).put("dirty", false);
        } else entry.put("server", JsonUtil.copy(remote)).put("local", JsonUtil.copy(remote)).put("dirty", false);
        return desired;
    }

    public synchronized String resolveWithCopy(String opId) throws Exception {
        final String[] result = new String[1];
        change(candidate -> {
            JSONObject conflict = conflictByOperation(candidate, opId);
            if (conflict == null || conflict.optBoolean("resolved")) throw new IllegalArgumentException("待处理冲突不存在");
            JSONObject desired = candidate.getJSONObject("entities").getJSONObject(conflict.getString("entity_id")).getJSONObject("local");
            String source = desired.getString("source");
            if ("legacy_daily_note".equals(source)) source = "note_entry";
            if ("memo_note".equals(source)) {
                JSONObject parent = candidate.getJSONObject("entities").optJSONObject("memo-group:" + desired.optString("group_id"));
                if (parent == null || deleted(parent.getJSONObject("local")))
                    throw new IllegalStateException("原备忘录组不可用；本地内容仍保留，请先新建或选择有效分组");
            }
            JSONObject content = JsonUtil.copy(desired);
            if ("note_entry".equals(source) && !conflict.getJSONObject("operation").getJSONObject("payload").has("labels")) content.remove("labels");
            resolveIn(candidate, opId);
            result[0] = createIn(candidate, source, desired.optString("category", null),
                    desired.isNull("date") ? null : desired.optString("date", null), content);
            JSONObject schedule = conflict.optJSONObject("local_schedule");
            if ("unscheduled_todo".equals(source) && schedule != null)
                queueFutureSchedule(candidate,result[0],schedule);
            conflict.put("resolution", "new_identity_with_local_archive").put("copy_entity_id", result[0]);
            if ("todo".equals(source) && completed(desired)) {
                JSONObject entry = candidate.getJSONObject("entities").getJSONObject(result[0]);
                JSONObject completed = JsonUtil.copy(entry.getJSONObject("local")).put("completed", true);
                entry.put("local", completed);
                enqueue(candidate, completed, "complete");
            }
        });
        return result[0];
    }

    /** Explicit alternative after the server definitively rejected a new historical note. */
    public synchronized String copyNoteToToday(String opId) throws Exception {
        final String[] copied = new String[1];
        final String today = java.time.LocalDate.now(java.time.ZoneId.of("Asia/Shanghai")).toString();
        change(candidate -> {
            JSONObject conflict = conflictByOperation(candidate, opId);
            if (conflict == null || conflict.optBoolean("resolved")
                    || !conflict.optString("reason").contains("NOTES_TODAY_ONLY")
                    || conflict.optJSONObject("remote") != null)
                throw new IllegalStateException("此记录不是已明确拒绝的跨日新增；原请求和正文保留");
            String key = conflict.getString("entity_id");
            JSONObject entry = candidate.getJSONObject("entities").getJSONObject(key);
            JSONObject original = JsonUtil.copy(entry.getJSONObject("local"));
            if (!"note_entry".equals(original.optString("source")) || deleted(original)
                    || today.equals(original.optString("date")) || original.optLong("version", -1) != 0)
                throw new IllegalStateException("只能把未上传的原日期碎碎念另复制一份到今天");
            resolveIn(candidate, opId);
            // The rejected original remains an inspectable local record; its old wire stays archived unchanged.
            entry.put("server", JSONObject.NULL).put("local", original).put("dirty", false)
                    .put("local_only_retained", true);
            copied[0] = createIn(candidate, "note_entry", original.getString("category"), today,
                    new JSONObject().put("text", original.getString("text")));
            conflict.put("resolution", "explicit_copy_to_today_with_original_retained")
                    .put("copy_entity_id", copied[0]);
        });
        return copied[0];
    }

    /**
     * Applies only a verified COMPLETE workbench manifest. A partial download must
     * never call this method. Article reads are intentionally outside this set.
     */
    public synchronized void applyRemote(String accountId, String scopeId, JSONArray normalizedRows, JSONObject manifest) throws Exception {
        change(candidate -> applyRemoteIn(candidate, accountId, scopeId, normalizedRows, manifest, null));
    }

    /** A window proves only its returned rows. Absence must never retire any cached record. */
    public synchronized void applyRemoteWindow(String accountId, String scopeId, JSONArray rows, JSONObject index,
                                               String from, String to) throws Exception {
        JSONObject coverage = windowCoverage(index, from, to);
        change(candidate -> applyRemoteIn(candidate, accountId, scopeId, rows, index, coverage));
    }

    public synchronized JSONObject snapshotWindow() {
        JSONObject coverage = state.optJSONObject("snapshot_window");
        return coverage == null ? new JSONObject() : JsonUtil.copy(coverage);
    }

    private static JSONObject windowCoverage(JSONObject index, String from, String to) throws Exception {
        if (index == null || !SyncEngine.FORMAT_V2.equals(index.optString("snapshot_format")))
            throw new IllegalArgumentException("工作台日期窗口需要 v2 快照");
        checkedWebsiteReadManifest(index);
        LocalDate first = windowDate(from), last = windowDate(to);
        if (first.isAfter(last) || first.plusDays(59).isBefore(last))
            throw new IllegalArgumentException("工作台日期窗口无效");
        return new JSONObject().put("scope_id", index.getString("scope_id")).put("manifest_hash", index.getString("manifest_hash"))
                .put("snapshot_format", index.getString("snapshot_format")).put("from", from).put("to", to)
                .put("read_at", System.currentTimeMillis());
    }

    private static LocalDate windowDate(String date) {
        if (date == null || !date.matches("(?!0000)[0-9]{4}-[0-9]{2}-[0-9]{2}"))
            throw new IllegalArgumentException("工作台窗口日期无效");
        try { return LocalDate.parse(date); }
        catch (java.time.DateTimeException invalid) { throw new IllegalArgumentException("工作台窗口日期无效", invalid); }
    }

    private static boolean coversDate(JSONObject coverage, String date) throws Exception {
        return date.compareTo(coverage.getString("from")) >= 0 && date.compareTo(coverage.getString("to")) <= 0;
    }

    private static void applyRemoteIn(JSONObject candidate, String accountId, String scopeId,
                                      JSONArray normalizedRows, JSONObject manifest, JSONObject coverage) throws Exception {
        if (normalizedRows == null || manifest == null || !manifest.optBoolean("complete")
                || !isOneOf(manifest.optString("snapshot_format"), "haoduoyu-workbench-snapshot-v1", "haoduoyu-workbench-snapshot-v2"))
            throw new IllegalArgumentException("未取得完整快照，本机数据保持不变");
        pin(candidate, "account_id", accountId);
        pin(candidate, "scope_id", scopeId);
        if (!scopeId.equals(manifest.optString("scope_id"))) throw new IllegalArgumentException("快照身份范围不一致");
        JSONObject entities = candidate.getJSONObject("entities");
        Set<String> seen = new HashSet<>();
        for (int index = 0; index < normalizedRows.length(); index++) {
            JSONObject remote = JsonUtil.copy(normalizedRows.getJSONObject(index));
            if (coverage != null) {
                if (!remote.has("date")) throw new IllegalArgumentException("窗口记录缺少日期");
                if (!remote.isNull("date") && !coversDate(coverage, windowDate(remote.getString("date")).toString()))
                    throw new IllegalArgumentException("工作台记录超出已核验日期窗口");
            }
            if (isOneOf(remote.optString("source"), "unscheduled_todo", "note_label")
                    && !"haoduoyu-workbench-snapshot-v2".equals(manifest.optString("snapshot_format")))
                throw new IllegalArgumentException("旧快照不能覆盖未来事项或新标签");
            // v2's note_labels is a legacy shadow, never the v3 multi-label registry.
            if ("note_label".equals(remote.optString("source"))) continue;
            String key = remote.getString("entity_id");
            if (!seen.add(key) || key.startsWith("article:") || remote.optLong("version", 0) < 1)
                throw new IllegalArgumentException("快照实体无效或重复");
            JSONObject existing = entities.optJSONObject(key);
            if (existing == null) {
                JSONObject added = new JSONObject().put("server", remote).put("local", JsonUtil.copy(remote)).put("dirty", false);
                if ("note_entry".equals(remote.optString("source"))) added.put("labels_unknown", true);
                entities.put(key, added);
                continue;
            }
            JSONObject baseline = existing.optJSONObject("server");
            if (baseline != null && remote.getLong("version") < baseline.optLong("version", 0))
                throw new IllegalStateException("收到比已确认数据更旧的快照，保留本机数据并暂停本次对账");
            JSONObject transition = existing.optJSONObject("pending_transition");
            if (coverage != null && transition != null && !coversDate(coverage, transition.getString("date"))) {
                // Reconciliation needs both the undated source and its dated destination.
                continue;
            }
            if (!existing.optBoolean("dirty")) {
                JSONObject local = JsonUtil.copy(remote);
                if ("note_entry".equals(remote.optString("source")) && baseline != null && sameRemote(baseline, remote)
                        && existing.getJSONObject("local").optJSONArray("labels") != null)
                    local.put("labels", JsonUtil.copy(existing.getJSONObject("local").getJSONArray("labels")));
                existing.put("server", remote).put("local", local).put("dirty", false);
                if (existing.has("transition_archive_source")) { existing.remove("transition_archive_source"); existing.remove("local_only_retained"); }
                if ("note_entry".equals(remote.optString("source"))) existing.put("labels_unknown", true);
            } else if (baseline == null || !sameRemote(baseline, remote)) {
                JSONObject first = firstFor(candidate, key);
                if (first != null) {
                    markConflictIn(candidate, first, remote, deleted(remote)
                            ? "线上记录已删除，未恢复或覆盖；本地内容仍保留" : "线上记录已更新，本地修改保留待核对");
                    if (transition != null) {
                        JSONObject remoteTarget = null;
                        for (int incoming = 0; incoming < normalizedRows.length(); incoming++) {
                            JSONObject row = normalizedRows.getJSONObject(incoming);
                            if (transition.getString("target_key").equals(row.optString("entity_id"))) { remoteTarget = row; break; }
                        }
                        unresolvedConflict(candidate, key).put("transition_remote_target", remoteTarget == null ? JSONObject.NULL : JsonUtil.copy(remoteTarget));
                    }
                }
            } else existing.put("server", JsonUtil.copy(remote)); // Upgrade a receipt placeholder to the exact verified row.
        }
        if (coverage == null) for (String key : JsonUtil.keys(entities)) {
            if (seen.contains(key) || key.startsWith("article:")) continue;
            JSONObject entry = entities.getJSONObject(key);
            String source = entry.getJSONObject("local").optString("source");
            if ("note_label".equals(source) || "unscheduled_todo".equals(source)
                    && !"haoduoyu-workbench-snapshot-v2".equals(manifest.optString("snapshot_format"))) continue;
            if (entry.isNull("server")) continue; // New offline records are not missing server rows.
            JSONObject first = firstFor(candidate, key);
            if (first != null) markConflictIn(candidate, first, null, "完整清单中已无此记录，本地内容保留，未重新创建");
            else {
                JSONObject tombstone = JsonUtil.copy(entry.getJSONObject("local"))
                        .put("deleted_at", Instant.now().toString()).put("remote_missing", true);
                entry.put("local", tombstone).put("dirty", false);
            }
        }
        // Website transitions predate this installation's local pending/completed metadata.
        // Their same-UUID dated counterpart is the surviving identity, not a second restorable future.
        for (String key : JsonUtil.keys(entities)) {
            JSONObject entry = entities.getJSONObject(key), server = entry.optJSONObject("server");
            if (server == null || !"unscheduled_todo".equals(server.optString("source")) || !deleted(server)) continue;
            String targetKey = "todo:" + server.getString("source_id");
            if (coverage != null && (!seen.contains(key) || !seen.contains(targetKey))) continue;
            JSONObject target = entities.optJSONObject(targetKey);
            if (target == null || !"todo".equals(target.getJSONObject("local").optString("source")) || isArchivedTransitionTarget(target, key)) continue;
            if (!entry.has("transition_completed")) entry.put("transition_completed", new JSONObject()
                    .put("target_key", targetKey).put("date", target.getJSONObject("local").getString("date"))
                    .put("action", "remote_transition").put("op_id", ""));
        }
        if (coverage == null) {
            candidate.put("manifest", JsonUtil.copy(manifest)).put("last_pull_at", Instant.now().toString()).put("sync_stage", new JSONObject());
            candidate.remove("snapshot_window");
        } else candidate.put("snapshot_window", JsonUtil.copy(coverage));
    }

    /** Read state is separate from the sync status, consent and outbox. */
    public synchronized JSONObject websiteReadState() {
        if (!state.has("website_read_v1")) return new JSONObject();
        try { return JsonUtil.copy(checkedWebsiteReadState(state)); }
        catch (Exception malformed) {
            try { return new JSONObject().put("code", "unavailable").put("unavailable", true).put("retry_at", 0)
                    .put("message", "网页读取进度格式无法识别，原数据保留；未覆盖或重新读取，请先核对保留资料"); }
            catch (org.json.JSONException impossible) { throw new IllegalStateException(impossible); }
        }
    }

    public synchronized boolean hasVerifiedWebsiteRead() {
        JSONObject receipt = websiteReadState().optJSONObject("last_success");
        JSONObject target = state.optJSONObject("workspace");
        return receipt != null && target != null && "public".equals(target.optString("mode"))
                && ApiClient.ORIGIN.equals(target.optString("origin"))
                && ApiClient.ORIGIN.equals(receipt.optString("origin"))
                && !state.optString("scope_id").isEmpty() && state.optString("scope_id").equals(receipt.optString("scope_id"))
                && LocalRepository.publicAccountId(ApiClient.ORIGIN, state.optString("scope_id")).equals(state.optString("account_id"))
                && state.optString("account_id").equals(receipt.optString("account_id"))
                && ApiClient.PUBLIC_BUSINESS_ID.equals(receipt.optString("identity"))
                && receipt.optString("manifest_hash").matches("[a-f0-9]{64}");
    }

    public synchronized void mutateWebsiteReadState(LabelStateChange mutation) throws Exception {
        change(candidate -> {
            JSONObject value = JsonUtil.copy(checkedWebsiteReadState(candidate));
            mutation.apply(value);
            candidate.put("website_read_v1", value);
            checkedWebsiteReadState(candidate);
        });
    }

    /** Unknown or malformed namespaces are retained, not repaired by an import. */
    private static JSONObject checkedWebsiteReadState(JSONObject candidate) throws Exception {
        if (!candidate.has("website_read_v1")) return new JSONObject().put("schema", 1);
        JSONObject value = candidate.optJSONObject("website_read_v1");
        if (value == null || !(value.opt("schema") instanceof Number) || !JsonUtil.equal(value.opt("schema"), 1))
            throw new IllegalStateException("网页读取进度版本或格式无法识别，原数据保留，未重置");
        for (String key : new String[]{"code", "message"})
            if (value.has(key) && !(value.opt(key) instanceof String)) throw invalidWebsiteRead();
        for (String key : new String[]{"retry_at", "verified_rows", "total_rows"})
            if (value.has(key) && !websiteReadInteger(value.opt(key))) throw invalidWebsiteRead();
        if (value.has("stage")) {
            JSONObject stage = value.optJSONObject("stage");
            if (stage == null || stage.optJSONObject("rows") == null) throw invalidWebsiteRead();
            checkedWebsiteReadManifest(stage);
            for (String key : JsonUtil.keys(stage.getJSONObject("rows")))
                if (stage.getJSONObject("rows").optJSONObject(key) == null) throw invalidWebsiteRead();
        }
        if (value.has("last_success")) checkedWebsiteReadReceipt(value.optJSONObject("last_success"));
        if (value.has("last_window")) {
            JSONObject receipt = value.optJSONObject("last_window");
            checkedWebsiteReadReceipt(receipt);
            windowCoverage(receipt, receipt.optString("from"), receipt.optString("to"));
        }
        return value;
    }

    private static void checkedWebsiteReadReceipt(JSONObject receipt) throws Exception {
        if (receipt == null) throw invalidWebsiteRead();
        checkedWebsiteReadManifest(receipt);
        for (String key : new String[]{"origin", "account_id", "identity", "read_at"})
            if (!(receipt.opt(key) instanceof String) || receipt.getString(key).isEmpty()) throw invalidWebsiteRead();
        for (String key : new String[]{"record_count", "active_count", "date_count"})
            if (!websiteReadInteger(receipt.opt(key))) throw invalidWebsiteRead();
        for (String key : new String[]{"counts", "date_counts"}) {
            JSONObject counts = receipt.optJSONObject(key);
            if (counts == null) throw invalidWebsiteRead();
            for (String name : JsonUtil.keys(counts)) if (!websiteReadInteger(counts.opt(name))) throw invalidWebsiteRead();
        }
    }

    private static void checkedWebsiteReadManifest(JSONObject value) {
        if (!(value.opt("scope_id") instanceof String) || !value.optString("scope_id").matches("[a-f0-9]{64}")
                || !(value.opt("manifest_hash") instanceof String) || !value.optString("manifest_hash").matches("[a-f0-9]{64}")
                || !isOneOf(value.optString("snapshot_format"), "haoduoyu-workbench-snapshot-v1", "haoduoyu-workbench-snapshot-v2"))
            throw invalidWebsiteRead();
    }

    private static boolean websiteReadInteger(Object value) {
        if (!(value instanceof Number)) return false;
        double number = ((Number) value).doubleValue();
        return !Double.isInfinite(number) && !Double.isNaN(number) && number >= 0
                && number <= 9007199254740991d && number == Math.rint(number);
    }

    private static IllegalStateException invalidWebsiteRead() {
        return new IllegalStateException("网页读取进度损坏，原数据保留，未覆盖或重置");
    }

    /**
     * First connection, complete merge and source receipt have one durable commit.
     * Only identity fields are compared: local saves during a download survive.
     * Existing sync consent and configured background behavior are not changed.
     */
    synchronized void applyWebsiteRead(JSONObject binding, JSONArray rows, JSONObject manifest,
                                       JSONObject receipt) throws Exception {
        applyWebsiteRead(binding, rows, manifest, receipt, null);
    }

    synchronized void applyWebsiteReadWindow(JSONObject binding, JSONArray rows, JSONObject index,
                                             JSONObject receipt, String from, String to) throws Exception {
        applyWebsiteRead(binding, rows, index, receipt, windowCoverage(index, from, to));
    }

    private void applyWebsiteRead(JSONObject binding, JSONArray rows, JSONObject manifest,
                                  JSONObject receipt, JSONObject coverage) throws Exception {
        JSONObject[] submitted = new JSONObject[1];
        try {
            change(candidate -> {
                JSONObject previousRead = checkedWebsiteReadState(candidate);
                if (!JsonUtil.equal(identityBinding(candidate), binding))
                    throw new IllegalStateException("读取期间本机工作台身份或授权已改变，未合入下载；请重新读取");
                boolean fresh = candidate.getString("account_id").isEmpty()
                        && candidate.getString("scope_id").isEmpty()
                        && (candidate.optJSONObject("workspace") == null || candidate.getJSONObject("workspace").length() == 0);
                String scope = manifest.getString("scope_id");
                JSONObject target = discoverPublicTargetIn(candidate, ApiClient.ORIGIN, scope);
                JSONObject priorStage = candidate.optJSONObject("sync_stage");
                priorStage = priorStage == null ? new JSONObject() : JsonUtil.copy(priorStage);
                applyRemoteIn(candidate, target.getString("account_id"), scope, rows, manifest, coverage);
                candidate.put("sync_stage", priorStage);
                if (fresh) candidate.getJSONObject("workspace").put("read_only_import", true);
                JSONObject result = JsonUtil.copy(receipt);
                if (coverage != null) {
                    JSONObject windowReceipt = result.getJSONObject("last_success");
                    if (!scope.equals(windowReceipt.optString("scope_id"))
                            || !coverage.getString("manifest_hash").equals(windowReceipt.optString("manifest_hash"))
                            || !target.getString("account_id").equals(windowReceipt.optString("account_id"))
                            || !ApiClient.ORIGIN.equals(windowReceipt.optString("origin"))
                            || !ApiClient.PUBLIC_BUSINESS_ID.equals(windowReceipt.optString("identity")))
                        throw new IllegalArgumentException("工作台窗口读取回执与已核验来源不一致");
                    windowReceipt.put("from", coverage.getString("from")).put("to", coverage.getString("to"));
                    result.remove("last_success");
                    if (previousRead.has("last_success")) result.put("last_success", JsonUtil.copy(previousRead.getJSONObject("last_success")));
                    result.put("last_window", windowReceipt);
                }
                candidate.put("website_read_v1", result);
                checkedWebsiteReadState(candidate);
            }, submitted);
        } catch (Exception failure) {
            // A Store may commit and then throw. Reconcile exact bytes, never replay.
            if (submitted[0] == null) throw failure;
            uncertainNativeCommitCandidate = JsonUtil.copy(submitted[0]);
            try {
                reconcileNativeCommitOutcome();
                if (!JsonUtil.equal(state, submitted[0])) throw failure;
            } catch (Exception unreadable) {
                if (unreadable != failure) failure.addSuppressed(unreadable);
                throw failure;
            }
        }
    }

    static JSONObject identityBinding(JSONObject candidate) throws Exception {
        JSONObject target = candidate.optJSONObject("workspace");
        return new JSONObject().put("account_id", candidate.getString("account_id"))
                .put("scope_id", candidate.getString("scope_id"))
                .put("workspace", target == null ? JSONObject.NULL : JsonUtil.copy(target));
    }

    public synchronized void cacheArticles(JSONArray rows, long fetchedAt) throws Exception {
        if (rows == null) throw new IllegalArgumentException("图文记录无效");
        change(candidate -> {
            JSONObject entities = candidate.getJSONObject("entities");
            for (int index = 0; index < rows.length(); index++) {
                JSONObject row = JsonUtil.copy(rows.getJSONObject(index));
                String id = row.optString("source_id", row.optString("id"));
                if (id.isEmpty()) throw new IllegalArgumentException("图文记录缺少身份");
                String key = "article:" + id;
                row.put("entity_id", key).put("source", "article").put("source_id", id).put("entity_type", "article")
                        .put("cached_at", fetchedAt).put("read_only", true);
                entities.put(key, new JSONObject().put("server", JsonUtil.copy(row)).put("local", row).put("dirty", false));
            }
            candidate.put("articles_fetched_at", fetchedAt);
        });
    }

    public synchronized void status(String code, String message, long retryAt) throws Exception {
        change(candidate -> candidate.put("status", new JSONObject().put("code", code == null ? "" : code)
                .put("message", message == null ? "" : message).put("retry_at", retryAt)));
    }

    private static JSONObject editableEntry(JSONObject candidate, String key) throws Exception {
        JSONObject entry = candidate.getJSONObject("entities").optJSONObject(key);
        if (entry == null) throw new IllegalArgumentException("本机记录不存在");
        JSONObject row = entry.getJSONObject("local");
        if (isOneOf(row.optString("source"), "article", "work_reminder")) throw new IllegalStateException("此类离线副本只读");
        if (deleted(row)) throw new IllegalStateException("已删除记录不可直接修改；原数据保留");
        if (unresolvedConflict(candidate, key) != null) throw new IllegalStateException("请先处理这条记录的同步冲突");
        return entry;
    }

    private static void enqueue(JSONObject candidate, JSONObject row, String action) throws Exception {
        JSONArray operations = candidate.getJSONArray("operations");
        String key = row.getString("entity_id");
        JSONObject last = operations.length() == 0 ? null : operations.optJSONObject(operations.length() - 1);
        // Only work that provably never left the process may change. Frozen requests are immutable.
        if (last != null && key.equals(last.optString("entity_id")) && action.equals(last.optString("action"))
                && "queued".equals(last.optString("status")) && last.isNull("wire")) {
            JSONObject payload = JsonUtil.copy(row);
            if ("note_entry".equals(row.optString("source")) && "upsert".equals(action) && !payload.has("labels")
                    && last.getJSONObject("payload").optJSONArray("labels") != null)
                payload.put("labels", JsonUtil.copy(last.getJSONObject("payload").getJSONArray("labels")));
            last.put("payload", payload);
            refreshLabelsIntent(candidate, key);
            return;
        }
        if (operations.length() >= MAX_OPERATIONS) throw new IllegalStateException("待同步操作过多，请先同步或处理冲突；本次更改未保存");
        operations.put(new JSONObject().put("op_id", UUID.randomUUID().toString()).put("entity_id", key)
                .put("action", action).put("payload", JsonUtil.copy(row)).put("status", "queued")
                .put("wire", JSONObject.NULL).put("created_at", Instant.now().toString()));
        refreshLabelsIntent(candidate, key);
    }

    private static void refreshLabelsIntent(JSONObject candidate, String key) throws Exception {
        JSONObject entry = candidate.getJSONObject("entities").optJSONObject(key);
        if (entry == null || !"note_entry".equals(entry.getJSONObject("local").optString("source"))) return;
        boolean explicit = false;
        JSONArray operations = candidate.getJSONArray("operations");
        for (int i = 0; i < operations.length(); i++) {
            JSONObject operation = operations.getJSONObject(i);
            if (!key.equals(operation.optString("entity_id")) || !"upsert".equals(operation.optString("action"))
                    || operation.getJSONObject("payload").optJSONArray("labels") == null) continue;
            JSONObject wire = operation.optJSONObject("wire");
            if (wire == null || wire.optJSONObject("headers") != null
                    && "3".equals(wire.getJSONObject("headers").optString("X-Note-Labels-Version"))) explicit = true;
        }
        entry.put("labels_pending_explicit", explicit).put("labels_unknown", !explicit);
    }

    private static boolean sameRemote(JSONObject left, JSONObject right) {
        if (left.optLong("version", -1) != right.optLong("version", -2)) return false;
        String leftHash = left.optString("content_hash"), rightHash = right.optString("content_hash");
        if (!leftHash.isEmpty() && !rightHash.isEmpty()) return leftHash.equals(rightHash);
        // A receipt may omit timestamps or source-only fields. Version is a CAS
        // version, but effective memo-parent tombstones also need comparison.
        if (deleted(left) != deleted(right)) return false;
        if (!left.isNull("deleted_at") && !right.isNull("deleted_at")
                && !left.optString("deleted_at").equals(right.optString("deleted_at"))) return false;
        for (String field : new String[]{"text", "title", "body", "group_id", "position", "category", "date"}) {
            if (left.has(field) && right.has(field) && !JsonUtil.equal(left.opt(field), right.opt(field))) return false;
        }
        if (left.has("completed") && right.has("completed")
                && completed(left) != completed(right)) return false;
        return true;
    }

    private static boolean completed(JSONObject row) {
        Object value = row.opt("completed");
        return Boolean.TRUE.equals(value) || value instanceof Number && ((Number) value).intValue() == 1;
    }

    private static JSONObject findOperation(JSONObject candidate, String id) throws Exception {
        JSONArray operations = candidate.getJSONArray("operations");
        for (int index = 0; index < operations.length(); index++) {
            JSONObject operation = operations.getJSONObject(index);
            if (id.equals(operation.getString("op_id"))) return operation;
        }
        return null;
    }

    private static JSONObject firstFor(JSONObject candidate, String key) throws Exception {
        JSONArray operations = candidate.getJSONArray("operations");
        for (int index = 0; index < operations.length(); index++)
            if (key.equals(operations.getJSONObject(index).getString("entity_id"))) return operations.getJSONObject(index);
        return null;
    }

    private static boolean hasPending(JSONObject candidate, String key) throws Exception { return firstFor(candidate, key) != null; }

    private static boolean hasFrozen(JSONObject candidate, String key) throws Exception {
        JSONArray operations = candidate.getJSONArray("operations");
        for (int index = 0; index < operations.length(); index++) {
            JSONObject operation = operations.getJSONObject(index);
            if (key.equals(operation.getString("entity_id")) && operation.optJSONObject("wire") != null) return true;
        }
        return false;
    }

    private static boolean hasAction(JSONObject candidate, String key, String action) throws Exception {
        JSONArray operations = candidate.getJSONArray("operations");
        for (int index = 0; index < operations.length(); index++) {
            JSONObject operation = operations.getJSONObject(index);
            if (key.equals(operation.getString("entity_id")) && action.equals(operation.getString("action"))) return true;
        }
        return false;
    }

    private static JSONArray operationsFor(JSONObject candidate, String key) throws Exception {
        JSONArray result = new JSONArray(), operations = candidate.getJSONArray("operations");
        for (int index = 0; index < operations.length(); index++)
            if (key.equals(operations.getJSONObject(index).getString("entity_id"))) result.put(JsonUtil.copy(operations.getJSONObject(index)));
        return result;
    }

    private static void removeOperations(JSONObject candidate, String key) throws Exception {
        JSONArray operations = candidate.getJSONArray("operations");
        for (int index = operations.length() - 1; index >= 0; index--)
            if (key.equals(operations.getJSONObject(index).getString("entity_id"))) operations.remove(index);
        refreshLabelsIntent(candidate, key);
    }

    private static JSONObject unresolvedConflict(JSONObject candidate, String key) throws Exception {
        JSONArray conflicts = candidate.getJSONArray("conflicts");
        for (int index = 0; index < conflicts.length(); index++) {
            JSONObject conflict = conflicts.getJSONObject(index);
            if (key.equals(conflict.optString("entity_id")) && !conflict.optBoolean("resolved")) return conflict;
        }
        return null;
    }

    private static JSONObject conflictByOperation(JSONObject candidate, String opId) throws Exception {
        JSONArray conflicts = candidate.getJSONArray("conflicts");
        for (int index = 0; index < conflicts.length(); index++)
            if (opId.equals(conflicts.getJSONObject(index).optString("op_id"))) return conflicts.getJSONObject(index);
        return null;
    }

    private static void overlayEditable(JSONObject row, JSONObject content, String source) throws Exception {
        if (content == null) throw new IllegalArgumentException("内容不能为空");
        String[] fields;
        switch (source) {
            case "todo": case "unscheduled_todo": fields = new String[]{"text"}; break;
            case "note_entry": fields = new String[]{"text", "labels"}; break;
            case "legacy_daily_note": fields = new String[]{"text"}; break;
            case "memo_group": fields = new String[]{"title", "position"}; break;
            case "memo_note": fields = new String[]{"title", "position", "group_id", "body"}; break;
            default: throw new IllegalArgumentException("此类记录只读");
        }
        for (String field : fields) if (content.has(field)) row.put(field, content.get(field));
    }

    private static void validateRow(JSONObject row) throws Exception {
        String source = row.getString("source");
        if (isOneOf(source, "todo", "unscheduled_todo", "note_entry", "legacy_daily_note")) {
            String text = row.getString("text");
            plain(text);
            text = isOneOf(source, "todo", "unscheduled_todo") ? webTrim(text) : text.replace("\r\n", "\n").replace('\r', '\n');
            row.put("text", text);
            if (isOneOf(source, "todo", "unscheduled_todo") && (text.isEmpty() || text.length() > 500))
                throw new IllegalArgumentException("待办内容需为 1–500 字");
            if (text.getBytes(StandardCharsets.UTF_8).length > 65536)
                throw new IllegalArgumentException("内容超过 64 KiB，草稿保留，请拆分记录");
            if ("unscheduled_todo".equals(source)) {
                if (!row.isNull("date")) throw new IllegalArgumentException("未来事项不应携带日期");
            } else {
                String date = row.getString("date");
                try { java.time.LocalDate.parse(date); } catch (RuntimeException error) { throw new IllegalArgumentException("日期无效", error); }
            }
            if ("note_entry".equals(source) && !isOneOf(row.optString("category"), "life", "work"))
                throw new IllegalArgumentException("碎碎念分类无效");
            if ("note_entry".equals(source) && row.has("labels")) {
                if (row.optJSONArray("labels") == null) throw new IllegalArgumentException("需要明确的完整标签数组");
                row.put("labels", NoteLabelsProtocol.normalizeLabels(row.getJSONArray("labels")));
            }
        }
        if (isOneOf(source, "memo_group", "memo_note")) {
            String title = webTrim(row.getString("title"));
            plain(title);
            if (title.isEmpty() || title.codePointCount(0, title.length()) > 120
                    || title.indexOf('\n') >= 0 || title.indexOf('\r') >= 0 || title.indexOf('\t') >= 0)
                throw new IllegalArgumentException("备忘录标题需为 1–120 字的单行文本");
            row.put("title", title);
            long position = row.getLong("position");
            if (position < 0 || position > 1000000) throw new IllegalArgumentException("备忘录顺序无效");
            if ("memo_note".equals(source)) {
                String body = row.getString("body"); plain(body);
                body = body.replace("\r\n", "\n").replace('\r', '\n');
                row.put("body", body);
                if (body.getBytes(StandardCharsets.UTF_8).length > 65536) throw new IllegalArgumentException("备忘录正文超过 64 KiB，草稿保留");
                UUID.fromString(row.getString("group_id"));
            }
        }
    }

    private static void plain(String value) {
        for (int index = 0; index < value.length(); index++) {
            char character = value.charAt(index);
            if (character < 0x20 && character != '\n' && character != '\r' && character != '\t' || character == 0x7f)
                throw new IllegalArgumentException("内容包含不支持的控制字符");
            if (Character.isHighSurrogate(character)) {
                if (index + 1 >= value.length() || !Character.isLowSurrogate(value.charAt(++index))) throw new IllegalArgumentException("文本编码不完整");
            } else if (Character.isLowSurrogate(character)) throw new IllegalArgumentException("文本编码不完整");
        }
    }

    /** Match ECMAScript String.trim used by the shared server input validators. */
    static String webTrim(String value) {
        int start = 0, end = value.length();
        while (start < end && webSpace(value.charAt(start))) start++;
        while (end > start && webSpace(value.charAt(end - 1))) end--;
        return value.substring(start, end);
    }

    private static boolean webSpace(char value) {
        return value >= '\t' && value <= '\r' || value == ' ' || value == '\u00a0' || value == '\u1680'
                || value >= '\u2000' && value <= '\u200a' || value == '\u2028' || value == '\u2029'
                || value == '\u202f' || value == '\u205f' || value == '\u3000' || value == '\ufeff';
    }

    private static boolean deleted(JSONObject row) { return row.has("deleted_at") && !row.isNull("deleted_at") || row.optBoolean("deleted"); }

    private static boolean isArchivedTransitionTarget(JSONObject entry, String sourceKey) throws Exception {
        return entry.isNull("server") && entry.optBoolean("local_only_retained")
                && sourceKey.equals(entry.optString("transition_archive_source")) && deleted(entry.getJSONObject("local"));
    }

    private static String keyFor(String source, String category, String id) {
        switch (source) {
            case "todo": return "todo:" + id;
            case "unscheduled_todo": return "unscheduled_todo:" + id;
            case "note_entry": return "note-entry:" + id;
            case "legacy_daily_note": return "legacy-" + category + ":" + id;
            case "memo_group": return "memo-group:" + id;
            case "memo_note": return "memo-note:" + id;
            default: throw new IllegalArgumentException("不支持的本机实体类型");
        }
    }

    private static String typeFor(String source, String category) {
        if ("note_entry".equals(source) || "legacy_daily_note".equals(source)) return category + "_note";
        return source;
    }

    private static boolean isOneOf(String value, String... allowed) {
        for (String option : allowed) if (option.equals(value)) return true;
        return false;
    }
}
