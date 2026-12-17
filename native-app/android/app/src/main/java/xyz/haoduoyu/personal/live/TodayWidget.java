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
        return AppWidgetManager.getInstance(c).getAppWidgetIds(new ComponentName(c, TodayWidget.class));
    }

    @Override public void onReceive(Context c, Intent intent) {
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
        return PendingIntent.getActivity(c,0,new Intent(c,WidgetEntry.class).setAction(action)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_MULTIPLE_TASK),PendingIntent.FLAG_IMMUTABLE);
    }

    static void updateFocus(Context c) {
        int[] ids = ids(c);
        if (ids.length == 0) return;
        RemoteViews view = new RemoteViews(c.getPackageName(),R.layout.live_today_widget);
        view.setTextViewText(R.id.live_focus,"今日专注 " + Focus.today(c));
        AppWidgetManager.getInstance(c).partiallyUpdateAppWidget(ids,view);
    }

    static void draw(Context c) {
        int[] ids = ids(c);
        if (ids.length == 0) return;
        AppWidgetManager manager = AppWidgetManager.getInstance(c);
        for (int widget : ids) {
            RemoteViews view = new RemoteViews(c.getPackageName(), R.layout.live_today_widget);
            view.setTextViewText(R.id.live_heading, TodaySurfaces.heading(c, WidgetTags.filtered(c).length()));
            view.setTextViewText(R.id.live_stamp, TodayData.stamp(c));
            boolean out = TodayData.signedOut(c);
            view.setTextViewText(R.id.live_empty, out || "全部".equals(WidgetTags.selected(c)) ? TodaySurfaces.empty(c) : "当前标签没有待办");
            view.setOnClickPendingIntent(R.id.live_heading, TodaySurfaces.open(c));
            view.setRemoteAdapter(R.id.live_list, new Intent(c, TodayList.class));
            view.setEmptyView(R.id.live_list, R.id.live_empty);
            int flags = PendingIntent.FLAG_UPDATE_CURRENT;
            if (Build.VERSION.SDK_INT >= 31) flags |= PendingIntent.FLAG_MUTABLE;
            view.setPendingIntentTemplate(R.id.live_list, PendingIntent.getBroadcast(c, 0,
                    new Intent(c, TodayWidget.class).setAction(CHECK), flags));
            view.setTextViewText(R.id.live_focus, "今日专注 " + Focus.today(c));
            view.setOnClickPendingIntent(R.id.live_focus, entry(c,"focus"));
            view.setOnClickPendingIntent(R.id.live_add, entry(c,"add"));
            view.removeAllViews(R.id.live_tags);
            java.util.List<String> tags = out ? java.util.Collections.emptyList() : WidgetTags.names(c); // 没登录：标签也不摆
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
                Intent select = new Intent(c,TodayWidget.class).setAction("select")
                        .setData(new android.net.Uri.Builder().scheme("tag").appendPath(tag).build()).putExtra("tag",tag);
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
