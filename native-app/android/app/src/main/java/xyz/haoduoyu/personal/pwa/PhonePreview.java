package xyz.haoduoyu.personal.pwa;

import android.app.ActivityManager;
import android.content.*;
import android.os.*;
import android.util.Base64;
import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import org.json.JSONObject;

/** One foreground preview, fed by the current audio owner. No system recognizer fallback. */
final class PhonePreview implements ServiceConnection {
    private final Context app;
    private final Handler main;
    private final Consumer<JSONObject> emit;
    private final Messenger reply;
    private final Runnable timeout = this::stop;
    private final ArrayDeque<byte[]> waiting = new ArrayDeque<>();
    private final AtomicInteger pending = new AtomicInteger();
    private final CaptionSignal signal;
    private byte[] decoding;
    private boolean restart, answered;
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
    void offer(String key, byte[] pcm, int count) {
        if (closed || overloaded) return;
        if (pending.incrementAndGet() > 256) {
            // Lost PCM is terminal for this preview. A late acknowledgement can
            // renew the inactivity timer, but must never revoke this shutdown.
            overloaded = true;
            main.post(this::stop);
            return;
        }
        byte[] block = Arrays.copyOf(pcm, count);
        main.post(() -> {
            if (closed || overloaded || !key.equals(id)) return;
            waiting.add(block);
            drain();
        });
    }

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
        message.getData().putByteArray("pcm", decoding);
        if (restart) {
            message.getData().putBoolean("restart", true);
            restart = false;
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
        if (signal != null && signal.stalled(decoding, words, complete)) {
            restart = true;
            emit.accept(LectureStore.obj("id", id, "stalled", true));
        } else if (!words.isEmpty()) {
            emit.accept(LectureStore.obj("id", id, "text", words, "complete", complete));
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
