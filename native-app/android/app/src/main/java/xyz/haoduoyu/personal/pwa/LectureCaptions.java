package xyz.haoduoyu.personal.pwa;

import android.os.Handler;
import android.os.SystemClock;
import org.json.JSONObject;

/** Main thread, in memory only. Each recognition session belongs to one capture. */
final class LectureCaptions {
    private String committed = "", partial = "";
    private boolean unavailable;
    private LectureCapture attached;
    private PhonePreview preview;

    void attach(LectureCapture active, Handler main) {
        if (attached != null || active.stop || unavailable) return;
        if (android.os.Build.VERSION.SDK_INT < 33) { unavailable = true; return; }
        attached = active;
        long started = SystemClock.elapsedRealtime();
        preview = new PhonePreview(active.store.app, main, event -> {
            if (attached != active) return;
            if (event.optBoolean("end")) {
                detach();
                // A provider returning immediately cannot consume this input.
                if (!event.optBoolean("retry") || SystemClock.elapsedRealtime() - started < 500)
                    unavailable = true;
                // Otherwise the next visible snapshot starts a fresh phrase.
            } else {
                update(event.optString("text"), event.optBoolean("complete"));
            }
        });
        active.preview = preview::offer;
    }

    void update(String words, boolean complete) {
        partial = words;
        if (complete) {
            String text = text();
            committed = text.substring(Math.max(0, text.length() - 1200));
            partial = "";
        }
    }

    String text() {
        return committed.isEmpty() || partial.isEmpty() ? committed + partial : committed + "\n" + partial;
    }

    JSONObject snapshot() {
        return LectureStore.obj("text", text(), "unavailable", unavailable);
    }

    void detach() {
        if (attached == null) return;
        PhonePreview sink = preview;
        preview = null;
        attached.preview = null;
        attached = null;
        if (!partial.isEmpty()) update(partial, true);
        if (sink != null) sink.stop();
    }
}
