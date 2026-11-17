package xyz.haoduoyu.personal.modules;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;
import xyz.haoduoyu.personal.offline.JsonUtil;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Collections;
import static org.junit.Assert.*;

public final class NotesHistoryReaderTest {
    private static final class LocalStore implements xyz.haoduoyu.personal.offline.LocalRepository.Store {
        String raw;public JSONObject read()throws Exception{return raw==null?null:new JSONObject(raw);}
        public void write(JSONObject state){raw=state.toString();}
    }
    private static JSONObject firstLocal(JSONObject month)throws Exception{return month.getJSONArray("days").getJSONObject(0).getJSONArray("items").getJSONObject(0);}
    @Test public void malformedUnclassifiableLocalNoteDatesNeverProduceACompleteEmptyMonth()throws Exception{
        LocalStore store=new LocalStore();xyz.haoduoyu.personal.offline.LocalRepository repo=new xyz.haoduoyu.personal.offline.LocalRepository(store);
        String key=repo.create("note_entry","life","2026-11-04",new JSONObject().put("text","不可悄悄丢掉的记录"));String before=store.raw;
        for(Object date:new Object[]{"unclassified","2026-10-40",JSONObject.NULL}){
            JSONObject snapshot=repo.snapshot();snapshot.getJSONObject("entities").getJSONObject(key).getJSONObject("local").put("date",date);
            assertThrows(Exception.class,()->LocalNotesHistoryReader.project(snapshot,"2026-11"));assertEquals(before,store.raw);
        }
    }

