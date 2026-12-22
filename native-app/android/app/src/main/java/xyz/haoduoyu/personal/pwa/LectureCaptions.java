package xyz.haoduoyu.personal.pwa;

import android.os.Handler;
import android.os.SystemClock;
import org.json.JSONObject;

/** Main thread, in memory only. Each recognition session belongs to one capture. */
final class LectureCaptions {
    // Keep the display window small. The saved draft is separate from the final transcript.
    private static final int LIMIT = 40000;
    private final StringBuilder draft = new StringBuilder();
    private boolean truncated;
    void restoreDraft(String text) {
        if (draft.length() == 0) draft.append(text, 0, Math.min(text.length(), LIMIT));
    }
    String draftText() {
        return draft.toString().trim() + (truncated ? "\n（初稿已截断）" : "");
    }
    private void appendDraft(String words) {
        String next = words.trim();
        if (next.isEmpty() || truncated) return;
        if (draft.length() + next.length() + 1 > LIMIT) { truncated = true; return; }
        if (draft.length() != 0) draft.append('\n');
        draft.append(next);
    }
    private String committed = "", partial = "";
    private boolean unavailable;
    private int attempts;
    private long reconnectAt, restoringUntil;
    private String lastWords = "";
    private LectureCapture attached;
    private PhonePreview preview;
    private Runnable onText;
    private boolean cooled;
    private long nextRecovery;
    void watch(Runnable callback) { if (attached != null) onText = callback; }

    void attach(LectureCapture active, Handler main) {
        if (attached != null || active.stop) return;
        long clock = SystemClock.elapsedRealtime();
        if (unavailable) {
            if (nextRecovery == 0 || clock < nextRecovery) return;
            retry();
            cooled = true;
            restoringUntil = clock + 3000;
        }
        if (clock < reconnectAt) return;
        attached = active;
        preview = new PhonePreview(active.store.app, main, event -> {
            if (attached != active) return;
            boolean disconnected = event.optBoolean("end");
            if (disconnected || event.optBoolean("stalled")) {
                if (disconnected) detach();
                if (active.stop) return;
                if (!PhonePreview.available(active.store.app) || attempts >= 2) {
                    // A temporary decoder failure gets one more chance on a foreground snapshot.
                    // Never start an unbounded restart loop in background noise.
                    nextRecovery = !cooled && PhonePreview.available(active.store.app)
                            ? SystemClock.elapsedRealtime() + 8000 : 0;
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
                if (!words.equals(lastWords)) cooled = false;
                lastWords = words;
                attempts = 0;
                reconnectAt = restoringUntil = 0;
                boolean changed = !words.equals(partial) || event.optBoolean("complete");
                update(words, event.optBoolean("complete"));
                if (changed && onText != null) onText.run();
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
        nextRecovery = 0;
        cooled = false;
    }

    void update(String words, boolean complete) {
        partial = words;
        if (complete) {
            appendDraft(words);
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
        onText = null;
        if (attached == null) return;
        PhonePreview sink = preview;
        preview = null;
        attached.preview = null;
        attached = null;
        if (!partial.isEmpty()) update(partial, true);
        if (sink != null) sink.stop();
    }
}
