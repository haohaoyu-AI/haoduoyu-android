package xyz.haoduoyu.personal.live;

import android.content.Intent;
import android.widget.*;
import org.json.*;
import xyz.haoduoyu.personal.R;

public final class TodayList extends RemoteViewsService {
    @Override public RemoteViewsFactory onGetViewFactory(Intent intent) {
        return new RemoteViewsFactory() {
            private JSONArray rows = new JSONArray();
            private String date;
            private long epoch;
            @Override public void onCreate() { onDataSetChanged(); }
            @Override public void onDataSetChanged() {
                synchronized (Focus.class) {
                    epoch = TodayData.epoch(TodayList.this);
                    rows = WidgetTags.filtered(TodayList.this);
                    date = TodayData.prefs(TodayList.this).getString("date", "");
                }
            }
            @Override public void onDestroy() { rows = new JSONArray(); }
            @Override public int getCount() { return TodayData.allowed(TodayList.this,epoch) ? rows.length() : 0; }
            @Override public RemoteViews getViewAt(int position) {
                JSONObject row = rows.optJSONObject(position);
                if (!TodayData.allowed(TodayList.this,epoch) || row == null) return null;
                return itemView(TodayList.this,row,date,epoch);
            }
            @Override public RemoteViews getLoadingView() { return null; }
            @Override public int getViewTypeCount() { return 1; }
            @Override public long getItemId(int position) { return position; }
            @Override public boolean hasStableIds() { return false; }
        };
    }

    static RemoteViews itemView(android.content.Context c, JSONObject row, String date, long epoch) {
        RemoteViews view = new RemoteViews(c.getPackageName(), R.layout.live_today_row);
        view.setTextViewText(R.id.live_text, row.optString("text"));
        view.setTextViewText(R.id.live_row_tag, row.optString("tag"));
        Intent item = new Intent().putExtra(TodayData.EPOCH,epoch).putExtra("date", date)
                .putExtra("id", row.optString("id")).putExtra("version", row.optLong("version"));
        view.setOnClickFillInIntent(R.id.live_text, item);
        view.setOnClickFillInIntent(R.id.live_row_tag, item);
        view.setOnClickFillInIntent(R.id.live_check, new Intent(item).putExtra("complete",true));
        return view;
    }
}
