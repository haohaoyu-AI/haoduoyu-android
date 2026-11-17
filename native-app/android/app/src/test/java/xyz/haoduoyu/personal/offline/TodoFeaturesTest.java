package xyz.haoduoyu.personal.offline;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import static org.junit.Assert.*;

/** Actual TodoFeatures orchestration with synthetic HTTP only; no Android or production records. */
public final class TodoFeaturesTest {
    private static final String DATE="2026-11-04",TIME="2026-11-04T08:00:00Z";
    private static final String TEMPLATE="22222222-2222-4222-8222-222222222222";
    private interface Work { void run() throws Exception; }
    private static Exception fails(Work work)throws Exception{try{work.run();fail("Expected refusal with original intent retained");}catch(Exception expected){return expected;}throw new AssertionError();}
    private static final class Memory implements LocalRepository.Store {
        JSONObject state;
        public JSONObject read(){return JsonUtil.copy(state);}
        public void write(JSONObject value){state=JsonUtil.copy(value);}
    }
    private static final class Fixture {
        final Memory store=new Memory();final Fake server=new Fake();final ApiClient api=new ApiClient(server);
        LocalRepository core;TodoFeatures features;
        Fixture(boolean consent)throws Exception{core=new LocalRepository(store);String scope=server.index.getString("scope_id");core.discoverPublicTarget(ApiClient.ORIGIN,scope);if(consent)core.consentPublicUpload(ApiClient.ORIGIN,scope);features=new TodoFeatures(core);}
        void refresh()throws Exception{features.refresh(api,DATE);}
        void reopen()throws Exception{core=new LocalRepository(store);features=new TodoFeatures(core);}
        JSONObject view()throws Exception{return features.view(DATE);}
        JSONObject operation()throws Exception{JSONArray ops=view().getJSONArray("operations");assertEquals(1,ops.length());return ops.getJSONObject(0);}
    }

    @Test public void offlinePresentationChoiceIsLocalAndNeverClaimsServerConfirmation()throws Exception{
        Fixture f=new Fixture(true);f.refresh();JSONObject serverPrefs=JsonUtil.copy(f.view().getJSONObject("preferences"));int requests=f.server.calls.size();
        f.features.setLocalCompletedMode("hide");assertEquals(requests,f.server.calls.size());assertEquals("hide",TodoFeatures.completedMode(f.core.snapshot()));
        assertEquals("hide",f.view().getString("effective_mode"));assertEquals("hide",f.view().getString("local_mode"));assertTrue(f.view().getString("message").contains("服务器尚未确认"));
        assertTrue(JsonUtil.equal(serverPrefs,f.view().getJSONObject("preferences")));
        f.server.offline=true;fails(()->f.features.changeCompletedMode(f.api,"hide"));JSONObject pending=f.operation();
        assertEquals("prepared",pending.getString("status"));assertFalse(pending.getBoolean("attempted"));assertEquals(serverPrefs.getLong("version"),pending.getJSONObject("body").getLong("version"));
        assertTrue(JsonUtil.equal(serverPrefs,f.view().getJSONObject("preferences")));assertTrue(f.server.mutations.isEmpty());
        f.reopen();assertEquals("hide",TodoFeatures.completedMode(f.core.snapshot()));assertEquals(pending.getString("id"),f.operation().getString("id"));
    }

    @Test public void templateRenameAndDeleteNeverSilentlySubstituteAFresherCasVersion()throws Exception{
        for(boolean deleting:new boolean[]{false,true}){
            Fixture f=new Fixture(true);f.refresh();f.server.templateVersion=2;
            fails(()->{if(deleting)f.features.deleteTemplate(f.api,TEMPLATE,1);else f.features.renameTemplate(f.api,TEMPLATE,"my retained rename",1);});
            JSONObject original=f.operation();assertEquals(1,original.getJSONObject("body").getLong("version"));assertEquals("prepared",original.getString("status"));assertFalse(original.getBoolean("attempted"));assertTrue(f.server.mutations.isEmpty());
            assertEquals(2,f.view().getJSONArray("templates").getJSONObject(0).getLong("version"));
            fails(()->f.features.explicitRetry(f.api,original.getString("id")));assertEquals(1,f.operation().getJSONObject("body").getLong("version"));
            assertEquals(original.getString("wire_hash"),f.operation().getString("wire_hash"));assertTrue(f.server.mutations.isEmpty());
            if(!deleting)assertEquals("my retained rename",f.operation().getJSONObject("body").getString("text"));
        }
    }

