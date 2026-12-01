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

public final class TodayWidget extends AppWidgetProvider {
    static final String QUICK_NOTE="xyz.haoduoyu.personal.QUICK_NOTE", QUICK_TODO="xyz.haoduoyu.personal.QUICK_TODO";
    private static final String COMPLETE="xyz.haoduoyu.personal.CHECK_TODAY";
    private static final ExecutorService tasks=Executors.newSingleThreadExecutor();
    private static final int IMMUTABLE=PendingIntent.FLAG_IMMUTABLE|PendingIntent.FLAG_UPDATE_CURRENT;

    static Intent capture(Context c,String action){
        return new Intent(c,NativeWorkbenchActivity.class).setAction(action)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK|Intent.FLAG_ACTIVITY_CLEAR_TOP|Intent.FLAG_ACTIVITY_SINGLE_TOP);
    }
    static RemoteViews views(Context c,JSONObject state,String date){
        RemoteViews widget=new RemoteViews(c.getPackageName(),R.layout.today_widget);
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
        widget.setTextViewText(R.id.widget_title,rows.isEmpty()?"今日待办 · 暂无待处理":"今日待办　"+rows.size());
        for(JSONObject row:rows.subList(0,Math.min(3,rows.size()))){
            String key=row.optString("entity_id");
            Intent check=new Intent(c,TodayWidget.class).setAction(COMPLETE)
                    .setData(new Uri.Builder().scheme("haoduoyu-widget").authority("complete").appendPath(date).appendPath(key)
                    .appendPath("scope-"+state.optString("scope_id")).appendPath(row.optString("updated_at")).build());
            RemoteViews task=new RemoteViews(c.getPackageName(),R.layout.widget_task);
            task.setTextViewText(R.id.widget_task,"○　"+row.optString("text"));
            task.setContentDescription(R.id.widget_task,"标记完成："+row.optString("text"));
            task.setOnClickPendingIntent(R.id.widget_task,PendingIntent.getBroadcast(c,0,check,IMMUTABLE));
            widget.addView(R.id.widget_tasks,task);
        }
        return widget;
    }
    public static void refresh(Context c) {
        AppWidgetManager manager=AppWidgetManager.getInstance(c);
        if(manager==null)return;
        int[] ids=manager.getAppWidgetIds(new ComponentName(c,TodayWidget.class));
        if(ids.length==0)return;
        try{manager.updateAppWidget(ids,views(c,OfflineRuntime.get(c).repository.snapshot(),
                RemindersReader.today(System.currentTimeMillis())));}catch(Exception ignored){/* Next host update can retry. */}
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
                && !Intent.ACTION_DATE_CHANGED.equals(intent.getAction()) && !Intent.ACTION_TIMEZONE_CHANGED.equals(intent.getAction())){
            super.onReceive(c,intent);return;
        }
        PendingResult pending=goAsync();
        tasks.execute(()->{
            try{
                if(COMPLETE.equals(intent.getAction()) && intent.getData()!=null){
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
