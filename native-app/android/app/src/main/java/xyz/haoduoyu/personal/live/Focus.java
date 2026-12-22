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
        TodayData.Session login = new TodayData.Session(c,false);
        JSONObject current = login.send("/focus/current", "GET", null);
        JSONObject s = current.optJSONObject("session");
        synchronized (Focus.class) {
            if (!login.current()) return;
            // Keep the snapshot used by an unacknowledged notification action.
            if (!read(c,"focus-command").has("path")) {
                JSONObject old = read(c,"focus"), previous = old.optJSONObject("session");
                JSONObject fresh = current.optJSONObject("session");
                if (old.has("ackedFrom") && previous != null && fresh != null &&
                        previous.optString("id").equals(fresh.optString("id")) && previous.optLong("version")==fresh.optLong("version"))
                    current.put("ackedFrom",old.getLong("ackedFrom"));
                stamp(c,current);
                TodayData.prefs(c).edit().putString("focus",current.toString()).apply();
                if (s != null && "running".equals(s.optString("status")) && !s.isNull("remaining_seconds")
                        && s.getLong("remaining_seconds") == 0) {
                    // The observer only reads. Submit the deadline through the same durable,
                    // version-checked command path as a tap on Finish.
                    command(c,new Intent().putExtra("automatic",true).putExtra("operation","finish").putExtra("id",s.getString("id"))
                            .putExtra("version",s.getLong("version")));
                }
            }
        }
    }

    private static void stamp(Context c, JSONObject timer) throws JSONException {
        timer.put("received",System.currentTimeMillis()).put("elapsed",android.os.SystemClock.elapsedRealtime())
                .put("boot",android.provider.Settings.Global.getInt(c.getContentResolver(),"boot_count",-1));
    }

    static long seconds(Context c, JSONObject s, JSONObject anchor) {
        long limit = s.isNull("planned_seconds") ? 86400 : s.optLong("planned_seconds");
        long total = s.optLong("focused_seconds");
        if ("running".equals(s.optString("status"))) {
            long delta = System.currentTimeMillis() - anchor.optLong("received",anchor.optLong("started",System.currentTimeMillis()));
            if (anchor.has("elapsed") && anchor.optInt("boot") ==
                    android.provider.Settings.Global.getInt(c.getContentResolver(),"boot_count",-1))
                delta = android.os.SystemClock.elapsedRealtime() - anchor.optLong("elapsed");
            total += Math.max(0,delta) / 1000;
        }
        return Math.min(limit,total);
    }

    static String duration(long seconds) {
        return String.format(java.util.Locale.ROOT, "%d:%02d:%02d", seconds / 3600, seconds / 60 % 60, seconds % 60);
    }

    static String today(Context c) {
        if (TodayData.signedOut(c)) return "—";
        JSONObject day = read(c, "focus").optJSONObject("today");
        return day != null && TodayData.day(Instant.now()).equals(day.optString("date"))
                ? duration(day.optLong("total_seconds")) : "—";
    }

    private static boolean expired(Context c, JSONObject session, JSONObject snapshot) {
        return "running".equals(session.optString("status")) && !session.isNull("planned_seconds")
                && seconds(c,session,snapshot) >= session.optLong("planned_seconds");
    }

    static synchronized boolean remoteNoticeVisible(Context c) {
        JSONObject snapshot = read(c,"focus"), session = snapshot.optJSONObject("session");
        NotificationManager nm = c.getSystemService(NotificationManager.class);
        if (session == null || expired(c,session,snapshot) || !TodaySurfaces.enabled(c) || !nm.areNotificationsEnabled())
            return false;
        NotificationChannel channel = nm.getNotificationChannel("focus");
        if (channel != null && channel.getImportance() == NotificationManager.IMPORTANCE_NONE) return false;
        for (android.service.notification.StatusBarNotification notice : nm.getActiveNotifications())
            if (notice.getId() == NOTICE) return true;
        return false;
    }

    static synchronized String takeFeedback(Context c) {
        SharedPreferences prefs = TodayData.prefs(c);
        String message = prefs.getString("focus-feedback","");
        if (!message.isEmpty()) prefs.edit().remove("focus-feedback").commit();
        return message;
    }

    static synchronized void offline(Context c) throws JSONException {
        if (TodayData.signedOut(c)) return;
        if (read(c, "local-focus").has("id")) { notify(c); return; }
        if (remoteNoticeVisible(c)) {
            TodaySurfaces.message(c,"已有跨设备专注，请在通知栏继续或结束");
            return;
        }
        long now = System.currentTimeMillis();
        JSONObject local = new JSONObject().put("id", UUID.randomUUID().toString()).put("status", "running")
                .put("started", now).put("version", 1);
        stamp(c,local);
        TodayData.prefs(c).edit().putString("local-focus", local.toString()).commit();
        notify(c);
        TodayWidget.updateFocus(c);
        TodaySurfaces.notifyToday(c);
    }

    static PendingIntent action(Context c, JSONObject s, String name) {
        Intent i = new Intent(c, TodayWidget.class).setAction(ACTION).putExtra(TodayData.EPOCH,TodayData.epoch(c))
                .setData(new Uri.Builder().scheme("focus").authority("action").appendPath(Long.toString(TodayData.epoch(c))).appendPath(s.optString("id"))
                        .appendPath(name).appendPath(s.optString("version")).build())
                .putExtra("id", s.optString("id")).putExtra("operation", name)
                .putExtra("version", s.optLong("version")).putExtra("planned", !s.isNull("planned_seconds"));
        return PendingIntent.getBroadcast(c, 0, i, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
    }

    static String title(JSONObject s) {
        String title = s.isNull("todo_text") ? "" : s.optString("todo_text").trim();
        if (title.isEmpty() && !s.isNull("label")) title = s.optString("label").trim();
        return title.isEmpty() ? "专注" : title;
    }

    static synchronized void notify(Context c) {
        FocusAlert.follow(c);
        NotificationManager nm = c.getSystemService(NotificationManager.class);
        JSONObject current = read(c,"focus"), local = read(c,"local-focus");
        JSONObject s = local.has("id") ? local : current.optJSONObject("session");
        if (TodayData.signedOut(c) || s == null || !nm.areNotificationsEnabled() || (!local.has("id")
                && (!TodaySurfaces.enabled(c) || expired(c,s,current)))) {
            nm.cancel(NOTICE);
            return;
        }
        JSONObject cmd = read(c,"focus-command");
        boolean waiting = !local.has("id") && cmd.has("path");
        if (waiting && (cmd.optString("path").endsWith("/finish") || cmd.has("finish"))) { nm.cancel(NOTICE); return; }
        boolean running = "running".equals(s.optString("status")) && !waiting;
        boolean timed = !s.isNull("planned_seconds");
        long limit = timed ? s.optLong("planned_seconds") : 86400;
        long elapsed = waiting ? cmd.optLong("seconds",s.optLong("focused_seconds")) :
                seconds(c,s,local.has("id") ? local : current);
        long remaining = Math.max(0,limit-elapsed);
        String title = title(s);
        nm.createNotificationChannel(new NotificationChannel("focus","专注计时",NotificationManager.IMPORTANCE_LOW));
        boolean ticking = running && remaining > 0;
        String state = running ? (timed ? "剩余时间" : "已专注") : "已暂停";
        if (waiting && cmd.optString("path").endsWith("/resume")) state = "待继续";
        Notification.Builder b = new Notification.Builder(c,"focus").setSmallIcon(R.drawable.ic_todo)
                .setContentTitle(title + " · " + state).setOnlyAlertOnce(true).setOngoing(true)
                .setVisibility(Notification.VISIBILITY_PRIVATE).setContentIntent(TodaySurfaces.open(c))
                .setShowWhen(ticking).setUsesChronometer(ticking).setChronometerCountDown(timed);
        if (ticking) {
            b.setWhen(System.currentTimeMillis() + (timed ? remaining : -elapsed) * 1000);
            // Android removes the running clock at its budget even in Doze or without network.
            if (!local.has("id")) b.setTimeoutAfter(remaining * 1000);
        } else b.setContentText((timed ? "剩余 " + duration(remaining) : "已专注 " + duration(elapsed))
                + (waiting ? " · 等待联网同步" : ""));
        if (local.has("id")) b.setSubText("仅本机 · 联网后补交");
        if (!waiting) b.addAction(0,running ? "暂停" : "继续",action(c,s,running ? "pause" : "resume"));
        b.addAction(0,"结束",action(c,s,"finish"));
        nm.notify(NOTICE,b.build());
    }

    static void command(Context c, Intent i) throws JSONException {
        if ("start".equals(i.getStringExtra("operation"))) {
            if (TodayData.signedOut(c) || read(c,"local-focus").has("id")
                    || read(c,"focus").optJSONObject("session") != null || read(c,"focus-command").has("path")) return;
            android.net.ConnectivityManager network = c.getSystemService(android.net.ConnectivityManager.class);
            if (network.getActiveNetwork() == null) {
                offline(c);
                TodaySurfaces.message(c,"仅本机计时，联网后补交");
            }
            else FocusWorker.start(c);
        } else if (recordCommand(c,i)) {
            TodayWidget.updateFocus(c);
            TodaySurfaces.notifyToday(c);
            FocusWorker.sync(c);
        }
    }

    static synchronized boolean recordCommand(Context c, Intent i) throws JSONException {
        if (TodayData.signedOut(c)) return false;
        String op = i.getStringExtra("operation"), id = i.getStringExtra("id");
        if (!("finish".equals(op) || "pause".equals(op) || "resume".equals(op))) return false;
        JSONObject local = read(c,"local-focus");
        long version = i.getLongExtra("version",-1), now = System.currentTimeMillis();
        if (local.optString("id").equals(id)) {
            if (local.optLong("version") != version && !("finish".equals(op) && local.optLong("version")==version+1)) return false;
            SharedPreferences.Editor edit = TodayData.prefs(c).edit();
            if ("running".equals(local.optString("status"))) {
                long total = seconds(c,local,local);
                long segment = total - local.optLong("focused_seconds");
                if (segment > 0) {
                    String recordId = UUID.randomUUID().toString();
                    long start = local.getLong("started");
                    JSONObject record = new JSONObject().put("id",recordId)
                            .put("started_at",Instant.ofEpochMilli(start).toString())
                            .put("ended_at",Instant.ofEpochMilli(start+segment*1000).toString()).put("focused_seconds",segment).put("device","安卓");
                    edit.putString("record-"+recordId,record.toString());
                }
                local.put("focused_seconds",total);
            }
            stamp(c,local);
            local.put("status","resume".equals(op) ? "running" : "paused").put("started",now).put("version",local.optLong("version")+1);
            if ("finish".equals(op)) edit.remove("local-focus");
            else edit.putString("local-focus",local.toString());
            edit.commit();
        } else {
            JSONObject current = read(c,"focus"), s = current.optJSONObject("session");
            if (s == null || !s.optString("id").equals(id)) return false;
            if (version != s.optLong("version") && !("finish".equals(op) && current.optLong("ackedFrom",-2)==version)) return false;
            JSONObject pending = read(c,"focus-command");
            if (pending.has("path") && (!"finish".equals(op) || pending.optString("path").endsWith("/finish") || pending.has("finish"))) return false;
            JSONObject body = new JSONObject().put("version",s.getLong("version")).put("device","安卓");
            if ("finish".equals(op) && s.isNull("planned_seconds")) body.put("end_at",Instant.ofEpochMilli(now).toString());
            JSONObject cmd = new JSONObject().put("path","/focus/sessions/"+Uri.encode(id)+"/"+op).put("body",body)
                    .put("seconds",seconds(c,s,current));
            if (i.getBooleanExtra("automatic",false)) cmd.put("automatic",true);
            if (pending.has("path")) cmd = pending.put("finish",cmd);
            TodayData.prefs(c).edit().putString("focus-command",cmd.toString()).commit();
        }
        notify(c);
        return true;
    }

    private static synchronized void acknowledge(Context c, TodayData.Session login, JSONObject command, JSONObject result) throws JSONException {
        if (!login.current()) return;
        SharedPreferences.Editor edit = TodayData.prefs(c).edit();
        JSONObject pending = read(c,"focus-command"), next = pending.optJSONObject("finish");
        JSONObject current = read(c,"focus");
        if (result == null || "finished".equals(result.optString("status"))) {
            current.put("session",JSONObject.NULL);
            next = null;
        } else {
            current.put("session",result).put("ackedFrom",command.getJSONObject("body").getLong("version"));
            if (next != null) next.getJSONObject("body").put("version",result.getLong("version"));
        }
        stamp(c,current);
        edit.putString("focus",current.toString());
        if (next == null) edit.remove("focus-command");
        else edit.putString("focus-command",next.toString());
        edit.commit();
        notify(c);
    }

    static boolean sync(Context c) throws IOException, JSONException {
        TodayData.Session login = new TodayData.Session(c,false);
        if (!login.current()) return false;
        boolean retry = false, reconcileDeadline = false;
        JSONObject cmd;
        while ((cmd = read(c,"focus-command")).has("path")) {
            try {
                JSONObject session = login.send(cmd.getString("path"),"POST",cmd.getJSONObject("body"));
                acknowledge(c,login,cmd,session);
            } catch (TodayData.ApiError e) {
                if (e.retryable()) { retry = true; break; }
                // 没登录（2026-12-17 网站要登录）：核对命令和离线时段都留在手机里，不算被网站拒绝；
                // 回 App 登录后第一次读到待办就补交（TodayWorker.refreshRows），打开 App 时也会再试（TodayWorker.schedule）。
                if (e.status == 401) return false;
                acknowledge(c,login,cmd,null);
                // The sync worker reads /focus/current after draining the queue.
                if (!(e.status == 409 && cmd.optBoolean("automatic")))
                    TodaySurfaces.message(c,"专注操作未生效，正在读取网站状态");
                else reconcileDeadline = true;
            } catch (IOException e) { retry = true; break; }
        }
        SharedPreferences prefs = TodayData.prefs(c);
        for (String key : prefs.getAll().keySet()) if (key.startsWith("record-")) {
            try { login.send("/focus/records","POST",read(c,key)); }
            catch (TodayData.ApiError e) {
                if (e.retryable()) { retry = true; continue; }
                if (e.status == 401) return false; // 没登录：这一段和后面的都留着，登录后再交
                boolean overlap = e.status == 409 && "FOCUS_OVERLAP".equals(e.code);
                SharedPreferences.Editor edit = prefs.edit().remove(key);
                if (!overlap) edit.putString("rejected-"+key,prefs.getString(key,"{}"));
                String message = overlap ? "该时段与网站专注重叠，已跳过" : "网站拒绝了一个专注时段，原记录已保存在本机";
                synchronized (Focus.class) { edit.putString("focus-feedback",message).commit(); }
                TodaySurfaces.message(c,message);
                continue;
            } catch (IOException | JSONException e) { retry = true; continue; }
            prefs.edit().remove(key).commit();
        }
        if (reconcileDeadline && !TodaySurfaces.visible(c)) refresh(c);
        return retry;
    }
}