    @Test public void unknownCreateRetainsItsOriginalUuidBodyAndNeverAutomaticallyReplays()throws Exception{
        Fixture f=new Fixture(true);f.refresh();fails(()->f.features.createTemplate(f.api,"  new routine  "));JSONObject original=f.operation();
        assertEquals("uncertain",original.getString("status"));assertTrue(original.getBoolean("attempted"));assertEquals("new routine",original.getJSONObject("body").getString("text"));assertEquals(1,f.server.mutations.size());
        int calls=f.server.calls.size();fails(()->f.features.createTemplate(f.api,"new routine"));assertEquals(calls,f.server.calls.size());assertEquals(original.getString("id"),f.operation().getString("id"));
        assertTrue(JsonUtil.equal(original.getJSONObject("body"),f.operation().getJSONObject("body")));f.reopen();f.refresh();assertEquals(1,f.server.mutations.size());
        int verifyStart=f.server.calls.size();f.features.verifyPending(f.api,original.getString("id"));assertGetsOnly(f.server.calls,verifyStart);assertEquals(1,f.server.mutations.size());
        fails(()->f.features.explicitRetry(f.api,original.getString("id")));assertEquals(2,f.server.mutations.size());
        assertTrue(JsonUtil.equal(f.server.mutations.get(0),f.server.mutations.get(1)));assertEquals(original.getString("wire_hash"),f.operation().getString("wire_hash"));
    }

    @Test public void verifyingAnUnknownAppliedRenameUsesOnlyGetsAndDoesNotRepeatTheMutation()throws Exception{
        Fixture f=new Fixture(true);f.refresh();f.server.applyBeforeLoss=true;fails(()->f.features.renameTemplate(f.api,TEMPLATE,"applied elsewhere before lost reply",1));JSONObject original=f.operation();
        assertEquals("uncertain",original.getString("status"));int before=f.server.calls.size();f.features.verifyPending(f.api,original.getString("id"));assertGetsOnly(f.server.calls,before);
        assertEquals("applied",f.operation().getString("status"));assertEquals(1,f.server.mutations.size());assertEquals(original.getString("wire_hash"),f.operation().getString("wire_hash"));
        assertEquals(2,f.view().getJSONArray("templates").getJSONObject(0).getLong("version"));assertFalse(f.operation().getString("message").contains("重复提交成功"));
        f.features.explicitRetry(f.api,original.getString("id"));assertEquals(1,f.server.mutations.size());
    }

    @Test public void sameTemplateAndDateReuseOneOriginalTodoUuidBeforeAndAfterGetOnlyVerification()throws Exception{
        Fixture f=new Fixture(true);f.refresh();f.server.applyBeforeLoss=true;fails(()->f.features.useTemplate(f.api,TEMPLATE,DATE));JSONObject original=f.operation();
        String todoId=original.getJSONObject("body").getString("id"),opId=original.getString("id");assertEquals(1,f.server.mutations.size());
        fails(()->f.features.useTemplate(f.api,TEMPLATE,DATE));assertEquals(1,f.view().getJSONArray("operations").length());assertEquals(todoId,f.operation().getJSONObject("body").getString("id"));assertEquals(1,f.server.mutations.size());
        int before=f.server.calls.size();f.features.verifyPending(f.api,opId);assertGetsOnly(f.server.calls,before);assertEquals("applied",f.operation().getString("status"));
        assertEquals(opId,f.features.useTemplate(f.api,TEMPLATE,DATE));assertEquals(1,f.view().getJSONArray("operations").length());
        assertEquals(todoId,f.operation().getJSONObject("body").getString("id"));assertEquals(1,f.server.mutations.size());
    }

