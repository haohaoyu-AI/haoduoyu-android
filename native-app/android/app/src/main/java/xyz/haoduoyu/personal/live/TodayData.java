package xyz.haoduoyu.personal.live;

import android.content.Context;
import android.content.SharedPreferences;
import android.webkit.CookieManager;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.time.*;
import java.time.format.DateTimeFormatter;
import xyz.haoduoyu.personal.pwa.LiveSite;
import xyz.haoduoyu.personal.pwa.SyntheticBackend;

final class TodayData {
    static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");
    static String day(Instant now) { return now.atZone(ZONE).toLocalDate().toString(); }

    static SharedPreferences prefs(Context c) {
        return c.getSharedPreferences("today-surfaces", Context.MODE_PRIVATE);
    }

    static JSONArray rows(Context c) {
        if (signedOut(c)) return new JSONArray();
        try { return new JSONArray(prefs(c).getString("rows", "[]")); }
        catch (JSONException invalid) { return new JSONArray(); }
    }

    /** 网站登录没了（App 里网页退出、在别处被退出、过期，或者挂件自己的请求最终被拒 401）。 */
    static final String SIGNED_OUT = "site-signed-out";
    static boolean signedOut(Context c) { return prefs(c).getBoolean(SIGNED_OUT, false); }

    static String stamp(Context c) {
        if (signedOut(c)) return "未登录";
        long millis = prefs(c).getLong("updated", 0);
        if (millis == 0) return "等待更新";
        String timestamp = Instant.ofEpochMilli(millis).atZone(ZONE)
                .format(DateTimeFormatter.ofPattern("MM-dd HH:mm"));
        return (prefs(c).getBoolean("stale", false) ? "上次更新 " : "更新于 ") + timestamp;
    }

    static JSONArray unfinished(JSONObject data, String date) throws JSONException {
        if (!date.equals(data.getString("date"))) throw new JSONException("Unexpected date");
        JSONArray items = data.getJSONArray("items"), result = new JSONArray();
        for (int i = 0; i < items.length(); i++) {
            JSONObject item = items.getJSONObject(i);
            if (!item.getBoolean("completed") && item.isNull("deleted_at")) {
                result.put(new JSONObject().put("id", item.getString("id"))
                        .put("text", item.getString("text")).put("version", item.getLong("version")));
            }
        }
        return result;
    }

    static JSONObject request(Context c, String suffix, JSONObject change) throws IOException, JSONException {
        return api(c, "/todos" + suffix, change == null ? "GET" : "PATCH", change);
    }

    static final class ApiError extends IOException {
        final int status;
        final String code;
        boolean retryable() { return status == 408 || status == 425 || status == 429 || status >= 500; }
        ApiError(int status, String code) {
            super("HTTP " + status + " " + code);
            this.status = status;
            this.code = code;
        }
    }

    /** 读 App 里网页登录留下的 cookie。 */
    interface CookieSource { String get(String origin); }
    static CookieSource cookies = origin -> {
        // WebView 正在更新这类情况拿不到：不带 cookie 照旧发，网站要登录时会回 401，挂件按原来的办法保留内容。
        try { return CookieManager.getInstance().getCookie(origin); }
        catch (RuntimeException unavailable) { return null; }
    };

    /** 只给正式网站带 App 里网页登录留下的 cookie；合成测试网站、没登录、值不像样的都不带。 */
    static String loginCookie(String base, CookieSource source) {
        if (!LiveSite.ORIGIN.equals(base)) return null;
        String value = source.get(base);
        if (value == null || value.isEmpty() || value.indexOf('\r') >= 0 || value.indexOf('\n') >= 0) return null;
        return value;
    }

    static final String LOGIN_FLAG = "site-login-required";
    static final String OWNER = "site-owner";
    static final String EPOCH = "site-epoch";
    static String owner(Context c) { return prefs(c).getString(OWNER, ""); }
    static long epoch(Context c) { return prefs(c).getLong(EPOCH, 0); }
    static boolean allowed(Context c, long epoch) {
        return !signedOut(c) && epoch == epoch(c);
    }

    // Focus.class 只保护本地状态和绘制。网络等候期间退出不能被阻塞。
    static void signOut(Context c) {
        synchronized (Focus.class) {
            prefs(c).edit().putBoolean(SIGNED_OUT, true).putBoolean(LOGIN_FLAG, true)
                    .putLong(EPOCH, epoch(c) + 1).remove("rows").remove("cached-labels")
                    .remove("tags").remove("selected").remove("focus").remove("focus-feedback").commit();
        }
    }

    // 一次读列表（包含标签）或一次写操作使用同一个 cookie，网站切换账号时不能把旧请求交给新账号。
    // 只有完整的待办刷新可以解锁。公开时期的工作不能仅凭第一个登录人认领。
    static final class Session {
        final Context c;
        final String base;
        final long epoch;
        final boolean restore;
        final String original;
        String verified = "";
        private String cookie;
        private boolean checked;

        Session(Context c, boolean restore) {
            this.c = c;
            this.restore = restore;
            SyntheticBackend fixture = SyntheticBackend.from(c, null);
            base = fixture == null ? LiveSite.ORIGIN : fixture.base();
            synchronized (Focus.class) {
                epoch = epoch(c);
                original = owner(c);
            }
        }

