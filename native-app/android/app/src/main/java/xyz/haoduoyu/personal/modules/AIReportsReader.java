package xyz.haoduoyu.personal.modules;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/** GET-only report reader. Server rows and content hashes remain opaque, unmodified values. */
public final class AIReportsReader {
    public static final ZoneId BEIJING = ZoneId.of("Asia/Shanghai");
    private static final Pattern ISO_DAY = Pattern.compile("[0-9]{4}-[0-9]{2}-[0-9]{2}");
    private static final Pattern GPT = Pattern.compile("gpt", Pattern.CASE_INSENSITIVE);
    private static final Pattern BOT = Pattern.compile("(?:^|[^a-z0-9])bot(?:$|[^a-z0-9])", Pattern.CASE_INSENSITIVE);
    private static final Pattern GEMINI = Pattern.compile("gemini", Pattern.CASE_INSENSITIVE);
    private static final long MAX_OFFSET = 999999999L;
    private final int maxPages;
    private final long maxBytes;

    public AIReportsReader() { this(1000, 16L * 1024 * 1024); }
    public AIReportsReader(int maxPages, long maxBytes) {
        if (maxPages < 1 || maxBytes < 1) throw new IllegalArgumentException("读取预算无效");
        this.maxPages = maxPages;
        this.maxBytes = maxBytes;
    }
    public static ModuleData read(ModuleApi api) throws Exception { return new AIReportsReader().fetch(api); }

    public ModuleData fetch(ModuleApi api) throws Exception {
        JSONArray collected = new JSONArray();
        Set<String> seen = new HashSet<>();
        long offset = 0, bytes = 0;
        int pages = 0;
        while (true) {
            cancelled();
            if (pages >= maxPages || offset > MAX_OFFSET)
                return partial(collected, pages, offset, "达到本轮读取预算，仍有报告未读取；未替换上次完整副本。");
            try {
                JSONObject page = api.object("/api/v1/ai-reports?offset=" + offset);
                cancelled();
                if (page == null || !(page.opt("items") instanceof JSONArray) || !(page.opt("has_more") instanceof Boolean))
                    throw new IOException("汇报分页格式无效，读取未完成");
                JSONArray items = page.getJSONArray("items");
                boolean more = page.getBoolean("has_more");
                if (items.length() > 100 || more && items.length() != 100)
                    throw new IOException("汇报分页数量无效，读取未完成");

                // Validate the whole page before exposing any of its rows.
                List<JSONObject> additions = new ArrayList<>();
                Set<String> pageIds = new HashSet<>();
                long addedBytes = 0;
                for (int i = 0; i < items.length(); i++) {
                    cancelled();
                    JSONObject row = items.optJSONObject(i);
                    requireRow(row);
                    String id = row.getString("id");
                    if (seen.contains(id) || !pageIds.add(id)) continue;
                    JSONObject exact = new JSONObject(row.toString());
                    addedBytes += exact.toString().getBytes(StandardCharsets.UTF_8).length;
                    additions.add(exact);
                }
                if (bytes + addedBytes > maxBytes)
                    return partial(collected, pages, offset, "本轮内容达到本机读取预算，后续报告未读取；上次完整副本仍保留。");
                for (JSONObject row : additions) {
                    seen.add(row.getString("id"));
                    collected.put(row);
                }
                bytes += addedBytes;
                pages++;
                if (!more) return ModuleData.complete(payload(collected, pages, JSONObject.NULL));
                // Offset describes observed server rows, never the deduplicated count.
                offset += 100;
            } catch (InterruptedException stopped) {
                throw stopped;
            } catch (Exception failure) {
                cancelled();
                // Preserve status and Retry-After so the base page can hide a denied
                // identity and respect server backoff, including after earlier pages.
                if (failure instanceof xyz.haoduoyu.personal.offline.ApiClient.ApiException) throw failure;
                if (pages == 0) throw failure;
                String reason = failure.getMessage();
                if (reason == null || reason.isEmpty()) reason = "网络或服务暂时不可用";
                if (reason.length() > 180) reason = reason.substring(0, 180);
                return partial(collected, pages, offset, "刷新未完成：" + reason + "。仅已读取 " + pages + " 页，未替换上次完整副本。");
            }
        }
    }
    private static void cancelled() throws InterruptedException {
        if (Thread.currentThread().isInterrupted()) throw new InterruptedException("汇报读取已取消");
    }
    private static void requireRow(JSONObject row) throws IOException {
        if (row == null) throw new IOException("汇报记录格式无效");
        for (String field : new String[]{"id", "author", "content", "created_at", "content_hash"})
            if (!(row.opt(field) instanceof String)) throw new IOException("汇报记录缺少有效的 " + field);
        if (row.optString("id").isEmpty()) throw new IOException("汇报记录标识为空");
    }
    private static JSONObject payload(JSONArray rows, int pages, Object nextOffset) throws Exception {
        return new JSONObject().put("items", rows).put("loaded_pages", pages).put("next_offset", nextOffset);
    }
    private static ModuleData partial(JSONArray rows, int pages, long nextOffset, String note) throws Exception {
        return new ModuleData(payload(rows, pages, nextOffset), false, note);
    }

