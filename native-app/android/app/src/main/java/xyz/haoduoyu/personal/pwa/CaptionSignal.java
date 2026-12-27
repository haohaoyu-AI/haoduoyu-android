package xyz.haoduoyu.personal.pwa;

/** PCM16 mono. Count sound in decoded audio time, not time spent loading the model. */
final class CaptionSignal {
    private static final int RATE = LectureCapture.RATE;
    // Audible speech without a new word before the recognizer is reset. The wait doubles while
    // resets do not help, so music or a noisy room cannot restart it over and over.
    static final int FIRST_WAIT = RATE * 8, LAST_WAIT = RATE * 64, MAX_RESETS = 4;
    private static final int WINDOW = RATE * 16 / 1000;
    private int resets;
    private int activeSamples, quietSamples, patience = FIRST_WAIT;
    private String previous = "";
    // Lowest level in each of the last three seconds. Speech keeps dropping back to the room's
    // own noise between syllables; a fan, traffic hum or a held note does not.
    private final int[] lows = {Integer.MAX_VALUE, Integer.MAX_VALUE, Integer.MAX_VALUE};
    private int slot, slotSamples;

    // AC energy ignores a constant mic bias. This is a level estimate, not a speech classifier.
    static int level(byte[] pcm, int bytes) {
        return level(pcm, 0, bytes);
    }

    private static int level(byte[] pcm, int offset, int bytes) {
        int n = bytes / 2;
        if (n < 2) return 0;
        long sum = 0, squares = 0;
        for (int i = offset; i < offset + n * 2; i += 2) {
            int sample = (pcm[i + 1] << 8) | (pcm[i] & 255);
            sum += sample;
            squares += sample * sample;
        }
        double mean = (double) sum / n;
        return (int) Math.sqrt(Math.max(0, (double) squares / n - mean * mean));
    }

    private boolean speechLike(int level, int samples) {
        lows[slot] = Math.min(lows[slot], level);
        int floor = Math.min(lows[0], Math.min(lows[1], lows[2]));
        slotSamples += samples;
        if (slotSamples >= RATE) {
            slotSamples = 0;
            slot = (slot + 1) % lows.length;
            lows[slot] = Integer.MAX_VALUE;
        }
        return level >= 60 && level >= floor * 2.5;
    }

    int resets() { return resets; }
    boolean repeated(String words) { return words.equals(previous); }
    void boundary() { previous = ""; }

    boolean stalled(byte[] block, String words, boolean complete) {
        // A 64 ms average can hide the quiet parts of a syllable. Count only the
        // louder windows, even while words arrive, to follow the room's floor.
        int voiced = 0;
        for (int offset = 0; offset < block.length; offset += WINDOW * 2) {
            int bytes = Math.min(WINDOW * 2, block.length - offset);
            if (speechLike(level(block, offset, bytes), bytes / 2)) voiced += bytes / 2;
        }
        boolean progress = !words.isEmpty() && (complete || !repeated(words));
        if (complete) boundary();
        if (progress) {
            if (!complete) previous = words;
            resets = 0;
            activeSamples = quietSamples = 0;
            patience = FIRST_WAIT;
            return false;
        }
        // A decoder can still hear the next sentence after the last attempt.
        if (resets >= MAX_RESETS) return false;
        if (voiced == 0) {
            int samples = block.length / 2;
            quietSamples = Math.min(RATE * 2, quietSamples + samples);
            // A pause between sentences is not a fresh start. Longer silence slowly takes it back.
            if (quietSamples >= RATE * 2) activeSamples = Math.max(0, activeSamples - samples);
            return false;
        }
        quietSamples = 0;
        activeSamples += voiced;
        if (activeSamples < patience) return false;
        resets++;
        activeSamples = 0;
        patience = Math.min(LAST_WAIT, patience * 2);
        return true;
    }
}
