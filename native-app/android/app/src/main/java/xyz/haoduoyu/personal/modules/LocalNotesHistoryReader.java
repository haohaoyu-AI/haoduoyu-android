package xyz.haoduoyu.personal.modules;

import org.json.JSONArray;
import org.json.JSONObject;
import xyz.haoduoyu.personal.offline.JsonUtil;
import xyz.haoduoyu.personal.offline.LocalRepository;
import xyz.haoduoyu.personal.offline.LabelRepository;
import java.io.IOException;
import java.util.Map;
import java.util.TreeMap;

/** A detached, read-only projection of this device's active notes, including unsynced edits. */
public final class LocalNotesHistoryReader {
    public static final String FORMAT="haoduoyu-local-note-month-v1";
    private LocalNotesHistoryReader() {}

    public static ModuleData read(LocalRepository repository,String month)throws Exception {
        if(repository==null)throw new IllegalArgumentException("Local repository required");
        return ModuleData.complete(project(repository.snapshot(),month,new LabelRepository(repository)));
    }
    public static JSONObject project(JSONObject snapshot,String month)throws Exception {return project(snapshot,month,null);}
    private static JSONObject project(JSONObject snapshot,String month,LabelRepository cachedLabels)throws Exception {
        String selected=NotesHistoryReader.month(month);
        if(snapshot==null||snapshot.optJSONObject("entities")==null)throw new IOException("本机记录快照不可读，未修改原资料");
        Map<String,JSONArray> dates=new TreeMap<>();
        JSONObject entities=snapshot.getJSONObject("entities");
        for(String key:JsonUtil.keys(entities)){
            JSONObject entry=entities.optJSONObject(key),row=entry==null?null:entry.optJSONObject("local");
            if(row==null||entry.has("transition_archive_source"))continue;
            String source=row.optString("source");
            if(!"note_entry".equals(source)&&!"legacy_daily_note".equals(source))continue;
            Object rawDate=row.opt("date");
            if(!(rawDate instanceof String))throw new IOException("本机笔记日期不可识别，未把遗漏记录当作完整月份");
            String date=(String)rawDate;
            try{if(!date.matches("(?!0000)[0-9]{4}-[0-9]{2}-[0-9]{2}")||!java.time.LocalDate.parse(date).toString().equals(date))throw new IllegalArgumentException();}
            catch(RuntimeException invalid){throw new IOException("本机笔记日期不可识别，未把遗漏记录当作完整月份",invalid);}
            if(!date.startsWith(selected+"-"))continue;
            if(!row.isNull("deleted_at")&&!row.optString("deleted_at").isEmpty()||row.optBoolean("remote_missing"))continue;
            String category=row.optString("category");
            JSONObject item=new JSONObject().put("entity_id",row.getString("entity_id")).put("source",source)
                    .put("category",category).put("text",row.getString("text"))
                    .put("created_at","legacy_daily_note".equals(source)?JSONObject.NULL:row.get("created_at"))
                    .put("updated_at",row.get("updated_at")).put("local_unsynced",entry.optBoolean("dirty"));
            boolean known;boolean stale=false;
            JSONArray values;
            if("legacy_daily_note".equals(source)){values=new JSONArray().put("work".equals(category)?"工作":"生活");known=true;}
            else {
                known=row.optJSONArray("labels")!=null&&!entry.optBoolean("labels_unknown");
                // A pending explicit label edit is visible even when an older remote version was unknown.
                if(entry.optBoolean("dirty")&&entry.optBoolean("labels_pending_explicit")&&row.optJSONArray("labels")!=null)known=true;
                values=known?JsonUtil.copy(row.getJSONArray("labels")):new JSONArray();
                if(cachedLabels!=null){JSONObject info=cachedLabels.labelsForNote(snapshot,key);known=info.optBoolean("known");values=known?JsonUtil.copy(info.getJSONArray("labels")):new JSONArray();stale=info.optBoolean("stale");}
            }
            item.put("labels",values).put("labels_known",known).put("labels_stale",stale);
            JSONArray items=dates.get(date);if(items==null){items=new JSONArray();dates.put(date,items);}items.put(item);
        }
        JSONArray days=new JSONArray();for(Map.Entry<String,JSONArray> day:dates.entrySet())days.put(new JSONObject().put("date",day.getKey()).put("items",day.getValue()));
        return validate(new JSONObject().put("format",FORMAT).put("month",selected).put("complete",true)
                .put("labels_version",3).put("local_only",true).put("days",days),selected);
    }
    public static JSONObject validate(JSONObject payload,String month)throws Exception {
        if(payload==null||!FORMAT.equals(payload.optString("format"))||!Boolean.TRUE.equals(payload.opt("local_only")))
            throw new IOException("未取得本机月份记录；不会代用在线缓存");
        JSONObject checked=JsonUtil.copy(payload);
        // Reuse structural/size/Unicode checks without presenting local rows as a remote response.
        checked.put("format","haoduoyu-note-month-v1");
        checked=NotesHistoryReader.validate(checked,month);
        for(int d=0;d<checked.getJSONArray("days").length();d++){
            JSONArray rows=checked.getJSONArray("days").getJSONObject(d).getJSONArray("items");
            for(int i=0;i<rows.length();i++){
                JSONObject row=rows.getJSONObject(i);
                if(!(row.opt("labels_known") instanceof Boolean)||!(row.opt("labels_stale") instanceof Boolean)||!(row.opt("local_unsynced") instanceof Boolean)
                        ||!row.getBoolean("labels_known")&&row.getJSONArray("labels").length()!=0)
                    throw new IOException("本机标签可知状态无效；没有把未知标签当作已知空集");
            }
        }
        return checked.put("format",FORMAT);
    }
}
