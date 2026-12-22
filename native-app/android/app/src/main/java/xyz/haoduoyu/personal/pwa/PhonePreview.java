package xyz.haoduoyu.personal.pwa;

import android.app.ActivityManager;
import android.content.*;
import android.os.*;
import android.util.Base64;
import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import java.util.function.LongSupplier;
import org.json.JSONObject;

/** One foreground preview, fed by the current audio owner. No system recognizer fallback. */
final class PhonePreview implements ServiceConnection {
    private final Context app;
    private final Handler main;
    private final Consumer<JSONObject> emit;
    private final Messenger reply;
    private final Runnable timeout = this::stop;
    private static final class Block {
        final byte[] pcm;
        final long at;
        Block(byte[] pcm, long at) { this.pcm = pcm; this.at = at; }
    }
    private final ArrayDeque<Block> waiting = new ArrayDeque<>();
    private final AtomicInteger pending = new AtomicInteger();
    private final CaptionSignal signal;
    private Block decoding;
    private boolean restart, answered;
    // Where the current sentence began. The decoder needs about half a second to give the first word.
    private static final int LEAD = LectureCapture.RATE / 2;
    private long sentence = -1, spoken = -1, decoded = -1;
    private LongSupplier cut;
    private boolean cutting, muted;
    private Messenger remote;
    private String id;
    private boolean bound, sending;
    private volatile boolean closed, overloaded;

    static boolean available(Context context) {
        ActivityManager manager = context.getSystemService(ActivityManager.class);
        return manager != null && !manager.isLowRamDevice();
    }

    PhonePreview(Context context, Handler main, Consumer<JSONObject> emit) {
        this(context, main, emit, false);
    }

    PhonePreview(Context context, Handler main, Consumer<JSONObject> emit, boolean watchCaptions) {
        signal = watchCaptions ? new CaptionSignal() : null;
        app = context.getApplicationContext();
        this.main = main;
        this.emit = emit;
        reply = new Messenger(new Handler(main.getLooper(), this::result));
    }

    void start(String key) {
        if (closed || id != null) return;
        id = key;
        try {
            if (available(app)) bound = app.bindService(new Intent(app, OfflineCaptionService.class),
                    this, Context.BIND_AUTO_CREATE | (signal == null ? Context.BIND_WAIVE_PRIORITY : 0));
            if (bound) main.postDelayed(timeout, 15000);
            else stop();
        } catch (RuntimeException unavailable) { stop(); }
    }

    // Nonblocking producer. At most 256 x 4096 bytes including main-thread
    // deliveries during first-use model setup. Only one outstanding Binder call.
    void offer(String key, byte[] pcm, int count) { offer(key, pcm, count, 0); }

    void offer(String key, byte[] pcm, int count, long at) {
        if (closed || overloaded) return;
        if (pending.incrementAndGet() > 256) {
            // Lost PCM is terminal for this preview. A late acknowledgement can
            // renew the inactivity timer, but must never revoke this shutdown.
            overloaded = true;
            main.post(this::stop);
            return;
        }
        Block block = new Block(Arrays.copyOf(pcm, count), at);
        main.post(() -> {
            if (closed || overloaded || !key.equals(id)) return;
            waiting.add(block);
            drain();
        });
    }

    /**
     * Start a new sentence at the first block from this position on, and say so with "cut". A negative
     * position is not known yet. With quiet, words from earlier blocks are no longer wanted.
     */
    void cut(LongSupplier from, boolean quiet) {
        cut = from;
        muted |= quiet;
    }

    /** No cut after all, unless an earlier one already gave words up. Then start afresh right away. */
    void uncut() { cut = muted ? () -> 0 : null; }

    /** Whether sound before this position is still waiting to be decoded. */
    boolean behind(long position) { return decoded < position; }

    void command(JSONObject data) {
        String key = data.optString("id"), action = data.optString("action");
        if (!LectureStore.valid(key)) return;
        if ("start".equals(action)) start(key);
        else if (key.equals(id)) {
            String encoded = data.optString("pcm");
            if (!"audio".equals(action) || encoded.length() > 5600) { stop(); return; }
            try {
                byte[] pcm = Base64.decode(encoded, Base64.DEFAULT);
                if (pcm.length == 0 || pcm.length > 4096 || pcm.length % 2 != 0) stop();
                else offer(key, pcm, pcm.length);
            } catch (IllegalArgumentException malformed) { stop(); }
        }
    }

    @Override public void onServiceConnected(ComponentName name, IBinder service) {
        if (closed) return;
        remote = new Messenger(service);
        drain();
    }
    @Override public void onServiceDisconnected(ComponentName name) { stop(); }
    @Override public void onBindingDied(ComponentName name) { stop(); }
    @Override public void onNullBinding(ComponentName name) { stop(); }

    private void drain() {
        if (closed || overloaded || sending || remote == null || waiting.isEmpty()) return;
        Message message = Message.obtain();
        message.replyTo = reply;
        decoding = waiting.remove();
        message.getData().putByteArray("pcm", decoding.pcm);
        if (cut != null) {
            long from = cut.getAsLong();
            if (from >= 0 && decoding.at >= from) {
                cut = null;
                restart = cutting = true;
            }
        }
        if (restart) {
            message.getData().putBoolean("restart", true);
            restart = false;
            sentence = spoken = -1;
        }
        sending = true;
        try { remote.send(message); } catch (RemoteException | RuntimeException error) { stop(); }
    }

    private boolean result(Message message) {
        if (closed) return true;
        if (overloaded || message.what != 0) { stop(); return true; }
        // Model installation gets the original 15s. Subsequent replies have a
        // shorter transport deadline, separate from recognition progress.
        main.removeCallbacks(timeout);
        main.postDelayed(timeout, signal == null ? 15000 : 6000);
        pending.decrementAndGet();
        sending = false;
        String words = message.getData().getString("text", "");
        boolean complete = message.getData().getBoolean("complete");
        if (signal != null && !answered) {
            answered = true;
            emit.accept(LectureStore.obj("id", id, "ready", true));
        }
        if (signal == null) {
            if (!words.isEmpty()) emit.accept(LectureStore.obj("id", id, "text", words, "complete", complete));
        } else {
            decoded = decoding.at;
            if (cutting) {
                cutting = muted = false;
                emit.accept(LectureStore.obj("id", id, "cut", true));
            }
            if (sentence < 0) sentence = decoding.at;
            if (spoken < 0 && !words.isEmpty()) spoken = Math.max(sentence, decoding.at - LEAD);
            long start = spoken;
            if (complete) sentence = spoken = -1;
            if (signal.stalled(decoding.pcm, words, complete)) {
                restart = true;
                emit.accept(LectureStore.obj("id", id, "stalled", true));
            } else if (!words.isEmpty() && !muted) {
                emit.accept(LectureStore.obj("id", id, "text", words, "complete", complete, "start", start,
                        "until", decoding.at + decoding.pcm.length / 2));
            }
        }
        decoding = null;
        drain();
        return true;
    }

    void stop() {
        if (closed) return;
        closed = true;
        main.removeCallbacks(timeout);
        waiting.clear();
        decoding = null;
        if (bound) {
            try { app.unbindService(this); } catch (RuntimeException gone) { /* already disconnected */ }
        }
        if (id != null) emit.accept(LectureStore.obj("id", id, "end", true));
    }
}
