package xyz.haoduoyu.personal.live;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import org.json.*;
import org.junit.Test;
import xyz.haoduoyu.personal.pwa.LiveSite;
import static org.junit.Assert.*;

public class TodayDataTest {
    @Test public void beijingMidnightStartsNextDay() {
        assertEquals("2026-12-03", TodayData.day(Instant.parse("2026-12-03T15:59:59Z")));
        assertEquals("2026-12-04", TodayData.day(Instant.parse("2026-12-03T16:00:00Z")));
    }

    @Test public void onlyUnfinishedRowsWithTheirWriteVersionAreRetained() throws Exception {
        JSONArray items = new JSONArray();
        for (int i = 0; i < 9; i++) items.put(new JSONObject().put("id", Integer.toString(i))
                .put("version", 3).put("text", "待办" + i).put("completed", i == 0));
        items.getJSONObject(1).put("deleted_at", "2026-12-03");
        JSONArray result = TodayData.unfinished(new JSONObject().put("date", "2026-12-03")
                .put("items", items), "2026-12-03");
        assertEquals(7, result.length());
        assertEquals(3, result.getJSONObject(0).getLong("version"));
        assertEquals("待办2\n待办3\n待办4\n待办5\n待办6\n还有 2 条", TodaySurfaces.summary(result));
    }

    @Test public void onlyTheLiveSiteGetsTheWebViewLogin() {
        assertEquals("matrix_session=abc", TodayData.loginCookie(LiveSite.ORIGIN, origin -> "matrix_session=abc"));
        // 合成测试网站、没登录、读不到、带换行的值，都不带。
        assertNull(TodayData.loginCookie("http://127.0.0.1:8123", origin -> "matrix_session=abc"));
        assertNull(TodayData.loginCookie(LiveSite.ORIGIN, origin -> null));
        assertNull(TodayData.loginCookie(LiveSite.ORIGIN, origin -> ""));
        assertNull(TodayData.loginCookie(LiveSite.ORIGIN, origin -> "a=1\r\nX-Other: 1"));
        String[] asked = new String[1];
        TodayData.loginCookie(LiveSite.ORIGIN, origin -> { asked[0] = origin; return "x=1"; });
        assertEquals("https://haoduoyu.xyz", asked[0]);
    }

    @Test public void widgetBorrowsTheWebViewLoginOnlyAfterTheSiteAsksForIt() throws Exception {
        boolean[] on = {false};
        TodayData.LoginFlag flag = new TodayData.LoginFlag() {
            @Override public boolean get() { return on[0]; }
            @Override public void set(boolean value) { on[0] = value; }
        };
        String[] webView = {"matrix_session=abc"};
        TodayData.CookieSource source = origin -> webView[0];
        JSONObject ok = new JSONObject().put("ok", true);
        List<String> sent = new ArrayList<>();
        // 网站还公开：什么也不带，一次就过。
        assertSame(ok, TodayData.withSiteLogin(LiveSite.ORIGIN, source, flag, cookie -> { sent.add(String.valueOf(cookie)); return ok; }));
        assertEquals(Arrays.asList("null"), sent);
        assertFalse(on[0]);
        // 网站要登录：先被拒，带上 App 里网页的登录再发一次，记下来。
        sent.clear();
        TodayData.Sender loginSite = cookie -> {
            sent.add(String.valueOf(cookie));
            if (!"matrix_session=abc".equals(cookie)) throw new TodayData.ApiError(401, "LOGIN_REQUIRED");
            return ok;
        };
        assertSame(ok, TodayData.withSiteLogin(LiveSite.ORIGIN, source, flag, loginSite));
        assertEquals(Arrays.asList("null", "matrix_session=abc"), sent);
        assertTrue(on[0]);
        // 之后一开始就带，不再先被拒一回。
        sent.clear();
        assertSame(ok, TodayData.withSiteLogin(LiveSite.ORIGIN, source, flag, loginSite));
        assertEquals(Arrays.asList("matrix_session=abc"), sent);
        // App 里也没登录：照常交回 401，挂件按原来的办法保留内容。
        webView[0] = null; sent.clear();
        try { TodayData.withSiteLogin(LiveSite.ORIGIN, source, flag, loginSite); fail("401 must reach the widget"); }
        catch (TodayData.ApiError refused) { assertEquals(401, refused.status); }
        assertEquals(Arrays.asList("null"), sent);
        // 登录过期（带着也被拒）：不反复重发。
        webView[0] = "matrix_session=old"; sent.clear();
        try { TodayData.withSiteLogin(LiveSite.ORIGIN, source, flag, loginSite); fail("expired login must reach the widget"); }
        catch (TodayData.ApiError refused) { assertEquals("LOGIN_REQUIRED", refused.code); }
        assertEquals(Arrays.asList("matrix_session=old"), sent);
        // 网站退回公开模式：带着登录的写入被 403 CSRF 拒，不带再发一次，以后不再带。
        webView[0] = "matrix_session=abc"; sent.clear();
        TodayData.Sender publicSite = cookie -> {
            sent.add(String.valueOf(cookie));
            if (cookie != null) throw new TodayData.ApiError(403, "CSRF");
            return ok;
        };
        assertSame(ok, TodayData.withSiteLogin(LiveSite.ORIGIN, source, flag, publicSite));
        assertEquals(Arrays.asList("matrix_session=abc", "null"), sent);
        assertFalse(on[0]);
        // 合成测试网站从来不带。
        on[0] = true; sent.clear();
        TodayData.withSiteLogin("http://127.0.0.1:8123", source, flag, cookie -> { sent.add(String.valueOf(cookie)); return ok; });
        assertEquals(Arrays.asList("null"), sent);
    }
}
