package xyz.haoduoyu.personal.pwa;

import android.os.Build;
import android.os.Handler;
import android.os.SystemClock;
import android.util.Base64;
import java.io.File;
import java.io.IOException;
import java.util.Arrays;
import java.util.HashSet;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.function.Consumer;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * One foreground recording. All control operations run on the activity's main looper.
 *
 * <p>The whole recording always uses the 5.2.5 MediaRecorder. When the page asks for live captions,
 * Android 10 and later also run a second microphone client whose 16 kHz PCM reaches the page in
 * 100 ms chunks. Trouble on that side only ends the captions ("stream-error" with a short code);
 * it never stops or replaces the whole recording.
 */
final class NativeRecording {
    static final int MAX_MS = 600000;
    static final int RATE = 16000;
    /** Android 10 is the first version that lets two clients of one app record at once. */
    static final boolean LIVE_SUPPORTED = Build.VERSION.SDK_INT >= 29;
    static final long SILENCE_CHECK_MS = 250;

    interface Recorder {
        void start() throws IOException;
        void stop() throws IOException;
        void release();
        /** True while Android feeds this client silence because another client holds the microphone. */
        boolean silenced();
    }

    interface RecorderFactory { Recorder prepare(File file, Runnable failed) throws IOException; }

    interface ChunkSink { void accept(byte[] pcm, int length); }

    interface Tap {
        /** Opens and reads the microphone off the main thread; failed receives a code such as "M2". */
        void start(ChunkSink sink, Consumer<String> failed);
        /** Ends capture once the final partial block reached the sink; false if that took too long. */
        boolean stop();
        /** Ends capture without waiting. */
        void release();
        boolean silenced();
    }

    interface TapFactory { Tap open(); }

    private final Handler handler;
    private final PendingRecordings pending;
    private final HashSet<String> sent = new HashSet<>();
    // A legacy page treats every unsolicited finished clip as an upload. A new document
    // only gets the ids of text drafts until it explicitly retries one of them.
    private final HashSet<String> requestedText = new HashSet<>();
    private boolean deliveryReady, encoding;
    private int deliveryEpoch;
    private final Consumer<JSONObject> deliver;
    private final RecorderFactory recorders;
    private final TapFactory taps;
    private final Runnable limit = () -> finish("max");
    private final Runnable silenceCheck = this::checkSilence;
    private Recorder recorder;
    private int recorderToken;
    private Tap tap;
    private int tapSilentChecks;
    private LiveStream stream;
    private volatile int chunkGeneration;
    private File file;
    private String id;
    private boolean recording, wantsStream, textOnly;
    private String owner = "", captureOwner = "";

    void loadLegacy(File directory) { pending.load(directory); }

    void owner(String next) {
        if (owner.equals(next)) return;
        pauseDelivery();
        if (textOnly && id != null) background();
        requestedText.clear();
        owner = next;
    }

    private boolean mine(PendingRecordings.Clip clip) {
        return !clip.metadata.optBoolean("textOnly") || (!owner.isEmpty() && owner.equals(clip.metadata.optString("owner")));
    }
    boolean isTextDraft(String id) {
        PendingRecordings.Clip clip = pending.clips.get(id);
        return clip != null && clip.metadata.optBoolean("textOnly");
    }

    org.json.JSONArray pendingTextIds() {
        org.json.JSONArray ids = new org.json.JSONArray();
        for (PendingRecordings.Clip clip : pending.clips.values())
            if (mine(clip) && clip.metadata.optBoolean("textOnly")) ids.put(clip.metadata.optString("id"));
        return ids;
    }

    boolean busyForUpdate() { return id != null || encoding; }
    private int maxMs;
    private long began;

    private final class LiveStream implements ChunkSink {
        final String key;
        final int generation = chunkGeneration;
        final ConcurrentLinkedQueue<byte[]> waiting = new ConcurrentLinkedQueue<>();
        long samples;
        int chunks;
        boolean ended;

        LiveStream(String key) { this.key = key; }

        boolean interrupted() { return ended || generation != chunkGeneration; }

        @Override public void accept(byte[] pcm, int length) {
            // The capture thread reuses its PCM buffer after this call.
            if (generation != chunkGeneration) return;
            waiting.add(Arrays.copyOf(pcm, length));
            handler.post(this::flush);
        }

        void flush() {
            if (interrupted()) {
                waiting.clear();
                return;
            }
            byte[] pcm;
            while ((pcm = waiting.poll()) != null) {
                deliver.accept(event(key, "chunk", "seq", chunks, "sampleRate", RATE,
                        "pcm16", Base64.encodeToString(pcm, Base64.NO_WRAP)));
                chunks++;
                samples += pcm.length / 2;
            }
        }
    }

