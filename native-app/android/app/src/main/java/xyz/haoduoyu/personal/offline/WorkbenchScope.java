package xyz.haoduoyu.personal.offline;

import org.json.JSONObject;

/** A scope check for operations that do not need to download record bodies. */
public final class WorkbenchScope {
    static final String PATH = "/workbench-snapshot/scope";
    private static final String LEGACY_PATH = "/workbench-snapshot/index";

    interface Read {
        JSONObject get(String path) throws Exception;
    }

    final String id;
    final String legacyIndexHash;

    private WorkbenchScope(String id, String legacyIndexHash) {
        this.id = id;
        this.legacyIndexHash = legacyIndexHash;
    }

    public static String readId(ApiClient api) throws Exception {
        return read(path -> api.object("GET", ApiClient.PREFIX + path, null), false).id;
    }

    static WorkbenchScope read(Read read) throws Exception {
        return read(read, true);
    }

    static String probe(Read read) throws Exception {
        try {
            return validate(read.get(PATH));
        } catch (ApiClient.ApiException unavailable) {
            if (unavailable.status != 404) throw unavailable;
            return null;
        }
    }

    private static WorkbenchScope read(Read read, boolean legacyVersion2) throws Exception {
        String scope = probe(read);
        if (scope != null) return new WorkbenchScope(scope, null);
        JSONObject index = read.get(LEGACY_PATH + (legacyVersion2 ? "?version=2" : ""));
        SyncEngine.verifyEnvelope(index, true);
        if (legacyVersion2 && !SyncEngine.FORMAT_V2.equals(index.optString("snapshot_format"))) {
            throw invalidScope();
        }
        return new WorkbenchScope(index.getString("scope_id"), index.getString("index_hash"));
    }

    private static String validate(JSONObject value) throws ApiClient.ApiException {
        String scope = value.optString("scope_id");
        if (!Boolean.TRUE.equals(value.opt("complete")) || !Boolean.TRUE.equals(value.opt("scope_only"))
                || !"current".equals(value.optString("projection")) || !scope.matches("[a-f0-9]{64}")
                || value.has("entities") || value.has("data")) {
            throw invalidScope();
        }
        return scope;
    }

    private static ApiClient.ApiException invalidScope() {
        return new ApiClient.ApiException(502, "INVALID_SCOPE", "尚未核实工作台数据范围");
    }

    boolean sameProof(WorkbenchScope after) {
        return id.equals(after.id) && java.util.Objects.equals(legacyIndexHash, after.legacyIndexHash);
    }
}
