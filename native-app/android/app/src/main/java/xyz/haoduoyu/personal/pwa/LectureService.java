package xyz.haoduoyu.personal.pwa;

import android.app.*;
import android.content.*;
import android.content.pm.ServiceInfo;
import android.os.*;
import java.io.IOException;
import java.util.Locale;
import org.json.JSONObject;
import xyz.haoduoyu.personal.R;

/** Only a visible activity may initiate recording. Never reopen a microphone on process restart. */
public final class LectureService extends Service {
    static final String OPEN = "xyz.haoduoyu.personal.LECTURE";
    static final String CHANNEL = "lecture-recording";
    private static final int NOTICE = 528;
    private static LectureService live;
    private final Handler main = new Handler(Looper.getMainLooper());
    private LectureStore store;
    private String id;
    private LectureCapture capture;
    private LectureCaptions captions;

    // Only the resumed, owner-bound document can receive live text.
    static JSONObject captions(String id, Runnable onText) {
        if (!owns(id)) return null;
        if (live.capture != null) live.captions.attach(live.capture, live.main);
        live.captions.watch(onText);
        return live.captions.snapshot();
    }

    static JSONObject currentText(String id) {
        return recording(id) ? live.captions.snapshot() : null;
    }

    static void retryCaptions(String id) {
        if (recording(id)) live.captions.retry();
    }

    // Locking the screen disconnects the WebView listener, not the local decoder.
    static void leaveScreen() {
        if (live != null) live.captions.watch(null);
    }

    static void hideCaptions() {
        if (live != null) live.captions.detach();
    }

    private LectureInterruption interruption;
    private boolean finishing, warned;
    private long began;

    static boolean running() { return live != null; }
    static boolean interrupted() {
        return live != null && live.interruption != null && !live.interruption.message().isEmpty();
    }
    static boolean owns(String id) { return live != null && id.equals(live.id); }
    static boolean recording(String id) { return owns(id) && live.capture != null; }
    static long elapsed(String id, long saved) { return recording(id) ? Math.max(saved, live.capture.elapsed) : saved; }
    static int level(String id) { return recording(id) ? live.capture.level : 0; }
    static String warning(String id) {
        if (!recording(id)) return owns(id) && interrupted() ? live.interruption.message() : "";
        if (live.capture.last) return "暂停次数较多，下一次暂停或几分钟后将自动结束。";
        if (live.capture.elapsed >= LectureStore.LIMIT - 300000) return "快满 3 小时了，录满会自动结束并整理。";
        return "";
    }

    static void start(Context context, String id) {
        if (owns(id)) { live.begin(); return; }
        if (!running()) context.startForegroundService(new Intent(context, LectureService.class).putExtra("id", id));
    }

    static void control(LectureStore store, String id, boolean finish) throws IOException {
        if (finish) store.update(id, "finishing", true);
        if (owns(id)) {
            live.finishing |= finish;
            if (live.capture != null) live.capture.stop = true;
            else if (finish) live.complete();
        } else if (finish) {
            store.recover(id);
            if (!running()) store.app.getSystemService(NotificationManager.class).cancel(LectureInterruption.NOTICE);
        }
    }

