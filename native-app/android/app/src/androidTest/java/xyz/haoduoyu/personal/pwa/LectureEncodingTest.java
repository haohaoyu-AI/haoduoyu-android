package xyz.haoduoyu.personal.pwa;

import android.app.Activity;
import android.app.Instrumentation;
import android.content.Context;
import android.content.Intent;
import android.media.AudioRecord;
import android.os.ParcelFileDescriptor;
import android.os.SystemClock;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.FileOutputStream;
import java.util.UUID;
import org.json.JSONObject;
import org.junit.Test;
import org.junit.runner.RunWith;
import static org.junit.Assert.*;

/** Separate instrumented debug process. The signed upgrade / microphone walkthrough runs first. */
@RunWith(AndroidJUnit4.class)
public class LectureEncodingTest {
    @Test public void encodeThreeHoursOfSpeechAndMeasureRawDeviceInputSeparately() throws Exception {
        Instrumentation test = InstrumentationRegistry.getInstrumentation();
        Context app = test.getTargetContext();
        Intent launch = new Intent(app, PwaShellActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                .putExtra(SyntheticBackend.EXTRA, SyntheticBackend.LOOPBACK);
        assertNotNull(SyntheticBackend.from(app, launch));
        // This fixture exists only in the disposable emulator. Networking is off throughout this run.
        byte[] speech = new byte[8 * LectureCapture.RATE * 2];
        ParcelFileDescriptor fd = test.getUiAutomation().executeShellCommand("cat /data/local/tmp/counting.pcm");
        try (DataInputStream file = new DataInputStream(new ParcelFileDescriptor.AutoCloseInputStream(fd))) {
            file.readFully(speech);
            assertEquals(-1, file.read());
        }
        Activity activity = test.startActivitySync(launch);
        try {
            SystemClock.sleep(3000);
            LectureStore store = new LectureStore(app);
            assertTrue(store.bind("audio-fixture", UUID.randomUUID().toString(), false));
            String id = UUID.randomUUID().toString();
            store.create(id, "原生编码合成报数");
            long[] firstSave = {0};
            LectureCapture encoder = new LectureCapture(store, id, (key, duration) -> {
                long start = SystemClock.elapsedRealtime();
                if (firstSave[0] == 0) SystemClock.sleep(3800);
                store.seal(key, duration);
                if (firstSave[0] == 0) firstSave[0] = SystemClock.elapsedRealtime() - start;
            });
            ByteArrayOutputStream device = new ByteArrayOutputStream(speech.length);
            int[] offset = {0};
            int[] previewCalls = {0};
            // A page that never takes a single piece, for three hours. The files below must not notice.
            CloudTap ignored = new CloudTap(id, UUID.randomUUID().toString());
            encoder.cloud = ignored;
            encoder.preview = (key, pcm, count, at) -> {
                assertEquals(0, at);
                assertEquals(id, key);
                assertTrue(count > 0);
                for (int i = 0; i < count; i++) assertEquals(speech[i], pcm[i]);
                previewCalls[0]++;
                throw new IllegalStateException("synthetic recognizer failure");
            };
            encoder.run((mic, buffer, count) -> {
                // First read eight actual seconds directly, before encoding, to see whether this
                // AVD provides audio at all. Then feed the encoder at its own maximum throughput.
                int n = mic.read(buffer, 0, count, AudioRecord.READ_NON_BLOCKING);
                if (n < 0) return n;
                if (device.size() < speech.length) {
                    if (n == 0) return 0;
                    device.write(buffer, 0, Math.min(n, speech.length - device.size()));
                    count = n;
                }
                int first = Math.min(speech.length - offset[0], count);
                System.arraycopy(speech, offset[0], buffer, 0, first);
                if (first < count) System.arraycopy(speech, 0, buffer, first, count - first);
                offset[0] = (offset[0] + count) % speech.length;
                return count;
            });
            assertEquals(1, previewCalls[0]);
            assertSame("One listener failing must not remove the other", ignored, encoder.cloud);
            assertEquals(0, ignored.base());
            assertTrue(ignored.taken() > 10000L * LectureCapture.RATE);
            int kept = 0;
            long last = -1;
            for (CloudTap.Chunk chunk; (chunk = ignored.poll()) != null; kept++) last = chunk.seq;
            assertEquals(CloudTap.RING, kept);
            assertEquals(ignored.taken() / CloudTap.SAMPLES - 1, last);
            assertEquals("", encoder.reason);
            assertTrue(firstSave[0] >= 3800);
            try (FileOutputStream stream = app.openFileOutput("slow-save.txt", Context.MODE_PRIVATE)) {
                stream.write(Long.toString(firstSave[0]).getBytes(java.nio.charset.StandardCharsets.US_ASCII));
            }
            assertEquals(speech.length, device.size());
            try (FileOutputStream stream = app.openFileOutput("device.pcm", Context.MODE_PRIVATE)) {
                device.writeTo(stream);
            }
            JSONObject result = store.read(id);
            assertEquals(LectureStore.LIMIT, result.getLong("saved"));
            assertEquals(36, result.getJSONArray("files").length());
            store.end(id);
        } finally {
            test.runOnMainSync(activity::finish);
        }
    }
}
