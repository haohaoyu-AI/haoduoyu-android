package xyz.haoduoyu.personal.modules;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import java.time.DateTimeException;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** Frozen b242 reminder presentation: updated_at in Beijing, then the entire original summary. */
final class ReminderPresentation {
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("HH:mm")
            .withZone(ZoneId.of("Asia/Shanghai"));
    static final class Card {
        final String updatedAt, time, summary;
        Card(String updatedAt, String time, String summary) {
            this.updatedAt = updatedAt; this.time = time; this.summary = summary;
        }
    }
    private ReminderPresentation() { }

    /** Validate the complete day before replacing any visible cards. Never invent an update time. */
    static List<Card> cards(ModuleData data, String day) throws JSONException {
        if (data == null || !data.complete) throw new JSONException("提醒读取尚未完成");
        JSONObject valid = RemindersReader.validateDay(data.payload, day);
        JSONArray items = valid.getJSONArray("items");
        List<Card> result = new ArrayList<>();
        for (int i = 0; i < items.length(); i++) {
            JSONObject item = items.getJSONObject(i);
            if (!(item.opt("updated_at") instanceof String)) throw new JSONException("提醒更新时间不完整");
            String updatedAt = item.getString("updated_at");
            try {
                result.add(new Card(updatedAt, TIME.format(Instant.parse(updatedAt)), item.getString("summary")));
            } catch (DateTimeException invalid) { throw new JSONException("提醒更新时间无法验证"); }
        }
        return Collections.unmodifiableList(result);
    }
}
