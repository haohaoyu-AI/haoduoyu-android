package xyz.haoduoyu.personal.live;

import android.app.*;
import android.content.*;
import android.net.ConnectivityManager;
import android.net.Uri;
import android.os.SystemClock;
import org.json.*;
import java.util.concurrent.*;
import xyz.haoduoyu.personal.R;

/**
 * One sound when a timed focus session reaches its planned end, also with the screen locked.
 *
 * <p>Exact alarms need a permission the owner would have to grant in system settings (Android 12
 * and later), so this uses setAndAllowWhileIdle, which also runs in Doze. Android may deliver such
 * an alarm late, by more the earlier it was requested. A few wake-ups on the way ask again from
 * closer by. Usually the sound comes within half a minute of the end. Deep Doze (about one
 * alarm every nine minutes) or a vendor's battery manager can still delay it by several minutes.
 */
final class FocusAlert {
    static final int NOTICE = 7915;
    static final String CHANNEL = "focus-end", DUE = "xyz.haoduoyu.personal.FOCUS_DUE";
    /** The end being waited for. Removed once it was announced, moved or cancelled. */
    static final String END = "focus-end";
    private static final long CLOSE = 30000;
    private static final int READ_SECONDS = 8;

    private FocusAlert() { }

    /** Called with Focus.class held after every change to the cached session or a queued command. */
    static void follow(Context c) {
        NotificationManager nm = c.getSystemService(NotificationManager.class);
        if (TodayData.signedOut(c)) { forget(c); nm.cancel(NOTICE); return; }
        if (!TodaySurfaces.enabled(c) || !nm.areNotificationsEnabled()) { forget(c); return; }
        JSONObject command = Focus.read(c,"focus-command"), end = Focus.read(c,END);
        // Pausing, resuming or finishing here is the owner's own act. The automatic finish is not.
        if (command.has("path") && !(command.optBoolean("automatic") && command.optString("path").endsWith("/finish"))) {
            forget(c);
            return;
        }
        JSONObject current = Focus.read(c,"focus"), s = current.optJSONObject("session");
        boolean same = s != null && end.has("id") && end.optString("id").equals(s.optString("id"));
        if (s != null && "running".equals(s.optString("status")) && !s.isNull("planned_seconds")) {
            long left = (s.optLong("planned_seconds") - Focus.seconds(c,s,current)) * 1000;
            if (left > 0) {
                if (!same) nm.cancel(NOTICE); // A new session makes the last announcement old news.
                expect(c,s.optString("id"),Focus.title(s),s.optLong("planned_seconds"),left);
            } else if (same) c.sendBroadcast(intent(c));
            // Otherwise it ended before this phone ever saw it running. Too late to announce.
        } else if (end.has("id")) {
            // Gone at about the planned end: another open page may have closed it on time.
            // The website knows whether the full time was reached.
            if (!same && left(c,end) <= 3000) c.sendBroadcast(intent(c));
            else forget(c);
        }
    }

    private static void expect(Context c, String id, String title, long planned, long left) {
        JSONObject end = new JSONObject();
        try {
            end.put("id",id).put("title",title).put("planned",planned)
                    .put("wall",System.currentTimeMillis()+left).put("elapsed",SystemClock.elapsedRealtime()+left)
                    .put("boot",boot(c));
        } catch (JSONException impossible) { throw new IllegalStateException(impossible); }
        TodayData.prefs(c).edit().putString(END,end.toString()).commit();
        arm(c,left);
    }

    private static int boot(Context c) {
        return android.provider.Settings.Global.getInt(c.getContentResolver(),"boot_count",-1);
    }

    private static long left(Context c, JSONObject end) {
        return end.optInt("boot",-2) == boot(c) ? end.optLong("elapsed") - SystemClock.elapsedRealtime()
                : end.optLong("wall") - System.currentTimeMillis();
    }

    private static Intent intent(Context c) { return new Intent(c,TodayWidget.class).setAction(DUE); }

    private static PendingIntent alarm(Context c, int flag) {
        return PendingIntent.getBroadcast(c,0,intent(c),PendingIntent.FLAG_IMMUTABLE | flag);
    }

