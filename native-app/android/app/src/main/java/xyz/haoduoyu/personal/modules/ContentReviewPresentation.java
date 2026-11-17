package xyz.haoduoyu.personal.modules;

import java.net.URI;
import java.util.Locale;
import org.json.JSONArray;
import org.json.JSONObject;

/** Current review presentation helpers, independent of historical media and Android transport. */
final class ContentReviewPresentation {
    private ContentReviewPresentation() { }
    static JSONObject find(JSONArray rows, String key, String value) {
        if (rows != null) for (int i = 0; i < rows.length(); i++) {
            JSONObject row = rows.optJSONObject(i);
            if (row != null && value.equals(row.optString(key))) return row;
        }
        return null;
    }
    static boolean safeHttpURL(String value) {
        if (value == null || value.length() > 8192 || !value.matches("(?i)^https?://.*")) return false;
        for (int i = 0; i < value.length(); i++) {
            char ch = value.charAt(i);
            if (Character.isWhitespace(ch) || Character.isSpaceChar(ch) || ch < 0x20 || ch == 0x7f || ch == 0xfeff) return false;
        }
        try {
            URI uri = new URI(value);
            return uri.getHost() != null && !uri.getHost().isEmpty() && uri.getRawUserInfo() == null
                    && (uri.getPort() == -1 || uri.getPort() > 0 && uri.getPort() <= 65535);
        } catch (Exception invalid) { return false; }
    }
    static String number(Object value) {
        if (!(value instanceof Number)) return "—";
        double n = ((Number) value).doubleValue();
        if (!Double.isFinite(n)) return "—";
        return String.format(Locale.CHINA, Math.floor(n) == n ? "%,.0f" : "%,.1f", n);
    }
    static String fixed(double value) {
        return new java.math.BigDecimal(value).setScale(1,java.math.RoundingMode.HALF_UP).toPlainString();
    }
}
