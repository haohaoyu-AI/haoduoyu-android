package xyz.haoduoyu.personal.pwa;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.media.AudioAttributes;
import android.media.AudioManager;
import android.os.Looper;
import android.os.VibrationAttributes;
import android.os.Vibrator;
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

    private final AudioManager audio = app.getSystemService(AudioManager.class);
    private final Vibrator motor = app.getSystemService(Vibrator.class);

    private void waitSeconds(int seconds) {
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(seconds));
    }

    private Notification notice() {
        return shadowOf(manager).getNotification(LectureInterruption.NOTICE);
    }

    private void assertPersistentNotice() {
        Notification notice = notice();
        assertNotNull(notice);
        assertEquals("长录音已暂停", notice.extras.getString(Notification.EXTRA_TITLE));
        assertEquals(open, notice.contentIntent);
        assertTrue((notice.flags & Notification.FLAG_ONGOING_EVENT) != 0);
        assertEquals(0, notice.flags & Notification.FLAG_AUTO_CANCEL);
        assertEquals(Notification.VISIBILITY_PUBLIC, notice.visibility);
        assertTrue(alert.message().startsWith("录音已暂停。"));
    }

    @Test public void threeMinuteCallCannotUseUpAnyOfTheThreeReminders() {
        shadowOf(manager).setNotificationsEnabled(true);
        audio.setMode(AudioManager.MODE_RINGTONE);
        alert.start("通话打断了录音。");
        assertPersistentNotice();
        audio.setMode(AudioManager.MODE_IN_CALL);
        waitSeconds(180);
        assertPersistentNotice();
        assertNull(shadowOf(motor).getVibrationAttributesFromLastVibration());
        audio.setMode(AudioManager.MODE_NORMAL);
        waitSeconds(3);
        for (int count = 0; count < 3; count++) {
            assertPersistentNotice();
            assertTrue(shadowOf(motor).isVibrating());
            waitSeconds(59);
            assertFalse(shadowOf(motor).isVibrating());
            waitSeconds(1);
        }
        assertFalse(shadowOf(motor).isVibrating());
        assertPersistentNotice();
        alert.cancel();
        assertNull(notice());
        assertEquals("", alert.message());
    }

    @Test public void silentModeUsesOneIndependentVibrationWithoutPolicyBypass() {
        shadowOf(manager).setNotificationsEnabled(true);
        audio.setRingerMode(AudioManager.RINGER_MODE_SILENT);
        alert.start("麦克风被占用。");
        assertPersistentNotice();
        NotificationChannel channel = manager.getNotificationChannel(LectureInterruption.CHANNEL);
        assertEquals(NotificationManager.IMPORTANCE_HIGH, channel.getImportance());
        assertFalse(channel.shouldVibrate());
        assertNull(channel.getSound());
        VibrationAttributes attributes = (VibrationAttributes) shadowOf(motor).getVibrationAttributesFromLastVibration();
        assertEquals(VibrationAttributes.USAGE_ALARM, attributes.getUsage());
        assertEquals(0, attributes.getFlags());
        assertEquals(-1, shadowOf(motor).getRepeat());
        alert.cancel();
        waitSeconds(60);
        assertFalse(shadowOf(motor).isVibrating());
        assertNull(notice());
    }

    @Test public void endingDuringVoipCallCancelsPendingCheck() {
        shadowOf(manager).setNotificationsEnabled(true);
        audio.setMode(AudioManager.MODE_IN_COMMUNICATION);
        alert.start("麦克风被占用。");
        assertPersistentNotice();
        waitSeconds(64);
        alert.cancel();
        audio.setMode(AudioManager.MODE_NORMAL);
        waitSeconds(180);
        assertNull(notice());
        assertNull(shadowOf(motor).getVibrationAttributesFromLastVibration());
    }

    @Test @Config(sdk = 28) public void olderPhonesAlsoVibrateWithoutNotifications() {
        shadowOf(manager).setNotificationsEnabled(false);
        alert.start("麦克风被占用。");
        assertNull(notice());
        AudioAttributes attributes = (AudioAttributes) shadowOf(motor).getAudioAttributesFromLastVibration();
        assertEquals(AudioAttributes.USAGE_ALARM, attributes.getUsage());
        assertArrayEquals(new long[]{0, 350, 180, 550}, shadowOf(motor).getPattern());
        alert.cancel();
    }
}
