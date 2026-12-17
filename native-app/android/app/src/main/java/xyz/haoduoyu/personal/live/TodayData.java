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

    /**
     * 登录没了：挂件、通知栏不再露正文，等回 App 登录（2026-12-17 网站要登录）。
     * 手机里存的待办列表、标签对照、跨设备专注的快照（带待办正文）删掉；还没发出去的都留着：
     * 挂件加的待办草稿（widget-todo-failed-）、专注的核对命令（focus-command）、离线专注时段（record-）、本机专注。
     * 登录回来第一次读到待办（TodayWorker.refreshRows）就恢复。
     */
    static void signOut(Context c) {
        synchronized (TodayWorker.class) { // 和挂件读写待办列表同一把锁：正在读的那次读完再清，清完不会被它写回去
            synchronized (Focus.class) {
                prefs(c).edit().putBoolean(SIGNED_OUT, true).remove("rows").remove("cached-labels").remove("focus").commit();
            }
        }
    }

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

    /** 记着「网站要登录了」（存在本机，App 重开也记得）。 */
    interface LoginFlag { boolean get(); void set(boolean on); }
    /** 发一次请求，带不带登录 cookie 由调用方定（null 就不带）。 */
    interface Sender { JSONObject send(String cookie) throws IOException, JSONException; }
    static final String LOGIN_FLAG = "site-login-required";

    /**
     * 网站要登录以后（2026-12-17）挂件怎么带登录，和桌面端一样：
     * 网站还公开时什么也不带，跟以前一模一样（App 里网页如果留着管理员登录，带上反而会被当成管理员、缺安全码被拒）；
     * 收到 401 LOGIN_REQUIRED（网站那边什么也没做）就记下，带上 App 里网页的登录再发一次，之后一开始就带；
     * 带着登录被 403 CSRF 拒（网站退回公开模式），就不再带，照以前那样再发一次。
     */
    static JSONObject withSiteLogin(String base, CookieSource source, LoginFlag flag, Sender sender) throws IOException, JSONException {
        String cookie = flag.get() ? loginCookie(base, source) : null;
        try {
            return sender.send(cookie);
        } catch (ApiError refused) {
            if (cookie == null && refused.status == 401 && "LOGIN_REQUIRED".equals(refused.code)) {
                flag.set(true);
                String login = loginCookie(base, source);
                if (login == null) throw refused;
                return sender.send(login);
            }
            if (cookie != null && refused.status == 403 && "CSRF".equals(refused.code)) {
                flag.set(false);
                return sender.send(null);
            }
            throw refused;
        }
    }

    static JSONObject api(Context c, String path, String method, JSONObject change) throws IOException, JSONException {
        SyntheticBackend fixture = SyntheticBackend.from(c, null);
        String base = fixture == null ? LiveSite.ORIGIN : fixture.base();
        SharedPreferences prefs = prefs(c);
        LoginFlag flag = new LoginFlag() {
            @Override public boolean get() { return prefs.getBoolean(LOGIN_FLAG, false); }
            @Override public void set(boolean on) { prefs.edit().putBoolean(LOGIN_FLAG, on).apply(); }
        };
        try {
            return withSiteLogin(base, cookies, flag, cookie -> wire.send(base, path, method, change, cookie));
        } catch (ApiError refused) {
            if (refused.status == 401) signOut(c); // 带不带 App 里网页的登录都被拒：这台没登录了
            throw refused;
        }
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
                } catch (JSONException ignored) { }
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
