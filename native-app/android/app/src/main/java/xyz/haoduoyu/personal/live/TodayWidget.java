package xyz.haoduoyu.personal.live;

import android.app.PendingIntent;
import android.appwidget.*;
import android.content.*;
import android.os.Build;
import android.widget.RemoteViews;
import org.json.JSONObject;
import xyz.haoduoyu.personal.R;

public final class TodayWidget extends AppWidgetProvider {
    static final String CHECK = "xyz.haoduoyu.personal.COMPLETE_DAILY";

    static int[] ids(Context c) {
        AppWidgetManager manager = AppWidgetManager.getInstance(c);
        int[] live = manager.getAppWidgetIds(new ComponentName(c, TodayWidget.class));
        if (!requiresLogin(c)) return live;
        // 旧的 2×2 和 4×2 来源是独立的本地副本。登录启用后也只能展示本次核验过的列表。
        int[] small = manager.getAppWidgetIds(new ComponentName(c,xyz.haoduoyu.personal.TodayWidget.class));
        int[] wide = manager.getAppWidgetIds(new ComponentName(c,xyz.haoduoyu.personal.WideTodayWidget.class));
        int[] all = java.util.Arrays.copyOf(live,live.length+small.length+wide.length);
        System.arraycopy(small,0,all,live.length,small.length);
        System.arraycopy(wide,0,all,live.length+small.length,wide.length);
        return all;
    }

    public static boolean requiresLogin(Context c) {
        return TodayData.signedOut(c) || !TodayData.owner(c).isEmpty();
    }

    public static void drawLegacy(Context c, Runnable publicDraw) {
        synchronized (Focus.class) {
            if (requiresLogin(c)) drawCurrent(c);
            else publicDraw.run();
        }
    }

    @Override public void onReceive(Context c, Intent intent) {
        String action = intent.getAction();
        if ((Focus.ACTION.equals(action) || CHECK.equals(action) || "select".equals(action))
                && !TodayData.allowed(c, intent.getLongExtra(TodayData.EPOCH, -1))) return;
        if (FocusAlert.DUE.equals(action)) {
            // Reading the website may take a few seconds. Null only when called without a broadcast.
            BroadcastReceiver.PendingResult result = goAsync();
            FocusAlert.due(c.getApplicationContext(),() -> { if (result != null) result.finish(); });
        } else if (Focus.ACTION.equals(intent.getAction())) {
            try { Focus.command(c, intent); } catch (org.json.JSONException ignored) { }
        } else if ("select".equals(intent.getAction())) {
            WidgetTags.select(c,intent.getStringExtra("tag"));
        } else if (CHECK.equals(intent.getAction())) {
            String id = intent.getStringExtra("id");
            if (id != null) TodayWorker.complete(c, id, intent.getStringExtra("date"), intent.getLongExtra("version", -1));
        } else super.onReceive(c, intent);
    }

    @Override public void onUpdate(Context c, AppWidgetManager manager, int[] ids) {
        draw(c);
        TodayWorker.schedule(c);
    }
    @Override public void onDisabled(Context c) { TodayWorker.schedule(c); }

    @Override public void onAppWidgetOptionsChanged(Context c, AppWidgetManager m, int id, android.os.Bundle options) { draw(c); }

