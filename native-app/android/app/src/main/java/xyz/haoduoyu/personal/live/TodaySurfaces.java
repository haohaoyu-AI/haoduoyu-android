package xyz.haoduoyu.personal.live;

import android.Manifest;
import android.app.*;
import android.appwidget.AppWidgetManager;
import android.content.*;
import android.content.pm.PackageManager;
import android.os.Build;
import org.json.JSONArray;
import xyz.haoduoyu.personal.R;
import xyz.haoduoyu.personal.pwa.PwaShellActivity;

public final class TodaySurfaces {
    public static final String OPEN = "xyz.haoduoyu.personal.OPEN_DAILY";
    public static final int PERMISSION = 71;
    private static final String CHANNEL = "daily-todos";
    static final int NOTICE = 7913;

    public static boolean enabled(Context c) { return TodayData.prefs(c).getBoolean("enabled", true); }

    static boolean visible(Context c) {
        return (enabled(c) && c.getSystemService(NotificationManager.class).areNotificationsEnabled())
                || TodayWidget.ids(c).length > 0;
    }

    static void message(Context c, String text) {
        new android.os.Handler(android.os.Looper.getMainLooper()).post(() ->
                android.widget.Toast.makeText(c,text,android.widget.Toast.LENGTH_LONG).show());
    }

    public static void foreground(Activity activity) {
        TodayWorker.schedule(activity);
        if (enabled(activity) && Build.VERSION.SDK_INT >= 33 &&
                activity.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED &&
                !TodayData.prefs(activity).getBoolean("asked", false)) {
            TodayData.prefs(activity).edit().putBoolean("asked", true).apply();
            activity.requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, PERMISSION);
        }
    }

    public static void enable(Activity activity, boolean value) {
        TodayData.prefs(activity).edit().putBoolean("enabled", value).apply();
        Focus.notify(activity);
        if (!value) activity.getSystemService(NotificationManager.class).cancel(NOTICE);
        foreground(activity);
    }

    public static void offlineFocus(Activity activity) {
        try { Focus.offline(activity); }
        catch (org.json.JSONException invalid) { throw new IllegalStateException(invalid); }
    }

    public static void pin(Activity activity) {
        AppWidgetManager manager = AppWidgetManager.getInstance(activity);
        if (manager.isRequestPinAppWidgetSupported())
            manager.requestPinAppWidget(new ComponentName(activity, TodayWidget.class), null, null);
        else android.widget.Toast.makeText(activity, "请长按桌面，在小组件中选择今日待办", android.widget.Toast.LENGTH_LONG).show();
    }

    static PendingIntent open(Context c) {
        return PendingIntent.getActivity(c, 0, new Intent(c, PwaShellActivity.class).setAction(OPEN),
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
    }

    static String heading(Context c, int count) {
        String date = TodayData.prefs(c).getString("date", "");
        if (date.isEmpty()) return "今日待办";
        return (date.equals(TodayData.day(java.time.Instant.now())) ? "今日待办" : date + " 待办") + " · " + count;
    }

    static String empty(Context c) {
        if (TodayData.prefs(c).getLong("updated", 0) == 0) return "暂未取得待办";
        return TodayData.day(java.time.Instant.now()).equals(TodayData.prefs(c).getString("date", ""))
                ? "今天的待办都完成了" : "上次没有未完成待办";
    }

    static String summary(JSONArray items) {
        StringBuilder text = new StringBuilder();
        for (int i = 0; i < Math.min(5, items.length()); i++) {
            if (i > 0) text.append('\n');
            text.append(items.optJSONObject(i).optString("text"));
        }
        if (items.length() > 5) text.append("\n还有 ").append(items.length() - 5).append(" 条");
        return text.toString();
    }

    public static void notifyToday(Context c) {
        NotificationManager nm = c.getSystemService(NotificationManager.class);
        if (!enabled(c) || !nm.areNotificationsEnabled()) return;
        NotificationChannel channel = new NotificationChannel(CHANNEL, "今日待办", NotificationManager.IMPORTANCE_LOW);
        channel.setSound(null, null);
        channel.enableVibration(false);
        channel.setShowBadge(false);
        nm.createNotificationChannel(channel);
        JSONArray rows = TodayData.rows(c);
        String body = rows.length() == 0 ? empty(c) : summary(rows);
        nm.notify(NOTICE, new Notification.Builder(c, CHANNEL).setSmallIcon(R.drawable.ic_todo)
                .setContentTitle(heading(c, rows.length())).setSubText(TodayData.stamp(c))
                .setContentText(body).setStyle(new Notification.BigTextStyle().bigText(body))
                .setVisibility(Notification.VISIBILITY_PRIVATE).setContentIntent(open(c))
                .setShowWhen(false).setOnlyAlertOnce(true).setOngoing(true).build());
    }
}