    @Override public IBinder onBind(Intent intent) { return null; }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        if (live != null) return START_NOT_STICKY;
        store = new LectureStore(this);
        id = intent == null ? "" : intent.getStringExtra("id");
        JSONObject row = id != null && LectureStore.valid(id) ? store.read(id) : null;
        if (!store.owns(row) || row.optBoolean("ended")) { stopSelf(); return START_NOT_STICKY; }
        NotificationManager manager = getSystemService(NotificationManager.class);
        NotificationChannel channel = new NotificationChannel(CHANNEL, "长录音", NotificationManager.IMPORTANCE_LOW);
        channel.setLockscreenVisibility(Notification.VISIBILITY_PUBLIC);
        manager.createNotificationChannel(channel);
        captions = new LectureCaptions();
        captions.restoreDraft(row.optString("captionDraft"));
        live = this;
        try {
            interruption = new LectureInterruption(this, openLecture());
            Notification notice = notification("正在准备录音", false);
            if (Build.VERSION.SDK_INT >= 30) startForeground(NOTICE, notice, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE);
            else startForeground(NOTICE, notice);
            begin();
        } catch (RuntimeException denied) { shutdown(); }
        return START_NOT_STICKY;
    }

    private void begin() {
        if (capture != null || finishing || !store.owns(store.read(id))) return;
        interruption.cancel();
        try {
            store.recover(id);
            if (store.read(id).optBoolean("ended")) { shutdown(); return; }
            store.update(id, "tip", "");
        } catch (IOException e) { shutdown(); return; }
        capture = new LectureCapture(store, id);
        captions.retry();
        captions.attach(capture, main);
        began = System.currentTimeMillis() - capture.elapsed;
        LectureCapture active = capture;
        new Thread(() -> {
            try { active.run(); }
            finally { main.post(() -> stopped(active)); }
        }, "lecture-aac").start();
        tick.run();
    }

    private final Runnable tick = new Runnable() {
        @Override public void run() {
            if (live != LectureService.this || capture == null) return;
            String alert = warning(id);
            if (!alert.isEmpty() && !warned) {
                warned = true;
                Vibrator vibrator = getSystemService(Vibrator.class);
                if (vibrator != null) vibrator.vibrate(VibrationEffect.createOneShot(250, VibrationEffect.DEFAULT_AMPLITUDE));
            }
            getSystemService(NotificationManager.class).notify(NOTICE, notification(
                    alert.isEmpty() ? "长录音进行中" : "即将自动结束录音", true));
            main.postDelayed(this, 5000);
        }
    };

    private PendingIntent openLecture() {
        return PendingIntent.getActivity(this, NOTICE, new Intent(this, PwaShellActivity.class)
                .setAction(OPEN).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP),
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }

    private Notification notification(String title, boolean active) {
        Notification.Builder builder = new Notification.Builder(this, CHANNEL).setSmallIcon(R.drawable.ic_mic)
                .setContentTitle(title).setContentText("点此返回录音").setOngoing(true).setOnlyAlertOnce(true)
                .setVisibility(Notification.VISIBILITY_PUBLIC).setContentIntent(openLecture()).setShowWhen(active)
                .setUsesChronometer(active).setWhen(active ? began : System.currentTimeMillis());
        if (Build.VERSION.SDK_INT >= 31) builder.setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE);
        return builder.build();
    }

    private void stopped(LectureCapture active) {
        main.removeCallbacks(tick);
        captions.detach();
        capture = null;
        if (live != this) return;
        try {
            JSONObject row = store.read(id);
            if (!store.owns(row)) { shutdown(); return; }
            // Seal the audio first. A draft must never prevent completing the recording.
            String draft = captions.draftText();
            if (!draft.isEmpty()) {
                try { store.update(id, "captionDraft", draft); }
                catch (IOException ignored) { /* Original audio remains authoritative. */ }
            }
            if (finishing || row.optBoolean("finishing") || LectureStore.full(row)) { complete(); return; }
            if (!active.reason.isEmpty()) interruption.start(active.reason);
            long sec = row.optLong("saved") / 1000;
            String clock = String.format(Locale.ROOT, " %02d:%02d:%02d", sec / 3600, sec / 60 % 60, sec % 60);
            getSystemService(NotificationManager.class).notify(NOTICE,
                    notification("录音已暂停" + clock, false));
            store.update(id, "tip", active.reason.isEmpty() ? "课间休息，点继续接着录。" : interruption.message(),
                    "paused_at", System.currentTimeMillis());
        } catch (IOException e) {
            // A full disk must not dismiss an interruption alert or leave the timer running.
            if (active.reason.isEmpty()) interruption.start("请检查手机可用空间。");
        }
    }

    private void complete() {
        try {
            if (store.tail(id).exists() || store.audio(id, store.read(id).optJSONArray("files").length() + 1).exists())
                store.recover(id);
            if (!store.read(id).optBoolean("ended")) store.end(id);
        } catch (IOException e) { /* The durable finish intent is replayed on next open. */ }
        shutdown();
    }

    static void freeze() {
        if (live == null) return;
        hideCaptions();
        if (live.capture != null) live.capture.stop = true;
        else live.shutdown();
    }

    private void shutdown() {
        main.removeCallbacks(tick);
        if (interruption != null) interruption.cancel();
        live = null;
        stopForeground(STOP_FOREGROUND_REMOVE);
        stopSelf();
    }

    @Override public void onDestroy() {
        if (captions != null) captions.detach();
        main.removeCallbacks(tick);
        if (capture != null) capture.stop = true;
        if (live == this) {
            interruption.cancel();
            live = null;
        }
        super.onDestroy();
    }
}
