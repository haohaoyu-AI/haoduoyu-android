package xyz.haoduoyu.personal;

import android.app.KeyguardManager;
import android.app.PendingIntent;
import android.appwidget.AppWidgetManager;
import android.appwidget.AppWidgetProvider;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.widget.RemoteViews;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Iterator;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.json.JSONObject;
import xyz.haoduoyu.personal.modules.RemindersReader;
import xyz.haoduoyu.personal.offline.OfflineRuntime;
import xyz.haoduoyu.personal.offline.LocalRepository;

public class TodayWidget extends AppWidgetProvider {
    static final String QUICK_NOTE="xyz.haoduoyu.personal.QUICK_NOTE", QUICK_TODO="xyz.haoduoyu.personal.QUICK_TODO";
    private static final String COMPLETE="xyz.haoduoyu.personal.CHECK_TODAY";
    private static final ExecutorService tasks=Executors.newSingleThreadExecutor();
    private static final int IMMUTABLE=PendingIntent.FLAG_IMMUTABLE|PendingIntent.FLAG_UPDATE_CURRENT;

    static Intent capture(Context c,String action){
        return new Intent(c,NativeWorkbenchActivity.class).setAction(action)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK|Intent.FLAG_ACTIVITY_CLEAR_TOP|Intent.FLAG_ACTIVITY_SINGLE_TOP);
    }
    static RemoteViews views(Context c,JSONObject state,String date,boolean wide,boolean shortHeight){
        RemoteViews widget=new RemoteViews(c.getPackageName(),shortHeight ? R.layout.today_widget_short : wide ? R.layout.today_widget_wide : R.layout.today_widget);
        widget.removeAllViews(R.id.widget_tasks);
        widget.setOnClickPendingIntent(R.id.widget_note,PendingIntent.getActivity(c,1,capture(c,QUICK_NOTE),IMMUTABLE));
        widget.setOnClickPendingIntent(R.id.widget_title,PendingIntent.getActivity(c,2,
                new Intent(c,NativeWorkbenchActivity.class),IMMUTABLE));
        JSONObject entities=state.optJSONObject("entities");
        List<JSONObject> rows=new ArrayList<>();
        if(entities!=null)for(Iterator<String> ids=entities.keys();ids.hasNext();){
            JSONObject entry=entities.optJSONObject(ids.next());
            JSONObject row=entry==null?null:entry.optJSONObject("local");
            if(row!=null && !entry.has("transition_archive_source") && date.equals(row.optString("date"))
                    && "todo".equals(row.optString("source")) && row.isNull("deleted_at") && !row.optBoolean("remote_missing")
                    && !row.optBoolean("completed",row.optInt("completed")==1))rows.add(row);
        }
        rows.sort(Comparator.comparing((JSONObject r)->r.optString("created_at")).thenComparing(r->r.optString("entity_id")));
        JSONObject ui=state.optJSONObject("ui");
        if(ui!=null)try{
            org.json.JSONArray order=new org.json.JSONArray(ui.optString("todo-order:"+state.optString("scope_id")+":"+date,"[]"));
            java.util.Map<String,Integer> positions=new java.util.HashMap<>();
            for(int i=0;i<order.length();i++)positions.put(order.getString(i),i);
            rows.sort(Comparator.comparingInt(r->positions.getOrDefault(r.optString("entity_id"),Integer.MAX_VALUE)));
        }catch(org.json.JSONException ignored){/* Use the creation order for an older preference. */}
        java.time.LocalDate day = java.time.LocalDate.parse(date);
        String remaining = rows.isEmpty() ? "已清空" : "余 " + rows.size() + " 项";
        String dayLabel = day.getMonthValue() + "月" + day.getDayOfMonth() + "日";
        if (shortHeight) {
            widget.setTextViewText(R.id.widget_title, dayLabel + " · " + remaining);
        } else {
            widget.setTextViewText(R.id.widget_date, dayLabel + "  周" + "一二三四五六日".charAt(day.getDayOfWeek().getValue() - 1));
            widget.setTextViewText(R.id.widget_title, "今日待办 · " + remaining);
        }
        widget.setViewVisibility(R.id.widget_empty, rows.isEmpty() ? android.view.View.VISIBLE : android.view.View.GONE);
        for (JSONObject row : rows.subList(0, Math.min(wide && !shortHeight ? 2 : 1, rows.size()))) {
            String key=row.optString("entity_id");
            Intent check=new Intent(c,TodayWidget.class).setAction(COMPLETE)
                    .setData(new Uri.Builder().scheme("haoduoyu-widget").authority("complete").appendPath(date).appendPath(key)
                    .appendPath("scope-"+state.optString("scope_id")).appendPath(row.optString("updated_at")).build());
            RemoteViews task=new RemoteViews(c.getPackageName(),shortHeight ? R.layout.widget_task_short : R.layout.widget_task);
            task.setTextViewText(R.id.widget_task,row.optString("text"));
            task.setContentDescription(R.id.widget_check,"标记完成："+row.optString("text"));
            task.setOnClickPendingIntent(R.id.widget_check,PendingIntent.getBroadcast(c,0,check,IMMUTABLE));
            widget.addView(R.id.widget_tasks,task);
        }
        return widget;
    }
    public static void cancelOldEntries(Context c) {
        int flags = PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_NO_CREATE;
        PendingIntent note = PendingIntent.getActivity(c,1,capture(c,QUICK_NOTE),flags);
        PendingIntent title = PendingIntent.getActivity(c,2,new Intent(c,NativeWorkbenchActivity.class),flags);
        if (note != null) note.cancel();
        if (title != null) title.cancel();
    }

    public static void refresh(Context c) {
        if (xyz.haoduoyu.personal.live.TodayWidget.requiresLogin(c)) {
            xyz.haoduoyu.personal.live.TodayWidget.drawLegacy(c, () -> {});
            return;
        }
        AppWidgetManager manager=AppWidgetManager.getInstance(c);
        if(manager==null)return;
        int[] compact = manager.getAppWidgetIds(new ComponentName(c, TodayWidget.class));
        int[] wide = manager.getAppWidgetIds(new ComponentName(c, WideTodayWidget.class));
        if (compact.length == 0 && wide.length == 0) return;
        try {
            JSONObject state = OfflineRuntime.get(c).repository.snapshot();
            String day = RemindersReader.today(System.currentTimeMillis());
            xyz.haoduoyu.personal.live.TodayWidget.drawLegacy(c, () -> {
                updateHosts(c, manager, compact, state, day, false);
                updateHosts(c, manager, wide, state, day, true);
            });
        } catch (Exception unavailable) { /* Next host update can retry. */ }
    }
    private static void updateHosts(Context c, AppWidgetManager manager, int[] ids, JSONObject state, String day, boolean wide) {
        if (ids.length == 0) return;
        RemoteViews normal = views(c, state, day, wide, false);
        RemoteViews small = views(c, state, day, wide, true);
        for (int id : ids) {
            android.os.Bundle options = manager.getAppWidgetOptions(id);
            int min = options.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT);
            int max = options.getInt(AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT);
            boolean compactLandscape = min > 0 && min < 152;
            boolean compactPortrait = max > 0 ? max < 152 : compactLandscape;
            RemoteViews portrait = compactPortrait ? small : normal;
            manager.updateAppWidget(id, compactLandscape == compactPortrait ? portrait :
                    new RemoteViews(compactLandscape ? small : normal, portrait));
        }
    }

    static boolean check(LocalRepository repository,List<String> parts,String today,boolean locked)throws Exception{
        if(locked||parts.size()!=4||!today.equals(parts.get(0)))return false;
        synchronized(repository){
            JSONObject state=repository.snapshot(),entry=state.getJSONObject("entities").optJSONObject(parts.get(1));
            JSONObject row=entry==null?null:entry.optJSONObject("local");
            if(row==null||!parts.get(2).equals("scope-"+state.optString("scope_id"))||!today.equals(row.optString("date"))
                    ||!parts.get(3).equals(row.optString("updated_at"))||!row.isNull("deleted_at")||row.optBoolean("remote_missing")
                    ||row.optBoolean("completed",row.optInt("completed")==1))return false;
            repository.applyTodoBatch(java.util.Collections.singletonList(row),"complete");
            return true;
        }
    }
    @Override public void onReceive(Context c,Intent intent){
        if(!COMPLETE.equals(intent.getAction()) && !AppWidgetManager.ACTION_APPWIDGET_UPDATE.equals(intent.getAction())
                && !AppWidgetManager.ACTION_APPWIDGET_OPTIONS_CHANGED.equals(intent.getAction())
                && !Intent.ACTION_DATE_CHANGED.equals(intent.getAction()) && !Intent.ACTION_TIMEZONE_CHANGED.equals(intent.getAction())){
            super.onReceive(c,intent);return;
        }
        if (xyz.haoduoyu.personal.live.TodayWidget.requiresLogin(c)) {
            refresh(c);
            if (!COMPLETE.equals(intent.getAction())) xyz.haoduoyu.personal.live.TodayWorker.schedule(c);
            return;
        }
        PendingResult pending=goAsync();
        tasks.execute(()->{
            try{
                if(COMPLETE.equals(intent.getAction()) && intent.getData()!=null && !xyz.haoduoyu.personal.live.TodayWidget.requiresLogin(c)){
                    List<String> parts=intent.getData().getPathSegments();
                    KeyguardManager lock=c.getSystemService(KeyguardManager.class);
                    OfflineRuntime runtime=OfflineRuntime.get(c);
                    if(check(runtime.repository,parts,RemindersReader.today(System.currentTimeMillis()),lock==null||lock.isDeviceLocked())){
                        runtime.changed();runtime.requestSync();
                    }
                }
                refresh(c);
            }catch(Exception ignored){refresh(c);}finally{if(pending!=null)pending.finish();}
        });
    }
}
