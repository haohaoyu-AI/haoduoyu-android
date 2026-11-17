package xyz.haoduoyu.personal.modules;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import xyz.haoduoyu.personal.offline.JsonUtil;
import xyz.haoduoyu.personal.offline.NativeBackupArchive;
import xyz.haoduoyu.personal.offline.NativeBackupArchiveStore;
import static org.junit.Assert.*;

/** Synthetic retained archives only. No account, database, HTTP, notification or runtime is opened. */
public final class RecoveredModulesCatalogTest {
    public static final String EXPORTED_AT = "2026-11-09T12:34:56Z";
    public static final String ACCOUNT = "合成复盘账号";
    public static final String OTHER_ACCOUNT = "合成第二账号";
    public static final String SCOPE_A = repeat('a', 64), SCOPE_B = repeat('b', 64);
    public static final String LONG_TEXT = repeat('a', 4095) + "😀尾部\r\n  ";
    public static final String HTML_TEXT = "  <script>synthetic()</script>\r\n**原文** https://synthetic.invalid/path\n尾部😀  ";
    private static final String HIDDEN = "SYNTHETIC_METADATA_MUST_NOT_DISPLAY";
    private static final String[] MODULES = {"review", "ai_reports", "reminders", "diagnosis"};
    private static final String[] REVIEW_NAMES = {"文章", "数据快照", "复盘报告", "创作手册", "对标账号", "对标文章", "观察笔记", "账号健康"};
    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    /** Shared with UI tests. Every call returns a fresh, detached, fully synthetic root. */
    public static JSONObject fixture() throws Exception {
        return root(fullModules());
    }
    public static JSONObject root(JSONObject modules) throws Exception {
        JSONObject state = new JSONObject().put("schema", 1).put("account_id", "synthetic-account")
                .put("scope_id", "synthetic-core-scope").put("entities", new JSONObject())
                .put("drafts", new JSONObject().put("synthetic", "核心草稿不属于模块目录"))
                .put("conflicts", new JSONArray()).put("operations", new JSONArray())
                .put("ui", new JSONObject()).put("manifest", new JSONObject()).put("status", new JSONObject());
        JSONObject result = new JSONObject().put("format", "haoduoyu-native-backup").put("version", 1)
                .put("exported_at", EXPORTED_AT).put("state", state);
        if (modules != null) result.put("independent_modules", modules);
        return result;
    }
    public static JSONObject absentModules() throws Exception {
        JSONObject modules = new JSONObject().put("format", ModuleBackupSnapshot.FORMAT).put("version", 1)
                .put("capture_started_at", "2026-11-09T12:34:55Z")
                .put("capture_completed_at", EXPORTED_AT);
        for (String key : MODULES) modules.put(key, section("absent"));
        return modules;
    }
    public static JSONObject fullModules() throws Exception {
        JSONObject modules = absentModules();
        for (String key : MODULES) modules.put(key, section("present"));
        entries(modules, "review").put(entry(ACCOUNT, review(ACCOUNT, 100)))
                .put(entry(OTHER_ACCOUNT, review(OTHER_ACCOUNT, 200)));
        JSONArray reports = new JSONArray()
                .put(report("synthetic-report-a", "GPT", "2026-11-08\r\n日报原文😀  ", "2026-11-09T01:00:00Z"))
                .put(report("synthetic-report-b", "其他合成作者", "日期不明原文", "unknown-original-time"))
                .put(report("synthetic-report-c", "Gemini", "2024-02-29\n旧日报", "2024-03-01T01:00:00Z"));
        entries(modules, "ai_reports").put(entry("ai_reports", new JSONObject().put("items", reports)
                .put("loaded_pages", 3).put("next_offset", JSONObject.NULL)));
        entries(modules, "reminders").put(entry("2024-02-29", reminder("2024-02-29", 401, "旧提醒原文")))
                .put(entry("2026-11-09", reminder("2026-11-09", 402, "")));
        JSONObject old = diagnosisRow(501, "# 旧诊断\r\n原文😀  "), current = diagnosisRow(501, "# 新诊断\n完整报告");
        JSONObject other = diagnosisRow(502, "").put("status", "running").put("stage", "awaiting_provider")
                .put("completed_at", JSONObject.NULL);
        entries(modules, "diagnosis").put(entry(SCOPE_A, new JSONObject().put("items", new JSONArray().put(current))
                .put("revisions", new JSONArray().put(revision(old, 10)).put(revision(current, 11)))))
                .put(entry(SCOPE_B, new JSONObject().put("items", new JSONArray().put(other))
                        .put("revisions", new JSONArray().put(revision(other, 12)))));
        modules.getJSONObject("diagnosis").put("selected_scope", SCOPE_B);
        return modules;
    }
    /** archiveDirectory must be the standard independent-backup-archives child of its owner. */
    public static String saveArchive(File archiveDirectory, JSONObject source) throws Exception {
        return saveArchive(archiveDirectory, source(source));
    }
    public static String saveArchive(File archiveDirectory, byte[] bytes) throws Exception {
        File preparation = new File(archiveDirectory.getParentFile(), NativeBackupArchiveStore.PREPARATION_DIRECTORY_NAME);
        String id = NativeBackupArchiveStore.newActionId();
        try (NativeBackupArchiveStore.Prepared p = NativeBackupArchiveStore.prepare(preparation,
                NativeBackupArchiveStore.newActionId(), new ByteArrayInputStream(bytes))) {
            id = NativeBackupArchiveStore.save(archiveDirectory, id, p).id();
        }
        return id;
    }
    public static byte[] source(JSONObject root) throws Exception {
        return (" \n" + root.toString(2) + "\r\n\t ").getBytes(StandardCharsets.UTF_8);
    }
    private static JSONObject section(String status) throws Exception {
        return new JSONObject().put("status", status).put("captured_at", EXPORTED_AT).put("entries", new JSONArray());
    }
    private static JSONArray entries(JSONObject modules, String key) throws Exception {
        return modules.getJSONObject(key).getJSONArray("entries");
    }
    private static JSONObject entry(String identity, JSONObject data) throws Exception {
        return new JSONObject().put("identity", identity).put("saved_at", 123L)
                .put("provenance", new JSONObject().put("source", "synthetic-only")).put("data", data);
    }
    private static JSONObject review(String account, int base) throws Exception {
        JSONObject data = new JSONObject().put("account", account).put("read_revision", 7);
        for (int i = 0; i < ContentReviewLocalStore.KEYS.length; i++) {
            JSONObject row = new JSONObject().put("id", id(base + i)).put("account", account)
                    .put("content_hash", SCOPE_A).put("title", "合成" + REVIEW_NAMES[i]).put("content", "集合原文 " + i);
            if (i == 0) row.put("content", LONG_TEXT).put("summary", "").put("notes", HTML_TEXT).put("published_at", "2026-11-01T01:02:03Z");
            if (i == 1) row.put("article_id", id(base)).put("snapshot_date", "2026-11-02").put("reads", 0);
            if (i == 2) row.put("date", "2026-11-03").put("report_markdown", "复盘报告完整正文");
            if (i == 3) row.put("rules", new JSONArray().put(new JSONObject().put("id", "rule-1").put("text", "合成创作规则")));
            if (i == 4) row.put("name", "合成对标账号");
            if (i == 5) row.put("benchmark_account_id", id(base + 4));
            if (i == 6) row.put("note_date", "2026-11-04");
            if (i == 7) row.put("platform_notice", JSONObject.NULL).put("is_featured_author", false);
            data.put(ContentReviewLocalStore.KEYS[i], new JSONArray().put(row));
        }
        data.getJSONArray("articles").put(new JSONObject().put("id", id(base + 8)).put("account", account)
                .put("content_hash", SCOPE_B).put("title", "合成第二篇文章").put("content", "第二条完整正文"));
        return data;
    }
    private static JSONObject report(String id, String author, String content, String created) throws Exception {
        return new JSONObject().put("id", id).put("author", author).put("content", content)
                .put("created_at", created).put("content_hash", "synthetic-opaque-server-hash");
    }
    private static JSONObject reminder(String day, int index, String summary) throws Exception {
        return new JSONObject().put("date", day).put("can_edit", false).put("items", new JSONArray().put(
                new JSONObject().put("id", id(index)).put("date", day).put("summary", summary)
                        .put("source_key", "synthetic:reminder").put("deleted", false).put("deleted_at", JSONObject.NULL)
                        .put("can_edit", false).put("content_hash", SCOPE_A)
                        .put("created_at", day + "T00:00:00Z").put("updated_at", day + "T01:23:45Z")));
    }
    private static JSONObject diagnosisRow(int index, String text) throws Exception {
        return new JSONObject().put("id", id(index)).put("account", "V字").put("status", "succeeded")
                .put("stage", "succeeded").put("elapsed_ms", 123456).put("provider_calls", 1).put("mode", "full")
                .put("baseline_run_id", JSONObject.NULL).put("beijing_date", "2026-11-09")
                .put("created_at", "2026-11-08T16:01:02Z").put("completed_at", "2026-11-08T16:03:05Z")
                .put("report_markdown", text).put("model", "synthetic-model").put("instruction_version", 2)
                .put("released_at", JSONObject.NULL).put("error_code", JSONObject.NULL).put("error_message", JSONObject.NULL);
    }
    private static JSONObject revision(JSONObject row, long time) throws Exception {
        return new JSONObject().put("run_id", row.getString("id")).put("sha256", JsonUtil.sha256(row))
                .put("imported_at", time).put("data", copy(row));
    }
    private static JSONObject copy(JSONObject value) throws Exception { return new JSONObject(value.toString()); }
    private static String id(int value) { return String.format(Locale.ROOT, "00000000-0000-4000-8000-%012d", value); }
    private static String repeat(char value, int count) { char[] chars = new char[count]; Arrays.fill(chars, value); return new String(chars); }
    private File directory() throws Exception { return new File(temporary.newFolder(), NativeBackupArchiveStore.DIRECTORY_NAME); }
    private static JSONObject data(JSONObject modules, String key, int index) throws Exception { return entries(modules, key).getJSONObject(index).getJSONObject("data"); }
    private static JSONObject row(JSONObject modules, String key, String collection) throws Exception { return data(modules, key, 0).getJSONArray(collection).getJSONObject(0); }
    private static RecoveredModulesCatalog.Group group(RecoveredModulesCatalog catalog, String name) {
        for (RecoveredModulesCatalog.Group group : catalog.groups) if (name.equals(group.name)) return group;
        throw new AssertionError("Missing group: " + name);
    }
    private static String part(RecoveredModulesCatalog.Record record, String name) {
        for (RecoveredModulesCatalog.Part part : record.parts) if (name.equals(part.name)) return part.text;
        throw new AssertionError("Missing part: " + name);
    }
    private static String allText(RecoveredModulesCatalog catalog) {
        StringBuilder out = new StringBuilder(catalog.summary);
        for (RecoveredModulesCatalog.Group group : catalog.groups) {
            out.append(group.name);
            for (RecoveredModulesCatalog.Record record : group.records) {
                out.append(record.title).append(record.date);
                for (RecoveredModulesCatalog.Part part : record.parts) out.append(part.name).append(part.text);
            }
        }
        return out.toString();
    }
    private RecoveredModulesCatalog read(JSONObject modules) throws Exception {
        File dir = directory(); return RecoveredModulesCatalog.read(dir, saveArchive(dir, root(modules)));
    }
    private interface Checked { void run() throws Exception; }
    private static Exception rejected(Checked action) throws Exception {
        try { action.run(); fail("Expected rejection, never a partial catalog"); return null; }
        catch (Exception expected) { assertNotNull(expected.getMessage()); return expected; }
    }
    private static void immutable(Checked action) throws Exception {
        try { action.run(); fail("Expected immutable collection"); } catch (UnsupportedOperationException expected) { }
    }
    private void rejectsModules(JSONObject modules) throws Exception {
        File dir = directory(); byte[] bytes = source(root(modules)); String id = saveArchive(dir, bytes);
        File saved = new File(dir, id + ".hdbarchive"); byte[] archive = Files.readAllBytes(saved.toPath());
        rejected(() -> RecoveredModulesCatalog.read(dir, id));
        assertArrayEquals(bytes, NativeBackupArchiveStore.readOriginal(dir, id));
        assertArrayEquals(archive, Files.readAllBytes(saved.toPath()));
        assertEquals(1, NativeBackupArchiveStore.list(dir).entries().size());
    }

