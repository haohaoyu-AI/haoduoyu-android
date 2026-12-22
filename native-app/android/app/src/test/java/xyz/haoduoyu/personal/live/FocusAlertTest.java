package xyz.haoduoyu.personal.live;

import android.Manifest;
import android.app.AlarmManager;
import android.app.Notification;
import android.app.NotificationManager;
import android.content.Context;
import android.content.Intent;
import android.os.Looper;
import android.os.SystemClock;
import androidx.work.Configuration;
import androidx.work.ListenableWorker;
import androidx.work.Worker;
import androidx.work.WorkerFactory;
import androidx.work.WorkerParameters;
import androidx.work.testing.WorkManagerTestInitHelper;
import java.io.IOException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.json.JSONException;
import org.json.JSONObject;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.Shadows;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowAlarmManager;
import static org.junit.Assert.*;

/** 定时专注到点响一声。全部是合成数据，不连网，不等真实时间。 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 35)
public class FocusAlertTest {
    private static final String OWNER = "a".repeat(64);
    private Context c;
    private NotificationManager nm;
    private ShadowAlarmManager alarms;
    private JSONObject record;
    private int reads;
    private final TodayData.Wire realWire = TodayData.wire;
    private final TodayData.CookieSource realCookies = TodayData.cookies;

    @Before public void start() {
        c = RuntimeEnvironment.getApplication();
        Shadows.shadowOf(RuntimeEnvironment.getApplication()).grantPermissions(Manifest.permission.POST_NOTIFICATIONS);
        Configuration config = new Configuration.Builder().setWorkerFactory(new WorkerFactory() {
            @Override public ListenableWorker createWorker(Context context, String name, WorkerParameters parameters) {
                return new Worker(context, parameters) { @Override public Result doWork() { return Result.success(); } };
            }
        }).build();
        WorkManagerTestInitHelper.initializeTestWorkManager(c, config);
        nm = c.getSystemService(NotificationManager.class);
        Shadows.shadowOf(nm).setNotificationsEnabled(true);
        alarms = Shadows.shadowOf(c.getSystemService(AlarmManager.class));
        TodayData.prefs(c).edit().putString(TodayData.OWNER, OWNER).commit();
        TodayData.cookies = origin -> "matrix_session=synthetic";
        TodayData.wire = (base, path, method, change, cookie) -> {
            if (path.equals("/auth/me")) return new JSONObject().put("login", true).put("recordingScope", OWNER);
            assertEquals("/focus/sessions/f1", path);
            assertEquals("GET", method);
            reads++;
            if (record == null) throw new IOException("offline");
            return record;
        };
        TodaySurfaces.leaving(c);
    }

    @After public void restore() {
        TodayData.wire = realWire;
        TodayData.cookies = realCookies;
        TodaySurfaces.leaving(c);
        TodayData.prefs(c).edit().clear().commit();
    }

    private static JSONObject session(String status, long focused) throws JSONException {
        return new JSONObject().put("id", "f1").put("version", 3).put("status", status)
                .put("todo_text", "合成写作").put("planned_seconds", 1500).put("focused_seconds", focused);
    }

    /** What the phone keeps after reading /focus/current just now. */
    private void cache(JSONObject session) throws JSONException {
        TodayData.prefs(c).edit().putString("focus", new JSONObject().put("session", session == null ? JSONObject.NULL : session)
                .put("received", System.currentTimeMillis()).put("elapsed", SystemClock.elapsedRealtime())
                .put("boot", android.provider.Settings.Global.getInt(c.getContentResolver(), "boot_count", -1)).toString()).commit();
        Focus.notify(c);
    }

    private static void pass(long ms) { Shadows.shadowOf(Looper.getMainLooper()).idleFor(ms, TimeUnit.MILLISECONDS); }

    private void due() throws InterruptedException {
        CountDownLatch done = new CountDownLatch(1);
        FocusAlert.due(c, done::countDown);
        assertTrue(done.await(20, TimeUnit.SECONDS));
    }

    private Notification rung() { return Shadows.shadowOf(nm).getNotification(FocusAlert.NOTICE); }

    private boolean waiting() { return TodayData.prefs(c).contains(FocusAlert.END); }

    @Test public void lockedPhoneRingsOnceOnItsOwnAudibleChannel() throws Exception {
        cache(session("running", 0));
        ShadowAlarmManager.ScheduledAlarm next = alarms.peekNextScheduledAlarm();
        assertNotNull(next);
        assertEquals(AlarmManager.ELAPSED_REALTIME_WAKEUP, next.getType());
        assertTrue("Must also run in Doze", next.isAllowWhileIdle());
        assertTrue("Ask again well before the end", next.getTriggerAtMs() < SystemClock.elapsedRealtime() + 900000);
        pass(860000);
        due();
        assertNull("An alarm on the way is silent", rung());
        assertTrue(alarms.peekNextScheduledAlarm().getTriggerAtMs() <= SystemClock.elapsedRealtime() + 640000);
        assertEquals(0, reads);
        pass(640000);
        record = session("running", 1500);
        due();
        Notification notice = rung();
        assertNotNull(notice);
        assertEquals("专注结束 · 合成写作", notice.extras.getCharSequence(Notification.EXTRA_TITLE).toString());
        assertEquals("本次 25 分钟", notice.extras.getCharSequence(Notification.EXTRA_TEXT).toString());
        assertEquals(FocusAlert.CHANNEL, notice.getChannelId());
        assertEquals(NotificationManager.IMPORTANCE_DEFAULT, nm.getNotificationChannel(FocusAlert.CHANNEL).getImportance());
        assertTrue(nm.getNotificationChannel(FocusAlert.CHANNEL).shouldVibrate());
        assertFalse(waiting());
        nm.cancel(FocusAlert.NOTICE);
        cache(session("running", 1500));
        due();
        assertNull("Only once", rung());
    }

    @Test public void pauseMovesTheEndAndFinishingEarlyCancelsIt() throws Exception {
        cache(session("running", 0));
        cache(session("paused", 300));
        assertFalse(waiting());
        assertNull(alarms.peekNextScheduledAlarm());
        cache(session("running", 300));
        assertTrue(waiting());
        pass(1100000);
        due();
        assertNull("100 seconds are left after the pause", rung());
        cache(null);
        assertFalse(waiting());
        assertNull(alarms.peekNextScheduledAlarm());
        pass(200000);
        due();
        assertNull(rung());
        assertEquals(0, reads);
    }

    @Test public void ownFinishInTheNotificationNeverRings() throws Exception {
        cache(session("running", 1490));
        assertTrue(waiting());
        assertTrue(Focus.recordCommand(c, new Intent().putExtra("operation", "finish").putExtra("id", "f1").putExtra("version", 3L)));
        assertFalse(waiting());
        pass(20000);
        due();
        assertNull(rung());
    }

    @Test public void changesOnAnotherDeviceAreCheckedBeforeRinging() throws Exception {
        cache(session("running", 1490));
        pass(11000);
        record = session("finished", 700);
        due();
        assertNull("Finished early elsewhere", rung());
        assertFalse(waiting());

        cache(session("running", 1490));
        pass(11000);
        record = session("running", 1200);
        due();
        assertNull("Resumed elsewhere, five minutes left", rung());
        assertTrue(waiting());
        assertNotNull(alarms.peekNextScheduledAlarm());
        pass(301000);
        record = session("finished", 1500);
        cache(null); // Another open page closed it on time.
        due();
        assertNotNull(rung());
    }

    @Test public void aLastSecondOnTheWebsiteDoesNotRingTwice() throws Exception {
        cache(session("running", 1490));
        pass(10000);
        record = session("running", 1499);
        due();
        assertNull("One second is left on the website", rung());
        assertTrue(waiting());
        pass(1000);
        record = session("running", 1500);
        due();
        assertNotNull(rung());
        nm.cancel(FocusAlert.NOTICE);
        cache(session("running", 1500)); // The read that follows the announcement.
        due();
        assertNull(rung());
        assertFalse(waiting());
    }

    @Test public void withoutNetworkThePhoneStillRings() throws Exception {
        cache(session("running", 1490));
        pass(11000);
        due();
        assertNotNull(rung());
        assertEquals(1, reads);
    }

    @Test public void openPageAnnouncesItItself() throws Exception {
        cache(session("running", 1490));
        TodaySurfaces.entered();
        pass(12000);
        due();
        assertNull(rung());
        assertFalse(waiting());
        cache(session("running", 1490));
        pass(12000);
        TodaySurfaces.leaving(c); // Left just after the page had shown it.
        due();
        assertNull(rung());
        assertEquals(0, reads);
    }

    @Test public void signingOutAndTurningNoticesOffStopTheAlarm() throws Exception {
        cache(session("running", 1490));
        pass(11000);
        due();
        assertNotNull(rung());
        TodaySurfaces.signedOut(c);
        assertNull("The todo text must not stay visible", rung());
        TodayData.prefs(c).edit().putBoolean(TodayData.SIGNED_OUT, false).commit();
        cache(session("running", 1400));
        assertTrue(waiting());
        TodaySurfaces.signedOut(c);
        assertFalse(waiting());
        assertNull(alarms.peekNextScheduledAlarm());
        TodayData.prefs(c).edit().putBoolean(TodayData.SIGNED_OUT, false).putBoolean("enabled", false).commit();
        cache(session("running", 0));
        assertFalse(waiting());
        assertNull(alarms.peekNextScheduledAlarm());
    }
}