    @Test public void changedRemoteScopeDoesNotRebindCachesOrSendThePreparedIntent()throws Exception{
        Fixture f=new Fixture(true);f.refresh();JSONObject target=JsonUtil.copy(f.core.workspace());JSONArray catalog=JsonUtil.copy(f.view().getJSONArray("templates"));
        f.server.otherScope=true;fails(()->f.features.createTemplate(f.api,"retain at original scope"));JSONObject prepared=f.operation();
        assertFalse(prepared.getBoolean("attempted"));assertEquals("prepared",prepared.getString("status"));assertTrue(f.server.mutations.isEmpty());
        assertTrue(JsonUtil.equal(target,f.core.workspace()));assertTrue(JsonUtil.equal(catalog,f.view().getJSONArray("templates")));
        assertEquals(target.getString("scope_id"),prepared.getJSONObject("target").getString("scope_id"));
    }

    @Test public void absentUploadConsentAllowsReadRefreshButNeverSendsOrDiscardsPreparedWrites()throws Exception{
        Fixture f=new Fixture(false);f.refresh();assertTrue(f.view().getBoolean("templates_known"));int reads=f.server.calls.size();
        fails(()->f.features.createTemplate(f.api,"await explicit consent"));JSONObject op=f.operation();
        assertEquals(reads,f.server.calls.size());assertTrue(f.server.mutations.isEmpty());assertFalse(op.getBoolean("attempted"));assertEquals("prepared",op.getString("status"));
        assertEquals("await explicit consent",op.getJSONObject("body").getString("text"));
        f.features.cancelPrepared(op.getString("id"));assertEquals("cancelled",f.operation().getString("status"));assertTrue(f.server.mutations.isEmpty());
    }

    @Test public void unauthorizedResponsePreservesCachedDataAndOriginalUnattemptedBodyWithoutFallback()throws Exception{
        Fixture f=new Fixture(true);f.refresh();JSONArray cached=JsonUtil.copy(f.view().getJSONArray("templates"));f.server.calls.clear();f.server.readErrorPath="/api/v1/auth/me";f.server.readErrorStatus=401;
        Exception failure=fails(()->f.features.createTemplate(f.api,"preserved input after 401"));assertTrue(failure instanceof ApiClient.ApiException);assertEquals(401,((ApiClient.ApiException)failure).status);
        assertEquals(1,f.server.calls.size());assertEquals("/api/v1/auth/me",f.server.calls.get(0).getString("path"));assertTrue(f.server.mutations.isEmpty());
        JSONObject op=f.operation();assertFalse(op.getBoolean("attempted"));assertEquals("prepared",op.getString("status"));assertEquals("preserved input after 401",op.getJSONObject("body").getString("text"));assertTrue(JsonUtil.equal(cached,f.view().getJSONArray("templates")));
        String wire=op.getString("wire_hash");fails(()->f.features.verifyPending(f.api,op.getString("id")));assertEquals(wire,f.operation().getString("wire_hash"));assertTrue(f.server.mutations.isEmpty());
    }

    @Test public void readWriteAndGetOnlyVerification429AllPersistCooldownAndBlockEveryImmediateRequest()throws Exception{
        for(String stage:new String[]{"auth","catalog","write","verify"}){
            Fixture f=new Fixture(true);f.refresh();
            if("verify".equals(stage))fails(()->f.features.createTemplate(f.api,"unknown before verify throttling"));
            if("write".equals(stage))f.server.mutationStatus=429;
            else {f.server.readErrorPath="catalog".equals(stage)?"/api/v1/todo-templates":"/api/v1/auth/me";f.server.readErrorStatus=429;}
            long begin=System.currentTimeMillis();Exception error;
            if("write".equals(stage))error=fails(()->f.features.createTemplate(f.api,"throttled original"));
            else if("verify".equals(stage)){String id=f.operation().getString("id");error=fails(()->f.features.verifyPending(f.api,id));}
            else error=fails(()->f.features.refresh(f.api,DATE));
            assertTrue(error instanceof ApiClient.ApiException);assertEquals(429,((ApiClient.ApiException)error).status);
            assertTrue(f.view().getLong("retry_at")>=begin+59000);assertTrue(Long.parseLong(f.core.uiState("server_retry_until","0"))>=begin+59000);
            int requests=f.server.calls.size(),writes=f.server.mutations.size();fails(()->f.features.refresh(f.api,DATE));assertEquals(requests,f.server.calls.size());assertEquals(writes,f.server.mutations.size());
            if("write".equals(stage)){JSONObject original=f.operation();assertEquals("uncertain",original.getString("status"));assertTrue(original.getBoolean("attempted"));fails(()->f.features.explicitRetry(f.api,original.getString("id")));assertEquals(requests,f.server.calls.size());assertEquals(original.getString("wire_hash"),f.operation().getString("wire_hash"));}
        }
    }

