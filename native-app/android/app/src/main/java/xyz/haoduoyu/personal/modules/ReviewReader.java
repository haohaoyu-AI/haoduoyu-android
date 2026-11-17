package xyz.haoduoyu.personal.modules;

import org.json.JSONArray;
import org.json.JSONObject;
import xyz.haoduoyu.personal.offline.ApiClient;
import xyz.haoduoyu.personal.offline.JsonUtil;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;

/** One verified revision of the eight independent review collections. GET only. */
public final class ReviewReader {
    public static final String[] RESOURCES = {"articles", "snapshots", "reports", "playbooks",
            "benchmark-accounts", "benchmark-articles", "notes", "account-health"};
    private static final String[] KEYS = {"articles", "snapshots", "reports", "playbooks",
            "benchmarkAccounts", "benchmarkArticles", "notes", "accountHealth"};
    private static final long MAX_SAFE_INTEGER = 9007199254740991L;
    private static final int MAX_PAGES = 500;
    private static final int MAX_TOTAL_ROWS = 20000;
    private static final long MAX_UTF8_BYTES = 12L * 1024 * 1024;

    private ReviewReader() { }
    public static final class ReadFailure extends IOException {
        public final String code;
        ReadFailure(String code, String message) { super(message); this.code = code; }
    }
    private static final class RevisionChanged extends IOException {
        RevisionChanged() { super("复盘资料在读取时发生变化，尚未替换完整离线副本"); }
    }

    public static String account(String value) {
        String clean = value == null ? "" : value.trim();
        if (clean.isEmpty() || clean.getBytes(StandardCharsets.UTF_8).length > 120
                || clean.indexOf('\r') >= 0 || clean.indexOf('\n') >= 0 || clean.indexOf('\t') >= 0)
            throw new IllegalArgumentException("账号名称需为不超过 120 UTF8 字节的单行文本");
        return clean;
    }

    public static ModuleData read(ModuleApi api, String selectedAccount) throws Exception {
        String selected = account(selectedAccount);
        for (int attempt = 0; attempt < 2; attempt++) {
            try { return ModuleData.complete(round(api, selected)); }
            catch (RevisionChanged changed) { if (attempt == 1) throw changed; }
            catch (ApiClient.ApiException failure) {
                if (!"READ_REVISION_CHANGED".equals(failure.code) || attempt == 1) throw failure;
            }
        }
        throw new ReadFailure("READ_INCOMPLETE", "复盘资料没有完成读取，已保留原副本");
    }