    NativeRecording(Handler handler, File cache, Consumer<JSONObject> deliver) {
        this(handler, cache, deliver, FileRecorder::new, LIVE_SUPPORTED ? LiveTap::new : null);
    }

    NativeRecording(Handler handler, File cache, Consumer<JSONObject> deliver,
            RecorderFactory recorders, TapFactory taps) {
        this.handler = handler;
        this.pending = new PendingRecordings(cache);
        this.deliver = deliver;
        this.recorders = recorders;
        this.taps = taps;
    }

    private static JSONObject event(String id, String name, Object... fields) {
        JSONObject data = new JSONObject();
        try {
            data.put("id", id).put("event", name);
            for (int i = 0; i < fields.length; i += 2) data.put((String) fields[i], fields[i + 1]);
        } catch (JSONException invalid) { throw new IllegalArgumentException(invalid); }
        return data;
    }

    private static JSONObject error(String id, String code, String message) {
        return event(id, "error", "code", code, "message", message);
    }

    void warm() {
        if (recorder != null) return;
        try { prepare(); }
        catch (IOException | RuntimeException ignored) { release(); }
    }

    private void prepare() throws IOException {
        file = pending.temporary();
        int token = ++recorderToken;
        recorder = recorders.prepare(file, () -> handler.post(() -> {
            if (token == recorderToken) recorderFailed();
        }));
    }

    private void recorderFailed() {
        if (recorder == null) return;
        String failed = id;
        clear();
        if (failed != null) deliver.accept(error(failed, "io", "麦克风录音中断"));
    }

    void command(JSONObject data, boolean foreground, boolean allowed, Runnable requestPermission) {
        String key = data.optString("id");
        if (key.isEmpty()) return;
        String action = data.optString("action");
        PendingRecordings.Clip clip = pending.clips.get(key);
        if (clip != null && !mine(clip)) return;
        if ("retry".equals(action) && foreground && clip != null) {
            if (clip.metadata.optBoolean("textOnly")) requestedText.add(key);
            sent.remove(key);
            resumeDelivery();
            return;
        }
        if ("ack".equals(action)) {
            pending.acknowledge(key);
            requestedText.remove(key);
            sent.remove(key);
            return;
        }
        if ("start".equals(action)) {
            if (id != null || pending.clips.containsKey(key)) {
                deliver.accept(error(key, "busy", "已有录音正在进行"));
            } else if (!foreground || (data.optBoolean("textOnly") && owner.isEmpty())) {
                deliver.accept(error(key, "permission", "请在应用内开始录音"));
            } else {
                id = key;
                textOnly = data.optBoolean("textOnly");
                captureOwner = owner;
                wantsStream = data.optBoolean("stream", false);
                maxMs = Math.max(1, Math.min(MAX_MS, data.optInt("maxMs", MAX_MS)));
                if (allowed) permission(true);
                else requestPermission.run();
            }
        } else if (key.equals(id)) {
            if ("cancel".equals(action)) cancel();
            else if ("stop".equals(action)) finish("stop");
            else if ("stream-off".equals(action)) {
                wantsStream = false; // Also when it arrives while the permission prompt is open.
                endStream(null);
            }
        }
    }

    void permission(boolean allowed) {
        if (id == null || recording) return;
        String key = id;
        if (!allowed) {
            clear();
            deliver.accept(error(key, "permission", "未获得麦克风权限"));
            return;
        }
        try {
            if (recorder == null) prepare();
            recorder.start();
            began = SystemClock.elapsedRealtime();
            recording = true;
            handler.postDelayed(limit, maxMs);
            deliver.accept(event(key, "started"));
        } catch (SecurityException denied) {
            clear();
            deliver.accept(error(key, "permission", "未获得麦克风权限"));
            return;
        } catch (IOException | RuntimeException failed) {
            clear();
            deliver.accept(error(key, "io", "无法开始录音"));
            return;
        }
        // The whole recording is already running; captions start after it and may fail on their own.
        if (wantsStream) startStream(key);
    }

    private void startStream(String key) {
        LiveStream owner = new LiveStream(key);
        stream = owner;
        if (taps == null) {
            endStream("M0");
            return;
        }
        try {
            tap = taps.open();
            tap.start(owner, code -> handler.post(() -> { if (stream == owner) endStream(code); }));
        } catch (RuntimeException failed) {
            endStream("M1");
            return;
        }
        tapSilentChecks = 0;
        handler.postDelayed(silenceCheck, SILENCE_CHECK_MS);
    }

