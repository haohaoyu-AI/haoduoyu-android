package xyz.haoduoyu.personal.offline;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Iterator;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;
import static org.junit.Assert.*;

/** Synthetic data only. No Android, storage, network, user records or credentials. */
public final class RetainedCopyExportTest {
    private static final String TIME = "2026-11-08T10:11:12.345Z";
    private static final String KEY = "note-entry:synthetic-one";
    private static final String TARGET = "todo:synthetic-target";
    private interface Attempt { void run() throws Exception; }
    private static String rejected(Attempt action) throws Exception {
        try { action.run(); fail("Expected explicit refusal"); }
        catch (IllegalArgumentException expected) {
            assertTrue(expected.getMessage(), expected.getMessage().contains("原数据未改变"));
            return expected.getMessage();
        }
        throw new AssertionError("Unreachable");
    }
    private static JSONObject row(String key, String text) throws Exception {
        return new JSONObject().put("entity_id", key).put("text", text).put("title", "")
                .put("date", JSONObject.NULL).put("labels", new JSONArray().put("合成标签🐟"))
                .put("version", 9007199254740993L).put("deleted_at", JSONObject.NULL);
    }
    private static JSONObject operation(String key, String op) throws Exception {
        return new JSONObject().put("op_id", op).put("entity_id", key).put("action", "upsert")
                .put("status", "frozen").put("payload", row(key, "合成操作原文"))
                .put("wire", new JSONObject().put("method", "PUT").put("path", "/synthetic/never-requested")
                        .put("body", new JSONObject().put("text", "原请求正文"))
                        .put("account_id", "synthetic-account").put("scope_id", "synthetic-scope")
                        .put("identity_mode", "public").put("origin", "https://example.invalid")
                        .put("headers", new JSONObject().put("X-Note-Labels-Version", "3")));
    }
    private static JSONObject conflict(String op) throws Exception {
        return new JSONObject().put("entity_id", KEY).put("op_id", op)
                .put("baseline", row(KEY, "基线原文")).put("local", row(KEY, "本机原文🐟"))
                .put("remote", row(KEY, "远端原文")).put("operation", operation(KEY, op))
                .put("created_at", TIME).put("resolved", false).put("reason", "合成版本冲突");
    }
    private static JSONObject state(JSONObject... copies) throws Exception {
        JSONArray conflicts = new JSONArray();
        for (JSONObject copy : copies) conflicts.put(copy);
        // Neighbouring data are deliberately invalid JSON values/cyclic, proving
        // that the export never traverses or serializes another state branch.
        JSONObject unrelated = new JSONObject(); unrelated.put("self", unrelated);
        return new JSONObject().put("conflicts", conflicts).put("entities", unrelated)
                .put("drafts", "UNRELATED_DRAFT_SENTINEL").put("workspace", "UNRELATED_AUTH_SENTINEL")
                .put("operations", "LIVE_QUEUE_SENTINEL");
    }
    private static RetainedCopyExport.Copy freeze(JSONObject c) throws Exception {
        return RetainedCopyExport.list(state(c)).get(0);
    }
    private static JSONObject exported(RetainedCopyExport.Copy c) throws Exception {
        return new JSONObject(RetainedCopyExport.json(c, TIME));
    }
    private static JSONObject exportedConflict(JSONObject c) throws Exception {
        return exported(freeze(c)).getJSONObject("conflict");
    }
    private static String repeated(String text, int count) {
        StringBuilder out = new StringBuilder(text.length() * count);
        for (int i = 0; i < count; i++) out.append(text);
        return out.toString();
    }

    /** Android's JSONObject lacks similar; do not weaken these checks with string coercion or double. */
    private static void assertJsonEquals(Object expected, Object actual) {
        assertJsonEquals("$", expected, actual);
    }
    private static void assertJsonEquals(String path, Object expected, Object actual) {
        if (expected == JSONObject.NULL || actual == JSONObject.NULL || expected == null || actual == null) {
            // JSONObject.NULL.equals(null) is true, so identity is intentional here.
            assertSame(path + " null kind", expected, actual);
        } else if (expected instanceof JSONObject) {
            assertTrue(path + " must be an object", actual instanceof JSONObject);
            JSONObject left = (JSONObject) expected, right = (JSONObject) actual;
            Set<String> keys = jsonKeys(left);
            assertEquals(path + " complete key set", keys, jsonKeys(right));
            for (String key : keys) assertJsonEquals(path + "[" + key + "]", left.opt(key), right.opt(key));
        } else if (expected instanceof JSONArray) {
            assertTrue(path + " must be an array", actual instanceof JSONArray);
            JSONArray left = (JSONArray) expected, right = (JSONArray) actual;
            assertEquals(path + " array length", left.length(), right.length());
            for (int i = 0; i < left.length(); i++) assertJsonEquals(path + "[" + i + "]", left.opt(i), right.opt(i));
        } else if (expected instanceof Number) {
            assertTrue(path + " must be a number", actual instanceof Number);
            // JSON numbers can be Integer/Long/BigInteger/BigDecimal after parsing.
            // Compare their exact decimal values without narrowing through double.
            BigDecimal left = new BigDecimal(expected.toString()), right = new BigDecimal(actual.toString());
            assertEquals(path + " exact numeric value", 0, left.compareTo(right));
        } else {
            assertTrue(path + " must be a JSON primitive", expected instanceof String || expected instanceof Boolean);
            assertEquals(path + " primitive type", expected.getClass(), actual.getClass());
            assertEquals(path + " primitive value", expected, actual);
        }
    }
    private static Set<String> jsonKeys(JSONObject value) {
        Set<String> keys = new TreeSet<>();
        for (Iterator<String> it = value.keys(); it.hasNext();) keys.add(it.next());
        return keys;
    }
    private static void assertJsonDifferent(Object expected, Object actual) {
        try { assertJsonEquals(expected, actual); }
        catch (AssertionError correctRejection) { return; }
        fail("Strict JSON comparator accepted different values");
    }

