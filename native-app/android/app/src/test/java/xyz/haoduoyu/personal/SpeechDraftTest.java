package xyz.haoduoyu.personal;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import org.junit.Test;
import static org.junit.Assert.*;

public final class SpeechDraftTest {
    @Test public void replacesOnlyTheRecordedSelectionAndKeepsNotePunctuation() {
        SpeechDraft note = new SpeechDraft("前占位后", 3, 1, false);
        assertEquals(1, note.start);
        assertEquals(3, note.end);
        assertEquals("新句。", note.insertion("前占位后", " 新句。 "));
        assertEquals("新句", new SpeechDraft("", 0, 0, true).insertion("", "新句。。"));
        assertEquals(" beta", new SpeechDraft("alpha", -1, -1, true).insertion("alpha", "beta"));
    }

    @Test public void changedDraftEmptySpeechAndOverflowKeepOriginalText() {
        assertNull(new SpeechDraft("原稿", 0, 2, false).insertion("已编辑", "新句"));
        assertNull(new SpeechDraft("原稿", 0, 2, true).insertion("原稿", "。"));
        String full = new String(new char[499]).replace('\0','甲');
        assertNull(new SpeechDraft(full, 499, 499, true).insertion(full, "乙丙"));
        assertEquals("乙", new SpeechDraft(full, 499, 499, true).insertion(full, "乙"));
    }

    @Test public void speechPacketIsMono16BitPcmWithOnlyCapturedSamples() {
        byte[] wav = VoicePcm.wav(new short[]{42, -42, 100}, 2);
        ByteBuffer b = ByteBuffer.wrap(wav).order(ByteOrder.LITTLE_ENDIAN);
        assertEquals("RIFF", new String(wav, 0, 4, StandardCharsets.US_ASCII));
        assertEquals("WAVE", new String(wav, 8, 4, StandardCharsets.US_ASCII));
        assertEquals(40, b.getInt(4));
        assertEquals(16000, b.getInt(24));
        assertEquals(16, b.getShort(34));
        assertEquals(4, b.getInt(40));
        assertEquals(42, b.getShort(44));
        assertEquals(-42, b.getShort(46));
        assertThrows(IllegalArgumentException.class, () -> VoicePcm.wav(new short[1], 0));
        assertThrows(IllegalArgumentException.class, () -> VoicePcm.wav(new short[1], 2));
    }
}
