package xyz.haoduoyu.personal.offline;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;
import static org.junit.Assert.*;

/** Native editing/recovery contracts: no HTTP transport or real user data. */
public final class NativeCoreRepositoryTest {
    private static final String DATE = "2026-11-04";
    private static final class Store implements LocalRepository.Store {
        String raw;
        boolean fail;
        public JSONObject read() throws Exception { return raw == null ? null : new JSONObject(raw); }
        public void write(JSONObject state) throws Exception {
            if (fail) { fail = false; throw new java.io.IOException("synthetic full disk"); }
            raw = state.toString();
        }
    }
    private static JSONObject row(LocalRepository repo, String key) throws Exception {
        return repo.snapshot().getJSONObject("entities").getJSONObject(key).getJSONObject("local");
    }
    private static String todo(LocalRepository repo, String text) throws Exception {
        return repo.create("todo", null, DATE, new JSONObject().put("text", text));
    }
    private static LocalRepository confirmed(Store store, LocalRepository repo, String key, boolean deleted) throws Exception {
        JSONObject state = repo.snapshot();
        JSONObject entry = state.getJSONObject("entities").getJSONObject(key);
        JSONObject baseline = JsonUtil.copy(entry.getJSONObject("local"));
        baseline.put("version", 4).put("deleted_at", deleted ? "2026-11-04T01:00:00Z" : JSONObject.NULL);
        entry.put("server", JsonUtil.copy(baseline)).put("local", baseline).put("dirty", false);
        state.put("operations", new JSONArray());
        store.write(state);
        return new LocalRepository(store);
    }

    @Test public void localCompletedTodoDeletionAndRestoreKeepOriginalIdentityAndText() throws Exception {
        Store store = new Store(); LocalRepository repo = new LocalRepository(store);
        String key = todo(repo, "完成后也能撤销删除");
        repo.setComplete(key, true); repo.remove(key);
        assertNull(repo.nextOperation());
        repo.restore(key);
        assertEquals("完成后也能撤销删除", row(repo, key).getString("text"));
        assertTrue(row(repo, key).getBoolean("completed"));
        assertTrue(row(repo, key).isNull("deleted_at"));
        JSONArray operations = repo.snapshot().getJSONArray("operations");
        assertEquals(2, operations.length());
        assertEquals("upsert", operations.getJSONObject(0).getString("action"));
        assertFalse(operations.getJSONObject(0).getJSONObject("payload").getBoolean("completed"));
        assertEquals("complete", operations.getJSONObject(1).getString("action"));
        assertTrue(JsonUtil.equal(repo.snapshot(), new LocalRepository(store).snapshot()));
    }

    @Test public void confirmedRestoreUsesTombstoneVersionAndRetainsOriginalCopy() throws Exception {
        Store store = new Store(); LocalRepository repo = new LocalRepository(store);
        String key = todo(repo, "保留删除前正文");
        repo = confirmed(store, repo, key, false);
        repo.remove(key);
        JSONObject original = repo.snapshot().getJSONObject("entities").getJSONObject(key).getJSONObject("deleted_local_copy");
        JSONObject state = repo.snapshot(), entry = state.getJSONObject("entities").getJSONObject(key);
        JSONObject tombstone = JsonUtil.copy(entry.getJSONObject("local"));
        tombstone.remove("text"); tombstone.put("version", 5);
        entry.put("server", JsonUtil.copy(tombstone)).put("local", tombstone).put("dirty", false);
        state.put("operations", new JSONArray()); store.write(state);
        repo = new LocalRepository(store); repo.restore(key);
        JSONObject operation = repo.nextOperation();
        assertEquals("restore", operation.getString("action"));
        assertEquals(5, operation.getJSONObject("payload").getLong("version"));
        assertEquals("保留删除前正文", row(repo, key).getString("text"));
        assertTrue(JsonUtil.equal(original, repo.snapshot().getJSONObject("entities").getJSONObject(key).getJSONObject("deleted_local_copy")));
    }