    @Test public void strictJsonComparatorChecksKeysOrderTypesNullKindsAndPreciseNumbers() throws Exception {
        assertJsonEquals(new JSONObject().put("first", 1).put("second", ""),
                new JSONObject().put("second", "").put("first", 1L));
        assertJsonEquals(new BigInteger("123456789012345678901234567890"), new BigDecimal("123456789012345678901234567890.00"));
        assertJsonDifferent(new JSONObject().put("missing", JSONObject.NULL), new JSONObject());
        assertJsonDifferent(new JSONObject().put("first", 1), new JSONObject().put("other", 1));
        assertJsonDifferent(new JSONArray().put(1).put(2), new JSONArray().put(2).put(1));
        assertJsonDifferent(new JSONArray().put(1), new JSONArray().put(1).put(JSONObject.NULL));
        assertJsonDifferent(new JSONArray(), new JSONObject());
        assertJsonDifferent(JSONObject.NULL, null);
        assertJsonDifferent(JSONObject.NULL, "null");
        assertJsonDifferent("", JSONObject.NULL);
        assertJsonDifferent(false, "false");
        assertJsonDifferent(false, 0);
        assertJsonDifferent(1, "1");
        assertJsonDifferent("🐟", "鱼");
        assertJsonDifferent(9007199254740992L, 9007199254740993L);
        assertJsonDifferent(new BigDecimal("0.123456789012345678901"), new BigDecimal("0.123456789012345678902"));
    }

    @Test public void exportsExactlyOneFullConflictAndExplicitEnvelope() throws Exception {
        JSONObject chosen = conflict("operation-first");
        JSONObject other = conflict("operation-other").put("reason", "OTHER_CONFLICT_SENTINEL");
        RetainedCopyExport.Copy copy = RetainedCopyExport.list(state(chosen, other)).get(0);
        String json = RetainedCopyExport.json(copy, TIME);
        JSONObject envelope = new JSONObject(json);
        assertEquals(RetainedCopyExport.FORMAT, envelope.getString("format"));
        assertEquals(1, envelope.getInt("version"));
        assertEquals(TIME, envelope.getString("exported_at"));
        assertFalse(envelope.getBoolean("complete_backup"));
        assertTrue(envelope.getBoolean("readonly_copy"));
        assertEquals(copy.id(), envelope.getString("selection_id"));
        assertEquals(0, envelope.getInt("source_index"));
        assertEquals(8, envelope.length());
        assertJsonEquals(chosen, envelope.getJSONObject("conflict"));
        for (String forbidden : new String[]{"UNRELATED_DRAFT_SENTINEL", "UNRELATED_AUTH_SENTINEL", "LIVE_QUEUE_SENTINEL", "OTHER_CONFLICT_SENTINEL"})
            assertFalse(forbidden, json.contains(forbidden));
    }

    @Test public void keepsMultipleHistoriesForSameEntityAndSameOperationDistinct() throws Exception {
        JSONObject first = conflict("same-op").put("resolved", true);
        JSONObject second = conflict("same-op").put("reason", "second-history");
        List<RetainedCopyExport.Copy> copies = RetainedCopyExport.list(state(first, second, second));
        assertEquals(3, copies.size());
        assertNotEquals(copies.get(0).id(), copies.get(1).id());
        assertNotEquals(copies.get(1).id(), copies.get(2).id());
        assertSame(copies.get(1), RetainedCopyExport.select(copies, copies.get(1).id()));
        assertEquals("second-history", exported(copies.get(1)).getJSONObject("conflict").getString("reason"));
        assertTrue(copies.get(0).label().contains("已处理"));
        assertTrue(copies.get(1).label().contains("第 2 份"));
    }

