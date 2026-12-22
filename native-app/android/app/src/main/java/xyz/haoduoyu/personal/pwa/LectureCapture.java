package xyz.haoduoyu.personal.pwa;

import android.annotation.SuppressLint;
import android.media.*;
import android.os.Build;
import android.os.SystemClock;
import java.io.IOException;
import java.nio.ByteBuffer;

/** One continuous PCM input and AAC encoder per uninterrupted stretch. Rotate only the MP4 container. */
final class LectureCapture {
    static final int RATE = 16000, FRAME_MS = 64, FILE_MS = 300000;
    // Five minutes is 4687.5 AAC frames. Alternate the rounding so 36 files cover exactly 3 hours.
    static int framesFor(int index) { return FILE_MS / FRAME_MS + (index % 2 == 0 ? 1 : 0); }
    final LectureStore store;
    final String id;
    private MediaCodec codec;
    private MediaMuxer muxer;
    private LectureTail journal;
    private MediaFormat format;
    private int track, frames, fileIndex;
    private long saved, samples, lastOutput;
    private final FileSaver saver;
    private final MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
    interface Preview {
        /** On the capture thread. "at" is the position of the first sample in this capture. */
        void offer(String id, byte[] pcm, int count, long at);
    }
    // The phone's own recognizer, and the website while it listens. Neither can stop the other.
    volatile Preview preview, cloud;
    volatile int level;
    volatile boolean stop;
    volatile long elapsed;
    volatile boolean last;
    volatile String reason = "";

    LectureCapture(LectureStore store, String id) {
        this(store, id, store::seal);
    }

    interface FileSaver {
        void seal(String id, long duration) throws IOException;
    }

    LectureCapture(LectureStore store, String id, FileSaver saver) {
        this.store = store;
        this.id = id;
        this.saver = saver;
        saved = elapsed = store.read(id).optLong("saved");
        last = store.read(id).optJSONArray("files").length() >= LectureStore.FILES - 1;
    }

    interface PcmReader {
        int read(AudioRecord microphone, byte[] target, int count);
    }

    void run() {
        run((mic, target, count) -> mic.read(target, 0, count, AudioRecord.READ_NON_BLOCKING));
    }

