package xyz.haoduoyu.personal.live;

import android.appwidget.AppWidgetManager;
import android.content.*;
import androidx.work.*;
import org.json.*;
import java.io.IOException;
import java.time.Instant;
import java.util.concurrent.TimeUnit;

public final class TodayWorker extends Worker {
    public TodayWorker(Context context, WorkerParameters parameters) { super(context, parameters); }

    public static void refresh(Context c) {
        WorkManager.getInstance(c).enqueue(new OneTimeWorkRequest.Builder(TodayWorker.class).build());
    }

    static void complete(Context c, String id, String date, long version) {
        Data data = new Data.Builder().putString("id", id).putString("date", date).putLong("version", version).build();
        WorkManager.getInstance(c).enqueue(new OneTimeWorkRequest.Builder(TodayWorker.class).setInputData(data).build());
    }

    public static void schedule(Context c) {
        WorkManager work = WorkManager.getInstance(c);
        if (!TodaySurfaces.enabled(c) && TodayWidget.ids(c).length == 0) {
            work.cancelUniqueWork("today-periodic");
            return;
        }
        work.enqueueUniquePeriodicWork("today-periodic", ExistingPeriodicWorkPolicy.KEEP,
                new PeriodicWorkRequest.Builder(TodayWorker.class, 30, TimeUnit.MINUTES)
                        .setInitialDelay(30, TimeUnit.MINUTES).build());
        refresh(c);
    }

    @Override public Result doWork() {
        synchronized (TodayWorker.class) {
            Context c = getApplicationContext();
            String date = TodayData.day(Instant.now());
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
                TodayData.prefs(c).edit().putString("rows", rows.toString()).putString("date", date)
                        .putLong("updated", System.currentTimeMillis()).putBoolean("stale", false).apply();
            } catch (IOException | JSONException offline) {
                TodayData.prefs(c).edit().putBoolean("stale", true).apply();
            }
            TodayWidget.draw(c);
            TodaySurfaces.notifyToday(c);
            return Result.success();
        }
    }
}