    @Test public void bodylessOldTombstoneDoesNotBecomeAFabricatedEmptyRecord() throws Exception {
        Store store = new Store(); LocalRepository repo = new LocalRepository(store);
        String key = todo(repo, "old record"); repo = confirmed(store, repo, key, true);
        JSONObject state = repo.snapshot();
        state.getJSONObject("entities").getJSONObject(key).getJSONObject("local").remove("text");
        state.getJSONObject("entities").getJSONObject(key).getJSONObject("server").remove("text");
        store.write(state); repo = new LocalRepository(store); repo.restore(key);
        assertFalse(row(repo, key).isNull("deleted_at"));
        assertFalse(row(repo, key).has("text"));
        assertEquals("restore", repo.nextOperation().getString("action"));
    }

    @Test public void unconfirmedDeleteIsNotRewrittenByRestore() throws Exception {
        Store store = new Store(); LocalRepository repo = new LocalRepository(store);
        String key = todo(repo, "unknown deletion"); repo = confirmed(store, repo, key, false); repo.remove(key);
        JSONObject wire = new JSONObject().put("method", "DELETE").put("path", "/synthetic");
        repo.freezeOperation(repo.nextOperation().getString("op_id"), wire);
        JSONObject before = repo.snapshot();
        try { repo.restore(key); fail("Must confirm the previous delete first"); }
        catch (IllegalStateException expected) { assertTrue(expected.getMessage().contains("核实")); }
        assertTrue(JsonUtil.equal(before, repo.snapshot()));
    }

    @Test public void failedRestoreDoesNotPublishPhantomSuccess() throws Exception {
        Store store = new Store(); LocalRepository repo = new LocalRepository(store);
        String key = todo(repo, "keep deleted state until commit"); repo.remove(key);
        JSONObject before = repo.snapshot(); String persisted = store.raw; store.fail = true;
        try { repo.restore(key); fail("Expected disk failure"); } catch (java.io.IOException expected) { }
        assertEquals(persisted, store.raw); assertTrue(JsonUtil.equal(before, repo.snapshot()));
    }

    @Test public void memoCopyKeepsOriginalAndUsesNewIdentityInSelectedGroup() throws Exception {
        Store store = new Store(); LocalRepository repo = new LocalRepository(store);
        String a = repo.create("memo_group", null, null, new JSONObject().put("title", "A").put("position", 0));
        String b = repo.create("memo_group", null, null, new JSONObject().put("title", "B").put("position", 1));
        String original = repo.create("memo_note", null, null, new JSONObject().put("title", "保留标题")
                .put("body", "完整中文正文\n第二行").put("group_id", row(repo, a).getString("source_id")).put("position", 0));
        JSONObject before = row(repo, original);
        String copy = repo.copyMemoToGroup(original, row(repo, b).getString("source_id"));
        assertNotEquals(original, copy);
        assertTrue(JsonUtil.equal(before, row(repo, original)));
        assertEquals(row(repo, b).getString("source_id"), row(repo, copy).getString("group_id"));
        assertEquals(before.getString("body"), row(repo, copy).getString("body"));
    }

    @Test public void todoTextEditingCannotMutateConfirmedServerIdentity() throws Exception {
        Store store = new Store(); LocalRepository repo = new LocalRepository(store);
        String key = todo(repo, "local"); repo.editTodoText(key, "本机编辑");
        assertEquals("本机编辑", row(repo, key).getString("text"));
        repo = confirmed(store, repo, key, false); JSONObject before = repo.snapshot();
        try { repo.editTodoText(key, "must be an explicit new item"); fail("Server todo cannot be renamed"); }
        catch (IllegalStateException expected) { }
        assertTrue(JsonUtil.equal(before, repo.snapshot()));
    }

