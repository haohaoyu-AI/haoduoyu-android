package xyz.haoduoyu.personal.offline;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import static org.junit.Assert.*;

/** Real repository -> frozen v1 file -> isolated inspection, using synthetic memory only.
 * No OfflineRuntime, transport, device, account, import, or production file is involved. */
public final class NativeBackupRoundTripTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();
    private static final String DATE = "2026-11-08", TIME = "2026-11-08T12:34:56Z";

    private static final class MemoryStore implements LocalRepository.Store {
        String persisted;
        int writes;
        @Override public JSONObject read() throws Exception { return persisted == null ? null : new JSONObject(persisted); }
        @Override public void write(JSONObject state) { persisted = state.toString(); writes++; }
    }
    private static final class Fixture {
        final MemoryStore store = new MemoryStore();
        final LocalRepository repository;
        Fixture() throws Exception { repository = new LocalRepository(store); }
    }
    private static final class Frozen {
        final File directory;
        final String token, persisted;
        final int writes;
        final JSONObject state;
        final byte[] bytes;
        Frozen(File directory, String token, Fixture fixture, JSONObject state, byte[] bytes) {
            this.directory=directory;this.token=token;this.persisted=fixture.store.persisted;
            this.writes=fixture.store.writes;this.state=state;this.bytes=bytes;
        }
    }

    private Frozen export(Fixture fixture) throws Exception {
        JSONObject before=fixture.repository.snapshot();String disk=fixture.store.persisted;int writes=fixture.store.writes;
        File directory=temporary.newFolder();String token=NativeBackupExportFile.stage(directory,before,TIME);
        byte[] bytes=NativeBackupExportFile.read(directory,token);
        JSONObject backup=new JSONObject(new String(bytes,StandardCharsets.UTF_8));
        assertEquals(4,backup.length());assertEquals("haoduoyu-native-backup",backup.getString("format"));
        assertEquals(1,backup.getInt("version"));assertEquals(TIME,backup.getString("exported_at"));assertFalse(backup.has("sha256"));
        assertTrue("Export must preserve the entire state, including unknown fields",JsonUtil.equal(before,backup.getJSONObject("state")));
        assertEquals(writes,fixture.store.writes);assertEquals(disk,fixture.store.persisted);assertTrue(JsonUtil.equal(before,fixture.repository.snapshot()));
        return new Frozen(directory,token,fixture,before,bytes);
    }
    private static void unchanged(Fixture fixture,Frozen frozen) throws Exception {
        assertEquals("Inspection may not save the repository",frozen.writes,fixture.store.writes);
        assertEquals(frozen.persisted,fixture.store.persisted);assertTrue(JsonUtil.equal(frozen.state,fixture.repository.snapshot()));
        assertArrayEquals("Inspection may not edit or truncate the backup",frozen.bytes,NativeBackupExportFile.read(frozen.directory,frozen.token));
    }
    private static NativeBackupInspection inspect(Fixture fixture,Frozen frozen) throws Exception {
        NativeBackupInspection result=NativeBackupInspection.inspect(frozen.bytes);
        assertEquals(frozen.state.getJSONObject("entities").length(),result.entityCount);
        assertEquals(frozen.state.getJSONObject("drafts").length(),result.draftCount);
        assertEquals(frozen.state.getJSONArray("operations").length(),result.operationCount);
        assertEquals(frozen.state.getJSONArray("conflicts").length(),result.conflictCount);
        assertTrue(result.summary().contains("未执行或授权重试"));assertTrue(result.summary().contains("不能证明真实性"));
        unchanged(fixture,frozen);return result;
    }
    private static List<String> bodies(NativeBackupInspection result,String kind) {
        List<String> values=new ArrayList<>();
        for(NativeBackupInspection.Entry entry:result.entries())if(kind.equals(entry.kind())&&entry.body()!=null)values.add(entry.body());
        return values;
    }
    private static JSONObject text(String value) throws Exception { return new JSONObject().put("text",value); }
    private static String filled(int count,char value) { char[] chars=new char[count];Arrays.fill(chars,value);return new String(chars); }

    @Test public void initializedEmptyRepositoryIsReadableWithoutSavingAgain() throws Exception {
        Fixture fixture=new Fixture();assertEquals(1,fixture.store.writes);
        NativeBackupInspection result=inspect(fixture,export(fixture));
        assertEquals(0,result.entityCount);assertEquals(0,result.draftCount);assertEquals(0,result.conflictCount);assertEquals(0,result.operationCount);assertTrue(result.entries().isEmpty());
        assertTrue(result.summary().contains("工作台来源：空对象，未绑定"));assertEquals(1,fixture.store.writes);
    }

    @Test public void ordinaryEntitiesAndAllDraftSlotsKeepExactUnicodeWhitespaceAndEmptyText() throws Exception {
        Fixture fixture=new Fixture();LocalRepository repository=fixture.repository;
        String note="  合成碎碎念😀\r\n第二行\t关于 password 与密码的普通正文  ",memo="完整备忘正文\n结尾😀\n",draft="  未提交输入\t\r\n中文😀  ";
        String noteKey=repository.create("note_entry","life",DATE,text(note));
        // Domain creation normalizes record newlines; backup must preserve that saved value.
        String storedNote=repository.snapshot().getJSONObject("entities").getJSONObject(noteKey).getJSONObject("local").getString("text");
        assertEquals(note.replace("\r\n","\n"),storedNote);
        String groupKey=repository.create("memo_group",null,null,new JSONObject().put("title","合成分组").put("position",0));
        String groupId=repository.snapshot().getJSONObject("entities").getJSONObject(groupKey).getJSONObject("local").getString("source_id");
        repository.create("memo_note",null,null,new JSONObject().put("title","合成标题").put("body",memo).put("group_id",groupId).put("position",0));
        repository.setDraft("composer:life:"+DATE,draft);repository.setDraft("edit:synthetic-empty","");
        repository.setDraft("edit-title:synthetic","  标题原始槽  ");
        NativeBackupInspection result=inspect(fixture,export(fixture));
        assertEquals(3,result.entityCount);assertEquals(3,result.draftCount);assertEquals(3,result.operationCount);
        assertTrue(bodies(result,"实体").contains(storedNote));assertTrue(bodies(result,"实体").contains(memo));
        assertTrue(bodies(result,"草稿").contains(draft));assertTrue(bodies(result,"草稿").contains(""));assertTrue(bodies(result,"草稿").contains("  标题原始槽  "));
        assertEquals(6,result.entries().size());
    }

    @Test public void queuedFrozenAndConflictOperationsRemainEvidenceWithCompleteRetainedBodies() throws Exception {
        Fixture fixture=new Fixture();LocalRepository repository=fixture.repository;
        repository.create("todo",null,DATE,text("Frozen local body"));
        JSONObject first=repository.nextOperation();repository.freezeOperation(first.getString("op_id"),new JSONObject().put("method","POST").put("path","/synthetic-never-called").put("body",text("Frozen local body")));
        repository.create("todo",null,DATE,text("Queued local body"));
        String conflictKey=repository.create("note_entry","work",DATE,text("保留的本机全文😀\n末尾"));
        JSONObject state=repository.snapshot(),conflicted=state.getJSONArray("operations").getJSONObject(2);
        JSONObject remote=JsonUtil.copy(state.getJSONObject("entities").getJSONObject(conflictKey).getJSONObject("local"));remote.put("text","保留的远端全文\r\n不同内容").put("version",7);
        repository.markConflict(conflicted.getString("op_id"),remote,"Synthetic version difference");
        Frozen frozen=export(fixture);NativeBackupInspection result=inspect(fixture,frozen);
        assertEquals(3,result.operationCount);assertEquals(1,result.conflictCount);assertTrue(result.summary().contains("queued 1、frozen 1、conflict 1"));
        assertTrue(bodies(result,"冲突").contains("保留的本机全文😀\n末尾"));assertTrue(bodies(result,"冲突").contains("保留的远端全文\r\n不同内容"));
        assertEquals("frozen",repository.snapshot().getJSONArray("operations").getJSONObject(0).getString("status"));
        assertEquals("queued",repository.snapshot().getJSONArray("operations").getJSONObject(1).getString("status"));
        assertEquals("conflict",repository.snapshot().getJSONArray("operations").getJSONObject(2).getString("status"));
        assertFalse(repository.snapshot().getJSONArray("conflicts").getJSONObject(0).getBoolean("resolved"));
        assertFalse(result.summary().contains("/synthetic-never-called"));unchanged(fixture,frozen);
    }

    @Test public void additionalDomainsSyncStagingAndConsentArePreservedButNotApplied() throws Exception {
        Fixture fixture=new Fixture();LocalRepository repository=fixture.repository;String origin="https://synthetic.example",scope="synthetic-only";
        repository.discoverPublicTarget(origin,scope);repository.consentPublicUpload(origin,scope);
        repository.mutateLabelState(state->state.put("labels",new JSONArray().put("合成标签")).put("pending",new JSONArray().put(new JSONObject().put("status","queued"))));
        repository.mutateTodoFeatures(state->state.put("templates",new JSONArray().put(new JSONObject().put("text","合成常用待办"))).put("view_mode","strike"));
        repository.staging(new JSONObject().put("download_marker","synthetic-chunk").put("complete",false));
        // A distinct destination repository proves inspecting a source grants it no consent or data.
        Fixture untouchedDestination=new Fixture();String destinationBefore=untouchedDestination.store.persisted;int destinationWrites=untouchedDestination.store.writes;
        Frozen frozen=export(fixture);NativeBackupInspection result=inspect(fixture,frozen);
        for(String field:new String[]{"sync_stage","note_labels_v3","todo_features_v1"})assertTrue(result.summary().contains(field+"：对象存在"));
        assertTrue(result.summary().contains("内容及队列未解释"));assertTrue(result.summary().contains("上传许可、重试许可、确认期限及凭据不会继承"));
        assertTrue(frozen.state.getJSONObject("workspace").getBoolean("upload_consented"));assertTrue(result.entries().isEmpty());
        assertEquals(destinationBefore,untouchedDestination.store.persisted);assertEquals(destinationWrites,untouchedDestination.store.writes);assertEquals(0,untouchedDestination.repository.workspace().length());
        unchanged(fixture,frozen);
    }

    @Test public void singleTextDisplayLimitRejectsReadableFullBackupWithoutTruncatingExport() throws Exception {
        Fixture fixture=new Fixture();String boundary=filled(NativeBackupInspection.MAX_STRING_CHARS,'x');
        fixture.repository.setDraft("synthetic-large-draft",boundary);
        NativeBackupInspection allowed=inspect(fixture,export(fixture));assertEquals(boundary,bodies(allowed,"草稿").get(0));
        fixture.repository.setDraft("synthetic-large-draft",boundary+"尾");Frozen larger=export(fixture);
        assertTrue(larger.bytes.length<NativeBackupExportFile.MAX_BYTES);assertEquals(boundary+"尾",new JSONObject(new String(larger.bytes,StandardCharsets.UTF_8)).getJSONObject("state").getJSONObject("drafts").getString("synthetic-large-draft"));
        try{NativeBackupInspection.inspect(larger.bytes);fail("Over-limit display must reject the entire inspection, not truncate it");}
        catch(NativeBackupInspection.InspectionException expected){assertTrue(expected.getMessage().contains("显示安全上限"));assertTrue(expected.getMessage().contains("未恢复、未上传"));}
        unchanged(fixture,larger);
    }

    @Test public void aggregateTextDisplayLimitRejectsWhileFullBackupAndRepositoryStayComplete() throws Exception {
        Fixture fixture=new Fixture();String value=filled(NativeBackupInspection.MAX_STRING_CHARS-1024,'y');
        for(int i=0;i<5;i++)fixture.repository.setDraft("synthetic-draft-"+i,value);
        Frozen frozen=export(fixture);assertTrue(frozen.bytes.length>NativeBackupInspection.MAX_TEXT_CHARS);assertTrue(frozen.bytes.length<NativeBackupExportFile.MAX_BYTES);
        JSONObject drafts=new JSONObject(new String(frozen.bytes,StandardCharsets.UTF_8)).getJSONObject("state").getJSONObject("drafts");assertEquals(5,drafts.length());
        for(int i=0;i<5;i++)assertEquals(value,drafts.getString("synthetic-draft-"+i));
        try{NativeBackupInspection.inspect(frozen.bytes);fail("Inspection text budget is narrower than full backup support");}
        catch(NativeBackupInspection.InspectionException expected){assertTrue(expected.getMessage().contains("累计文本超过 4 Mi 字符"));assertTrue(expected.getMessage().contains("显示安全上限"));}
        unchanged(fixture,frozen);
    }
}
