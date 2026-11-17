package xyz.haoduoyu.personal.offline;

import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteException;
import org.json.JSONObject;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.SQLiteMode;
import java.io.File;
import java.nio.charset.StandardCharsets;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=28)
@SQLiteMode(SQLiteMode.Mode.NATIVE)
public final class TodoRemarksSqliteTest {
    private static final String DATE="2026-11-09";
    private SqliteStateStore store;private Context context;private LocalRepository core;private LocalFeatureRepository features;private String key;
    @Before public void setup() throws Exception {context=RuntimeEnvironment.getApplication();assertFalse(context.getDatabasePath("haoduoyu-offline.db").exists());store=new SqliteStateStore(context);core=new LocalRepository(store);features=new LocalFeatureRepository(core);key=core.create("todo",null,DATE,new JSONObject().put("text","离线待办"));}
    @After public void close(){if(store!=null)store.close();}
    private void reopen()throws Exception{store.close();store=new SqliteStateStore(context);core=new LocalRepository(store);features=new LocalFeatureRepository(core);}
    private long generation(){try(Cursor cursor=store.getReadableDatabase().rawQuery("SELECT generation FROM native_state WHERE id=1",null)){assertTrue(cursor.moveToFirst());return cursor.getLong(0);}}
    private TodoRemarks.Draft draft(String text,long version){return new TodoRemarks.Draft(key,DATE,"","",version,text);}
    @Test public void notesAndRejectedDraftsPersistThroughBackupAndNativeReopen() throws Exception {
        TodoRemarks.Draft saved=draft(" \n等材料🐟\t ",0);core.setDraft(saved.slot(),saved.encode());features.saveTodoRemark(saved);
        TodoRemarks.Draft rejected=draft("暂存不完整\ud800",1);core.setDraft(rejected.slot(),rejected.encode());JSONObject before=core.snapshot();
        File directory=new File(context.getCacheDir(),"synthetic-remarks-backup");String token=NativeBackupExportFile.stage(directory,before,"2026-11-09T00:00:00Z");
        JSONObject backup=new JSONObject(new String(NativeBackupExportFile.read(directory,token),StandardCharsets.UTF_8)).getJSONObject("state");assertTrue(JsonUtil.equal(before,backup));
        assertEquals(rejected.text,TodoRemarks.Draft.decode(backup.getJSONObject("drafts").getString(rejected.slot())).text);
        reopen();assertTrue(JsonUtil.equal(before,core.snapshot()));assertEquals(saved.text,features.todoRemark(key,DATE).getString("text"));assertEquals(rejected.text,TodoRemarks.Draft.decode(core.draft(rejected.slot())).text);
    }
    @Test public void finalManifestFailureRollsBackRemarkAndDraftConsumptionTogether() throws Exception {
        TodoRemarks.Draft draft=draft("整份事务要么全存要么保留",0);core.setDraft(draft.slot(),draft.encode());JSONObject before=core.snapshot();long generation=generation();
        store.getWritableDatabase().execSQL("CREATE TRIGGER synthetic_remark_abort BEFORE UPDATE ON native_state BEGIN SELECT RAISE(ABORT,'synthetic final manifest failure'); END");
        try{features.saveTodoRemark(draft);fail("Expected real SQLite rollback");}catch(SQLiteException expected){assertTrue(expected.getMessage().contains("synthetic"));}
        assertTrue(JsonUtil.equal(before,core.snapshot()));assertTrue(JsonUtil.equal(before,store.read()));assertEquals(generation,generation());
        store.getWritableDatabase().execSQL("DROP TRIGGER synthetic_remark_abort");reopen();assertTrue(JsonUtil.equal(before,core.snapshot()));features.saveTodoRemark(draft);assertFalse(core.containsDraft(draft.slot()));assertEquals(1,features.todoRemark(key,DATE).getLong("version"));
    }
    @Test public void newerDraftAndFrozenRemotePayloadSurviveRemarkSaveAndReopen() throws Exception {
        core.freezeOperation(core.nextOperation().getString("op_id"),new JSONObject().put("body","immutable queued remote todo"));TodoRemarks.Draft frozen=draft("先保存",0),newer=frozen.withText("后输入");core.setDraft(newer.slot(),newer.encode());JSONObject before=core.snapshot();
        assertFalse(features.saveTodoRemark(frozen).consumedDraft);reopen();assertEquals(newer.encode(),core.draft(newer.slot()));
        for(String section:new String[]{"entities","operations","workspace","account_id","scope_id"})assertTrue(section,JsonUtil.equal(before.get(section),core.snapshot().get(section)));
        long generation=generation();features.saveTodoRemark(frozen);assertEquals(generation,generation());
    }
    @Test public void completionDeleteRestoreAndEmptyClearingKeepDateBoundSidecar() throws Exception {
        TodoRemarks.Draft saved=draft("未完成原因",0);features.saveTodoRemark(saved);core.setComplete(key,true);core.remove(key);reopen();assertEquals(saved.text,features.todoRemark(key,DATE).getString("text"));
        core.restore(key);reopen();features.saveTodoRemark(draft("",1));reopen();assertEquals(2,features.todoRemark(key,DATE).getLong("version"));assertEquals("",features.todoRemark(key,DATE).getString("text"));assertEquals(0,features.todoRemark(key,"2026-11-10").getLong("version"));
    }
}
