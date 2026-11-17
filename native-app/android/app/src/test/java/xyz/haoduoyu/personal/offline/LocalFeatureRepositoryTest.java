package xyz.haoduoyu.personal.offline;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.junit.Assert.*;

/** Synthetic standalone-local contracts, with no transport/account or Android dependency. */
public final class LocalFeatureRepositoryTest {
    private static final String DATE = "2026-11-09";
    private static final class Store implements LocalRepository.Store {
        String raw;
        int writes;
        boolean fail;
        @Override public JSONObject read() throws Exception { return raw == null ? null : new JSONObject(raw); }
        @Override public void write(JSONObject state) throws Exception {
            if (fail) { fail = false; throw new IOException("synthetic disk failure"); }
            raw = state.toString(); writes++;
        }
    }
    private interface Action { void run() throws Exception; }
    private static void rejected(Action action) throws Exception {
        try { action.run(); fail("Expected failure with original state preserved"); }
        catch (IllegalArgumentException | IllegalStateException expected) { }
    }
    private static JSONObject todo(LocalRepository core, String key) throws Exception {
        return core.snapshot().getJSONObject("entities").getJSONObject(key).getJSONObject("local");
    }
    private static long version(LocalFeatureRepository features, String id) throws Exception {
        return features.template(id).getLong("version");
    }
    private static void unchanged(JSONObject before, LocalRepository core, Store store) throws Exception {
        assertTrue(JsonUtil.equal(before, core.snapshot()));
        assertTrue(JsonUtil.equal(before, store.read()));
    }
    private static JSONObject withoutLocalFeatures(JSONObject state) {
        JSONObject copy = JsonUtil.copy(state); copy.remove(LocalFeatureRepository.NAMESPACE); return copy;
    }

    @Test public void catalogDefaultsStayDistinctFromAnExplicitDisplayPreference() throws Exception {
        Store store=new Store();LocalRepository core=new LocalRepository(store);LocalFeatureRepository features=new LocalFeatureRepository(core);
        assertFalse(features.hasExplicitCompletedMode());features.createLabel("旅行");features.createTemplate("保留旧显示选择");assertFalse(new LocalFeatureRepository(new LocalRepository(store)).hasExplicitCompletedMode());
        features.setCompletedMode("strike");LocalFeatureRepository reopened=new LocalFeatureRepository(new LocalRepository(store));assertTrue(reopened.hasExplicitCompletedMode());assertEquals("strike",reopened.completedMode());
    }

    @Test public void freshOfflineViewHasBuiltinsWithoutWritingOrInventingRemoteIdentity() throws Exception {
        Store store = new Store(); LocalRepository core = new LocalRepository(store);
        JSONObject before = core.snapshot(); int writes = store.writes;
        LocalFeatureRepository features = new LocalFeatureRepository(core);
        assertEquals(2, features.labels().length());
        assertEquals("生活", features.labels().getJSONObject(0).getString("name"));
        assertEquals("工作", features.labels().getJSONObject(1).getString("name"));
        assertEquals(2, features.availableLabelNames().length());
        assertEquals(0, features.templates(true).length());
        assertEquals("strike", features.completedMode());
        assertEquals(writes, store.writes); unchanged(before, core, store);
        assertEquals("", core.snapshot().getString("account_id"));
        assertEquals("", core.snapshot().getString("scope_id"));
        assertEquals(0, core.workspace().length());
    }

    @Test public void customNamesUseNfcAndWebTrimAndDuplicateCreateIsIdempotent() throws Exception {
        Store store = new Store(); LocalRepository core = new LocalRepository(store);
        LocalFeatureRepository features = new LocalFeatureRepository(core);
        assertEquals("Café🐟", features.createLabel("\uFEFF\u3000Cafe\u0301🐟\u00a0"));
        int writes = store.writes;
        assertEquals("Café🐟", features.createLabel(" Café🐟 "));
        assertEquals(writes, store.writes);
        assertEquals(3, features.labels().length());
        assertTrue(JsonUtil.equal(features.snapshot(), new LocalFeatureRepository(new LocalRepository(store)).snapshot()));
    }

