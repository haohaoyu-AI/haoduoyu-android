package xyz.haoduoyu.personal.offline;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.IOException;
import java.io.InterruptedIOException;

/** Small, same-origin API boundary. Cookies and CSRF stay in the Android transport. */
public final class ApiClient {
    public static final String ORIGIN = "https://haoduoyu.xyz";
    public static final String PREFIX = "/api/v1";
    public static final String PUBLIC_BUSINESS_ID = "public-business";

    public interface Transport {
        Response send(String method, String path, JSONObject body) throws Exception;
        default Response send(String method, String path, JSONObject body, JSONObject protocolHeaders) throws Exception {
            if (protocolHeaders != null && protocolHeaders.length() != 0)
                throw new IOException("Transport does not support the requested protocol headers");
            return send(method, path, body);
        }
    }

    public static final class Response {
        public final int status;
        public final JSONObject body;
        public final long retryAfterMillis;
        public Response(int status, JSONObject body) { this(status, body, 0); }
        public Response(int status, JSONObject body, long retryAfterMillis) {
            this.status = status;
            this.body = body;
            this.retryAfterMillis = Math.max(0, retryAfterMillis);
        }
    }

    public static final class ApiException extends IOException {
        public final int status;
        public final String code;
        public final long retryAfterMillis;
        public ApiException(int status, String code, String message) {
            this(status, code, message, 0);
        }
        public ApiException(int status, String code, String message, long retryAfterMillis) {
            super(message);
            this.status = status;
            this.code = code;
            this.retryAfterMillis = Math.max(0, retryAfterMillis);
        }
    }

    public static final class TransportException extends IOException {
        TransportException(IOException cause) { super("Network transport failed", cause); }
    }

    private final Transport transport;
    public ApiClient(Transport transport) {
        if (transport == null) throw new IllegalArgumentException("transport required");
        this.transport = transport;
    }

    public Response request(String method, String path, JSONObject body) throws Exception {
        return request(method, path, body, null);
    }

    public Response request(String method, String path, JSONObject body, JSONObject protocolHeaders) throws Exception {
        if (path == null || path.length() > 8192 || !path.startsWith(PREFIX + "/") || path.contains("#")
                || path.contains("/../") || path.contains("/./")
                || path.contains("\\") || path.indexOf('\r') >= 0 || path.indexOf('\n') >= 0
                || !("GET".equals(method) || "POST".equals(method)
                || "PUT".equals(method) || "PATCH".equals(method) || "DELETE".equals(method))) {
            throw new IllegalArgumentException("Invalid same-origin API request");
        }
        Response response;
        JSONObject headers = checkedProtocolHeaders(protocolHeaders);
        try { response = transport.send(method, path, body, headers); }
        catch (InterruptedIOException interrupted) { throw interrupted; }
        catch (IOException network) { throw new TransportException(network); }
        if (response == null) throw new IOException("Empty transport response");
        if (response.status < 200 || response.status >= 300) {
            JSONObject error = response.body == null ? null : response.body.optJSONObject("error");
            throw new ApiException(response.status,
                    error == null ? "HTTP_" + response.status : error.optString("code", "HTTP_" + response.status),
                    error == null ? "服务器请求失败（HTTP " + response.status + "）"
                            : error.optString("message", "服务器请求失败"), response.retryAfterMillis);
        }
        if (response.body == null || !response.body.has("data")) {
            throw new ApiException(502, "INVALID_RESPONSE", "接口响应不完整，本地内容已保留");
        }
        return response;
    }

    public JSONObject object(String method, String path, JSONObject body) throws Exception {
        return object(method, path, body, null);
    }

    public JSONObject object(String method, String path, JSONObject body, JSONObject protocolHeaders) throws Exception {
        JSONObject object = request(method, path, body, protocolHeaders).body.optJSONObject("data");
        if (object == null) throw new ApiException(502, "INVALID_RESPONSE", "接口对象格式不正确");
        return object;
    }

    public JSONArray array(String path) throws Exception {
        return array(path, null);
    }

    public JSONArray array(String path, JSONObject protocolHeaders) throws Exception {
        JSONArray array = request("GET", path, null, protocolHeaders).body.optJSONArray("data");
        if (array == null) throw new ApiException(502, "INVALID_RESPONSE", "接口列表格式不正确");
        return array;
    }

    /** Only explicit protocol selectors may be persisted in an operation; cookies/CSRF stay in transport memory. */
    public static JSONObject checkedProtocolHeaders(JSONObject supplied) {
        JSONObject result = new JSONObject();
        if (supplied == null) return result;
        if (supplied.length() > 2) throw new IllegalArgumentException("Unsupported protocol headers");
        try {
            for (String name : JsonUtil.keys(supplied)) {
                Object value = supplied.opt(name);
                if (!(value instanceof String) || !("X-Note-Labels-Version".equals(name) && "3".equals(value)
                        || "X-Note-Labels-Archive".equals(name) && "1".equals(value)))
                    throw new IllegalArgumentException("Unsupported protocol headers");
                result.put(name, value);
            }
        } catch (org.json.JSONException invalid) { throw new IllegalArgumentException("Invalid protocol headers", invalid); }
        return result;
    }

    public JSONObject me() throws Exception { return object("GET", PREFIX + "/auth/me", null); }

    /** Public editing is an explicit server identity, never a fallback after an auth failure. */
    public static boolean isPublicBusiness(JSONObject me) {
        return me != null && PUBLIC_BUSINESS_ID.equals(me.optString("id", ""))
                && Boolean.TRUE.equals(me.opt("publicBusiness"));
    }
}