    static PendingIntent entry(Context c, String action) {
        return PendingIntent.getActivity(c,0,WidgetEntry.intent(c,action)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_MULTIPLE_TASK),PendingIntent.FLAG_IMMUTABLE);
    }

    static void updateFocus(Context c) {
        synchronized (Focus.class) {
            if (TodayData.signedOut(c)) return;
            updateTime(c);
        }
    }

    private static void updateTime(Context c) {
        AppWidgetManager manager = AppWidgetManager.getInstance(c);
        for (int widget : ids(c)) {
            RemoteViews view = new RemoteViews(c.getPackageName(),R.layout.live_today_widget);
            footer(c,view,manager.getAppWidgetOptions(widget));
            manager.partiallyUpdateAppWidget(widget,view);
        }
    }

    private static void footer(Context c, RemoteViews view, android.os.Bundle options) {
        boolean small = options.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH,110) < 220;
        JSONObject current = Focus.read(c,"focus"), local = Focus.read(c,"local-focus");
        boolean offline = local.has("id");
        JSONObject session = offline ? local : current.optJSONObject("session");
        boolean waiting = !offline && Focus.read(c,"focus-command").has("path");
        boolean active = session != null;
        view.setImageViewResource(R.id.live_footer,active ? R.drawable.live_button : R.drawable.live_idle);
        view.setTextColor(R.id.live_focus,active ? 0xffffb789 : 0xff393531);
        view.setViewVisibility(R.id.live_timer,active ? android.view.View.VISIBLE : android.view.View.GONE);
        view.setOnClickPendingIntent(R.id.live_focus,entry(c,"focus"));
        view.setOnClickPendingIntent(R.id.live_timer,entry(c,"focus"));
        if (!active) {
            String total = Focus.today(c);
            if (small && !"—".equals(total)) {
                String[] parts = total.split(":");
                total = (Integer.parseInt(parts[0])*60 + Integer.parseInt(parts[1])) + " 分";
            }
            view.setTextViewText(R.id.live_focus,"今日专注 " + total);
            view.setTextViewText(R.id.live_control,small ? "专注" : "开始专注");
            view.setOnClickPendingIntent(R.id.live_control,Focus.action(c,new JSONObject(),"start"));
            return;
        }
        boolean running = "running".equals(session.optString("status"));
        long seconds = Focus.seconds(c,session,offline ? local : current);
        view.setTextViewText(R.id.live_focus,waiting ? "待同步" : offline ? "仅本机" : running ? "专注中" : "已暂停");
        view.setChronometer(R.id.live_timer,android.os.SystemClock.elapsedRealtime()-seconds*1000,null,running && !waiting);
        view.setTextViewText(R.id.live_control,waiting ? "查看" : running ? "暂停" : "继续");
        view.setOnClickPendingIntent(R.id.live_control,waiting ? entry(c,"focus") :
                Focus.action(c,session,running ? "pause" : "resume"));
    }

    static void draw(Context c) {
        synchronized (Focus.class) { drawCurrent(c); }
    }

    private static void drawCurrent(Context c) {
        if (requiresLogin(c)) xyz.haoduoyu.personal.TodayWidget.cancelOldEntries(c);
        int[] ids = ids(c);
        if (ids.length == 0) return;
        AppWidgetManager manager = AppWidgetManager.getInstance(c);
        for (int widget : ids) {
            if (TodayData.signedOut(c)) {
                // 直接换掉旧布局，避免 Launcher 等待 RemoteViewsFactory 刷新时继续显示旧行。
                RemoteViews locked = new RemoteViews(c.getPackageName(), R.layout.live_today_locked);
                locked.setOnClickPendingIntent(R.id.live_locked, TodaySurfaces.open(c));
                manager.updateAppWidget(widget,locked);
                continue;
            }
            RemoteViews view = content(c,manager.getAppWidgetOptions(widget));
            view.setRemoteAdapter(R.id.live_list, new Intent(c, TodayList.class));
            manager.updateAppWidget(widget, view);
        }
        manager.notifyAppWidgetViewDataChanged(ids, R.id.live_list);
    }

    static RemoteViews content(Context c, android.os.Bundle options) {
        RemoteViews view = new RemoteViews(c.getPackageName(), R.layout.live_today_widget);
        view.setTextViewText(R.id.live_heading, TodaySurfaces.heading(c, WidgetTags.filtered(c).length()));
        view.setTextViewText(R.id.live_stamp, TodayData.stamp(c));
        view.setTextViewText(R.id.live_empty, "全部".equals(WidgetTags.selected(c)) ? TodaySurfaces.empty(c) : "当前标签没有待办");
        view.setOnClickPendingIntent(R.id.live_heading, TodaySurfaces.open(c));
        view.setEmptyView(R.id.live_list, R.id.live_empty);
        int flags = PendingIntent.FLAG_UPDATE_CURRENT;
        if (Build.VERSION.SDK_INT >= 31) flags |= PendingIntent.FLAG_MUTABLE;
        view.setPendingIntentTemplate(R.id.live_list, PendingIntent.getActivity(c, 0,
                WidgetEntry.intent(c,"row").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_MULTIPLE_TASK)
                        .setData(android.net.Uri.parse("today://list/"+TodayData.epoch(c))), flags));
        footer(c,view,options);
        boolean shortWidget = options.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT,110) < 150;
        boolean stale = TodayData.stamp(c).startsWith("上次更新");
        view.setViewVisibility(R.id.live_stamp,shortWidget && !stale ? android.view.View.GONE : android.view.View.VISIBLE);
        view.setViewVisibility(R.id.live_tags,shortWidget && stale ? android.view.View.GONE : android.view.View.VISIBLE);
        view.setOnClickPendingIntent(R.id.live_add, entry(c,"add"));
        view.removeAllViews(R.id.live_tags);
        java.util.List<String> tags = WidgetTags.names(c);
        int width = options.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH,110) - 20;
        android.graphics.Paint paint = new android.graphics.Paint();
        paint.setTextSize(13 * c.getResources().getDisplayMetrics().scaledDensity);
        float density = c.getResources().getDisplayMetrics().density;
        for (int index=0; index<tags.size(); index++) {
            String tag = tags.get(index);
            String label = tag;
            int needed = (int)Math.ceil(paint.measureText(label)/density) + 10;
            boolean more = width < needed + (index+1 < tags.size() ? 42 : 0);
            boolean selectedTag = !more && tag.equals(WidgetTags.selected(c));
            RemoteViews chip = new RemoteViews(c.getPackageName(),
                    selectedTag ? R.layout.live_tag_selected : R.layout.live_tag);
            chip.setTextViewText(R.id.live_tag, more ? "更多" : label);
            Intent select = new Intent(c,TodayWidget.class).setAction("select").putExtra(TodayData.EPOCH,TodayData.epoch(c))
                    .setData(new android.net.Uri.Builder().scheme("tag").appendPath(Long.toString(TodayData.epoch(c))).appendPath(tag).build()).putExtra("tag",tag);
            chip.setOnClickPendingIntent(R.id.live_tag, more ? entry(c,"more") :
                    PendingIntent.getBroadcast(c,0,select,PendingIntent.FLAG_IMMUTABLE));
            view.addView(R.id.live_tags,chip);
            if (more) {
                String selected = WidgetTags.selected(c);
                if (tags.indexOf(selected) >= index) view.setTextViewText(R.id.live_heading,
                        TodaySurfaces.heading(c,WidgetTags.filtered(c).length()) + " · " + selected);
                break;
            }
            width -= needed;
        }
        return view;
    }
}