    @Test public void rawOrIncompleteFeatureReadsNeverActAsAnAuthoritativeCoreSnapshotOrEraseOldCache()throws Exception{
        Fixture f=new Fixture(true);String todo=f.core.create("todo",null,DATE,new JSONObject().put("text","unsynced original task"));f.core.setDraft("original-body-slot","unsent body draft");f.refresh();
        JSONObject coreBefore=withoutFeatureState(f.core.snapshot());JSONArray cached=JsonUtil.copy(f.view().getJSONArray("templates"));
        f.server.includeTemplate=false;f.server.missingDayItems=true;fails(()->f.features.refresh(f.api,DATE));
        assertTrue(JsonUtil.equal(cached,f.view().getJSONArray("templates")));assertTrue(JsonUtil.equal(coreBefore,withoutFeatureState(f.core.snapshot())));
        f.server.missingDayItems=false;f.refresh();assertEquals(0,f.view().getJSONArray("templates").length());assertEquals(0,f.view().getJSONObject("day").getJSONArray("items").length());
        assertTrue(JsonUtil.equal(coreBefore,withoutFeatureState(f.core.snapshot())));assertEquals("unsynced original task",f.core.snapshot().getJSONObject("entities").getJSONObject(todo).getJSONObject("local").getString("text"));assertEquals("unsent body draft",f.core.draft("original-body-slot"));assertTrue(f.server.mutations.isEmpty());
    }

    @Test public void archiveRestoreUseCurrentWebsiteContractAndNeverTouchLocalCatalogOrBusinessCore()throws Exception{
        Fixture f=new Fixture(true);LocalFeatureRepository local=new LocalFeatureRepository(f.core);local.createTemplate("本机独立常用");local.setCompletedMode("hide");
        f.core.create("todo",null,DATE,new JSONObject().put("text","本机原事项"));f.core.setDraft("notes_scope_body","保留碎碎念草稿");
        JSONObject original=withoutFeatureState(f.core.snapshot());f.refresh();assertTrue(f.view().getBoolean("catalog_checked"));assertEquals(0,f.view().getJSONArray("archived_templates").length());
        f.server.successfulArchive=true;f.features.archiveTemplate(f.api,TEMPLATE,1);
        assertEquals(0,f.view().getJSONArray("templates").length());assertEquals(1,f.view().getJSONArray("archived_templates").length());
        JSONObject sent=f.server.mutations.get(0);assertEquals("POST",sent.getString("method"));assertEquals("/api/v1/todo-templates/"+TEMPLATE+"/archive",sent.getString("path"));
        assertEquals(1,sent.getJSONObject("body").length());assertEquals(1,sent.getJSONObject("body").getLong("version"));
        f.features.restoreTemplate(f.api,TEMPLATE,2);assertEquals(1,f.view().getJSONArray("templates").length());assertEquals(0,f.view().getJSONArray("archived_templates").length());
        assertEquals("/api/v1/todo-templates/"+TEMPLATE+"/restore",f.server.mutations.get(1).getString("path"));assertEquals(2,f.server.mutations.get(1).getJSONObject("body").getLong("version"));
        assertTrue(JsonUtil.equal(original,withoutFeatureState(f.core.snapshot())));assertTrue(local.hasExplicitCompletedMode());assertEquals("hide",local.completedMode());
        assertEquals("本机独立常用",local.templates(false).getJSONObject(0).getString("text"));
    }

