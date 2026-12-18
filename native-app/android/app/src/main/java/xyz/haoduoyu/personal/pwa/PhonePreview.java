package xyz.haoduoyu.personal.pwa;

import android.content.Context;
import android.content.Intent;
import android.media.AudioFormat;
import android.media.AudioManager;
import android.os.*;
import android.speech.*;
import android.util.Base64;
import java.io.IOException;
import java.util.List;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.function.Consumer;
import org.json.JSONObject;

/** Local scratch text from an existing PCM stream. Never hands results to the saving/transcription paths. */
@android.annotation.TargetApi(33)
final class PhonePreview implements RecognitionListener {
    private final Context app;
    private final Handler main;
    private final Consumer<JSONObject> emit;
    private final ArrayBlockingQueue<byte[]> queue = new ArrayBlockingQueue<>(64);
    private final Runnable timeout = this::stop;
    private SpeechRecognizer engine;
    private String id;
    private ParcelFileDescriptor input;
    private ParcelFileDescriptor.AutoCloseOutputStream writer;
    private Thread pump;
    private int clients;
    private boolean continuous;
    private boolean first = true;
    private volatile boolean closed;
    private boolean retry;
    private boolean overflow;

    // Only the capture thread calls this. Keep the first samples while the main
    // thread checks the installed language. Never wait for the pipe or recognizer.
    void offer(String key, byte[] pcm, int count) {
        if (closed || overflow) return;
        if (first) {
            first = false;
            main.post(() -> {
                if (closed) return;
                continuous = true;
                id = key;
                try { start(key); }
                catch (IOException | RuntimeException unsupported) { stop(); }
            });
        }
        if (!queue.offer(java.util.Arrays.copyOf(pcm, count))) {
            overflow = true;
            main.post(this::stop);
        }
    }

    private void watchdog() {
        main.removeCallbacks(timeout);
        main.postDelayed(timeout, continuous ? 30000 : 15000);
    }

    static boolean supportsChinese(List<String> installed) {
        for (String tag : installed) {
            String lang = tag.replace('_', '-');
            if ("zh-CN".equalsIgnoreCase(lang) || "zh".equalsIgnoreCase(lang) ||
                    "zh-Hans".equalsIgnoreCase(lang) || "zh-Hans-CN".equalsIgnoreCase(lang)) return true;
        }
        return false;
    }

    static boolean available(Context context) {
        try { return Build.VERSION.SDK_INT >= 33 && SpeechRecognizer.isOnDeviceRecognitionAvailable(context); }
        catch (RuntimeException unsupported) { return false; }
    }

    PhonePreview(Context context, Handler main, Consumer<JSONObject> emit) {
        app = context.getApplicationContext();
        this.main = main;
        this.emit = emit;
    }

    void command(JSONObject data) {
        String key = data.optString("id"), action = data.optString("action");
        if (!LectureStore.valid(key)) return;
        try {
            if ("start".equals(action)) {
                stop();
                closed = false;
                id = key;
                start(key);
            } else if (key.equals(id)) {
                String pcm = data.optString("pcm");
                if (!"audio".equals(action) || pcm.length() > 5600 || !queue.offer(Base64.decode(pcm, Base64.DEFAULT))) stop();
            }
        } catch (IOException | RuntimeException unavailable) { stop(); }
    }

    private int activeClients() { return app.getSystemService(AudioManager.class).getActiveRecordingConfigurations().size(); }

    private void start(String key) throws IOException {
        clients = activeClients();
        if (clients == 0 || !available(app)) { stop(); return; }
        engine = SpeechRecognizer.createOnDeviceSpeechRecognizer(app);
        engine.setRecognitionListener(this);
        ParcelFileDescriptor[] pipe = ParcelFileDescriptor.createPipe();
        input = pipe[0];
        writer = new ParcelFileDescriptor.AutoCloseOutputStream(pipe[1]);
        Intent request = new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                .putExtra(RecognizerIntent.EXTRA_LANGUAGE, "zh-CN")
                .putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
                .putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                .putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE, input)
                .putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_CHANNEL_COUNT, 1)
                .putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_ENCODING, AudioFormat.ENCODING_PCM_16BIT)
                .putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_SAMPLING_RATE, 16000);
        if (continuous) request.putExtra(RecognizerIntent.EXTRA_SEGMENTED_SESSION, RecognizerIntent.EXTRA_AUDIO_SOURCE);
        watchdog();
        engine.checkRecognitionSupport(request, app.getMainExecutor(), new RecognitionSupportCallback() {
            @Override public void onSupportResult(RecognitionSupport support) {
                if (!key.equals(id)) return;
                try {
                    if (!supportsChinese(support.getInstalledOnDeviceLanguages()) || activeClients() != clients) { stop(); return; }
                    engine.startListening(request);
                    ParcelFileDescriptor.AutoCloseOutputStream out = writer;
                    pump = new Thread(() -> {
                        try { while (!Thread.currentThread().isInterrupted()) out.write(queue.take()); }
                        catch (InterruptedException | IOException done) { main.post(() -> { if (key.equals(id)) stop(); }); }
                    }, "local-preview");
                    pump.start();
                } catch (RuntimeException unsupported) { stop(); }
            }
            @Override public void onError(int error) { if (key.equals(id)) stop(); }
        });
    }

    void stop() {
        closed = true;
        if (id == null) return;
        String key = id;
        id = null;
        main.removeCallbacks(timeout);
        if (pump != null) pump.interrupt();
        queue.clear();
        if (engine != null) {
            try { engine.cancel(); } catch (RuntimeException ignored) {}
            try { engine.destroy(); } catch (RuntimeException ignored) {}
        }
        try { if (input != null) input.close(); } catch (IOException ignored) {}
        try { if (writer != null) writer.close(); } catch (IOException ignored) {}
        writer = null;
        input = null;
        pump = null;
        engine = null;
        emit.accept(LectureStore.obj("id", key, "end", true, "retry", retry));
    }

    private void words(Bundle results, boolean complete) {
        if (id == null || results == null) return;
        List<String> words = results.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION);
        if (words == null || words.isEmpty() || words.get(0) == null || words.get(0).trim().isEmpty()) return;
        if (continuous) watchdog();
        emit.accept(LectureStore.obj("id", id, "text", words.get(0), "complete", complete));
    }
    @Override public void onPartialResults(Bundle results) { words(results, false); }
    @Override public void onSegmentResults(Bundle results) { words(results, true); }
    @Override public void onEndOfSegmentedSession() { retry = true; stop(); }
    @Override public void onResults(Bundle results) { words(results, true); retry = true; stop(); }
    @Override public void onError(int error) {
        retry = error == SpeechRecognizer.ERROR_NO_MATCH || error == SpeechRecognizer.ERROR_SPEECH_TIMEOUT;
        stop();
    }
    @Override public void onReadyForSpeech(Bundle params) {
        // Providers that ignore the supplied audio can open another client. Drop the preview immediately.
        try { if (activeClients() > clients) stop(); } catch (RuntimeException unavailable) { stop(); }
    }
    @Override public void onBeginningOfSpeech() {}
    @Override public void onEndOfSpeech() {}
    @Override public void onRmsChanged(float rms) {}
    @Override public void onBufferReceived(byte[] data) {}
    @Override public void onEvent(int type, Bundle params) {}
}
