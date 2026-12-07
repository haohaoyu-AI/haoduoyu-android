package xyz.haoduoyu.personal.live;

import android.app.Notification;
import android.app.NotificationManager;
import android.content.Context;
import java.time.Instant;
import org.json.*;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.Shadows;
import org.robolectric.annotation.Config;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 35)
public class TodayNoticeTest {
    @Test public void expandedNoticeListsTodosAndOffersQuickActions() throws Exception {
        Context c = org.robolectric.RuntimeEnvironment.getApplication();
        Shadows.shadowOf(c.getSystemService(NotificationManager.class)).setNotificationsEnabled(true);
        JSONArray rows = new JSONArray();
        for (int i = 0; i < 7; i++) rows.put(new JSONObject().put("id", "t" + i).put("version", 2).put("text", "合成待办" + i));
        TodayData.prefs(c).edit().putString("rows", rows.toString()).putString("date", TodayData.day(Instant.now()))
                .putLong("updated", System.currentTimeMillis()).apply();
        TodaySurfaces.notifyToday(c);
        Notification n = Shadows.shadowOf(c.getSystemService(NotificationManager.class)).getNotification(TodaySurfaces.NOTICE);
        assertNotNull(n);
        assertEquals(2, n.actions.length);
        assertEquals("＋待办", n.actions[0].title.toString());
        assertEquals("开始专注", n.actions[1].title.toString());
        android.view.View view = TodaySurfaces.expanded(c, rows).apply(c, new android.widget.FrameLayout(c));
        android.widget.LinearLayout list = view.findViewById(xyz.haoduoyu.personal.R.id.live_notice_rows);
        assertEquals(5, list.getChildCount());
        android.widget.TextView more = view.findViewById(xyz.haoduoyu.personal.R.id.live_notice_more);
        assertEquals("还有 2 条，点开查看", more.getText().toString());
    }
}
