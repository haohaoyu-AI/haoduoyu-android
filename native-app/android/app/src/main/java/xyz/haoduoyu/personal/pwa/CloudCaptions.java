package xyz.haoduoyu.personal.pwa;

import android.os.Handler;
import android.os.SystemClock;
import android.util.Base64;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Cloud captions, protocol 1, main thread only. The website has the switch (off by default), the
 * connection and the limits. This side lends it the sound being recorded and shows the words it
 * sends back. Until the current page sends "watch" nothing here runs. A failure ends the cloud
 * part alone: the recording and the phone's own recognizer carry on.
 */
final class CloudCaptions {
    static final int VERSION = 1;
    // At most this many pieces inside the page, and how long the page may leave them unanswered.
    static final int WAITING = 5, STALL_MS = 10000;
    // The page may have sent its last words just before it refused a piece.
    static final int LAST_WORDS_MS = 300;
    private static final int PUMP_MS = 100;

    interface Page {
        /** The signed-in owner of the page in front. Empty when nobody is bound or it is not in front. */
        String owner();
        void send(JSONObject event, Consumer<String> answer);
    }

    interface Recorder {
        /** {id, state}. The id is JSONObject.NULL when there is no take. */
        JSONObject take();
        /** False unless this very take is being recorded now. */
        boolean open(CloudTap tap);
        void words(CloudTap tap, int first, List<String> lines, String tail, long covered);
        void close(CloudTap tap, long covered);
    }

    private final Handler main;
    private final Page page;
    private final Recorder recorder;
    private boolean watching, refused;
    private String told = "";
    private CloudTap tap;
    private int waiting;
    private long answeredAt;

    CloudCaptions(Handler main, Page page, Recorder recorder) {
        this.main = main;
        this.page = page;
        this.recorder = recorder;
    }

    void command(JSONObject data) {
        if (data.optInt("v") != VERSION) return;
        try { handle(data); }
        catch (RuntimeException broken) { end("stalled"); }
    }

    private void handle(JSONObject data) {
        String action = data.optString("action");
        if ("watch".equals(action)) {
            watching = true;
            tell(true);
            return;
        }
        String owner = page.owner();
        if (!watching || owner.isEmpty() || !owner.equals(data.optString("pageOwner"))) return;
        if ("showing".equals(action)) { tell(true); return; }
        String id = data.optString("id"), stream = data.optString("stream");
        if ("start".equals(action)) { start(id, stream, data.optInt("sampleRate")); return; }
        if (tap == null || !tap.id.equals(id) || !tap.stream.equals(stream)) return;
        if ("text".equals(action)) {
            JSONArray sent = data.optJSONArray("final");
            List<String> lines = new ArrayList<>();
            for (int i = 0; sent != null && i < sent.length(); i++) lines.add(sent.optString(i));
            recorder.words(tap, data.optInt("from"), lines, data.optString("partial"), data.optLong("covered"));
        } else if ("stop".equals(action)) close(data.optLong("covered"));
    }

    private void start(String id, String stream, int rate) {
        CloudTap next = new CloudTap(id, stream);
        // Opening a new stream first ends the previous one, with what it had covered.
        if (rate != LectureCapture.RATE || !LectureStore.valid(stream) || !recorder.open(next)) {
            stopped(next, "refused");
            return;
        }
        main.removeCallbacks(pump);
        main.removeCallbacks(leave);
        tap = next;
        waiting = 0;
        refused = false;
        main.postDelayed(pump, PUMP_MS);
    }

    private final Runnable leave = () -> close(-1);

    private final Runnable pump = new Runnable() {
        @Override public void run() {
            CloudTap from = tap;
            if (from == null || refused) return;
            if (from.closed() || (waiting > 0 && SystemClock.elapsedRealtime() - answeredAt >= STALL_MS)) {
                end("stalled");
                return;
            }
            try {
                CloudTap.Chunk chunk;
                while (tap == from && waiting < WAITING && (chunk = from.poll()) != null) hand(from, chunk);
            } catch (RuntimeException broken) { end("stalled"); }
            if (tap == from) main.postDelayed(this, PUMP_MS);
        }
    };

    private void hand(CloudTap from, CloudTap.Chunk chunk) {
        JSONObject event = LectureStore.obj("v", VERSION, "event", "chunk", "id", from.id, "stream", from.stream,
                "seq", chunk.seq, "at", chunk.seq * CloudTap.SAMPLES, "sampleRate", LectureCapture.RATE,
                "pcm16", Base64.encodeToString(chunk.pcm, Base64.NO_WRAP));
        from.release(chunk);
        if (waiting++ == 0) answeredAt = SystemClock.elapsedRealtime();
        page.send(event, answer -> {
            if (tap != from) return;
            waiting--;
            answeredAt = SystemClock.elapsedRealtime();
            if ("true".equals(answer) || refused) return;
            refused = true;
            main.postDelayed(leave, LAST_WORDS_MS);
        });
    }

    /** The app ends the stream itself and says why. Nothing happens without one. */
    void end(String reason) {
        CloudTap ended = tap;
        close(-1);
        if (ended != null) stopped(ended, reason);
    }

    private void stopped(CloudTap ended, String reason) {
        told = ""; // The page waits for the next "take" before it connects again.
        if (watching && !page.owner().isEmpty()) page.send(LectureStore.obj("v", VERSION, "event", "stopped",
                "id", ended.id, "stream", ended.stream, "reason", reason), null);
    }

    private void close(long covered) {
        main.removeCallbacks(pump);
        main.removeCallbacks(leave);
        CloudTap ended = tap;
        tap = null;
        if (ended == null) return;
        ended.close(); // No more copying, whatever happens next.
        try { recorder.close(ended, covered); }
        catch (RuntimeException broken) { /* Only words are at stake here. */ }
    }

    /** Another document, or none at all. It has to ask again. */
    void forget() {
        close(-1);
        watching = false;
        told = "";
    }

    /** Recording began, paused or finished, or the owner was bound. */
    void changed() { tell(false); }

    /** The page is in front again. It is told even if nothing changed. */
    void returned() { tell(true); }

    private void tell(boolean always) {
        String owner = watching ? page.owner() : "";
        if (owner.isEmpty()) return;
        JSONObject take = recorder.take();
        JSONObject event = LectureStore.obj("v", VERSION, "event", "take", "id", take.opt("id"),
                "state", take.optString("state"), "owner", owner);
        String now = event.toString();
        if (!always && now.equals(told)) return;
        told = now;
        page.send(event, null);
    }
}
