package xyz.haoduoyu.personal.offline;

import org.json.JSONObject;
import org.junit.Test;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.*;
import static org.junit.Assert.*;

public final class TodoRemarksTest {
    private static final String DATE="2026-11-09";
    private static final class Store implements LocalRepository.Store {
        String raw;int writes;boolean failBefore,failAfter,failRead;
        public JSONObject read() throws Exception {if(failRead)throw new IOException("synthetic read failure");return raw==null?null:new JSONObject(raw);}
        public void write(JSONObject value) throws Exception {
            if(failBefore){failBefore=false;throw new IOException("synthetic failure before commit");}
            raw=value.toString();writes++;
            if(failAfter){failAfter=false;throw new IOException("synthetic response lost after commit");}
        }
    }
    private static final class Fixture {
        final Store store=new Store();final LocalRepository core=new LocalRepository(store);
        final LocalFeatureRepository features=new LocalFeatureRepository(core);final String key=core.create("todo",null,DATE,new JSONObject().put("text","每日事项"));
        Fixture() throws Exception { }
        TodoRemarks.Draft draft(String text,long version){JSONObject state=core.snapshot();return new TodoRemarks.Draft(key,DATE,state.optString("account_id"),state.optString("scope_id"),version,text);}
        void retain(TodoRemarks.Draft draft) throws Exception {core.setDraft(draft.slot(),draft.encode());}
    }
    private interface Action{void run()throws Exception;}
    private static void rejected(Action action)throws Exception{try{action.run();fail("Expected rejection");}catch(IllegalArgumentException|IllegalStateException expected){assertTrue(expected.getMessage().contains("保留") || expected.getMessage().contains("4000"));}}
    private static void unchanged(Fixture f,JSONObject before)throws Exception{assertTrue(JsonUtil.equal(before,f.core.snapshot()));assertTrue(JsonUtil.equal(before,f.store.read()));}

