package xyz.haoduoyu.personal.pwa;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.media.AudioAttributes;
import android.media.AudioManager;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.VibrationAttributes;
import android.os.VibrationEffect;
import android.os.Vibrator;
import xyz.haoduoyu.personal.R;

/** Main-thread reminder for unexpected pauses only. The recording timer stays silent. */
final class LectureInterruption {
    // Channel vibration is immutable once created. Earlier test builds enabled it on v1.
    static final String CHANNEL = "lecture-interrupted-v2";
    static final int NOTICE = 529;
    private static final long[] PATTERN = {0, 350, 180, 550};
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Context context;
    private final NotificationManager manager;
    private final AudioManager audio;
    private final PendingIntent open;
    private int remaining;
    private boolean waitingForCall;
    private String message = "";
    private final Runnable reminder = this::alert;

    LectureInterruption(Context context, PendingIntent open) {
        this.context = context;
        this.open = open;
        manager = context.getSystemService(NotificationManager.class);
        audio = context.getApplicationContext().getSystemService(AudioManager.class);
    }

    // No access to phone numbers, call history or contacts. Also covers VoIP.
    static boolean inCall(int mode) {
        return mode == AudioManager.MODE_IN_CALL || mode == AudioManager.MODE_IN_COMMUNICATION
                || (Build.VERSION.SDK_INT >= 33 && (mode == AudioManager.MODE_CALL_REDIRECT
                || mode == AudioManager.MODE_COMMUNICATION_REDIRECT));
    }

    String message() { return message; }

    void start(String reason) {
        main.removeCallbacks(reminder);
        message = "录音已暂停。" + reason;
        remaining = 3;
        waitingForCall = false;
        alert();
    }

    void cancel() {
        main.removeCallbacks(reminder);
        message = "";
        remaining = 0;
        manager.cancel(NOTICE);
    }

    private void alert() {
        if (remaining == 0) return;
        int mode = audio.getMode();
        if (inCall(mode) || mode == AudioManager.MODE_RINGTONE
                || (Build.VERSION.SDK_INT >= 30 && mode == AudioManager.MODE_CALL_SCREENING)) {
            // Show the pause immediately. Even a long call must leave all reminders available.
            if (!waitingForCall) post("通话打断了录音，挂断后点此返回继续。");
            waitingForCall = true;
            main.postDelayed(reminder, 3000);
            return;
        }
        waitingForCall = false;
        post("录音中断了，点此返回按「继续」。");
        vibrate();
        if (--remaining > 0) main.postDelayed(reminder, 60_000);
    }

    private void post(String text) {
        try {
            if (!manager.areNotificationsEnabled()) return;
            NotificationChannel channel = new NotificationChannel(CHANNEL, "长录音意外暂停",
                    NotificationManager.IMPORTANCE_HIGH);
            channel.setSound(null, null);
            channel.enableVibration(false);
            manager.createNotificationChannel(channel);
            manager.notify(NOTICE, new Notification.Builder(context, CHANNEL)
                    .setSmallIcon(R.drawable.ic_mic).setContentTitle("长录音已暂停")
                    .setContentText(text).setOngoing(true).setCategory(Notification.CATEGORY_ERROR)
                    .setVisibility(Notification.VISIBILITY_PUBLIC).setContentIntent(open).build());
        } catch (SecurityException ignored) { /* Notification permission can change during a call. */ }
    }

    private void vibrate() {
        // Independent of the ringer and POST_NOTIFICATIONS. Do not override system vibration policy.
        Vibrator vibrator = context.getSystemService(Vibrator.class);
        if (vibrator == null) return;
        VibrationEffect effect = VibrationEffect.createWaveform(PATTERN, -1);
        try {
            if (Build.VERSION.SDK_INT >= 33) {
                vibrator.vibrate(effect, new VibrationAttributes.Builder()
                        .setUsage(VibrationAttributes.USAGE_ALARM).build());
            } else {
                vibrator.vibrate(effect, new AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_ALARM).build());
            }
        } catch (SecurityException ignored) { /* Keep the visible reminder and pause state. */ }
    }
}
