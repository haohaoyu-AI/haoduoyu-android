package xyz.haoduoyu.personal.pwa;

import android.app.Activity;
import android.app.Instrumentation;
import android.content.Context;
import android.content.Intent;
import android.media.AudioFormat;
import android.media.AudioManager;
import android.media.AudioRecord;
import android.media.MediaRecorder;
import android.os.SystemClock;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import org.junit.Test;
import org.junit.runner.RunWith;
import static org.junit.Assert.*;

/** A different UID requests voice input in the foreground while the signed APK records. */
@RunWith(AndroidJUnit4.class)
public class CompetingMicrophoneTest {
    @Test public void brieflyOccupyMicrophone() {
        Instrumentation test = InstrumentationRegistry.getInstrumentation();
        Context app = test.getTargetContext();
        Intent launch = new Intent(app, PwaShellActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                .putExtra(SyntheticBackend.EXTRA, SyntheticBackend.LOOPBACK);
        assertNotNull(SyntheticBackend.from(app, launch));
        Activity activity = test.startActivitySync(launch);
        AudioManager audio = app.getSystemService(AudioManager.class);
        int original = audio.getRingerMode();
        boolean silent = "true".equals(InstrumentationRegistry.getArguments().getString("silent"));
        try {
            if (silent) audio.setRingerMode(AudioManager.RINGER_MODE_SILENT);
            SystemClock.sleep(1500);
            if (silent) assertEquals(AudioManager.RINGER_MODE_SILENT, audio.getRingerMode());
            int channel = AudioFormat.CHANNEL_IN_MONO, encoding = AudioFormat.ENCODING_PCM_16BIT;
            AudioRecord mic = new AudioRecord(MediaRecorder.AudioSource.VOICE_COMMUNICATION, 16000,
                    channel, encoding, Math.max(64000, AudioRecord.getMinBufferSize(16000, channel, encoding) * 2));
            try {
                mic.startRecording();
                assertEquals(AudioRecord.RECORDSTATE_RECORDING, mic.getRecordingState());
                byte[] buffer = new byte[2048];
                long until = SystemClock.elapsedRealtime() + 6000;
                while (SystemClock.elapsedRealtime() < until) assertTrue(mic.read(buffer, 0, buffer.length) > 0);
                if (silent) assertEquals(AudioManager.RINGER_MODE_SILENT, audio.getRingerMode());
            } finally { mic.release(); }
        } finally {
            if (silent) audio.setRingerMode(original);
            test.runOnMainSync(activity::finish);
        }
    }
}
