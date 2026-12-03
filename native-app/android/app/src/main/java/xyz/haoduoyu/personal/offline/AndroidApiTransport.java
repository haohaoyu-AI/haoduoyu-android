package xyz.haoduoyu.personal.offline;

import android.webkit.CookieManager;
import org.json.JSONObject;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import javax.net.ssl.HttpsURLConnection;

/** Pins one first-party identity per pass and uses the explicit public-write contract. */
public final class AndroidApiTransport implements ApiClient.Transport {
    public static final String ORIGIN = "https://haoduoyu.xyz";
    private volatile String csrf = "";
    private final boolean pinSession;
    private final ConnectionFactory connections;
    private final CookieAccess cookies;
    private String pinnedCookie;
    private boolean sessionPinned;
    private boolean publicBusiness;
    private boolean readIdentityVerified;
    private static final int MAX_CSV_BYTES = 4 * 1024 * 1024;
    private int responseLimit = 2097152;

    public interface ConnectionFactory { HttpsURLConnection open(URL url) throws IOException; }
    public interface CookieAccess { String get(); void set(String value); void flush(); }

    public AndroidApiTransport() {
        this(url -> (HttpsURLConnection) url.openConnection(), new CookieAccess() {
            @Override public String get() { return CookieManager.getInstance().getCookie(ORIGIN); }
            @Override public void set(String value) { CookieManager.getInstance().setCookie(ORIGIN, value); }
            @Override public void flush() { CookieManager.getInstance().flush(); }
        });
    }
    public AndroidApiTransport(boolean ignoredPinSession) { this(); }
    /** Larger read-only module pages are bounded separately; the core retains its 2 MiB limit. */
    public AndroidApiTransport(int responseLimit) {
        this();
        if (responseLimit < 2097152 || responseLimit > 16777216)
            throw new IllegalArgumentException("Invalid response budget");
        this.responseLimit = responseLimit;
    }
    public AndroidApiTransport(ConnectionFactory connections, CookieAccess cookies) {
        this.pinSession = true; this.connections = connections; this.cookies = cookies;
    }

    @Override public ApiClient.Response send(String method, String path, JSONObject body) throws Exception {
        return send(method, path, body, null);
    }

