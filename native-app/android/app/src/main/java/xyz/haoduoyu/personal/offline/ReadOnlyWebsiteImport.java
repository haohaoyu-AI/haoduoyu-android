package xyz.haoduoyu.personal.offline;

import org.json.JSONArray;
import org.json.JSONObject;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;

/** Explicit GET-only website connection. This class cannot call or consent to sync. */
public final class ReadOnlyWebsiteImport {
    private static final int MAX_REQUESTS = 32, MAX_STAGE_BYTES = 8 * 1024 * 1024;
    private final LocalRepository repository;
    private final ApiClient api;
    private final Cancellation cancellation;
    private final Runnable changed;
    private final String selectedDate;
    private int requests;
    private long started;
    private String format;
    private static final class More extends Exception { }
    private static final class Problem extends IOException {
        final String code;
        Problem(String code, String message) { super(message); this.code = code; }
    }
    /** Cancellation and the final atomic commit have one linearization point. */
    public static final class Cancellation {
        private boolean cancelled;
        public synchronized void cancel() { cancelled = true; }
        public synchronized boolean isCancelled() { return cancelled; }
        private synchronized void commit(Commit action) throws Exception { check(); action.run(); }
        private void check() throws InterruptedIOException {
            if (isCancelled() || Thread.currentThread().isInterrupted()) throw new InterruptedIOException("读取已取消");
        }
    }
    private interface Commit { void run() throws Exception; }
    public static final class Result {
        public final String code;
        public final boolean more;
        Result(String code, boolean more) { this.code = code; this.more = more; }
    }

    public ReadOnlyWebsiteImport(LocalRepository repository, ApiClient api, Cancellation cancellation, Runnable changed) {
        this(repository, api, cancellation, changed, null);
    }

    ReadOnlyWebsiteImport(LocalRepository repository, ApiClient api, Cancellation cancellation, Runnable changed, String selectedDate) {
        if (repository == null || api == null || cancellation == null) throw new IllegalArgumentException("Read owner required");
        this.repository = repository; this.api = api; this.cancellation = cancellation;
        this.changed = changed == null ? () -> { } : changed;
        this.selectedDate = selectedDate;
    }