    @Test public void atSelectsExactIndexForSameEntityAndOperationHistory() throws Exception {
        JSONObject first = conflict("same-op").put("reason", "first history");
        JSONObject second = conflict("same-op").put("reason", "second history");
        JSONObject state = state(first, second);
        RetainedCopyExport.Copy chosen = RetainedCopyExport.at(state, 1);
        assertEquals(1, chosen.sourceIndex());
        assertEquals(1, exported(chosen).getInt("source_index"));
        assertEquals("second history", exported(chosen).getJSONObject("conflict").getString("reason"));
        assertEquals(RetainedCopyExport.list(state).get(1).id(), chosen.id());
        assertNotEquals(RetainedCopyExport.at(state, 0).id(), chosen.id());
        assertTrue(chosen.label().contains("第 2 份"));
    }

    @Test public void atNeverReadsOrExportsAnUnselectedSlot() throws Exception {
        JSONObject selected = conflict("selected");
        JSONArray archive = new JSONArray() {
            @Override public Object opt(int index) {
                if (index != 2) throw new AssertionError("Read an unselected slot: " + index);
                return super.opt(index);
            }
        };
        JSONObject bad = new JSONObject().put("Authorization", "UNSELECTED_SYNTHETIC_SENTINEL");
        bad.put("cycle", bad);
        archive.put(bad).put(JSONObject.NULL).put(selected).put("bad slot");
        JSONObject state = state(); state.put("conflicts", archive);
        RetainedCopyExport.Copy chosen = RetainedCopyExport.at(state, 2);
        String json = RetainedCopyExport.json(chosen, TIME);
        assertEquals(2, chosen.sourceIndex());
        assertJsonEquals(selected, new JSONObject(json).getJSONObject("conflict"));
        assertFalse(json.contains("UNSELECTED_SYNTHETIC_SENTINEL"));
        assertFalse(json.contains("bad slot"));
        assertFalse(json.contains("UNRELATED_AUTH_SENTINEL"));
    }

    @Test public void atBadSelectionRejectsWhileUnselectedBadSlotDoesNotBlock() throws Exception {
        for (Object bad : new Object[]{JSONObject.NULL, "bad slot", 42, new JSONArray(), new JSONObject(),
                conflict("bad-op").put("password", "SYNTHETIC_FORBIDDEN_VALUE")}) {
            JSONObject state = state(conflict("selected")); state.getJSONArray("conflicts").put(bad);
            assertEquals("selected", exported(RetainedCopyExport.at(state, 0)).getJSONObject("conflict").getString("op_id"));
            assertTrue(rejected(() -> RetainedCopyExport.at(state, 1)).contains("state.conflicts[1]"));
            assertTrue(rejected(() -> RetainedCopyExport.list(state)).contains("state.conflicts[1]"));
            assertEquals(2, state.getJSONArray("conflicts").length());
        }
    }

    @Test public void atValidatesArrayTypeAndIndexWithoutFallbackOrCoercion() throws Exception {
        rejected(() -> RetainedCopyExport.at(null, 0));
        rejected(() -> RetainedCopyExport.at(new JSONObject(), 0));
        rejected(() -> RetainedCopyExport.at(new JSONObject().put("conflicts", JSONObject.NULL), 0));
        rejected(() -> RetainedCopyExport.at(new JSONObject().put("conflicts", new JSONObject()), 0));
        rejected(() -> RetainedCopyExport.at(state(), 0));
        JSONObject one = state(conflict("only"));
        for (int invalid : new int[]{-1, 1, Integer.MIN_VALUE, Integer.MAX_VALUE})
            assertTrue(rejected(() -> RetainedCopyExport.at(one, invalid)).contains("state.conflicts[" + invalid + "]"));
        assertEquals("only", exported(RetainedCopyExport.at(one, 0)).getJSONObject("conflict").getString("op_id"));
    }

    @Test public void atDoesNotApplyFullArchiveCountLimit() throws Exception {
        JSONArray archive = new JSONArray();
        for (int i = 0; i < RetainedCopyExport.MAX_COPIES; i++) archive.put(JSONObject.NULL);
        archive.put(conflict("selected-last"));
        JSONObject state = state(); state.put("conflicts", archive);
        RetainedCopyExport.Copy chosen = RetainedCopyExport.at(state, RetainedCopyExport.MAX_COPIES);
        assertEquals(RetainedCopyExport.MAX_COPIES, chosen.sourceIndex());
        assertEquals("selected-last", exported(chosen).getJSONObject("conflict").getString("op_id"));
        assertTrue(rejected(() -> RetainedCopyExport.list(state)).contains("4096"));
    }

    @Test public void atFreezesSelectedObjectBeforeSubsequentMutationOrRemoval() throws Exception {
        JSONObject selected = conflict("selected");
        JSONObject state = state(conflict("other"), selected);
        RetainedCopyExport.Copy chosen = RetainedCopyExport.at(state, 1);
        String before = RetainedCopyExport.json(chosen, TIME);
        selected.getJSONObject("local").put("text", "later edit"); selected.put("reason", "later reason");
        state.getJSONArray("conflicts").remove(1);
        assertEquals(before, RetainedCopyExport.json(chosen, TIME));
        assertEquals(1, chosen.sourceIndex());
        assertTrue(RetainedCopyExport.text(chosen, TIME).contains(before));
    }

