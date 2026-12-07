package xyz.haoduoyu.personal.pwa;

import android.media.MediaRecorder;
import android.os.Handler;
import android.os.SystemClock;
import android.util.Base64;
import org.json.JSONException;
import org.json.JSONObject;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.util.function.Consumer;

/** One foreground recording. All control operations run on the activity's main looper. */
final class NativeRecording {
    static final int MAX_MS = 600000;
    private final Handler handler;
    private final File cache;
    private final Consumer<JSONObject> deliver;
    private final Runnable limit = () -> finish("max");
    private MediaRecorder recorder;
    private File file;
    private String id;
    private boolean recording;
    private int maxMs;
    private long began;
    private int document;

    NativeRecording(Handler handler, File cache, Consumer<JSONObject> deliver) {
        this.handler = handler;
        this.cache = cache;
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
        file = File.createTempFile("voice-", ".m4a", cache);
        recorder = new MediaRecorder();
        recorder.setAudioSource(MediaRecorder.AudioSource.MIC);
        recorder.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4);
        recorder.setAudioEncoder(MediaRecorder.AudioEncoder.AAC);
        recorder.setAudioChannels(1);
        recorder.setAudioSamplingRate(44100);
        recorder.setAudioEncodingBitRate(32000);
        recorder.setOutputFile(file.getAbsolutePath());
        recorder.setOnErrorListener((source, what, extra) -> {
            if (source != recorder) return;
            String failed = id;
            clear();
            if (failed != null) deliver.accept(error(failed, "io", "麦克风录音中断"));
        });
        recorder.prepare();
    }

    void command(JSONObject data, boolean foreground, boolean allowed, Runnable requestPermission) {
        String key = data.optString("id");
        if (key.isEmpty()) return;
        String action = data.optString("action");
        if ("start".equals(action)) {
            if (id != null) {
                deliver.accept(error(key, "busy", "已有录音正在进行"));
            } else if (!foreground) {
                deliver.accept(error(key, "permission", "请在应用内开始录音"));
            } else {
                id = key;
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
            recorder.start();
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
        document++;
        clear();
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
        File completed = file;
        try {
            recorder.stop();
            file = null; // Encoding takes ownership of the closed recording.
        } catch (RuntimeException failed) {
            clear();
            deliver.accept(error(key, "io", "未能保存录音"));
            return;
        }
        clear();
        int owner = document;
        new Thread(() -> {
            JSONObject result;
            try {
                String audio = Base64.encodeToString(Files.readAllBytes(completed.toPath()), Base64.NO_WRAP);
                result = event(key, "finished", "mime", "audio/mp4", "ext", "m4a",
                        "base64", audio, "durationMs", duration, "reason", reason);
            } catch (IOException failed) {
                result = error(key, "io", "无法读取录音");
            } finally { completed.delete(); }
            JSONObject reply = result;
            handler.post(() -> { if (owner == document) deliver.accept(reply); });
        }, "native-record-encode").start();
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
