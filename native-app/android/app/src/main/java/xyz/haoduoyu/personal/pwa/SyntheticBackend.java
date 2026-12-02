package xyz.haoduoyu.personal.pwa;

import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Build;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * CI-only data source for side-by-side screenshots with the PWA.
 *
 * <p>On an Android emulator only, {@code adb shell am start ... --es EXTRA http://10.0.2.2:PORT}
 * points the page's {@code /api/} reads at a loopback test server running the website's own Worker
 * on synthetic records, so the PWA in a desktop browser and this APK show the same data. The page
 * itself still comes from the package. Writes are refused and every other request is blocked, so a
 * legacy fixtures can never reach the production website. The current fixture uses an adb-reversed
 * loopback origin for genuine WebView requests, including request bodies and origins.
 * On a phone (non-emulator hardware) the extra is
 * ignored and the stored value is never read.
 */
public final class SyntheticBackend {
    public static final String EXTRA = "xyz.haoduoyu.personal.SYNTHETIC_BACKEND";
    private static final String PREFS = "synthetic-backend";
    private static final Pattern BASE = Pattern.compile("^http://10\\.0\\.2\\.2:\\d{4,5}$");
    private final String base;

    private SyntheticBackend(String base) { this.base = base; }

    public static boolean emulator() {
        return "ranchu".equals(Build.HARDWARE) || "goldfish".equals(Build.HARDWARE);
    }

    // adb reverse binds this exact emulator loopback endpoint to the isolated CI Worker.
    static final String LOOPBACK = "http://127.0.0.1:8797";
    static boolean acceptable(String value) {
        return LOOPBACK.equals(value) || value != null && BASE.matcher(value).matches();
    }
    boolean usesLoopback() { return LOOPBACK.equals(base); }

    /** Returns the configured backend, or null for the normal website. */
    public static SyntheticBackend from(Context context, Intent intent) {
        if (!emulator()) return null;
        SharedPreferences prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        String requested = intent == null ? null : intent.getStringExtra(EXTRA);
        if ("off".equals(requested)) prefs.edit().remove("base").commit();
        else if (acceptable(requested)) prefs.edit().putString("base", requested).commit();
        String base = prefs.getString("base", null);
        return acceptable(base) ? new SyntheticBackend(base) : null;
    }

    public String base() { return base; }

    /** Without a phone network the test server counts as unreachable too, as the website would be. */
    public WebResourceResponse proxy(WebResourceRequest request, String path, String query, boolean online) {
        if (!online) return unreachable();
        if (!"GET".equalsIgnoreCase(request.getMethod()))
            return json(503, "{\"error\":{\"code\":\"SYNTHETIC_READ_ONLY\",\"message\":\"合成测试只读。\"}}");
        HttpURLConnection connection = null;
        try {
            connection = (HttpURLConnection) new URL(base + path + (query == null ? "" : "?" + query)).openConnection();
            connection.setInstanceFollowRedirects(false);
            connection.setConnectTimeout(4000);
            connection.setReadTimeout(15000);
            connection.setUseCaches(false);
            for (Map.Entry<String, String> header : request.getRequestHeaders().entrySet()) {
                String name = header.getKey().toLowerCase(Locale.ROOT);
                if (name.equals("host") || name.equals("cookie") || name.equals("origin")) continue;
                connection.setRequestProperty(header.getKey(), header.getValue());
            }
            connection.setRequestProperty("X-Haoduoyu-Shell", "apk");
            int status = connection.getResponseCode();
            InputStream body = status >= 400 ? connection.getErrorStream() : connection.getInputStream();
            Map<String, String> headers = new HashMap<>();
            for (Map.Entry<String, List<String>> field : connection.getHeaderFields().entrySet()) {
                if (field.getKey() == null || field.getValue() == null || field.getValue().isEmpty()) continue;
                String name = field.getKey().toLowerCase(Locale.ROOT);
                if (name.equals("set-cookie") || name.equals("content-length") || name.equals("transfer-encoding")
                        || name.equals("content-encoding") || name.equals("connection")) continue;
                headers.put(field.getKey(), String.join(", ", field.getValue()));
            }
            String type = connection.getContentType() == null ? "application/json" : connection.getContentType();
            String mime = type.split(";")[0].trim();
            String reason = connection.getResponseMessage();
            if (status >= 300 && status < 400) return json(502, "{\"error\":{\"code\":\"SYNTHETIC_REDIRECT\",\"message\":\"合成测试不跟随跳转。\"}}");
            return new WebResourceResponse(mime, "utf-8", status, reason == null || reason.isEmpty() ? "OK" : reason, headers,
                    body == null ? new ByteArrayInputStream(new byte[0]) : body);
        } catch (IOException unreachable) {
            if (connection != null) connection.disconnect();
            return unreachable();
        }
    }

    /** A response whose body cannot be read: fetch() reports a network failure, as it would offline. */
    public static WebResourceResponse unreachable() {
        return new WebResourceResponse("application/json", "utf-8", new InputStream() {
            @Override public int read() throws IOException { throw new IOException("synthetic backend unreachable"); }
        });
    }

    public static WebResourceResponse blocked() {
        return new WebResourceResponse("text/plain", "utf-8", 403, "Blocked", new HashMap<>(),
                new ByteArrayInputStream("Synthetic test run: request blocked.".getBytes(StandardCharsets.UTF_8)));
    }

    private static WebResourceResponse json(int status, String body) {
        Map<String, String> headers = new HashMap<>();
        headers.put("Cache-Control", "no-store");
        return new WebResourceResponse("application/json", "utf-8", status, "Synthetic", headers,
                new ByteArrayInputStream(body.getBytes(StandardCharsets.UTF_8)));
    }
}