    @Override public ApiClient.Response send(String method, String path, JSONObject body, JSONObject protocolHeaders) throws Exception {
        // A failed recheck must never leave an earlier read identity usable.
        boolean checkingIdentity = "GET".equals(method) && "/api/v1/auth/me".equals(path);
        if ("/api/v1/auth/me".equals(path)) readIdentityVerified = false;
        JSONObject selectedHeaders = ApiClient.checkedProtocolHeaders(protocolHeaders);
        if (Thread.currentThread().isInterrupted()) throw new IOException("同步已暂停");
        if (!path.startsWith("/api/v1/") || path.contains("\\") || path.contains("\r")
                || path.contains("\n") || path.contains("/../")) throw new IOException("无效接口路径");
        boolean writing = !"GET".equals(method) && !"HEAD".equals(method);
        boolean diaryOwnerWrite = !publicBusiness && readIdentityVerified && !csrf.isEmpty()
                && "PUT".equals(method) && path.matches("/api/v1/diary-titles/[0-9]{4}-[0-9]{2}-[0-9]{2}");
        boolean assistOwnerWrite=!publicBusiness && readIdentityVerified && !csrf.isEmpty() && (
                "POST".equals(method) && path.matches("/api/v1/(todo-parse|todo-command|note-suggest|note-entries/label-backfill|body-summary)")
                || "PUT".equals(method) && "/api/v1/body-summary/context".equals(path));
        if (writing && !publicBusiness && !diaryOwnerWrite && !assistOwnerWrite) throw new IOException("尚未核实公开工作台，已保留本机操作");
        HttpsURLConnection connection = connections.open(new URL(ORIGIN + path));
        try {
        connection.setInstanceFollowRedirects(false);
        connection.setConnectTimeout(10000);
        connection.setReadTimeout(15000);
        connection.setRequestMethod(method);
        connection.setRequestProperty("Accept", "application/json");
        connection.setRequestProperty("Cache-Control", "no-cache");
        for (String name : JsonUtil.keys(selectedHeaders)) connection.setRequestProperty(name, selectedHeaders.getString(name));
        if (pinSession && !sessionPinned) {
            if (!path.equals("/api/v1/auth/me")) throw new IOException("同步需先核对公开工作台身份");
            pinnedCookie = cookies.get();
            sessionPinned = true;
        }
        String cookie = pinSession ? pinnedCookie : cookies.get();
        if (cookie != null && !cookie.isEmpty()) connection.setRequestProperty("Cookie", cookie);
        if (writing) {
            connection.setRequestProperty("Origin", ORIGIN);
            if (publicBusiness) connection.setRequestProperty("X-Public-Business", "1");
            connection.setRequestProperty("Content-Type", "application/json; charset=utf-8");
            if (!csrf.isEmpty()) connection.setRequestProperty("X-CSRF-Token", csrf);
            byte[] bytes = (body == null ? "{}" : body.toString()).getBytes(StandardCharsets.UTF_8);
            if (bytes.length > 262144) throw new IOException("请求超过本机发送上限，内容仍已保留");
            connection.setDoOutput(true);
            connection.setFixedLengthStreamingMode(bytes.length);
            try (OutputStream output = connection.getOutputStream()) { output.write(bytes); }
        }
            int status = connection.getResponseCode();
            if (status == 401 || status == 403) {
                readIdentityVerified = false; csrf = ""; publicBusiness = false;
            }
            for (Map.Entry<String, List<String>> header : connection.getHeaderFields().entrySet()) {
                if (!pinSession && header.getKey() != null && "Set-Cookie".equalsIgnoreCase(header.getKey())) {
                    for (String value : header.getValue()) cookies.set(value);
                    cookies.flush();
                }
            }
            InputStream stream = status >= 400 ? connection.getErrorStream() : connection.getInputStream();
            String text = "";
            if (stream != null) try (InputStream input = stream; ByteArrayOutputStream bytes = new ByteArrayOutputStream()) {
                byte[] buffer = new byte[8192];
                int count, total = 0;
                while ((count = input.read(buffer)) != -1) {
                    if (Thread.currentThread().isInterrupted()) throw new IOException("同步已暂停");
                    if ((total += count) > responseLimit) throw new IOException("响应超出本机预算，未应用部分数据");
                    bytes.write(buffer, 0, count);
                }
                text = new String(bytes.toByteArray(), StandardCharsets.UTF_8);
            }
            JSONObject value;
            try { value = text.isEmpty() ? new JSONObject() : new JSONObject(text); }
            catch (org.json.JSONException invalid) {
                // A proxy can return an HTML denial, protocol retirement or rate limit.
                if (status != 426 && (writing || (status != 401 && status != 403 && status != 429))) {
                    throw new IOException("服务器未返回完整 JSON，本地内容仍保留", invalid);
                }
                value = new JSONObject();
            }
            if (path.equals("/api/v1/auth/me")) {
                JSONObject data = value.optJSONObject("data");
                publicBusiness = status >= 200 && status < 300 && data != null
                        && Boolean.TRUE.equals(data.opt("publicBusiness"))
                        && "public-business".equals(data.optString("id"));
                readIdentityVerified = checkingIdentity && status == 200
                        && (ApiClient.isPublicBusiness(data) || isPinnedAdminIdentity(data));
                csrf = readIdentityVerified ? data.optString("csrfToken", "") : "";
            }
            if (status == 401 || status == 403) { csrf = ""; publicBusiness = false; }
            return new ApiClient.Response(status, value, retryAfterMillis(connection));
        } finally { connection.disconnect(); }
    }