    @Test public void lostArchiveAndRestoreRepliesReconcileWithGetsWithoutRepeatingWrites()throws Exception{
        for(boolean restore:new boolean[]{false,true}){
            Fixture f=new Fixture(true);f.server.archived=restore;f.refresh();f.server.applyBeforeLoss=true;
            fails(()->{if(restore)f.features.restoreTemplate(f.api,TEMPLATE,1);else f.features.archiveTemplate(f.api,TEMPLATE,1);});
            JSONObject original=f.operation();assertEquals("uncertain",original.getString("status"));assertEquals(1,original.getJSONObject("body").getLong("version"));
            f.reopen();int start=f.server.calls.size();f.features.verifyPending(f.api,original.getString("id"));assertGetsOnly(f.server.calls,start);
            assertEquals("applied",f.operation().getString("status"));assertEquals(1,f.server.mutations.size());assertEquals(original.getString("wire_hash"),f.operation().getString("wire_hash"));
            f.features.explicitRetry(f.api,original.getString("id"));assertEquals(1,f.server.mutations.size());
        }
    }

    @Test public void archiveRetryIsExplicitAndKeepsOriginalIdAndVersion()throws Exception{
        Fixture f=new Fixture(true);f.refresh();fails(()->f.features.archiveTemplate(f.api,TEMPLATE,1));JSONObject original=f.operation();
        int start=f.server.calls.size();fails(()->f.features.archiveTemplate(f.api,TEMPLATE,1));assertEquals(start,f.server.calls.size());
        f.features.verifyPending(f.api,original.getString("id"));assertEquals("not_applied",f.operation().getString("status"));assertEquals(1,f.server.mutations.size());
        f.server.successfulArchive=true;f.features.explicitRetry(f.api,original.getString("id"));assertEquals(2,f.server.mutations.size());
        assertTrue(JsonUtil.equal(f.server.mutations.get(0),f.server.mutations.get(1)));assertEquals(original.getString("wire_hash"),f.operation().getString("wire_hash"));assertEquals("applied",f.operation().getString("status"));
    }

    @Test public void archiveNeverRefreshesFrozenVersionToOverwriteAConcurrentRename()throws Exception{
        Fixture f=new Fixture(true);f.refresh();fails(()->f.features.archiveTemplate(f.api,TEMPLATE,1));JSONObject original=f.operation();
        f.server.templateVersion=2;f.server.templateText="其他位置已改名";f.features.verifyPending(f.api,original.getString("id"));assertEquals("uncertain",f.operation().getString("status"));
        fails(()->f.features.explicitRetry(f.api,original.getString("id")));assertEquals(1,f.server.mutations.size());assertEquals(1,f.operation().getJSONObject("body").getLong("version"));assertEquals(original.getString("wire_hash"),f.operation().getString("wire_hash"));
    }

    @Test public void archiveNeedsBoundUploadConsentAndPreservesOriginalPreparedIntent()throws Exception{
        Fixture f=new Fixture(false);f.refresh();int start=f.server.calls.size();fails(()->f.features.archiveTemplate(f.api,TEMPLATE,1));
        assertEquals(start,f.server.calls.size());assertTrue(f.server.mutations.isEmpty());assertEquals("prepared",f.operation().getString("status"));assertEquals(TEMPLATE,f.operation().getJSONObject("before").getString("id"));
    }

    @Test public void invalidArchiveAcknowledgementStaysUncertainUntilExplicitGetVerification()throws Exception{
        Fixture f=new Fixture(true);f.refresh();f.server.successfulArchive=true;f.server.badArchiveAck=true;
        fails(()->f.features.archiveTemplate(f.api,TEMPLATE,1));JSONObject original=f.operation();assertEquals("uncertain",original.getString("status"));assertEquals(1,f.server.mutations.size());
        int start=f.server.calls.size();f.features.verifyPending(f.api,original.getString("id"));assertGetsOnly(f.server.calls,start);assertEquals("applied",f.operation().getString("status"));assertEquals(1,f.server.mutations.size());
    }

