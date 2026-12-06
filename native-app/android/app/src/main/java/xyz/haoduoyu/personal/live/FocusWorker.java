package xyz.haoduoyu.personal.live;

import android.content.Context;
import androidx.work.*;
import org.json.JSONException;
import org.json.JSONObject;
import java.io.IOException;
import java.util.concurrent.TimeUnit;

/** All focus network traffic is serialized here. UI actions only lock the short local state transition. */
public final class FocusWorker extends Worker {
    private static final Object NETWORK = new Object();
    private static final String OBSERVER = "focus-observer";
    private static final String SYNC = "focus-sync";
    static final Constraints ONLINE = new Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build();

    public FocusWorker(Context c, WorkerParameters parameters) { super(c,parameters); }

    private static OneTimeWorkRequest request(String kind, long delay) {
        return new OneTimeWorkRequest.Builder(FocusWorker.class).setConstraints(ONLINE)
                .setInputData(new Data.Builder().putString("kind",kind).build())
                .setInitialDelay(delay,TimeUnit.SECONDS).build();
    }

    public static void refresh(Context c) {
        if (TodaySurfaces.visible(c))
            WorkManager.getInstance(c).enqueueUniqueWork("focus-current",ExistingWorkPolicy.KEEP,request("read",0));
    }

    public static void discover(Context c) {
        if (Focus.read(c,"focus").optJSONObject("session") == null) refresh(c);
    }

    static void sync(Context c) {
        // A newly persisted action needs a successor even during the previous worker's last
        // instruction. Replacing coalesces rapid taps; NETWORK orders any in-flight response.
        WorkManager.getInstance(c).enqueueUniqueWork(SYNC,ExistingWorkPolicy.REPLACE,request(SYNC,0));
    }

    static void recoverSync(Context c) {
        WorkManager.getInstance(c).enqueueUniqueWork(SYNC,ExistingWorkPolicy.KEEP,request(SYNC,0));
    }

    static void stopObserver(Context c) {
        WorkManager.getInstance(c).cancelUniqueWork(OBSERVER);
    }

    @Override public Result doWork() {
        Context c = getApplicationContext();
        String kind = getInputData().getString("kind");
        synchronized (NETWORK) {
            if (isStopped()) return Result.success();
            boolean retry = false;
            if (SYNC.equals(kind)) {
                try { retry = Focus.sync(c); }
                catch (IOException | JSONException e) { retry = true; }
            }
            if (!TodaySurfaces.visible(c)) {
                stopObserver(c);
                Focus.notify(c);
                return retry ? Result.retry() : Result.success();
            }
            try {
                Focus.refresh(c);
                JSONObject s = Focus.read(c,"focus").optJSONObject("session");
                if (s == null || Focus.read(c,"focus-command").has("path") || !TodaySurfaces.visible(c)) stopObserver(c);
                else {
                    long delay = "paused".equals(s.optString("status")) ? 900 : 60;
                    if ("running".equals(s.optString("status")) && !s.isNull("remaining_seconds"))
                        delay = Math.max(1,Math.min(delay,s.getLong("remaining_seconds")));
                    // A fresh snapshot can change the deadline (e.g. pause -> resume).
                    WorkManager.getInstance(c).enqueueUniqueWork(OBSERVER, OBSERVER.equals(kind)
                            ? ExistingWorkPolicy.APPEND_OR_REPLACE : ExistingWorkPolicy.REPLACE, request(OBSERVER,delay));
                }
            } catch (IOException | JSONException e) {
                // An ordinary foreground read can wait for the next discovery.
                retry |= OBSERVER.equals(kind);
            }
            Focus.notify(c);
            TodayWidget.updateFocus(c);
            return retry ? Result.retry() : Result.success();
        }
    }
}