    @Test public void invalidLabelNamesNeverChangeState() throws Exception {
        Store store = new Store(); LocalRepository core = new LocalRepository(store);
        LocalFeatureRepository features = new LocalFeatureRepository(core);
        JSONObject before = core.snapshot();
        for (String value : new String[]{null, "", "\u3000 ", "生活", " 工作 ", "x\nq", "x\u0000q", "x\u007fq", "\uD83D", repeat("鱼", 33)})
            rejected(() -> features.createLabel(value));
        unchanged(before, core, store);
        assertEquals(repeat("🐟", 32), features.createLabel(repeat("🐟", 32)));
    }

    @Test public void archiveRestoreKeepExistingNoteAssociationsAndEveryRemoteSidecar() throws Exception {
        Store store = new Store(); LocalRepository core = new LocalRepository(store);
        String note = core.create("note_entry", "life", DATE, new JSONObject().put("text", "原正文")
                .put("labels", new JSONArray().put("生活").put("私人标签")));
        core.setDraft("synthetic-slot", "原草稿");
        core.freezeOperation(core.nextOperation().getString("op_id"), new JSONObject().put("method", "POST").put("body", "immutable synthetic wire"));
        core.mutateLabelState(raw -> raw.put("sentinel", new JSONObject().put("attempted", true).put("wire", "do not change")));
        core.mutateTodoFeatures(raw -> raw.put("pending", new JSONObject().put("status", "uncertain").put("version", 8)));
        JSONObject before = core.snapshot();
        LocalFeatureRepository features = new LocalFeatureRepository(core);
        features.createLabel("私人标签"); features.archiveLabel("私人标签"); features.archiveLabel("生活");
        assertEquals(1, features.availableLabelNames().length());
        assertEquals(2, todo(core, note).getJSONArray("labels").length());
        assertTrue(JsonUtil.equal(before, withoutLocalFeatures(core.snapshot())));
        rejected(() -> features.createLabel("私人标签"));
        features.restoreLabel(" 私人标签 "); features.restoreLabel("生活");
        assertEquals(3, features.availableLabelNames().length());
        assertTrue(JsonUtil.equal(before, withoutLocalFeatures(core.snapshot())));
    }

    @Test public void redundantLabelArchiveRestoreDoesNotWriteOrInventMissingLabels() throws Exception {
        Store store = new Store(); LocalRepository core = new LocalRepository(store);
        LocalFeatureRepository features = new LocalFeatureRepository(core);
        features.createLabel("阅读"); features.archiveLabel("阅读"); int writes = store.writes;
        features.archiveLabel(" 阅读 "); assertEquals(writes, store.writes);
        features.restoreLabel("阅读"); writes = store.writes;
        features.restoreLabel("阅读"); assertEquals(writes, store.writes);
        JSONObject before = core.snapshot();
        rejected(() -> features.archiveLabel("未知")); rejected(() -> features.restoreLabel("未知"));
        unchanged(before, core, store);
    }

    @Test public void customLabelCapacityIncludesArchivesAndBuiltinRecoveryStillWorks() throws Exception {
        Store store = new Store(); LocalRepository core = new LocalRepository(store);
        LocalFeatureRepository features = new LocalFeatureRepository(core);
        for (int i = 0; i < 200; i++) features.createLabel("标签" + i);
        features.archiveLabel("标签0"); JSONObject before = core.snapshot();
        rejected(() -> features.createLabel("超过容量")); unchanged(before, core, store);
        features.restoreLabel("标签0"); assertEquals(202, features.availableLabelNames().length());
    }

