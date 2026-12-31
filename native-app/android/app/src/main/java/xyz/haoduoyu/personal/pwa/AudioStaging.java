package xyz.haoduoyu.personal.pwa;

import java.io.Closeable;
import java.io.File;
import java.io.IOException;
import java.io.OutputStream;
import java.io.RandomAccessFile;
import java.nio.channels.Channels;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.Locale;

/** One ordered Blob, held by an anonymous file descriptor until the system picker returns. */
final class AudioStaging implements Closeable {
    static final int CHUNK = 192 * 1024;
    private final long size;
    private final RandomAccessFile file;
    final String mime, name;

    AudioStaging(File cache, String mime, String name, long size) throws IOException {
        if (name.length() > 1024 || size <= 0 || size > 2L * 1024 * 1024 * 1024) throw new IOException();
        this.size = size;
        this.mime = mime;
        this.name = safeName(mime, name);
        File temp = File.createTempFile("audio-export-", ".tmp", cache);
        file = new RandomAccessFile(temp, "rw");
        // No pathname remains even if Android kills the process during transfer.
        if (!temp.delete()) {
            file.close();
            throw new IOException();
        }
    }

    static final class UnsupportedFormat extends IOException { }

    private static String safeName(String mime, String name) throws IOException {
        String extensions;
        switch (mime) {
            case "audio/mp4": case "audio/x-m4a": extensions = "m4a|mp4"; break;
            case "audio/webm": extensions = "webm"; break;
            case "audio/wav": case "audio/x-wav": extensions = "wav"; break;
            case "audio/ogg": case "audio/opus": extensions = "ogg|opus"; break;
            case "audio/mpeg": extensions = "mp3"; break;
            case "audio/aac": extensions = "aac"; break;
            case "audio/flac": extensions = "flac"; break;
            case "audio/amr": extensions = "amr"; break;
            default: throw new UnsupportedFormat();
        }
        String clean = name.replaceAll("[\\\\/:*?\"<>|\\p{Cc}\\p{Cf}]", "_").trim();
        int dot = clean.lastIndexOf('.');
        if (dot <= 0 || clean.startsWith(".")
                || !clean.substring(dot + 1).toLowerCase(Locale.ROOT).matches(extensions)) throw new UnsupportedFormat();
        // Preserve the date and extension when a title exceeds filesystem limits.
        while (clean.getBytes(StandardCharsets.UTF_8).length > 240)
            clean = clean.substring(clean.offsetByCodePoints(0, 1));
        return clean;
    }

    long append(long offset, String encoded) throws IOException {
        if (offset != file.getFilePointer() || offset >= size || encoded.length() > CHUNK * 4 / 3)
            throw new IOException();
        byte[] bytes = Base64.getDecoder().decode(encoded);
        if (bytes.length != Math.min(CHUNK, size - offset)) throw new IOException();
        file.write(bytes);
        return file.getFilePointer();
    }

    void verify() throws IOException {
        if (file.length() != size) throw new IOException();
    }

    boolean writeIfEmpty(FileChannel target) throws IOException {
        if (target.size() != 0 || target.position() != 0) return false;
        try {
            copyTo(Channels.newOutputStream(target));
            target.force(true);
            if (target.size() != size) throw new IOException();
            return true;
        } catch (IOException | RuntimeException failed) {
            // Only undo our own partial copy on the same, initially empty descriptor.
            if (target.position() > 0 && target.position() == target.size()) target.truncate(0);
            throw failed;
        }
    }

    void copyTo(OutputStream output) throws IOException {
        verify();
        file.seek(0);
        byte[] buffer = new byte[65536];
        long copied = 0;
        for (int count; (count = file.read(buffer)) != -1; ) {
            output.write(buffer, 0, count);
            copied += count;
        }
        if (copied != size) throw new IOException();
        output.flush();
    }

    @Override public void close() throws IOException { file.close(); }
}
