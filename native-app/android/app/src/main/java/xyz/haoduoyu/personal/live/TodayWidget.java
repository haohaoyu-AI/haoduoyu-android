package xyz.haoduoyu.personal.live;

import android.app.PendingIntent;
import android.appwidget.*;
import android.content.*;
import android.os.Build;
import android.widget.RemoteViews;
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
        if (Focus.ACTION.equals(intent.getAction())) {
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
        int[] ids = ids(c);
        if (ids.length == 0) return;
        RemoteViews view = new RemoteViews(c.getPackageName(),R.layout.live_today_widget);
        view.setTextViewText(R.id.live_focus,"今日专注 " + Focus.today(c));
        AppWidgetManager.getInstance(c).partiallyUpdateAppWidget(ids,view);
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
            RemoteViews view = new RemoteViews(c.getPackageName(), R.layout.live_today_widget);
            view.setTextViewText(R.id.live_heading, TodaySurfaces.heading(c, WidgetTags.filtered(c).length()));
            view.setTextViewText(R.id.live_stamp, TodayData.stamp(c));
            view.setTextViewText(R.id.live_empty, "全部".equals(WidgetTags.selected(c)) ? TodaySurfaces.empty(c) : "当前标签没有待办");
            view.setOnClickPendingIntent(R.id.live_heading, TodaySurfaces.open(c));
            view.setRemoteAdapter(R.id.live_list, new Intent(c, TodayList.class));
            view.setEmptyView(R.id.live_list, R.id.live_empty);
            int flags = PendingIntent.FLAG_UPDATE_CURRENT;
            if (Build.VERSION.SDK_INT >= 31) flags |= PendingIntent.FLAG_MUTABLE;
            view.setPendingIntentTemplate(R.id.live_list, PendingIntent.getBroadcast(c, 0,
                    new Intent(c, TodayWidget.class).setAction(CHECK)
                            .setData(android.net.Uri.parse("today://list/"+TodayData.epoch(c))), flags));
            view.setTextViewText(R.id.live_focus, "今日专注 " + Focus.today(c));
            view.setOnClickPendingIntent(R.id.live_focus, entry(c,"focus"));
            view.setOnClickPendingIntent(R.id.live_add, entry(c,"add"));
            view.removeAllViews(R.id.live_tags);
            java.util.List<String> tags = WidgetTags.names(c);
            int width = manager.getAppWidgetOptions(widget).getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH,110) - 20;
            android.graphics.Paint paint = new android.graphics.Paint();
            paint.setTextSize(13 * c.getResources().getDisplayMetrics().scaledDensity);
            float density = c.getResources().getDisplayMetrics().density;
            for (int index=0; index<tags.size(); index++) {
                String tag = tags.get(index);
                String label = tag.equals(WidgetTags.selected(c)) ? "✓" + tag : tag;
                int needed = (int)Math.ceil(paint.measureText(label)/density) + 10;
                boolean more = width < needed + (index+1 < tags.size() ? 42 : 0);
                RemoteViews chip = new RemoteViews(c.getPackageName(),R.layout.live_tag);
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
            manager.updateAppWidget(widget, view);
        }
        manager.notifyAppWidgetViewDataChanged(ids, R.id.live_list);
    }
}