    @Test public void frozenCopiesSurviveAllLaterSourceMutationsAndReorder() throws Exception {
        JSONObject first = conflict("first"), second = conflict("second");
        JSONObject state = state(first, second);
        List<RetainedCopyExport.Copy> copies = RetainedCopyExport.list(state);
        String before = RetainedCopyExport.json(copies.get(0), TIME);
        first.getJSONObject("local").put("text", "later edit");
        first.getJSONObject("operation").getJSONObject("wire").put("path", "/changed");
        first.put("resolved", true); first.put("new_field", "later");
        state.getJSONArray("conflicts").remove(0);
        state.put("conflicts", new JSONArray());
        assertEquals(before, RetainedCopyExport.json(copies.get(0), TIME));
        assertEquals("second", exported(copies.get(1)).getJSONObject("conflict").getString("op_id"));
    }

    @Test public void listAndCopyDoNotExposeMutableSourceReferences() throws Exception {
        List<RetainedCopyExport.Copy> copies = RetainedCopyExport.list(state(conflict("first")));
        try { copies.clear(); fail("List must be immutable"); } catch (UnsupportedOperationException expected) { }
        JSONObject parsed = new JSONObject(copies.get(0).originalJson()); parsed.put("reason", "changed");
        assertEquals("合成版本冲突", exported(copies.get(0)).getJSONObject("conflict").getString("reason"));
    }

    @Test public void contentDigestChangesForSameSlotButNotKeyInsertionOrder() throws Exception {
        JSONObject source = conflict("op");
        RetainedCopyExport.Copy first = freeze(source);
        JSONObject reordered = new JSONObject();
        for (String key : new String[]{"reason", "resolved", "created_at", "operation", "remote", "local", "baseline", "op_id", "entity_id"})
            reordered.put(key, source.get(key));
        assertEquals(first.id(), freeze(reordered).id());
        reordered.put("reason", "new reason");
        assertNotEquals(first.id(), freeze(reordered).id());
    }

    @Test public void selectingByEntityOrStaleIdentifierIsExplicitlyRejected() throws Exception {
        List<RetainedCopyExport.Copy> copies = RetainedCopyExport.list(state(conflict("one"), conflict("two")));
        rejected(() -> RetainedCopyExport.select(copies, KEY));
        rejected(() -> RetainedCopyExport.select(copies, "conflict:999:stale"));
        rejected(() -> RetainedCopyExport.select(copies, null));
        rejected(() -> RetainedCopyExport.select(null, "one"));
        rejected(() -> RetainedCopyExport.select(Arrays.asList(copies.get(0), copies.get(0)), copies.get(0).id()));
    }

    @Test public void retainsUnknownNestedMembersEmptyNullAndAbsentWithoutNormalizing() throws Exception {
        JSONObject c = conflict("op").put("future_extension", new JSONObject().put("", "")
                .put("null_value", JSONObject.NULL).put("array", new JSONArray().put("").put(JSONObject.NULL)
                        .put(false).put(0).put(new JSONObject().put("future_meaning", "  保持空格  "))));
        c.getJSONObject("operation").put("future_operation", new JSONArray().put("unknown"));
        JSONObject result = exportedConflict(c);
        assertJsonEquals(c, result);
        assertTrue(result.getJSONObject("future_extension").has("null_value"));
        assertTrue(result.getJSONObject("future_extension").isNull("null_value"));
        assertFalse(result.has("resolved_at"));
        assertEquals("", result.getJSONObject("future_extension").getString(""));
    }

    @Test public void retainsNullBaselineAndRemoteWithoutInventingObjects() throws Exception {
        JSONObject c = conflict("op").put("baseline", JSONObject.NULL).put("remote", JSONObject.NULL);
        JSONObject result = exportedConflict(c);
        assertSame(JSONObject.NULL, result.get("baseline"));
        assertSame(JSONObject.NULL, result.get("remote"));
        assertTrue(RetainedCopyExport.text(freeze(c), TIME).contains("remote：null"));
    }

    @Test public void preservesChineseEmojiCombiningMarksWhitespaceAndControlCharacters() throws Exception {
        String original = "  中文🐟👩‍👩‍👧‍👦\r\n\t e\u0301 é \u2028\u0000\b\f\"\\  ";
        JSONObject c = conflict("op").put("未知🐟", original);
        c.getJSONObject("local").put("text", original);
        RetainedCopyExport.Copy copy = freeze(c);
        String json = RetainedCopyExport.json(copy, TIME);
        assertEquals(original, new JSONObject(json).getJSONObject("conflict").getString("未知🐟"));
        assertEquals(original, new JSONObject(json).getJSONObject("conflict").getJSONObject("local").getString("text"));
        assertTrue(json.contains("中文🐟"));
        assertTrue(json.contains("\\u0000"));
        assertEquals(json, new String(json.getBytes(StandardCharsets.UTF_8), StandardCharsets.UTF_8));
    }