    @Test public void localMonthIncludesUnsyncedEditsAndBothCategoriesWithoutChangingOwnerOrQueue()throws Exception{
        LocalStore store=new LocalStore();xyz.haoduoyu.personal.offline.LocalRepository repo=new xyz.haoduoyu.personal.offline.LocalRepository(store);
        String body="第一行  保留空格\n第二行🙂\n第三行";
        String key=repo.create("note_entry","life","2026-11-04",new JSONObject().put("text",body).put("labels",new JSONArray().put("旅行")));
        repo.create("note_entry","work","2026-11-05",new JSONObject().put("text","本机工作记录").put("labels",new JSONArray().put("工作")));
        repo.create("note_entry","life","2026-10-31",new JSONObject().put("text","other month"));
        String deleted=repo.create("note_entry","life","2026-11-06",new JSONObject().put("text","trash"));repo.remove(deleted);
        String before=repo.snapshot().toString();ModuleData data=LocalNotesHistoryReader.read(repo,"2026-11");
        assertTrue(data.complete);assertTrue(data.payload.getBoolean("local_only"));assertEquals(LocalNotesHistoryReader.FORMAT,data.payload.getString("format"));assertEquals(2,data.payload.getJSONArray("days").length());
        JSONObject row=firstLocal(data.payload);assertEquals(key,row.getString("entity_id"));assertEquals(body,row.getString("text"));assertTrue(row.getBoolean("local_unsynced"));assertTrue(row.getBoolean("labels_known"));assertEquals("旅行",row.getJSONArray("labels").getString(0));
        assertEquals(before,repo.snapshot().toString());assertEquals(before,new xyz.haoduoyu.personal.offline.LocalRepository(store).snapshot().toString());
    }
    @Test public void localMonthEmptyFreshDatabaseNeedsNeitherServerScopeNorCache()throws Exception{
        LocalStore store=new LocalStore();xyz.haoduoyu.personal.offline.LocalRepository repo=new xyz.haoduoyu.personal.offline.LocalRepository(store);
        String before=store.raw;JSONObject value=LocalNotesHistoryReader.read(repo,"2026-11").payload;assertEquals(0,value.getJSONArray("days").length());assertEquals(before,store.raw);assertTrue(repo.workspace().length()==0);
    }
    @Test public void localHistoryKeepsUnknownLabelsDistinctFromExplicitEmptyChoice()throws Exception{
        LocalStore store=new LocalStore();xyz.haoduoyu.personal.offline.LocalRepository repo=new xyz.haoduoyu.personal.offline.LocalRepository(store);
        String id="11111111-1111-4111-8111-111111111111",unknown="note-entry:"+id;
        JSONObject remote=new JSONObject().put("entity_id",unknown).put("source_id",id).put("source","note_entry").put("entity_type","life_note")
                .put("category","life").put("date","2026-11-04").put("text","unknown tags").put("version",1).put("change_seq",1)
                .put("created_at","2026-11-04T08:00:00Z").put("updated_at","2026-11-04T08:00:00Z").put("deleted_at",JSONObject.NULL);
        remote.put("content_hash",JsonUtil.sha256(remote));
        repo.applyRemote("synthetic-unknown-labels","synthetic-label-scope",new JSONArray().put(remote),
                new JSONObject().put("complete",true).put("scope_id","synthetic-label-scope").put("snapshot_format","haoduoyu-workbench-snapshot-v2"));
        assertNotNull(repo.confirmed(unknown));assertEquals(1,repo.confirmed(unknown).getLong("version"));
        JSONObject value=LocalNotesHistoryReader.read(repo,"2026-11").payload;assertFalse(firstLocal(value).getBoolean("labels_known"));assertEquals(0,firstLocal(value).getJSONArray("labels").length());
        repo.editNoteWithLabels(unknown,"explicit empty",new JSONArray());value=LocalNotesHistoryReader.read(repo,"2026-11").payload;assertTrue(firstLocal(value).getBoolean("labels_known"));assertEquals(0,firstLocal(value).getJSONArray("labels").length());
        for(String category:new String[]{"life","work"}){
            LocalStore pristineStore=new LocalStore();xyz.haoduoyu.personal.offline.LocalRepository pristine=new xyz.haoduoyu.personal.offline.LocalRepository(pristineStore);
            pristine.create("note_entry",category,"2026-11-04",new JSONObject().put("text","unattempted local note"));String before=pristineStore.raw;
            JSONObject projected=firstLocal(LocalNotesHistoryReader.read(pristine,"2026-11").payload);
            assertTrue(projected.getBoolean("labels_known"));assertEquals(new JSONArray().put("work".equals(category)?"工作":"生活").toString(),projected.getJSONArray("labels").toString());
            assertEquals(before,pristineStore.raw);
        }
    }
    @Test public void localProjectionAndNavigationHintsAreDetachedAndNeverGainEditAuthority()throws Exception{
        LocalStore store=new LocalStore();xyz.haoduoyu.personal.offline.LocalRepository repo=new xyz.haoduoyu.personal.offline.LocalRepository(store);
        String key=repo.create("note_entry","work","2026-11-04",new JSONObject().put("text","original").put("labels",new JSONArray()));String before=store.raw;
        JSONObject value=LocalNotesHistoryReader.read(repo,"2026-11").payload,row=firstLocal(value);assertEquals(key.substring(11),NotesHistoryReader.sourceId(row,"2026-11-04"));assertFalse(row.has("version"));assertFalse(row.has("can_edit"));
        row.put("text","detached only");assertEquals(before,store.raw);assertEquals("original",firstLocal(LocalNotesHistoryReader.read(repo,"2026-11").payload).getString("text"));
    }
    @Test public void localProjectionRejectsRemoteSubstitutionMalformedLabelsAndPartialClaims()throws Exception{
        LocalStore store=new LocalStore();xyz.haoduoyu.personal.offline.LocalRepository repo=new xyz.haoduoyu.personal.offline.LocalRepository(store);repo.create("note_entry","life","2026-11-04",new JSONObject().put("text","body").put("labels",new JSONArray()));JSONObject value=LocalNotesHistoryReader.read(repo,"2026-11").payload;
        try{LocalNotesHistoryReader.validate(JsonUtil.copy(value).put("format","haoduoyu-note-month-v1"),"2026-11");fail();}catch(java.io.IOException expected){}
        try{LocalNotesHistoryReader.validate(JsonUtil.copy(value).put("complete",false),"2026-11");fail();}catch(java.io.IOException expected){}
        JSONObject bad=JsonUtil.copy(value);firstLocal(bad).put("labels_known",false).put("labels",new JSONArray().put("不能伪造"));try{LocalNotesHistoryReader.validate(bad,"2026-11");fail();}catch(java.io.IOException expected){}
    }
    @Test public void localHistoryPreservesLegacySourceAndItsImmutableCategoryLabel()throws Exception{
        JSONObject source=golden();JSONObject legacy=new JSONObject().put("entity_id","legacy-work:2026-11-03").put("source","legacy_daily_note").put("category","work").put("date","2026-11-03").put("text","旧记录\n原文").put("created_at",JSONObject.NULL).put("updated_at","2026-11-03T00:00:00Z").put("deleted_at",JSONObject.NULL);
        JSONObject snapshot=new JSONObject().put("entities",new JSONObject().put("legacy-work:2026-11-03",new JSONObject().put("local",legacy).put("dirty",false)));
        JSONObject row=firstLocal(LocalNotesHistoryReader.project(snapshot,"2026-11"));assertEquals("旧记录\n原文",row.getString("text"));assertTrue(row.isNull("created_at"));assertEquals("工作",row.getJSONArray("labels").getString(0));assertEquals("2026-11-03",NotesHistoryReader.sourceId(row,"2026-11-03"));
    }

