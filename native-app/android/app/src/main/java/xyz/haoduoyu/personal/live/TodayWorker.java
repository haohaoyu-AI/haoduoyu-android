package xyz.haoduoyu.personal.live;

import android.content.*;
import androidx.work.*;
import org.json.*;
import java.io.IOException;
import java.time.Instant;
import java.util.concurrent.TimeUnit;

public final class TodayWorker extends Worker {
    public TodayWorker(Context context, WorkerParameters parameters) { super(context, parameters); }

    public static void refresh(Context c) {
        if (TodaySurfaces.visible(c) || TodayData.signedOut(c))
            WorkManager.getInstance(c).enqueueUniqueWork("today-refresh",TodayData.signedOut(c) ? ExistingWorkPolicy.REPLACE : ExistingWorkPolicy.KEEP,
                    new OneTimeWorkRequest.Builder(TodayWorker.class).build());
    }

    static void complete(Context c, String id, String date, long version) {
        Data data = new Data.Builder().putLong(TodayData.EPOCH, TodayData.epoch(c)).putString("id", id).putString("date", date).putLong("version", version).build();
        WorkManager.getInstance(c).enqueue(new OneTimeWorkRequest.Builder(TodayWorker.class).setInputData(data).build());
    }

    public static void schedule(Context c) {
        WorkManager work = WorkManager.getInstance(c);
        // Restore durable work if the process died between saving it and scheduling WorkManager.
        if (!TodayData.signedOut(c) && TodayData.prefs(c).getAll().keySet().stream().anyMatch(k -> k.startsWith("record-") || k.equals("focus-command")))
            FocusWorker.recoverSync(c);
        if (!TodaySurfaces.visible(c) && !TodayData.signedOut(c)) {
            FocusWorker.stopObserver(c);
            work.cancelUniqueWork("today-periodic");
            return;
        }
        work.enqueueUniquePeriodicWork("today-periodic", ExistingPeriodicWorkPolicy.UPDATE,
                new PeriodicWorkRequest.Builder(TodayWorker.class, 15, TimeUnit.MINUTES)
                        .setConstraints(FocusWorker.ONLINE).setInitialDelay(15, TimeUnit.MINUTES).build());
        refresh(c);
    }

    @Override public Result doWork() {
        synchronized (TodayWorker.class) {
            Context c = getApplicationContext();
            String date = TodayData.day(Instant.now());
            if (getInputData().getBoolean("observer",false)) {
                FocusWorker.refresh(c);
                return Result.success();
            }
            String create = getInputData().getString("create");
            if (create != null) return WidgetTodoWorker.submit(c,getInputData());
            if (getInputData().getString("id") == null) {
                if (!TodaySurfaces.visible(c) && !TodayData.signedOut(c)) {
                    // Android settings may revoke notifications without opening the app.
                    WorkManager.getInstance(c).cancelUniqueWork("today-periodic");
                    FocusWorker.stopObserver(c);
                    return Result.success();
                }
                if (!TodayData.signedOut(c)) FocusWorker.refresh(c);
            }
            String id = getInputData().getString("id");
            if (id != null && TodayData.allowed(c,getInputData().getLong(TodayData.EPOCH,-1)) && date.equals(getInputData().getString("date"))) {
                try {
                    TodayData.request(c, "/" + android.net.Uri.encode(id), new JSONObject()
                            .put("completed", true).put("version", getInputData().getLong("version", -1)));
                } catch (IOException | JSONException error) {
                    boolean login = error instanceof TodayData.ApiError && ((TodayData.ApiError) error).status == 401;
                    new android.os.Handler(android.os.Looper.getMainLooper()).post(() ->
                            android.widget.Toast.makeText(c, login ? "未登录，请回 App 登录后再勾选" : "未能勾选，请查看最新待办后重试",
                                    android.widget.Toast.LENGTH_SHORT).show());
                    if (login) return Result.success();
                }
            }
            refreshRows(c);
            return Result.success();
        }
    }

    static synchronized void refreshRows(Context c) {
        TodayData.Session session = new TodayData.Session(c,true);
        try {
            String date = TodayData.day(Instant.now());
            JSONArray rows = TodayData.unfinished(session.send("/todos?date=" + date,"GET",null), date);
            JSONArray tags = null;
            JSONObject labels = new JSONObject();
            if (TodayWidget.ids(c).length > 0) {
                try { tags = WidgetTags.refresh(session,rows); }
                catch (IOException | JSONException unavailable) {
                    if (unavailable instanceof TodayData.ApiError && ((TodayData.ApiError) unavailable).status == 401)
                        throw unavailable;
                    JSONObject cached = session.original.equals(session.verified)
                            ? Focus.read(c,"cached-labels") : new JSONObject();
                    for (int i=0; i<rows.length(); i++) {
                        JSONObject row = rows.getJSONObject(i);
                        row.put("tag",cached.optString(row.getString("id")));
                    }
                }
                for (int i=0; i<rows.length(); i++) {
                    JSONObject row = rows.getJSONObject(i);
                    labels.put(row.getString("id"),row.optString("tag"));
                }
            }
            boolean back;
            synchronized (Focus.class) {
                back = TodayData.signedOut(c) || !session.original.equals(session.verified);
                SharedPreferences.Editor edit = TodayData.prefs(c).edit();
                session.unlock(edit);
                if (tags != null) edit.putString("tags",tags.toString());
                edit.putString("cached-labels",labels.toString()).putString("rows", rows.toString())
                        .putString("date",date).putLong("updated",System.currentTimeMillis())
                        .putBoolean("stale",false).commit();
                if (back) Focus.notify(c);
            }
            if (back) {
                if (TodayData.prefs(c).getAll().keySet().stream().anyMatch(k -> k.startsWith("record-") || k.equals("focus-command")))
                    FocusWorker.sync(c);
                else FocusWorker.refresh(c);
            }
        } catch (IOException | JSONException offline) {
            TodayData.prefs(c).edit().putBoolean("stale", true).apply();
        }
        TodayWidget.draw(c);
        TodaySurfaces.notifyToday(c);
    }
}