    /**
     * Reads the existing export route without decoding or reconstructing any CSV cells.
     * The caller must verify auth/me on this exact transport first, then inspect the
     * complete bytes before offering them for user-directed storage. No retry occurs.
     */
    public byte[] readPublicationCsv(int maxBytes) throws IOException {
        if (maxBytes < 1 || maxBytes > MAX_CSV_BYTES)
            throw new IllegalArgumentException("Invalid CSV response budget");
        if (Thread.currentThread().isInterrupted()) throw new IOException("读取已暂停");
        if (!sessionPinned || !readIdentityVerified)
            throw new IOException("请先核实本次读取的工作台身份");
        HttpsURLConnection connection = connections.open(new URL(ORIGIN + "/api/v1/export"));
        try {
            connection.setInstanceFollowRedirects(false);
            connection.setConnectTimeout(10000);
            connection.setReadTimeout(15000);
            connection.setRequestMethod("GET");
            connection.setDoOutput(false);
            connection.setUseCaches(false);
            connection.setRequestProperty("Accept", "text/csv");
            connection.setRequestProperty("Accept-Encoding", "identity");
            connection.setRequestProperty("Cache-Control", "no-cache");
            if (pinnedCookie != null && !pinnedCookie.isEmpty())
                connection.setRequestProperty("Cookie", pinnedCookie);
            int status = connection.getResponseCode();
            if (status == 401 || status == 403 || status == 429) {
                readIdentityVerified = false;
                if (status != 429) { csrf = ""; publicBusiness = false; }
            }
            if (status != 200)
                throw new ApiClient.ApiException(status, "HTTP_" + status,
                        "CSV 读取未完成（HTTP " + status + "）", retryAfterMillis(connection));
            String type = singleHeader(connection, "Content-Type");
            if (type == null || !"text/csv".equalsIgnoreCase(type.split(";", 2)[0].trim()))
                throw new IOException("服务器未返回 CSV，未保存响应内容");
            String encoding = singleHeader(connection, "Content-Encoding");
            if (encoding != null && !encoding.trim().isEmpty()
                    && !"identity".equalsIgnoreCase(encoding.trim()))
                throw new IOException("CSV 响应编码不受支持");
            // A range response must not masquerade as the complete export, even with 200.
            if (connection.getHeaderField("Content-Range") != null)
                throw new IOException("CSV 响应不是完整文件");
            long declared = -1;
            String length = singleHeader(connection, "Content-Length");
            if (length != null) {
                String trimmed = length.trim();
                if (!trimmed.matches("[0-9]+")) throw new IOException("CSV 响应长度无效");
                try { declared = Long.parseLong(trimmed); }
                catch (NumberFormatException invalid) { throw new IOException("CSV 响应长度无效", invalid); }
                if (declared > maxBytes) throw new IOException("CSV 超出本机读取上限");
            }
            InputStream stream = connection.getInputStream();
            if (stream == null) throw new IOException("CSV 响应为空");
            try (InputStream input = stream; ByteArrayOutputStream bytes = new ByteArrayOutputStream()) {
                byte[] buffer = new byte[Math.min(8192, maxBytes + 1)];
                int count, total = 0;
                while ((count = input.read(buffer, 0, Math.min(buffer.length, maxBytes - total + 1))) != -1) {
                    if (Thread.currentThread().isInterrupted()) throw new IOException("读取已暂停");
                    total += count;
                    if (total > maxBytes) throw new IOException("CSV 超出本机读取上限，未接受部分文件");
                    bytes.write(buffer, 0, count);
                }
                if (declared != -1 && total != declared)
                    throw new IOException("CSV 响应长度不完整，未接受部分文件");
                return bytes.toByteArray();
            }
        } finally { connection.disconnect(); }
    }

