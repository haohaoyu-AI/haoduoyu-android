package xyz.haoduoyu.personal.offline;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;

import java.io.IOException;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;

import static org.junit.Assert.*;

public final class IdeaPoolTest {
    private static final String TODAY = LocalDate.now(ZoneId.of("Asia/Shanghai")).toString();
    private static final String FIRST = "11111111-1111-4111-8111-111111111111";
    private static final String SECOND = "22222222-2222-4222-8222-222222222222";
    private static final String SCOPE = "a".repeat(64);

    @Test public void membershipIsAnExactLabelEditThatPreservesOtherLabelsAndText() throws Exception {
        LocalRepository repository = new LocalRepository(new MemoryStore());
        IdeaPool ideas = new IdeaPool(repository);
        String text = "想法 ⑧：做一个标签索引\n优先级：⭐️⭐\n写一页索引";
        String key = note(repository, text, "工作", "资料");
        JSONObject original = row(repository, key);
        assertTrue(ideas.localItems(repository.snapshot()).isEmpty());
        ideas.setMembership(key, original, true);
        IdeaPool.Item item = ideas.localItems(repository.snapshot()).get(0);
        assertEquals("想法 ⑧：做一个标签索引", IdeaPool.title(item.text));
        assertEquals("做一个标签索引", IdeaPool.todoText(item.text));
        assertEquals("写一页索引", IdeaPool.body(item.text));
        assertEquals(2, item.priority);
        assertEquals(text, row(repository, key).getString("text"));
        assertEquals(3, row(repository, key).getJSONArray("labels").length());
        assertThrows(IllegalStateException.class, () -> ideas.setMembership(key, original, false));
        ideas.setMembership(key, row(repository, key), false);
        assertTrue(ideas.localItems(repository.snapshot()).isEmpty());
        JSONArray remaining = row(repository, key).getJSONArray("labels");
        assertEquals(2, remaining.length());
        assertTrue(remaining.toString().contains("资料"));
        assertTrue(remaining.toString().contains("工作"));
    }

    @Test public void droppedStatusWinsOverLinksAndUndoPreservesTheRestOfTheNote() throws Exception {
        LocalRepository repository = new LocalRepository(new MemoryStore());
        IdeaPool ideas = new IdeaPool(repository);
        String key = note(repository, "准备素材\n优先级：⭐\n原文", IdeaPool.LABEL);
        ideas.convert(key, "选素材", null, FIRST);
        IdeaPool.Item before = ideas.localItems(repository.snapshot()).get(0);
        ideas.mark(before, "dropped");
        IdeaPool.Item dropped = ideas.localItems(repository.snapshot()).get(0);
        assertEquals("dropped", dropped.status);
        assertTrue(dropped.text.startsWith("准备素材\n状态：不做了"));
        assertTrue(dropped.text.endsWith("优先级：⭐\n原文"));
        assertThrows(IllegalStateException.class, () -> ideas.mark(before, "landed"));
        ideas.mark(dropped, "idea");
        IdeaPool.Item reopened = ideas.localItems(repository.snapshot()).get(0);
        assertEquals("todo", reopened.status);
        assertEquals("准备素材\n状态：想法池\n优先级：⭐\n原文", reopened.text);
    }

    @Test public void datedAndUndatedTodosDriveLocalStatusAndSurviveReopen() throws Exception {
        MemoryStore store = new MemoryStore();
        LocalRepository repository = new LocalRepository(store);
        IdeaPool ideas = new IdeaPool(repository);
        String key = note(repository, "想法：索引素材", IdeaPool.LABEL);
        String future = ideas.convert(key, "准备一个索引", null, FIRST);
        String dated = ideas.convert(key, "准备一个索引", TODAY, SECOND);
        assertNotEquals(future, dated);
        assertEquals("unscheduled_todo", row(repository, future).getString("source"));
        assertTrue(row(repository, future).isNull("date"));
        assertEquals(TODAY, row(repository, dated).getString("date"));
        assertEquals(3, repository.snapshot().getJSONArray("operations").length());
        assertEquals(4, store.writes);
        repository = new LocalRepository(store);
        ideas = new IdeaPool(repository);
        assertEquals(future, ideas.convert(key, "再次点击原请求", null, FIRST));
        assertEquals(2, ideas.localItems(repository.snapshot()).get(0).todos.size());
        repository.setComplete(dated, true);
        assertEquals("todo", ideas.localItems(repository.snapshot()).get(0).status);
        repository.remove(future);
        assertEquals("landed", ideas.localItems(repository.snapshot()).get(0).status);
        repository.remove(dated);
        assertEquals("idea", ideas.localItems(repository.snapshot()).get(0).status);
    }

