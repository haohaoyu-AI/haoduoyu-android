package xyz.haoduoyu.personal.live;

import java.time.Instant;
import org.json.*;
import org.junit.Test;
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
}