    /**
     * Transcribe only this user-selected recording, using the website's existing speech endpoint.
     * Verify the same pinned session for this request. Never enqueue or replay audio.
     */
    public String transcribeSpeech(byte[] wav, java.util.function.BooleanSupplier cancelled) throws Exception {
        if (wav == null || wav.length <= 44 || wav.length > 5 * 1024 * 1024)
            throw new IOException("录音为空或过长");
        if (cancelled.getAsBoolean()) throw new IOException("已取消");
        JSONObject identity = new ApiClient(this).me();
        if (!readIdentityVerified || (!publicBusiness && !isPinnedAdminIdentity(identity)))
            throw new IOException("请先核实网站身份");
        if (cancelled.getAsBoolean()) throw new IOException("已取消");
        HttpsURLConnection connection = connections.open(new URL(ORIGIN + "/api/v1/speech/transcribe"));
        try {
            connection.setInstanceFollowRedirects(false);
            connection.setUseCaches(false);
            connection.setConnectTimeout(10000);
            connection.setReadTimeout(40000);
            connection.setRequestMethod("POST");
            connection.setRequestProperty("Accept", "application/json");
            connection.setRequestProperty("Content-Type", "audio/wav");
            connection.setRequestProperty("Origin", ORIGIN);
            if (pinnedCookie != null && !pinnedCookie.isEmpty()) connection.setRequestProperty("Cookie", pinnedCookie);
            if (publicBusiness) connection.setRequestProperty("X-Public-Business", "1");
            else connection.setRequestProperty("X-CSRF-Token", identity.getString("csrfToken"));
            connection.setDoOutput(true);
            connection.setFixedLengthStreamingMode(wav.length);
            if (cancelled.getAsBoolean()) throw new IOException("已取消");
            try (OutputStream output = connection.getOutputStream()) { output.write(wav); }
            int status = connection.getResponseCode();
            if (status != 200) throw new ApiClient.ApiException(status, "HTTP_" + status,
                    "识别失败（HTTP " + status + "）", retryAfterMillis(connection));
            try (InputStream input = connection.getInputStream(); ByteArrayOutputStream result = new ByteArrayOutputStream()) {
                byte[] buffer = new byte[2048];
                for (int n; (n = input.read(buffer)) != -1;) {
                    if (result.size() + n > 65536) throw new IOException("识别结果过长");
                    result.write(buffer, 0, n);
                }
                Object text = new JSONObject(result.toString("UTF-8")).getJSONObject("data").opt("text");
                if (!nonemptyString(text)) throw new IOException("没有听清内容");
                return ((String) text).trim();
            }
        } finally { connection.disconnect(); }
    }

    /** Identity for an explicit diary read or save on this pinned connection. */
    public String diaryIdentity() throws Exception {
        ApiClient client = new ApiClient(this);
        JSONObject me = client.me();
        if (!readIdentityVerified) throw new IOException("未能核实日记身份");
        return publicBusiness ? "public:" + WorkbenchScope.readId(client) : "owner:" + me.getString("id");
    }

    private boolean isPinnedAdminIdentity(JSONObject data) {
        // Only the session-backed auth/me shape qualifies. No API key is accepted.
        return data != null && pinnedCookie != null && !pinnedCookie.isEmpty()
                && !data.has("publicBusiness") && nonemptyString(data.opt("id"))
                && !ApiClient.PUBLIC_BUSINESS_ID.equals(data.optString("id"))
                && nonemptyString(data.opt("username")) && nonemptyString(data.opt("csrfToken"));
    }

    private static boolean nonemptyString(Object value) {
        return value instanceof String && !((String) value).trim().isEmpty();
    }

    private static String singleHeader(HttpsURLConnection connection, String name) throws IOException {
        int values = 0;
        Map<String, List<String>> headers = connection.getHeaderFields();
        if (headers != null) for (Map.Entry<String, List<String>> entry : headers.entrySet()) {
            if (name.equalsIgnoreCase(entry.getKey()) && entry.getValue() != null)
                values += entry.getValue().size();
        }
        if (values > 1) throw new IOException("CSV 响应头不明确");
        return connection.getHeaderField(name);
    }

    private static long retryAfterMillis(HttpsURLConnection connection) {
        String retry = connection.getHeaderField("Retry-After");
        if (retry == null) return 0;
        retry = retry.trim();
        try {
            long seconds = Long.parseLong(retry);
            return seconds >= 86400 ? 86400000 : Math.max(0, seconds) * 1000;
        } catch (NumberFormatException date) {
            if (retry.matches("[0-9]+")) return 86400000;
            try {
                long millis = java.time.ZonedDateTime.parse(retry,
                        java.time.format.DateTimeFormatter.RFC_1123_DATE_TIME).toInstant().toEpochMilli();
                return Math.min(86400000, Math.max(0, millis - System.currentTimeMillis()));
            } catch (Exception ignored) { return 0; }
        }
    }
}