    @Test public void templateLifecyclePersistsVersionsAndRecoverableDeletion() throws Exception {
        Store store = new Store(); LocalRepository core = new LocalRepository(store);
        LocalFeatureRepository features = new LocalFeatureRepository(core);
        String id = features.createTemplate("\u3000每天读书\u00a0");
        assertEquals(1, version(features, id));
        assertEquals("每天读书", features.template(id).getString("text"));
        features.renameTemplate(id, "读两页书🐟", 1); assertEquals(2, version(features, id));
        features.archiveTemplate(id, 2); assertEquals(3, version(features, id));
        assertEquals(0, features.templates(false).length()); assertEquals(1, features.templates(true).length());
        features.restoreTemplate(id, 3); assertEquals(4, version(features, id));
        features.deleteTemplate(id, 4); assertEquals(5, version(features, id));
        assertEquals(0, features.templates(true).length()); assertTrue(features.template(id).getBoolean("deleted"));
        features = new LocalFeatureRepository(new LocalRepository(store));
        assertEquals(5, version(features, id));
        features.restoreTemplate(id, 5); assertEquals(6, version(features, id));
        assertEquals("读两页书🐟", features.template(id).getString("text"));
        assertFalse(features.template(id).getBoolean("deleted"));
        assertEquals(0, core.snapshot().getJSONArray("operations").length());
    }

    @Test public void templateCasRejectsStaleUiForEveryMutationAndKeepsNewerValue() throws Exception {
        Store store = new Store(); LocalRepository core = new LocalRepository(store);
        LocalFeatureRepository features = new LocalFeatureRepository(core);
        String id = features.createTemplate("旧标题"); features.renameTemplate(id, "新标题", 1);
        JSONObject before = core.snapshot();
        rejected(() -> features.renameTemplate(id, "过期覆盖", 1));
        rejected(() -> features.archiveTemplate(id, 1)); rejected(() -> features.restoreTemplate(id, 1));
        rejected(() -> features.deleteTemplate(id, 1)); rejected(() -> features.deleteTemplate(id, 0));
        unchanged(before, core, store);
    }

    @Test public void useCreatesExactlyOneCoreTodoWithLocalAssociationInOneWrite() throws Exception {
        Store store = new Store(); LocalRepository core = new LocalRepository(store);
        LocalFeatureRepository features = new LocalFeatureRepository(core);
        String id = features.createTemplate("原生常用事项🐟"); int writes = store.writes;
        String key = features.useTemplate(id, DATE);
        assertEquals(writes + 1, store.writes);
        assertEquals(1, core.snapshot().getJSONObject("entities").length());
        JSONArray ops = core.snapshot().getJSONArray("operations"); assertEquals(1, ops.length());
        assertEquals("upsert", ops.getJSONObject(0).getString("action"));
        assertEquals(key, ops.getJSONObject(0).getString("entity_id"));
        assertEquals("queued", ops.getJSONObject(0).getString("status")); assertTrue(ops.getJSONObject(0).isNull("wire"));
        assertEquals(DATE, todo(core, key).getString("date")); assertEquals("原生常用事项🐟", todo(core, key).getString("text"));
        assertFalse(todo(core, key).has("template_id")); assertFalse(ops.getJSONObject(0).getJSONObject("payload").has("template_id"));
        assertEquals(id, features.associationForTodo(key).getString("template_id"));
        assertEquals(1, features.associationsForDate(DATE).length());
        assertEquals("", core.snapshot().getString("account_id")); assertEquals("", core.snapshot().getString("scope_id"));
        assertEquals(0, core.workspace().length());
    }

    @Test public void duplicateUseStaysIdempotentAcrossInstancesAndReopen() throws Exception {
        Store store = new Store(); LocalRepository core = new LocalRepository(store);
        LocalFeatureRepository first = new LocalFeatureRepository(core), second = new LocalFeatureRepository(core);
        String id = first.createTemplate("每日日记"), key = first.useTemplate(id, DATE); int writes = store.writes;
        assertEquals(key, first.useTemplate(id, DATE)); assertEquals(key, second.useTemplate(id, DATE));
        assertEquals(writes, store.writes);
        LocalRepository reopened = new LocalRepository(store); LocalFeatureRepository features = new LocalFeatureRepository(reopened);
        assertEquals(key, features.useTemplate(id, DATE)); assertEquals(writes, store.writes);
        assertEquals(1, reopened.snapshot().getJSONObject("entities").length());
        assertEquals(1, reopened.snapshot().getJSONArray("operations").length());
    }