    @Test public void explicitTodayCopyArchivesExactRejectedWireAndKeepsOriginalDateRecord() throws Exception {
        Store store = new Store(); LocalRepository repo = new LocalRepository(store);
        String original = repo.create("note_entry", "life", "2020-02-29", new JSONObject().put("text", "原日期和原文都要留下"));
        String op = repo.nextOperation().getString("op_id");
        JSONObject wire = new JSONObject().put("method", "PUT").put("path", "/synthetic-original")
                .put("body", new JSONObject().put("date", "2020-02-29").put("save_id", op).put("version", 0));
        repo.freezeOperation(op, wire); repo.markConflict(op, null, "NOTES_TODAY_ONLY: explicit rejection");
        String copy = repo.copyNoteToToday(op);
        assertNotEquals(original, copy);
        assertEquals("2020-02-29", row(repo, original).getString("date"));
        assertTrue(row(repo, original).isNull("deleted_at"));
        assertEquals(row(repo, original).getString("text"), row(repo, copy).getString("text"));
        assertEquals(java.time.LocalDate.now(java.time.ZoneId.of("Asia/Shanghai")).toString(), row(repo, copy).getString("date"));
        JSONObject retained = repo.snapshot().getJSONArray("conflicts").getJSONObject(0);
        assertTrue(JsonUtil.equal(wire, retained.getJSONArray("retained_operations").getJSONObject(0).getJSONObject("wire")));
        assertTrue(repo.snapshot().getJSONObject("entities").getJSONObject(original).getBoolean("local_only_retained"));
        assertEquals(copy, repo.nextOperation().getString("entity_id"));
        repo.applyRemote("synthetic-account", "synthetic-scope", new JSONArray(),
                new JSONObject().put("complete", true).put("scope_id", "synthetic-scope")
                        .put("snapshot_format", "haoduoyu-workbench-snapshot-v1"));
        assertEquals("2020-02-29", row(repo, original).getString("date"));
        assertTrue(row(repo, original).isNull("deleted_at"));
        assertTrue(JsonUtil.equal(repo.snapshot(), new LocalRepository(store).snapshot()));
    }

    @Test public void unknownTransportFailureCannotBeReclassifiedAsAnExplicitDateRejection() throws Exception {
        Store store = new Store(); LocalRepository repo = new LocalRepository(store);
        String key = repo.create("note_entry", "life", "2020-02-29", new JSONObject().put("text", "unknown outcome"));
        String op = repo.nextOperation().getString("op_id");
        repo.markConflict(op, null, "timeout with unknown result"); JSONObject before = repo.snapshot();
        try { repo.copyNoteToToday(op); fail("No automatic reclassification of an unknown write"); }
        catch (IllegalStateException expected) { }
        assertTrue(JsonUtil.equal(before, repo.snapshot()));
    }

    @Test public void syncedMemoGroupDeletionCannotCreateAnUnsupportedQueueHead() throws Exception {
        Store store = new Store(); LocalRepository repo = new LocalRepository(store);
        String key = repo.create("memo_group", null, null, new JSONObject().put("title", "Keep group").put("position", 0));
        repo = confirmed(store, repo, key, false); JSONObject before = repo.snapshot();
        try { repo.remove(key); fail("Synced group deletion is not supported by this native API increment"); }
        catch (IllegalStateException expected) { }
        assertTrue(JsonUtil.equal(before, repo.snapshot())); assertNull(repo.nextOperation());
    }

