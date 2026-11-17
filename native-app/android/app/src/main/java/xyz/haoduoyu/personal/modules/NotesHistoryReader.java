package xyz.haoduoyu.personal.modules;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import xyz.haoduoyu.personal.offline.JsonUtil;
import xyz.haoduoyu.personal.offline.NoteLabelsProtocol;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.HashSet;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Complete, read-only month views. These rows have no CAS version and never enter the core store. */
public final class NotesHistoryReader {
    public static final int MAX_ROWS=2000,MAX_BYTES=1048576;
    private static final Pattern UUID=Pattern.compile("[a-fA-F0-9]{8}-(?:[a-fA-F0-9]{4}-){3}[a-fA-F0-9]{12}");
    private static final Pattern STAMP=Pattern.compile("^(\\d{4}-\\d{2}-\\d{2})T(\\d{2}):(\\d{2}):(\\d{2})(?:\\.\\d{1,9})?(Z|[+-]\\d{2}:\\d{2})$");
    private NotesHistoryReader() {}
    public static String month(String value) {
        if(value==null||!value.matches("(?!0000)[0-9]{4}-(0[1-9]|1[0-2])"))throw new IllegalArgumentException("月份需为有效的 YYYY-MM");
        try{YearMonth.parse(value);return value;}catch(RuntimeException bad){throw new IllegalArgumentException("月份无效",bad);}
    }
    /** Exactly one GET with v3 selectors; malformed/oversized/partial results throw, never complete. */
    public static ModuleData read(ModuleApi api,String selectedMonth)throws Exception {
        String selected=month(selectedMonth);
        JSONObject raw=api.object("/api/v1/note-entries/month?month="+selected,NoteLabelsProtocol.headers());
        return ModuleData.complete(validate(raw,selected));
    }
    /** Detached validated month payload, preserving original bodies, legacy rows and timestamps. */
    public static JSONObject validate(JSONObject raw,String selectedMonth)throws IOException,JSONException {
        String selected=month(selectedMonth);
        if(raw==null||!"haoduoyu-note-month-v1".equals(raw.opt("format"))||!selected.equals(raw.opt("month"))
                ||!Boolean.TRUE.equals(raw.opt("complete"))||!(raw.opt("labels_version") instanceof Number)
                ||((Number)raw.opt("labels_version")).doubleValue()!=3||raw.optJSONArray("days")==null)throw invalid("未取得完整 v3 月份副本");
        if(JsonUtil.canonical(new JSONObject().put("data",raw)).getBytes(StandardCharsets.UTF_8).length>MAX_BYTES)throw invalid("月份副本超过 1 MiB，原完整缓存保留");
        Set<String> dates=new HashSet<>(),ids=new HashSet<>();int count=0;long textBytes=0;
        JSONArray days=raw.getJSONArray("days");
        for(int d=0;d<days.length();d++) {
            JSONObject day=days.optJSONObject(d);if(day==null)throw invalid("月份日期分组无效");
            String date=day.opt("date") instanceof String?(String)day.opt("date"):"";validDate(date);
            if(!date.startsWith(selected+"-")||!dates.add(date)||day.optJSONArray("items")==null)throw invalid("月份日期重复或越界");
            JSONArray items=day.getJSONArray("items");
            if(items.length()==0)throw invalid("月份包含不完整日期分组");
            for(int i=0;i<items.length();i++) {
                if(++count>MAX_ROWS)throw invalid("月份记录超过 2000 条，原完整缓存保留");
                JSONObject row=items.optJSONObject(i);if(row==null)throw invalid("月份记录无效");
                String category=string(row,"category");if(!"life".equals(category)&&!"work".equals(category))throw invalid("月份记录分类无效");
                String source=string(row,"source"),id=string(row,"entity_id");
                if(!ids.add(id))throw invalid("月份记录标识重复，未用去重掩盖不完整副本");
                if("note_entry".equals(source)){
                    if(!id.startsWith("note-entry:")||!UUID.matcher(id.substring("note-entry:".length())).matches())throw invalid("独立记录标识无效");
                    timestamp(row,"created_at",false);
                }else if("legacy_daily_note".equals(source)){
                    if(!("legacy-"+category+":"+date).equals(id)||!row.has("created_at")||row.opt("created_at")!=JSONObject.NULL)throw invalid("旧版日记来源或创建时间不完整");
                }else throw invalid("月份记录来源无效");
                timestamp(row,"updated_at",false);
                String text=string(row,"text");if(!wellFormed(text)||"legacy_daily_note".equals(source)&&text.isEmpty())throw invalid("月份原文无法完整核对");
                textBytes+=text.getBytes(StandardCharsets.UTF_8).length;if(textBytes>MAX_BYTES)throw invalid("月份原文超过 1 MiB");
                JSONArray labels=row.optJSONArray("labels");if(labels==null)throw invalid("月份记录缺少完整标签数组");
                JSONArray normalized;try{normalized=NoteLabelsProtocol.normalizeLabels(labels);}catch(IllegalArgumentException bad){throw invalid("月份记录标签无效");}
                if(normalized.length()!=labels.length())throw invalid("月份记录标签重复");
                for(int n=0;n<labels.length();n++){
                    Object name=labels.opt(n);if(!(name instanceof String))throw invalid("月份记录标签名称无效");
                    if(!name.equals(NoteLabelsProtocol.normalizeLabels(new JSONArray().put(name)).opt(0)))throw invalid("月份记录标签名称未规范化");
                }
                if("legacy_daily_note".equals(source)&&(labels.length()!=1||!("life".equals(category)?"生活":"工作").equals(labels.opt(0))))throw invalid("旧版日记标签不完整");
            }
        }
        return JsonUtil.copy(raw);
    }
    /** Navigation identity only. It conveys neither an edit version nor authority to overwrite. */
    public static String sourceId(JSONObject row,String date)throws IOException {
        String source=string(row,"source"),id=string(row,"entity_id"),category=string(row,"category");
        if("note_entry".equals(source)&&id.startsWith("note-entry:")&&UUID.matcher(id.substring(11)).matches())return id.substring(11);
        if("legacy_daily_note".equals(source)&&("legacy-"+category+":"+date).equals(id))return date;
        throw invalid("无法导航至原始记录");
    }
    private static String string(JSONObject row,String key)throws IOException{Object value=row.opt(key);if(!(value instanceof String))throw invalid("月份记录缺少字段："+key);return(String)value;}
    private static void validDate(String value)throws IOException{try{if(!value.matches("(?!0000)[0-9]{4}-[0-9]{2}-[0-9]{2}")||!LocalDate.parse(value).toString().equals(value))throw invalid("月份日期无效");}catch(java.time.DateTimeException bad){throw invalid("月份日期无效");}}
    private static void timestamp(JSONObject row,String key,boolean nullable)throws IOException{if(!row.has(key))throw invalid("月份记录缺少时间："+key);if(nullable&&row.opt(key)==JSONObject.NULL)return;Matcher m=STAMP.matcher(string(row,key));if(!m.matches())throw invalid("月份时间无效");validDate(m.group(1));if(Integer.parseInt(m.group(2))>23||Integer.parseInt(m.group(3))>59||Integer.parseInt(m.group(4))>59)throw invalid("月份时间无效");String zone=m.group(5);if(!"Z".equals(zone)&&(Integer.parseInt(zone.substring(1,3))>23||Integer.parseInt(zone.substring(4))>59))throw invalid("月份时区偏移无效");}
    private static boolean wellFormed(String value){for(int i=0;i<value.length();i++){char c=value.charAt(i);if(Character.isHighSurrogate(c)){if(i+1>=value.length()||!Character.isLowSurrogate(value.charAt(++i)))return false;}else if(Character.isLowSurrogate(c))return false;}return true;}
    private static IOException invalid(String message){return new IOException(message);}
}
