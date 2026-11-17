package xyz.haoduoyu.personal.modules;

import android.content.Context;
import android.database.Cursor;
import org.json.JSONObject;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.SQLiteMode;
import xyz.haoduoyu.personal.offline.JsonUtil;
import xyz.haoduoyu.personal.offline.LocalRepository;
import xyz.haoduoyu.personal.offline.SqliteStateStore;
import static org.junit.Assert.*;

/** Real native SQLite and reopen; the projection must not write state, queue, identity or consent. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk=28)
@SQLiteMode(SQLiteMode.Mode.NATIVE)
public final class LocalTodoMonthSqliteTest {
    private Context context;private SqliteStateStore store;
    @Before public void isolate() {context = RuntimeEnvironment.getApplication();assertFalse(context.getDatabasePath("haoduoyu-offline.db").exists());store = new SqliteStateStore(context);}
    @After public void close() {if (store != null) store.close();}
    private void reopen() {store.close();store = new SqliteStateStore(context);}
    private long generation() {try (Cursor c = store.getReadableDatabase().rawQuery("SELECT generation FROM native_state WHERE id=1", null)) {assertTrue(c.moveToFirst());return c.getLong(0);}}
    @Test public void unsyncedTodoEditsCompletionAndTransitionsSurviveReopenWithoutLocalReadWrites() throws Exception {
        LocalRepository repo = new LocalRepository(store);
        String key = repo.create("todo", null, "2026-11-04", new JSONObject().put("text", "初始本机待办"));
        repo.editTodoText(key, "重启后仍可见🐟");repo.setComplete(key, true);
        String removed = repo.create("todo", null, "2026-11-04", new JSONObject().put("text", "软删除排除"));repo.remove(removed);
        String future = repo.create("unscheduled_todo", null, null, new JSONObject().put("text", "未来待办排期"));repo.moveFutureTodo(future, "2026-11-05");
        JSONObject before = repo.snapshot();long generation = generation();reopen();repo = new LocalRepository(store);
        JSONObject result = LocalTodoMonthReader.read(repo,"2026-11").payload;
        assertEquals(1, LocalTodoMonthReaderTest.items(result,4).length());JSONObject item = LocalTodoMonthReaderTest.only(result,4);
        assertEquals(key,item.getString("entity_id"));assertEquals("重启后仍可见🐟",item.getString("text"));assertTrue(item.getBoolean("completed"));assertEquals(0,item.getLong("local_version"));
        assertEquals("queued",LocalTodoMonthReaderTest.only(result,5).getJSONObject("local_transition").getString("status"));
        assertEquals(generation,generation());assertTrue(JsonUtil.equal(before,repo.snapshot()));assertTrue(JsonUtil.equal(before,store.read()));
        reopen();assertTrue(JsonUtil.equal(before,new LocalRepository(store).snapshot()));
    }
    @Test public void scopeConsentFrozenWireDraftAndSidecarsRemainUnchangedAcrossReadAndReopen() throws Exception {
        LocalRepository repo = new LocalRepository(store);repo.discoverPublicTarget("https://synthetic.example","synthetic-scope");
        String key = repo.create("todo",null,"2026-11-04",new JSONObject().put("text","冻结的本机待办"));
        repo.consentPublicUpload("https://synthetic.example","synthetic-scope");
        repo.freezeOperation(repo.nextOperation().getString("op_id"),new JSONObject().put("identity_mode","public").put("origin","https://synthetic.example").put("scope_id","synthetic-scope").put("account_id",repo.workspace().getString("account_id")).put("method","PUT").put("body",new JSONObject().put("text","immutable original")));
        repo.pausePublicUpload();repo.setDraft("synthetic-editor","原草稿");repo.mutateLabelState(s -> s.put("pending","uncertain label sentinel"));
        repo.mutateTodoFeatures(s -> s.put("pending","uncertain remote template sentinel"));
        JSONObject before = repo.snapshot();long generation = generation();
        assertEquals(key,LocalTodoMonthReaderTest.only(LocalTodoMonthReader.read(repo,"2026-11").payload,4).getString("entity_id"));
        assertFalse(repo.workspace().getBoolean("upload_consented"));assertEquals(generation,generation());assertTrue(JsonUtil.equal(before,store.read()));
        reopen();assertTrue(JsonUtil.equal(before,new LocalRepository(store).snapshot()));
    }
}