    @Test public void memoRestoreCannotPretendSuccessWhileItsParentRemainsDeleted() throws Exception {
        Store store = new Store(); LocalRepository repo = new LocalRepository(store);
        String group = repo.create("memo_group", null, null, new JSONObject().put("title", "Parent").put("position", 0));
        String key = repo.create("memo_note", null, null, new JSONObject().put("title", "Keep note")
                .put("body", "original memo body").put("position", 0).put("group_id", row(repo, group).getString("source_id")));
        JSONObject state = repo.snapshot();
        for (String id : new String[]{group, key}) {
            JSONObject entry = state.getJSONObject("entities").getJSONObject(id);
            JSONObject deleted = JsonUtil.copy(entry.getJSONObject("local")).put("version", 4)
                    .put("deleted_at", "2026-11-04T01:00:00Z");
            entry.put("deleted_local_copy", JsonUtil.copy(entry.getJSONObject("local")))
                    .put("server", JsonUtil.copy(deleted)).put("local", deleted).put("dirty", false);
        }
        state.put("operations", new JSONArray()); store.write(state); repo = new LocalRepository(store);
        JSONObject before = repo.snapshot();
        try { repo.restore(key); fail("Parent must be restored first"); }
        catch (IllegalStateException expected) { assertTrue(expected.getMessage().contains("分组")); }
        assertTrue(JsonUtil.equal(before, repo.snapshot())); assertNull(repo.nextOperation());
    }

    @Test public void pausingUploadsKeepsIdentityAndFrozenRequestsUnchangedAcrossRestart() throws Exception {
        Store store = new Store(); LocalRepository repo = new LocalRepository(store);
        String origin = "https://haoduoyu.xyz", scope = "synthetic-public-scope";
        repo.discoverPublicTarget(origin, scope); repo.consentPublicUpload(origin, scope);
        todo(repo, "保留未确认请求");
        JSONObject target = repo.workspace();
        JSONObject wire = new JSONObject().put("identity_mode", "public").put("origin", origin)
                .put("scope_id", scope).put("account_id", target.getString("account_id"))
                .put("method", "POST").put("path", "/api/v1/todos").put("body", new JSONObject().put("text", "保留未确认请求"));
        repo.freezeOperation(repo.nextOperation().getString("op_id"), wire);
        JSONArray pending = repo.snapshot().getJSONArray("operations");
        repo.pausePublicUpload();
        assertFalse(repo.publicUploadAllowed(origin, scope));
        assertEquals(target.getString("account_id"), repo.workspace().getString("account_id"));
        assertTrue(JsonUtil.equal(pending, repo.snapshot().getJSONArray("operations")));
        LocalRepository reopened = new LocalRepository(store);
        assertFalse(reopened.publicUploadAllowed(origin, scope));
        assertTrue(JsonUtil.equal(wire, reopened.nextOperation().getJSONObject("wire")));
    }
    private static String noteSlot(){return "composer:life:"+DATE;}
    private static String noteToken(){return java.util.UUID.randomUUID().toString();}
    private static String nativeNote(LocalRepository repo,String token,String body)throws Exception{
        return repo.createNativeNoteFromDraft("life",DATE,new JSONObject().put("text",body),noteSlot(),token,repo.snapshot().optString("account_id"),repo.snapshot().optString("scope_id"));
    }

    @Test public void nativeNoteCreateCommitsEntityReceiptMarkerAndOnlyItsFrozenDraftsTogether() throws Exception {
        Store store=new Store();LocalRepository repo=new LocalRepository(store);String token=noteToken();JSONArray labels=new JSONArray().put("旅行");
        repo.setDraft(noteSlot(),"A frozen note");repo.setDraft(noteSlot()+":labels",labels.toString());repo.setDraft("composer:work:"+DATE,"Other category draft");
        String key=repo.createNativeNoteFromDraft("life",DATE,new JSONObject().put("text","A frozen note").put("labels",labels),noteSlot(),token,"","");
        JSONObject state=repo.snapshot(),entry=state.getJSONObject("entities").getJSONObject(key),marker=new JSONObject(repo.uiState("notes_active:life:"+DATE,""));
        assertEquals(token,entry.getString("native_note_create_token"));assertEquals(noteSlot(),entry.getJSONObject("native_note_create_receipt").getString("slot"));assertEquals(key,marker.getString("key"));assertEquals(token,marker.getString("action_token"));assertEquals(1,state.getJSONArray("operations").length());assertFalse(repo.containsDraft(noteSlot()));assertFalse(repo.containsDraft(noteSlot()+":labels"));assertEquals("Other category draft",repo.draft("composer:work:"+DATE));
        assertTrue(JsonUtil.equal(state,new LocalRepository(store).snapshot()));assertEquals(key,LocalRepository.nativeNoteCreateResult(state,"life",DATE,noteSlot(),token,"",""));
    }

