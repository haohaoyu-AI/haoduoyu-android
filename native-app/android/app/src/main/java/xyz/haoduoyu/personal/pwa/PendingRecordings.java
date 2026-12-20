package xyz.haoduoyu.personal.pwa;

import android.util.AtomicFile;
import android.util.Base64;
import org.json.JSONException;
import org.json.JSONObject;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.LinkedHashMap;

/** Completed clips keep their original id until the website confirms saving or they expire. */
final class PendingRecordings {
    static final long RETENTION_MS = 24 * 60 * 60 * 1000L;
    static final class Clip {
        final File audio;
        final JSONObject metadata;
        Clip(File audio, JSONObject metadata) { this.audio = audio; this.metadata = metadata; }

        JSONObject reply() throws IOException, JSONException {
            return new JSONObject(metadata.toString()).put("base64",
                    Base64.encodeToString(Files.readAllBytes(audio.toPath()), Base64.NO_WRAP));
        }

        File receipt() { return new File(audio.getParentFile(), audio.getName() + ".json"); }
        void delete() {
            audio.delete();
            new AtomicFile(receipt()).delete();
        }
    }

    final LinkedHashMap<String, Clip> clips = new LinkedHashMap<>();
    private final File directory;

    PendingRecordings(File directory) {
        this.directory = directory;
        directory.mkdirs();
        load(directory);
    }

    void load(File directory) {
        File[] files = directory.listFiles((dir, name) -> name.endsWith(".m4a"));
        if (files == null) return;
        for (File file : files) {
            File receipt = new File(directory, file.getName() + ".json");
            try {
                JSONObject metadata = new JSONObject(new String(new AtomicFile(receipt).readFully(), StandardCharsets.UTF_8));
                clips.put(metadata.getString("id"), new Clip(file, metadata));
            } catch (IOException | JSONException incomplete) {
                // No committed receipt means the previous process died during capture.
                file.delete();
                new AtomicFile(receipt).delete();
            }
        }
        prune();
    }

    File temporary() throws IOException { return File.createTempFile("voice-", ".m4a", directory); }

    void keep(File audio, JSONObject metadata) throws IOException {
        Clip clip = new Clip(audio, metadata);
        AtomicFile receipt = new AtomicFile(clip.receipt());
        FileOutputStream stream = receipt.startWrite();
        try {
            stream.write(metadata.toString().getBytes(StandardCharsets.UTF_8));
            receipt.finishWrite(stream);
        } catch (IOException error) {
            receipt.failWrite(stream);
            throw error;
        }
        clips.put(metadata.optString("id"), clip);
    }

    void acknowledge(String id) {
        Clip saved = clips.remove(id);
        if (saved != null) saved.delete();
    }

    void prune() {
        long cutoff = System.currentTimeMillis() - RETENTION_MS;
        clips.values().removeIf(clip -> {
            if (clip.metadata.optBoolean("textOnly") || clip.audio.lastModified() > cutoff) return false;
            clip.delete();
            return true;
        });
    }
}
