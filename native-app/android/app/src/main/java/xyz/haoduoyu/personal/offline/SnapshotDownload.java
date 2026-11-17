package xyz.haoduoyu.personal.offline;

import org.json.JSONObject;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Set;

/** Capabilities are negotiated per pass and never reused across identities. */
final class SnapshotDownload {
    static final int DATES_PER_BATCH = 6;
    static final String SCOPE_PATH = "/workbench-snapshot/scope";
    private boolean compact;

    interface Read { JSONObject get(String path) throws Exception; }

    String readScope(Read read) throws Exception {
        String scope = WorkbenchScope.probe(read::get);
        compact = scope != null;
        return scope;
    }

    boolean compact() { return compact; }

    List<String> ordered(Set<String> days, String today) {
        List<String> result = new ArrayList<>(days);
        if (!compact) return result;
        result.sort(Comparator.reverseOrder());
        if (result.remove(today)) result.add(0, today);
        return result;
    }

    JSONObject readDay(Read read, String basePath, JSONObject index) throws Exception {
        if (!compact) return read.get(basePath);
        JSONObject value;
        try {
            value = read.get(basePath + "&manifest_hash=" + index.getString("manifest_hash"));
        } catch (ApiClient.ApiException unsupported) {
            if (unsupported.status != 400 || !"VALIDATION_ERROR".equals(unsupported.code)) throw unsupported;
            // The lightweight scope endpoint can exist on a server predating compact details.
            compact = false;
            return read.get(basePath);
        }
        if (!value.has("entities")) value.put("entities", index.getJSONArray("entities"));
        return value;
    }
}
