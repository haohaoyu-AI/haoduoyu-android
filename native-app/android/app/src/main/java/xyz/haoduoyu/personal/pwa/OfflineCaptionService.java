package xyz.haoduoyu.personal.pwa;

import android.app.Service;
import android.content.Intent;
import android.os.*;
import java.io.*;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import org.json.JSONObject;
import org.vosk.Model;
import org.vosk.Recognizer;

/**
 * Private :captions process. A native decoder failure must not take down the AAC
 * recorder. The only input is mono PCM from the app, never an Android mic API.
 */
public final class OfflineCaptionService extends Service {
    private static final String MODEL = "vosk-model-small-cn-0.22";
    private static final Object INSTALL = new Object();
    private final HandlerThread worker = new HandlerThread("caption-decoder", android.os.Process.THREAD_PRIORITY_BACKGROUND);
    private Handler decoder;
    private volatile boolean closed;
    private Model model;
    private Recognizer recognizer;
    private Messenger client;

    @Override public IBinder onBind(Intent intent) {
        worker.start();
        decoder = new Handler(worker.getLooper(), this::decode);
        return new Messenger(decoder).getBinder();
    }

    // The archive is checksum-pinned at build time. Publish only a complete
    // directory and leave the recorder's free-space reserve untouched.
    private File install() throws IOException {
        synchronized (INSTALL) {
            File root = getNoBackupFilesDir();
            File ready = new File(root, MODEL);
            if (ready.isDirectory()) return ready;
            if (root.getUsableSpace() < LectureStore.MIN_SPACE + 80L * 1024 * 1024)
                throw new IOException("Not enough room for captions");
            File stage = new File(root, MODEL + ".partial");
            try (ZipInputStream zip = new ZipInputStream(new BufferedInputStream(getAssets().open(MODEL + ".zip")))) {
                byte[] buffer = new byte[65536];
                ZipEntry entry;
                while ((entry = zip.getNextEntry()) != null) {
                    if (closed) throw new InterruptedIOException();
                    if (entry.isDirectory()) continue;
                    String name = entry.getName();
                    if (!name.startsWith(MODEL + "/")) throw new IOException("Unexpected model");
                    File file = new File(stage, name.substring(MODEL.length() + 1));
                    if (!file.getCanonicalPath().startsWith(stage.getCanonicalPath() + "/"))
                        throw new IOException("Invalid model path");
                    File parent = file.getParentFile();
                    if (!parent.isDirectory() && !parent.mkdirs()) throw new IOException("No model directory");
                    try (OutputStream output = new FileOutputStream(file)) {
                        int n;
                        while ((n = zip.read(buffer)) != -1) {
                            if (closed) throw new InterruptedIOException();
                            output.write(buffer, 0, n);
                        }
                    }
                }
            }
            if (!stage.renameTo(ready)) throw new IOException("Cannot install model");
            return ready;
        }
    }

    private boolean decode(Message msg) {
        if (closed || msg.replyTo == null) return true;
        Message reply = Message.obtain();
        try {
            if (!msg.replyTo.equals(client)) {
                release();
                model = new Model(install().getPath());
                recognizer = new Recognizer(model, LectureCapture.RATE);
                client = msg.replyTo;
            }
            if (closed) return true;
            byte[] pcm = msg.getData().getByteArray("pcm");
            boolean complete = recognizer.acceptWaveForm(pcm, pcm.length);
            String result = complete ? recognizer.getResult() : recognizer.getPartialResult();
            String text = new JSONObject(result).optString(complete ? "text" : "partial").replace(" ", "");
            reply.getData().putString("text", text);
            reply.getData().putBoolean("complete", complete);
        } catch (Exception | LinkageError failure) {
            closed = true;
            reply.what = 1;
        }
        try { msg.replyTo.send(reply); } catch (RemoteException gone) { /* client left */ }
        return true;
    }

    private void release() {
        if (recognizer != null) recognizer.close();
        if (model != null) model.close();
        recognizer = null;
        model = null;
        client = null;
    }

    @Override public void onDestroy() {
        closed = true;
        if (decoder != null) {
            decoder.removeCallbacksAndMessages(null);
            decoder.post(this::release);
            worker.quitSafely();
        }
        super.onDestroy();
    }
}