    /** One bounded pass; verified private staging can resume after interruption/restart. */
    public Result run() throws Exception {
        started = System.currentTimeMillis(); requests = 0; format = null;
        long retry = repository.websiteReadState().optLong("retry_at", 0);
        if (retry > started) return new Result("retry_wait", false);
        JSONObject binding = LocalRepository.identityBinding(repository.snapshot());
        SnapshotDownload download = new SnapshotDownload();
        try {
            status("reading", "正在核实 haoduoyu.xyz 身份与完整清单…", 0);
            JSONObject identity = get("/auth/me");
            require(ApiClient.isPublicBusiness(identity), "identity_not_supported",
                    "网站未返回已支持的公开工作台身份，未合入数据；本机内容保留");
            String probedScope = download.readScope(this::get);
            JSONObject legacyIndex = probedScope == null ? readIndex() : null;
            String scope = probedScope == null ? legacyIndex.getString("scope_id") : probedScope;
            String pinned = binding.getString("scope_id");
            require(pinned.isEmpty() || pinned.equals(scope), "scope_changed", "网站范围与本机绑定不同，未改绑或合入数据");
            JSONObject target = binding.optJSONObject("workspace");
            require(target == null || target.length() == 0 || "public".equals(target.optString("mode"))
                    && ApiClient.ORIGIN.equals(target.optString("origin")) && scope.equals(target.optString("scope_id")),
                    "identity_not_supported", "现有工作台与网站读取身份不同，原授权和记录保留");
            if (probedScope != null) {
                WorkbenchWindow window = WorkbenchWindow.negotiate(this::get, scope,
                        WorkbenchWindow.historical(selectedDate) ? selectedDate : null);
                if (window != null) return applyWindow(binding, scope, window);
            }
            JSONObject index = legacyIndex == null ? readIndex() : legacyIndex;
            require(scope.equals(index.getString("scope_id")), "scope_changed", "读取期间网站范围改变，未合入数据");
            Map<String, JSONObject> descriptors = descriptors(index), staged = new LinkedHashMap<>();
            JSONObject old = repository.websiteReadState().optJSONObject("stage");
            if (old != null && scope.equals(old.optString("scope_id")) && format.equals(old.optString("snapshot_format"))) {
                JSONObject rows = old.optJSONObject("rows");
                if (rows != null) for (String key : JsonUtil.keys(rows)) {
                    JSONObject row = rows.optJSONObject(key), descriptor = descriptors.get(key);
                    if (row != null && descriptor != null && row.optString("content_hash").equals(descriptor.optString("content_hash"))) {
                        SyncEngine.verifyRow(row, descriptor); staged.put(key, JsonUtil.copy(row));
                    }
                }
            }
            JSONObject local = repository.snapshot().getJSONObject("entities");
            for (String key : JsonUtil.keys(local)) {
                JSONObject row = local.getJSONObject(key).optJSONObject("server"), descriptor = descriptors.get(key);
                if (row != null && descriptor != null && row.optString("content_hash").equals(descriptor.optString("content_hash"))) {
                    SyncEngine.verifyRow(row, descriptor); staged.put(key, JsonUtil.copy(row));
                }
            }
            Set<String> days = new LinkedHashSet<>();
            String today = LocalDate.now(ZoneId.of("Asia/Shanghai")).toString();
            for (Map.Entry<String, JSONObject> entry : descriptors.entrySet()) if (!staged.containsKey(entry.getKey())) {
                JSONObject descriptor = entry.getValue();
                days.add(descriptor.isNull("date") ? today : descriptor.getString("date"));
            }
            persistStage(index, staged, descriptors.size());
            int downloaded = 0;
            for (String day : download.ordered(days, today)) {
                if (download.compact() && downloaded >= SnapshotDownload.DATES_PER_BATCH) {
                    status("paused", "近期下载进度已保留，可再次读取继续核验历史记录", 0);
                    return new Result("paused", false);
                }
                String path = "/workbench-snapshot?date=" + day + (SyncEngine.FORMAT_V2.equals(format) ? "&version=2" : "");
                JSONObject snapshot = download.readDay(this::get, path, index);
                complete(snapshot); SyncEngine.verifyEnvelope(snapshot, false);
                require(day.equals(snapshot.optString("date")), "invalid_response", "网站返回日期与请求不同，未合入部分内容");
                same(index, snapshot);
                for (JSONObject row : SyncEngine.verifyDay(snapshot)) {
                    String key = row.getString("entity_id");
                    SyncEngine.verifyRow(row, descriptors.get(key));
                    staged.put(key, JsonUtil.copy(row));
                }
                cancellation.check();
                persistStage(index, staged, descriptors.size());
                downloaded++;
            }
            require(staged.size() == descriptors.size(), "invalid_response", "网站快照缺少正文，未合入部分内容");
            JSONArray rows = new JSONArray();
            JSONObject counts = new JSONObject(), dateCounts = new JSONObject(); int active = 0;
            for (Map.Entry<String, JSONObject> entry : descriptors.entrySet()) {
                JSONObject row = staged.get(entry.getKey());
                require(row != null, "invalid_response", "网站快照正文不完整");
                SyncEngine.verifyRow(row, entry.getValue()); rows.put(row);
                String type = row.getString("entity_type"); counts.put(type, counts.optInt(type, 0) + 1);
                if (row.isNull("deleted_at")) {
                    active++;
                    if (!row.isNull("date")) { String day = row.getString("date"); dateCounts.put(day, dateCounts.optInt(day, 0) + 1); }
                }
            }
            same(index, readIndex());
            JSONObject finalIdentity = get("/auth/me");
            require(ApiClient.isPublicBusiness(finalIdentity), "identity_changed", "读取期间网站身份改变，未合入数据");
            JSONObject success = new JSONObject().put("origin", ApiClient.ORIGIN).put("scope_id", scope)
                    .put("account_id", LocalRepository.publicAccountId(ApiClient.ORIGIN, scope))
                    .put("identity", ApiClient.PUBLIC_BUSINESS_ID).put("snapshot_format", format)
                    .put("manifest_hash", index.getString("manifest_hash")).put("read_at", Instant.now().toString())
                    .put("record_count", rows.length()).put("active_count", active).put("counts", counts).put("date_counts", dateCounts)
                    .put("date_count", index.getJSONArray("dates").length());
            JSONObject receipt = new JSONObject().put("schema", 1).put("code", "success").put("message", "已从网页版读取并核验 " + rows.length()
                    + " 条记录（当前有效 " + active + " 条）；本机修改和草稿保留")
                    .put("retry_at", 0).put("last_success", success);
            cancellation.commit(() -> repository.applyWebsiteRead(binding, rows, index, receipt));
            changed.run(); return new Result("success", false);
        } catch (More more) {
            status("reading_more", "已保留核验进度，正在继续读取网页版…", 0);
            return new Result("reading_more", true);
        } catch (InterruptedIOException cancelled) {
            status("cancelled", "读取已取消，已核验进度与本机内容保留；可重新读取", 0);
            return new Result("cancelled", false);
        } catch (Problem problem) {
            status(problem.code, problem.getMessage(), 0); return new Result(problem.code, false);
        } catch (ApiClient.ApiException failure) {
            long delay = Math.min(86400000L, Math.max(0, failure.retryAfterMillis));
            String code = failure.status == 426 ? "upgrade_required" : failure.status == 401 || failure.status == 403 ? "access_denied"
                    : failure.status == 409 && "SNAPSHOT_CHANGED".equals(failure.code) ? "snapshot_changed" : "http_error";
            status(code, "网页版读取未完成（HTTP " + failure.status + "，" + failure.code + "）；本机内容保留，未上传数据",
                    delay > 0 ? System.currentTimeMillis() + delay : 0);
            return new Result(code, false);
        } catch (ApiClient.TransportException network) {
            if (cancellation.isCancelled()) {
                status("cancelled", "读取已取消，本机内容和核验进度保留", 0); return new Result("cancelled", false);
            }
            status("offline", "暂时无法连接网页版，本机内容和核验进度保留；联网后可重试", 0);
            return new Result("offline", false);
        } catch (org.json.JSONException malformed) {
            status("invalid_response", "网站响应格式与完整快照协议不符，未合入部分数据", 0);
            return new Result("invalid_response", false);
        } catch (Exception failure) {
            // Includes verifier failures and storage failures. Preserve their cause for diagnostics.
            status("needs_attention", "读取未完成：" + safe(failure) + "；本机内容保留", 0);
            return new Result("needs_attention", false);
        }
    }