    @Test public void movingOrPartialCatalogReadsPreserveBothListsAndTheirLastVerifiedBoundary()throws Exception{
        for(String bad:new String[]{"missing","overlap","wrongState","window","movement","http"}){
            Fixture f=new Fixture(true);f.refresh();JSONObject before=f.view();
            if("missing".equals(bad))f.server.missingArchiveItems=true;
            if("overlap".equals(bad))f.server.duplicateArchived=true;
            if("wrongState".equals(bad)){f.server.archived=true;f.server.wrongArchiveState=true;}
            if("window".equals(bad))f.server.wrongArchiveWindow=true;
            if("movement".equals(bad))f.server.changeAfterActiveRead=f.server.activeReads+1;
            if("http".equals(bad)){f.server.readErrorPath="/api/v1/todo-templates?archived=1";f.server.readErrorStatus=503;}
            fails(()->f.refresh());JSONObject after=f.view();
            for(String field:new String[]{"templates","archived_templates","preferences","day"})assertEquals(bad+" "+field,JsonUtil.sha256(new JSONObject().put("value",before.get(field))),JsonUtil.sha256(new JSONObject().put("value",after.get(field))));
            assertEquals(before.getString("catalog_hash"),after.getString("catalog_hash"));assertEquals(before.getLong("fetched_at"),after.getLong("fetched_at"));assertTrue(f.server.mutations.isEmpty());
        }
    }

    @Test public void directoryIdentityIsRecheckedAfterBothCompleteRounds()throws Exception{
        Fixture f=new Fixture(true);f.refresh();JSONObject before=f.view();f.server.changeScopeAtIndex=f.server.indexReads+2;
        fails(()->f.refresh());assertTrue(JsonUtil.equal(before.getJSONArray("templates"),f.view().getJSONArray("templates")));assertEquals(before.getString("catalog_hash"),f.view().getString("catalog_hash"));assertTrue(f.server.mutations.isEmpty());
    }

    @Test public void legacyDeleteCannotTreatArchivedOrAbsentRowsAsADeletionReceipt()throws Exception{
        for(boolean absent:new boolean[]{false,true}){
            Fixture f=new Fixture(true);f.refresh();fails(()->f.features.deleteTemplate(f.api,TEMPLATE,1));JSONObject original=f.operation();
            f.server.archived=true;f.server.templateVersion=2;f.server.includeTemplate=!absent;
            int start=f.server.calls.size();f.features.verifyPending(f.api,original.getString("id"));assertGetsOnly(f.server.calls,start);assertEquals("uncertain",f.operation().getString("status"));
            fails(()->f.features.explicitRetry(f.api,original.getString("id")));assertEquals(1,f.server.mutations.size());assertEquals(original.getString("wire_hash"),f.operation().getString("wire_hash"));
        }
    }

    @Test public void unknownCreateCannotTreatArchivedAppearanceOrDisappearanceAsSuccess()throws Exception{
        Fixture f=new Fixture(true);f.refresh();fails(()->f.features.createTemplate(f.api,"新网站常用"));JSONObject original=f.operation();
        f.server.templateId=original.getJSONObject("body").getString("id");f.server.templateText="新网站常用";f.server.templateVersion=2;f.server.archived=true;
        f.features.verifyPending(f.api,original.getString("id"));assertEquals("uncertain",f.operation().getString("status"));
        fails(()->f.features.explicitRetry(f.api,original.getString("id")));assertEquals(1,f.server.mutations.size());
        f.server.includeTemplate=false;f.features.verifyPending(f.api,original.getString("id"));assertEquals("uncertain",f.operation().getString("status"));assertEquals(1,f.server.mutations.size());
        assertEquals(original.getString("wire_hash"),f.operation().getString("wire_hash"));
    }

    private static JSONObject withoutFeatureState(JSONObject source){JSONObject copy=JsonUtil.copy(source);copy.remove("todo_features_v1");return copy;}
    @Test public void scopeOnlyServerRefreshesTemplatesAndRechecksIdentityWithoutLegacyIndex() throws Exception {
        Fixture f=new Fixture(false);
        f.server.lightweight=true;
        f.refresh();
        assertTrue(f.view().getBoolean("templates_known"));
        assertEquals(2,f.server.indexReads);
        assertTrue(f.server.calls.stream().noneMatch(call->call.optString("path").contains("/index")));
        assertTrue(f.server.mutations.isEmpty());
    }