    @Test public void movingFutureTaskKeepsItLinkedToItsNewDatedProjection() throws Exception {
        LocalRepository repository = new LocalRepository(new MemoryStore());
        IdeaPool ideas = new IdeaPool(repository);
        String key = note(repository, "想法：整理", IdeaPool.LABEL);
        String future = ideas.convert(key, "整理历史记录", null, FIRST);
        String moved = repository.moveFutureTodo(future, TODAY);
        IdeaPool.Item item = ideas.localItems(repository.snapshot()).get(0);
        assertEquals(1, item.todos.size());
        assertEquals(moved, item.todos.get(0).getString("entity_id"));
        assertEquals(TODAY, item.todos.get(0).getString("date"));
        assertEquals("todo", item.status);
    }

    @Test public void uncertainLocalCommitNeverCreatesTwoTodosForTheSameAction() throws Exception {
        MemoryStore store = new MemoryStore();
        LocalRepository repository = new LocalRepository(store);
        IdeaPool ideas = new IdeaPool(repository);
        String key = note(repository, "想法：整理", IdeaPool.LABEL);
        store.failBefore = true;
        assertThrows(IOException.class, () -> ideas.convert(key, "整理资料", TODAY, FIRST));
        assertEquals(1, repository.snapshot().getJSONArray("operations").length());
        assertTrue(ideas.localItems(repository.snapshot()).get(0).todos.isEmpty());
        store.failAfter = true;
        assertThrows(IOException.class, () -> ideas.convert(key, "整理资料", TODAY, FIRST));
        String confirmed = ideas.convert(key, "整理资料", TODAY, FIRST);
        LocalRepository reopened = new LocalRepository(store);
        assertEquals(confirmed, new IdeaPool(reopened).convert(key, "整理资料", TODAY, FIRST));
        assertEquals(2, reopened.snapshot().getJSONArray("operations").length());
        assertEquals(1, new IdeaPool(reopened).localItems(reopened.snapshot()).get(0).todos.size());
    }

    @Test public void ordinaryNoteConversionCanRetryAfterAnUnconfirmedLocalWrite() throws Exception {
        MemoryStore store = new MemoryStore();
        LocalRepository repository = new LocalRepository(store);
        IdeaPool ideas = new IdeaPool(repository);
        store.failAfter = true;
        assertThrows(IOException.class, () -> ideas.convert(null, "读笔记", null, FIRST));
        String confirmed = ideas.convert(null, "读笔记", null, FIRST);
        LocalRepository reopened = new LocalRepository(store);
        assertEquals(confirmed, new IdeaPool(reopened).convert(null, "读笔记", null, FIRST));
        assertEquals(1, reopened.snapshot().getJSONArray("operations").length());
    }

    @Test public void publicIdeasRequirePublicActorStableScopeAndRedaction() throws Exception {
        List<String> routes = new ArrayList<>();
        ApiClient client = publicClient(routes, SCOPE, true, new JSONArray());
        IdeaPool.PublicItems result = IdeaPool.PublicItems.read(client);
        assertEquals(1, result.total);
        assertEquals("公开想法", result.items.get(0).text);
        assertTrue(result.items.get(0).todos.isEmpty());
        assertEquals(List.of("/api/v1/auth/me", "/api/v1/workbench-snapshot/scope",
                "/api/v1/ideas", "/api/v1/workbench-snapshot/scope"), routes);
        assertThrows(IOException.class, () -> IdeaPool.PublicItems.read(publicClient(new ArrayList<>(),
                "b".repeat(64), true, new JSONArray())));
        assertThrows(IOException.class, () -> IdeaPool.PublicItems.read(publicClient(new ArrayList<>(),
                SCOPE, false, new JSONArray())));
        assertThrows(IOException.class, () -> IdeaPool.PublicItems.read(publicClient(new ArrayList<>(),
                SCOPE, true, new JSONArray().put(new JSONObject().put("text", "非公开")))));
        assertThrows(IOException.class, () -> IdeaPool.PublicItems.read(new ApiClient((method, path, body) -> {
            assertEquals("/api/v1/auth/me", path);
            return data(new JSONObject().put("id", FIRST).put("role", "admin"));
        })));
    }

