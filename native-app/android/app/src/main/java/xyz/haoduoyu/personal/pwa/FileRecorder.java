package xyz.haoduoyu.personal.pwa;

import android.media.AudioRecordingConfiguration;
import android.media.MediaRecorder;
import android.os.Build;
import java.io.File;
import java.io.IOException;

/** The 5.2.5 whole recording: MediaRecorder from MIC to AAC in MPEG-4, 16 kHz mono, 32 kb/s. */
final class FileRecorder implements NativeRecording.Recorder {
    final MediaRecorder recorder = new MediaRecorder();

    /** Prepared ahead of the press, as in 5.2.5, so start() only opens the microphone. */
    FileRecorder(File file, Runnable failed) throws IOException {
        try {
            recorder.setAudioSource(MediaRecorder.AudioSource.MIC);
            recorder.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4);
            recorder.setAudioEncoder(MediaRecorder.AudioEncoder.AAC);
            recorder.setAudioChannels(1);
            recorder.setAudioSamplingRate(16000);
            recorder.setAudioEncodingBitRate(32000);
            recorder.setOutputFile(file.getAbsolutePath());
            recorder.setOnErrorListener((source, what, extra) -> failed.run());
            recorder.prepare();
        } catch (IOException | RuntimeException unavailable) {
            recorder.release();
            throw unavailable;
        }
    }

    @Override public void start() { recorder.start(); }
    @Override public void stop() { recorder.stop(); }
    @Override public void release() { recorder.release(); }

    @Override public boolean silenced() {
        if (Build.VERSION.SDK_INT < 29) return false;
        try {
            AudioRecordingConfiguration active = recorder.getActiveRecordingConfiguration();
            return active != null && active.isClientSilenced();
        } catch (RuntimeException unknown) {
            return false;
        }
    }
}
