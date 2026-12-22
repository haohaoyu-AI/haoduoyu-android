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

    private static volatile boolean onScreen;
    private static volatile long leftAt;
    /** The website is on screen, or was at that moment, and announced the end of a session itself. */
    static boolean shownAt(long elapsed) { return onScreen || leftAt > elapsed + 1000; }

    public static void entered() { onScreen = true; }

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
        if (date.isEmpty() || TodayData.signedOut(c)) return "今日待办";
        return (date.equals(TodayData.day(java.time.Instant.now())) ? "今日待办" : date + " 待办") + " · " + count;
    }

    static final String SIGNED_OUT_TEXT = "请回 App 登录后查看";

    static String empty(Context c) {
        if (TodayData.signedOut(c)) return SIGNED_OUT_TEXT;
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

    /** Tapping a row completes it, the same broadcast the desktop widget uses. */
    static PendingIntent completeRow(Context c, String date, org.json.JSONObject row, int index) {
        Intent check = new Intent(c, TodayWidget.class).setAction(TodayWidget.CHECK).putExtra(TodayData.EPOCH, TodayData.epoch(c))
                .setData(new android.net.Uri.Builder().scheme("notice").appendPath(Long.toString(TodayData.epoch(c))).appendPath(row.optString("id")).build())
                .putExtra("date", date).putExtra("id", row.optString("id")).putExtra("version", row.optLong("version"));
        return PendingIntent.getBroadcast(c, 200 + index, check, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
    }

    /** Expanded view (5.2.4): up to five todos, each one tap to finish. */
    static android.widget.RemoteViews expanded(Context c, JSONArray rows) {
        android.widget.RemoteViews view = new android.widget.RemoteViews(c.getPackageName(), R.layout.live_notice);
        String date = TodayData.prefs(c).getString("date", "");
        boolean today = date.equals(TodayData.day(java.time.Instant.now()));
        int shown = Math.min(5, rows.length());
        for (int i = 0; i < shown; i++) {
            org.json.JSONObject row = rows.optJSONObject(i);
            if (row == null) continue;
            android.widget.RemoteViews line = new android.widget.RemoteViews(c.getPackageName(), R.layout.live_notice_row);
            line.setTextViewText(R.id.live_notice_text, row.optString("text"));
            // Yesterday's leftovers cannot be completed from here (the worker only accepts today's date).
            line.setOnClickPendingIntent(R.id.live_notice_row, today ? completeRow(c, date, row, i) : open(c));
            view.addView(R.id.live_notice_rows, line);
        }
        if (rows.length() > shown) {
            view.setTextViewText(R.id.live_notice_more, "还有 " + (rows.length() - shown) + " 条，点开查看");
            view.setViewVisibility(R.id.live_notice_more, android.view.View.VISIBLE);
            view.setOnClickPendingIntent(R.id.live_notice_more, open(c));
        } else if (rows.length() == 0) {
            view.setTextViewText(R.id.live_notice_more, empty(c));
            view.setViewVisibility(R.id.live_notice_more, android.view.View.VISIBLE);
        }
        return view;
    }

    // 先同步关掉旧入口，不能让紧跟着的 onPause 或迟到的网络响应抢先。
    public static void signedOut(Context c) { hide(c.getApplicationContext()); }

    static void hide(Context c) {
        synchronized (Focus.class) {
            TodayData.signOut(c);
            Focus.notify(c);
            notifyToday(c);
            TodayWidget.draw(c);
        }
    }

    public static void loginSeen(Context c) {
        if (TodayData.owner(c).isEmpty() && !TodayData.signedOut(c)) hide(c);
        TodayWorker.refresh(c);
    }

    public static void recheck(Context c) {
        hide(c);
        TodayWorker.refresh(c);
    }

    public static void openFocus(Activity activity) {
        activity.startActivity(WidgetEntry.intent(activity,"focus"));
    }

    /** 离开 App 时（PwaShellActivity.onPause）：挂件还停在「未登录」就马上重读一次，刚在 App 里登录好的，回到桌面就能看到。 */
    public static void leaving(Context c) {
        onScreen = false;
        leftAt = android.os.SystemClock.elapsedRealtime();
        if (TodayData.signedOut(c)) TodayWorker.refresh(c);
    }

    public static void notifyToday(Context c) {
        synchronized (Focus.class) { showToday(c); }
    }

    private static void showToday(Context c) {
        NotificationManager nm = c.getSystemService(NotificationManager.class);
        if (!enabled(c) || !nm.areNotificationsEnabled()) { nm.cancel(NOTICE); return; }
        NotificationChannel channel = new NotificationChannel(CHANNEL, "今日待办", NotificationManager.IMPORTANCE_LOW);
        channel.setSound(null, null);
        channel.enableVibration(false);
        channel.setShowBadge(false);
        nm.createNotificationChannel(channel);
        JSONArray rows = TodayData.rows(c);
        String body = rows.length() == 0 ? empty(c) : summary(rows);
        Notification.Builder b = new Notification.Builder(c, CHANNEL).setSmallIcon(R.drawable.ic_todo)
                .setContentTitle(heading(c, rows.length())).setSubText(TodayData.stamp(c))
                .setContentText(body).setStyle(new Notification.DecoratedCustomViewStyle())
                .setCustomBigContentView(expanded(c, rows))
                .setVisibility(Notification.VISIBILITY_PRIVATE).setContentIntent(open(c))
                .setShowWhen(false).setOnlyAlertOnce(true).setOngoing(true);
        if (!TodayData.signedOut(c)) {
            b.addAction(0, "＋待办", TodayWidget.entry(c, "add"));
            boolean active = Focus.read(c,"local-focus").has("id") || Focus.read(c,"focus").optJSONObject("session") != null;
            b.addAction(0, active ? "查看专注" : "开始专注", active ? TodayWidget.entry(c,"focus")
                    : Focus.action(c,new org.json.JSONObject(),"start"));
        }
        nm.notify(NOTICE, b.build());
    }
}
