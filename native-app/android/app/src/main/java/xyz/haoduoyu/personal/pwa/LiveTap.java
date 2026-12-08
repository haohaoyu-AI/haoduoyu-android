package xyz.haoduoyu.personal.pwa;

import android.media.AudioFormat;
import android.media.AudioRecord;
import android.media.AudioRecordingConfiguration;
import android.media.MediaRecorder;
import android.os.Build;
import android.os.Process;
import java.util.function.Consumer;

/**
 * A second microphone client that only feeds live captions. Android 10 and later let one app run it
 * beside the whole recording; if it cannot, only the captions stop.
 */
final class LiveTap implements NativeRecording.Tap {
    private static final int BLOCK_BYTES = NativeRecording.RATE / 10 * 2; // 100 ms of 16-bit mono
    private final Object lock = new Object();
    private AudioRecord mic; // guarded by lock; only the worker thread releases it
    private volatile boolean running;
    private Thread worker;

    @Override public void start(NativeRecording.ChunkSink sink, Consumer<String> failed) {
        running = true;
        worker = new Thread(() -> capture(sink, failed), "voice-live-tap");
        worker.start();
    }

    private void capture(NativeRecording.ChunkSink sink, Consumer<String> failed) {
        Process.setThreadPriority(Process.THREAD_PRIORITY_AUDIO);
        AudioRecord record;
        try {
            int minimum = AudioRecord.getMinBufferSize(NativeRecording.RATE, AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT);
            if (minimum <= 0) throw new IllegalStateException("PCM16 microphone unavailable");
            record = new AudioRecord(MediaRecorder.AudioSource.MIC, NativeRecording.RATE, AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT, Math.max(minimum, NativeRecording.RATE * 2));
        } catch (RuntimeException unavailable) {
            if (running) failed.accept("M1");
            return;
        }
        if (record.getState() != AudioRecord.STATE_INITIALIZED) {
            record.release();
            if (running) failed.accept("M1");
            return;
        }
        synchronized (lock) {
            if (!running) { record.release(); return; }
            mic = record;
        }
        try {
            try {
                record.startRecording();
            } catch (RuntimeException refused) {
                if (running) failed.accept("M2");
                return;
            }
            if (record.getRecordingState() != AudioRecord.RECORDSTATE_RECORDING) {
                if (running) failed.accept("M2");
                return;
            }
            byte[] pcm = new byte[BLOCK_BYTES];
            int filled = 0;
            while (running) {
                int count = record.read(pcm, filled, pcm.length - filled, AudioRecord.READ_BLOCKING);
                if (count <= 0) {
                    if (!running) break;
                    failed.accept("M5");
                    return;
                }
                filled += count;
                if (filled == pcm.length) {
                    sink.accept(pcm, filled);
                    filled = 0;
                }
            }
            // stop() unblocked the last read: hand over its partial block so the counts stay exact.
            if (filled > 0) sink.accept(pcm, filled);
        } finally {
            synchronized (lock) { mic = null; }
            record.release();
        }
    }

    private void halt() {
        running = false;
        synchronized (lock) {
            if (mic == null) return;
            try { mic.stop(); } catch (RuntimeException alreadyStopped) { /* The worker is already leaving. */ }
        }
    }

    @Override public boolean stop() {
        halt();
        if (worker == null) return true;
        try { worker.join(1000); }
        catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); }
        return !worker.isAlive();
    }

    @Override public void release() { halt(); }

    @Override public boolean silenced() {
        if (Build.VERSION.SDK_INT < 29) return false;
        synchronized (lock) {
            if (mic == null) return false;
            try {
                AudioRecordingConfiguration active = mic.getActiveRecordingConfiguration();
                return active != null && active.isClientSilenced();
            } catch (RuntimeException unknown) {
                return false;
            }
        }
    }
}
