package xyz.haoduoyu.personal.pwa;

import android.media.MediaCodec;
import android.media.MediaCodecInfo;
import android.media.MediaFormat;
import android.media.MediaMuxer;
import android.os.SystemClock;

import java.io.FileDescriptor;
import java.io.IOException;
import java.nio.ByteBuffer;

/** Synchronous codec and MP4 writer, confined to the capture thread. */
final class AacFileWriter implements AutoCloseable {
    private final MediaCodec codec;
    private final MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
    private MediaMuxer muxer;
    private int track = -1;
    private long samples;

    AacFileWriter(FileDescriptor file) throws IOException {
        MediaFormat format = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, PcmCapture.RATE, 1);
        format.setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC);
        format.setInteger(MediaFormat.KEY_BIT_RATE, 32000);
        codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC);
        try {
            codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE);
            muxer = new MediaMuxer(file, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4);
            codec.start();
        } catch (IOException | RuntimeException failed) {
            close();
            throw failed;
        }
    }

    void write(byte[] pcm, int size) throws IOException {
        int offset = 0;
        while (offset < size) {
            int index = input();
            ByteBuffer buffer = codec.getInputBuffer(index);
            buffer.clear();
            int length = Math.min(buffer.remaining() & ~1, size - offset);
            if (length < 2) throw new IOException("Invalid PCM buffer");
            buffer.put(pcm, offset, length);
            codec.queueInputBuffer(index, 0, length, pts(), 0);
            samples += length / 2;
            offset += length;
            drain(false);
        }
    }

    private long pts() { return samples * 1000000L / PcmCapture.RATE; }

    private int input() throws IOException {
        long deadline = SystemClock.elapsedRealtime() + 1500;
        do {
            int index = codec.dequeueInputBuffer(10000);
            if (index >= 0) return index;
            drain(false);
        } while (SystemClock.elapsedRealtime() < deadline);
        throw new IOException("AAC input stalled");
    }

    void finish() throws IOException {
        codec.queueInputBuffer(input(), 0, 0, pts(), MediaCodec.BUFFER_FLAG_END_OF_STREAM);
        drain(true);
        if (track < 0 || samples == 0) throw new IOException("Empty AAC recording");
        muxer.stop();
    }

    private void drain(boolean ending) throws IOException {
        long deadline = SystemClock.elapsedRealtime() + 1500;
        do {
            int index = codec.dequeueOutputBuffer(info, ending ? 10000 : 0);
            if (index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                track = muxer.addTrack(codec.getOutputFormat());
                muxer.start();
            } else if (index >= 0) {
                if (info.size > 0 && (info.flags & MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0)
                    muxer.writeSampleData(track, codec.getOutputBuffer(index), info);
                codec.releaseOutputBuffer(index, false);
                if ((info.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) return;
            } else if (index == MediaCodec.INFO_TRY_AGAIN_LATER && !ending) {
                return;
            }
        } while (SystemClock.elapsedRealtime() < deadline);
        throw new IOException("AAC output stalled");
    }

    @Override public void close() {
        try { codec.release(); }
        finally { if (muxer != null) muxer.release(); }
    }
}