    @Test public void nativeNoteRetryAfterAnotherActionIsReadOnlyAndCannotConsumeNewerDrafts() throws Exception {
        Store store=new Store();LocalRepository repo=new LocalRepository(store);String a=noteToken(),b=noteToken();String first=nativeNote(repo,a,"First"),second=nativeNote(repo,b,"Second");
        repo.setDraft(noteSlot(),"Newer input");repo.setDraft(noteSlot()+":labels","[\"工作\"]");JSONObject before=repo.snapshot();repo=new LocalRepository(store);
        assertEquals(first,repo.createNativeNoteFromDraft("life",DATE,new JSONObject().put("text","A retry with newer text"),noteSlot(),a,"",""));assertNotEquals(first,second);assertTrue(JsonUtil.equal(before,repo.snapshot()));assertTrue(JsonUtil.equal(before,store.read()));
    }

    @Test public void nativeNoteReceiptSurvivesLaterEditsAndSoftDeletionWithoutRevivingOrClearingAnything() throws Exception {
        Store store=new Store();LocalRepository repo=new LocalRepository(store);String token=noteToken(),key=nativeNote(repo,token,"Original");repo.edit(key,new JSONObject().put("text","Later edited body"));repo.remove(key);repo.setDraft(noteSlot(),"A draft after deletion");JSONObject before=repo.snapshot();repo=new LocalRepository(store);
        assertEquals(key,nativeNote(repo,token,"Do not revive"));assertFalse(row(repo,key).isNull("deleted_at"));assertEquals("Later edited body",row(repo,key).getString("text"));assertTrue(JsonUtil.equal(before,repo.snapshot()));
    }

    @Test public void nativeNoteFailedCommitLeavesNoPhantomReceiptAndTheSameTokenCanRetry() throws Exception {
        Store store=new Store();LocalRepository repo=new LocalRepository(store);String token=noteToken();repo.setDraft(noteSlot(),"Recover me");JSONObject before=repo.snapshot();String raw=store.raw;store.fail=true;
        try{nativeNote(repo,token,"Recover me");fail("Expected one atomic store failure");}catch(java.io.IOException expected){}
        assertEquals(raw,store.raw);assertTrue(JsonUtil.equal(before,repo.snapshot()));assertEquals("",LocalRepository.nativeNoteCreateResult(repo.snapshot(),"life",DATE,noteSlot(),token,"",""));repo=new LocalRepository(store);String key=nativeNote(repo,token,"Recover me");assertEquals(key,nativeNote(repo,token,"Recover me"));assertEquals(1,repo.snapshot().getJSONObject("entities").length());
    }

    @Test public void nativeNoteCreateNeverConsumesChangedBodyOrLabelDrafts() throws Exception {
        Store store=new Store();LocalRepository repo=new LocalRepository(store);repo.setDraft(noteSlot(),"Revision B");repo.setDraft(noteSlot()+":labels","[\"工作\"]");String key=repo.createNativeNoteFromDraft("life",DATE,new JSONObject().put("text","Revision A").put("labels",new JSONArray().put("生活")),noteSlot(),noteToken(),"","");
        assertEquals("Revision A",row(repo,key).getString("text"));assertEquals("Revision B",repo.draft(noteSlot()));assertEquals("[\"工作\"]",repo.draft(noteSlot()+":labels"));
    }

