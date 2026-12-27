package xyz.haoduoyu.personal.pwa;

import android.app.Instrumentation;
import android.content.Context;
import android.media.AudioManager;
import android.media.AudioRecordingConfiguration;
import android.os.*;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import java.io.DataInputStream;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicLong;
import org.json.JSONObject;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.Test;
import org.junit.runner.RunWith;
import static org.junit.Assert.*;

/** No network or microphone access for the decoder, even on a device with no speech provider. */
@RunWith(AndroidJUnit4.class)
public class OfflineCaptionTest {
    @Test public void mandarinAfterThirtyOneSecondsOfSilenceWithoutAnyMicClient() throws Exception {
        Instrumentation test = InstrumentationRegistry.getInstrumentation();
        Context app = test.getTargetContext();
        byte[] speech = new byte[8 * 32000];
        ParcelFileDescriptor fd = test.getUiAutomation().executeShellCommand("cat /data/local/tmp/counting.pcm");
        try (DataInputStream file = new DataInputStream(new ParcelFileDescriptor.AutoCloseInputStream(fd))) {
            file.readFully(speech);
        }
        AtomicBoolean mic = new AtomicBoolean();
        Handler main = new Handler(Looper.getMainLooper());
        AudioManager audio = app.getSystemService(AudioManager.class);
        AudioManager.AudioRecordingCallback observer = new AudioManager.AudioRecordingCallback() {
            @Override public void onRecordingConfigChanged(List<AudioRecordingConfiguration> clients) {
                if (!clients.isEmpty()) mic.set(true);
            }
        };
        audio.registerAudioRecordingCallback(observer, main);
        try {
            JSONObject report = new JSONObject();
            report.put("first_pcm_to_chinese_ms", recognize(test, app, main, speech, 0));
            report.put("repeat_pcm_to_chinese_ms", recognize(test, app, main, speech, 0));
            report.put("after_31s_silence_ms", recognize(test, app, main, speech, 310));
            assertFalse("Decoder opened a microphone", mic.get());
            assertTrue(audio.getActiveRecordingConfigurations().isEmpty());
            report.put("new_mic_clients", 0);
            try (FileOutputStream stream = app.openFileOutput("decoder-times.json", Context.MODE_PRIVATE)) {
                stream.write(report.toString().getBytes(StandardCharsets.UTF_8));
            }
        } finally {
            audio.unregisterAudioRecordingCallback(observer);
        }
    }

    private long recognize(Instrumentation test, Context app, Handler main, byte[] speech,
                           int silentBlocks) throws Exception {
        String id = UUID.randomUUID().toString();
        CountDownLatch words = new CountDownLatch(1);
        AtomicBoolean ended = new AtomicBoolean();
        AtomicLong first = new AtomicLong();
        // Exercise the long-recording protocol (including the real decoder's
        // packet IDs) after silence. Keep the first two short preview probes.
        CaptionSignal longTake = silentBlocks > 0 ? new CaptionSignal() : null;
        PhonePreview preview = new PhonePreview(app, main, event -> {
            if (event.optBoolean("end")) ended.set(true);
            if (event.optString("text").matches(".*[一-龥].*")) {
                first.compareAndSet(0, SystemClock.elapsedRealtime());
                words.countDown();
            }
        }, longTake);
        try {
            test.runOnMainSync(() -> preview.start(id));
            byte[] block = new byte[3200];
            for (int i = 0; i < silentBlocks; i++) {
                preview.offer(id, block, block.length, (long) i * block.length / 2);
                SystemClock.sleep(100);
                assertFalse("Decoder stopped during silence", ended.get());
            }
            if (longTake != null) test.runOnMainSync(() -> assertEquals(0, longTake.resets()));
            assertEquals(1, words.getCount());
            long began = SystemClock.elapsedRealtime();
            for (int i = 0; i < speech.length; i += block.length) {
                System.arraycopy(speech, i, block, 0, block.length);
                preview.offer(id, block, block.length, ((long) silentBlocks * block.length + i) / 2);
                SystemClock.sleep(100);
            }
            assertTrue("No Chinese response to synthetic counting", words.await(5, TimeUnit.SECONDS));
            assertFalse(ended.get());
            return first.get() - began;
        } finally {
            test.runOnMainSync(preview::stop);
        }
    }
}