    @Test public void preservesLargeNumbersDecimalScaleAndNegativeZeroWithoutDoubleConversion() throws Exception {
        JSONObject c = conflict("op").put("large", new BigInteger("1234567890123456789012345678901234567890"))
                .put("precise", new BigDecimal("0.1234567890123456789012345678900"))
                .put("negative_zero", -0.0d).put("scaled", new BigDecimal("1.2300"));
        String json = RetainedCopyExport.json(freeze(c), TIME);
        assertTrue(json.contains("1234567890123456789012345678901234567890"));
        assertTrue(json.contains("0.1234567890123456789012345678900"));
        assertTrue(json.contains("\"negative_zero\":-0.0"));
        assertTrue(json.contains("\"scaled\":1.2300"));
        assertEquals(9007199254740993L, new JSONObject(json).getJSONObject("conflict").getJSONObject("local").getLong("version"));
    }

    @Test public void retainsRawLabelVerificationIncludingUnknownLabelPayloads() throws Exception {
        JSONObject c = conflict("op").put("labels_remote", new JSONObject().put("unexpected", "保留未核实结果")
                .put("labels", new JSONArray().put(17).put(JSONObject.NULL))).put("labels_remote_verified", false);
        JSONObject result = exportedConflict(c);
        assertJsonEquals(c.getJSONObject("labels_remote"), result.getJSONObject("labels_remote"));
        assertFalse(result.getBoolean("labels_remote_verified"));
        c.put("labels_remote", JSONObject.NULL).put("labels_remote_verified", true);
        result = exportedConflict(c);
        assertSame(JSONObject.NULL, result.get("labels_remote"));
        assertTrue(result.getBoolean("labels_remote_verified"));
    }

    @Test public void retainsTransitionSourceTargetBothOperationHistoriesAndResolution() throws Exception {
        JSONObject c = conflict("move-op").put("resolved", true).put("resolved_at", TIME)
                .put("resolution", "source_transition_choice_with_local_archive")
                .put("resolved_by_source_op", "source-op").put("copy_entity_id", "synthetic-copy")
                .put("retained_operations", new JSONArray().put(operation(KEY, "source-later")))
                .put("transition_target_local", row(TARGET, "目标本机原文"))
                .put("transition_remote_target", row(TARGET, "目标远端原文"))
                .put("transition_target_operations", new JSONArray().put(operation(TARGET, "target-later")));
        c.getJSONObject("operation").put("action", "move");
        c.getJSONObject("operation").getJSONObject("payload").put("target_key", TARGET)
                .put("target_date", "2026-11-10");
        JSONObject result = exportedConflict(c);
        assertJsonEquals(c, result);
        assertEquals("source-later", result.getJSONArray("retained_operations").getJSONObject(0).getString("op_id"));
        assertEquals("target-later", result.getJSONArray("transition_target_operations").getJSONObject(0).getString("op_id"));
        assertEquals(TARGET, result.getJSONObject("operation").getJSONObject("payload").getString("target_key"));
    }

    @Test public void permitsNullRemoteTargetAndEmptyRetainedArraysWithoutFabrication() throws Exception {
        JSONObject c = conflict("op").put("retained_operations", new JSONArray())
                .put("transition_remote_target", JSONObject.NULL).put("transition_target_operations", new JSONArray());
        c.getJSONObject("operation").getJSONObject("payload").put("target_key", TARGET);
        JSONObject result = exportedConflict(c);
        assertSame(JSONObject.NULL, result.get("transition_remote_target"));
        assertEquals(0, result.getJSONArray("transition_target_operations").length());
        assertFalse(result.has("transition_target_local"));
    }

    @Test public void textIncludesHumanSummaryAndExactJsonMetadataWithSameTimestamp() throws Exception {
        JSONObject c = conflict("op").put("future_empty", "").put("future_null", JSONObject.NULL);
        RetainedCopyExport.Copy copy = freeze(c);
        String text = RetainedCopyExport.text(copy, TIME), json = RetainedCopyExport.json(copy, TIME);
        assertTrue(text.contains("只读保留副本"));
        assertTrue(text.contains("原因：\"合成版本冲突\""));
        assertTrue(text.contains("本机原文🐟"));
        assertTrue(text.contains(json));
        int start = text.indexOf("【完整 JSON 元数据开始】\n") + "【完整 JSON 元数据开始】\n".length();
        int end = text.indexOf("【完整 JSON 元数据结束】\n", start);
        assertEquals(json, text.substring(start, end));
        assertJsonEquals(new JSONObject(text.substring(start, end)).getJSONObject("conflict"), c);
        assertTrue(RetainedCopyExport.text(copy).contains("\"exported_at\""));
    }

