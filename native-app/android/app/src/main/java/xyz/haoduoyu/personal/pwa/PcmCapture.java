package xyz.haoduoyu.personal.pwa;

import android.media.AudioFormat;
import android.media.AudioRecord;
import android.media.MediaRecorder;
import android.media.audiofx.AutomaticGainControl;
import android.media.audiofx.NoiseSuppressor;
import android.os.Process;

import java.io.File;
import java.io.IOException;
import java.io.FileOutputStream;

/** A single mono PCM16 input feeds both the durable recording and optional live chunks. */
final class PcmCapture implements NativeRecording.Capture {
    static final int RATE = 16000;
    private static final int BLOCK_BYTES = RATE / 10 * 2;
    private final AudioRecord mic;
    private AutomaticGainControl gain;
    private NoiseSuppressor suppressor;
    private Thread worker;
    private volatile boolean running;
    private volatile boolean discard;
    private volatile Exception failure;

    PcmCapture() throws IOException {
        int minimum = AudioRecord.getMinBufferSize(RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT);
        if (minimum <= 0) throw new IOException("PCM16 microphone unavailable");
        // Leave room for codec startup and scheduler jitter without losing the beginning.
        mic = new AudioRecord(MediaRecorder.AudioSource.MIC, RATE, AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT, Math.max(minimum, RATE * 2));
        if (mic.getState() != AudioRecord.STATE_INITIALIZED) {
            mic.release();
            throw new IOException("Microphone unavailable");
        }
        try {
            if (AutomaticGainControl.isAvailable()) {
                gain = AutomaticGainControl.create(mic.getAudioSessionId());
                if (gain != null) gain.setEnabled(true);
            }
        } catch (RuntimeException unavailable) { /* Optional device effect. */ }
        try {
            if (NoiseSuppressor.isAvailable()) {
                suppressor = NoiseSuppressor.create(mic.getAudioSessionId());
                if (suppressor != null) suppressor.setEnabled(true);
            }
        } catch (RuntimeException unavailable) { /* Optional device effect. */ }
    }

    @Override public void start(File file, NativeRecording.ChunkSink chunk, Runnable failed) throws IOException {
        mic.startRecording();
        if (mic.getRecordingState() != AudioRecord.RECORDSTATE_RECORDING) throw new IOException("Microphone did not start");
        FileOutputStream output = new FileOutputStream(file);
        running = true;
        worker = new Thread(() -> {
            try (FileOutputStream owned = output; AacFileWriter encoder = new AacFileWriter(owned.getFD())) {
                Process.setThreadPriority(Process.THREAD_PRIORITY_AUDIO);
                byte[] pcm = new byte[BLOCK_BYTES];
                int filled = 0;
                while (running) {
                    int count = mic.read(pcm, filled, pcm.length - filled, AudioRecord.READ_BLOCKING);
                    if (count <= 0) {
                        if (running) throw new IOException("PCM read failed: " + count);
                        break;
                    }
                    filled += count;
                    if (filled == pcm.length) {
                        encoder.write(pcm, filled);
                        if (chunk != null) chunk.accept(pcm, filled);
                        filled = 0;
                    }
                }
                if (!discard) {
                    if (filled > 0) {
                        encoder.write(pcm, filled);
                        if (chunk != null) chunk.accept(pcm, filled);
                    }
                    encoder.finish();
                }
            } catch (IOException | RuntimeException error) {
                failure = error;
                if (running) failed.run();
            }
        }, "voice-pcm-aac");
        worker.start();
    }

    private void halt() {
        if (running) {
            running = false;
            mic.stop();
        }
    }

    @Override public void stop() throws IOException {
        halt();
        try { worker.join(1800); }
        catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IOException(interrupted);
        }
        if (worker.isAlive() || failure != null) throw new IOException("Failed to finish AAC", failure);
    }

    @Override public void release() {
        discard = true;
        try { halt(); }
        finally {
            if (gain != null) gain.release();
            if (suppressor != null) suppressor.release();
            mic.release();
        }
    }
}