    private static void arm(Context c, long left) {
        AlarmManager alarms = c.getSystemService(AlarmManager.class);
        if (alarms == null) return;
        // Four sevenths: even an alarm delayed by three quarters of its wait is not past the end.
        long wait = left > CLOSE ? left * 4 / 7 : Math.max(0,left);
        alarms.setAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP,SystemClock.elapsedRealtime()+wait,
                alarm(c,PendingIntent.FLAG_UPDATE_CURRENT));
    }

    private static void forget(Context c) {
        if (!TodayData.prefs(c).contains(END)) return;
        TodayData.prefs(c).edit().remove(END).commit();
        PendingIntent waiting = alarm(c,PendingIntent.FLAG_NO_CREATE);
        AlarmManager alarms = c.getSystemService(AlarmManager.class);
        if (waiting != null && alarms != null) alarms.cancel(waiting);
    }

    /** An alarm on the way, or the end itself. Calls done exactly once, possibly from another thread. */
    static void due(Context c, Runnable done) {
        JSONObject end;
        synchronized (Focus.class) {
            end = Focus.read(c,END);
            long left = left(c,end);
            if (!end.has("id") || TodayData.signedOut(c)) end = null;
            else if (left > 0) { arm(c,left); end = null; }
            else if (TodaySurfaces.shownAt(SystemClock.elapsedRealtime() + left) && online(c)) {
                // The open page shows and vibrates by itself. Offline it cannot close the session.
                forget(c);
                end = null;
            }
        }
        if (end == null) { done.run(); return; }
        JSONObject ended = end;
        new Thread(() -> {
            try { announce(c,ended,ask(c,ended.optString("id"))); }
            finally { done.run(); }
        },"focus-end").start();
    }

    private static boolean online(Context c) {
        ConnectivityManager network = c.getSystemService(ConnectivityManager.class);
        return network != null && network.getActiveNetwork() != null;
    }

    /** The website's record, or null when it cannot be read soon enough. */
    private static JSONObject ask(Context c, String id) {
        FutureTask<JSONObject> read = new FutureTask<>(() ->
                new TodayData.Session(c,false).send("/focus/sessions/"+Uri.encode(id),"GET",null));
        new Thread(read,"focus-end-read").start();
        try { return read.get(READ_SECONDS,TimeUnit.SECONDS); }
        catch (ExecutionException refused) {
            // Deleted on the website: there is nothing left to announce.
            if (refused.getCause() instanceof TodayData.ApiError && ((TodayData.ApiError) refused.getCause()).status == 404)
                return new JSONObject();
            return null;
        } catch (InterruptedException | TimeoutException offline) { return null; }
    }

    private static void announce(Context c, JSONObject end, JSONObject known) {
        synchronized (Focus.class) {
            JSONObject latest = Focus.read(c,END);
            // Paused, finished or already announced while the website was being asked.
            if (TodayData.signedOut(c) || !end.optString("id").equals(latest.optString("id")) || left(c,latest) > 0) return;
            if (known != null) {
                long planned = end.optLong("planned"), focused = known.optLong("focused_seconds");
                String status = known.optString("status");
                if ("running".equals(status) && focused < planned) {
                    // Paused and resumed on another device in the meantime. Even a last second is
                    // waited for: the next read would otherwise see time left and ring once more.
                    expect(c,end.optString("id"),end.optString("title"),planned,(planned-focused)*1000);
                    return;
                }
                if (!"running".equals(status) && !("finished".equals(status) && focused >= planned - 1)) {
                    forget(c); // Finished early, still paused, or deleted.
                    if ("paused".equals(status)) FocusWorker.refresh(c);
                    return;
                }
            }
            forget(c);
            post(c,end);
        }
        FocusWorker.refresh(c); // Close the session on the website if no open page did.
    }

    private static void post(Context c, JSONObject end) {
        NotificationManager nm = c.getSystemService(NotificationManager.class);
        NotificationChannel channel = new NotificationChannel(CHANNEL,"专注结束",NotificationManager.IMPORTANCE_DEFAULT);
        channel.setDescription("定时专注到点时响一声并振动");
        channel.enableVibration(true);
        nm.createNotificationChannel(channel);
        nm.notify(NOTICE,new Notification.Builder(c,CHANNEL).setSmallIcon(R.drawable.ic_todo)
                .setContentTitle("专注结束 · "+end.optString("title"))
                .setContentText("本次 "+Math.max(1,end.optLong("planned")/60)+" 分钟")
                .setCategory(Notification.CATEGORY_REMINDER).setVisibility(Notification.VISIBILITY_PRIVATE)
                .setAutoCancel(true).setContentIntent(TodaySurfaces.open(c)).build());
    }
}
