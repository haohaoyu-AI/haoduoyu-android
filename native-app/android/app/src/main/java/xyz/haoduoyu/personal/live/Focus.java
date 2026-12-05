package xyz.haoduoyu.personal.live;

import android.app.*;
import android.content.*;
import android.net.Uri;
import androidx.work.*;
import org.json.*;
import java.io.IOException;
import java.time.Instant;
import java.util.UUID;
import xyz.haoduoyu.personal.R;

/** Cached server snapshot and a separate, durable timer for disconnected use. */
final class Focus {
    static final int NOTICE = 7914;
    static final String ACTION = "xyz.haoduoyu.personal.FOCUS_ACTION";
    static JSONObject read(Context c, String key) {
        try { return new JSONObject(TodayData.prefs(c).getString(key, "{}")); }
        catch (JSONException invalid) { return new JSONObject(); }
    }

    static void refresh(Context c) throws IOException, JSONException {
        JSONObject current = TodayData.api(c, "/focus/current", "GET", null);
        current.put("received", System.currentTimeMillis());
        TodayData.prefs(c).edit().putString("focus", current.toString()).apply();
    }

    static String duration(long seconds) {
        return String.format(java.util.Locale.ROOT, "%d:%02d:%02d", seconds / 3600, seconds / 60 % 60, seconds % 60);
    }

    static String today(Context c) {
        JSONObject day = read(c, "focus").optJSONObject("today");
        return day != null && TodayData.day(Instant.now()).equals(day.optString("date"))
                ? duration(day.optLong("total_seconds")) : "—";
    }

    static void offline(Context c) throws JSONException {
        if (read(c, "local-focus").has("id")) return;
        long now = System.currentTimeMillis();
        JSONObject local = new JSONObject().put("id", UUID.randomUUID().toString()).put("status", "running")
                .put("started", now).put("version", 1);
        TodayData.prefs(c).edit().putString("local-focus", local.toString()).commit();
        notify(c);
    }

    static PendingIntent action(Context c, JSONObject s, String name) {
        Intent i = new Intent(c, TodayWidget.class).setAction(ACTION)
                .setData(new Uri.Builder().scheme("focus").authority("action").appendPath(s.optString("id"))
                        .appendPath(name).appendPath(s.optString("version")).build())
                .putExtra("id", s.optString("id")).putExtra("operation", name)
                .putExtra("version", s.optLong("version")).putExtra("planned", !s.isNull("planned_seconds"));
        return PendingIntent.getBroadcast(c, 0, i, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
    }

    static void notify(Context c) {
        NotificationManager nm = c.getSystemService(NotificationManager.class);
        JSONObject current = read(c, "focus"), local = read(c, "local-focus");
        JSONObject s = local.has("id") ? local : current.optJSONObject("session");
        if (s == null || !nm.areNotificationsEnabled()) { nm.cancel(NOTICE); return; }
        boolean running = "running".equals(s.optString("status"));
        long now = System.currentTimeMillis();
        long start = local.has("id") ? local.optLong("started") : current.optLong("received", now);
        long limit = s.isNull("planned_seconds") ? 86400 : s.optLong("planned_seconds");
        long seconds = Math.min(limit, s.optLong("focused_seconds") + (running ? Math.max(0, now-start)/1000 : 0));
        String title = s.isNull("todo_text") ? "专注" : s.optString("todo_text");
        nm.createNotificationChannel(new NotificationChannel("focus", "专注计时", NotificationManager.IMPORTANCE_LOW));
        Notification.Builder b = new Notification.Builder(c, "focus").setSmallIcon(R.drawable.ic_todo)
                .setContentTitle(title + (running ? " · 已专注 " : " · 已暂停 ") + duration(seconds))
                .setWhen(now - seconds * 1000).setUsesChronometer(running && seconds < limit)
                .setShowWhen(running && seconds < limit).setOnlyAlertOnce(true).setOngoing(true)
                .setVisibility(Notification.VISIBILITY_PRIVATE).setContentIntent(TodaySurfaces.open(c));
        if (running) b.addAction(0, "暂停", action(c,s,"pause"));
        else b.addAction(0, "继续", action(c,s,"resume"));
        b.addAction(0,"结束",action(c,s,"finish"));
        nm.notify(NOTICE,b.build());
    }

    static void command(Context c, Intent i) throws JSONException {
        String op = i.getStringExtra("operation"), id = i.getStringExtra("id");
        JSONObject local = read(c, "local-focus");
        long version = i.getLongExtra("version", -1), now = System.currentTimeMillis();
        if (local.optString("id").equals(id)) {
            if (local.optLong("version") != version) return;
            SharedPreferences.Editor edit = TodayData.prefs(c).edit();
            if ("running".equals(local.optString("status"))) {
                long start = local.getLong("started");
                long seconds = Math.min(86400 - local.optLong("focused_seconds"), Math.max(0, now - start)/1000);
                if (seconds > 0) {
                    String recordId = UUID.randomUUID().toString();
                    JSONObject record = new JSONObject().put("id",recordId).put("started_at",Instant.ofEpochMilli(start).toString())
                            .put("ended_at",Instant.ofEpochMilli(start+seconds*1000).toString()).put("focused_seconds",seconds).put("device","安卓");
                    edit.putString("record-" + recordId, record.toString());
                }
                local.put("focused_seconds",local.optLong("focused_seconds") + seconds);
            }
            local.put("status","resume".equals(op) ? "running" : "paused").put("started",now).put("version",version+1);
            if ("finish".equals(op)) edit.remove("local-focus");
            else edit.putString("local-focus",local.toString());
            edit.commit();
            notify(c);
        } else {
            JSONObject s = read(c,"focus").optJSONObject("session");
            if (s == null || !s.optString("id").equals(id) || s.optLong("version") != version) return;
            JSONObject body = new JSONObject().put("version",version).put("device","安卓");
            if ("finish".equals(op) && s.isNull("planned_seconds")) body.put("end_at",Instant.ofEpochMilli(now).toString());
            JSONObject cmd = new JSONObject().put("path","/focus/sessions/"+Uri.encode(id)+"/"+op).put("body",body);
            TodayData.prefs(c).edit().putString("focus-command",cmd.toString()).commit();
            c.getSystemService(NotificationManager.class).cancel(NOTICE);
        }
        enqueueSync(c);
    }

    static void enqueueSync(Context c) {
        WorkManager.getInstance(c).enqueue(new OneTimeWorkRequest.Builder(TodayWorker.class)
                .setConstraints(new Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()).build());
    }

    static void sync(Context c) throws IOException, JSONException {
        SharedPreferences prefs = TodayData.prefs(c);
        JSONObject cmd = read(c,"focus-command");
        if (cmd.has("path")) {
            try { TodayData.api(c,cmd.getString("path"),"POST",cmd.getJSONObject("body")); }
            catch (TodayData.ApiError e) { if (e.status != 409 && e.status != 404) throw e; }
            prefs.edit().remove("focus-command").commit();
        }
        for (String key : prefs.getAll().keySet()) if (key.startsWith("record-")) {
            try { TodayData.api(c,"/focus/records","POST",read(c,key)); }
            catch (TodayData.ApiError e) { if (e.status != 409 || !"FOCUS_OVERLAP".equals(e.code)) throw e; }
            prefs.edit().remove(key).commit();
        }
    }
}
