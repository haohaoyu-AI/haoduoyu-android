package xyz.haoduoyu.personal.modules;

import java.io.IOException;
import java.net.URI;
import java.net.Proxy;
import java.net.ProxySelector;
import java.net.SocketAddress;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.json.JSONArray;
import org.json.JSONObject;
import xyz.haoduoyu.personal.offline.ApiClient;

/** Real native readers over a synthetic localhost bridge. Not AndroidTransport or device QA. */
public final class Preview5AdminIntegration {
    private static final Set<String> AUDIT_FIELDS = Set.of("id", "actor", "action", "entity_id", "entity_label", "created_at");
    private static final Set<String> CSV_FIELDS = Set.of("byte_length", "row_count", "sha256", "column_count", "format");
    private static URI base;
    private static HttpClient http;
    private static int requests;

    public static void main(String[] args) throws Exception {
        check(args.length == 2, "Local bridge and synthetic manifest required");
        base = URI.create(args[0]);
        check("http".equals(base.getScheme()) && "127.0.0.1".equals(base.getHost()) && base.getPort() > 0
                && base.getUserInfo() == null && base.getQuery() == null, "Local bridge only");
        http = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NEVER).connectTimeout(Duration.ofSeconds(5))
                .proxy(new ProxySelector() {
                    public List<Proxy> select(URI uri) { return Collections.singletonList(Proxy.NO_PROXY); }
                    public void connectFailed(URI uri, SocketAddress address, IOException failure) { }
                }).build();
        JSONObject manifest = new JSONObject(Files.readString(Path.of(args[1]), StandardCharsets.UTF_8));
        JSONArray tests = manifest.getJSONArray("tests"), results = new JSONArray();
        for (int i = 0; i < tests.length(); i++) {
            JSONObject test = tests.getJSONObject(i);
            results.put("audit".equals(test.getString("kind")) ? audit(test) : csv(test));
        }
        check(requests == tests.length(), "Exactly one GET per reader invocation, without retries or discovery calls");
        System.out.println(new JSONObject().put("status", "passed").put("fixture", manifest.getString("fixture"))
                .put("requests", requests).put("checks", results).put("android_transport_verified", false)
                .put("android_sqlite_verified", false).put("device_verified", false));
    }

    private static JSONObject audit(JSONObject test) throws Exception {
        String identity = test.getString("identity");
        ApiClient client = new ApiClient((method, path, body) -> {
            check("GET".equals(method) && body == null && "/api/v1/audit".equals(path), "AuditReader must use only one audit GET");
            HttpResponse<byte[]> response = get(path, identity);
            return new ApiClient.Response(response.statusCode(), new JSONObject(new String(response.body(), StandardCharsets.UTF_8)));
        });
        ModuleApi api = new ModuleApi() {
            public JSONObject object(String path) { throw new AssertionError("Audit cannot use an object route"); }
            public JSONArray array(String path) throws Exception { return client.array(path); }
        };
        int before = requests;
        if (test.getInt("status") != 200) {
            try { AuditReader.read(api); throw new AssertionError("Denied audit was accepted"); }
            catch (ApiClient.ApiException denied) {
                check(denied.status == test.getInt("status") && denied.code.equals(test.getString("code")), "Exact audit denial required");
            }
            check(requests == before + 1, "Denied audit cannot retry or fall back");
            return new JSONObject().put("kind", "audit").put("identity", identity).put("status", test.getInt("status"));
        }
        ModuleData result = AuditReader.read(api);
        check(result.complete && result.payload.getBoolean("complete"), "Bounded audit window is complete");
        check("latest-up-to-200".equals(result.payload.getString("coverage")), "Must not claim full history coverage");
        check(result.note.equals(AuditReader.NOTICE), "Bounded coverage notice required");
        String cacheCandidate = result.payload.toString();
        check(!cacheCandidate.contains("SYNTHETIC-DETAIL-NOT-FOR-CACHE"), "Raw detail must never reach the cache candidate");
        JSONObject roundTrip = AuditReader.validate(new JSONObject(cacheCandidate));
        JSONArray rows = roundTrip.getJSONArray("rows"), expected = test.getJSONArray("rows");
        check(rows.similar(expected), "Projected rows, ordering, labels and nulls must match the fixture exactly");
        check(rows.length() <= 200 && roundTrip.similar(result.payload), "Serialized projection must be stable");
        for (int i = 0; i < rows.length(); i++) {
            JSONObject row = rows.getJSONObject(i);
            check(new HashSet<>(row.keySet()).equals(AUDIT_FIELDS), "Only the six approved summary fields may persist");
            check(!row.has("detail") && !row.has("detail_json"), "Detail must be absent");
        }
        check(requests == before + 1, "Audit validation and cache round trip must be local");
        return new JSONObject().put("kind", "audit").put("identity", identity).put("status", 200)
                .put("row_count", rows.length()).put("projected_field_count", 6).put("detail_removed", true)
                .put("coverage", roundTrip.getString("coverage")).put("cache_round_trip", "json-only-not-android-sqlite");
    }

    private static JSONObject csv(JSONObject test) throws Exception {
        check("csv".equals(test.getString("kind")), "Known reader kind required");
        String identity = test.getString("identity");
        HttpResponse<byte[]> response = get("/api/v1/export", identity);
        check(response.statusCode() == test.getInt("status"), "Exact CSV HTTP status required");
        if (response.statusCode() != 200) {
            JSONObject error = new JSONObject(new String(response.body(), StandardCharsets.UTF_8));
            check(!error.has("data") && test.getString("code").equals(error.getJSONObject("error").getString("code")), "CSV denial must not expose data");
            return new JSONObject().put("kind", "csv").put("identity", identity).put("status", response.statusCode());
        }
        check(response.headers().firstValue("content-type").orElse("").equals("text/csv; charset=utf-8"), "Original CSV content type required");
        check(response.headers().firstValue("content-disposition").orElse("").equals("attachment; filename=\"haoduoyu-articles.csv\""), "Original attachment metadata required");
        byte[] bytes = response.body(), before = bytes.clone();
        JSONObject inspected = PublicationCsv.inspect(bytes), expected = test.getJSONObject("metadata");
        check(Arrays.equals(bytes, before), "PublicationCsv must preserve original bytes");
        check(new HashSet<>(inspected.keySet()).equals(CSV_FIELDS), "Only metadata may be returned");
        check(inspected.similar(expected), "Native CSV metadata must match independently expected bytes and rows");
        check(inspected.getInt("column_count") == 11 && "haoduoyu-publications-csv-v1".equals(inspected.getString("format")), "Fixed publication format required");
        return new JSONObject().put("kind", "csv").put("identity", identity).put("status", 200)
                .put("byte_preservation", true).put("metadata", inspected);
    }

    private static HttpResponse<byte[]> get(String path, String identity) throws Exception {
        check("/api/v1/audit".equals(path) || "/api/v1/export".equals(path), "Reviewed routes only");
        check(Set.of("session", "public", "key", "expired").contains(identity), "Synthetic identity required");
        URI target = base.resolve(path);
        check(target.getHost().equals("127.0.0.1") && target.getPort() == base.getPort(), "No redirect or external target");
        HttpResponse<byte[]> result = http.send(HttpRequest.newBuilder(target).timeout(Duration.ofSeconds(15))
                .header("X-Synthetic-Identity", identity).header("Accept", path.endsWith("export") ? "text/csv" : "application/json")
                .GET().build(), HttpResponse.BodyHandlers.ofByteArray());
        requests++;
        return result;
    }

    private static void check(boolean condition, String message) { if (!condition) throw new AssertionError(message); }
}