    @Test public void textPreviewTruncationIsExplicitAndOriginalIsStillComplete() throws Exception {
        String text = repeated("🐟", 700);
        JSONObject c = conflict("op"); c.getJSONObject("local").put("text", text);
        RetainedCopyExport.Copy copy = freeze(c);
        String exported = RetainedCopyExport.text(copy, TIME);
        assertTrue(exported.contains("摘要已缩短，完整原值见 JSON"));
        assertTrue(exported.contains(text));
        assertEquals(exported, new String(exported.getBytes(StandardCharsets.UTF_8), StandardCharsets.UTF_8));
    }

    @Test public void emptyArchiveIsDifferentFromMissingMalformedOrNullArchive() throws Exception {
        assertTrue(RetainedCopyExport.list(state()).isEmpty());
        rejected(() -> RetainedCopyExport.list(null));
        rejected(() -> RetainedCopyExport.list(new JSONObject()));
        rejected(() -> RetainedCopyExport.list(new JSONObject().put("conflicts", JSONObject.NULL)));
        rejected(() -> RetainedCopyExport.list(new JSONObject().put("conflicts", new JSONObject())));
    }

    @Test public void malformedSlotsAreNeverSkippedEvenBesideValidEntries() throws Exception {
        for (Object bad : new Object[]{JSONObject.NULL, "{}", 42, new JSONArray(), new JSONObject()}) {
            JSONObject s = state(conflict("op")); s.getJSONArray("conflicts").put(bad);
            assertTrue(rejected(() -> RetainedCopyExport.list(s)).contains("state.conflicts[1]"));
            assertEquals(2, s.getJSONArray("conflicts").length());
        }
    }

    @Test public void rejectsMissingCoreFieldsInsteadOfSupplyingDefaults() throws Exception {
        for (String key : new String[]{"op_id", "entity_id", "local", "remote", "baseline", "operation", "reason", "created_at", "resolved"}) {
            JSONObject c = conflict("op"); c.remove(key);
            assertTrue(key, rejected(() -> freeze(c)).contains(key));
            assertFalse(c.has(key));
        }
    }

    @Test public void rejectsWrongTypesRatherThanCoercingStringBooleansOrIdentity() throws Exception {
        for (String key : new String[]{"op_id", "entity_id", "created_at", "reason"}) {
            JSONObject c = conflict("op").put(key, 12);
            rejected(() -> freeze(c));
        }
        JSONObject c = conflict("op").put("resolved", "false"); rejected(() -> freeze(c));
        JSONObject labels = conflict("op").put("labels_remote_verified", JSONObject.NULL); rejected(() -> freeze(labels));
        JSONObject local = conflict("op").put("local", JSONObject.NULL); rejected(() -> freeze(local));
    }

    @Test public void rejectsRecordAndOperationIdentityMismatches() throws Exception {
        for (String key : new String[]{"local", "baseline", "remote"}) {
            JSONObject c = conflict("op"); c.getJSONObject(key).put("entity_id", "different");
            rejected(() -> freeze(c));
        }
        JSONObject c = conflict("op"); c.getJSONObject("operation").put("op_id", "different"); rejected(() -> freeze(c));
        JSONObject payload = conflict("op"); payload.getJSONObject("operation").getJSONObject("payload").put("entity_id", "different");
        rejected(() -> freeze(payload));
        JSONObject retained = conflict("op").put("retained_operations", new JSONArray().put(operation("different", "later")));
        rejected(() -> freeze(retained));
    }

    @Test public void rejectsTargetMismatchOrMissingTargetInsteadOfGuessing() throws Exception {
        JSONObject c = conflict("op").put("transition_target_local", row(TARGET, "target"));
        c.getJSONObject("operation").getJSONObject("payload").put("target_key", "different"); rejected(() -> freeze(c));
        JSONObject remote = conflict("op").put("transition_target_local", row(TARGET, "target"))
                .put("transition_remote_target", row("different", "remote")); rejected(() -> freeze(remote));
        JSONObject noTarget = conflict("op").put("transition_target_operations", new JSONArray().put(operation(TARGET, "later")));
        rejected(() -> freeze(noTarget));
        JSONObject wrongOps = conflict("op").put("transition_target_local", row(TARGET, "target"))
                .put("transition_target_operations", new JSONArray().put(operation(KEY, "later"))); rejected(() -> freeze(wrongOps));
    }

    @Test public void malformedRetainedOperationsLabelsAndWireRejectExplicitly() throws Exception {
        for (String name : new String[]{"retained_operations", "transition_target_operations"}) {
            JSONObject c = conflict("op").put(name, new JSONObject()); rejected(() -> freeze(c));
        }
        JSONObject c = conflict("op").put("retained_operations", new JSONArray().put(JSONObject.NULL)); rejected(() -> freeze(c));
        JSONObject labels = conflict("op").put("labels_remote", "not object"); rejected(() -> freeze(labels));
        JSONObject wire = conflict("op"); wire.getJSONObject("operation").put("wire", JSONObject.NULL); rejected(() -> freeze(wire));
    }