    @Test public void nativeNoteSameTextFromAnotherLocalSourceIsNeverAnActionReceipt() throws Exception {
        Store store=new Store();LocalRepository repo=new LocalRepository(store);String token=noteToken();repo.create("note_entry","life",DATE,new JSONObject().put("text","Same body"));assertEquals("",LocalRepository.nativeNoteCreateResult(repo.snapshot(),"life",DATE,noteSlot(),token,"",""));String key=nativeNote(repo,token,"Same body");assertEquals(2,repo.snapshot().getJSONObject("entities").length());assertEquals(key,nativeNote(repo,token,"Same body"));
    }

    @Test public void nativeNoteTokenRejectsScopeCategoryDateAndSlotMismatchesWithoutChangingState() throws Exception {
        Store store=new Store();LocalRepository repo=new LocalRepository(store);String token=noteToken();nativeNote(repo,token,"Owned");JSONObject before=repo.snapshot();
        for(String[] values:new String[][]{{"life",DATE,noteSlot(),"other",""},{"life",DATE,noteSlot(),"","other"},{"work",DATE,"composer:work:"+DATE,"",""},{"life","2026-11-03","composer:life:2026-11-03","",""},{"life",DATE,"composer:work:"+DATE,"",""}}){
            try{repo.createNativeNoteFromDraft(values[0],values[1],new JSONObject().put("text","Wrong target"),values[2],token,values[3],values[4]);fail("Must reject a different target");}catch(IllegalArgumentException|IllegalStateException expected){}
            assertTrue(JsonUtil.equal(before,repo.snapshot()));
        }
        for(String bad:new String[]{null,"","not-a-token"}){try{repo.createNativeNoteFromDraft("life",DATE,new JSONObject().put("text","Bad token"),noteSlot(),bad,"","");fail("Invalid action token");}catch(IllegalArgumentException expected){}assertTrue(JsonUtil.equal(before,repo.snapshot()));}
    }

    @Test public void nativeNoteCreateUsesTheFrozenSessionIdentityInsteadOfTheNewCurrentOwner() throws Exception {
        Store store=new Store();LocalRepository repo=new LocalRepository(store);repo.setDraft(noteSlot(),"Old owner input");repo.bindAccount("synthetic-new-owner");repo.bindScope("synthetic-new-scope");JSONObject before=repo.snapshot();
        try{repo.createNativeNoteFromDraft("life",DATE,new JSONObject().put("text","Old owner input"),noteSlot(),noteToken(),"","");fail("Do not adopt a newly current owner");}catch(IllegalStateException expected){}
        assertTrue(JsonUtil.equal(before,repo.snapshot()));assertEquals("Old owner input",repo.draft(noteSlot()));
    }

    /** Synthetic storage faults distinguish a rejected write from a committed write with a lost return. */
    private static final class NoteOutcomeStore implements LocalRepository.Store {
        String raw; int attempts, writes; boolean failBefore, failAfter, failRead, nullRead; JSONObject readOverride;
        public JSONObject read() throws Exception { if(failRead)throw new java.io.IOException("synthetic unreadable result");if(nullRead)return null;return readOverride!=null?JsonUtil.copy(readOverride):raw==null?null:new JSONObject(raw); }
        public void write(JSONObject value) throws Exception {attempts++;if(failBefore){failBefore=false;throw new java.io.IOException("synthetic pre-commit failure");}raw=value.toString();writes++;if(failAfter){failAfter=false;throw new java.io.IOException("synthetic return lost after commit");}}
        JSONObject durable()throws Exception{return new JSONObject(raw);}
    }
    private interface CheckedNoteAction { void run() throws Exception; }
    private static void outcomeBlocked(CheckedNoteAction action)throws Exception{try{action.run();fail("Known unresolved commit must block this action");}catch(java.io.IOException|IllegalStateException expected){}}
    private static String noteResult(LocalRepository repo,String token)throws Exception{return repo.nativeNoteCreateResult("life",DATE,noteSlot(),token,"","");}