    @Test public void allFourModulesEveryReviewCollectionAllDaysAndEverySourceAreVisible() throws Exception {
        RecoveredModulesCatalog catalog = read(fullModules());
        assertEquals(23, catalog.groups.size()); assertEquals(28, catalog.recordCount);
        for (String account : new String[]{ACCOUNT, OTHER_ACCOUNT}) {
            for (int i = 0; i < REVIEW_NAMES.length; i++) {
                RecoveredModulesCatalog.Group group = group(catalog, "复盘 · " + account + " · " + REVIEW_NAMES[i]);
                assertEquals(i == 0 ? 2 : 1, group.records.size());
                assertEquals(account, part(group.records.get(0), "account"));
            }
        }
        assertEquals(3, group(catalog, "AI 日报 · 全部已保存汇报").records.size());
        assertEquals(1, group(catalog, "提醒 · 2024-02-29").records.size());
        assertEquals(1, group(catalog, "提醒 · 2026-11-09").records.size());
        assertEquals(2, group(catalog, "诊断 · 来源 1 · 历史版本").records.size());
        assertEquals(1, group(catalog, "诊断 · 来源 2 · 当前记录").records.size());
        assertTrue(catalog.summary.contains("复盘：2 组"));
        assertTrue(catalog.summary.contains("AI 日报：1 组"));
        assertTrue(catalog.summary.contains("提醒：2 组"));
        assertTrue(catalog.summary.contains("诊断：2 组"));
        assertFalse(allText(catalog).contains("核心草稿不属于模块目录"));
    }
    @Test public void historicalDatesUnknownReportDateAndOriginalTimeValuesAreNeverReassignedToToday() throws Exception {
        RecoveredModulesCatalog catalog = read(fullModules());
        assertEquals("2026-11-01T01:02:03Z", group(catalog, "复盘 · " + ACCOUNT + " · 文章").records.get(0).date);
        assertEquals("2026-11-02", group(catalog, "复盘 · " + ACCOUNT + " · 数据快照").records.get(0).date);
        assertEquals("2026-11-03", group(catalog, "复盘 · " + ACCOUNT + " · 复盘报告").records.get(0).date);
        assertEquals("2026-11-04", group(catalog, "复盘 · " + ACCOUNT + " · 观察笔记").records.get(0).date);
        assertEquals("", group(catalog, "复盘 · " + ACCOUNT + " · 文章").records.get(1).date);
        RecoveredModulesCatalog.Group reports = group(catalog, "AI 日报 · 全部已保存汇报");
        assertEquals("unknown-original-time", reports.records.get(1).date);
        assertEquals("2024-03-01T01:00:00Z", reports.records.get(2).date);
        assertEquals("2024-02-29\n旧日报", part(reports.records.get(2), "content"));
        assertEquals("2024-02-29", group(catalog, "提醒 · 2024-02-29").records.get(0).date);
        assertEquals("2024-02-29T01:23:45Z", part(group(catalog, "提醒 · 2024-02-29").records.get(0), "updated_at"));
        assertEquals("2026-11-09", group(catalog, "诊断 · 来源 1 · 当前记录").records.get(0).date);
    }
    @Test public void currentAndHistoricalDiagnosisAreSeparateAndNonSelectedScopeRemainsAvailable() throws Exception {
        RecoveredModulesCatalog catalog = read(fullModules());
        assertEquals("# 新诊断\n完整报告", part(group(catalog, "诊断 · 来源 1 · 当前记录").records.get(0), "report_markdown"));
        RecoveredModulesCatalog.Group history = group(catalog, "诊断 · 来源 1 · 历史版本");
        assertEquals("# 旧诊断\r\n原文😀  ", part(history.records.get(0), "report_markdown"));
        assertEquals("# 新诊断\n完整报告", part(history.records.get(1), "report_markdown"));
        assertEquals(part(history.records.get(0), "id"), part(history.records.get(1), "id"));
        RecoveredModulesCatalog.Record running = group(catalog, "诊断 · 来源 2 · 当前记录").records.get(0);
        assertEquals("running", part(running, "status")); assertEquals("awaiting_provider", part(running, "stage"));
        assertEquals("", part(running, "report_markdown"));
    }
    @Test public void absentModulesPresentEmptyModulesAndPresentEmptyCollectionsRemainDistinct() throws Exception {
        RecoveredModulesCatalog absent = read(absentModules());
        assertEquals(0, absent.recordCount); assertTrue(absent.groups.isEmpty());
        for (String name : new String[]{"复盘", "AI 日报", "提醒", "诊断"})
            assertTrue(absent.summary.contains(name + "：未保存"));
        JSONObject empty = absentModules();
        for (String key : MODULES) empty.getJSONObject(key).put("status", "present");
        empty.getJSONObject("diagnosis").put("selected_scope", "");
        RecoveredModulesCatalog present = read(empty);
        assertEquals(0, present.recordCount); assertTrue(present.groups.isEmpty());
        assertTrue(present.summary.contains("复盘：0 组"));
        JSONObject collections = fullModules();
        for (int i = 0; i < 2; i++) for (String key : ContentReviewLocalStore.KEYS) data(collections, "review", i).put(key, new JSONArray());
        data(collections, "ai_reports", 0).put("items", new JSONArray());
        for (int i = 0; i < 2; i++) {
            data(collections, "reminders", i).put("items", new JSONArray());
            data(collections, "diagnosis", i).put("items", new JSONArray()).put("revisions", new JSONArray());
        }
        RecoveredModulesCatalog retainedEmpty = read(collections);
        assertEquals(0, retainedEmpty.recordCount); assertEquals(23, retainedEmpty.groups.size());
        for (RecoveredModulesCatalog.Group group : retainedEmpty.groups) assertTrue(group.records.isEmpty());
    }
    @Test public void exactArchiveBytesAndFingerprintSurviveReadingAndReExport() throws Exception {
        File dir = directory(); JSONObject root = fixture();
        root.put("unknown_root", new JSONObject().put("private_future", HIDDEN));
        byte[] original = source(root); String id = saveArchive(dir, original);
        File saved = new File(dir, id + ".hdbarchive"); byte[] before = Files.readAllBytes(saved.toPath()); String[] beforeNames = dir.list(); Arrays.sort(beforeNames);
        RecoveredModulesCatalog catalog = RecoveredModulesCatalog.read(dir, id);
        NativeBackupArchive archive = NativeBackupArchiveStore.read(dir, id);
        assertEquals(id, catalog.archiveId); assertEquals(archive.sourceSha256(), catalog.fingerprint);
        assertEquals(hex(MessageDigest.getInstance("SHA-256").digest(original)), catalog.fingerprint);
        assertEquals(EXPORTED_AT, catalog.exportedAt);
        ByteArrayOutputStream exported = new ByteArrayOutputStream(); NativeBackupArchiveStore.exportOriginal(dir, id, exported);
        assertArrayEquals(original, exported.toByteArray()); assertArrayEquals(original, NativeBackupArchiveStore.readOriginal(dir, id));
        assertArrayEquals(before, Files.readAllBytes(saved.toPath())); String[] afterNames = dir.list(); Arrays.sort(afterNames); assertArrayEquals(beforeNames, afterNames);
        assertFalse(allText(catalog).contains(HIDDEN));
    }
    @Test public void readingCannotChangeSiblingActiveFilesOrCreateDatabaseCacheOrNotifications() throws Exception {
        File dir = directory(), owner = dir.getParentFile();
        Map<String, byte[]> originals = new LinkedHashMap<>();
        for (String path : new String[]{"active-repository.json", "native-local-ai-reports-v1.json", "native-content-review-v1/sentinel.json",
                "native-local-reminders-v1/sentinel.json", "databases/diagnosis-synthetic.db", "auth-prefs.xml", "notification-plan.json"}) {
            File file = new File(owner, path); file.getParentFile().mkdirs();
            byte[] bytes = ("synthetic sentinel " + path + "\r\n😀").getBytes(StandardCharsets.UTF_8);
            Files.write(file.toPath(), bytes); originals.put(path, bytes);
        }
        String id = saveArchive(dir, fixture()); Map<String, byte[]> before = snapshot(owner);
        RecoveredModulesCatalog.read(dir, id); RecoveredModulesCatalog.read(dir, id);
        Map<String, byte[]> after = snapshot(owner); assertEquals(before.keySet(), after.keySet());
        for (String path : before.keySet()) assertArrayEquals(path, before.get(path), after.get(path));
        for (String path : originals.keySet()) assertArrayEquals(originals.get(path), Files.readAllBytes(new File(owner, path).toPath()));
    }
    @Test public void displayHeadingsAreSanitizedAndTruncatedWithoutTouchingFullFields() throws Exception {
        JSONObject modules = fullModules(); JSONObject article = row(modules, "review", "articles");
        String originalTitle = "标题\n\t\u0001\u202e" + repeat('鱼', 96) + "😀尾部";
        String originalBody = "\u0000\u0001\u202e\r\n\t" + LONG_TEXT + "e\u0301é";
        article.put("title", originalTitle).put("content", originalBody);
        RecoveredModulesCatalog.Record item = group(read(modules), "复盘 · " + ACCOUNT + " · 文章").records.get(0);
        assertTrue(item.title.endsWith("…")); assertEquals(101, item.title.codePointCount(0, item.title.length()));
        for (int at = 0; at < item.title.length();) { int cp = item.title.codePointAt(at); at += Character.charCount(cp);
            assertFalse(Character.isISOControl(cp)); assertNotEquals(Character.FORMAT, Character.getType(cp)); }
        assertEquals(originalTitle, part(item, "title")); assertEquals(originalBody, part(item, "content"));
        assertEquals(HTML_TEXT, part(item, "notes")); assertEquals("", part(item, "summary"));
    }
    @Test public void emptyNullAbsentZeroAndFalseValuesAreNotConflated() throws Exception {
        RecoveredModulesCatalog catalog = read(fullModules());
        assertEquals("", part(group(catalog, "复盘 · " + ACCOUNT + " · 文章").records.get(0), "summary"));
        assertEquals("0", part(group(catalog, "复盘 · " + ACCOUNT + " · 数据快照").records.get(0), "reads"));
        RecoveredModulesCatalog.Record health = group(catalog, "复盘 · " + ACCOUNT + " · 账号健康").records.get(0);
        assertTrue(part(health, "platform_notice").contains("JSON null"));
        for (RecoveredModulesCatalog.Part field : health.parts) if ("platform_notice".equals(field.name)) assertFalse(field.copyable);
        for (RecoveredModulesCatalog.Part field : group(catalog, "复盘 · " + ACCOUNT + " · 文章").records.get(0).parts)
            if ("summary".equals(field.name)) assertTrue(field.copyable);
        assertEquals("false", part(health, "is_featured_author"));
        for (RecoveredModulesCatalog.Part part : health.parts) assertNotEquals("revenue", part.name);
        assertEquals("", part(group(catalog, "提醒 · 2026-11-09").records.get(0), "summary"));
    }
    @Test public void whitelistHidesCredentialLikeMetadataAtEveryDepthWithoutScrubbingLiteralContent() throws Exception {
        JSONObject modules = fullModules(); JSONObject article = row(modules, "review", "articles");
        for (String key : new String[]{"password", "access_token", "refresh_token", "cookies", "authorization", "api_key", "private_key",
                "headers", "wire", "upload_consented", "workspace", "provenance", "unknown_future"}) article.put(key, HIDDEN);
        article.put("metrics", new JSONObject().put("readsMedian", 42).put("token", HIDDEN)
                .put("authorization", new JSONObject().put("text", HIDDEN))
                .put("evidence", new JSONObject().put("text", "合成可见证据").put("password", HIDDEN)));
        article.put("tags", new JSONArray().put("合成标签").put(new JSONObject().put("name", "合成标签名称").put("session", HIDDEN)));
        article.put("summary", "正文里的 access_token 字样按原文保留，不是执行许可");
        entries(modules, "review").getJSONObject(0).getJSONObject("provenance").put("text", HIDDEN).put("authorization", HIDDEN);
        data(modules, "ai_reports", 0).put("access_token", HIDDEN);
        modules.put("future_metadata", new JSONObject().put("title", HIDDEN));
        RecoveredModulesCatalog catalog = read(modules); String display = allText(catalog);
        assertFalse(display.contains(HIDDEN)); assertTrue(display.contains("合成可见证据")); assertTrue(display.contains("合成标签名称"));
        RecoveredModulesCatalog.Record item = group(catalog, "复盘 · " + ACCOUNT + " · 文章").records.get(0);
        assertEquals("42", part(item, "metrics / readsMedian"));
        assertEquals("正文里的 access_token 字样按原文保留，不是执行许可", part(item, "summary"));
        assertTrue(new String(source(root(modules)), StandardCharsets.UTF_8).contains(HIDDEN));
    }
    @Test public void returnedListsAreImmutableAndFreshReadsAreDetached() throws Exception {
        File dir = directory(); JSONObject original = fixture(); String id = saveArchive(dir, original);
        RecoveredModulesCatalog first = RecoveredModulesCatalog.read(dir, id), second = RecoveredModulesCatalog.read(dir, id);
        immutable(() -> first.groups.clear()); immutable(() -> first.groups.get(0).records.clear());
        immutable(() -> first.groups.get(0).records.get(0).parts.clear());
        original.getJSONObject("independent_modules").getJSONObject("review").put("entries", new JSONArray());
        assertEquals(28, first.recordCount); assertEquals(allText(first), allText(second)); assertNotSame(first.groups, second.groups);
    }
    @Test public void coreOnlyAndWrongModuleContainerRejectWithoutRemovingTheOriginal() throws Exception {
        rejectsModules(null);
        for (Object bad : new Object[]{JSONObject.NULL, "not-an-object", new JSONArray(), 3}) {
            File dir = directory(); byte[] bytes = source(root(null).put("independent_modules", bad)); String id = saveArchive(dir, bytes);
            rejected(() -> RecoveredModulesCatalog.read(dir, id)); assertArrayEquals(bytes, NativeBackupArchiveStore.readOriginal(dir, id));
        }
    }
    @Test public void missingOrUnsupportedModuleFormatVersionAndCaptureTimesReject() throws Exception {
        for (Object bad : new Object[]{"future-format", JSONObject.NULL, 1}) { JSONObject m = fullModules(); m.put("format", bad); rejectsModules(m); }
        for (Object bad : new Object[]{0, 2, -1, "1", true, JSONObject.NULL, new JSONArray(), new JSONObject()}) {
            JSONObject m = fullModules(); m.put("version", bad); rejectsModules(m);
        }
        for (String key : new String[]{"format", "version", "capture_started_at", "capture_completed_at"}) {
            JSONObject m = fullModules(); m.remove(key); rejectsModules(m);
        }
        for (String key : new String[]{"capture_started_at", "capture_completed_at"})
            for (Object bad : new Object[]{JSONObject.NULL, 123, "", "not-a-time", repeat('x', 65)}) {
                JSONObject m = fullModules(); m.put(key, bad); rejectsModules(m);
            }
    }
    @Test public void everySectionRequiresItsStateTimestampEntriesAndCompleteEntryShape() throws Exception {
        for (String key : MODULES) {
            JSONObject missing = fullModules(); missing.remove(key); rejectsModules(missing);
            for (String field : new String[]{"status", "captured_at", "entries"}) {
                JSONObject m = fullModules(); m.getJSONObject(key).remove(field); rejectsModules(m);
            }
            for (Object bad : new Object[]{"partial", "", JSONObject.NULL, true}) {
                JSONObject m = fullModules(); m.getJSONObject(key).put("status", bad); rejectsModules(m);
            }
            JSONObject absentWithEntries = fullModules(); absentWithEntries.getJSONObject(key).put("status", "absent"); rejectsModules(absentWithEntries);
            JSONObject wrongTime = fullModules(); wrongTime.getJSONObject(key).put("captured_at", "invalid"); rejectsModules(wrongTime);
            JSONObject wrongContainer = fullModules(); wrongContainer.getJSONObject(key).put("entries", new JSONObject()); rejectsModules(wrongContainer);
            for (String field : new String[]{"identity", "data", "provenance", "saved_at"}) {
                JSONObject m = fullModules(); entries(m, key).getJSONObject(0).remove(field); rejectsModules(m);
            }
            for (Object bad : new Object[]{-1, "123", true, JSONObject.NULL, 1.5}) {
                JSONObject m = fullModules(); entries(m, key).getJSONObject(0).put("saved_at", bad); rejectsModules(m);
            }
        }
    }
    @Test public void duplicateModuleIdentitiesAndMalformedRowsRejectWholeCatalog() throws Exception {
        for (String key : MODULES) {
            JSONObject m = fullModules(); entries(m, key).put(copy(entries(m, key).getJSONObject(0))); rejectsModules(m);
            JSONObject bad = fullModules(); entries(bad, key).put("malformed-entry"); rejectsModules(bad);
        }
        for (String collection : ContentReviewLocalStore.KEYS) {
            JSONObject m = fullModules(); JSONArray rows = data(m, "review", 0).getJSONArray(collection); rows.put(copy(rows.getJSONObject(0))); rejectsModules(m);
            JSONObject bad = fullModules(); data(bad, "review", 0).getJSONArray(collection).put(5); rejectsModules(bad);
            JSONObject absent = fullModules(); data(absent, "review", 0).remove(collection); rejectsModules(absent);
        }
        for (String key : new String[]{"ai_reports", "reminders", "diagnosis"}) {
            JSONObject m = fullModules(); JSONArray rows = data(m, key, 0).getJSONArray("items"); rows.put(copy(rows.getJSONObject(0))); rejectsModules(m);
        }
    }
    @Test public void reviewAccountsAndArticleAndBenchmarkRelationshipsMustBeConsistent() throws Exception {
        JSONObject m = fullModules(); data(m, "review", 0).put("account", OTHER_ACCOUNT); rejectsModules(m);
        m = fullModules(); row(m, "review", "notes").put("account", OTHER_ACCOUNT); rejectsModules(m);
        m = fullModules(); row(m, "review", "snapshots").put("article_id", id(999)); rejectsModules(m);
        m = fullModules(); row(m, "review", "benchmarkArticles").put("benchmark_account_id", id(999)); rejectsModules(m);
        m = fullModules(); row(m, "review", "articles").put("content_hash", "invalid"); rejectsModules(m);
        m = fullModules(); data(m, "review", 0).put("read_revision", -1); rejectsModules(m);
    }
    @Test public void reportIdentityFieldsAndIncompletePaginationFailClosed() throws Exception {
        JSONObject m = fullModules(); entries(m, "ai_reports").getJSONObject(0).put("identity", "another"); rejectsModules(m);
        m = fullModules(); data(m, "ai_reports", 0).put("next_offset", 100); rejectsModules(m);
        m = fullModules(); data(m, "ai_reports", 0).put("loaded_pages", 0); rejectsModules(m);
        for (String field : new String[]{"id", "author", "content", "created_at", "content_hash"}) {
            m = fullModules(); row(m, "ai_reports", "items").put(field, JSONObject.NULL); rejectsModules(m);
        }
    }
    @Test public void reminderIdentityPayloadDayAndUpdatedAtMustAgreeAndBeValid() throws Exception {
        for (String day : new String[]{"2026-02-30", "not-a-day", "2026-2-03"}) {
            JSONObject m = fullModules(); entries(m, "reminders").getJSONObject(0).put("identity", day); rejectsModules(m);
        }
        JSONObject m = fullModules(); data(m, "reminders", 0).put("date", "2026-11-09"); rejectsModules(m);
        m = fullModules(); row(m, "reminders", "items").put("date", "2026-11-09"); rejectsModules(m);
        for (Object time : new Object[]{JSONObject.NULL, 123, "", "not-an-instant", "2024-02-29"}) {
            m = fullModules(); row(m, "reminders", "items").put("updated_at", time); rejectsModules(m);
        }
        m = fullModules(); row(m, "reminders", "items").put("deleted", true); rejectsModules(m);
    }
    @Test public void diagnosisScopesSelectionDatesAndCurrentCompletenessAreVerified() throws Exception {
        for (String scope : new String[]{"", repeat('g', 64), repeat('A', 64), "../scope"}) {
            JSONObject m = fullModules(); entries(m, "diagnosis").getJSONObject(0).put("identity", scope); rejectsModules(m);
        }
        for (Object selected : new Object[]{"", repeat('c', 64), JSONObject.NULL, 123}) {
            JSONObject m = fullModules(); m.getJSONObject("diagnosis").put("selected_scope", selected); rejectsModules(m);
        }
        JSONObject m = fullModules(); m.getJSONObject("diagnosis").remove("selected_scope"); rejectsModules(m);
        m = absentModules(); m.getJSONObject("diagnosis").put("status", "present").put("selected_scope", SCOPE_A); rejectsModules(m);
        m = fullModules(); row(m, "diagnosis", "items").put("beijing_date", "2026-11-08"); rejectsModules(m);
        m = fullModules(); row(m, "diagnosis", "items").put("report_markdown", ""); rejectsModules(m);
        m = fullModules(); data(m, "diagnosis", 0).remove("revisions"); rejectsModules(m);
    }
    @Test public void diagnosisRevisionDigestRunAssociationDuplicatesAndCoverageAreAllRequired() throws Exception {
        JSONObject m = fullModules(); data(m, "diagnosis", 0).getJSONArray("revisions").getJSONObject(0).put("sha256", SCOPE_B); rejectsModules(m);
        m = fullModules(); data(m, "diagnosis", 0).getJSONArray("revisions").getJSONObject(0).put("run_id", id(999)); rejectsModules(m);
        m = fullModules(); JSONObject wrongRun = diagnosisRow(999, "合成孤立历史");
        data(m, "diagnosis", 0).getJSONArray("revisions").put(revision(wrongRun, 13)); rejectsModules(m);
        m = fullModules(); JSONArray revisions = data(m, "diagnosis", 0).getJSONArray("revisions"); revisions.put(copy(revisions.getJSONObject(0))); rejectsModules(m);
        m = fullModules(); JSONArray onlyOld = new JSONArray().put(data(m, "diagnosis", 0).getJSONArray("revisions").getJSONObject(0));
        data(m, "diagnosis", 0).put("revisions", onlyOld); rejectsModules(m);
        m = fullModules(); data(m, "diagnosis", 0).getJSONArray("revisions").getJSONObject(0).getJSONObject("data").put("unknown_future", "changed"); rejectsModules(m);
        for (Object bad : new Object[]{-1, "10", true, JSONObject.NULL, 1.5}) {
            m = fullModules(); data(m, "diagnosis", 0).getJSONArray("revisions").getJSONObject(0).put("imported_at", bad); rejectsModules(m);
        }
    }
    @Test public void diagnosisCanonicalHashIgnoresObjectOrderButStillCoversUnknownOriginalFields() throws Exception {
        JSONObject m = fullModules(); JSONObject original = row(m, "diagnosis", "items").put("unknown_original", "完整保留");
        JSONObject reversed = new JSONObject(); java.util.List<String> keys = new java.util.ArrayList<>();
        java.util.Iterator<String> iterator = original.keys(); while (iterator.hasNext()) keys.add(iterator.next());
        java.util.Collections.reverse(keys); for (String key : keys) reversed.put(key, original.get(key));
        JSONObject latest = revision(reversed, 14); data(m, "diagnosis", 0).getJSONArray("revisions").put(latest);
        assertEquals(JsonUtil.sha256(original), latest.getString("sha256"));
        assertEquals(29, read(m).recordCount);
    }
    @Test public void malformedJsonDuplicateKeysAndEscapedDuplicateUnknownKeysNeverReachCatalog() throws Exception {
        String original = new String(source(fixture()), StandardCharsets.UTF_8);
        for (String text : new String[]{original + "{}", original.substring(0, original.lastIndexOf('}')),
                original.replace("\"independent_modules\": {", "\"independent_modules\": {\"version\":1,"),
                original.replace("\"independent_modules\": {", "\"independent_modules\": {\"future\":{\"a\":1,\"\\u0061\":2},")}) {
            assertNotEquals("Fixture substitution must exercise a different source", original, text);
            File dir = directory(); rejected(() -> saveArchive(dir, text.getBytes(StandardCharsets.UTF_8)));
            assertTrue(NativeBackupArchiveStore.list(dir).entries().isEmpty());
        }
    }
    @Test public void tamperedOrMissingArchiveRejectsAndDoesNotRepairOrOverwriteBytes() throws Exception {
        File dir = directory(); String id = saveArchive(dir, fixture()); File saved = new File(dir, id + ".hdbarchive");
        String[] beforeNames = dir.list(); Arrays.sort(beforeNames);
        byte[] corrupt = Files.readAllBytes(saved.toPath()); corrupt[corrupt.length - 5] ^= 1; Files.write(saved.toPath(), corrupt);
        rejected(() -> RecoveredModulesCatalog.read(dir, id)); assertArrayEquals(corrupt, Files.readAllBytes(saved.toPath()));
        rejected(() -> RecoveredModulesCatalog.read(dir, NativeBackupArchiveStore.newActionId()));
        rejected(() -> RecoveredModulesCatalog.read(dir, "../outside"));
        String[] afterNames = dir.list(); Arrays.sort(afterNames); assertArrayEquals(beforeNames, afterNames);
    }
    @Test public void excessiveKnownNestingAndFieldCountRejectRatherThanSilentlyTruncate() throws Exception {
        JSONObject m = fullModules(); JSONObject nested = new JSONObject().put("text", "leaf");
        for (int i = 0; i < 9; i++) nested = new JSONObject().put("evidence", nested);
        row(m, "review", "articles").put("findings", nested); rejectsModules(m);
        m = fullModules(); JSONArray tags = new JSONArray(); for (int i = 0; i < 10001; i++) tags.put("synthetic");
        row(m, "review", "articles").put("tags", tags); rejectsModules(m);
    }
    @Test public void unsafeModuleNumbersRejectWhileOrdinaryPreciseNumbersRemainVisible() throws Exception {
        JSONObject m = fullModules(); row(m, "review", "snapshots").put("reads", 9007199254740992L); rejectsModules(m);
        m = fullModules(); row(m, "review", "articles").put("metrics", new JSONObject().put("value", -9007199254740992L)); rejectsModules(m);
        m = fullModules(); row(m, "review", "snapshots").put("reads", 9007199254740991L);
        assertEquals("9007199254740991", part(group(read(m), "复盘 · " + ACCOUNT + " · 数据快照").records.get(0), "reads"));
    }
    @Test public void scalarFieldsCannotHideObjectsOrArraysAsThoughTheyWereAbsent() throws Exception {
        for (Object bad : new Object[]{new JSONObject().put("text", "hidden body"), new JSONArray().put("hidden body")}) {
            JSONObject m = fullModules(); row(m, "review", "articles").put("content", bad); rejectsModules(m);
            m = fullModules(); row(m, "review", "articles").put("reads", bad); rejectsModules(m);
        }
    }
    @Test public void dynamicArticleVerdictMapKeepsKnownLeafFieldsAndBlocksCredentialMetadata() throws Exception {
        JSONObject m = fullModules(); String article = id(100);
        row(m, "review", "reports").put("verdicts", new JSONObject().put(article, new JSONObject()
                .put("title", "合成文章判断").put("verdict", "保留选题").put("reason", "合成证据说明")
                .put("password", HIDDEN).put("access_token", HIDDEN))
                .put("credential-like-key", new JSONObject().put("title", HIDDEN)));
        RecoveredModulesCatalog catalog = read(m);
        RecoveredModulesCatalog.Record report = group(catalog, "复盘 · " + ACCOUNT + " · 复盘报告").records.get(0);
        assertEquals("合成文章判断", part(report, "verdicts / " + article + " / title"));
        assertEquals("保留选题", part(report, "verdicts / " + article + " / verdict"));
        assertEquals("合成证据说明", part(report, "verdicts / " + article + " / reason"));
        assertFalse(allText(catalog).contains(HIDDEN));
    }
    @Test public void titlePatternsAcceptOriginalStringArraysAndKnownObjectLeaves() throws Exception {
        JSONObject m = fullModules();
        row(m, "review", "benchmarkAccounts").put("title_patterns", new JSONArray().put("合成标题模式一")
                .put(new JSONObject().put("title", "合成标题模式二").put("reason", "合成说明").put("password", HIDDEN)));
        RecoveredModulesCatalog catalog = read(m);
        RecoveredModulesCatalog.Record account = group(catalog, "复盘 · " + ACCOUNT + " · 对标账号").records.get(0);
        assertEquals("合成标题模式一", part(account, "title_patterns [1]"));
        assertEquals("合成标题模式二", part(account, "title_patterns [2] / title"));
        assertEquals("合成说明", part(account, "title_patterns [2] / reason"));
        assertFalse(allText(catalog).contains(HIDDEN));
        m = fullModules(); row(m, "review", "benchmarkAccounts").put("title_patterns", "旧版字符串模式原文");
        assertEquals("旧版字符串模式原文", part(group(read(m), "复盘 · " + ACCOUNT + " · 对标账号").records.get(0), "title_patterns"));
    }
    @Test public void rawModuleNumericsRejectOverflowUnderflowAndRoundingBeforeJsonCanChangeThem() throws Exception {
        for (String token : new String[]{"1e-999", "1e999", "0.1234567890123456789", "9007199254740992",
                "-9007199254740992", "1." + repeat('0', 126) + "1"}) {
            JSONObject m = fullModules(); row(m, "review", "snapshots").put("revenue", "RAW_NUMBER_TOKEN");
            byte[] bytes = new String(source(root(m)), StandardCharsets.UTF_8)
                    .replace("\"RAW_NUMBER_TOKEN\"", token).getBytes(StandardCharsets.UTF_8);
            File dir = directory(); String id = saveArchive(dir, bytes);
            rejected(() -> RecoveredModulesCatalog.read(dir, id));
            assertArrayEquals(bytes, NativeBackupArchiveStore.readOriginal(dir, id));
        }
    }
    @Test public void moduleNumberGuardDoesNotInterpretQuotedDigitsOrRejectUnknownCoreNumerics() throws Exception {
        JSONObject root = fixture();
        root.getJSONObject("state").put("unknown_large_number", Long.MAX_VALUE)
                .put("unknown_numeric_text", "RAW_CORE_NUMBER_TOKEN");
        row(root.getJSONObject("independent_modules"), "review", "articles").put("content", "1e-999 0.1234567890123456789");
        row(root.getJSONObject("independent_modules"), "review", "snapshots").put("revenue", 0.125);
        byte[] bytes = new String(source(root), StandardCharsets.UTF_8).replace("\"RAW_CORE_NUMBER_TOKEN\"", "1e999")
                .getBytes(StandardCharsets.UTF_8);
        File dir = directory(); String id = saveArchive(dir, bytes); RecoveredModulesCatalog catalog = RecoveredModulesCatalog.read(dir, id);
        assertEquals("1e-999 0.1234567890123456789", part(group(catalog, "复盘 · " + ACCOUNT + " · 文章").records.get(0), "content"));
        assertEquals("0.125", part(group(catalog, "复盘 · " + ACCOUNT + " · 数据快照").records.get(0), "revenue"));
        assertArrayEquals(bytes, NativeBackupArchiveStore.readOriginal(dir, id));
    }
    @Test public void interruptionKeepsFlagAndOriginalArchiveAndLaterReadWorks() throws Exception {
        File dir = directory(); byte[] original = source(fixture()); String id = saveArchive(dir, original);
        Thread.currentThread().interrupt();
        try { rejected(() -> RecoveredModulesCatalog.read(dir, id)); assertTrue(Thread.currentThread().isInterrupted()); }
        finally { Thread.interrupted(); }
        assertArrayEquals(original, NativeBackupArchiveStore.readOriginal(dir, id));
        assertEquals(28, RecoveredModulesCatalog.read(dir, id).recordCount);
    }
    private static String hex(byte[] bytes) { StringBuilder out = new StringBuilder(); for (byte value : bytes) out.append(String.format(Locale.ROOT, "%02x", value & 255)); return out.toString(); }
    private static Map<String, byte[]> snapshot(File root) throws Exception {
        Map<String, byte[]> result = new LinkedHashMap<>(); collect(root, root, result); return result;
    }
    private static void collect(File root, File file, Map<String, byte[]> result) throws Exception {
        if (file.isDirectory()) { File[] children = file.listFiles(); assertNotNull(children); Arrays.sort(children); for (File child : children) collect(root, child, result); }
        else result.put(root.toPath().relativize(file.toPath()).toString(), Files.readAllBytes(file.toPath()));
    }
}