    private static JSONObject round(ModuleApi api, String selected) throws Exception {
        JSONObject result = new JSONObject().put("account", selected);
        Long revision = null;
        int observed = 0;
        long utf8Bytes = selected.getBytes(StandardCharsets.UTF_8).length + 4096;
        Set<String> foreignArticles = new HashSet<>();
        for (int resourceIndex = 0; resourceIndex < RESOURCES.length; resourceIndex++) {
            String resource = RESOURCES[resourceIndex];
            JSONArray rows = new JSONArray();
            Set<String> seen = new HashSet<>();
            boolean finished = false;
            for (int pageIndex = 0; pageIndex < MAX_PAGES; pageIndex++) {
                interrupted();
                long offset = pageIndex * 100L;
                String path = ApiClient.PREFIX + "/review/" + resource + "?account="
                        + URLEncoder.encode(selected, "UTF-8") + "&offset=" + offset
                        + (revision == null ? "" : "&read_revision=" + revision);
                JSONObject page = api.object(path);
                if (page == null || page.optJSONArray("items") == null || !(page.opt("has_more") instanceof Boolean))
                    throw protocol("复盘分页资料不完整");
                JSONArray items = page.getJSONArray("items");
                boolean more = page.getBoolean("has_more");
                if (items.length() > 100 || more && items.length() != 100)
                    throw protocol("复盘分页数量与接口契约不符");
                long pageRevision = revision(page.opt("read_revision"));
                if (revision != null && revision.longValue() != pageRevision) throw new RevisionChanged();
                revision = pageRevision;
                for (int i = 0; i < items.length(); i++) {
                    interrupted();
                    JSONObject row = items.optJSONObject(i);
                    if (row == null || !uuid(row.opt("id")) || !seen.add(row.getString("id")))
                        throw protocol("复盘分页出现重复或无效记录，已保留原完整副本");
                    if (!(row.opt("content_hash") instanceof String)
                            || !row.getString("content_hash").matches("[a-fA-F0-9]{64}"))
                        throw protocol("复盘记录缺少服务端版本标记");
                    observed++;
                    if (observed > MAX_TOTAL_ROWS)
                        throw new ReadFailure("READ_BUDGET", "复盘资料超过单轮安全读取容量，旧完整副本仍保留");
                    utf8Bytes += row.toString().getBytes(StandardCharsets.UTF_8).length + 4;
                    if (utf8Bytes > MAX_UTF8_BYTES)
                        throw new ReadFailure("READ_BUDGET", "复盘资料超过 12 MiB 完整副本预算，未替换原完整副本");
                    if (!"snapshots".equals(resource)) {
                        if (!(row.opt("account") instanceof String)) throw protocol("复盘记录没有可核对的账号");
                        if (!selected.equals(row.getString("account"))) {
                            if ("articles".equals(resource)) foreignArticles.add(row.getString("id"));
                            continue;
                        }
                    }
                    rows.put(JsonUtil.copy(row));
                }
                if (!more) { finished = true; break; }
            }
            if (!finished) throw new ReadFailure("READ_BUDGET", "复盘分页超过本轮读取容量，未将部分数据标为完整");
            result.put(KEYS[resourceIndex], rows);
        }
        Set<String> articles = new HashSet<>();
        JSONArray records = result.getJSONArray("articles");
        for (int i = 0; i < records.length(); i++) articles.add(records.getJSONObject(i).getString("id"));
        JSONArray kept = new JSONArray(), snapshots = result.getJSONArray("snapshots");
        for (int i = 0; i < snapshots.length(); i++) {
            JSONObject row = snapshots.getJSONObject(i);
            if (!uuid(row.opt("article_id"))) throw protocol("快照缺少有效的文章关联");
            String id = row.getString("article_id");
            if (articles.contains(id)) kept.put(row);
            else if (!foreignArticles.contains(id)) throw protocol("快照对应文章不在完整清单中，旧副本仍保留");
        }
        result.put("snapshots", kept).put("read_revision", revision);
        return result;
    }

    /** Separate detail retrieval never carries a list read_revision query. */
    public static JSONObject detail(ModuleApi api, String resource, String id) throws Exception {
        boolean allowed = false;
        for (String name : RESOURCES) if (name.equals(resource)) allowed = true;
        if (!allowed || !uuid(id)) throw new IllegalArgumentException("复盘详情标识无效");
        JSONObject row = api.object(ApiClient.PREFIX + "/review/" + resource + "/" + id);
        if (row == null || !id.equals(row.optString("id"))) throw protocol("复盘详情身份不一致");
        return JsonUtil.copy(row);
    }

    private static long revision(Object raw) throws ReadFailure {
        if (!(raw instanceof Number)) throw protocol("复盘资料缺少读取版本");
        double number = ((Number) raw).doubleValue();
        if (!Double.isFinite(number) || number < 0 || number > MAX_SAFE_INTEGER || Math.floor(number) != number)
            throw protocol("复盘读取版本无效");
        return ((Number) raw).longValue();
    }
    private static boolean uuid(Object raw) {
        if (!(raw instanceof String) || !((String) raw).matches("[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}")) return false;
        try { return UUID.fromString((String) raw).toString().equalsIgnoreCase((String) raw); }
        catch (IllegalArgumentException invalid) { return false; }
    }
    private static ReadFailure protocol(String message) { return new ReadFailure("INVALID_REVIEW_RESPONSE", message); }
    private static void interrupted() throws InterruptedIOException {
        if (Thread.currentThread().isInterrupted()) throw new InterruptedIOException("复盘读取已取消");
    }
}
