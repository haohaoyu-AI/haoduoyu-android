package xyz.haoduoyu.personal.modules;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.nio.charset.StandardCharsets;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import xyz.haoduoyu.personal.offline.NativeBackupArchive;
import xyz.haoduoyu.personal.offline.NativeBackupArchiveStore;
import xyz.haoduoyu.personal.offline.NativeBackupInspection;
import static org.junit.Assert.*;

/** Pure synthetic selected-unit contracts and inert archive projections. Never opens an active store. */
public final class SelectedModuleBackupTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();
    private static final String[] MODULES = {"review", "ai_reports", "reminders", "diagnosis"};
    public static JSONObject fixture(String module) throws Exception {
        JSONObject section = RecoveredModulesCatalogTest.fullModules().getJSONObject(module);
        JSONObject entry = section.getJSONArray("entries").getJSONObject(0);
        section.put("entries", new JSONArray().put(entry));
        if ("diagnosis".equals(module)) section.put("selected_scope_included", false);
        return SelectedModuleBackup.document(module, entry.getString("identity"), section, RecoveredModulesCatalogTest.EXPORTED_AT);
    }
    private File directory() throws Exception { return new File(temporary.newFolder(), NativeBackupArchiveStore.DIRECTORY_NAME); }
    private interface Checked { void run() throws Exception; }
    private static void rejected(Checked action) throws Exception {
        try { action.run(); fail("Expected rejection"); } catch (Exception expected) { assertNotNull(expected.getMessage()); }
    }
    private static JSONObject section(JSONObject doc) throws Exception { return doc.getJSONObject("module_copy"); }
    private static JSONObject entry(JSONObject doc) throws Exception { return section(doc).getJSONArray("entries").getJSONObject(0); }
    private static JSONObject data(JSONObject doc) throws Exception { return entry(doc).getJSONObject("data"); }

    @Test public void allFourFamiliesDeclareOnlyOneCompleteSelectedUnitAndNoCore() throws Exception {
        for (String module : MODULES) {
            JSONObject doc = fixture(module); SelectedModuleBackup.validate(doc);
            assertEquals(SelectedModuleBackup.FORMAT, doc.getString("format")); assertEquals(1, doc.getInt("version"));
            assertFalse(doc.has("state")); assertFalse(doc.has("independent_modules"));
            assertEquals("present", section(doc).getString("status")); assertEquals(1, section(doc).getJSONArray("entries").length());
            assertEquals(module, doc.getJSONObject("coverage").getString("module"));
            assertEquals("not_included", doc.getJSONObject("coverage").getString("core"));
            assertEquals("not_included_not_checked", doc.getJSONObject("coverage").getString("other_units"));
            assertEquals("not_included_not_checked", doc.getJSONObject("coverage").getString("other_modules"));
            for (String other : MODULES) assertFalse(section(doc).has(other));
        }
    }
    @Test public void documentIsDetachedAndValidationNeverMutatesTheInput() throws Exception {
        JSONObject original = section(fixture("ai_reports")); String before = original.toString();
        JSONObject doc = SelectedModuleBackup.document("ai_reports", "ai_reports", original, RecoveredModulesCatalogTest.EXPORTED_AT);
        assertEquals(before, original.toString()); String frozen = doc.toString(); SelectedModuleBackup.validate(doc); assertEquals(frozen, doc.toString());
        original.getJSONArray("entries").getJSONObject(0).getJSONObject("data").getJSONArray("items").getJSONObject(0).put("content", "changed after freeze");
        assertEquals(frozen, doc.toString());
    }
    @Test public void missingAbsentNullAndMultipleUnitsAreNotValidEmptyCollections() throws Exception {
        for (String module : MODULES) {
            JSONObject missing = fixture(module); missing.remove("module_copy"); rejected(() -> SelectedModuleBackup.validate(missing));
            JSONObject absent = fixture(module); section(absent).put("status", "absent"); rejected(() -> SelectedModuleBackup.validate(absent));
            JSONObject zero = fixture(module); section(zero).put("entries", new JSONArray()); rejected(() -> SelectedModuleBackup.validate(zero));
            JSONObject two = fixture(module); section(two).getJSONArray("entries").put(entry(two)); rejected(() -> SelectedModuleBackup.validate(two));
            JSONObject nul = fixture(module); section(nul).put("entries", new JSONArray().put(JSONObject.NULL)); rejected(() -> SelectedModuleBackup.validate(nul));
        }
    }
    @Test public void genuineEmptyBusinessDataStillHasOnePresentUnit() throws Exception {
        for (String module : MODULES) {
            JSONObject doc = fixture(module), data = data(doc);
            if ("review".equals(module)) for (String key : ContentReviewLocalStore.KEYS) data.put(key, new JSONArray());
            else { data.put("items", new JSONArray()); if ("diagnosis".equals(module)) data.put("revisions", new JSONArray()); }
            SelectedModuleBackup.validate(doc); File dir = directory(); String id = RecoveredModulesCatalogTest.saveArchive(dir, doc);
            RecoveredModulesCatalog catalog = RecoveredModulesCatalog.read(dir, id); assertEquals(0, catalog.recordCount);
            assertTrue(catalog.summary.contains("未包含、未检查")); assertFalse(catalog.summary.contains("未保存"));
            assertEquals("present", section(doc).getString("status")); assertEquals(1, section(doc).getJSONArray("entries").length());
        }
    }
    @Test public void coverageValuesVersionIdentityAndForeignContainersFailClosed() throws Exception {
        for (String key : new String[]{"kind", "core", "module", "identity", "other_units", "other_modules"}) {
            JSONObject doc = fixture("review"); doc.getJSONObject("coverage").put(key, "wrong"); rejected(() -> SelectedModuleBackup.validate(doc));
            JSONObject missing = fixture("review"); missing.getJSONObject("coverage").remove(key); rejected(() -> SelectedModuleBackup.validate(missing));
        }
        JSONObject extra = fixture("review"); extra.getJSONObject("coverage").put("other_claim", true); rejected(() -> SelectedModuleBackup.validate(extra));
        for (String key : new String[]{"state", "independent_modules", "review", "ai_reports", "reminders", "diagnosis"}) {
            JSONObject doc = fixture("review"); doc.put(key, new JSONObject()); rejected(() -> SelectedModuleBackup.validate(doc));
            JSONObject nested = fixture("review"); section(nested).put(key, new JSONObject()); rejected(() -> SelectedModuleBackup.validate(nested));
        }
        for (Object version : new Object[]{2, 1.0, "1", JSONObject.NULL}) { JSONObject doc = fixture("review"); doc.put("version", version); rejected(() -> SelectedModuleBackup.validate(doc)); }
        JSONObject mismatch = fixture("review"); entry(mismatch).put("identity", "another-account"); rejected(() -> SelectedModuleBackup.validate(mismatch));
    }
    @Test public void completeBusinessSemanticsAreValidatedNotOnlyTheEnvelope() throws Exception {
        JSONObject review = fixture("review"); data(review).remove("accountHealth"); rejected(() -> SelectedModuleBackup.validate(review));
        JSONObject crossAccount = fixture("review"); data(crossAccount).getJSONArray("articles").getJSONObject(0).put("account", "other"); rejected(() -> SelectedModuleBackup.validate(crossAccount));
        JSONObject reports = fixture("ai_reports"); data(reports).put("next_offset", 20); rejected(() -> SelectedModuleBackup.validate(reports));
        JSONObject reminders = fixture("reminders"); reminders.getJSONObject("coverage").put("identity", "2026-11-09"); entry(reminders).put("identity", "2026-11-09"); rejected(() -> SelectedModuleBackup.validate(reminders));
        JSONObject diagnosis = fixture("diagnosis"); data(diagnosis).put("revisions", new JSONArray()); rejected(() -> SelectedModuleBackup.validate(diagnosis));
        JSONObject duplicate = fixture("diagnosis"); data(duplicate).getJSONArray("revisions").put(data(duplicate).getJSONArray("revisions").getJSONObject(0)); rejected(() -> SelectedModuleBackup.validate(duplicate));
    }
    @Test public void diagnosticSelectionOutsideExportIsPreservedNotInvented() throws Exception {
        JSONObject doc = fixture("diagnosis"); assertEquals(RecoveredModulesCatalogTest.SCOPE_B, section(doc).getString("selected_scope"));
        assertEquals(RecoveredModulesCatalogTest.SCOPE_A, entry(doc).getString("identity")); assertFalse(section(doc).getBoolean("selected_scope_included"));
        String before = doc.toString(); SelectedModuleBackup.validate(doc); assertEquals(before, doc.toString());
        File dir = directory(); String id = RecoveredModulesCatalogTest.saveArchive(dir, doc); RecoveredModulesCatalog cat = RecoveredModulesCatalog.read(dir, id);
        assertEquals(3, cat.recordCount); assertEquals(2, cat.groups.size()); assertTrue(cat.summary.contains("未包含在本文件内"));
        section(doc).put("selected_scope_included", true); rejected(() -> SelectedModuleBackup.validate(doc));
        section(doc).put("selected_scope", RecoveredModulesCatalogTest.SCOPE_A); SelectedModuleBackup.validate(doc);
        section(doc).remove("selected_scope_included"); rejected(() -> SelectedModuleBackup.validate(doc));
        JSONObject other = fixture("review"); section(other).put("selected_scope", RecoveredModulesCatalogTest.SCOPE_B); rejected(() -> SelectedModuleBackup.validate(other));
    }
    @Test public void selectedCatalogNeverShowsOtherScopesOrInventedCoreCounts() throws Exception {
        int[] groups = {8, 1, 1, 2}, rows = {9, 3, 1, 3};
        for (int i = 0; i < MODULES.length; i++) {
            JSONObject doc = fixture(MODULES[i]); File dir = directory(); String id = RecoveredModulesCatalogTest.saveArchive(dir, doc);
            NativeBackupArchive archive = NativeBackupArchiveStore.read(dir, id); assertFalse(archive.statistics().hasCore());
            assertEquals(SelectedModuleBackup.FORMAT, archive.statistics().format()); assertEquals(MODULES[i], archive.statistics().module());
            assertEquals(doc.getJSONObject("coverage").getString("identity"), archive.statistics().identity());
            assertTrue(archive.summary().contains("核心记录未包含")); assertFalse(archive.summary().contains("实体 0")); assertFalse(archive.summary().contains("主队列 0"));
            RecoveredModulesCatalog cat = RecoveredModulesCatalog.read(dir, id); assertEquals(groups[i], cat.groups.size()); assertEquals(rows[i], cat.recordCount);
            for (RecoveredModulesCatalog.Group group : cat.groups) assertFalse(group.name.contains(RecoveredModulesCatalogTest.OTHER_ACCOUNT));
        }
    }
    @Test public void hugeUnknownRootNumbersWhitespaceAndAllUnknownDataRemainExactRawBytes() throws Exception {
        JSONObject doc = fixture("review"); data(doc).put("unknown_future", new JSONObject().put("literal", "😀\r\n  unchanged"));
        String raw = " \n{\"unknown_number\":1234567890123456789012345678901234567890,\"unknown_exp\":1e999999,"
                + doc.toString(2).substring(1) + "\r\n\t ";
        byte[] bytes = raw.getBytes(StandardCharsets.UTF_8); File dir = directory(); String id = RecoveredModulesCatalogTest.saveArchive(dir, bytes);
        assertEquals(9, RecoveredModulesCatalog.read(dir, id).recordCount); assertArrayEquals(bytes, NativeBackupArchiveStore.readOriginal(dir, id));
        ByteArrayOutputStream out = new ByteArrayOutputStream(); NativeBackupArchiveStore.exportOriginal(dir, id, out); assertArrayEquals(bytes, out.toByteArray());
        rejected(() -> NativeBackupInspection.inspect(bytes));
    }
    @Test public void numericRoundingInsideSelectedSubtreePreventsDisplayButPreservesOriginal() throws Exception {
        for (String number : new String[]{"9007199254740993", "0.1234567890123456789", "1e-999"}) {
            JSONObject doc = fixture("review"); data(doc).put("future_number", "REPLACE_NUMBER");
            byte[] original = doc.toString().replace("\"REPLACE_NUMBER\"", number).getBytes(StandardCharsets.UTF_8);
            File dir = directory(); String id = RecoveredModulesCatalogTest.saveArchive(dir, original);
            rejected(() -> RecoveredModulesCatalog.read(dir, id)); assertArrayEquals(original, NativeBackupArchiveStore.readOriginal(dir, id));
        }
    }
    @Test public void legacyCombinedAndCoreOnlyStillRetainTheirOriginalCoverage() throws Exception {
        File dir = directory(); String combined = RecoveredModulesCatalogTest.saveArchive(dir, RecoveredModulesCatalogTest.fixture());
        NativeBackupArchive archive = NativeBackupArchiveStore.read(dir, combined); assertTrue(archive.statistics().hasCore());
        assertEquals("haoduoyu-native-backup", archive.statistics().format()); assertTrue(archive.summary().contains("实体 0"));
        assertFalse(RecoveredModulesCatalog.read(dir, combined).summary.contains("未包含、未检查"));
        String core = RecoveredModulesCatalogTest.saveArchive(dir, RecoveredModulesCatalogTest.root(null)); rejected(() -> RecoveredModulesCatalog.read(dir, core));
    }
    @Test public void interruptionRejectsBeforeConstructingOrProjectingAnyUnit() throws Exception {
        JSONObject doc = fixture("review"); Thread.currentThread().interrupt();
        try { rejected(() -> SelectedModuleBackup.validate(doc)); rejected(() -> SelectedModuleBackup.document("review", RecoveredModulesCatalogTest.ACCOUNT, section(doc), RecoveredModulesCatalogTest.EXPORTED_AT)); }
        finally { Thread.interrupted(); }
    }

    @Test public void scannerRejectsInconsistentHistoricalSelectionBeforeRetention() throws Exception {
        for (Object mark : new Object[]{true, "false", JSONObject.NULL}) {
            JSONObject doc = fixture("diagnosis"); section(doc).put("selected_scope_included", mark);
            File dir = directory(); rejected(() -> RecoveredModulesCatalogTest.saveArchive(dir, doc));
            assertTrue(NativeBackupArchiveStore.list(dir).entries().isEmpty());
        }
        JSONObject missing = fixture("diagnosis"); section(missing).remove("selected_scope"); File dir = directory();
        rejected(() -> RecoveredModulesCatalogTest.saveArchive(dir, missing));
    }
    @Test public void badSemanticBodyCanBeArchivedButNeverShownAsVerifiedRecords() throws Exception {
        JSONObject doc = fixture("review"); data(doc).remove("accountHealth");
        byte[] bytes = RecoveredModulesCatalogTest.source(doc); File dir = directory(); String id = RecoveredModulesCatalogTest.saveArchive(dir, bytes);
        assertTrue(NativeBackupArchiveStore.read(dir, id).summary().contains("完整语义与正文须另行核验"));
        rejected(() -> RecoveredModulesCatalog.read(dir, id)); assertArrayEquals(bytes, NativeBackupArchiveStore.readOriginal(dir, id));
    }
    @Test public void creationPreservesUnknownNumericObjectsWithoutLossyReparse() throws Exception {
        JSONObject original = section(fixture("ai_reports"));
        java.math.BigDecimal exact = new java.math.BigDecimal("0.12345678901234567890123456789");
        original.getJSONArray("entries").getJSONObject(0).getJSONObject("provenance").put("unknown_exact_number", exact);
        JSONObject doc = SelectedModuleBackup.document("ai_reports", "ai_reports", original, RecoveredModulesCatalogTest.EXPORTED_AT);
        assertEquals(exact, entry(doc).getJSONObject("provenance").get("unknown_exact_number"));
        SelectedModuleBackup.validate(doc); assertEquals(exact, entry(doc).getJSONObject("provenance").get("unknown_exact_number"));
    }
}
