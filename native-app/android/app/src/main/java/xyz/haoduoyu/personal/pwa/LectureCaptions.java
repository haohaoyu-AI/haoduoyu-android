package xyz.haoduoyu.personal.pwa;

import android.content.Context;
import android.os.Handler;
import android.os.PowerManager;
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
    // A decoder that ended is reopened only from a visible snapshot, never with the screen off.
    // Loading the model costs power, so the gap grows. It stays at five minutes until words return.
    static final long[] REOPEN = {1000, 3000, 10000, 30000, 60000, 120000, 300000};
    private static final int HIDE_AFTER = 3;
    private static final long HEALTHY = 60000;
    private String committed = "", partial = "";
    private boolean unavailable, ready, rebuilt;
    private int failures, resets;
    private long attachedAt, reconnectAt, restoringUntil;
    private String lastWords = "";
    private LectureCapture attached;
    private PhonePreview preview;
    private Runnable onText;
    void watch(Runnable callback) { if (attached != null) onText = callback; }

    void attach(LectureCapture active, Handler main) {
        if (attached != null || active.stop) return;
        long now = SystemClock.elapsedRealtime();
        if (now < reconnectAt) return;
        if (failures >= HIDE_AFTER && saving(active.store.app)) {
            // Battery saver: leave further attempts to the retry button.
            reconnectAt = now + REOPEN[REOPEN.length - 1];
            return;
        }
        attached = active;
        attachedAt = now;
        ready = false;
        preview = new PhonePreview(active.store.app, main, event -> receive(active, event), true);
        active.preview = new Frames(preview);
        preview.start(active.id);
    }

    private static boolean saving(Context context) {
        PowerManager power = context.getSystemService(PowerManager.class);
        return power != null && power.isPowerSaveMode();
    }

    private void receive(LectureCapture active, JSONObject event) {
        if (attached != active) return;
        long now = SystemClock.elapsedRealtime();
        if (event.optBoolean("end")) {
            boolean healthy = ready && now - attachedAt >= HEALTHY;
            detach();
            if (active.stop) return;
            failures = healthy ? 1 : failures + 1;
            boolean possible = PhonePreview.available(active.store.app);
            unavailable = !possible || failures >= HIDE_AFTER;
            reconnectAt = possible ? now + REOPEN[Math.min(failures, REOPEN.length) - 1] : Long.MAX_VALUE;
        } else if (event.optBoolean("ready")) {
            // It answers again. Silence from here on only means that nobody is speaking.
            ready = true;
            unavailable = false;
        } else if (event.optBoolean("stalled")) {
            // A responsive decoder resets in place. Words already shown stay in the draft.
            if (!partial.isEmpty()) update(partial, true);
            resets++;
            if (resets <= 2) restoringUntil = now + 3000;
            // One full reload in case the process itself is stuck. Without the page there is
            // nobody to reopen it, so a decoder that still answers is kept.
            if (resets >= 4 && !rebuilt && onText != null) {
                rebuilt = true;
                detach();
                reconnectAt = now + REOPEN[0];
            }
        } else {
            String words = event.optString("text");
            boolean complete = event.optBoolean("complete");
            // After a reset the same unfinished words are a frozen reply, not new speech.
            if (!complete && (resets > 0 || failures > 0) && words.equals(lastWords)) return;
            lastWords = words;
            failures = resets = 0;
            rebuilt = false;
            reconnectAt = restoringUntil = 0;
            boolean changed = !words.equals(partial) || complete;
            update(words, complete);
            if (changed && onText != null) onText.run();
        }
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

    /** The owner's own tap, or a new take: start over now, with a fresh decoder. */
    void retry() {
        detach();
        failures = resets = 0;
        reconnectAt = restoringUntil = 0;
        unavailable = rebuilt = false;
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
        // "unheard" offers a manual retry without calling the decoder broken: music, noise and
        // speech that is too far away all look the same from here.
        return LectureStore.obj("text", text(), "unavailable", unavailable,
                "recovering", !unavailable && ((failures > 0 && !ready) || SystemClock.elapsedRealtime() < restoringUntil),
                "unheard", !unavailable && resets >= 2);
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
