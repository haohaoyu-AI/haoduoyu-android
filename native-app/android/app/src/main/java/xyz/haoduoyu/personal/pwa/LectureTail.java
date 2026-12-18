package xyz.haoduoyu.personal.pwa;

import android.media.MediaCodec;
import android.media.MediaFormat;
import android.media.MediaMuxer;
import java.io.*;
import java.nio.ByteBuffer;

/** MP4 writes its index at stop. Journal complete AAC packets until that index is durable. */
final class LectureTail implements Closeable {
    private final DataOutputStream output;
    private final FileOutputStream file;
    private int frames;

    LectureTail(File path, MediaFormat format) throws IOException {
        file = new FileOutputStream(path);
        output = new DataOutputStream(file);
        write(format.getByteBuffer("csd-0").duplicate());
    }

    void write(ByteBuffer data) throws IOException {
        byte[] bytes = new byte[data.remaining()];
        data.get(bytes);
        output.writeInt(bytes.length);
        output.write(bytes);
        if (++frames % 16 == 0) file.getFD().sync();
    }

    @Override public void close() throws IOException { output.close(); }

    private static ByteBuffer read(DataInputStream in) throws IOException {
        int size = in.readInt();
        if (size < 1 || size > 65536) throw new IOException("录音数据不完整");
        byte[] bytes = new byte[size];
        in.readFully(bytes);
        return ByteBuffer.wrap(bytes);
    }

    static boolean rebuild(File path, File target) throws IOException {
        if (!path.isFile()) return false;
        File temp = new File(path.getParentFile(), "recover.tmp");
        try (DataInputStream in = new DataInputStream(new BufferedInputStream(new FileInputStream(path)))) {
            MediaFormat format = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, LectureCapture.RATE, 1);
            format.setByteBuffer("csd-0", read(in));
            ByteBuffer packet = read(in);
            MediaMuxer mux = new MediaMuxer(temp.getPath(), MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4);
            try {
                int track = mux.addTrack(format);
                mux.start();
                MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
                int frame = 0;
                while (true) {
                    info.set(0, packet.remaining(), frame++ * LectureCapture.FRAME_MS * 1000L, MediaCodec.BUFFER_FLAG_KEY_FRAME);
                    mux.writeSampleData(track, packet, info);
                    try { packet = read(in); }
                    catch (EOFException partialLastPacket) { break; }
                }
                mux.stop();
            } finally { mux.release(); }
            if (LectureStore.playable(temp) <= 0 || !temp.renameTo(target)) throw new IOException("录音恢复失败");
            return true;
        } catch (EOFException noPacket) { return false; }
    }
}
