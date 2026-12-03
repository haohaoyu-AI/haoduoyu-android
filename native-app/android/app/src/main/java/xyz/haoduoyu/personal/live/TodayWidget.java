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
        if (CHECK.equals(intent.getAction())) {
            String id = intent.getStringExtra("id");
            if (id != null) TodayWorker.complete(c, id, intent.getStringExtra("date"), intent.getLongExtra("version", -1));
        } else super.onReceive(c, intent);
    }

    @Override public void onUpdate(Context c, AppWidgetManager manager, int[] ids) {
        draw(c);
        TodayWorker.schedule(c);
    }
    @Override public void onDisabled(Context c) { TodayWorker.schedule(c); }

    static void draw(Context c) {
        int[] ids = ids(c);
        if (ids.length == 0) return;
        AppWidgetManager manager = AppWidgetManager.getInstance(c);
        RemoteViews view = new RemoteViews(c.getPackageName(), R.layout.live_today_widget);
        view.setTextViewText(R.id.live_heading, TodaySurfaces.heading(c, TodayData.rows(c).length()));
        view.setTextViewText(R.id.live_stamp, TodayData.stamp(c));
        view.setTextViewText(R.id.live_empty, TodaySurfaces.empty(c));
        view.setOnClickPendingIntent(R.id.live_heading, TodaySurfaces.open(c));
        view.setRemoteAdapter(R.id.live_list, new Intent(c, TodayList.class));
        view.setEmptyView(R.id.live_list, R.id.live_empty);
        int flags = PendingIntent.FLAG_UPDATE_CURRENT;
        if (Build.VERSION.SDK_INT >= 31) flags |= PendingIntent.FLAG_MUTABLE;
        view.setPendingIntentTemplate(R.id.live_list, PendingIntent.getBroadcast(c, 0,
                new Intent(c, TodayWidget.class).setAction(CHECK), flags));
        manager.updateAppWidget(ids, view);
        manager.notifyAppWidgetViewDataChanged(ids, R.id.live_list);
    }
}