    private Result applyWindow(JSONObject binding, String scope, WorkbenchWindow window) throws Exception {
        JSONObject counts = new JSONObject(), dateCounts = new JSONObject();
        int active = 0;
        for (int i = 0; i < window.rows.length(); i++) {
            JSONObject row = window.rows.getJSONObject(i);
            String type = row.getString("entity_type");
            counts.put(type, counts.optInt(type) + 1);
            if (!row.isNull("deleted_at")) continue;
            active++;
            if (!row.isNull("date")) {
                String day = row.getString("date");
                dateCounts.put(day, dateCounts.optInt(day) + 1);
            }
        }
        JSONObject proof = new JSONObject().put("origin", ApiClient.ORIGIN).put("scope_id", scope)
                .put("account_id", LocalRepository.publicAccountId(ApiClient.ORIGIN, scope))
                .put("identity", ApiClient.PUBLIC_BUSINESS_ID).put("snapshot_format", SyncEngine.FORMAT_V2)
                .put("manifest_hash", window.index.getString("manifest_hash")).put("read_at", Instant.now().toString())
                .put("record_count", window.rows.length()).put("active_count", active)
                .put("counts", counts).put("date_counts", dateCounts)
                .put("date_count", window.index.getJSONArray("dates").length());
        JSONObject receipt = new JSONObject().put("schema", 1).put("code", "success")
                .put("message", "已核验 " + window.from + " 至 " + window.to + " 的资料及全局记录，本机修改和草稿保留")
                .put("retry_at", 0).put("last_success", proof);
        cancellation.commit(() -> repository.applyWebsiteReadWindow(binding, window.rows, window.index, receipt, window.from, window.to));
        changed.run();
        return new Result("success", false);
    }