    @Test public void committedThenThrowIsAcceptedByReadOnlyReceiptReconciliationWithoutASecondWrite()throws Exception{
        NoteOutcomeStore store=new NoteOutcomeStore();LocalRepository repo=new LocalRepository(store);String token=noteToken();repo.setDraft(noteSlot(),"Original A");int before=store.attempts;store.failAfter=true;
        String key=nativeNote(repo,token,"Original A");assertEquals(before+1,store.attempts);assertTrue(JsonUtil.equal(repo.snapshot(),store.durable()));assertEquals(key,noteResult(repo,token));assertEquals(key,nativeNote(repo,token,"Do not replace the result"));assertEquals(before+1,store.attempts);assertEquals(1,repo.snapshot().getJSONObject("entities").length());
        repo.setDraft(noteSlot(),"Queued newer B");JSONArray pending=repo.snapshot().getJSONArray("operations");assertEquals(key,nativeNote(repo,token,"Original A"));assertEquals("Queued newer B",repo.draft(noteSlot()));assertTrue(JsonUtil.equal(pending,repo.snapshot().getJSONArray("operations")));
    }

    @Test public void committedUnreadableOutcomeFencesDraftEditAndOtherWritesUntilOwnerReadChecksIt()throws Exception{
        NoteOutcomeStore store=new NoteOutcomeStore();LocalRepository repo=new LocalRepository(store);String prior=todo(repo,"Unrelated task"),token=noteToken();repo.setDraft(noteSlot(),"A");JSONObject old=repo.snapshot();store.failAfter=true;store.failRead=true;
        outcomeBlocked(()->nativeNote(repo,token,"A"));JSONObject committed=store.durable();String key=LocalRepository.nativeNoteCreateResult(committed,"life",DATE,noteSlot(),token,"","");int writes=store.attempts;
        outcomeBlocked(()->repo.setDraft(noteSlot(),"B"));outcomeBlocked(()->repo.edit(prior,new JSONObject().put("text","must not overwrite")));outcomeBlocked(()->repo.setUiState("blocked","yes"));outcomeBlocked(()->repo.mutateNativeFeatures(value->value.put("blocked",true)));outcomeBlocked(()->noteResult(repo,token));
        assertEquals(writes,store.attempts);assertTrue(JsonUtil.equal(old,repo.snapshot()));assertTrue(JsonUtil.equal(committed,store.durable()));store.failRead=false;
        assertEquals(key,noteResult(repo,token));assertEquals(writes,store.attempts);assertTrue(JsonUtil.equal(committed,repo.snapshot()));repo.setDraft(noteSlot(),"B");assertEquals(key,nativeNote(repo,token,"A"));assertEquals("B",repo.draft(noteSlot()));assertTrue(JsonUtil.equal(committed.getJSONArray("operations"),repo.snapshot().getJSONArray("operations")));
    }

    @Test public void oldStateConfirmedAfterFailedWriteAllowsTheSameTokenRetryOnlyAfterReadCheck()throws Exception{
        NoteOutcomeStore store=new NoteOutcomeStore();LocalRepository repo=new LocalRepository(store);String token=noteToken();repo.setDraft(noteSlot(),"Retry A");JSONObject before=repo.snapshot();store.failBefore=true;store.failRead=true;outcomeBlocked(()->nativeNote(repo,token,"Retry A"));int attempts=store.attempts;
        outcomeBlocked(()->nativeNote(repo,token,"Retry A"));assertEquals(attempts,store.attempts);assertTrue(JsonUtil.equal(before,store.durable()));store.failRead=false;assertEquals("",noteResult(repo,token));assertEquals(attempts,store.attempts);String key=nativeNote(repo,token,"Retry A");assertEquals(key,noteResult(repo,token));assertEquals(attempts+1,store.attempts);assertEquals(1,repo.snapshot().getJSONObject("entities").length());
    }