    public static JSONObject golden()throws Exception{
        String configured=System.getProperty("preview3.contract");Path p=configured==null?Paths.get("native-app/verification/preview3-api.synthetic.json"):Paths.get(configured);if(!Files.isRegularFile(p))p=Paths.get("../verification/preview3-api.synthetic.json");if(!Files.isRegularFile(p))p=Paths.get("../../verification/preview3-api.synthetic.json");
        JSONObject fixture=new JSONObject(new String(Files.readAllBytes(p),StandardCharsets.UTF_8));assertTrue(fixture.getBoolean("synthetic"));assertFalse(fixture.getBoolean("contains_production_data"));JSONArray cases=fixture.getJSONArray("cases");for(int i=0;i<cases.length();i++){JSONObject c=cases.getJSONObject(i);if("note-v3-month".equals(c.getString("name")))return c.getJSONObject("response").getJSONObject("data");}throw new AssertionError("Missing actual month Golden");
    }
    static final class Fake implements ModuleApi {
        JSONObject value;int requests;String path;JSONObject headers;
        Fake(JSONObject value){this.value=value;}
        public JSONObject object(String path){throw new AssertionError("Month must explicitly request label protocol 3");}
        public JSONObject object(String path,JSONObject headers){requests++;this.path=path;this.headers=JsonUtil.copy(headers);return value;}
        public JSONArray array(String path){throw new AssertionError("No per-day or page-by-page month fetches");}
    }
    @Test public void actualGoldenUsesOneV3GetAndPreservesAllOriginalFields()throws Exception{
        JSONObject raw=golden();String original=raw.toString();Fake api=new Fake(raw);ModuleData result=NotesHistoryReader.read(api,"2026-11");assertTrue(result.complete);assertEquals(1,api.requests);assertEquals("/api/v1/note-entries/month?month=2026-11",api.path);assertEquals("3",api.headers.getString("X-Note-Labels-Version"));assertEquals("1",api.headers.getString("X-Note-Labels-Archive"));assertEquals(original,result.payload.toString());assertEquals(original,raw.toString());
        JSONObject item=result.payload.getJSONArray("days").getJSONObject(0).getJSONArray("items").getJSONObject(0);assertFalse(item.has("version"));assertFalse(item.has("content_hash"));assertFalse(item.has("can_edit"));item.put("text","only detached copy");assertEquals(original,raw.toString());
    }
    @Test public void partialDuplicateForeignMonthBadLabelsAndBudgetsNeverBecomeComplete()throws Exception{
        JSONObject raw=golden();JSONObject partial=JsonUtil.copy(raw).put("complete",false);reject(partial);reject(JsonUtil.copy(raw).put("labels_version",2));reject(JsonUtil.copy(raw).put("month","2026-10"));
        JSONObject duplicate=JsonUtil.copy(raw);JSONArray days=duplicate.getJSONArray("days");days.put(JsonUtil.copy(days.getJSONObject(0)));reject(duplicate);
        JSONObject duplicateId=JsonUtil.copy(raw);JSONArray items=duplicateId.getJSONArray("days").getJSONObject(0).getJSONArray("items");items.put(JsonUtil.copy(items.getJSONObject(0)));reject(duplicateId);
        JSONObject missingLabels=JsonUtil.copy(raw);missingLabels.getJSONArray("days").getJSONObject(0).getJSONArray("items").getJSONObject(0).remove("labels");reject(missingLabels);
        JSONObject wrongDay=JsonUtil.copy(raw);wrongDay.getJSONArray("days").getJSONObject(0).put("date","2026-11-31");reject(wrongDay);
        JSONObject giant=JsonUtil.copy(raw);giant.getJSONArray("days").getJSONObject(0).getJSONArray("items").getJSONObject(0).put("text",String.join("",Collections.nCopies(1048577,"x")));reject(giant);
        JSONObject many=JsonUtil.copy(raw);JSONArray manyItems=new JSONArray();JSONObject sample=raw.getJSONArray("days").getJSONObject(0).getJSONArray("items").getJSONObject(0);for(int i=0;i<2001;i++)manyItems.put(JsonUtil.copy(sample).put("text","x").put("entity_id",String.format("note-entry:00000000-0000-4000-8000-%012d",i)));many.getJSONArray("days").getJSONObject(0).put("items",manyItems);reject(many);
        for(String invalid:new String[]{"0000-01","2026-13","2026-1","2026-11&category=work"}){Fake api=new Fake(raw);try{NotesHistoryReader.read(api,invalid);fail();}catch(IllegalArgumentException expected){}assertEquals(0,api.requests);}
    }
    @Test public void legacyAndEntryRemainSeparateAndNavigationNeverInventsVersionOrCreationTime()throws Exception{
        JSONObject raw=golden(),day=raw.getJSONArray("days").getJSONObject(0);JSONArray items=day.getJSONArray("items");JSONObject entry=items.getJSONObject(0);int initial=items.length();String category=entry.getString("category"),date=day.getString("date");JSONObject legacy=new JSONObject().put("entity_id","legacy-"+category+":"+date).put("source","legacy_daily_note").put("category",category).put("labels",new JSONArray().put("life".equals(category)?"生活":"工作")).put("text",entry.getString("text")).put("created_at",JSONObject.NULL).put("updated_at",entry.getString("updated_at"));items.put(legacy);
        JSONObject checked=NotesHistoryReader.validate(raw,"2026-11");assertEquals(initial+1,checked.getJSONArray("days").getJSONObject(0).getJSONArray("items").length());assertTrue(checked.getJSONArray("days").getJSONObject(0).getJSONArray("items").getJSONObject(initial).isNull("created_at"));assertEquals(date,NotesHistoryReader.sourceId(legacy,date));assertEquals(entry.getString("entity_id").substring(11),NotesHistoryReader.sourceId(entry,date));assertFalse(legacy.has("version"));
        JSONObject forged=JsonUtil.copy(raw);forged.getJSONArray("days").getJSONObject(0).getJSONArray("items").getJSONObject(initial).put("created_at",entry.getString("created_at"));reject(forged);
    }
    private static void reject(JSONObject raw)throws Exception{try{NotesHistoryReader.read(new Fake(raw),"2026-11");fail("Malformed/partial month must fail without replacing a complete cache");}catch(IOException expected){}}
}
