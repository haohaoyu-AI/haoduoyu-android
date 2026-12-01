package xyz.haoduoyu.personal;

import org.json.*;
import org.junit.Test;
import java.util.*;
import xyz.haoduoyu.personal.offline.*;
import static org.junit.Assert.*;

public class WebsiteAssistTest {
    @Test public void commandCandidatesIncludeOnlyDisplayedDayAndOpenFutureRows()throws Exception{
        JSONObject state=new JSONObject(),data=new JSONObject();state.put("entities",data);
        for(String key:new String[]{"live","future","done","past","deleted"}){
            JSONObject row=new JSONObject().put("source","future".equals(key)?"unscheduled_todo":"todo").put("date","past".equals(key)?"2026-11-30":"2026-12-01")
                    .put("source_id",key).put("entity_id",key).put("text","合成 "+key).put("completed","done".equals(key));
            if("deleted".equals(key))row.put("deleted_at","2026-11-30");
            data.put(key,new JSONObject().put("local",row));
        }
        List<JSONObject> candidates=WebsiteAssist.candidates(state,"2026-12-01");assertEquals(2,candidates.size());
        List<String> calls=new ArrayList<>();ApiClient api=new ApiClient((method,path,body)->{
            calls.add(path);assertEquals("POST",method);JSONObject result=new JSONObject().put("needs_model",true);
            if(path.endsWith("command")){assertEquals(2,body.getJSONArray("items").length());result.put("action","none");}
            else{assertEquals("today",body.getString("context"));result.put("when","day").put("date","2026-12-02").put("text","合成任务");}
            return new ApiClient.Response(200,new JSONObject().put("data",result));
        });
        assertEquals("2026-12-02",WebsiteAssist.readTodo(api,"明天处理",false,candidates).getString("date"));
        assertEquals(Arrays.asList("/api/v1/todo-command","/api/v1/todo-parse"),calls);
    }
    @Test public void bodySummaryPreservesZeroAndOnlyComparesSufficientWeeks()throws Exception{
        JSONObject week=new JSONObject().put("week_start","2026-11-23").put("week_end","2026-11-29").put("stats",new JSONObject().put("bowel",0))
                .put("previous",new JSONObject().put("bowel",2)).put("previous_weeks",1);
        assertTrue(HistoryAssist.formatBody(week).contains("排便　0"));assertFalse(HistoryAssist.formatBody(week).contains("周均"));
        week.put("previous_weeks",2);assertTrue(HistoryAssist.formatBody(week).contains("以往周均 2"));
    }
    @Test public void widgetCompletionChecksDayLockScopeAndDisplayedRevision()throws Exception{
        LocalRepository.Store store=new LocalRepository.Store(){JSONObject value;public JSONObject read(){return value;}public void write(JSONObject next){value=next;}};
        LocalRepository repo=new LocalRepository(store);String day="2026-12-01";
        String key=repo.create("todo",null,day,new JSONObject().put("text","合成桌面待办"));
        JSONObject row=repo.snapshot().getJSONObject("entities").getJSONObject(key).getJSONObject("local");
        List<String> parts=new ArrayList<>(Arrays.asList(day,key,"scope-",row.getString("updated_at")));
        assertFalse(TodayWidget.check(repo,parts,day,true));assertFalse(TodayWidget.check(repo,parts,"2026-12-02",false));
        parts.set(2,"scope-other");assertFalse(TodayWidget.check(repo,parts,day,false));parts.set(2,"scope-");
        parts.set(3,"过期版本");assertFalse(TodayWidget.check(repo,parts,day,false));parts.set(3,row.getString("updated_at"));
        assertTrue(TodayWidget.check(repo,parts,day,false));assertFalse(TodayWidget.check(repo,parts,day,false));
    }
    @Test public void historicalLabelSuggestionsRejectConcurrentTextAndVersionChanges()throws Exception{
        JSONObject item=new JSONObject().put("id","example").put("category","life").put("date","2026-11-30").put("version",3).put("text","合成");
        JSONObject local=new JSONObject(item.toString());local.put("source_id",local.remove("id"));
        assertTrue(HistoryAssist.sameRevision(local,item));local.put("version",4);assertFalse(HistoryAssist.sameRevision(local,item));assertTrue(HistoryAssist.sameContent(local,item));
        local.put("version",3).put("text","后来修改");assertFalse(HistoryAssist.sameRevision(local,item));
    }
}