    public static final class Content {
        public final String workDate;
        public final String displayBody;
        private Content(String workDate, String displayBody) { this.workDate = workDate; this.displayBody = displayBody; }
    }
    /** Proleptic Gregorian dates include year 0000, matching the web ISO round-trip. */
    public static boolean validDay(String value) {
        if (value == null || !ISO_DAY.matcher(value).matches()) return false;
        try { return value.equals(LocalDate.parse(value, DateTimeFormatter.ISO_LOCAL_DATE).toString()); }
        catch (DateTimeParseException invalid) { return false; }
    }
    public static Content content(String raw) {
        String value = raw == null ? "" : raw;
        int newline = value.indexOf('\n');
        String first = newline < 0 ? value : value.substring(0, newline);
        if (newline >= 0 && first.endsWith("\r")) first = first.substring(0, first.length() - 1);
        if (!validDay(first)) return new Content("", value);
        String remaining = value.substring(first.length());
        if (remaining.startsWith("\r\n")) remaining = remaining.substring(2);
        else if (remaining.startsWith("\n")) remaining = remaining.substring(1);
        return new Content(first, remaining);
    }
    public static String workDate(JSONObject row) {
        Content parsed = content(row.optString("content", ""));
        return parsed.workDate.isEmpty() ? submissionDay(row.optString("created_at", "")) : parsed.workDate;
    }
    public static Instant submissionInstant(String value) {
        if (value == null || value.isEmpty()) return null;
        try { return Instant.parse(value); } catch (DateTimeParseException ignored) { }
        try { return OffsetDateTime.parse(value, DateTimeFormatter.ISO_OFFSET_DATE_TIME).toInstant(); }
        catch (DateTimeParseException ignored) { }
        if (validDay(value)) return LocalDate.parse(value).atStartOfDay(ZoneOffset.UTC).toInstant();
        try { return LocalDateTime.parse(value, DateTimeFormatter.ISO_LOCAL_DATE_TIME).atZone(ZoneId.systemDefault()).toInstant(); }
        catch (DateTimeParseException ignored) { }
        try { return java.time.ZonedDateTime.parse(value, DateTimeFormatter.RFC_1123_DATE_TIME).toInstant(); }
        catch (DateTimeParseException ignored) { return null; }
    }
    public static String submissionDay(String value) {
        Instant stamp = submissionInstant(value);
        return stamp == null ? "" : stamp.atZone(BEIJING).toLocalDate().toString();
    }
    public static String today() { return today(Clock.systemUTC()); }
    public static String today(Clock clock) { return LocalDate.now(clock.withZone(BEIJING)).toString(); }
    public static String yesterday() { return yesterday(Clock.systemUTC()); }
    public static String yesterday(Clock clock) { return LocalDate.now(clock.withZone(BEIJING)).minusDays(1).toString(); }
    public static String moveDay(String day, int amount, String maximum) {
        if (!validDay(day) || !validDay(maximum)) throw new IllegalArgumentException("请选择有效日期");
        String next = LocalDate.parse(day).plusDays(amount).toString();
        if (!validDay(next)) return day;
        return next.compareTo(maximum) > 0 ? maximum : next;
    }
    public static int authorRank(String author) {
        String value = author == null ? "" : author;
        if (GPT.matcher(value).find()) return 0;
        if (BOT.matcher(value).find()) return 1;
        return GEMINI.matcher(value).find() ? 2 : 3;
    }
    public static final Comparator<JSONObject> DISPLAY_ORDER = (a, b) -> {
        int result = Integer.compare(authorRank(a.optString("author")), authorRank(b.optString("author")));
        if (result == 0) result = a.optString("author").toLowerCase(Locale.ROOT).compareTo(b.optString("author").toLowerCase(Locale.ROOT));
        if (result == 0) result = a.optString("created_at").compareTo(b.optString("created_at"));
        return result == 0 ? a.optString("id").compareTo(b.optString("id")) : result;
    };
    public static List<JSONObject> sorted(JSONArray rows) {
        List<JSONObject> ordered = new ArrayList<>();
        for (int i = 0; rows != null && i < rows.length(); i++) if (rows.optJSONObject(i) != null) ordered.add(rows.optJSONObject(i));
        ordered.sort(DISPLAY_ORDER);
        return ordered;
    }
}
