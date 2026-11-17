package xyz.haoduoyu.personal.offline;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;
import static org.junit.Assert.*;

/** Pure Java orchestration: source-handler Golden business reads, synthetic identities and faults. */
public final class LabelSyncEngineTest {
    private static final String LIFE="note-entry:00000000-0000-4000-8000-000000000020";
    private static final String WORK="note-entry:00000000-0000-4000-8000-000000000021";
    private static final class Memory implements LocalRepository.Store {
        JSONObject saved;
        public JSONObject read(){return JsonUtil.copy(saved);}
        public void write(JSONObject value){saved=JsonUtil.copy(value);}
    }
    private interface Work { void run() throws Exception; }
    private static void fails(Work work)throws Exception{try{work.run();fail("Expected a preserved failed/unknown operation");}catch(IOException expected){}}
    private static JSONObject fixture()throws Exception{
        String configured=System.getProperty("preview3.contract");Path p=configured==null?Paths.get("native-app/verification/preview3-api.synthetic.json"):Paths.get(configured);
        if(!Files.isRegularFile(p))p=Paths.get("../verification/preview3-api.synthetic.json");if(!Files.isRegularFile(p))p=Paths.get("../../verification/preview3-api.synthetic.json");
        JSONObject value=new JSONObject(new String(Files.readAllBytes(p),StandardCharsets.UTF_8));assertTrue(value.getBoolean("synthetic"));assertFalse(value.getBoolean("contains_production_data"));return value;
    }
    private static JSONObject sample(String name)throws Exception{JSONArray cases=fixture().getJSONArray("cases");for(int i=0;i<cases.length();i++){JSONObject c=cases.getJSONObject(i);if(name.equals(c.getString("name"))){assertEquals(200,c.getInt("status"));return c.getJSONObject("response").getJSONObject("data");}}throw new AssertionError(name);}
    private static JSONObject raw(String category)throws Exception{return sample(category+"-v3-list").getJSONArray("entries").getJSONObject(0);}
    private static JSONObject canonical(String category)throws Exception{return sample("v2-shadow-cannot-represent-v3-labels").getJSONObject("data").getJSONArray(category+"_notes").getJSONObject(0);}
    private static String scope()throws Exception{return sample("index-before-archive").getString("scope_id");}
    private static LocalRepository core(boolean consent)throws Exception{
        LocalRepository result=new LocalRepository(new Memory());String scope=scope();result.discoverPublicTarget(ApiClient.ORIGIN,scope);
        if(consent)result.consentPublicUpload(ApiClient.ORIGIN,scope);
        JSONObject manifest=sample("v2-shadow-cannot-represent-v3-labels"),data=manifest.getJSONObject("data");
        JSONArray rows=new JSONArray();
        for(String collection:JsonUtil.keys(data)){JSONArray records=data.getJSONArray(collection);for(int i=0;i<records.length();i++)rows.put(records.getJSONObject(i));}
        result.applyRemote(result.workspace().getString("account_id"),scope,rows,manifest);
        result.mutateLabelState(s->s.put("wanted_date","2026-11-04"));return result;
    }
    private static JSONObject onlyOperation(LabelRepository labels)throws Exception{JSONArray operations=labels.snapshot().getJSONArray("operations");assertEquals(1,operations.length());return operations.getJSONObject(0);}
    private static final class Fake implements ApiClient.Transport {
        final List<JSONObject> calls=new ArrayList<>(),posts=new ArrayList<>();
        int indexes,registryGets,scopeReads,noteReads;
        Work onWriteIndex;
        boolean changeIndex,differentScope,scopeChangesDuringRegistry,lostFirstReply;
        boolean lightweight,changeLabelsAfterFirstRead;
        int authStatus,registryStatus,postStatus;
        public ApiClient.Response send(String method,String path,JSONObject body){throw new AssertionError("Every request must use the four-argument protocol-aware transport");}
        public ApiClient.Response send(String method,String path,JSONObject body,JSONObject headers)throws Exception{
            assertNotNull(headers);calls.add(new JSONObject().put("method",method).put("path",path).put("body",body==null?JSONObject.NULL:JsonUtil.copy(body)).put("headers",JsonUtil.copy(headers)));
            if(path.startsWith("/api/v1/note-entries/")){assertEquals("3",headers.getString("X-Note-Labels-Version"));assertEquals("1",headers.getString("X-Note-Labels-Archive"));assertEquals(2,headers.length());}else assertEquals(0,headers.length());
            if("GET".equals(method)&&"/api/v1/auth/me".equals(path))return authStatus>0?error(authStatus):ok(new JSONObject().put("id",ApiClient.PUBLIC_BUSINESS_ID).put("publicBusiness",true));
            if((ApiClient.PREFIX+WorkbenchScope.PATH).equals(path)){
                scopeReads++;
                if(!lightweight)return error(404);
                if(scopeReads==4&&onWriteIndex!=null)onWriteIndex.run();
                String id=differentScope||scopeChangesDuringRegistry&&scopeReads>=2
                        ?String.join("",java.util.Collections.nCopies(64,"b")):scope();
                return ok(new JSONObject().put("complete",true).put("scope_only",true).put("projection","current").put("scope_id",id));
            }
            if("GET".equals(method)&&"/api/v1/workbench-snapshot/index?version=2".equals(path)){
                if(lightweight)return error(426);
                indexes++;JSONObject value=sample(changeIndex&&indexes>=2?"index-after-label-only-edit":"index-before-archive");
                if(indexes==4&&onWriteIndex!=null)onWriteIndex.run();
                if(differentScope||scopeChangesDuringRegistry&&indexes>=2){value.put("scope_id",String.join("",java.util.Collections.nCopies(64,"b")));String hash=JsonUtil.sha256(new JSONObject().put("snapshot_format",value.get("snapshot_format")).put("scope_id",value.get("scope_id")).put("entities",value.get("entities")));value.put("index_hash",hash).put("manifest_hash",hash);}return ok(value);
            }
            if("GET".equals(method)&&"/api/v1/note-entries/labels".equals(path)){registryGets++;return registryStatus>0?error(registryStatus):ok(sample(posts.isEmpty()?"registry-initial":"registry-with-archives"));}
            if("GET".equals(method)&&path.equals("/api/v1/note-entries/"+LIFE.substring("note-entry:".length()))){
                JSONObject note=raw("life");
                if(++noteReads>1&&changeLabelsAfterFirstRead)note.put("labels",new JSONArray().put("生活"));
                return ok(note);
            }
            if("GET".equals(method)&&path.equals("/api/v1/note-entries/"+WORK.substring("note-entry:".length())))return ok(raw("work"));
            if("POST".equals(method)&&"/api/v1/note-entries/labels".equals(path)){
                assertNotNull(body);posts.add(new JSONObject().put("body",JsonUtil.copy(body)).put("headers",JsonUtil.copy(headers)).put("method",method).put("path",path));
                if(lostFirstReply&&posts.size()==1)throw new IOException("SYNTHETIC lost reply after server may have committed");
                if(postStatus>0)return error(postStatus);
                if(!body.has("action")){assertEquals("café",body.getString("name"));return ok(sample("registry-create-nfc"));}
                throw new AssertionError("Permanent action must remain uncertain in this fixture");
            }
            throw new AssertionError("Unexpected request / fallback / external route: "+method+" "+path);
        }
        private static ApiClient.Response ok(JSONObject value)throws Exception{return new ApiClient.Response(200,new JSONObject().put("data",value));}
        private static ApiClient.Response error(int code)throws Exception{return new ApiClient.Response(code,new JSONObject().put("error",new JSONObject().put("code",code==429?"RATE_LIMITED":"FORBIDDEN").put("message","SYNTHETIC HTTP "+code)),code==429?60000:0);}
    }

