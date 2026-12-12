package xyz.haoduoyu.personal.pwa;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.os.Looper;
import java.time.Duration;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.LooperMode;
import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 35)
@LooperMode(LooperMode.Mode.PAUSED)
public class LectureInterruptionTest {
    private final Context app = RuntimeEnvironment.getApplication();
    private final NotificationManager manager = app.getSystemService(NotificationManager.class);
    private final PendingIntent open = PendingIntent.getActivity(app, 528,
            new Intent(app, PwaShellActivity.class).setAction(LectureService.OPEN), PendingIntent.FLAG_IMMUTABLE);
    private final LectureInterruption alert = new LectureInterruption(app, open);

    @Test public void separateVibratingAlertRepeatsOnlyTwice() {
        shadowOf(manager).setNotificationsEnabled(true);
        alert.start();
        NotificationChannel channel = manager.getNotificationChannel(LectureInterruption.CHANNEL);
        assertEquals(NotificationManager.IMPORTANCE_HIGH, channel.getImportance());
        assertTrue(channel.shouldVibrate());
        assertArrayEquals(new long[]{0, 350, 180, 550}, channel.getVibrationPattern());
        assertNull(channel.getSound());
        for (int count = 0; count < 3; count++) {
            Notification notice = shadowOf(manager).getNotification(LectureInterruption.NOTICE);
            assertNotNull(notice);
            assertEquals("长录音已暂停", notice.extras.getString(Notification.EXTRA_TITLE));
            assertEquals(open, notice.contentIntent);
            manager.cancel(LectureInterruption.NOTICE);
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(59));
            assertNull(shadowOf(manager).getNotification(LectureInterruption.NOTICE));
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(1));
        }
        assertNull(shadowOf(manager).getNotification(LectureInterruption.NOTICE));
    }

    @Test public void resumeOrFinishCancelsFutureAlerts() {
        shadowOf(manager).setNotificationsEnabled(true);
        alert.start();
        alert.cancel();
        assertNull(shadowOf(manager).getNotification(LectureInterruption.NOTICE));
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMinutes(3));
        assertNull(shadowOf(manager).getNotification(LectureInterruption.NOTICE));
    }
}
