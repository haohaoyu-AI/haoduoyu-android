package xyz.haoduoyu.personal.modules;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import org.junit.Test;
import java.nio.charset.StandardCharsets;
import java.util.List;
import static org.junit.Assert.*;

public final class ReminderPresentationTest {
    static final String DAY = "2026-10-28";
    static JSONObject day(String day, String summary) throws Exception {
        return new JSONObject().put("date", day).put("can_edit", false).put("items", new JSONArray().put(
                new JSONObject().put("id", "00000000-0000-4000-8000-000000000031").put("date", day)
                        .put("summary", summary).put("source_key", "synthetic:morning").put("deleted", false)
                        .put("deleted_at", JSONObject.NULL).put("can_edit", false)
                        .put("content_hash", new String(new char[64]).replace('\0', 'a'))
                        .put("created_at", "2026-10-27T23:00:00Z").put("updated_at", "2026-10-28T01:23:00Z")));
    }
    @Test public void convertsTheActualUpdatedInstantToBeijingAndPreservesEveryCharacter() throws Exception {
        String summary = "  <b>不作 HTML 解释</b>\n" + new String(new char[900]).replace('\0', '长') + "\n尾部 😀  \n";
        JSONObject input = day(DAY, summary);
        List<ReminderPresentation.Card> cards = ReminderPresentation.cards(ModuleData.complete(input), DAY);
        assertEquals(1, cards.size()); assertEquals("09:23", cards.get(0).time); assertEquals(summary, cards.get(0).summary);
        assertEquals("2026-10-28T01:23:00Z", cards.get(0).updatedAt);
        assertTrue(summary.getBytes(StandardCharsets.UTF_8).length > 480);
        assertEquals(summary, input.getJSONArray("items").getJSONObject(0).getString("summary"));
    }
    @Test public void offsetTimestampsAndMidnightUseBeijingNotHostTimezone() throws Exception {
        JSONObject data = day(DAY, "合成摘要");
        data.getJSONArray("items").getJSONObject(0).put("updated_at", "2026-10-27T16:01:00Z");
        assertEquals("00:01", ReminderPresentation.cards(ModuleData.complete(data), DAY).get(0).time);
        data.getJSONArray("items").getJSONObject(0).put("updated_at", "2026-10-27T09:01:00-07:00");
        assertEquals("00:01", ReminderPresentation.cards(ModuleData.complete(data), DAY).get(0).time);
    }
    @Test public void missingInvalidAndNonStringTimestampsCannotBecomeCurrentCards() throws Exception {
        for (Object timestamp : new Object[]{JSONObject.NULL, "", "not-a-time", "2026-10-28", 123L}) {
            JSONObject data = day(DAY, "不得显示"); data.getJSONArray("items").getJSONObject(0).put("updated_at", timestamp);
            try { ReminderPresentation.cards(ModuleData.complete(data), DAY); fail("Unverified update time accepted: " + timestamp); }
            catch (JSONException expected) { }
        }
    }
    @Test public void wrongDayIncompleteAndMalformedCollectionsNeverLookLikeAnEmptyCompleteDay() throws Exception {
        JSONObject data = day(DAY, "合成摘要");
        try { ReminderPresentation.cards(new ModuleData(data, false, "partial"), DAY); fail(); } catch (JSONException expected) { }
        try { ReminderPresentation.cards(ModuleData.complete(data), "2026-10-29"); fail(); } catch (JSONException expected) { }
        data.remove("items");
        try { ReminderPresentation.cards(ModuleData.complete(data), DAY); fail(); } catch (JSONException expected) { }
    }
    @Test public void zeroItemsAndEmptySummaryStayDistinct() throws Exception {
        JSONObject data = day(DAY, "");
        assertEquals("", ReminderPresentation.cards(ModuleData.complete(data), DAY).get(0).summary);
        data.put("items", new JSONArray()); assertTrue(ReminderPresentation.cards(ModuleData.complete(data), DAY).isEmpty());
    }
}
