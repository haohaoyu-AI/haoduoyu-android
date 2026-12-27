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
    private static final String TRUNCATED = "\n（初稿已截断）";
    private final StringBuilder draft = new StringBuilder();
    private boolean truncated;
    void restoreDraft(String text) {
        if (draft.length() != 0) return;
        boolean marked = text.endsWith(TRUNCATED);
        appendDraft(marked ? text.substring(0, text.length() - TRUNCATED.length()) : text);
        truncated |= marked;
        committed = window(draft.toString());
    }
    String draftText() {
        return draft.toString().trim() + (truncated ? TRUNCATED : "");
    }
    private void appendDraft(String words) {
        String next = words.trim();
        if (next.isEmpty() || truncated) return;
        int room = LIMIT - draft.length() - (draft.length() == 0 ? 0 : 1);
        if (next.length() > room) {
            truncated = true;
            if (room <= 0) return;
            if (Character.isLowSurrogate(next.charAt(room))) room--;
            if (room == 0) return;
            next = next.substring(0, room);
        }
        if (draft.length() != 0) draft.append('\n');
        draft.append(next);
    }
    // Binding loads a model. Budget failures until we get new words or an explicit retry.
    static final long[] REOPEN = {1000, 3000, 10000, 30000, 60000};
    private static final int SAVE_AFTER = 3;
    private String committed = "", partial = "";
    private boolean unavailable, ready, reloadOnReturn;
    private int failures, generation;
    private long reconnectAt, restoringUntil;
    private CaptionSignal signal = new CaptionSignal();
    private LectureCapture take;
    private Handler main;
    private Runnable reopen;
    private PhonePreview preview, buffering;
    private Runnable onText;
    void watch(Runnable callback) {
        if (callback == null || take != null || cloud != null) onText = callback;
        if (callback == null) {
            cancelReopen();
            discardBuffer();
        } else scheduleReopen();
    }

    private void notifyPage() {
        if (onText == null) return;
        try { onText.run(); }
        catch (RuntimeException gone) { watch(null); }
    }

    private void cancelReopen() {
        if (reopen != null) main.removeCallbacks(reopen);
        reopen = null;
    }

    private void discardBuffer() {
        if (buffering == null) return;
        take.preview = null;
        buffering.stop();
        buffering = null;
    }

    // One delayed attempt, independent of the WebView snapshot timer. Leaving the
    // screen cancels it, but an already running local decoder keeps working.
    private void scheduleReopen() {
        if (onText == null || take == null || take.stop || unavailable || reopen != null) return;
        if (preview != null && !reloadOnReturn) return;
        LectureCapture active = take;
        reopen = () -> {
            reopen = null;
            if (active != take || active.stop || onText == null) return;
            if (reloadOnReturn) {
                reloadOnReturn = false;
                if (signal.resets() < CaptionSignal.MAX_RESETS) return;
                release();
                restoringUntil = SystemClock.elapsedRealtime() + 3000;
            }
            attach(active, main);
        };
        main.postDelayed(reopen, Math.max(0, reconnectAt - SystemClock.elapsedRealtime()));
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
        known = Math.min(known, words.length());
        if (known < words.length() && known > 0 && Character.isLowSurrogate(words.charAt(known))) known--;
        // A partial can end in the middle of an English word revised by the final.
        while (known > 0 && known < words.length() && latin(words.charAt(known - 1)) && latin(words.charAt(known))) known--;
        return words.substring(known).trim();
    }

    private static boolean latin(char ch) {
        return (ch >= 'a' && ch <= 'z') || (ch >= 'A' && ch <= 'Z');
    }

    // A long, continuously growing partial is evidence too. Waiting for three
    // *final* sentences can leave a frozen website covering up all local progress.
    private static final int FROZEN_SECONDS = 30;
    private Runnable firstWordTimeout;
    private void cancelFirstWordTimeout() {
        if (firstWordTimeout != null) main.removeCallbacks(firstWordTimeout);
        firstWordTimeout = null;
    }
    private long news, firstChange;
    private int changes;
    private void localProgress(long until) {
        if (cloud == null || settling || cloud.closed() || until <= news) return;
        if (++changes == 1) {
            firstChange = until;
            // Acknowledging audio is not a first word. Start the one-shot wait
            // only when there is local text to keep, even if it is just one line.
            if (!shown) {
                firstWordTimeout = cloud::close;
                main.postDelayed(firstWordTimeout, FROZEN_SECONDS * 1000L);
            }
        }
        if (changes >= 3 && until - firstChange >= FROZEN_SECONDS * LectureCapture.RATE) cloud.close();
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
        discardBuffer();
        lender = active;
        cloud = tap;
        shown = false;
        cloudPartial = "";
        nextLine = 0;
        changes = 0;
        covered = news = 0;
        // Begin a new sentence at the same sample, so that either side can stand in for the other.
        settling = preview != null;
        if (settling) preview.cut(tap::base);
        active.cloud = tap;
    }

    void cloudWords(CloudTap from, int first, List<String> lines, String tail, long heard) {
        if (from == null || cloud != from || from.closed() || first < 0) return;
        // A cumulative packet can repeat every final and still carry a newer tail.
        long end = (long) first + lines.size();
        if (end < nextLine || heard < covered) return;
        String next = tail.trim();
        // Several updates may share an audio chunk. With identical final and
        // sample positions, only a strict extension proves this tail is newer.
        if (first < nextLine && end == nextLine && heard == covered
                && (next.length() <= cloudPartial.length() || !next.startsWith(cloudPartial))) return;
        boolean advanced = false;
        for (int i = 0; i < lines.size(); i++) {
            if (first + i < nextLine) continue;
            nextLine = first + i + 1;
            String line = lines.get(i).trim();
            if (line.isEmpty()) continue;
            advanced = true;
            if (settling) held.add(line); else commit(line);
        }
        if (!advanced && (next.isEmpty() || next.equals(cloudPartial)
                || (heard == covered && cloudPartial.startsWith(next)))) return;
        if (!shown) cancelFirstWordTimeout();
        shown = true;
        cloudPartial = next;
        covered = Math.max(covered, heard);
        news = Math.max(0, cloud.base()) + cloud.taken();
        changes = 0;
        long limit = heardUpTo();
        spare.removeIf(one -> one.after(limit).isEmpty());
        notifyPage();
    }

    // Never beyond the sound that was handed over, whatever the page says.
    private long heardUpTo() { return Math.max(0, cloud.base()) + Math.min(covered, cloud.taken()); }

    /** One end for every cause. This phone's recognizer is what the owner sees again at once. */
    void endCloud(CloudTap ending, long heard) {
        if (ending == null || cloud != ending) return;
        cancelFirstWordTimeout();
        ending.close();
        if (lender.cloud == ending) lender.cloud = null;
        lender = null;
        covered = Math.max(covered, heard);
        long limit = heardUpTo();
        boolean early = settling;
        if (!shown) {
            // The website never answered. This phone's words were on screen all along.
            if (early && !preview.uncut()) settle();
            settling = false;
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
                if (preview != null) preview.skipCovered(limit);
            }
        }
        spare.clear();
        cloud = null;
        shown = false;
        cloudPartial = "";
        notifyPage();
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
        else spare.add(new Spare(words, start, marks));
    }

    void attach(LectureCapture active, Handler main) {
        if (active.stop || (take != null && take != active)) return;
        take = active;
        this.main = main;
        if (preview != null) {
            // The capture thread drops a failed consumer without touching the encoder.
            if (active.preview == null) preview.stop();
            return;
        }
        if (unavailable) return;
        long now = SystemClock.elapsedRealtime();
        if (now < reconnectAt) { scheduleReopen(); return; }
        cancelReopen();
        if (failures >= SAVE_AFTER && saving(active.store.app)) {
            discardBuffer();
            unavailable = true;
            notifyPage();
            return;
        }
        ready = false;
        if (buffering != null && buffering.discarded()) discardBuffer();
        try {
            if (buffering != null) {
                preview = buffering;
                buffering = null;
            } else {
                preview = createPreview(active);
                active.preview = new Frames(preview);
            }
            preview.start(active.id);
        } catch (RuntimeException failedSetup) {
            // LectureService also calls this before its AAC thread starts.
            release();
            unavailable = true;
            notifyPage();
        }
    }

    private PhonePreview createPreview(LectureCapture active) {
        int attempt = ++generation;
        return new PhonePreview(active.store.app, main, event -> {
            if (take == active && preview != null && generation == attempt) receive(active, event);
        }, signal);
    }

    private static boolean saving(Context context) {
        try {
            PowerManager power = context.getSystemService(PowerManager.class);
            return power != null && power.isPowerSaveMode();
        } catch (RuntimeException unknown) { return true; }
    }

    private void receive(LectureCapture active, JSONObject event) {
        long now = SystemClock.elapsedRealtime();
        if (event.optBoolean("end")) {
            PhonePreview ended = preview;
            release();
            if (active.stop) return;
            failures++;
            unavailable = failures > REOPEN.length || !PhonePreview.available(active.store.app)
                    || (failures >= SAVE_AFTER && saving(active.store.app));
            if (!unavailable) {
                // Only bridge the first one-second gap, locally and in memory.
                if (failures == 1 && onText != null && cloud == null && ended.canCatchUp()) {
                    buffering = createPreview(active);
                    buffering.catchUpFrom(ended);
                    active.preview = new Frames(buffering);
                }
                reconnectAt = now + REOPEN[failures - 1];
                scheduleReopen();
            }
            notifyPage();
        } else if (event.optBoolean("ready")) {
            ready = true;
            if (failures > 0) notifyPage();
        } else if (event.optBoolean("cut")) {
            settle();
        } else if (event.optBoolean("stalled")) {
            // A responsive decoder resets in place. Words already shown stay in the draft.
            if (!partial.isEmpty()) finish(partial, partialStart);
            restoringUntil = now + 3000;
            // On the last attempt reload once if visible. The signal budget follows
            // the recording across binds, so even a noisy room cannot loop here.
            if (signal.resets() == CaptionSignal.MAX_RESETS && !active.stop) {
                reconnectAt = now + REOPEN[0];
                if (onText == null) reloadOnReturn = true;
                else {
                    release();
                    scheduleReopen();
                }
            }
            notifyPage();
        } else {
            String words = event.optString("text");
            boolean complete = event.optBoolean("complete");
            if (words.isEmpty()) {
                // An empty endpoint still closes the sentence. Otherwise the next
                // partial silently replaces the words that were already on screen.
                if (complete && !partial.isEmpty()) finish(partial, partialStart);
                return;
            }
            if (reloadOnReturn) {
                reloadOnReturn = false;
                cancelReopen();
            }
            failures = 0;
            reconnectAt = restoringUntil = 0;
            partialStart = event.optLong("start");
            if (partial.isEmpty()) marks = new ArrayList<>();
            if (!words.equals(partial)) marks.add(new long[]{event.optLong("until"), words.length()});
            if (complete) finish(words, partialStart); else partial = words;
            localProgress(event.optLong("until"));
            // Words that are not on screen do not need a refresh.
            if (!shown || settling) notifyPage();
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
        cancelReopen();
        discardBuffer();
        release();
        signal = new CaptionSignal();
        failures = 0;
        reconnectAt = 0;
        restoringUntil = take != null ? SystemClock.elapsedRealtime() + 3000 : 0;
        unavailable = false;
    }

    void update(String words, boolean complete) {
        partial = complete ? "" : words;
        if (complete) commit(words);
    }

    private void commit(String words) {
        appendDraft(words);
        committed = window(join(committed, words));
    }

    private static String window(String text) {
        int from = Math.max(0, text.length() - 1200);
        if (from > 0 && Character.isLowSurrogate(text.charAt(from))) from++;
        return text.substring(from);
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
                "unheard", !shown && !unavailable && (signal.resets() >= 2 || (!ready && failures >= SAVE_AFTER)));
    }

    void detach() {
        watch(null);
        endCloud(cloud, -1);
        release();
        take = null;
        main = null;
    }

    /** Let go of this phone's recognizer alone. The website may still be listening. */
    private void release() {
        if (preview == null) return;
        reloadOnReturn = false;
        cancelReopen();
        PhonePreview sink = preview;
        preview = null;
        ready = false;
        take.preview = null;
        settle();
        if (!partial.isEmpty()) finish(partial, partialStart);
        sink.stop();
    }
}