    @Test public void verifiedScopeAndExplicitConsentGateWritesWithoutPreventingReadHydration()throws Exception{
        LocalRepository core=core(false);LabelRepository labels=new LabelRepository(core);String id=labels.enqueueCreate("cafe\u0301");Fake server=new Fake();
        LabelSyncEngine.Result result=new LabelSyncEngine(core,new ApiClient(server)).run();assertEquals(2,result.hydrated);assertEquals(0,result.committed);assertEquals(0,server.posts.size());assertEquals(id,onlyOperation(labels).getString("id"));assertFalse(onlyOperation(labels).getBoolean("attempted"));assertFalse(onlyOperation(labels).has("wire"));
        core.consentPublicUpload(ApiClient.ORIGIN,scope());String before=core.snapshot().toString();server.differentScope=true;fails(()->new LabelSyncEngine(core,new ApiClient(server)).run());assertEquals(0,server.posts.size());assertEquals(before,core.snapshot().toString());
        LocalRepository other=core(false);LabelRepository isolated=new LabelRepository(other);Fake changedDuringCatalog=new Fake();changedDuringCatalog.scopeChangesDuringRegistry=true;
        fails(()->new LabelSyncEngine(other,new ApiClient(changedDuringCatalog)).run());assertFalse(isolated.registry().getBoolean("known"));assertFalse(isolated.labelsForNote(LIFE).getBoolean("known"));assertEquals(0,changedDuringCatalog.posts.size());assertEquals(1,changedDuringCatalog.registryGets);
    }
    @Test public void fullV3GetHydratesBothCategoriesWithHeadersAndPreservesCanonicalBodies()throws Exception{
        LocalRepository core=core(false);JSONObject before=core.snapshot().getJSONObject("entities");Fake server=new Fake();LabelSyncEngine.Result result=new LabelSyncEngine(core,new ApiClient(server)).run();LabelRepository labels=new LabelRepository(core);
        assertEquals(2,result.hydrated);assertFalse(result.more);assertTrue(labels.registry().getBoolean("known"));assertTrue(labels.labelsForNote(LIFE).getBoolean("known"));assertEquals(raw("life").getJSONArray("labels").toString(),labels.labelsForNote(LIFE).getJSONArray("labels").toString());assertEquals(raw("work").getJSONArray("labels").toString(),labels.labelsForNote(WORK).getJSONArray("labels").toString());assertEquals(before.toString(),core.snapshot().getJSONObject("entities").toString());assertEquals(3,server.indexes);assertEquals(0,server.posts.size());
    }
    @Test public void changedIndexRejectsNewLabelSetsWhileKeepingPriorCompleteCache()throws Exception{
        LocalRepository core=core(false);LabelRepository labels=new LabelRepository(core);labels.cacheEntry(scope(),WORK,canonical("work"),raw("work"));String workBefore=labels.labelsForNote(WORK).toString();Fake server=new Fake();server.changeIndex=true;
        fails(()->new LabelSyncEngine(core,new ApiClient(server)).run());assertFalse(labels.labelsForNote(LIFE).getBoolean("known"));assertEquals(workBefore,labels.labelsForNote(WORK).toString());assertEquals(0,server.posts.size());assertEquals(3,server.indexes);
    }
    @Test public void registryCreateReplaysOnlyTheExactPersistedIdBodyAndHeadersAfterUnknownTransport()throws Exception{
        LocalRepository core=core(true);LabelRepository labels=new LabelRepository(core);String id=labels.enqueueCreate("cafe\u0301");Fake server=new Fake();server.lostFirstReply=true;
        fails(()->new LabelSyncEngine(core,new ApiClient(server)).run());JSONObject frozen=onlyOperation(labels).getJSONObject("wire");assertEquals(id,frozen.getJSONObject("body").getString("save_id"));assertTrue(onlyOperation(labels).getBoolean("attempted"));
        LabelSyncEngine.Result result=new LabelSyncEngine(core,new ApiClient(server)).run();assertEquals(1,result.committed);assertEquals(2,server.posts.size());assertEquals(server.posts.get(0).toString(),server.posts.get(1).toString());assertEquals(frozen.getJSONObject("body").toString(),server.posts.get(1).getJSONObject("body").toString());assertEquals(0,labels.snapshot().getJSONArray("operations").length());assertEquals(1,labels.snapshot().getJSONArray("receipts").length());
    }
    @Test public void permanentDeleteWithUnknownResultIsNeverAutomaticallyAttemptedTwice()throws Exception{
        LocalRepository core=core(true);LabelRepository labels=new LabelRepository(core);String id=labels.enqueueConfirmed("delete","合成标签A",System.currentTimeMillis());JSONObject before=core.snapshot().getJSONObject("entities");Fake server=new Fake();server.lostFirstReply=true;
        fails(()->new LabelSyncEngine(core,new ApiClient(server)).run());JSONObject pending=onlyOperation(labels);assertEquals("uncertain",pending.getString("status"));assertTrue(pending.getBoolean("attempted"));assertEquals(id,pending.getJSONObject("wire").getJSONObject("body").getString("save_id"));assertEquals("delete",pending.getJSONObject("wire").getJSONObject("body").getString("action"));
        LabelSyncEngine.Result second=new LabelSyncEngine(core,new ApiClient(server)).run();assertEquals(0,second.committed);assertEquals(1,server.posts.size());assertEquals(pending.getJSONObject("wire").toString(),onlyOperation(labels).getJSONObject("wire").toString());assertEquals(before.toString(),core.snapshot().getJSONObject("entities").toString());
    }
    @Test public void uploadPausedDuringIndexReadLeavesPermanentActionUnsentAndEligible()throws Exception{
        LocalRepository core=core(true);
        LabelRepository labels=new LabelRepository(core);
        String id=labels.enqueueConfirmed("delete","合成标签A",System.currentTimeMillis());
        String before=onlyOperation(labels).toString();
        Fake server=new Fake();
        server.onWriteIndex=core::pausePublicUpload;

        LabelSyncEngine.Result result=new LabelSyncEngine(core,new ApiClient(server)).run();

        assertEquals(4,server.indexes);
        assertFalse(core.publicUploadAllowed(ApiClient.ORIGIN,scope()));
        assertEquals(0,result.committed);
        assertTrue(server.posts.isEmpty());
        assertEquals(before,onlyOperation(labels).toString());
        core.consentPublicUpload(ApiClient.ORIGIN,scope());
        assertEquals(id,labels.nextOperation(System.currentTimeMillis()).getString("id"));
    }
    @Test public void write429PersistsRetryAfterAndBlocksEveryRequestOnNextRun()throws Exception{
        LocalRepository core=core(true);LabelRepository labels=new LabelRepository(core);labels.enqueueCreate("café");Fake server=new Fake();server.postStatus=429;long begin=System.currentTimeMillis();
        try{new LabelSyncEngine(core,new ApiClient(server)).run();fail();}catch(ApiClient.ApiException expected){assertEquals(429,expected.status);assertEquals(60000,expected.retryAfterMillis);}
        assertTrue(Long.parseLong(core.uiState("server_retry_until","0"))>=begin+60000);int requests=server.calls.size();fails(()->new LabelSyncEngine(core,new ApiClient(server)).run());assertEquals(requests,server.calls.size());assertEquals(1,server.posts.size());assertEquals(1,labels.snapshot().getJSONArray("operations").length());
    }
    @Test public void read429AlsoPersistsRetryAfterAndBlocksTheNextReadBatch()throws Exception{
        LocalRepository core=core(false);Fake server=new Fake();server.registryStatus=429;long begin=System.currentTimeMillis();
        try{new LabelSyncEngine(core,new ApiClient(server)).run();fail();}catch(ApiClient.ApiException expected){assertEquals(429,expected.status);}
        assertTrue("Read throttling must be respected before retrying registry or details",Long.parseLong(core.uiState("server_retry_until","0"))>=begin+60000);int requests=server.calls.size();fails(()->new LabelSyncEngine(core,new ApiClient(server)).run());assertEquals(requests,server.calls.size());assertEquals(0,server.posts.size());
    }
    @Test public void unauthorizedAuthOrRegistryNeverFallsBackOrUploadsOrDropsTheOriginalOperation()throws Exception{
        for(boolean auth:new boolean[]{true,false}){LocalRepository core=core(true);LabelRepository labels=new LabelRepository(core);labels.enqueueCreate("café");Fake server=new Fake();if(auth)server.authStatus=401;else server.registryStatus=401;String before=onlyOperation(labels).toString();
            try{new LabelSyncEngine(core,new ApiClient(server)).run();fail();}catch(ApiClient.ApiException expected){assertEquals(401,expected.status);}
            assertEquals(before,onlyOperation(labels).toString());assertEquals(0,server.posts.size());assertEquals(auth?1:4,server.calls.size());assertFalse(labels.registry().getBoolean("known"));assertFalse(labels.labelsForNote(LIFE).getBoolean("known"));}
    }

