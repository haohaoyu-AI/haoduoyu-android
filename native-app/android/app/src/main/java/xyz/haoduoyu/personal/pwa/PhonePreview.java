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
    private int sequence;
    private boolean restart, answered;
    // Where the current sentence began. The decoder needs about half a second to give the first word.
    private static final int LEAD = LectureCapture.RATE / 2;
    private long sentence = -1, spoken = -1, decoded = -1;
    private LongSupplier cut, quietCut;
    private boolean cutting;
    private Messenger remote;
    private String id, bufferedId;
    private boolean bound, sending;
    private volatile boolean closed, overloaded;

    static boolean available(Context context) {
        try {
            ActivityManager manager = context.getSystemService(ActivityManager.class);
            return manager != null && !manager.isLowRamDevice();
        } catch (RuntimeException unavailable) { return false; }
    }

    PhonePreview(Context context, Handler main, Consumer<JSONObject> emit) {
        this(context, main, emit, null);
    }

    PhonePreview(Context context, Handler main, Consumer<JSONObject> emit, CaptionSignal signal) {
        this.signal = signal;
        app = context.getApplicationContext();
        this.main = main;
        this.emit = emit;
        reply = new Messenger(new Handler(main.getLooper(), this::result));
    }

    void start(String key) {
        if (closed || id != null) return;
        if (bufferedId != null && !bufferedId.equals(key)) { stop(); return; }
        id = key;
        try {
            main.postDelayed(timeout, 15000);
            if (available(app)) bound = app.bindService(new Intent(app, OfflineCaptionService.class),
                    this, Context.BIND_AUTO_CREATE | (signal == null ? Context.BIND_WAIVE_PRIORITY : 0));
            if (!bound) stop();
        } catch (RuntimeException unavailable) { stop(); }
    }

    // During the synchronous end event only. Resume at the unanswered packet,
    // never at the beginning of the sentence. 112 blocks plus the first 1s
    // retry gap leave half the 256 slots free. Never cross a cloud handover.
    boolean canCatchUp() {
        return answered && !overloaded && quietCut == null && !cutting && cut == null &&
                decoding != null && waiting.size() < 112;
    }

    boolean discarded() { return closed || overloaded; }

    void catchUpFrom(PhonePreview old) {
        bufferedId = old.id;
        waiting.add(old.decoding);
        waiting.addAll(old.waiting);
        pending.set(waiting.size());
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
            if (closed || overloaded || !key.equals(id == null ? bufferedId : id)) return;
            waiting.add(block);
            drain();
        });
    }

    /**
     * Start a new sentence at the first block from this position on, and say so with "cut". A negative
     * position is not known yet. With quiet, words from earlier blocks are no longer wanted.
     */
    void cut(LongSupplier from, boolean quiet) {
        // A previous restart can still be in flight. Its reply must not settle
        // the new stream or lift the mute for audio the website already covered.
        cutting = false;
        cut = from;
        if (quiet) quietCut = from;
    }

    /** An already sent restart cannot be withdrawn: the old sentence must be sealed. */
    boolean uncut() {
        cut = cutting ? null : quietCut;
        return !cutting;
    }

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
        if (closed || remote != null) return;
        if (service == null) { stop(); return; }
        if (signal != null) main.removeCallbacks(timeout);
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
        message.arg1 = ++sequence;
        decoding = waiting.remove();
        message.getData().putByteArray("pcm", decoding.pcm);
        if (signal != null) {
            message.getData().putBoolean("lecture", true);
            // No reply is owed while waiting for PCM (e.g. during a slow file seal).
            main.postDelayed(timeout, answered ? 6000 : 15000);
        }
        if (cut != null) {
            long from = cut.getAsLong();
            if (from >= 0 && decoding.at >= from) {
                cut = null;
                restart = cutting = true;
                if (signal != null) signal.boundary();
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
        if (closed || !sending || message.arg1 != sequence) return true;
        if (overloaded || message.what != 0) { stop(); return true; }
        main.removeCallbacks(timeout);
        if (signal == null) main.postDelayed(timeout, 15000);
        pending.decrementAndGet();
        sending = false;
        Block current = decoding;
        decoding = null;
        String words = message.getData().getString("text", "");
        boolean complete = message.getData().getBoolean("complete");
        if (signal != null && !answered) {
            answered = true;
            emit.accept(LectureStore.obj("id", id, "ready", true));
            if (closed) return true;
        }
        if (signal == null) {
            if (!words.isEmpty()) emit.accept(LectureStore.obj("id", id, "text", words, "complete", complete));
        } else {
            decoded = current.at;
            if (cutting) {
                cutting = false;
                quietCut = null;
                emit.accept(LectureStore.obj("id", id, "cut", true));
                if (closed) return true;
            } else if (quietCut != null) {
                drain();
                return true;
            }
            if (sentence < 0) sentence = current.at;
            if (spoken < 0 && !words.isEmpty()) spoken = Math.max(sentence, current.at - LEAD);
            long start = spoken;
            if (complete) sentence = spoken = -1;
            boolean changed = !words.isEmpty() && !signal.repeated(words);
            if (signal.stalled(current.pcm, words, complete)) {
                restart = true;
                emit.accept(LectureStore.obj("id", id, "stalled", true));
            } else if (complete || changed) {
                emit.accept(LectureStore.obj("id", id, "text", words, "complete", complete, "start", start,
                        "until", current.at + current.pcm.length / 2));
            }
        }
        drain();
        return true;
    }

    void stop() {
        if (closed) return;
        closed = true;
        main.removeCallbacks(timeout);
        if (bound) {
            try { app.unbindService(this); } catch (RuntimeException gone) { /* already disconnected */ }
        }
        try {
            if (id != null) emit.accept(LectureStore.obj("id", id, "end", true));
        } finally {
            waiting.clear();
            decoding = null;
        }
    }
}
