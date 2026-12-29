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

    static void start(Context c) {
        Data data = new Data.Builder().putString("kind","start").putLong(TodayData.EPOCH,TodayData.epoch(c))
                .putLong("requested",System.currentTimeMillis()).build();
        WorkManager.getInstance(c).enqueueUniqueWork("focus-start",ExistingWorkPolicy.KEEP,
                new OneTimeWorkRequest.Builder(FocusWorker.class).setInputData(data).build());
    }

    private void startSession(Context c) {
        TodayData.Session login = new TodayData.Session(c,false);
        long age = System.currentTimeMillis()-getInputData().getLong("requested",0);
        if (age < 0 || age > 30000 || !TodayData.allowed(c,getInputData().getLong(TodayData.EPOCH,-1))
                || Focus.read(c,"focus-command").has("path") || Focus.read(c,"local-focus").has("id")
                || Focus.read(c,"focus").optJSONObject("session") != null) return;
        try {
            login.send("/focus/sessions","POST",new JSONObject().put("id",getId().toString()).put("device","安卓"));
        } catch (TodayData.ApiError e) {
            if (e.status != 409) TodaySurfaces.message(c,"未能开始专注，请回应用检查登录和网络");
        } catch (IOException | JSONException e) {
            // A lost POST reply can mean success. Read back before offering any new session.
            TodaySurfaces.message(c,"暂时无法确认专注状态，请检查网络");
        }
    }

    public static void refresh(Context c) {
        if (TodaySurfaces.visible(c))
            WorkManager.getInstance(c).enqueueUniqueWork("focus-current",ExistingWorkPolicy.KEEP,request("read",0));
    }

    // Only the minute heartbeat may share a confirmed idle widget snapshot.
    // Explicit refreshes, actions, alarms and the observer keep their own deadlines.
    static boolean needsDiscovery(JSONObject snapshot, int boot, long elapsed, String date) {
        if (snapshot.optJSONObject("session") != null) return false;
        JSONObject today = snapshot.optJSONObject("today");
        long previous = snapshot.optLong("elapsed",-1);
        return !snapshot.has("session") || !snapshot.isNull("session") || today == null
                || !date.equals(today.optString("date")) || boot < 0 || boot != snapshot.optInt("boot",-1)
                || previous < 0 || elapsed < previous || elapsed - previous >= 110000;
    }

    public static void discover(Context c) {
        if (!TodaySurfaces.visible(c) || TodayData.signedOut(c)) return;
        int boot = android.provider.Settings.Global.getInt(c.getContentResolver(),"boot_count",-1);
        if (needsDiscovery(Focus.read(c,"focus"),boot,android.os.SystemClock.elapsedRealtime(),
                TodayData.day(java.time.Instant.now()))) refresh(c);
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
            if ("start".equals(kind) && getRunAttemptCount() == 0) startSession(c);
            if (SYNC.equals(kind)) {
                try { retry = Focus.sync(c); }
                catch (IOException | JSONException e) { retry = true; }
            }
            if (!TodaySurfaces.visible(c)) {
                stopObserver(c);
                Focus.notify(c);
                return retry ? Result.retry() : Result.success();
            }
            boolean hadSession = Focus.read(c,"focus").optJSONObject("session") != null;
            try {
                Focus.refresh(c);
                JSONObject s = Focus.read(c,"focus").optJSONObject("session");
                boolean interactive = c.getSystemService(android.os.PowerManager.class).isInteractive();
                if (TodayData.signedOut(c) || Focus.read(c,"focus-command").has("path") || !TodaySurfaces.visible(c)
                        || (s == null && (!interactive || TodayWidget.ids(c).length == 0))) stopObserver(c);
                else {
                    // Chronometer ticks locally. Only discover other devices while the display is on.
                    long delay = !interactive ? 300 : s == null ? 120 : "paused".equals(s.optString("status")) ? 60 : 30;
                    if (s != null && "running".equals(s.optString("status")) && !s.isNull("remaining_seconds"))
                        delay = Math.max(1,Math.min(delay,s.getLong("remaining_seconds")));
                    // A fresh snapshot can change the deadline (e.g. pause -> resume).
                    WorkManager.getInstance(c).enqueueUniqueWork(OBSERVER, OBSERVER.equals(kind)
                            ? ExistingWorkPolicy.APPEND_OR_REPLACE : ExistingWorkPolicy.REPLACE, request(OBSERVER,delay));
                }
            } catch (IOException | JSONException e) {
                // An ordinary foreground read can wait for the next discovery.
                retry |= OBSERVER.equals(kind) || "start".equals(kind);
            }
            Focus.notify(c);
            TodayWidget.updateFocus(c);
            if (SYNC.equals(kind) || hadSession != (Focus.read(c,"focus").optJSONObject("session") != null))
                TodaySurfaces.notifyToday(c);
            return retry ? Result.retry() : Result.success();
        }
    }
}
