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
        if (TodaySurfaces.visible(c))
            WorkManager.getInstance(c).enqueue(new OneTimeWorkRequest.Builder(TodayWorker.class).build());
    }

    static void complete(Context c, String id, String date, long version) {
        Data data = new Data.Builder().putString("id", id).putString("date", date).putLong("version", version).build();
        WorkManager.getInstance(c).enqueue(new OneTimeWorkRequest.Builder(TodayWorker.class).setInputData(data).build());
    }

    public static void schedule(Context c) {
        WorkManager work = WorkManager.getInstance(c);
        if (!TodaySurfaces.visible(c)) {
            work.cancelUniqueWork("today-periodic");
            return;
        }
        work.enqueueUniquePeriodicWork("today-periodic", ExistingPeriodicWorkPolicy.UPDATE,
                new PeriodicWorkRequest.Builder(TodayWorker.class, 15, TimeUnit.MINUTES)
                        .setInitialDelay(15, TimeUnit.MINUTES).build());
        refresh(c);
    }

    @Override public Result doWork() {
        synchronized (TodayWorker.class) {
            Context c = getApplicationContext();
            String date = TodayData.day(Instant.now());
            boolean retry = false;
            try { Focus.sync(c); } catch (IOException | JSONException failure) { retry = true; }
            try { Focus.refresh(c,getInputData().getBoolean("observer",false)); } catch (IOException | JSONException unavailable) { /* Keep cached session. */ }
            Focus.notify(c);
            String create = getInputData().getString("create");
            if (create != null) {
                try {
                    TodayData.api(c,"/todos","POST",new JSONObject().put("id",create)
                            .put("date",getInputData().getString("date")).put("text",getInputData().getString("text")));
                    String tag = getInputData().getString("tag");
                    if (!"全部".equals(tag)) TodayData.api(c,"/todo-tags/"+create,"PUT",new JSONObject().put("tag",tag));
                } catch (TodayData.ApiError error) {
                    if (error.status >= 500 || error.status == 429) return Result.retry();
                    return Result.failure();
                } catch (IOException | JSONException error) { return Result.retry(); }
            }
            String id = getInputData().getString("id");
            if (id != null && date.equals(getInputData().getString("date"))) {
                try {
                    TodayData.request(c, "/" + android.net.Uri.encode(id), new JSONObject()
                            .put("completed", true).put("version", getInputData().getLong("version", -1)));
                } catch (IOException | JSONException error) {
                    new android.os.Handler(android.os.Looper.getMainLooper()).post(() ->
                            android.widget.Toast.makeText(c, "未能勾选，请查看最新待办后重试", android.widget.Toast.LENGTH_SHORT).show());
                }
            }
            try {
                JSONArray rows = TodayData.unfinished(TodayData.request(c, "?date=" + date, null), date);
                if (TodayWidget.ids(c).length > 0) {
                    try { WidgetTags.refresh(c,rows); } catch (IOException | JSONException unavailable) {
                        JSONObject cached = Focus.read(c,"cached-labels");
                        for (int i=0; i<rows.length(); i++) {
                            JSONObject row = rows.getJSONObject(i);
                            row.put("tag",cached.optString(row.getString("id")));
                        }
                    }
                    JSONObject labels = new JSONObject();
                    for (int i=0; i<rows.length(); i++) {
                        JSONObject row = rows.getJSONObject(i);
                        labels.put(row.getString("id"),row.optString("tag"));
                    }
                    TodayData.prefs(c).edit().putString("cached-labels",labels.toString()).apply();
                }
                TodayData.prefs(c).edit().putString("rows", rows.toString()).putString("date", date)
                        .putLong("updated", System.currentTimeMillis()).putBoolean("stale", false).apply();
            } catch (IOException | JSONException offline) {
                TodayData.prefs(c).edit().putBoolean("stale", true).apply();
            }
            TodayWidget.draw(c);
            TodaySurfaces.notifyToday(c);
            return retry ? Result.retry() : Result.success();
        }
    }
}