    private static ApiClient publicClient(List<String> routes, String endScope, boolean readOnly, JSONArray todos) {
        return new ApiClient((method, path, body) -> {
            assertEquals("GET", method);
            assertNull(body);
            routes.add(path);
            switch (path) {
                case "/api/v1/auth/me":
                    return data(new JSONObject().put("id", ApiClient.PUBLIC_BUSINESS_ID).put("publicBusiness", true));
                case "/api/v1/workbench-snapshot/scope":
                    return data(new JSONObject().put("scope_id", routes.size() == 2 ? SCOPE : endScope)
                            .put("complete", true).put("scope_only", true).put("projection", "current"));
                case "/api/v1/ideas":
                    JSONObject item = new JSONObject().put("id", FIRST).put("text", "公开想法").put("date", TODAY)
                            .put("status", "idea").put("label", "想法").put("todos", todos);
                    return data(new JSONObject().put("items", new JSONArray().put(item)).put("total", 1)
                            .put("readOnly", readOnly).put("truncated", false));
                default: throw new AssertionError(path);
            }
        });
    }

    private static ApiClient.Response data(JSONObject json) throws Exception {
        return new ApiClient.Response(200, new JSONObject().put("data", json));
    }

    private static String note(LocalRepository repository, String text, String... labels) throws Exception {
        JSONArray names = new JSONArray();
        for (String label : labels) names.put(label);
        return repository.create("note_entry", "work", "2026-10-26",
                new JSONObject().put("text", text).put("labels", names));
    }

    private static JSONObject row(LocalRepository repository, String key) throws Exception {
        return repository.snapshot().getJSONObject("entities").getJSONObject(key).getJSONObject("local");
    }

    @Test public void lostLinkResponseReplaysOriginalPair() throws Exception {
        MemoryStore store=new MemoryStore();
        LocalRepository repo=new LocalRepository(store);
        String key=note(repo,"整理访谈",IdeaPool.LABEL);
        String todo=new IdeaPool(repo).convert(key,"采访提纲",TODAY,FIRST);
        JSONObject state=repo.snapshot();
        String todoId=todo.substring(todo.indexOf(':')+1);
        assertEquals("待同步关联",IdeaPool.linkStatus(state,key,todoId));
        for(String id:new String[]{key,todo}) {
            JSONObject entry=state.getJSONObject("entities").getJSONObject(id);
            entry.put("server",new JSONObject(entry.getJSONObject("local").toString()).put("version",1));
        }
        store.write(state);
        java.util.List<String> attempts=new java.util.ArrayList<>();
        IdeaPool first=new IdeaPool(new LocalRepository(store));
        first.flushLinks((noteId,targetId)->{throw new ApiClient.ApiException(401,"UNAUTHORIZED","synthetic");});
        assertEquals("本机已存 · 网站要求登录",IdeaPool.linkStatus(new LocalRepository(store).snapshot(),key,todoId));
        first.flushLinks((noteId,targetId)->{throw new AssertionError("401 must wait for a manual retry");});
        first.requestLinkRetry(key,todoId);
        assertThrows(IOException.class,()->first.flushLinks((n,t)->{
            attempts.add(n+":"+t); throw new IOException("synthetic lost receipt");
        }));
        new IdeaPool(new LocalRepository(store)).flushLinks((n,t)->{
            attempts.add(n+":"+t);
            return new JSONObject().put("id",n).put("todos",new JSONArray().put(new JSONObject().put("id",t)));
        });
        assertEquals("网站已关联",IdeaPool.linkStatus(new LocalRepository(store).snapshot(),key,todoId));
        assertEquals(2,attempts.size());
        assertEquals(attempts.get(0),attempts.get(1));
        new IdeaPool(new LocalRepository(store)).flushLinks((n,t)->{throw new AssertionError("already linked");});
    }

    private static final class MemoryStore implements LocalRepository.Store {
        String persisted;
        int writes;
        boolean failBefore, failAfter, failRead;

        @Override public JSONObject read() throws Exception {
            if (failRead) {
                failRead = false;
                throw new IOException("store temporary unavailable");
            }
            return persisted == null ? null : new JSONObject(persisted);
        }

        @Override public void write(JSONObject state) throws Exception {
            if (failBefore) {
                failBefore = false;
                throw new IOException("store write rejected");
            }
            persisted = state.toString();
            writes++;
            if (failAfter) {
                failAfter = false;
                failRead = true;
                throw new IOException("store commit result lost");
            }
        }
    }
}