    @Test public void exactWhitespaceAndSupplementaryTextAreSavedWithoutTouchingRemoteState() throws Exception {
        Fixture f=new Fixture();f.core.freezeOperation(f.core.nextOperation().getString("op_id"),new JSONObject().put("sentinel","frozen"));
        f.features.createLabel("备注标签不得消失");String template=f.features.createTemplate("原常用事项");
        TodoRemarks.Draft draft=f.draft(" \t未完成：需等回复🐟\r\n  ",0);f.retain(draft);JSONObject before=f.core.snapshot();
        TodoRemarks.Saved saved=f.features.saveTodoRemark(draft);
        assertEquals(1,saved.version);assertTrue(saved.consumedDraft);assertEquals(draft.text,f.features.todoRemark(f.key,DATE).getString("text"));
        JSONObject after=f.core.snapshot();
        for(String field:JsonUtil.keys(before))if(!field.equals(LocalFeatureRepository.NAMESPACE)&&!field.equals("drafts"))assertTrue(field,JsonUtil.equal(before.get(field),after.get(field)));
        assertEquals("原常用事项",f.features.template(template).getString("text"));assertEquals(3,f.features.labels().length());assertFalse(f.core.containsDraft(draft.slot()));
    }
    @Test public void limitIs4000Utf16UnitsAndNotCodePointsOrBytes() throws Exception {
        Fixture f=new Fixture();StringBuilder text=new StringBuilder();for(int i=0;i<2000;i++)text.append("🐟");
        TodoRemarks.Draft valid=f.draft(text.toString(),0);f.retain(valid);f.features.saveTodoRemark(valid);assertEquals(4000,f.features.todoRemark(f.key,DATE).getString("text").length());
        TodoRemarks.Draft invalid=f.draft(text+"a",1);f.retain(invalid);JSONObject before=f.core.snapshot();rejected(()->f.features.saveTodoRemark(invalid));unchanged(f,before);
    }
    @Test public void rejectedUnicodeControlsAndOversizedDraftsRoundTripWithoutReplacementOrTruncation() throws Exception {
        Fixture f=new Fixture();
        for(String text:new String[]{"bad\ud800", "bad\udc00", "bad\u0000", "bad\u007f", "bad\u0085",new String(new char[4001]).replace('\0','字')}){
            TodoRemarks.Draft draft=f.draft(text,0);String encoded=draft.encode();assertEquals(text,TodoRemarks.Draft.decode(encoded).text);
            f.retain(draft);JSONObject before=f.core.snapshot();rejected(()->f.features.saveTodoRemark(draft));unchanged(f,before);
            LocalRepository reopened=new LocalRepository(f.store);assertEquals(text,TodoRemarks.Draft.decode(reopened.draft(draft.slot())).text);
        }
    }
    @Test public void saveConsumesOnlyTheFrozenDraftAndPreservesNewerTyping() throws Exception {
        Fixture f=new Fixture();TodoRemarks.Draft frozen=f.draft("保存这一份",0),newer=frozen.withText("下一份新输入");f.retain(newer);
        TodoRemarks.Saved saved=f.features.saveTodoRemark(frozen);assertFalse(saved.consumedDraft);assertEquals(newer.encode(),f.core.draft(newer.slot()));
        TodoRemarks.Draft rebased=newer.rebase(saved.version);f.retain(rebased);assertTrue(f.features.saveTodoRemark(rebased).consumedDraft);assertEquals("下一份新输入",f.features.todoRemark(f.key,DATE).getString("text"));
    }
    @Test public void staleWindowNeverOverwritesNewerRemarkOrConsumesItsOwnRecoverableDraft() throws Exception {
        Fixture f=new Fixture();TodoRemarks.Draft first=f.draft("第一窗口",0),stale=f.draft("第二窗口旧基线",0);f.retain(first);f.features.saveTodoRemark(first);f.retain(stale);JSONObject before=f.core.snapshot();
        rejected(()->f.features.saveTodoRemark(stale));unchanged(f,before);assertEquals(stale.encode(),f.core.draft(stale.slot()));
    }
    @Test public void identicalFrozenRetryHasNoSemanticCommitAndCannotUndoLaterEdits() throws Exception {
        Fixture f=new Fixture();TodoRemarks.Draft first=f.draft("只保存一次",0);f.retain(first);f.features.saveTodoRemark(first);int writes=f.store.writes;
        f.features.saveTodoRemark(first);assertEquals(writes,f.store.writes);assertEquals(1,f.features.todoRemark(f.key,DATE).getLong("version"));
        TodoRemarks.Draft later=f.draft("后来的内容",1);f.retain(later);f.features.saveTodoRemark(later);JSONObject before=f.core.snapshot();rejected(()->f.features.saveTodoRemark(first));unchanged(f,before);
    }
    @Test public void uncertainCommittedWriteIsReadOnlyReconciledAndNeverReplayed() throws Exception {
        Fixture f=new Fixture();TodoRemarks.Draft draft=f.draft("响应未知不应重复保存",0);f.retain(draft);int before=f.store.writes;f.store.failAfter=true;
        assertEquals(1,f.features.saveTodoRemark(draft).version);assertEquals(before+1,f.store.writes);assertTrue(JsonUtil.equal(f.core.snapshot(),f.store.read()));
        f.features.saveTodoRemark(draft);assertEquals(before+1,f.store.writes);
    }
    @Test public void failedAndUnreadableOutcomeKeepsFrozenIntentForIdempotentReopen() throws Exception {
        Fixture f=new Fixture();TodoRemarks.Draft draft=f.draft("重开后核实",0);f.retain(draft);f.store.failAfter=true;f.store.failRead=true;
        try{f.features.saveTodoRemark(draft);fail();}catch(IOException expected){}
        assertTrue(f.core.containsDraft(draft.slot()));int committedWrites=f.store.writes;
        try{f.core.setUiState("must_not_overwrite_unknown_commit","no");fail();}catch(IOException expected){}
        assertEquals(committedWrites,f.store.writes);f.store.failRead=false;
        assertEquals(1,f.features.saveTodoRemark(draft).version);assertEquals(committedWrites,f.store.writes);
        LocalRepository reopened=new LocalRepository(f.store);LocalFeatureRepository features=new LocalFeatureRepository(reopened);int writes=f.store.writes;
        features.saveTodoRemark(draft);assertEquals(writes,f.store.writes);assertEquals(1,features.todoRemark(f.key,DATE).getLong("version"));
    }
    @Test public void failureBeforeCommitLeavesBothSavedRemarkAndDraftUnchanged() throws Exception {
        Fixture f=new Fixture();TodoRemarks.Draft draft=f.draft("失败应保留",0);f.retain(draft);JSONObject before=f.core.snapshot();f.store.failBefore=true;
        try{f.features.saveTodoRemark(draft);fail();}catch(IOException expected){}unchanged(f,before);f.features.saveTodoRemark(draft);assertEquals(1,f.features.todoRemark(f.key,DATE).getLong("version"));
    }
    @Test public void completionDeleteRestoreAndReopenNeverRemoveOrCopyRemarkAcrossDates() throws Exception {
        Fixture f=new Fixture();TodoRemarks.Draft draft=f.draft("因等待材料而延期",0);f.retain(draft);f.features.saveTodoRemark(draft);f.core.setComplete(f.key,true);f.core.remove(f.key);
        assertEquals(draft.text,f.features.todoRemark(f.key,DATE).getString("text"));TodoRemarks.Draft deleted=f.draft("删除期间不能改写",1);f.retain(deleted);JSONObject before=f.core.snapshot();rejected(()->f.features.saveTodoRemark(deleted));unchanged(f,before);
        f.core.restore(f.key);LocalFeatureRepository reopened=new LocalFeatureRepository(new LocalRepository(f.store));assertEquals(draft.text,reopened.todoRemark(f.key,DATE).getString("text"));
        assertEquals("",reopened.todoRemark(f.key,"2026-11-10").getString("text"));
        String other=f.core.create("todo",null,DATE,new JSONObject().put("text","同日其他事项"));assertEquals("",f.features.todoRemark(other,DATE).getString("text"));
    }
    @Test public void liveTargetAndIdentityMustMatchExactly() throws Exception {
        Fixture f=new Fixture();
        for(TodoRemarks.Draft draft:new TodoRemarks.Draft[]{new TodoRemarks.Draft(f.key,"2026-11-10","","",0,"错日期"),new TodoRemarks.Draft(f.key,DATE,"other","",0,"错账号"),new TodoRemarks.Draft(f.key,DATE,"","other",0,"错范围")}){
            f.retain(draft);JSONObject before=f.core.snapshot();rejected(()->f.features.saveTodoRemark(draft));unchanged(f,before);
        }
        String future=f.core.create("unscheduled_todo",null,null,new JSONObject().put("text","无日期"));String fake="todo:"+future.substring(future.indexOf(':')+1);
        TodoRemarks.Draft draft=new TodoRemarks.Draft(fake,DATE,"","",0,"不应创建假待办");f.retain(draft);JSONObject before=f.core.snapshot();rejected(()->f.features.saveTodoRemark(draft));unchanged(f,before);
    }
    @Test public void clearIsAnEmptyVersionedRemarkAndBlankInitialSaveDoesNotInventOne() throws Exception {
        Fixture f=new Fixture();TodoRemarks.Draft blank=f.draft("",0);f.retain(blank);assertEquals(0,f.features.saveTodoRemark(blank).version);assertFalse(f.core.containsDraft(blank.slot()));
        assertFalse(f.features.snapshot().has(TodoRemarks.SECTION));TodoRemarks.Draft first=f.draft("旧内容",0);f.features.saveTodoRemark(first);TodoRemarks.Draft clear=f.draft("",1);f.retain(clear);assertEquals(2,f.features.saveTodoRemark(clear).version);assertEquals("",f.features.todoRemark(f.key,DATE).getString("text"));
        JSONObject before=f.core.snapshot();rejected(()->f.features.saveTodoRemark(first));unchanged(f,before);
    }
    @Test public void malformedOptionalSectionFailsClosedWithoutResettingOtherLocalCatalogs() throws Exception {
        Fixture f=new Fixture();f.features.createLabel("需要保留");f.core.mutateNativeFeatures(raw->raw.put(TodoRemarks.SECTION,"malformed retained bytes"));JSONObject before=f.core.snapshot();
        rejected(()->f.features.saveTodoRemark(f.draft("不能覆盖",0)));rejected(()->f.features.createTemplate("不能重置"));unchanged(f,before);
    }
    @Test public void existingOpaqueServerTodoIdsUseTheExactSameIdentityWithoutCopyingTheTodo() throws Exception {
        Fixture f=new Fixture();String key="todo:legacy-imported-key";
        JSONObject row=new JSONObject().put("entity_id",key).put("source_id","legacy-imported-key").put("source","todo").put("date",DATE).put("version",3).put("text","已有服务器待办").put("completed",false).put("deleted_at",JSONObject.NULL);
        f.core.applyRemote("synthetic-account","synthetic-scope",new org.json.JSONArray().put(row),new JSONObject().put("complete",true).put("scope_id","synthetic-scope").put("snapshot_format","haoduoyu-workbench-snapshot-v1"));
        TodoRemarks.Draft draft=new TodoRemarks.Draft(key,DATE,"synthetic-account","synthetic-scope",0,"只为原待办加本机备注");f.retain(draft);JSONObject before=f.core.snapshot();f.features.saveTodoRemark(draft);
        assertTrue(JsonUtil.equal(before.get("entities"),f.core.snapshot().get("entities")));assertTrue(JsonUtil.equal(before.get("operations"),f.core.snapshot().get("operations")));assertEquals(draft.text,f.features.todoRemark(key,DATE).getString("text"));
    }

    @Test public void concurrentSameIntentSharesOwnerAndCommitsExactlyOnce() throws Exception {
        Fixture f=new Fixture();TodoRemarks.Draft frozen=f.draft("同一操作并发重试",0);f.retain(frozen);int writes=f.store.writes;ExecutorService threads=Executors.newFixedThreadPool(4);
        try{List<Callable<Long>> tasks=new ArrayList<>();for(int i=0;i<16;i++)tasks.add(()->new LocalFeatureRepository(f.core).saveTodoRemark(frozen).version);
            for(Future<Long> result:threads.invokeAll(tasks))assertEquals(1,result.get().longValue());assertEquals(writes+1,f.store.writes);
        }finally{threads.shutdownNow();assertTrue(threads.awaitTermination(5,TimeUnit.SECONDS));}
    }
}
