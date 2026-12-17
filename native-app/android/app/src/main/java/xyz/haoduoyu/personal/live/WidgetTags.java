package xyz.haoduoyu.personal.live;

import android.content.Context;
import android.net.Uri;
import org.json.*;
import java.io.IOException;
import java.util.*;

final class WidgetTags {
    static List<String> names(Context c) {
        if (TodayData.signedOut(c)) return Collections.emptyList();
        List<String> result = new ArrayList<>();
        try {
            JSONArray tags = new JSONArray(TodayData.prefs(c).getString("tags", "[]"));
            for (int i = 0; i < tags.length(); i++) result.add(tags.getString(i));
        } catch (JSONException ignored) { }
        return result.isEmpty() ? Arrays.asList("全部","工作","生活") : result;
    }

    static String selected(Context c) {
        List<String> names = names(c);
        String tag = TodayData.prefs(c).getString("selected", "全部");
        if (names.isEmpty()) return "全部";
        return names.contains(tag) ? tag : names.get(0);
    }

    static void select(Context c, String tag) {
        if (names(c).contains(tag)) TodayData.prefs(c).edit().putString("selected",tag).apply();
        TodayWidget.draw(c);
    }

    static JSONArray filtered(Context c) {
        String tag = selected(c);
        JSONArray rows = TodayData.rows(c), result = new JSONArray();
        if ("全部".equals(tag)) return rows;
        for (int i=0; i<rows.length(); i++) {
            JSONObject row = rows.optJSONObject(i);
            if (tag.equals(row.optString("tag"))) result.put(row);
        }
        return result;
    }

    static JSONArray refresh(TodayData.Session session, JSONArray rows) throws JSONException, IOException {
        JSONArray tags = session.send("/widget-settings","GET",null).getJSONArray("tags");
        for (int start=0; start<rows.length(); start+=200) {
            int end = Math.min(start+200,rows.length());
            List<String> ids = new ArrayList<>();
            for (int i=start; i<end; i++) ids.add(rows.getJSONObject(i).getString("id"));
            JSONObject labels = session.send("/todo-tags?ids="+Uri.encode(android.text.TextUtils.join(",",ids)),
                    "GET",null).getJSONObject("tags");
            for (int i=start; i<end; i++) rows.getJSONObject(i).put("tag",labels.optString(ids.get(i-start),""));
        }
        return tags;
    }
}
