package xyz.haoduoyu.personal.pwa;

import android.content.Context;
import android.os.Handler;
import android.os.PowerManager;
import android.os.SystemClock;
import java.util.ArrayList;
import java.util.List;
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
    void watch(Runnable callback) {
        if (callback == null || attached != null || cloud != null) onText = callback;
    }

    // While the website listens to the same sound, both sides write down the same sentences. Only
    // one of them is shown and saved. This phone's sentences wait in "spare" until it is clear
    // whether the website has heard them.
    private static final class Spare {
        final String text;
        final long start;
        final List<long[]> marks;
        Spare(String text, long start, List<long[]> marks) { this.text = text; this.start = start; this.marks = marks; }
        String after(long limit) { return LectureCaptions.after(limit, text, start, marks); }
    }
    // {position in the sound, characters written by then}, for the sentence in "partial".
    private List<long[]> marks = new ArrayList<>();
    // The website reports what it heard about a second late, and pauses give this phone a last word or two.
    private static final int OVERLAP = 2 * LectureCapture.RATE, DELAY = LectureCapture.RATE / 2;

    /** The part of a sentence of this phone that the website missed. Empty when that is next to nothing. */
    private static String after(long limit, String words, long start, List<long[]> marks) {
        if (start >= limit) return words;
        if (marks.isEmpty() || marks.get(marks.size() - 1)[0] - limit <= OVERLAP) return "";
        int known = 0;
        for (long[] mark : marks) if (mark[0] <= limit + DELAY) known = (int) mark[1];
        return words.substring(Math.min(known, words.length())).trim();
    }

    // The website shows words, then falls silent while this phone keeps hearing sentences.
    static final int FROZEN_SAMPLES = 30 * LectureCapture.RATE, FROZEN_SENTENCES = 3;
    private long news;
    private boolean frozen() {
        int count = 0;
        long first = 0, latest = 0;
        for (Spare one : spare) {
            if (one.start < news) continue;
            if (count++ == 0) first = one.start;
            latest = one.start;
        }
        return count >= FROZEN_SENTENCES && latest - first >= FROZEN_SAMPLES;
    }
    private final List<Spare> spare = new ArrayList<>();
    // Finished website lines, held back while this phone still works on sound from before the stream.
    private final List<String> held = new ArrayList<>();
    private LectureCapture lender;
    private CloudTap cloud;
    private boolean shown, settling;
    private String cloudPartial = "";
    private int nextLine;
    private long covered, partialStart;

    /** The website takes the sound from the next sample on. Nothing changes on screen yet. */
    void startCloud(LectureCapture active, CloudTap tap) {
        endCloud(cloud, -1);
        lender = active;
        cloud = tap;
        shown = false;
        cloudPartial = "";
        nextLine = 0;
        covered = 0;
        // Begin a new sentence at the same sample, so that either side can stand in for the other.
        settling = preview != null;
        if (settling) preview.cut(tap::base, false);
        active.cloud = tap;
    }

    void cloudWords(CloudTap from, int first, List<String> lines, String tail, long heard) {
        if (from == null || cloud != from) return;
        boolean words = !tail.trim().isEmpty();
        for (String line : lines) words |= !line.trim().isEmpty();
        if (!shown && !words) return;
        shown = true;
        for (int i = 0; i < lines.size(); i++) {
            if (first + i < nextLine) continue;
            nextLine = first + i + 1;
            String line = lines.get(i).trim();
            if (line.isEmpty()) continue;
            if (settling) held.add(line); else commit(line);
        }
        cloudPartial = tail.trim();
        covered = Math.max(covered, heard);
        if (words) news = Math.max(0, cloud.base()) + cloud.taken();
        long limit = heardUpTo();
        spare.removeIf(one -> one.after(limit).isEmpty());
        if (onText != null) onText.run();
    }

    // Never beyond the sound that was handed over, whatever the page says.
    private long heardUpTo() { return Math.max(0, cloud.base()) + Math.min(covered, cloud.taken()); }

    /** One end for every cause. This phone's recognizer is what the owner sees again at once. */
    void endCloud(CloudTap ending, long heard) {
        if (ending == null || cloud != ending) return;
        ending.close();
        if (lender.cloud == ending) lender.cloud = null;
        lender = null;
        covered = Math.max(covered, heard);
        long limit = heardUpTo();
        boolean early = settling;
        if (!shown) {
            // The website never answered. This phone's words were on screen all along.
            settling = false;
            if (early) preview.uncut();
            for (Spare one : spare) commit(one.text);
        } else {
            settle();
            if (!cloudPartial.isEmpty()) commit(cloudPartial);
            for (Spare one : spare) {
                String missed = one.after(limit);
                if (!missed.isEmpty()) commit(missed);
            }
            boolean known = partial.isEmpty() ? preview != null && preview.behind(limit) : partialStart < limit;
            if (early || known) {
                String missed = partial.isEmpty() ? "" : after(limit, partial, partialStart, marks);
                if (!missed.isEmpty()) commit(missed);
                partial = "";
                if (preview != null) preview.cut(() -> limit, true);
            }
        }
        spare.clear();
        cloud = null;
        shown = false;
        cloudPartial = "";
        if (onText != null) onText.run();
    }

    /** This phone is done with the sound from before the stream. Its words come first. */
    private void settle() {
        if (!settling) return;
        settling = false;
        if (!partial.isEmpty()) update(partial, true);
        for (String line : held) commit(line);
        held.clear();
    }

    /** A sentence finished by this phone. */
    private void finish(String words, long start) {
        partial = "";
        if (cloud == null || settling) commit(words);
        else {
            spare.add(new Spare(words, start, marks));
            // A closed tap ends the stream at its next turn, and this phone's words come back.
            if (shown && frozen()) cloud.close();
        }
    }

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
            release();
            if (active.stop) return;
            failures = healthy ? 1 : failures + 1;
            boolean possible = PhonePreview.available(active.store.app);
            unavailable = !possible || failures >= HIDE_AFTER;
            reconnectAt = possible ? now + REOPEN[Math.min(failures, REOPEN.length) - 1] : Long.MAX_VALUE;
        } else if (event.optBoolean("ready")) {
            // It answers again. Silence from here on only means that nobody is speaking.
            ready = true;
            unavailable = false;
        } else if (event.optBoolean("cut")) {
            settle();
        } else if (event.optBoolean("stalled")) {
            // A responsive decoder resets in place. Words already shown stay in the draft.
            if (!partial.isEmpty()) finish(partial, partialStart);
            resets++;
            if (resets <= 2) restoringUntil = now + 3000;
            // One full reload in case the process itself is stuck. Without the page there is
            // nobody to reopen it, so a decoder that still answers is kept.
            if (resets >= 4 && !rebuilt && onText != null) {
                rebuilt = true;
                release();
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
            partialStart = event.optLong("start");
            if (partial.isEmpty()) marks = new ArrayList<>();
            if (!words.equals(partial)) marks.add(new long[]{event.optLong("until"), words.length()});
            if (complete) finish(words, partialStart); else partial = words;
            // Words that are not on screen do not need a refresh.
            if (changed && onText != null && (!shown || settling)) onText.run();
        }
    }

    // A non-blocking mic read can produce very small buffers. Batch on the
    // capture thread so the 256-slot queue always covers 16s of model startup.
    static final class Frames implements LectureCapture.Preview {
        private final PhonePreview sink;
        private final byte[] frame = new byte[LectureCapture.RATE * 2 * LectureCapture.FRAME_MS / 1000];
        private int filled;
        private long start;

        Frames(PhonePreview sink) { this.sink = sink; }

        @Override public void offer(String id, byte[] pcm, int count, long at) {
            for (int i = 0; i < count;) {
                if (filled == 0) start = at + i / 2;
                int n = Math.min(frame.length - filled, count - i);
                System.arraycopy(pcm, i, frame, filled, n);
                filled += n;
                i += n;
                if (filled == frame.length) {
                    sink.offer(id, frame, filled, start);
                    filled = 0;
                }
            }
        }
    }

    /** The owner's own tap, or a new take: start over now, with a fresh decoder. */
    void retry() {
        release();
        failures = resets = 0;
        reconnectAt = restoringUntil = 0;
        unavailable = rebuilt = false;
    }

    void update(String words, boolean complete) {
        partial = complete ? "" : words;
        if (complete) commit(words);
    }

    private void commit(String words) {
        appendDraft(words);
        String text = join(committed, words);
        committed = text.substring(Math.max(0, text.length() - 1200));
    }

    private static String join(String text, String next) {
        return text.isEmpty() || next.isEmpty() ? text + next : text + "\n" + next;
    }

    String text() {
        String text = committed;
        if (settling || !shown) {
            for (Spare one : spare) text = join(text, one.text);
            text = join(text, partial);
        }
        for (String line : held) text = join(text, line);
        return join(text, cloudPartial);
    }

    JSONObject snapshot() {
        // "unheard" offers a manual retry without calling the decoder broken: music, noise and
        // speech that is too far away all look the same from here. While the website's words are on
        // screen, the state of this phone's recognizer does not matter.
        return LectureStore.obj("text", text(), "unavailable", unavailable && !shown,
                "recovering", !shown && !unavailable && ((failures > 0 && !ready) || SystemClock.elapsedRealtime() < restoringUntil),
                "unheard", !shown && !unavailable && resets >= 2);
    }

    void detach() {
        endCloud(cloud, -1);
        release();
    }

    /** Let go of this phone's recognizer alone. The website may still be listening. */
    private void release() {
        if (cloud == null) onText = null;
        if (attached == null) return;
        PhonePreview sink = preview;
        preview = null;
        attached.preview = null;
        attached = null;
        settle();
        if (!partial.isEmpty()) finish(partial, partialStart);
        if (sink != null) sink.stop();
    }
}
