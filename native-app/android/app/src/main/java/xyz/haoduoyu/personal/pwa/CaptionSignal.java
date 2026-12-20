package xyz.haoduoyu.personal.pwa;

/** PCM16 mono. Count sound in decoded audio time, not time spent loading the model. */
final class CaptionSignal {
    private static final int RATE = LectureCapture.RATE;
    private int activeSamples, quietSamples;
    private String previous = "";

    // AC energy ignores a constant mic bias. This is a level estimate, not a speech classifier.
    static int level(byte[] pcm, int bytes) {
        int n = bytes / 2;
        if (n < 2) return 0;
        long sum = 0, squares = 0;
        for (int i = 0; i < n * 2; i += 2) {
            int sample = (pcm[i + 1] << 8) | (pcm[i] & 255);
            sum += sample;
            squares += sample * sample;
        }
        double mean = (double) sum / n;
        return (int) Math.sqrt(Math.max(0, (double) squares / n - mean * mean));
    }

    boolean stalled(byte[] block, String words, boolean complete) {
        if (!words.isEmpty() && (complete || !words.equals(previous))) {
            previous = complete ? "" : words;
            activeSamples = quietSamples = 0;
            return false;
        }
        int samples = block.length / 2;
        if (level(block, block.length) < 100) {
            quietSamples = Math.min(RATE * 2, quietSamples + samples);
            if (quietSamples >= RATE * 2) activeSamples = 0;
            return false;
        }
        quietSamples = 0;
        activeSamples += samples;
        if (activeSamples < RATE * 4) return false;
        activeSamples = 0;
        return true;
    }
}
