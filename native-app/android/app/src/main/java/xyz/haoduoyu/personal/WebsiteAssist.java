package xyz.haoduoyu.personal;

import android.app.Activity;
import android.app.AlertDialog;
import android.widget.Toast;
import org.json.*;
import java.util.*;
import java.util.function.Consumer;
import xyz.haoduoyu.personal.offline.*;

/** Network proposals are bound to the captured workspace. Applying one is a separate local transaction. */
final class WebsiteAssist {
    interface Query { JSONObject execute(ApiClient api) throws Exception; }
    static void query(Activity activity,OfflineRuntime runtime,JSONObject state, Query request,Consumer<JSONObject> success,Consumer<String> failure) {
        String scope=state.optString("scope_id");String account=state.optString("account_id");
        if(scope.isEmpty()){failure.accept("请先从网页版读取一次，确认当前工作台。");return;}
        JSONObject[] result=new JSONObject[1];
        runtime.runOwnedNetworkTask(api->{
            JSONObject me=api.me();
            if(!(ApiClient.isPublicBusiness(me)?LocalRepository.publicAccountId(ApiClient.ORIGIN,scope).equals(account):account.equals(me.optString("id"))&&!account.isEmpty())||!scope.equals(WorkbenchScope.readId(api)))throw new IllegalStateException("网站工作台与手机当前范围不一致");
            result[0]=request.execute(api);
        },()->{
            if(activity.isFinishing()||activity.isDestroyed())return;
            JSONObject now=runtime.repository.snapshot();
            if(scope.equals(now.optString("scope_id"))&&account.equals(now.optString("account_id")))success.accept(result[0]);
            else failure.accept("工作台已切换，请重新读取");
        },problem->{if(!activity.isFinishing()&&!activity.isDestroyed())failure.accept(problem.getMessage());});
    }
    static JSONObject post(ApiClient api,String path,JSONObject body)throws Exception{
        return api.object("POST",ApiClient.PREFIX+path,body);
    }
    static List<JSONObject> candidates(JSONObject state,String day){
        List<JSONObject> rows=new ArrayList<>();JSONObject entries=state.optJSONObject("entities");
        if(entries==null)return rows;
        for(Iterator<String> it=entries.keys();it.hasNext();){
            JSONObject entry=entries.optJSONObject(it.next());JSONObject row=entry==null?null:entry.optJSONObject("local");
            if(row==null||entry.has("pending_transition")||entry.has("transition_archive_source")||!row.isNull("deleted_at")||row.optBoolean("remote_missing")||row.optBoolean("completed",row.optInt("completed")==1))continue;
            if("todo".equals(row.optString("source"))&&day.equals(row.optString("date"))||"unscheduled_todo".equals(row.optString("source")))rows.add(row);
        }
        rows.sort(Comparator.comparing((JSONObject r)->r.optString("source")).thenComparing(r->r.optString("entity_id")));
        return rows.subList(0,Math.min(150,rows.size()));
    }
    static JSONObject readTodo(ApiClient api,String text,boolean future,List<JSONObject> rows)throws Exception{
        JSONArray items=new JSONArray();
        for(JSONObject r:rows){
            boolean dated="todo".equals(r.optString("source"));
            JSONObject item=new JSONObject().put("id",r.getString("source_id")).put("text",r.getString("text")).put("where",dated?"today":"future");
            if(dated)item.put("date",r.getString("date"));items.put(item);
        }
        if(items.length()>0){JSONObject result=post(api,"/todo-command",new JSONObject().put("text",text).put("items",items));
            if(result.optBoolean("needs_model")&&!"none".equals(result.optString("action","none")))return result;}
        JSONObject result=post(api,"/todo-parse",new JSONObject().put("text",text).put("context",future?"future":"today"));
        if(!result.optBoolean("needs_model"))return new JSONObject().put("text",text).put("when","none");return result;
    }
    static String destination(JSONObject p,String day,boolean future){
        if("daily".equals(p.optString("kind")))return "常用事项及 "+day;
        if(!p.isNull("date"))return p.optString("date");
        if(!p.isNull("due_date"))return "未来待办 · 截止 "+p.optString("due_date");
        if(!p.isNull("period"))return "未来待办 · "+p.optString("period")+(p.optString("recurrence").isEmpty()?"":" · 重复");
        return future?"未来待办":day;
    }
    static void message(Activity a,String s){Toast.makeText(a,s==null?"读取失败，请重试":s,Toast.LENGTH_LONG).show();}
}