    @SuppressLint("MissingPermission")
    void run(PcmReader input) {
        AudioRecord mic = null;
        try {
            if (store.root.getUsableSpace() < 12L * 1024 * 1024) throw new IOException("空间不足，请腾出空间后继续");
            MediaFormat config = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, RATE, 1);
            config.setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC);
            config.setInteger(MediaFormat.KEY_BIT_RATE, 32000);
            codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC);
            codec.configure(config, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE);
            codec.start();
            int min = AudioRecord.getMinBufferSize(RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT);
            // Eight seconds of mono PCM16 lets the device keep capturing through a slow file save.
            mic = new AudioRecord(MediaRecorder.AudioSource.MIC, RATE, AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT, Math.max(8 * RATE * 2, min * 2));
            if (stop) return;
            mic.startRecording();
            if (mic.getRecordingState() != AudioRecord.RECORDSTATE_RECORDING) throw new IOException("麦克风不可用，请点继续");
            read(mic, input);
        } catch (IOException failure) {
            reason = "录音中断，检查麦克风和可用空间后可继续";
        } catch (RuntimeException failure) {
            reason = "录音中断，请检查麦克风权限和手机空间";
        } finally {
            if (mic != null) mic.release();
            if (codec != null) codec.release();
            try { seal(); }
            catch (IOException | RuntimeException error) { reason = "录音末尾未能保存，请检查手机空间"; }
        }
    }

    private void read(AudioRecord mic, PcmReader input) throws IOException {
        final long start = saved;
        AudioManager audio = store.app.getSystemService(AudioManager.class);
        long emptySince = -1, check = 0;
        long capacity = (LectureStore.FILES - store.read(id).optJSONArray("files").length()) * (long) FILE_MS;
        long maxSamples = Math.min(capacity, LectureStore.LIMIT - start) * RATE / 1000;
        byte[] buffer = new byte[2048];
        boolean measuring = SyntheticBackend.from(store.app, null) != null;
        while (!stop && samples < maxSamples) {
            long now = SystemClock.elapsedRealtime();
            if (now >= check) {
                check = now + 250;
                // Some devices supply silent samples without flagging this client as silenced.
                if (LectureInterruption.inCall(audio.getMode())) {
                    reason = "通话打断了录音，挂断后点「继续」。";
                    break;
                }
                if (silenced(mic) || mic.getRecordingState() != AudioRecord.RECORDSTATE_RECORDING) {
                    reason = "麦克风被占用，空闲后点「继续」。";
                    break;
                }
            }
            int size = input.read(mic, buffer, (int)Math.min(buffer.length, 2 * (maxSamples - samples)));
            if (size < 0) { reason = "麦克风已断开，请点继续"; break; }
            if (size == 0) {
                // Count only consecutive empty reads. A slow seal between successful reads is safe.
                if (emptySince < 0) emptySince = now;
                if (now - emptySince >= 3000) { reason = "麦克风已断开，请检查设备后继续"; break; }
                SystemClock.sleep(24);
                continue;
            }
            emptySince = -1;
            // Only the isolated AVD reports timestamps. An empty or muted mic
            // must never count as speech when measuring first-word latency.
            if (measuring) {
                if (samples == 0) android.util.Log.i("RecordingProbe", "pcm " + System.currentTimeMillis());
                for (int i = 1; i < size; i += 2) {
                    if (Math.abs((buffer[i] << 8) | (buffer[i - 1] & 255)) > 200) {
                        android.util.Log.i("RecordingProbe", "signal " + System.currentTimeMillis());
                        measuring = false;
                        break;
                    }
                }
                if (samples >= 10L * RATE) measuring = false;
            }
            feed(buffer, size);
            level = Math.max(CaptionSignal.level(buffer, size), level * 7 / 8);
            Preview online = cloud;
            if (online != null) {
                try { online.offer(id, buffer, size, samples); }
                catch (RuntimeException unavailable) { if (cloud == online) cloud = null; }
            }
            Preview sink = preview;
            if (sink != null) {
                try { sink.offer(id, buffer, size, samples); }
                catch (RuntimeException unavailable) { if (preview == sink) preview = null; }
            }
            samples += size / 2;
            elapsed = start + samples * 1000 / RATE;
        }
        mic.stop();
        if (samples > 0 && saved < LectureStore.LIMIT && !LectureStore.full(store.read(id))) {
            feed(buffer, 0);
            long waiting = SystemClock.elapsedRealtime();
            while (!drain(10000)) checkEncoder(waiting);
        }
    }

    private boolean silenced(AudioRecord mic) {
        if (Build.VERSION.SDK_INT < 29) return false;
        AudioRecordingConfiguration active = mic.getActiveRecordingConfiguration();
        return active != null && active.isClientSilenced();
    }

    private void checkEncoder(long waiting) throws IOException {
        if (SystemClock.elapsedRealtime() - Math.max(waiting, lastOutput) >= 2500)
            throw new IOException("录音编码中断，请继续");
    }

    private void feed(byte[] buffer, int length) throws IOException {
        long waiting = SystemClock.elapsedRealtime();
        int index;
        while ((index = codec.dequeueInputBuffer(10000)) < 0) {
            drain(0);
            checkEncoder(waiting);
        }
        ByteBuffer input = codec.getInputBuffer(index);
        input.clear();
        input.put(buffer, 0, length);
        codec.queueInputBuffer(index, 0, length, samples * 1000000L / RATE,
                length == 0 ? MediaCodec.BUFFER_FLAG_END_OF_STREAM : 0);
        if (length > 0) drain(0);
    }

    private boolean drain(long timeout) throws IOException {
        while (true) {
            int index = codec.dequeueOutputBuffer(info, timeout);
            if (index == MediaCodec.INFO_TRY_AGAIN_LATER) return false;
            if (index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) format = codec.getOutputFormat();
            if (index < 0) continue;
            try {
                if (info.size > 0 && (info.flags & MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0 && saved < LectureStore.LIMIT) {
                    if (muxer == null) {
                        int seq = store.read(id).optJSONArray("files").length() + 1;
                        journal = new LectureTail(store.packets(id, seq), format);
                        muxer = new MediaMuxer(store.tail(id).getPath(), MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4);
                        track = muxer.addTrack(format);
                        muxer.start();
                    }
                    info.presentationTimeUs = frames * FRAME_MS * 1000L;
                    ByteBuffer packet = codec.getOutputBuffer(index);
                    journal.write(packet.duplicate());
                    muxer.writeSampleData(track, packet, info);
                    if (++frames >= framesFor(fileIndex)) {
                        seal();
                        org.json.JSONObject row = store.read(id);
                        if (LectureStore.full(row)) { stop = true; return true; }
                        last = row.optJSONArray("files").length() >= LectureStore.FILES - 1;
                        if (store.root.getUsableSpace() < 12L * 1024 * 1024) {
                            reason = "空间不足，请腾出空间后继续";
                            stop = true;
                        }
                    }
                }
                if ((info.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) return true;
            } finally {
                codec.releaseOutputBuffer(index, false);
                // Output made progress. Start counting stalls only after muxing and saving finish.
                lastOutput = SystemClock.elapsedRealtime();
            }
        }
    }

    private void seal() throws IOException {
        MediaMuxer file = muxer;
        muxer = null;
        if (journal != null) {
            journal.close();
            journal = null;
        }
        if (file == null) return;
        try { file.stop(); } finally { file.release(); }
        long duration = frames == framesFor(fileIndex) ? FILE_MS : Math.max(1, elapsed - saved);
        fileIndex++;
        frames = 0;
        saver.seal(id, duration);
        saved += duration;
    }
}
