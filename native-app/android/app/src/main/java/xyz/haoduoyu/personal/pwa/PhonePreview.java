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
    private Messenger remote;
    private String id;
    private boolean bound, sending;
    private volatile boolean closed, overloaded;

    static boolean available(Context context) {
        ActivityManager manager = context.getSystemService(ActivityManager.class);
        return manager != null && !manager.isLowRamDevice();
    }

    PhonePreview(Context context, Handler main, Consumer<JSONObject> emit) {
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
                    this, Context.BIND_AUTO_CREATE | Context.BIND_WAIVE_PRIORITY);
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
        message.getData().putByteArray("pcm", waiting.remove());
        sending = true;
        try { remote.send(message); } catch (RemoteException | RuntimeException error) { stop(); }
    }

    private boolean result(Message message) {
        if (closed) return true;
        if (overloaded || message.what != 0) { stop(); return true; }
        // Silence still produces acknowledgements. Only a stalled decoder times out.
        main.removeCallbacks(timeout);
        main.postDelayed(timeout, 15000);
        pending.decrementAndGet();
        sending = false;
        String words = message.getData().getString("text", "");
        if (!words.isEmpty()) emit.accept(LectureStore.obj("id", id, "text", words,
                "complete", message.getData().getBoolean("complete")));
        drain();
        return true;
    }

    void stop() {
        if (closed) return;
        closed = true;
        main.removeCallbacks(timeout);
        waiting.clear();
        if (bound) {
            try { app.unbindService(this); } catch (RuntimeException gone) { /* already disconnected */ }
        }
        if (id != null) emit.accept(LectureStore.obj("id", id, "end", true));
    }
}
