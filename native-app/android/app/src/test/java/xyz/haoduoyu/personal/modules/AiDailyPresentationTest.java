package xyz.haoduoyu.personal.modules;

import org.json.JSONArray;
import org.json.JSONObject;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import org.junit.Test;
import static org.junit.Assert.*;

public final class AiDailyPresentationTest {
    static JSONObject row(String id,String author,String content,String created)throws Exception{return new JSONObject().put("id",id).put("author",author).put("content",content).put("created_at",created).put("content_hash","opaque-server-hash").put("unknown_field","保留");}
    static ModuleData collection(JSONObject...rows)throws Exception{JSONArray items=new JSONArray();for(JSONObject row:rows)items.put(row);return ModuleData.complete(new JSONObject().put("items",items).put("loaded_pages",1).put("next_offset",JSONObject.NULL));}
    @Test public void newestOnePageIsDateIndependentAndSeparateFromOrdinaryDailyReports() throws Exception {
        ModuleData reports=collection(row("new","一页纸·合成作者","新摘要","2026-11-30T01:00:00Z"),
                row("old","一页纸","旧摘要","2026-11-27T01:00:00Z"),
                row("daily","一页纸项目","日常汇报","2026-11-30T02:00:00Z"));
        assertEquals("new", AiDailyPresentation.newestOnePager(reports).id);
        assertEquals("daily", AiDailyPresentation.groups(reports,"2026-12-01").get("其他作者").get(0).id);
        assertEquals(1, AiDailyPresentation.groups(reports,"2026-12-01").get("其他作者").size());
        assertNull(AiDailyPresentation.newestOnePager(collection()));
        for (String name : new String[]{"一页纸", "一页纸（合成）", "一页纸｜合成", "一页纸-合成"})
            assertTrue(AiDailyPresentation.isOnePager(name));
    }
    @Test public void exactLiveAliasesUseGrokGeminiGptOrderAndPreserveOtherAuthors(){
        for(String name:new String[]{"Grok bot"," grok bot-小小鱼 "})assertEquals("Grok bot",AiDailyPresentation.group(name));
        assertEquals("Gemini",AiDailyPresentation.group("GEMINI"));
        for(String name:new String[]{"GPT","ChatGPT","chatgpt-dot小鱼"})assertEquals("GPT",AiDailyPresentation.group(name));
        for(String name:new String[]{"GPT helper","Grok","Gemini 2",null,""})assertEquals("其他作者",AiDailyPresentation.group(name));
    }
    @Test public void selectedTodayShowsYesterdayWorkDateNotSubmissionDayOrTodaysReport()throws Exception{
        ModuleData data=collection(row("g","Grok bot","2026-10-27\n昨日工作","2026-10-28T01:00:00Z"),row("n","GPT","2026-10-28\n今日工作不能混入","2026-10-28T02:00:00Z"));
        Map<String,List<AiDailyPresentation.Report>> groups=AiDailyPresentation.groups(data,"2026-10-28");
        assertEquals(Arrays.asList(AiDailyPresentation.GROUPS),new ArrayList<>(groups.keySet()));
        assertEquals(1,groups.get("Grok bot").size());assertEquals("昨日工作",groups.get("Grok bot").get(0).body);assertTrue(groups.get("GPT").isEmpty());
        assertEquals("2024-02-29",AiDailyPresentation.reportDate("2024-03-01"));assertEquals("2025-12-31",AiDailyPresentation.reportDate("2026-01-01"));
    }
    @Test public void firstLineDateAndShanghaiFallbackMatchLiveRulesWithoutTruncatingOriginal()throws Exception{
        String longBody="  原样正文\n"+new String(new char[1200]).replace('\0','长')+"\n尾部😀  \n";
        JSONObject first=row("a","GPT","2026-10-27\r\n"+longBody,"invalid timestamp");
        JSONObject fallback=row("b","Gemini","不是日期\n原文保留","2026-10-26T16:05:00Z");
        Map<String,List<AiDailyPresentation.Report>> groups=AiDailyPresentation.groups(collection(first,fallback),"2026-10-28");
        assertEquals(longBody,groups.get("GPT").get(0).body);assertTrue(groups.get("GPT").get(0).submitted.contains("时间未知"));
        assertEquals("不是日期\n原文保留",groups.get("Gemini").get(0).body);assertTrue(groups.get("Gemini").get(0).submitted.contains("2026/10/27 00:05"));
        assertEquals("2026-10-27\r\n"+longBody,first.getString("content"));
    }
    @Test public void unknownWorkDatesAreRetainedButNeverAssignedToToday()throws Exception{
        ModuleData data=collection(row("u","其他模型","未知日期原文","not a date"));
        assertEquals(1,AiDailyPresentation.unknownDates(data));for(List<?> group:AiDailyPresentation.groups(data,"2026-10-28").values())assertTrue(group.isEmpty());
        assertEquals("保留",AiDailyPresentation.validateReports(data).getJSONArray("items").getJSONObject(0).getString("unknown_field"));
    }
    @Test public void partialMalformedDuplicateAndIncompletePaginationNeverBecomeACompleteLocalCollection()throws Exception{
        JSONObject good=row("a","GPT","2026-10-27\n正文","2026-10-28T00:00:00Z");ModuleData valid=collection(good);
        for(ModuleData bad:new ModuleData[]{new ModuleData(valid.payload,false,"partial"),ModuleData.complete(new JSONObject(valid.payload.toString()).put("next_offset",100)),ModuleData.complete(new JSONObject(valid.payload.toString()).put("loaded_pages",1.5)),collection(good,good),collection(new JSONObject(good.toString()).put("author",JSONObject.NULL))}){
            try{AiDailyPresentation.validateReports(bad);fail();}catch(IOException expected){}
        }
    }
    @Test public void headerOnlyAndEmptyContentStayEmptyRatherThanBecomingInventedSummaries()throws Exception{
        ModuleData data=collection(row("a","GPT","2026-10-27","2026-10-28T00:00:00Z"));
        assertEquals("",AiDailyPresentation.groups(data,"2026-10-28").get("GPT").get(0).body);
        assertEquals("",AIReportsReader.content("").displayBody);
    }
}
