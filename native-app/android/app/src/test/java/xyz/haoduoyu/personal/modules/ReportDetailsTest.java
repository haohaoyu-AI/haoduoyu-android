package xyz.haoduoyu.personal.modules;

import org.json.*;
import org.junit.Test;
import static org.junit.Assert.*;
import java.util.Arrays;

public class ReportDetailsTest {
    @Test public void decisionsStopAtTheNextHeadingAndExcludeResolvedQuestions(){
        assertEquals(Arrays.asList("确认日期","选取资料"),ReportDetails.decisions("## 待你拍板\n1. 确认日期\n2. 发旧版【已采纳】\n- 选取资料\n## 已执行\n- 上期内容"));
        assertTrue(ReportDetails.decisions("## 待你拍板\n今天没有要你拍板的事。").isEmpty());
    }
    @Test public void condensedReminderKeepsSectionsBeforeAndAfterTheDecisions() {
        String original = "约好下周访谈。\n## 待你拍板\n1. 确认日期\n2. 确认地点【已采纳】\n## 已执行\n稿件已发。";
        assertEquals("约好下周访谈。\n## 已执行\n稿件已发。", ReportDetails.withoutDecisionSection(original));
        assertEquals("保留\n原文。", ReportDetails.withoutDecisionSection("保留\n原文。"));
    }
    @Test public void wholeSeriesSetsPercentageScaleAndMissingValuesRemainAbsent()throws Exception{
        JSONObject sources=new JSONObject().put("推荐",0.8).put("其他",0.2).put("空",JSONObject.NULL);
        assertEquals(Arrays.asList("推荐　80.0%","其他　20.0%"),ReportDetails.percentages(sources,false));
        JSONArray points=new JSONArray("[{\"read_rate\":0,\"jump_rate\":1},{\"at\":100,\"remain\":0.4}]");
        assertEquals(Arrays.asList("读到 0.0%　剩余 100.0%","读到 100.0%　剩余 40.0%"),ReportDetails.percentages(points,true));
    }
    @Test public void articleRemarksOnlyShowLiveLinkedNotes()throws Exception{
        JSONObject note=new JSONObject().put("kind","article_note").put("note_date","2026-12-01").put("related_article_ids","[\"a\"]").put("title","备注").put("body_md","合成");
        JSONArray rows=new JSONArray().put(note).put(new JSONObject(note.toString()).put("deleted_at","2026-12-02"));
        assertEquals(1,ReportDetails.remarks(rows,"a").size());assertTrue(ReportDetails.remarks(rows,"b").isEmpty());
    }
    @Test public void dailyMetricsPreserveRealZeroAndOnlyExposeDatedRecords()throws Exception{
        ModuleData data=ModuleData.complete(new JSONObject().put("items",new JSONArray().put(new JSONObject().put("account_id","sample").put("metrics",new JSONObject().put("reads",0).put("likes",JSONObject.NULL)))));
        assertTrue(DailyMetricsSheet.format(data).contains("　0"));assertTrue(DailyMetricsSheet.format(data).contains("　—"));
    }
}