    @Test public void concurrentDuplicateUseSharesTheSingleCoreOwner() throws Exception {
        Store store = new Store(); LocalRepository core = new LocalRepository(store);
        LocalFeatureRepository features = new LocalFeatureRepository(core); String id = features.createTemplate("并发点击一次");
        ExecutorService executor = Executors.newFixedThreadPool(4);
        try {
            List<Callable<String>> actions = new ArrayList<>();
            for (int i = 0; i < 16; i++) actions.add(() -> new LocalFeatureRepository(core).useTemplate(id, DATE));
            List<Future<String>> results = executor.invokeAll(actions); String key = results.get(0).get();
            for (Future<String> result : results) assertEquals(key, result.get());
            assertEquals(1, core.snapshot().getJSONObject("entities").length());
            assertEquals(1, core.snapshot().getJSONArray("operations").length());
            assertEquals(1, features.associationsForDate(DATE).length());
        } finally { executor.shutdownNow(); assertTrue(executor.awaitTermination(5, TimeUnit.SECONDS)); }
    }

    @Test public void renameDoesNotRewritePreviouslyUsedTodoOrFrozenIntent() throws Exception {
        Store store = new Store(); LocalRepository core = new LocalRepository(store);
        LocalFeatureRepository features = new LocalFeatureRepository(core);
        String id = features.createTemplate("第一版"), first = features.useTemplate(id, DATE);
        core.freezeOperation(core.nextOperation().getString("op_id"), new JSONObject().put("body", "frozen old todo"));
        JSONObject original = core.snapshot().getJSONArray("operations").getJSONObject(0);
        features.renameTemplate(id, "第二版", 1);
        assertEquals(first, features.useTemplate(id, DATE));
        String second = features.useTemplate(id, "2026-11-10"); assertNotEquals(first, second);
        assertEquals("第一版", todo(core, first).getString("text")); assertEquals("第二版", todo(core, second).getString("text"));
        assertEquals("第一版", features.associationForTodo(first).getString("text"));
        assertEquals(1, features.associationForTodo(first).getLong("template_version"));
        assertEquals(2, features.associationForTodo(second).getLong("template_version"));
        assertTrue(JsonUtil.equal(original, core.snapshot().getJSONArray("operations").getJSONObject(0)));
    }

    @Test public void archiveAndDeletePreventNewDatesButNeverDuplicateAlreadyUsedDate() throws Exception {
        Store store = new Store(); LocalRepository core = new LocalRepository(store);
        LocalFeatureRepository features = new LocalFeatureRepository(core);
        String id = features.createTemplate("保留关联"), key = features.useTemplate(id, DATE);
        features.archiveTemplate(id, 1); assertEquals(key, features.useTemplate(id, DATE));
        JSONObject before = core.snapshot(); rejected(() -> features.useTemplate(id, "2026-11-10")); unchanged(before, core, store);
        features.deleteTemplate(id, 2); assertEquals(key, features.useTemplate(id, DATE));
        before = core.snapshot(); rejected(() -> features.useTemplate(id, "2026-11-10"));
        rejected(() -> features.renameTemplate(id, "不可覆盖已删除记录", 3)); unchanged(before, core, store);
        features.restoreTemplate(id, 3); assertEquals(key, features.useTemplate(id, DATE));
        assertEquals(1, features.associationsForDate(DATE).length());
        assertEquals(1, core.snapshot().getJSONObject("entities").length());
    }

    @Test public void softDeletedUsedTodoKeepsIdempotenceUntilExplicitCoreRestore() throws Exception {
        Store store = new Store(); LocalRepository core = new LocalRepository(store);
        LocalFeatureRepository features = new LocalFeatureRepository(core);
        String id = features.createTemplate("删除可撤销"), key = features.useTemplate(id, DATE);
        core.remove(key); JSONObject before = core.snapshot(); int writes = store.writes;
        assertEquals(key, features.useTemplate(id, DATE)); assertEquals(writes, store.writes); unchanged(before, core, store);
        assertFalse(todo(core, key).isNull("deleted_at"));
        core.restore(key); assertEquals(key, features.useTemplate(id, DATE));
        assertTrue(todo(core, key).isNull("deleted_at"));
    }

