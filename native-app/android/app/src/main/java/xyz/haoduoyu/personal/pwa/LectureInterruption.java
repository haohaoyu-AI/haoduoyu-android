package xyz.haoduoyu.personal.pwa;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.os.VibrationEffect;
import android.os.Vibrator;
import xyz.haoduoyu.personal.R;

/** Main-thread reminder for unexpected pauses only. The recording timer stays silent. */
final class LectureInterruption {
    static final String CHANNEL = "lecture-interrupted";
    static final int NOTICE = 529;
    private static final long[] PATTERN = {0, 350, 180, 550};
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Context context;
    private final NotificationManager manager;
    private final PendingIntent open;
    private int remaining;
    private final Runnable reminder = this::alert;

    LectureInterruption(Context context, PendingIntent open) {
        this.context = context;
        this.open = open;
        manager = context.getSystemService(NotificationManager.class);
    }

    void start() {
        main.removeCallbacks(reminder);
        remaining = 3;
        alert();
    }

    void cancel() {
        main.removeCallbacks(reminder);
        manager.cancel(NOTICE);
    }

    private void alert() {
        if (--remaining > 0) main.postDelayed(reminder, 60_000);
        try {
            if (manager.areNotificationsEnabled()) {
                NotificationChannel channel = new NotificationChannel(CHANNEL, "长录音意外暂停",
                        NotificationManager.IMPORTANCE_HIGH);
                channel.setSound(null, null);
                channel.setVibrationPattern(PATTERN);
                manager.createNotificationChannel(channel);
                manager.notify(NOTICE, new Notification.Builder(context, CHANNEL)
                        .setSmallIcon(R.drawable.ic_mic).setContentTitle("长录音已暂停")
                        .setContentText("录音中断了，点此返回后按「继续」接着录。")
                        .setVisibility(Notification.VISIBILITY_PUBLIC).setContentIntent(open)
                        .setAutoCancel(true).build());
                return;
            }
        } catch (SecurityException ignored) { /* The notification permission can change during a call. */ }
        // POST_NOTIFICATIONS is optional. The user can still feel the interruption.
        Vibrator vibrator = context.getSystemService(Vibrator.class);
        if (vibrator != null) vibrator.vibrate(VibrationEffect.createWaveform(PATTERN, -1));
    }
}
