package xyz.haoduoyu.personal.offline;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;
import static org.junit.Assert.*;

public final class LocalDraftExportTest {
    private static final String DAY = "2026-11-09", TIME = "2026-11-09T01:02:03Z";
    private static final String TODO = "composer:todo:" + DAY;
    private static final String COPY = TODO + ":copy-00000000-0000-4000-8000-000000000001";
    private static JSONObject state(JSONObject drafts) throws Exception { return new JSONObject().put("drafts", drafts); }
    private static JSONObject item(JSONArray values, String id) throws Exception {
        for (int i = 0; i < values.length(); i++) if (id.equals(values.getJSONObject(i).getString("id"))) return values.getJSONObject(i);
        throw new AssertionError("Missing draft: " + id);
    }
    @Test public void groupsOnlyExactBodyTitleAndLabelSlots() throws Exception {
        JSONObject drafts = new JSONObject().put("edit:memo-note:one", "body").put("edit-title:memo-note:one", "title")
                .put("edit:memo-note:one:labels", "[bad labels").put("edit:memo-note:two", "other")
                .put("edit:memo-note:one-more", "prefix is not identity");
        JSONArray list = LocalDraftExport.list(state(drafts));
        assertEquals(3, list.length());
        JSONObject fields = item(list, "edit:memo-note:one").getJSONObject("fields");
        assertEquals(3, fields.length());assertEquals("body", fields.getString("edit:memo-note:one"));
        assertEquals("title", fields.getString("edit-title:memo-note:one"));assertEquals("[bad labels", fields.getString("edit:memo-note:one:labels"));
    }
    @Test public void copySlotsAndLaunchRecoveryDoNotConsumeOrdinaryDraft() throws Exception {
        String launch = COPY + ":launch-00000000-0000-4000-8000-000000000002";
        JSONArray values = LocalDraftExport.list(state(new JSONObject().put(TODO, "normal").put(COPY, "copy")
                .put(COPY + ":labels", "[]").put(launch, "recovered")));
        assertEquals(3, values.length());assertEquals(1, item(values, TODO).getJSONObject("fields").length());
        assertEquals(2, item(values, COPY).getJSONObject("fields").length());assertEquals(1, item(values, launch).getJSONObject("fields").length());
        assertTrue(item(values, COPY).getString("label").contains("独立复制草稿"));
    }
    @Test public void emptyEditIsValidButEmptyComposerIsExcluded() throws Exception {
        JSONArray list = LocalDraftExport.list(state(new JSONObject().put(TODO, "").put("composer:unscheduled_todo", "")
                .put("edit:note-entry:one", "").put("unknown-empty", "")));
        assertEquals(2, list.length());assertEquals("", item(list, "edit:note-entry:one").getJSONObject("fields").getString("edit:note-entry:one"));
        assertEquals("", item(list, "unknown-empty").getJSONObject("fields").getString("unknown-empty"));
    }
    @Test public void whitespaceIsNotAnEmptyDraft() throws Exception {
        JSONObject draft = LocalDraftExport.list(state(new JSONObject().put(TODO, " \t\r\n"))).getJSONObject(0);
        assertEquals(" \t\r\n", draft.getJSONObject("fields").getString(TODO));
    }
    @Test public void titleOnlyAndLabelsOnlyAreNotLost() throws Exception {
        String life = "composer:life:" + DAY;
        JSONArray list = LocalDraftExport.list(state(new JSONObject().put("edit-title:memo-note:one", "")
                .put(life + ":labels", "not JSON").put("edit:note-entry:two:labels", "")));
        assertEquals(3, list.length());assertEquals(1, item(list, "edit:memo-note:one").getJSONObject("fields").length());
        assertEquals("not JSON", item(list, life).getJSONObject("fields").getString(life + ":labels"));
        assertEquals("", item(list, "edit:note-entry:two").getJSONObject("fields").getString("edit:note-entry:two:labels"));
    }
    @Test public void invalidLabelJsonSurvivesBothFormatsExactly() throws Exception {
        String raw = "  {\"labels\": [\"鱼🐟\", broken\r\n";
        String id = "composer:work:" + DAY;
        JSONObject draft = LocalDraftExport.list(state(new JSONObject().put(id + ":labels", raw))).getJSONObject(0);
        assertEquals(raw, new JSONObject(LocalDraftExport.json(draft, TIME)).getJSONObject("draft").getJSONObject("fields").getString(id + ":labels"));
        assertTrue(LocalDraftExport.text(draft).contains("原文开始\n" + raw + "\n原文结束"));
    }
    @Test public void previewDoesNotSplitSurrogatePairsOrAlterOriginal() throws Exception {
        String body = new String(new char[35]).replace('\0', '鱼') + "🐟尾";
        JSONObject draft = LocalDraftExport.list(state(new JSONObject().put(TODO, body))).getJSONObject(0);
        assertTrue(draft.getString("label").endsWith("🐟…"));assertEquals(body, draft.getJSONObject("fields").getString(TODO));
        String label = draft.getString("label");
        for (int i = 0; i < label.length(); i++) {
            char c = label.charAt(i);
            if (Character.isHighSurrogate(c)) { assertTrue(i + 1 < label.length());assertTrue(Character.isLowSurrogate(label.charAt(++i))); }
            else assertFalse(Character.isLowSurrogate(c));
        }
    }
    @Test public void unknownSlotsStayIndependentIncludingLabelsSuffix() throws Exception {
        JSONArray list = LocalDraftExport.list(state(new JSONObject().put("custom", "one").put("custom:labels", "two")
                .put(TODO + ":other", "three")));
        assertEquals(3, list.length());assertEquals(1, item(list, "custom").getJSONObject("fields").length());
        assertTrue(item(list, "custom:labels").getString("label").contains("其他本机草稿"));
    }
    @Test public void knownCategoriesAndDatesAreHumanReadable() throws Exception {
        JSONObject drafts = new JSONObject().put(TODO, "todo").put("composer:life:" + DAY, "life")
                .put("composer:work:" + DAY, "work").put("composer:memo:" + DAY, "memo").put("composer:unscheduled_todo", "future");
        JSONArray list = LocalDraftExport.list(state(drafts));assertEquals(5, list.length());
        for (String[] pair : new String[][]{{TODO,"每日待办"},{"composer:life:"+DAY,"生活碎碎念"},{"composer:work:"+DAY,"工作碎碎念"},{"composer:memo:"+DAY,"备忘录"}}) {
            String label = item(list, pair[0]).getString("label");assertTrue(label.contains(pair[1]));assertTrue(label.contains(DAY));
        }
        assertTrue(item(list, "composer:unscheduled_todo").getString("label").contains("未来待办"));
    }
    @Test public void listIsReadOnlyAndAllOutputsAreDetached() throws Exception {
        JSONObject drafts = new JSONObject().put(TODO, "original").put(COPY, "independent");
        JSONObject state = state(drafts);String before = state.toString();JSONArray list = LocalDraftExport.list(state);
        assertEquals(before, state.toString());drafts.put(TODO, "later");
        JSONObject selected = item(list, TODO);assertEquals("original", selected.getJSONObject("fields").getString(TODO));
        selected.getJSONObject("fields").put(TODO, "caller edit");assertEquals("later", drafts.getString(TODO));
        assertEquals("independent", item(list, COPY).getJSONObject("fields").getString(COPY));
    }
    @Test public void exportContainsOnlySelectedFieldsNotStateOrExtraMetadata() throws Exception {
        JSONObject state = state(new JSONObject().put(TODO, "selected text").put(COPY, "OTHER_DRAFT_SECRET"))
                .put("workspace", new JSONObject().put("token", "AUTH_SECRET")).put("operations", "QUEUE_SECRET")
                .put("entities", new JSONObject().put("record", "RECORD_SECRET"));
        JSONObject draft = item(LocalDraftExport.list(state), TODO);
        draft.put("label", "INJECTED_LABEL_SECRET").put("state", state).put("workspace", state.get("workspace"));
        String json = LocalDraftExport.json(draft, TIME), text = LocalDraftExport.text(draft);
        for (String secret : new String[]{"OTHER_DRAFT_SECRET","AUTH_SECRET","QUEUE_SECRET","RECORD_SECRET","INJECTED_LABEL_SECRET"}) {
            assertFalse(json.contains(secret));assertFalse(text.contains(secret));
        }
        JSONObject exported = new JSONObject(json);assertEquals(5, exported.length());
        assertEquals("haoduoyu-native-draft-export", exported.getString("format"));assertEquals(1, exported.getInt("version"));
        assertEquals(TIME, exported.getString("exported_at"));assertFalse(exported.getBoolean("complete_backup"));
        assertEquals(2, exported.getJSONObject("draft").length());assertEquals(1, exported.getJSONObject("draft").getJSONObject("fields").length());
        assertTrue(text.contains("仅本机草稿"));assertTrue(text.contains("非完整备份"));
    }
    @Test public void exactTextTitleAndLineEndingsRoundTripWithoutTrimming() throws Exception {
        String id = "edit:memo-note:one", title = "  标题🐟\t", body = "\r\n 第一行\r第二行\n\u2028\u0000尾 \n";
        JSONObject draft = LocalDraftExport.list(state(new JSONObject().put(id, body).put("edit-title:memo-note:one", title))).getJSONObject(0);
        JSONObject fields = new JSONObject(LocalDraftExport.json(draft, TIME)).getJSONObject("draft").getJSONObject("fields");
        assertEquals(body, fields.getString(id));assertEquals(title, fields.getString("edit-title:memo-note:one"));
        String text = LocalDraftExport.text(draft);assertTrue(text.contains("原文开始\n" + body + "\n原文结束"));
        assertTrue(text.contains("原文开始\n" + title + "\n原文结束"));
    }
    @Test public void orderingAndSerializationAreDeterministic() throws Exception {
        JSONObject a = new JSONObject().put("z", "Z").put("edit:note-entry:x:labels", "[]").put("edit:note-entry:x", "X").put("a", "A");
        JSONObject b = new JSONObject().put("a", "A").put("edit:note-entry:x", "X").put("edit:note-entry:x:labels", "[]").put("z", "Z");
        JSONArray first = LocalDraftExport.list(state(a)), second = LocalDraftExport.list(state(b));
        assertEquals("a", first.getJSONObject(0).getString("id"));assertEquals("z", first.getJSONObject(2).getString("id"));
        for (int i = 0; i < first.length(); i++) {
            assertEquals(LocalDraftExport.json(first.getJSONObject(i), TIME), LocalDraftExport.json(second.getJSONObject(i), TIME));
            assertEquals(LocalDraftExport.text(first.getJSONObject(i)), LocalDraftExport.text(second.getJSONObject(i)));
        }
    }
    @Test public void rejectsForeignDraftFieldsInsteadOfExportingThem() throws Exception {
        JSONObject draft = item(LocalDraftExport.list(state(new JSONObject().put(TODO, "one"))), TODO);
        draft.getJSONObject("fields").put(COPY, "foreign");
        assertThrows(IllegalArgumentException.class, () -> LocalDraftExport.json(draft, TIME));
        assertThrows(IllegalArgumentException.class, () -> LocalDraftExport.text(draft));
    }
    @Test public void missingStateIsEmptyAndNonTextDraftsFailClosed() throws Exception {
        assertEquals(0, LocalDraftExport.list(null).length());assertEquals(0, LocalDraftExport.list(new JSONObject()).length());
        JSONObject state = state(new JSONObject().put(TODO, new JSONObject().put("secret", "not a draft string")));
        assertThrows(IllegalArgumentException.class, () -> LocalDraftExport.list(state));
    }
}
