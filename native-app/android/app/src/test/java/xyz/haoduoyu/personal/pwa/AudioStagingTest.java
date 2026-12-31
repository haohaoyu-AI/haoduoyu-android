package xyz.haoduoyu.personal.pwa;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.Base64;

import static org.junit.Assert.*;

public class AudioStagingTest {
    @Rule public TemporaryFolder cache = new TemporaryFolder();

    @Test public void exactBytesOnlyAfterLastAcknowledgedChunk() throws IOException {
        int chunk = AudioStaging.CHUNK;
        byte[] source = new byte[chunk * 14 + 17];
        for (int i = 0; i < source.length; i++) source[i] = (byte) (i / chunk + i);
        try (AudioStaging audio = new AudioStaging(cache.getRoot(), "audio/mp4",
                "合成/录音-2026-12-31.m4a", source.length)) {
            assertEquals("合成_录音-2026-12-31.m4a", audio.name);
            assertEquals(0, cache.getRoot().list().length);
            String first = Base64.getEncoder().encodeToString(Arrays.copyOf(source, chunk));
            assertThrows(IOException.class, () -> audio.append(chunk, first));
            assertThrows(IOException.class, () -> audio.append(0, "AA=="));
            for (int offset = 0; offset < source.length; offset += chunk) {
                assertThrows(IOException.class, audio::verify);
                int end = Math.min(source.length, offset + chunk);
                assertEquals(end, audio.append(offset, Base64.getEncoder().encodeToString(
                        Arrays.copyOfRange(source, offset, end))));
                assertThrows(IOException.class, () -> audio.append(0, first));
            }
            assertThrows(IOException.class, () -> audio.append(source.length, "AA=="));
            ByteArrayOutputStream output = new ByteArrayOutputStream();
            audio.copyTo(output);
            assertArrayEquals(source, output.toByteArray());
        }
    }

    @Test public void existingWavRemainsIntactEvenWithWriteAccess() throws IOException {
        File existing = cache.newFile("existing.wav");
        byte[] original = Base64.getDecoder().decode(
                "UklGRiUAAABXQVZFZm10IBAAAAABAAEAQB8AAEAfAAABAAgAZGF0YQEAAACA");
        Files.write(existing.toPath(), original);
        try (AudioStaging audio = new AudioStaging(cache.getRoot(), "audio/wav", "new.wav", 3);
             RandomAccessFile output = new RandomAccessFile(existing, "rw")) {
            audio.append(0, "AQID");
            assertFalse(audio.writeIfEmpty(output.getChannel()));
        }
        assertArrayEquals(original, Files.readAllBytes(existing.toPath()));
    }

    @Test public void historicalAmrSavesOnceToEmptyTarget() throws IOException {
        byte[] amr = {'#', '!', 'A', 'M', 'R', '\n', 0x7c};
        File target = cache.newFile("history.amr");
        try (AudioStaging audio = new AudioStaging(cache.getRoot(), "audio/amr", "历史.AMR", amr.length);
             RandomAccessFile output = new RandomAccessFile(target, "rw")) {
            audio.append(0, Base64.getEncoder().encodeToString(amr));
            assertTrue(audio.writeIfEmpty(output.getChannel()));
            output.seek(0);
            assertFalse(audio.writeIfEmpty(output.getChannel()));
        }
        assertArrayEquals(amr, Files.readAllBytes(target.toPath()));
        assertThrows(AudioStaging.UnsupportedFormat.class,
                () -> new AudioStaging(cache.getRoot(), "audio/amr", "历史.wav", 1));
    }

    @Test public void allArchiveExtensionsHaveAnAudioType() throws IOException {
        String[] pairs = {"mp3:mpeg", "m4a:mp4", "mp4:mp4", "webm:webm", "ogg:ogg",
                "opus:ogg", "wav:wav", "aac:aac", "amr:amr", "flac:flac"};
        for (String pair : pairs) {
            String[] parts = pair.split(":");
            String name = "原声." + parts[0];
            try (AudioStaging audio = new AudioStaging(cache.getRoot(), "audio/" + parts[1], name, 1)) {
                assertEquals(name, audio.name);
            }
        }
    }

    @Test public void rejectsWrongTypeEmptyAndOversize() {
        assertThrows(IOException.class, () -> new AudioStaging(cache.getRoot(), "audio/webm", "录音.apk", 1));
        assertThrows(IOException.class, () -> new AudioStaging(cache.getRoot(), "text/html", "录音.wav", 1));
        assertThrows(IOException.class, () -> new AudioStaging(cache.getRoot(), "audio/ogg", "录音.ogg", 0));
        assertThrows(IOException.class, () -> new AudioStaging(cache.getRoot(), "audio/mp4", "录音.m4a", Long.MAX_VALUE));
    }
}
