package xyz.haoduoyu.personal.modules;

import org.json.JSONArray;
import org.json.JSONObject;
import java.io.IOException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/** Current live-app.js 6299–6416, 13392–13403 semantics; historical 3.0.2 page appearance remains unverified. */
public final class AiDailyPresentation {
    public static final String[] GROUPS = {"Grok bot", "Gemini", "GPT", "其他作者"};
    public static final class Report {
        public final String id, author, body, submitted, workDate;
        private Report(JSONObject row) {
            id=row.optString("id");author=row.optString("author");body=AIReportsReader.content(row.optString("content")).displayBody;
            workDate=AIReportsReader.workDate(row);Instant instant=AIReportsReader.submissionInstant(row.optString("created_at"));
            submitted=instant==null?"提交时间未知："+row.optString("created_at"):"提交于 "+DateTimeFormatter.ofPattern("uuuu/MM/dd HH:mm",Locale.ROOT).withZone(AIReportsReader.BEIJING).format(instant)+"（北京时间）";
        }
    }
    private static final java.util.regex.Pattern ONE_PAGE = java.util.regex.Pattern.compile(
            "^一页纸(?:$|[\\s\\p{Z}·|｜:：（(\\-])");
    private AiDailyPresentation(){}

    static boolean isOnePager(String author) { return ONE_PAGE.matcher(author).find(); }

    public static Report newestOnePager(ModuleData data) throws IOException {
        JSONArray items = validateReports(data).optJSONArray("items");
        JSONObject newest = null;
        for (int i = 0; i < items.length(); i++) {
            JSONObject row = items.optJSONObject(i);
            if (isOnePager(row.optString("author")) && (newest == null
                    || row.optString("created_at").compareTo(newest.optString("created_at")) > 0)) newest = row;
        }
        return newest == null ? null : new Report(newest);
    }
    public static String group(String author) {
        String name=author==null?"":author.trim().toLowerCase(Locale.ROOT);
        if("grok bot".equals(name)||"grok bot-小小鱼".equals(name))return "Grok bot";
        if("gemini".equals(name))return "Gemini";
        if("gpt".equals(name)||"chatgpt".equals(name)||"chatgpt-dot小鱼".equals(name))return "GPT";
        return "其他作者";
    }
    public static String reportDate(String selectedDate){RemindersReader.requireDay(selectedDate);return LocalDate.parse(selectedDate).minusDays(1).toString();}
    /** No coercion, partial payload, silent duplicate or incomplete pagination can become a local collection. */
    public static JSONObject validateReports(ModuleData data) throws IOException {
        if(data==null||!data.complete||!(data.payload.opt("items") instanceof JSONArray)
                ||!(data.payload.opt("loaded_pages") instanceof Number)||data.payload.optLong("loaded_pages",0)<1
                ||((Number)data.payload.opt("loaded_pages")).doubleValue()!=data.payload.optLong("loaded_pages",0)
                ||!data.payload.has("next_offset")||!data.payload.isNull("next_offset"))throw new IOException("AI 汇报尚未完整读取");
        JSONArray items=data.payload.optJSONArray("items");Set<String> ids=new HashSet<>();
        for(int i=0;i<items.length();i++){
            JSONObject row=items.optJSONObject(i);if(row==null)throw new IOException("AI 汇报记录格式不完整");
            for(String field:new String[]{"id","author","content","created_at","content_hash"})
                if(!(row.opt(field) instanceof String))throw new IOException("AI 汇报记录字段不完整");
            if(row.optString("id").isEmpty()||!ids.add(row.optString("id")))throw new IOException("AI 汇报记录标识为空或重复");
        }
        try{return new JSONObject(data.payload.toString());}catch(Exception invalid){throw new IOException("AI 汇报副本无效",invalid);}
    }
    public static Map<String,List<Report>> groups(ModuleData data,String selectedDate)throws IOException{
        JSONObject valid=validateReports(data);String workDate=reportDate(selectedDate);Map<String,List<Report>> groups=new LinkedHashMap<>();
        for(String name:GROUPS)groups.put(name,new ArrayList<>());
        for(JSONObject row:AIReportsReader.sorted(valid.optJSONArray("items")))if(!isOnePager(row.optString("author")) && workDate.equals(AIReportsReader.workDate(row)))groups.get(group(row.optString("author"))).add(new Report(row));
        return groups;
    }
    public static int unknownDates(ModuleData data)throws IOException{
        JSONArray items=validateReports(data).optJSONArray("items");int count=0;
        for(int i=0;i<items.length();i++)if(AIReportsReader.workDate(items.optJSONObject(i)).isEmpty())count++;return count;
    }
}