    @Test public void thirdOrMissingDurableStateCannotClearTheFenceOrBeOverwritten()throws Exception{
        NoteOutcomeStore store=new NoteOutcomeStore();LocalRepository repo=new LocalRepository(store);String token=noteToken();repo.setDraft(noteSlot(),"A");JSONObject old=repo.snapshot();store.failAfter=true;store.failRead=true;outcomeBlocked(()->nativeNote(repo,token,"A"));JSONObject committed=store.durable();int attempts=store.attempts;store.failRead=false;
        store.readOverride=JsonUtil.copy(committed);store.readOverride.getJSONObject("ui").put("other_writer","third state");outcomeBlocked(()->noteResult(repo,token));outcomeBlocked(()->repo.setDraft("later","retained externally"));assertEquals(attempts,store.attempts);assertTrue(JsonUtil.equal(old,repo.snapshot()));assertTrue(JsonUtil.equal(committed,store.durable()));
        store.readOverride=null;store.nullRead=true;outcomeBlocked(()->noteResult(repo,token));outcomeBlocked(()->repo.setUiState("must_not_reset","x"));assertEquals(attempts,store.attempts);store.nullRead=false;assertFalse(noteResult(repo,token).isEmpty());assertEquals(attempts,store.attempts);
    }

    @Test public void pendingRemarkOutcomeIsReconciledBeforeNoteReceiptLookupAndCreation()throws Exception{
        NoteOutcomeStore store=new NoteOutcomeStore();LocalRepository repo=new LocalRepository(store);String task=todo(repo,"Remark target"),token=noteToken();LocalFeatureRepository features=new LocalFeatureRepository(repo);TodoRemarks.Draft draft=new TodoRemarks.Draft(task,DATE,"","",0,"Keep this remark");repo.setDraft(draft.slot(),draft.encode());store.failAfter=true;store.failRead=true;outcomeBlocked(()->features.saveTodoRemark(draft));int attempts=store.attempts;outcomeBlocked(()->nativeNote(repo,token,"A"));assertEquals(attempts,store.attempts);
        store.failRead=false;assertEquals("",noteResult(repo,token));assertEquals(attempts,store.attempts);assertEquals("Keep this remark",features.todoRemark(task,DATE).getString("text"));String key=nativeNote(repo,token,"A");assertEquals(key,noteResult(repo,token));assertEquals(1,features.todoRemark(task,DATE).getLong("version"));
    }

    @Test public void noteReceiptSurvivesAckAndApplyRemoteAfterAnUncertainCommittedReturn()throws Exception{
        NoteOutcomeStore store=new NoteOutcomeStore();LocalRepository repo=new LocalRepository(store);repo.bindAccount("synthetic-account");repo.bindScope("synthetic-scope");String token=noteToken();store.failAfter=true;String key=nativeNote(repo,token,"A");String op=repo.nextOperation().getString("op_id");repo.freezeOperation(op,new JSONObject().put("method","POST").put("path","/synthetic").put("body",new JSONObject().put("text","A")));JSONObject remote=JsonUtil.copy(row(repo,key)).put("version",1);repo.acknowledge(op,remote);
        remote.put("version",2).put("text","Server projection");repo.applyRemote("synthetic-account","synthetic-scope",new JSONArray().put(remote),new JSONObject().put("complete",true).put("scope_id","synthetic-scope").put("snapshot_format","haoduoyu-workbench-snapshot-v1"));
        JSONObject entry=repo.snapshot().getJSONObject("entities").getJSONObject(key);assertEquals(token,entry.getString("native_note_create_token"));assertEquals(noteSlot(),entry.getJSONObject("native_note_create_receipt").getString("slot"));assertEquals("Server projection",row(repo,key).getString("text"));int attempts=store.attempts;assertEquals(key,repo.nativeNoteCreateResult("life",DATE,noteSlot(),token,"synthetic-account","synthetic-scope"));assertEquals(key,nativeNote(repo,token,"Do not replay"));assertEquals(attempts,store.attempts);
    }

}
