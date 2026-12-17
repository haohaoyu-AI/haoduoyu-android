package xyz.haoduoyu.personal.live;

import java.time.Instant;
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

    @Test public void widgetRequestsToTheLiveSiteCarryTheWebViewLogin() {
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
}