    private JSONObject get(String path) throws Exception {
        cancellation.check();
        if (requests >= MAX_REQUESTS || System.currentTimeMillis() - started > 60000) throw new More();
        requests++;
        // No request body, operation/receipt lookup, write method or consent call exists here.
        ApiClient.Response response = api.request("GET", ApiClient.PREFIX + path, null);
        require(response.status == 200, "invalid_response", "网站未返回完整 HTTP 200 响应，未合入数据");
        JSONObject value = response.body.optJSONObject("data");
        require(value != null, "invalid_response", "网站未返回完整对象响应，未合入数据");
        cancellation.check(); return value;
    }
    private JSONObject readIndex() throws Exception {
        JSONObject index;
        if (format == null) {
            try {
                index = get("/workbench-snapshot/index?version=2");
                require(SyncEngine.FORMAT_V2.equals(index.optString("snapshot_format")), "invalid_response", "网站 v2 快照格式不匹配");
            } catch (ApiClient.ApiException unavailable) {
                if (unavailable.status != 404 && !(unavailable.status == 400 && "VALIDATION_ERROR".equals(unavailable.code))) throw unavailable;
                index = get("/workbench-snapshot/index");
                require(SyncEngine.FORMAT.equals(index.optString("snapshot_format")), "invalid_response", "网站兼容快照格式不匹配");
            }
            format = index.getString("snapshot_format");
        } else index = get("/workbench-snapshot/index" + (SyncEngine.FORMAT_V2.equals(format) ? "?version=2" : ""));
        complete(index); SyncEngine.verifyEnvelope(index, true);
        require(format.equals(index.optString("snapshot_format")), "invalid_response", "网站快照版本在读取期间改变");
        return index;
    }
    private static void complete(JSONObject envelope) throws Exception {
        require(Boolean.TRUE.equals(envelope.opt("complete")), "invalid_response", "网站未提供完整快照标志");
        for (String key : new String[]{"has_more", "hasMore"})
            require(!envelope.has(key) || Boolean.FALSE.equals(envelope.opt(key)), "incomplete_page", "网站返回分页未完成，未合入部分数据");
        for (String key : new String[]{"next_cursor", "nextCursor", "cursor", "next_page", "nextPage"})
            require(!envelope.has(key) || envelope.isNull(key) || "".equals(envelope.opt(key)), "incomplete_page", "网站返回未核验分页游标，未合入部分数据");
    }
    private static Map<String, JSONObject> descriptors(JSONObject index) throws Exception {
        Map<String, JSONObject> result = new LinkedHashMap<>(); JSONArray values = index.getJSONArray("entities");
        for (int i = 0; i < values.length(); i++) { JSONObject value = values.getJSONObject(i); result.put(value.getString("entity_id"), value); }
        return result;
    }
    private static void same(JSONObject first, JSONObject second) throws Exception {
        require(first.getString("scope_id").equals(second.getString("scope_id")), "scope_changed", "读取期间网站范围改变，未合入数据");
        require(first.getString("snapshot_format").equals(second.getString("snapshot_format"))
                && first.getString("manifest_hash").equals(second.getString("manifest_hash"))
                && first.getString("global_content_hash").equals(second.getString("global_content_hash")),
                "snapshot_changed", "网站内容在读取期间改变，核验进度已保留；可重新读取");
    }
    private void persistStage(JSONObject index, Map<String, JSONObject> rows, int total) throws Exception {
        JSONObject staged = new JSONObject(); for (Map.Entry<String, JSONObject> entry : rows.entrySet()) staged.put(entry.getKey(), entry.getValue());
        JSONObject stage = new JSONObject().put("scope_id", index.getString("scope_id")).put("snapshot_format", format)
                .put("manifest_hash", index.getString("manifest_hash")).put("rows", staged);
        require(stage.toString().getBytes(StandardCharsets.UTF_8).length <= MAX_STAGE_BYTES, "budget_exceeded", "读取暂存超出本机安全预算");
        repository.mutateWebsiteReadState(state -> state.put("stage", stage).put("verified_rows", rows.size()).put("total_rows", total)
                .put("message", "正在读取网页版：已核验 " + rows.size() + " / " + total + " 条，完成后统一合入"));
        changed.run();
    }
    private void status(String code, String message, long retry) throws Exception {
        repository.mutateWebsiteReadState(state -> state.put("code", code).put("message", message).put("retry_at", retry)); changed.run();
    }
    private static String safe(Exception failure) {
        String text = failure.getMessage();
        return text == null || text.trim().isEmpty() ? "完整性或本机保存校验未通过" : text.length() > 180 ? text.substring(0, 180) : text;
    }
    private static void require(boolean condition, String code, String message) throws Problem { if (!condition) throw new Problem(code, message); }
}