    @Test public void failedAtomicUseLeavesNeitherPhantomTodoNorAssociationAndRetryCreatesOne() throws Exception {
        Store store = new Store(); LocalRepository core = new LocalRepository(store);
        LocalFeatureRepository features = new LocalFeatureRepository(core); String id = features.createTemplate("写入失败保留原目录");
        JSONObject before = core.snapshot(); store.fail = true;
        try { features.useTemplate(id, DATE); fail("Expected write failure"); } catch (IOException expected) { }
        unchanged(before, core, store); assertEquals(0, features.associationsForDate(DATE).length());
        String key = features.useTemplate(id, DATE); assertEquals(key, features.useTemplate(id, DATE));
        assertEquals(1, core.snapshot().getJSONObject("entities").length());
    }

    @Test public void callbackFailureRollsBackBothCoreAndNativeNamespace() throws Exception {
        Store store = new Store(); LocalRepository core = new LocalRepository(store); JSONObject before = core.snapshot();
        try {
            core.createTodoWithNativeFeatures(DATE, "不得半保存", (features, key) -> {
                features.put("synthetic_half_association", key); throw new IOException("synthetic callback failure");
            }); fail("Expected callback failure");
        } catch (IOException expected) { }
        unchanged(before, core, store);
    }

    @Test public void failedCatalogMutationKeepsInMemoryAndPersistedStateTogether() throws Exception {
        Store store = new Store(); LocalRepository core = new LocalRepository(store);
        LocalFeatureRepository features = new LocalFeatureRepository(core); features.createLabel("原标签");
        JSONObject before = core.snapshot(); store.fail = true;
        try { features.archiveLabel("原标签"); fail("Expected write failure"); } catch (IOException expected) { }
        unchanged(before, core, store); assertEquals(3, features.availableLabelNames().length());
        store.fail = true;
        try { features.createTemplate("尚未保存"); fail("Expected write failure"); } catch (IOException expected) { }
        unchanged(before, core, store); assertEquals(0, features.templates(true).length());
    }

    @Test public void invalidDateOrTemplateIdentityNeverCreatesCoreIntent() throws Exception {
        Store store = new Store(); LocalRepository core = new LocalRepository(store);
        LocalFeatureRepository features = new LocalFeatureRepository(core); String id = features.createTemplate("合法常用事项");
        JSONObject before = core.snapshot();
        for (String date : new String[]{null, "", "2026-02-29", "2026-11-9", "0000-11-09", "+10000-11-09", "2026-11-09T00:00:00Z"})
            rejected(() -> features.useTemplate(id, date));
        for (String invalid : new String[]{null, "", "1-1-1-1-1", "not-an-id", "00000000-0000-4000-8000-000000000001"})
            rejected(() -> features.useTemplate(invalid, DATE));
        unchanged(before, core, store);
    }

    @Test public void templateTextMatchesCoreBoundsAndDoesNotTruncateUnicode() throws Exception {
        Store store = new Store(); LocalRepository core = new LocalRepository(store);
        LocalFeatureRepository features = new LocalFeatureRepository(core);
        for (String value : new String[]{null, "", "\uFEFF\u3000\t", "坏\u0000文字", "坏\u000B文字", "坏\u007F文字", "\uD83D", "\uDC1F", repeat("x", 501), repeat("🐟", 251)}) {
            JSONObject before = core.snapshot(); rejected(() -> features.createTemplate(value)); unchanged(before, core, store);
        }
        String value = repeat("🐟", 250), id = features.createTemplate("\uFEFF" + value + "\u3000");
        assertEquals(value, todo(core, features.useTemplate(id, DATE)).getString("text"));
        String multiline = features.createTemplate("第一行\n第二行\t保留");
        assertEquals("第一行\n第二行\t保留", todo(core, features.useTemplate(multiline, DATE)).getString("text"));
    }

    @Test public void detachedViewsAndRetainedMutationArgumentsCannotChangeStoredData() throws Exception {
        Store store = new Store(); LocalRepository core = new LocalRepository(store);
        LocalFeatureRepository features = new LocalFeatureRepository(core); String id = features.createTemplate("不可外部改写");
        String key = features.useTemplate(id, DATE); JSONObject before = core.snapshot();
        features.snapshot().getJSONObject("templates").remove(id);
        features.template(id).put("text", "phantom"); features.labels().getJSONObject(0).put("name", "phantom");
        features.associationForTodo(key).put("todo_key", "phantom"); core.nativeFeaturesState().put("schema", 9);
        unchanged(before, core, store);
        final JSONObject[] escaped = new JSONObject[1];
        core.mutateNativeFeatures(raw -> escaped[0] = raw); before = core.snapshot();
        escaped[0].put("schema", 9); unchanged(before, core, store);
    }

