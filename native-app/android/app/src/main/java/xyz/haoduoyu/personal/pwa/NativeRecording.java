package xyz.haoduoyu.personal.pwa;

import android.os.Handler;
import android.os.SystemClock;
import java.util.HashSet;
import org.json.JSONException;
import org.json.JSONObject;
import java.io.File;
import java.io.IOException;
import java.util.function.Consumer;

/** One foreground recording. All control operations run on the activity's main looper. */
final class NativeRecording {
    static final int MAX_MS = 600000;
    private final Handler handler;
    private final PendingRecordings pending;
    private final HashSet<String> sent = new HashSet<>();
    private boolean deliveryReady, encoding;
    private volatile int deliveryEpoch;
    private final Consumer<JSONObject> deliver;
    private final Runnable limit = () -> finish("max");
    interface Capture {
        void start(File file, Consumer<String> chunk, Runnable failed) throws IOException;
        void stop() throws IOException;
        void release();
    }

    interface CaptureFactory { Capture open() throws IOException; }

    private final CaptureFactory factory;
    private Capture recorder;
    private boolean stream;
    private int nextSeq;
    private int chunkGeneration;
    private File file;
    private String id;
    private boolean recording;
    private int maxMs;
    private long began;

    NativeRecording(Handler handler, File cache, Consumer<JSONObject> deliver) {
        this(handler, cache, deliver, PcmCapture::new);
    }

    NativeRecording(Handler handler, File cache, Consumer<JSONObject> deliver, CaptureFactory factory) {
        this.factory = factory;
        this.handler = handler;
        this.pending = new PendingRecordings(cache);
        this.deliver = deliver;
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
        recorder = factory.open();
    }

    void command(JSONObject data, boolean foreground, boolean allowed, Runnable requestPermission) {
        String key = data.optString("id");
        if (key.isEmpty()) return;
        String action = data.optString("action");
        if ("ack".equals(action)) {
            pending.acknowledge(key);
            sent.remove(key);
            return;
        }
        if ("start".equals(action)) {
            if (id != null || pending.clips.containsKey(key)) {
                deliver.accept(error(key, "busy", "已有录音正在进行"));
            } else if (!foreground) {
                deliver.accept(error(key, "permission", "请在应用内开始录音"));
            } else {
                id = key;
                stream = data.optBoolean("stream", false);
                nextSeq = 0;
                chunkGeneration++;
                maxMs = Math.max(1, Math.min(MAX_MS, data.optInt("maxMs", MAX_MS)));
                if (allowed) permission(true);
                else requestPermission.run();
            }
        } else if (key.equals(id)) {
            if ("cancel".equals(action)) cancel();
            if ("stop".equals(action)) finish("stop");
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
            Capture source = recorder;
            int generation = chunkGeneration;
            Consumer<String> chunk = stream ? pcm -> {
                int epoch = deliveryEpoch;
                handler.post(() -> {
                    if (generation == chunkGeneration && epoch == deliveryEpoch && deliveryReady)
                        deliver.accept(event(key, "chunk", "seq", nextSeq++, "sampleRate", PcmCapture.RATE, "pcm16", pcm));
                });
            } : null;
            recorder.start(file, chunk, () -> handler.post(() -> {
                if (source != recorder) return;
                chunkGeneration++;
                clear();
                deliver.accept(error(key, "io", "麦克风录音中断"));
            }));
            began = SystemClock.elapsedRealtime();
            recording = true;
            handler.postDelayed(limit, maxMs);
            deliver.accept(event(key, "started"));
        } catch (SecurityException denied) {
            clear();
            deliver.accept(error(key, "permission", "未获得麦克风权限"));
        } catch (IOException | RuntimeException failed) {
            clear();
            deliver.accept(error(key, "io", "无法开始录音"));
        }
    }

    void background() {
        if (id == null) release();
        else finish("background");
    }

    void leaveDocument() {
        chunkGeneration++;
        pauseDelivery();
        clear();
    }

    private void cancel() {
        chunkGeneration++;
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
            chunkGeneration++;
            clear();
            deliver.accept(error(key, "short", "说得太短了，请再试一次"));
            return;
        }
        try {
            recorder.stop();
            pending.keep(file, event(key, "finished", "mime", "audio/mp4", "ext", "m4a",
                    "durationMs", duration, "reason", reason));
            file = null; // Owned by the pending store until an ack or expiry.
        } catch (IOException | RuntimeException failed) {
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
            if (!sent.add(key)) continue;
            int owner = deliveryEpoch;
            encoding = true;
            new Thread(() -> {
                JSONObject result;
                try { result = clip.reply(); }
                catch (IOException | JSONException failed) { result = error(key, "io", "无法读取录音"); }
                JSONObject reply = result;
                handler.post(() -> {
                    encoding = false;
                    if (owner == deliveryEpoch && pending.clips.get(key) == clip) deliver.accept(reply);
                    deliverNext();
                });
            }, "native-record-encode").start();
            return;
        }
    }

    private void clear() {
        handler.removeCallbacks(limit);
        recording = false;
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