        boolean current() {
            return epoch == epoch(c) && original.equals(owner(c)) && (restore || !signedOut(c));
        }

        private void requireCurrent() throws ApiError {
            if (!current()) throw new ApiError(401, "STALE_SESSION");
        }

        private void verify() throws IOException, JSONException {
            cookie = loginCookie(base, cookies);
            if (cookie == null && LiveSite.ORIGIN.equals(base)) throw new ApiError(401,"LOGIN_REQUIRED");
            JSONObject me;
            try {
                me = wire.send(base, "/auth/me", "GET", null, cookie);
            } catch (ApiError error) {
                // 身份查询的拒绝不等于专注或待办写入失败，不能据此核销本机命令。
                if (error.retryable()) throw new IOException("Identity check unavailable",error);
                throw new ApiError(401, "LOGIN_REQUIRED");
            }
            String scope = me.optString("recordingScope");
            if (!me.optBoolean("login") || !scope.matches("[a-f0-9]{64}")
                    || (original.isEmpty() ? !restore : !scope.equals(original)))
                throw new ApiError(401, "OWNER_CHANGED");
            verified = scope;
        }

        JSONObject send(String path, String method, JSONObject change) throws IOException, JSONException {
            requireCurrent();
            try {
                if (!checked && (!original.isEmpty() || prefs(c).getBoolean(LOGIN_FLAG, false))) verify();
                checked = true;
                requireCurrent();
                JSONObject result;
                try {
                    result = wire.send(base,path,method,change,cookie);
                } catch (ApiError first) {
                    // 网站从公开切到登录时，只允许重新核验后重读，旧队列不能跟着重发。
                    if (first.status != 401 || !"LOGIN_REQUIRED".equals(first.code)
                            || !restore || !verified.isEmpty() || !path.startsWith("/todos?")) throw first;
                    prefs(c).edit().putBoolean(LOGIN_FLAG,true).apply();
                    verify();
                    requireCurrent();
                    result = wire.send(base,path,method,change,cookie);
                }
                requireCurrent();
                return result;
            } catch (ApiError refused) {
                synchronized (Focus.class) {
                    requireCurrent();
                    if (refused.status == 401) TodaySurfaces.hide(c);
                }
                throw refused;
            }
        }

        void unlock(SharedPreferences.Editor edit) throws ApiError {
            requireCurrent();
            if (original.isEmpty() && !verified.isEmpty()) {
                for (java.util.Map.Entry<String,?> entry : prefs(c).getAll().entrySet()) {
                    String key = entry.getKey();
                    if (key.startsWith(WidgetTodoWorker.FAILED) || key.startsWith("record-")
                            || key.equals("focus-command") || key.equals("local-focus")) {
                        edit.putString("unverified-" + key, (String) entry.getValue()).remove(key);
                    }
                }
                edit.putString(OWNER,verified).putLong(EPOCH,epoch+1).remove("selected")
                        .remove("focus").remove("focus-feedback").remove("tags").remove("cached-labels");
            }
            edit.putBoolean(SIGNED_OUT,false);
        }
    }

    static JSONObject api(Context c, String path, String method, JSONObject change) throws IOException, JSONException {
        return new Session(c,false).send(path,method,change);
    }

    /** 真正发请求的那一步；测试里换成假的。 */
    interface Wire { JSONObject send(String base, String path, String method, JSONObject change, String cookie) throws IOException, JSONException; }
    static Wire wire = TodayData::send;

    private static JSONObject send(String base, String path, String method, JSONObject change, String cookie)
            throws IOException, JSONException {
        HttpURLConnection http = (HttpURLConnection) new URL(base + "/api/v1" + path).openConnection();
        try {
            http.setInstanceFollowRedirects(false);
            http.setUseCaches(false);
            http.setConnectTimeout(6000);
            http.setReadTimeout(6000);
            if (cookie != null) http.setRequestProperty("Cookie", cookie);
            if (change != null) {
                http.setRequestMethod(method);
                http.setDoOutput(true);
                http.setRequestProperty("Origin", base);
                http.setRequestProperty("X-Public-Business", "1");
                http.setRequestProperty("Content-Type", "application/json");
                try (OutputStream out = http.getOutputStream()) {
                    out.write(change.toString().getBytes(StandardCharsets.UTF_8));
                }
            }
            int status = http.getResponseCode();
            if (status / 100 != 2) {
                String code = "";
                InputStream error = http.getErrorStream();
                if (error != null) try (BufferedReader in = new BufferedReader(new InputStreamReader(error, StandardCharsets.UTF_8))) {
                    StringBuilder body = new StringBuilder();
                    for (String line; (line = in.readLine()) != null;) body.append(line);
                    JSONObject details = new JSONObject(body.toString()).optJSONObject("error");
                    if (details != null) code = details.optString("code");
                } catch (IOException | JSONException ignored) { }
                throw new ApiError(status, code);
            }
            try (BufferedReader reader = new BufferedReader(new InputStreamReader(http.getInputStream(), StandardCharsets.UTF_8))) {
                StringBuilder json = new StringBuilder();
                for (String line; (line = reader.readLine()) != null;) json.append(line);
                return new JSONObject(json.toString()).getJSONObject("data");
            }
        } finally { http.disconnect(); }
    }
}
