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

/** Best-effort scratch text for the first phrase. Never hands results to the saving/transcription paths. */
@android.annotation.TargetApi(33)
final class PhonePreview implements RecognitionListener {
    private final Context app;
    private final Handler main;
    private final Consumer<JSONObject> emit;
    private final ArrayBlockingQueue<byte[]> queue = new ArrayBlockingQueue<>(20);
    private final Runnable timeout = this::stop;
    private SpeechRecognizer engine;
    private String id;
    private ParcelFileDescriptor input;
    private ParcelFileDescriptor.AutoCloseOutputStream writer;
    private Thread pump;
    private int clients;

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
        main.postDelayed(timeout, 15000);
        engine.checkRecognitionSupport(request, app.getMainExecutor(), new RecognitionSupportCallback() {
            @Override public void onSupportResult(RecognitionSupport support) {
                if (!key.equals(id)) return;
                try {
                    boolean chinese = false;
                    for (String lang : support.getInstalledOnDeviceLanguages())
                        if ("zh-CN".equalsIgnoreCase(lang) || "zh".equalsIgnoreCase(lang) ||
                                "zh-Hans-CN".equalsIgnoreCase(lang)) chinese = true;
                    if (!chinese) { stop(); return; }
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
        emit.accept(LectureStore.obj("id", key, "end", true));
    }

    @Override public void onPartialResults(Bundle results) {
        if (id == null || results == null) return;
        List<String> words = results.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION);
        if (words != null && !words.isEmpty()) emit.accept(LectureStore.obj("id", id, "text", words.get(0)));
    }
    @Override public void onResults(Bundle results) { onPartialResults(results); stop(); }
    @Override public void onError(int error) { stop(); }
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