    private static void assertGetsOnly(List<JSONObject> calls,int from)throws Exception{assertTrue(calls.size()>from);for(int i=from;i<calls.size();i++)assertEquals("GET",calls.get(i).getString("method"));}
    private static JSONObject emptyIndex()throws Exception{
        String configured=System.getProperty("preview3.contract");Path path=configured==null?Paths.get("native-app/verification/preview3-api.synthetic.json"):Paths.get(configured);
        if(!Files.isRegularFile(path))path=Paths.get("../verification/preview3-api.synthetic.json");if(!Files.isRegularFile(path))path=Paths.get("../../verification/preview3-api.synthetic.json");
        JSONObject fixture=new JSONObject(new String(Files.readAllBytes(path),StandardCharsets.UTF_8));assertTrue(fixture.getBoolean("synthetic"));assertFalse(fixture.getBoolean("contains_production_data"));
        JSONArray cases=fixture.getJSONArray("cases");for(int i=0;i<cases.length();i++){JSONObject c=cases.getJSONObject(i);if("empty-index-v2".equals(c.getString("name"))){assertEquals(200,c.getInt("status"));return c.getJSONObject("response").getJSONObject("data");}}throw new AssertionError("Missing source-handler synthetic empty index");
    }
    private static final class Fake implements ApiClient.Transport{
        final JSONObject index;
        final List<JSONObject> calls=new ArrayList<>(),mutations=new ArrayList<>();
        long templateVersion=1,preferenceVersion=7;String templateId=TEMPLATE,templateText="Daily routine",completedMode="strike",readErrorPath="";
        boolean offline,otherScope,applyBeforeLoss,includeTemplate=true,missingDayItems,lightweight;int readErrorStatus,mutationStatus;
        boolean archived,successfulArchive,badArchiveAck,missingArchiveItems,duplicateArchived,wrongArchiveState,wrongArchiveWindow;
        int activeReads,indexReads,changeAfterActiveRead=-1,changeScopeAtIndex=-1;
        JSONArray todos=new JSONArray();
        Fake()throws Exception{index=emptyIndex();}
        public ApiClient.Response send(String method,String path,JSONObject body)throws Exception{
            JSONObject call=new JSONObject().put("method",method).put("path",path).put("body",body==null?JSONObject.NULL:JsonUtil.copy(body));calls.add(call);
            if(!"GET".equals(method))mutations.add(call);
            if(offline)throw new IOException("SYNTHETIC offline; no production network");
            if("GET".equals(method)&&path.equals(readErrorPath)&&readErrorStatus>0)return error(readErrorStatus);
            if("GET".equals(method)&&"/api/v1/auth/me".equals(path))return ok(new JSONObject().put("id",ApiClient.PUBLIC_BUSINESS_ID).put("publicBusiness",true));
            if((ApiClient.PREFIX+WorkbenchScope.PATH).equals(path)){
                if(!lightweight)return error(404);
                indexReads++;
                String scope=otherScope||indexReads==changeScopeAtIndex?String.join("",java.util.Collections.nCopies(64,"b")):index.getString("scope_id");
                return ok(new JSONObject().put("complete",true).put("scope_only",true).put("projection","current").put("scope_id",scope));
            }
            if("GET".equals(method)&&"/api/v1/workbench-snapshot/index?version=2".equals(path)){
                if(lightweight)return error(426);
                JSONObject value=JsonUtil.copy(index);indexReads++;if(otherScope||indexReads==changeScopeAtIndex){String scope=String.join("",java.util.Collections.nCopies(64,"b"));value.put("scope_id",scope);String hash=JsonUtil.sha256(new JSONObject().put("snapshot_format",value.get("snapshot_format")).put("scope_id",scope).put("entities",new JSONArray()));value.put("manifest_hash",hash).put("index_hash",hash).put("global_content_hash",JsonUtil.sha256(new JSONObject().put("scope_id",scope).put("entities",new JSONArray())));}return ok(value);
            }
            if("GET".equals(method)&&"/api/v1/todo-templates".equals(path)){
                activeReads++;JSONObject result=new JSONObject().put("today",DATE).put("window_start",LocalDate.parse(DATE).minusDays(29).toString()).put("items",includeTemplate&&!archived?new JSONArray().put(template()):new JSONArray());
                if(activeReads==changeAfterActiveRead)templateVersion++;return ok(result);
            }
            if("GET".equals(method)&&"/api/v1/todo-templates?archived=1".equals(path)){
                String today=wrongArchiveWindow?LocalDate.parse(DATE).plusDays(1).toString():DATE;
                JSONObject result=new JSONObject().put("today",today).put("window_start",LocalDate.parse(today).minusDays(29).toString());
                JSONArray rows=new JSONArray();if(includeTemplate&&(archived||duplicateArchived)){JSONObject t=template();t.put("archived_at",TIME);if(wrongArchiveState)t.remove("archived_at");rows.put(t);}
                if(!missingArchiveItems)result.put("items",rows);return ok(result);
            }
            if("GET".equals(method)&&"/api/v1/todo-preferences".equals(path))return ok(new JSONObject().put("completed_mode",completedMode).put("version",preferenceVersion));
            if("GET".equals(method)&&path.startsWith("/api/v1/todos?date=")){
                JSONObject day=new JSONObject().put("date",path.substring(path.indexOf('=')+1)).put("today",DATE).put("completed_mode",completedMode).put("preferences_version",preferenceVersion);if(!missingDayItems)day.put("items",JsonUtil.copy(todos));return ok(day);
            }
            if(!"GET".equals(method)&&mutationStatus>0)return error(mutationStatus);
            if("POST".equals(method)&&(path.equals("/api/v1/todo-templates/"+TEMPLATE+"/archive")||path.equals("/api/v1/todo-templates/"+TEMPLATE+"/restore"))){
                if(applyBeforeLoss||successfulArchive){archived=path.endsWith("/archive");templateVersion=body.getLong("version")+1;}
                if(successfulArchive){JSONObject ack=template().put("archived_at",archived?TIME:JSONObject.NULL);if(badArchiveAck)ack.put("version",99);return ok(ack);}
                throw new IOException("SYNTHETIC lost archive or restore reply");
            }
            if("DELETE".equals(method)&&path.equals("/api/v1/todo-templates/"+TEMPLATE))throw new IOException("SYNTHETIC lost legacy delete reply");
            if("PATCH".equals(method)&&path.equals("/api/v1/todo-templates/"+TEMPLATE)){
                if(applyBeforeLoss){templateText=body.getString("text");templateVersion=body.getLong("version")+1;}throw new IOException("SYNTHETIC lost rename reply");
            }
            if("POST".equals(method)&&"/api/v1/todos".equals(path)){
                if(applyBeforeLoss)todos=new JSONArray().put(new JSONObject().put("id",body.getString("id")).put("date",body.getString("date")).put("text",body.getString("text"))
                        .put("completed",false).put("version",1).put("created_at",TIME).put("updated_at",TIME).put("deleted_at",JSONObject.NULL)
                        .put("template_id",body.getString("template_id")).put("template_version",templateVersion).put("template_active",true));
                throw new IOException("SYNTHETIC lost dated-todo reply");
            }
            if("POST".equals(method)&&"/api/v1/todo-templates".equals(path))throw new IOException("SYNTHETIC lost create reply");
            throw new AssertionError("Unexpected request or fallback: "+method+" "+path);
        }
        private JSONObject template()throws Exception{JSONObject value=new JSONObject().put("id",templateId).put("text",templateText).put("version",templateVersion).put("created_at",TIME).put("updated_at",TIME).put("completed_days",5).put("habit_status","todo");if(archived)value.put("archived_at",TIME);return value;}
        private static ApiClient.Response ok(JSONObject data)throws Exception{return new ApiClient.Response(200,new JSONObject().put("data",data));}
        private static ApiClient.Response error(int status)throws Exception{return new ApiClient.Response(status,new JSONObject().put("error",new JSONObject().put("code",status==429?"RATE_LIMITED":"DENIED").put("message","SYNTHETIC HTTP "+status)),status==429?60000:0);}
    }
}