    @Test public void scopeOnlyServerHydratesAndWritesWithoutRequestingRetiredIndex() throws Exception {
        LocalRepository core=core(true);LabelRepository labels=new LabelRepository(core);
        labels.enqueueCreate("café");
        Fake server=new Fake();server.lightweight=true;
        LabelSyncEngine.Result result=new LabelSyncEngine(core,new ApiClient(server)).run();
        assertEquals(2,result.hydrated);assertEquals(1,result.committed);assertEquals(2,server.noteReads);
        assertTrue(labels.labelsForNote(LIFE).getBoolean("known"));
        assertTrue(server.calls.stream().noneMatch(call->call.optString("path").contains("/index")));
    }

    @Test public void relevantNoteChangeBetweenLightweightReadsKeepsOriginalLabelsUnknown() throws Exception {
        LocalRepository core=core(false);Fake server=new Fake();server.lightweight=true;server.changeLabelsAfterFirstRead=true;
        fails(()->new LabelSyncEngine(core,new ApiClient(server)).run());
        LabelRepository labels=new LabelRepository(core);
        assertFalse(labels.labelsForNote(LIFE).getBoolean("known"));
        assertFalse(labels.labelsForNote(WORK).getBoolean("known"));
        assertTrue(server.posts.isEmpty());
    }
}
