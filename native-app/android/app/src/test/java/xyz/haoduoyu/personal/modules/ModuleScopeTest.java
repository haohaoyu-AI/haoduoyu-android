package xyz.haoduoyu.personal.modules;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;
import xyz.haoduoyu.personal.offline.ApiClient;
import xyz.haoduoyu.personal.offline.JsonUtil;
import static org.junit.Assert.*;

public final class ModuleScopeTest {
    private static final String ME = "/api/v1/auth/me";
    private static final String SCOPE = "/api/v1/workbench-snapshot/scope";
    private static final String LEGACY = "/api/v1/workbench-snapshot/index";
    private static final String ACTOR = "public-business";
    private static final String FIRST = String.join("", Collections.nCopies(64, "a"));
    private static final String SECOND = String.join("", Collections.nCopies(64, "b"));

    private static JSONObject scope(String value) throws Exception {
        return new JSONObject().put("scope_id", value).put("scope_only", true)
                .put("complete", true).put("projection", "current");
    }

    private static ApiClient.Response data(JSONObject value) throws Exception {
        return new ApiClient.Response(200, new JSONObject().put("data", value));
    }

    private static ApiClient client(List<String> calls, ApiClient.Transport transport) {
        return new ApiClient((method, path, body) -> {
            assertEquals("GET", method);
            assertNull(body);
            calls.add(path);
            return transport.send(method, path, body);
        });
    }

    private static String namespace(String identity) throws Exception {
        return JsonUtil.sha256(new JSONObject().put("origin", ApiClient.ORIGIN).put("identity", identity));
    }

    @Test public void publicModulesUseScopeOnlyAndKeepDistinctCacheNamespaces() throws Exception {
        List<String> calls = new ArrayList<>();
        for (String id : Arrays.asList(FIRST, SECOND)) {
            ApiClient api = client(calls, (method, path, body) -> {
                if (ME.equals(path)) return data(new JSONObject().put("id", ACTOR).put("publicBusiness", true));
                if (SCOPE.equals(path)) return data(scope(id));
                throw new AssertionError(path);
            });
            assertEquals(namespace("public:" + ACTOR + ":" + id), ModuleRuntime.openProduction(api, true).scope);
        }
        assertEquals(Arrays.asList(ME, SCOPE, ME, SCOPE), calls);
    }

    @Test public void scopeDenialAndMalformedScopeNeverFallBack() throws Exception {
        for (ApiClient.Response response : Arrays.asList(new ApiClient.Response(403, null),
                data(scope(FIRST).put("complete", false)), data(scope(FIRST).put("entities", new JSONArray())),
                data(scope("invalid")))) {
            List<String> calls = new ArrayList<>();
            ApiClient api = client(calls, (method, path, body) -> {
                if (ME.equals(path)) return data(new JSONObject().put("id", ACTOR).put("publicBusiness", true));
                if (SCOPE.equals(path)) return response;
                throw new AssertionError(path);
            });
            ApiClient.ApiException failure = assertThrows(ApiClient.ApiException.class,
                    () -> ModuleRuntime.openProduction(api, true));
            assertEquals(response.status == 403 ? 403 : 502, failure.status);
            assertEquals(Arrays.asList(ME, SCOPE), calls);
        }
    }

    @Test public void missingScopeEndpointCanUseValidatedLegacyIndex() throws Exception {
        List<String> calls = new ArrayList<>();
        String format = "haoduoyu-workbench-snapshot-v1";
        JSONObject descriptors = new JSONObject().put("scope_id", FIRST).put("entities", new JSONArray());
        String global = JsonUtil.sha256(descriptors);
        String manifest = JsonUtil.sha256(descriptors.put("snapshot_format", format));
        ApiClient api = client(calls, (method, path, body) -> {
            if (ME.equals(path)) return data(new JSONObject().put("id", ACTOR).put("publicBusiness", true));
            if (SCOPE.equals(path)) return new ApiClient.Response(404, null);
            if (LEGACY.equals(path)) return data(descriptors.put("timezone", "Asia/Shanghai").put("complete", true)
                    .put("projection", "current").put("manifest_hash", manifest).put("index_hash", manifest)
                    .put("global_content_hash", global).put("dates", new JSONArray()));
            throw new AssertionError(path);
        });
        assertEquals(namespace("public:" + ACTOR + ":" + FIRST), ModuleRuntime.openProduction(api, true).scope);
        assertEquals(Arrays.asList(ME, SCOPE, LEGACY), calls);
    }

    @Test public void ownerAndPublicRemindersRetainTheirOwnIdentityPaths() throws Exception {
        List<String> calls = new ArrayList<>();
        ApiClient owner = client(calls, (method, path, body) -> {
            assertEquals(ME, path);
            return data(new JSONObject().put("id", "synthetic-owner"));
        });
        assertEquals(namespace("owner:synthetic-owner:owner:synthetic-owner"), ModuleRuntime.openProduction(owner, true).scope);
        ApiClient anonymous = client(calls, (method, path, body) -> {
            assertEquals(ME, path);
            return new ApiClient.Response(401, null);
        });
        assertEquals(namespace("public-readable-work-reminders"), ModuleRuntime.openProduction(anonymous, false).scope);
        ApiClient.ApiException denied = assertThrows(ApiClient.ApiException.class,
                () -> ModuleRuntime.openProduction(anonymous, true));
        assertEquals(401, denied.status);
        assertEquals(Arrays.asList(ME, ME, ME), calls);
    }
}