    @Test public void preservesNullWireForLocallyDetectedConflictsAndNeverSubmittedHistory() throws Exception {
        JSONObject c = conflict("op");
        c.getJSONObject("operation").put("status", "queued").put("wire", JSONObject.NULL);
        JSONObject retained = operation(KEY, "retained").put("status", "conflict").put("wire", JSONObject.NULL);
        c.put("retained_operations", new JSONArray().put(retained));
        JSONObject result = exportedConflict(c);
        assertSame(JSONObject.NULL, result.getJSONObject("operation").get("wire"));
        assertSame(JSONObject.NULL, result.getJSONArray("retained_operations").getJSONObject(0).get("wire"));
        assertJsonEquals(c, result);
    }

    @Test public void rejectsCredentialFieldsWithoutLeakingValueOrMutatingInput() throws Exception {
        for (String key : new String[]{"password", "clientSecret", "access_token", "refresh-token", "apiKey", "Cookie", "Authorization", "csrf_token"}) {
            JSONObject c = conflict("op").put("future", new JSONObject().put(key, "SYNTHETIC_FORBIDDEN_VALUE"));
            String message = rejected(() -> freeze(c));
            assertTrue(key, message.contains(key));
            assertFalse(message.contains("SYNTHETIC_FORBIDDEN_VALUE"));
            assertEquals("SYNTHETIC_FORBIDDEN_VALUE", c.getJSONObject("future").getString(key));
        }
    }

    @Test public void acceptsOrdinaryProseAboutPasswordsAndLoginWithoutScanningItsContent() throws Exception {
        String prose = "今天写了密码与登录说明，原文提到 password、Cookie、Authorization。这里没有真实凭据。";
        JSONObject c = conflict("op").put("reason", prose); c.getJSONObject("local").put("text", prose);
        assertEquals(prose, exportedConflict(c).getJSONObject("local").getString("text"));
    }

    @Test public void preservesOrdinaryExtensionFieldNamesThatAreNotCredentials() throws Exception {
        JSONObject c = conflict("op").put("secretary", "合成角色").put("password_reset_required", false)
                .put("cookie_count", 0).put("token_count", 12);
        assertJsonEquals(c, exportedConflict(c));
    }

    @Test public void onlyVerifiedProtocolHeadersAreAllowedInEveryHistoricalWire() throws Exception {
        JSONObject valid = conflict("op"); valid.getJSONObject("operation").getJSONObject("wire").getJSONObject("headers")
                .put("X-Note-Labels-Archive", "1");
        assertJsonEquals(valid, exportedConflict(valid));
        for (String location : new String[]{"operation", "retained_operations", "transition_target_operations"}) {
            JSONObject c = conflict("op"), op;
            if (location.equals("operation")) op = c.getJSONObject("operation");
            else {
                String entity = location.startsWith("transition") ? TARGET : KEY;
                op = operation(entity, "later"); c.put(location, new JSONArray().put(op));
                if (location.startsWith("transition")) c.put("transition_target_local", row(TARGET, "target"));
            }
            op.getJSONObject("wire").getJSONObject("headers").put("Authorization", "SYNTHETIC_HEADER_VALUE");
            String error = rejected(() -> freeze(c));
            assertTrue(error.contains(location)); assertTrue(error.contains("Authorization"));
            assertFalse(error.contains("SYNTHETIC_HEADER_VALUE"));
        }
        JSONObject unknown = conflict("op"); unknown.getJSONObject("operation").getJSONObject("wire").getJSONObject("headers")
                .put("X-Unverified", "synthetic"); rejected(() -> freeze(unknown));
    }

    @Test public void unrelatedUnknownHeadersRemainOrdinaryMetadata() throws Exception {
        JSONObject c = conflict("op").put("layout", new JSONObject().put("headers", new JSONArray().put("表头一")));
        assertJsonEquals(c, exportedConflict(c));
    }

    @Test public void refusesEmbeddedWholeStateOrAuthorizationInsteadOfSilentlyRemovingIt() throws Exception {
        for (String key : new String[]{"entities", "conflicts", "drafts", "operations", "workspace", "upload_consented", "queue", "outbox"}) {
            JSONObject c = conflict("op").put("accidental_snapshot", new JSONObject().put(key, new JSONObject()));
            assertTrue(key, rejected(() -> freeze(c)).contains(key));
            assertTrue(c.getJSONObject("accidental_snapshot").has(key));
        }
    }

    @Test public void rejectsUnpairedSurrogatesInValuesAndFieldNames() throws Exception {
        for (String bad : new String[]{"before\ud83d", "\udc1fafter", "\ud83dX"}) {
            JSONObject c = conflict("op").put("future", bad); rejected(() -> freeze(c));
            JSONObject name = conflict("op").put(bad, "value"); rejected(() -> freeze(name));
        }
    }

    @Test public void rejectsCyclesButAllowsRepeatedNonCyclicObjects() throws Exception {
        JSONObject c = conflict("op"); c.put("cycle", c); assertTrue(rejected(() -> freeze(c)).contains("循环"));
        JSONObject shared = new JSONObject().put("original", "共享合成值");
        JSONObject good = conflict("op").put("one", shared).put("two", shared);
        assertJsonEquals(good, exportedConflict(good));
        JSONArray array = new JSONArray(); array.put(array);
        JSONObject bad = conflict("op").put("array_cycle", array); rejected(() -> freeze(bad));
    }

