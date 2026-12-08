package xyz.haoduoyu.personal.pwa;

import android.media.MediaRecorder;
import java.io.File;
import java.io.IOException;

/** 5.2.5 whole-file capture, when the client does not request live audio. */
final class FileCapture implements NativeRecording.Capture {
    private final MediaRecorder recorder = new MediaRecorder();

    @Override public void start(File file, NativeRecording.ChunkSink unused, Runnable failed) throws IOException {
        recorder.setAudioSource(MediaRecorder.AudioSource.MIC);
        recorder.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4);
        recorder.setAudioEncoder(MediaRecorder.AudioEncoder.AAC);
        recorder.setAudioChannels(1);
        recorder.setAudioSamplingRate(16000);
        recorder.setAudioEncodingBitRate(32000);
        recorder.setOutputFile(file.getAbsolutePath());
        recorder.setOnErrorListener((source, what, extra) -> failed.run());
        recorder.prepare();
        recorder.start();
    }

    @Override public void stop() { recorder.stop(); }
    @Override public void release() { recorder.release(); }
}
