package xyz.haoduoyu.personal;

import org.json.JSONObject;
import org.junit.Test;
import xyz.haoduoyu.personal.offline.LocalFeatureRepository;
import xyz.haoduoyu.personal.offline.TodoRemarks;
import static org.junit.Assert.*;

public final class TodoRemarkPresentationTest {
    private static final String KEY="todo:00000000-0000-4000-8000-000000000001",DAY="2026-11-09";
    private static JSONObject fixture(Object note)throws Exception {
        JSONObject row=new JSONObject().put("source","todo").put("entity_id",KEY).put("date",DAY).put("version",8).put("deleted_at",JSONObject.NULL);
        if(note!=null)row.put("note",note);
        return new JSONObject().put("entities",new JSONObject().put(KEY,new JSONObject().put("server",row).put("local",new JSONObject(row.toString()))));
    }
    private static JSONObject server(JSONObject state)throws Exception{return state.getJSONObject("entities").getJSONObject(KEY).getJSONObject("server");}
    private static void local(JSONObject state,String text)throws Exception {
        JSONObject row=new JSONObject().put("key",KEY).put("date",DAY).put("text",text).put("version",1).put("previous_version",0)
            .put("last_token","00000000-0000-4000-8000-000000000002").put("updated_at","2026-11-09T01:00:00Z");
        state.put(LocalFeatureRepository.NAMESPACE,new JSONObject().put(TodoRemarks.SECTION,new JSONObject().put(KEY+"@"+DAY,row)));
    }
    @Test public void websiteNotePreservesExactTextAndDoesNotMutateSnapshot()throws Exception {
        String note="  网页原文\r\n第二行 🐟\t ";JSONObject state=fixture(note);String before=state.toString();
        assertEquals("网页备注（上次读取）："+note,TodoRemarkPresentation.display(state,KEY,DAY));assertEquals(before,state.toString());
    }
    @Test public void localAndWebsiteNotesRemainDistinctEvenWhenEqual()throws Exception {
        JSONObject state=fixture("同一文字");local(state,"同一文字");
        assertEquals("网页备注（上次读取）：同一文字\n本机备注：同一文字",TodoRemarkPresentation.display(state,KEY,DAY));
    }
    @Test public void clearingLocalDoesNotHideOrEraseWebsiteAndViceVersa()throws Exception {
        JSONObject state=fixture("网页备注");local(state,"");assertEquals("网页备注（上次读取）：网页备注",TodoRemarkPresentation.display(state,KEY,DAY));
        local(state,"本机原文");server(state).remove("note");assertEquals("本机备注：本机原文",TodoRemarkPresentation.display(state,KEY,DAY));
    }
    @Test public void onlyMatchingLiveServerBaselineIsPresentedAsWebsite()throws Exception {
        JSONObject state=fixture("原文");assertEquals("",TodoRemarkPresentation.website(state,KEY,"2026-11-10"));
        server(state).put("entity_id","todo:other");assertEquals("",TodoRemarkPresentation.website(state,KEY,DAY));
        server(state).put("entity_id",KEY).put("source","unscheduled_todo");assertEquals("",TodoRemarkPresentation.website(state,KEY,DAY));
        server(state).put("source","todo").put("deleted_at","2026-11-09T02:00:00Z");assertEquals("",TodoRemarkPresentation.website(state,KEY,DAY));
        server(state).put("deleted_at",JSONObject.NULL);assertTrue(TodoRemarkPresentation.website(state,KEY,DAY).endsWith("原文"));
        state.getJSONObject("entities").getJSONObject(KEY).remove("server");assertEquals("",TodoRemarkPresentation.website(state,KEY,DAY));
    }
    @Test public void corruptedRemoteNotesAreNotCoercedOrSilentlyTruncated()throws Exception {
        for(Object bad:new Object[]{JSONObject.NULL,42,new JSONObject(),"\ud800","\u0000","\u007f",new String(new char[4001]).replace('\0','长')})
            assertEquals("网页备注暂不可显示，原始记录保留",TodoRemarkPresentation.website(fixture(bad),KEY,DAY));
        assertEquals("",TodoRemarkPresentation.website(fixture(""),KEY,DAY));
        assertEquals(4000+"网页备注（上次读取）：".length(),TodoRemarkPresentation.website(fixture(new String(new char[4000]).replace('\0','长')),KEY,DAY).length());
    }
    @Test public void localCorruptionDoesNotHideReadableWebsiteNote()throws Exception {
        JSONObject state=fixture("线上仍可读").put(LocalFeatureRepository.NAMESPACE,"invalid");String before=state.toString();
        assertEquals("网页备注（上次读取）：线上仍可读\n本机备注：暂不可读取，原资料保留",TodoRemarkPresentation.display(state,KEY,DAY));assertEquals(before,state.toString());
    }
    @Test public void updatedBaselineChangesProjectionEvenWithUnchangedLocalBody()throws Exception {
        JSONObject state=fixture("旧备注");String before=TodoRemarkPresentation.display(state,KEY,DAY);server(state).put("note","新备注");
        assertNotEquals(before,TodoRemarkPresentation.display(state,KEY,DAY));assertTrue(TodoRemarkPresentation.display(state,KEY,DAY).endsWith("新备注"));
    }
}
