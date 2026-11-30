package xyz.haoduoyu.personal;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;

final class VoicePcm {
    static final int RATE = 16000;
    static final int MAX_SAMPLES = 55 * RATE;

    static byte[] wav(short[] samples, int count) {
        if (count < 1 || count > MAX_SAMPLES || count > samples.length)
            throw new IllegalArgumentException("没有录到可识别的声音");
        int bytes = count * 2;
        ByteBuffer out = ByteBuffer.allocate(44 + bytes).order(ByteOrder.LITTLE_ENDIAN);
        out.put(ascii("RIFF")).putInt(36 + bytes).put(ascii("WAVE")).put(ascii("fmt "));
        out.putInt(16).putShort((short) 1).putShort((short) 1).putInt(RATE).putInt(RATE * 2);
        out.putShort((short) 2).putShort((short) 16).put(ascii("data")).putInt(bytes);
        out.asShortBuffer().put(samples, 0, count);
        return out.array();
    }

    private static byte[] ascii(String value) { return value.getBytes(StandardCharsets.US_ASCII); }
}
