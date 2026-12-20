package xyz.haoduoyu.personal.pwa;

import android.os.Handler;
import android.os.SystemClock;
import org.json.JSONObject;

/** Main thread, in memory only. Each recognition session belongs to one capture. */
final class LectureCaptions {
    private String committed = "", partial = "";
    private boolean unavailable;
    private int attempts;
    private long reconnectAt, restoringUntil;
    private String lastWords = "";
    private LectureCapture attached;
    private PhonePreview preview;

    void attach(LectureCapture active, Handler main) {
        if (attached != null || active.stop || unavailable || SystemClock.elapsedRealtime() < reconnectAt) return;
        attached = active;
        preview = new PhonePreview(active.store.app, main, event -> {
            if (attached != active) return;
            boolean disconnected = event.optBoolean("end");
            if (disconnected || event.optBoolean("stalled")) {
                if (disconnected) detach();
                if (active.stop) return;
                if (!PhonePreview.available(active.store.app) || attempts >= 2) {
                    unavailable = true;
                    detach();
                    return;
                }
                attempts++;
                // A responsive decoder resets in place. A dead one can only
                // reattach from the next foreground, account-checked snapshot.
                long now = SystemClock.elapsedRealtime();
                reconnectAt = disconnected ? now + attempts * 1000L : 0;
                restoringUntil = now + 3000;
                if (!partial.isEmpty()) update(partial, true);
            } else {
                String words = event.optString("text");
                if (attempts > 0 && words.equals(lastWords)) return;
                lastWords = words;
                attempts = 0;
                reconnectAt = restoringUntil = 0;
                update(words, event.optBoolean("complete"));
            }
        }, true);
        active.preview = new Frames(preview);
        preview.start(active.id);
    }

    // A non-blocking mic read can produce very small buffers. Batch on the
    // capture thread so the 256-slot queue always covers 16s of model startup.
    static final class Frames implements LectureCapture.Preview {
        private final PhonePreview sink;
        private final byte[] frame = new byte[LectureCapture.RATE * 2 * LectureCapture.FRAME_MS / 1000];
        private int filled;

        Frames(PhonePreview sink) { this.sink = sink; }

        @Override public void offer(String id, byte[] pcm, int count) {
            for (int i = 0; i < count;) {
                int n = Math.min(frame.length - filled, count - i);
                System.arraycopy(pcm, i, frame, filled, n);
                filled += n;
                i += n;
                if (filled == frame.length) {
                    sink.offer(id, frame, filled);
                    filled = 0;
                }
            }
        }
    }

    void retry() {
        attempts = 0;
        reconnectAt = restoringUntil = 0;
        unavailable = false;
    }

    void update(String words, boolean complete) {
        partial = words;
        if (complete) {
            String text = text();
            committed = text.substring(Math.max(0, text.length() - 1200));
            partial = "";
        }
    }

    String text() {
        return committed.isEmpty() || partial.isEmpty() ? committed + partial : committed + "\n" + partial;
    }

    JSONObject snapshot() {
        return LectureStore.obj("text", text(), "unavailable", unavailable,
                "recovering", !unavailable && SystemClock.elapsedRealtime() < restoringUntil);
    }

    void detach() {
        if (attached == null) return;
        PhonePreview sink = preview;
        preview = null;
        attached.preview = null;
        attached = null;
        if (!partial.isEmpty()) update(partial, true);
        if (sink != null) sink.stop();
    }
}