    @Test public void localDisplayPreferencePersistsWithoutChangingRemotePreferencesOrConsent() throws Exception {
        Store store = new Store(); LocalRepository core = new LocalRepository(store);
        core.mutateTodoFeatures(raw -> raw.put("synthetic_remote_preference", "strike").put("uncertain_request", true));
        JSONObject before = core.snapshot(); LocalFeatureRepository features = new LocalFeatureRepository(core);
        features.setCompletedMode("hide"); assertEquals("hide", new LocalFeatureRepository(new LocalRepository(store)).completedMode());
        assertTrue(JsonUtil.equal(before, withoutLocalFeatures(core.snapshot())));
        JSONObject saved = core.snapshot(); rejected(() -> features.setCompletedMode("other")); unchanged(saved, core, store);
    }

    @Test public void malformedOrUnknownNamespaceIsNeverResetByReadsOrWrites() throws Exception {
        for (Object raw : new Object[]{"wrong", JSONObject.NULL, new JSONObject().put("schema", 2), new JSONObject().put("schema", 1).put("labels", "wrong")}) {
            Store store = new Store(); LocalRepository original = new LocalRepository(store);
            JSONObject state = original.snapshot().put(LocalFeatureRepository.NAMESPACE, raw); store.write(state);
            LocalRepository core = new LocalRepository(store); LocalFeatureRepository features = new LocalFeatureRepository(core);
            JSONObject before = core.snapshot();
            rejected(features::snapshot); rejected(() -> features.createLabel("不能重置坏目录"));
            rejected(() -> features.createTemplate("不能重置坏目录")); unchanged(before, core, store);
        }
    }

    @Test public void unknownNativeExtensionsSurviveEveryCatalogMutation() throws Exception {
        Store store = new Store(); LocalRepository core = new LocalRepository(store);
        LocalFeatureRepository features = new LocalFeatureRepository(core); String id = features.createTemplate("保留未知扩展");
        core.mutateNativeFeatures(raw -> raw.put("future_extension", new JSONObject().put("sentinel", "🐟").put("n", JSONObject.NULL)));
        JSONObject original = features.snapshot().getJSONObject("future_extension");
        features.createLabel("扩展"); features.archiveLabel("工作"); features.renameTemplate(id, "新标题", 1); features.useTemplate(id, DATE);
        assertTrue(JsonUtil.equal(original, features.snapshot().getJSONObject("future_extension")));
    }

    @Test public void fullCoreQueueRollsBackNewTodoAndLocalAssociation() throws Exception {
        Store store = new Store(); LocalRepository original = new LocalRepository(store);
        LocalFeatureRepository initial = new LocalFeatureRepository(original); String id = initial.createTemplate("队列满时原意图仍保留");
        original.create("todo", null, DATE, new JSONObject().put("text", "合成队列来源"));
        JSONObject state = original.snapshot(), sample = state.getJSONArray("operations").getJSONObject(0); JSONArray full = new JSONArray();
        for (int i = 0; i < 10000; i++) full.put(JsonUtil.copy(sample).put("op_id", "synthetic-operation-" + i));
        state.put("operations", full); store.write(state);
        LocalRepository core = new LocalRepository(store); LocalFeatureRepository features = new LocalFeatureRepository(core);
        JSONObject before = core.snapshot(); rejected(() -> features.useTemplate(id, DATE)); unchanged(before, core, store);
        assertEquals(0, features.associationsForDate(DATE).length());
        assertEquals(1, core.snapshot().getJSONObject("entities").length());
    }

    private static String repeat(String value, int count) {
        StringBuilder result = new StringBuilder(); for (int i = 0; i < count; i++) result.append(value); return result.toString();
    }
}