    /** Ends the live captions only; the whole recording keeps going. A code tells the page why. */
    private void endStream(String code) {
        LiveStream ended = stream;
        if (ended == null || ended.ended) return;
        ended.ended = true;
        ended.waiting.clear();
        handler.removeCallbacks(silenceCheck);
        if (tap != null) {
            tap.release();
            tap = null;
        }
        if (code != null) deliver.accept(event(ended.key, "stream-error", "code", code));
    }

    private void checkSilence() {
        if (tap == null || stream == null || stream.ended) return;
        // Some phones mute one of two clients. Never let the captions cost the whole recording.
        if (recorder != null && recorder.silenced()) {
            endStream("M3");
            return;
        }
        tapSilentChecks = tap.silenced() ? tapSilentChecks + 1 : 0;
        if (tapSilentChecks >= 2) {
            endStream("M4");
            return;
        }
        handler.postDelayed(silenceCheck, SILENCE_CHECK_MS);
    }

    void background() {
        if (id == null) release();
        else finish("background");
    }

    void leaveDocument() {
        pauseDelivery();
        if (textOnly && recording) finish("background");
        else clear();
        requestedText.clear();
    }

    private void cancel() {
        String key = id;
        clear();
        deliver.accept(event(key, "canceled"));
    }

    private void finish(String reason) {
        if (id == null) return;
        if (!recording) { cancel(); return; }
        String key = id;
        long duration = Math.min(maxMs, SystemClock.elapsedRealtime() - began);
        if ("stop".equals(reason) && duration < 600) {
            clear();
            deliver.accept(error(key, "short", "说得太短了，请再试一次"));
            return;
        }
        handler.removeCallbacks(silenceCheck);
        if (tap != null) {
            // Join the caption reader first so its final partial block is part of the counts below.
            if (!tap.stop()) stream.ended = true;
            tap = null;
        }
        try {
            recorder.stop();
            JSONObject finished;
            if (stream != null) {
                stream.flush();
                finished = event(key, "finished", "mime", "audio/mp4", "ext", "m4a",
                        "durationMs", duration, "reason", reason, "totalSamples", stream.samples,
                        "chunks", stream.chunks, "streamInterrupted", stream.interrupted());
            } else {
                finished = event(key, "finished", "mime", "audio/mp4", "ext", "m4a",
                        "durationMs", duration, "reason", reason);
            }
            if (textOnly) finished.put("textOnly", true).put("owner", captureOwner);
            pending.keep(file, finished);
            if (textOnly) requestedText.add(key);
            file = null; // Owned by the pending store until an ack or expiry.
        } catch (IOException | JSONException | RuntimeException failed) {
            clear();
            deliver.accept(error(key, "io", "未能保存录音"));
            return;
        }
        clear();
        deliverNext();
    }

    void pruneExpired() { pending.prune(); }

    boolean hasPending() {
        pending.prune();
        return !pending.clips.isEmpty();
    }

    void pauseDelivery() {
        // The page cannot keep its captions while paused. Free the second microphone client.
        chunkGeneration++;
        handler.removeCallbacks(silenceCheck);
        if (tap != null) {
            tap.release();
            tap = null;
        }
        deliveryEpoch++;
        deliveryReady = false;
        sent.clear();
    }

    void resumeDelivery() {
        deliveryReady = true;
        pending.prune();
        deliverNext();
    }

    private void deliverNext() {
        if (!deliveryReady || encoding) return;
        for (PendingRecordings.Clip clip : pending.clips.values()) {
            String key = clip.metadata.optString("id");
            if (!mine(clip) || (clip.metadata.optBoolean("textOnly") && !requestedText.contains(key))
                    || !sent.add(key)) continue;
            int owner = deliveryEpoch;
            encoding = true;
            new Thread(() -> {
                JSONObject result;
                try { result = clip.reply(); }
                catch (IOException | JSONException failed) { result = error(key, "io", "无法读取录音"); }
                JSONObject reply = result;
                handler.post(() -> {
                    encoding = false;
                    if (owner == deliveryEpoch && pending.clips.get(key) == clip) {
                        requestedText.remove(key);
                        deliver.accept(reply);
                    }
                    deliverNext();
                });
            }, "native-record-encode").start();
            return;
        }
    }

    private void clear() {
        chunkGeneration++;
        handler.removeCallbacks(limit);
        handler.removeCallbacks(silenceCheck);
        if (tap != null) {
            tap.release();
            tap = null;
        }
        stream = null;
        recording = false;
        wantsStream = textOnly = false;
        id = null;
        release();
    }

    private void release() {
        if (recorder != null) {
            recorder.release();
            recorder = null;
        }
        if (file != null) {
            file.delete();
            file = null;
        }
    }
}
