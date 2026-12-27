package xyz.haoduoyu.personal.pwa;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import org.junit.Test;
import static org.junit.Assert.*;

/** Synthetic PCM only. One block is 64 ms, the size the recorder sends to the decoder. */
public class CaptionSignalTest {
    static final int BLOCK = LectureCapture.RATE * LectureCapture.FRAME_MS / 1000;
    static final int MINUTE = 60000 / LectureCapture.FRAME_MS;

    interface Sound { byte[] block(int index); }

    private interface Wave { double at(int sample); }

    private static byte[] pcm(int index, Wave wave) {
        byte[] result = new byte[BLOCK * 2];
        for (int i = 0; i < BLOCK; i++) {
            int value = (int) Math.max(-32768, Math.min(32767, wave.at(index * BLOCK + i)));
            result[2 * i] = (byte) value;
            result[2 * i + 1] = (byte) (value >> 8);
        }
        return result;
    }

    private static double sine(double hertz, int sample) {
        return Math.sin(2 * Math.PI * hertz * sample / LectureCapture.RATE);
    }

    /** Syllables of about a quarter of a second with short gaps that fall back to the room. */
    static byte[] speech(int index) {
        double loud = index % 6 < 4 ? 8000 : 40;
        return pcm(index, i -> loud * sine(180, i));
    }

    /** A fan or an air conditioner. */
    static byte[] noise(int index) {
        Random random = new Random(index);
        return pcm(index, i -> 900 * random.nextGaussian());
    }

    /** A sustained chord with vibrato. */
    static byte[] music(int index) {
        return pcm(index, i -> (3000 + 700 * sine(5, i)) * (sine(220, i) + sine(277, i) + sine(330, i)) / 1.5);
    }

    private static byte[] mix(byte[] one, byte[] two) {
        byte[] result = new byte[one.length];
        for (int i = 0; i < one.length; i += 2) {
            int value = ((one[i + 1] << 8) | (one[i] & 255)) + ((two[i + 1] << 8) | (two[i] & 255));
            value = Math.max(-32768, Math.min(32767, value));
            result[i] = (byte) value;
            result[i + 1] = (byte) (value >> 8);
        }
        return result;
    }

    /** Blocks at which the signal asked for a reset. */
    private static List<Integer> stalls(CaptionSignal signal, Sound sound, int from, int blocks) {
        List<Integer> result = new ArrayList<>();
        for (int i = from; i < from + blocks; i++) if (signal.stalled(sound.block(i), "", false)) result.add(i);
        return result;
    }

    @Test public void steadyNoiseAndSustainedMusicAreNeverSpeech() {
        for (Sound sound : new Sound[]{CaptionSignalTest::noise, CaptionSignalTest::music}) {
            assertTrue(CaptionSignal.level(sound.block(0), BLOCK * 2) > 100);
            assertEquals(new ArrayList<Integer>(), stalls(new CaptionSignal(), sound, 0, 10 * MINUTE));
        }
    }

    @Test public void noiseStartingInAQuietRoomBecomesTheNewFloor() {
        CaptionSignal signal = new CaptionSignal();
        assertEquals(0, stalls(signal, i -> new byte[BLOCK * 2], 0, MINUTE).size());
        assertEquals(0, stalls(signal, CaptionSignalTest::noise, MINUTE, 10 * MINUTE).size());
    }

    @Test public void speechAfterNoiseIsStillNoticed() {
        CaptionSignal signal = new CaptionSignal();
        assertEquals(0, stalls(signal, CaptionSignalTest::noise, 0, MINUTE).size());
        List<Integer> found = stalls(signal, i -> mix(noise(i), speech(i)), MINUTE, 20000 / LectureCapture.FRAME_MS);
        assertEquals("Speech over a fan without a single word", 1, found.size());
    }

    @Test public void fruitlessResetsStopUntilNewWordsRestoreTheShortWait() {
        CaptionSignal signal = new CaptionSignal();
        List<Integer> found = stalls(signal, CaptionSignalTest::speech, 0, 10 * MINUTE);
        assertEquals("" + found, CaptionSignal.MAX_RESETS, found.size());
        assertTrue("First reset within 15 s", found.get(0) < 15000 / LectureCapture.FRAME_MS);
        for (int i = 1; i < 4; i++) {
            int before = found.get(i - 1) - (i == 1 ? 0 : found.get(i - 2));
            assertTrue("" + found, found.get(i) - found.get(i - 1) > before);
        }
        assertFalse(signal.stalled(speech(0), "新字", false));
        assertEquals(1, stalls(signal, CaptionSignalTest::speech, 1, 15000 / LectureCapture.FRAME_MS).size());
    }

    @Test public void quietSyllablesInsideEquallyLoudBlocksStillCountWhileSilenceDoesNot() {
        CaptionSignal signal = new CaptionSignal();
        assertTrue(stalls(signal, i -> new byte[BLOCK * 2], 0, MINUTE).isEmpty());
        // Each 64 ms block has the same level below the old threshold. A much
        // quieter 16 ms gap is visible only inside the block.
        Sound soft = index -> pcm(index, i -> (i % BLOCK < BLOCK / 4 ? 5 : 140) * sine(250, i));
        assertTrue(CaptionSignal.level(soft.block(0), BLOCK * 2) < 100);
        assertEquals(1, stalls(signal, soft, MINUTE, 15000 / LectureCapture.FRAME_MS).size());
        assertTrue(stalls(signal, i -> new byte[BLOCK * 2], 0, 3 * MINUTE).isEmpty());
    }

    @Test public void wordsThatKeepChangingAreNeverAStall() {
        CaptionSignal signal = new CaptionSignal();
        for (int i = 0; i < 10 * MINUTE; i++) assertFalse(signal.stalled(speech(i), "字" + (i / 25), i % 25 == 24));
    }
}