    @Test public void rejectsArbitraryJavaObjectsAndCustomNumbersRatherThanStringifying() throws Exception {
        JSONObject c = conflict("op").put("unsupported", new Object()); rejected(() -> freeze(c));
        Number custom = new Number() {
            public int intValue() { return 1; } public long longValue() { return 1; }
            public float floatValue() { return 1; } public double doubleValue() { return 1; }
            public String toString() { return "1"; }
        };
        JSONObject n = conflict("op").put("unsupported", custom); rejected(() -> freeze(n));
    }

    @Test public void rejectsNonFiniteNumbersAndJavaNullInsteadOfInventingJsonNull() throws Exception {
        for (Object bad : new Object[]{Double.NaN, Double.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY, null}) {
            JSONObject malformed = new JSONObject() {
                @Override public Object opt(String name) { return name.equals("malformed") ? bad : super.opt(name); }
            };
            malformed.put("malformed", "placeholder");
            JSONObject c = conflict("op").put("extra", malformed);
            rejected(() -> freeze(c));
        }
    }

    @Test public void enforcesDepthNodeAndCopyCountLimitsWithoutStackOverflow() throws Exception {
        JSONObject nested = new JSONObject(), current = nested;
        for (int i = 0; i < RetainedCopyExport.MAX_DEPTH + 1; i++) {
            JSONObject next = new JSONObject(); current.put("nested", next); current = next;
        }
        JSONObject c = conflict("op").put("deep", nested); rejected(() -> freeze(c));
        JSONArray many = new JSONArray(); for (int i = 0; i < RetainedCopyExport.MAX_NODES; i++) many.put(0);
        JSONObject nodes = conflict("op").put("many", many); rejected(() -> freeze(nodes));
        JSONArray archive = new JSONArray(); for (int i = 0; i <= RetainedCopyExport.MAX_COPIES; i++) archive.put(JSONObject.NULL);
        assertTrue(rejected(() -> RetainedCopyExport.list(new JSONObject().put("conflicts", archive))).contains("4096"));
    }

    @Test public void enforcesUtf8ByteLimitNotJavaCharacterCountAndKeepsOriginal() throws Exception {
        String oversized = repeated("🐟", RetainedCopyExport.MAX_COPY_BYTES / 4);
        JSONObject c = conflict("op").put("large", oversized);
        assertTrue(oversized.length() < RetainedCopyExport.MAX_COPY_BYTES);
        assertTrue(rejected(() -> freeze(c)).contains("字节上限"));
        assertEquals(oversized, c.getString("large"));
    }

    @Test public void enforcesEscapedOutputByteLimitAndAggregateFreezeLimit() throws Exception {
        JSONObject escaped = conflict("op").put("large", repeated("\u0000", RetainedCopyExport.MAX_COPY_BYTES / 6));
        rejected(() -> freeze(escaped));
        JSONObject large = conflict("op").put("large", repeated("a", 1800000));
        JSONObject s = state(large, large, large, large, large, large, large, large, large, large);
        RetainedCopyExport.Copy one = RetainedCopyExport.at(s, 9);
        assertEquals(9, one.sourceIndex());
        assertEquals(1800000, exported(one).getJSONObject("conflict").getString("large").length());
        assertTrue(rejected(() -> RetainedCopyExport.list(s)).contains("16 MiB"));
    }

    @Test public void rejectsMissingInvalidAndOverlongExportTimes() throws Exception {
        RetainedCopyExport.Copy copy = freeze(conflict("op"));
        for (String bad : new String[]{null, "", "not-a-time", "2026-11-08", repeated("a", 65)})
            assertTrue(rejected(() -> RetainedCopyExport.json(copy, bad)).contains("exported_at"));
        rejected(() -> RetainedCopyExport.json(null, TIME));
        rejected(() -> RetainedCopyExport.text(null, TIME));
        assertEquals("2026-11-08T10:11:12+00:00", new JSONObject(RetainedCopyExport.json(copy, "2026-11-08T10:11:12+00:00")).getString("exported_at"));
    }

    @Test public void completeExportFitsExistingEightMiBStagingBudget() throws Exception {
        JSONObject c = conflict("op").put("large", repeated("a", RetainedCopyExport.MAX_COPY_BYTES - 10000));
        RetainedCopyExport.Copy copy = freeze(c);
        assertTrue(RetainedCopyExport.json(copy, TIME).getBytes(StandardCharsets.UTF_8).length <= RetainedCopyExport.MAX_EXPORT_BYTES);
        assertTrue(RetainedCopyExport.text(copy, TIME).getBytes(StandardCharsets.UTF_8).length <= RetainedCopyExport.MAX_EXPORT_BYTES);
    }
}
