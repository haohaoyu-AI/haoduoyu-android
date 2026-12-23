package xyz.haoduoyu.personal.pwa;

import java.util.concurrent.ConcurrentLinkedQueue;

/**
 * The PCM already being recorded, set aside for the website in pieces of 0.2 s. It never opens a
 * microphone. The capture thread only copies into pieces allocated beforehand and never waits. When
 * the page falls five seconds behind, the oldest piece is given up, so the recording cannot notice.
 */
final class CloudTap implements LectureCapture.Preview {
    static final int SAMPLES = LectureCapture.RATE / 5, RING = 25;

    static final class Chunk {
        final byte[] pcm = new byte[SAMPLES * 2];
        long seq;
        private int filled;
    }

    final String id, stream;
    private final ConcurrentLinkedQueue<Chunk> free = new ConcurrentLinkedQueue<>(), ready = new ConcurrentLinkedQueue<>();
    private Chunk filling = new Chunk(); // Like seq, used by the capture thread alone.
    private long seq;
    private volatile long base = -1, taken;
    private volatile boolean closed;

    CloudTap(String id, String stream) {
        this.id = id;
        this.stream = stream;
        for (int i = 0; i < RING; i++) free.add(new Chunk());
    }

    /** Position in this capture of the first sample handed over. Negative before the first one. */
    long base() { return base; }

    /** Samples since then, including those given up. */
    long taken() { return taken; }

    boolean closed() { return closed; }

    void close() { closed = true; }

    @Override public void offer(String take, byte[] pcm, int count, long at) {
        if (closed) return;
        if (base < 0) base = at;
        for (int i = 0; i < count;) {
            int n = Math.min(filling.pcm.length - filling.filled, count - i);
            System.arraycopy(pcm, i, filling.pcm, filling.filled, n);
            filling.filled += n;
            i += n;
            if (filling.filled == filling.pcm.length) {
                filling.seq = seq++;
                ready.add(filling);
                Chunk next = free.poll();
                if (next == null) next = ready.poll();
                next.filled = 0;
                filling = next;
            }
        }
        taken = at + count / 2 - base;
    }

    /** Oldest full piece, or null. Give it back as soon as it has been read. */
    Chunk poll() { return ready.poll(); }

    void release(Chunk chunk) { free.add(chunk); }
}
