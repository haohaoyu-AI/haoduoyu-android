package xyz.haoduoyu.personal.live;

import android.content.Context;
import android.content.SharedPreferences;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.time.*;
import java.time.format.DateTimeFormatter;
import xyz.haoduoyu.personal.pwa.LiveSite;
import xyz.haoduoyu.personal.pwa.SyntheticBackend;

final class TodayData {
    static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");
    static String day(Instant now) { return now.atZone(ZONE).toLocalDate().toString(); }

    static SharedPreferences prefs(Context c) {
        return c.getSharedPreferences("today-surfaces", Context.MODE_PRIVATE);
    }

    static JSONArray rows(Context c) {
        try { return new JSONArray(prefs(c).getString("rows", "[]")); }
        catch (JSONException invalid) { return new JSONArray(); }
    }

    static String stamp(Context c) {
        long millis = prefs(c).getLong("updated", 0);
        if (millis == 0) return "等待更新";
        String timestamp = Instant.ofEpochMilli(millis).atZone(ZONE)
                .format(DateTimeFormatter.ofPattern("MM-dd HH:mm"));
        return (prefs(c).getBoolean("stale", false) ? "上次更新 " : "更新于 ") + timestamp;
    }

    static JSONArray unfinished(JSONObject data, String date) throws JSONException {
        if (!date.equals(data.getString("date"))) throw new JSONException("Unexpected date");
        JSONArray items = data.getJSONArray("items"), result = new JSONArray();
        for (int i = 0; i < items.length(); i++) {
            JSONObject item = items.getJSONObject(i);
            if (!item.getBoolean("completed") && item.isNull("deleted_at")) {
                result.put(new JSONObject().put("id", item.getString("id"))
                        .put("text", item.getString("text")).put("version", item.getLong("version")));
            }
        }
        return result;
    }

    static JSONObject request(Context c, String suffix, JSONObject change) throws IOException, JSONException {
        SyntheticBackend fixture = SyntheticBackend.from(c, null);
        String base = fixture == null ? LiveSite.ORIGIN : fixture.base();
        HttpURLConnection http = (HttpURLConnection) new URL(base + "/api/v1/todos" + suffix).openConnection();
        try {
            http.setInstanceFollowRedirects(false);
            http.setUseCaches(false);
            http.setConnectTimeout(6000);
            http.setReadTimeout(6000);
            if (change != null) {
                http.setRequestMethod("PATCH");
                http.setDoOutput(true);
                http.setRequestProperty("Origin", base);
                http.setRequestProperty("X-Public-Business", "1");
                http.setRequestProperty("Content-Type", "application/json");
                try (OutputStream out = http.getOutputStream()) {
                    out.write(change.toString().getBytes(StandardCharsets.UTF_8));
                }
            }
            if (http.getResponseCode() / 100 != 2) throw new IOException("HTTP " + http.getResponseCode());
            try (BufferedReader reader = new BufferedReader(new InputStreamReader(http.getInputStream(), StandardCharsets.UTF_8))) {
                StringBuilder json = new StringBuilder();
                for (String line; (line = reader.readLine()) != null;) json.append(line);
                return new JSONObject(json.toString()).getJSONObject("data");
            }
        } finally { http.disconnect(); }
    }
}
