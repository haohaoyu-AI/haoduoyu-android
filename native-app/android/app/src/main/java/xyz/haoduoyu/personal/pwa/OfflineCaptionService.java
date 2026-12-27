package xyz.haoduoyu.personal.pwa;

import android.app.Service;
import android.content.Intent;
import android.os.*;
import java.io.*;
import java.nio.file.*;
import java.nio.file.attribute.BasicFileAttributes;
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
    // Expanded length of the archive pinned in build.gradle. ZipInputStream
    // can otherwise accept EOF between two valid entries as a complete ZIP.
    private static final long MODEL_BYTES = 68_292_271L;
    private static final Object INSTALL = new Object();
    private final HandlerThread worker = new HandlerThread("caption-decoder", android.os.Process.THREAD_PRIORITY_DEFAULT);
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
            try (InputStream archive = getAssets().open(MODEL + ".zip")) {
                return unpack(archive, ready);
            }
        }
    }

    File unpack(InputStream archive, File ready) throws IOException {
        // Unique staging only. Never sweep the no-backup root (it also owns
        // the recordings) or follow links when unwinding a failed extraction.
        File stage = Files.createTempDirectory(ready.getParentFile().toPath(), MODEL + ".partial-").toFile();
        boolean published = false;
        long expanded = 0;
        try {
            try (ZipInputStream zip = new ZipInputStream(new BufferedInputStream(archive))) {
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
                            expanded += n;
                            if (expanded > MODEL_BYTES) throw new IOException("Oversized model");
                            output.write(buffer, 0, n);
                        }
                    }
                }
            }
            if (closed) throw new InterruptedIOException();
            if (expanded != MODEL_BYTES || !new File(stage, "am/final.mdl").isFile() || !stage.renameTo(ready))
                throw new IOException("Cannot install model");
            published = true;
            return ready;
        } finally {
            if (!published) Files.walkFileTree(stage.toPath(), new SimpleFileVisitor<Path>() {
                @Override public FileVisitResult visitFile(Path path, BasicFileAttributes attrs) throws IOException {
                    Files.delete(path);
                    return FileVisitResult.CONTINUE;
                }
                @Override public FileVisitResult postVisitDirectory(Path dir, IOException error) throws IOException {
                    if (error != null) throw error;
                    Files.delete(dir);
                    return FileVisitResult.CONTINUE;
                }
            });
        }
    }

    private boolean decode(Message msg) {
        if (closed || msg.replyTo == null) return true;
        Message reply = Message.obtain();
        reply.arg1 = msg.arg1;
        try {
            if (!msg.replyTo.equals(client)) {
                release();
                long start = SystemClock.elapsedRealtime();
                File installed = install();
                long ready = SystemClock.elapsedRealtime();
                model = new Model(installed.getPath());
                recognizer = new Recognizer(model, LectureCapture.RATE);
                if (SyntheticBackend.from(this, null) != null) {
                    android.util.Log.i("RecordingProbe", "install " + (ready - start));
                    android.util.Log.i("RecordingProbe", "load " + (SystemClock.elapsedRealtime() - ready));
                }
                client = msg.replyTo;
            } else if (msg.getData().getBoolean("restart")) {
                // Reuse the loaded model. The recorder and pending PCM keep running.
                recognizer.close();
                recognizer = null;
                recognizer = new Recognizer(model, LectureCapture.RATE);
            }
            if (closed) return true;
            byte[] pcm = msg.getData().getByteArray("pcm");
            boolean complete = recognizer.acceptWaveForm(pcm, pcm.length);
            String result = complete ? recognizer.getResult() : recognizer.getPartialResult();
            String raw = new JSONObject(result).optString(complete ? "text" : "partial");
            String text = msg.getData().getBoolean("lecture") ? captionText(raw) : raw.replace(" ", "");
            reply.getData().putString("text", text);
            reply.getData().putBoolean("complete", complete);
        } catch (Exception | LinkageError failure) {
            closed = true;
            reply.what = 1;
        }
        try { msg.replyTo.send(reply); } catch (RemoteException gone) { /* client left */ }
        return true;
    }

    // Vosk separates Chinese tokens with spaces. Keep word boundaries in English,
    // punctuation, newlines and genuine repetitions, including adjacent identical words.
    static String captionText(String raw) {
        String text = raw.trim();
        if (text.indexOf(' ') < 0) return text;
        StringBuilder out = new StringBuilder(text.length());
        for (int i = 0; i < text.length();) {
            if (text.charAt(i) != ' ') {
                out.append(text.charAt(i++));
                continue;
            }
            int left = text.codePointBefore(i);
            while (text.charAt(i) == ' ') i++;
            int right = text.codePointAt(i);
            if (Character.isIdeographic(left) && Character.isIdeographic(right)) continue;
            if ("，。！？、：；…）】》”’.,!?:;)]".indexOf(right) >= 0 ||
                    "，。！？、：；…（【《“‘([".indexOf(left) >= 0) continue;
            out.append(' ');
        }
        return out.toString();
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
