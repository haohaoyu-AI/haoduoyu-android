package xyz.haoduoyu.personal.pwa;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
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

    @Test public void rejectsWrongTypeEmptyAndOversize() {
        assertThrows(IOException.class, () -> new AudioStaging(cache.getRoot(), "audio/webm", "录音.apk", 1));
        assertThrows(IOException.class, () -> new AudioStaging(cache.getRoot(), "text/html", "录音.wav", 1));
        assertThrows(IOException.class, () -> new AudioStaging(cache.getRoot(), "audio/ogg", "录音.ogg", 0));
        assertThrows(IOException.class, () -> new AudioStaging(cache.getRoot(), "audio/mp4", "录音.m4a", Long.MAX_VALUE));
    }
}
