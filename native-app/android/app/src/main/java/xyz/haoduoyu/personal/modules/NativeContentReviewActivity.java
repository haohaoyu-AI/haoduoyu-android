package xyz.haoduoyu.personal.modules;

import android.app.Activity;
import android.content.Intent;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ArrayAdapter;
import android.widget.BaseAdapter;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.PopupMenu;
import android.widget.ScrollView;
import android.widget.Spinner;
import android.widget.TextView;
import java.io.File;
import java.io.InputStream;
import java.io.OutputStream;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.json.JSONArray;
import org.json.JSONObject;
import xyz.haoduoyu.personal.NativeModuleCatalog;
import xyz.haoduoyu.personal.NativeNavigation;
import xyz.haoduoyu.personal.NativePageShell;
import xyz.haoduoyu.personal.NativeWorkbenchActivity;
import xyz.haoduoyu.personal.WorkbenchTheme;
import xyz.haoduoyu.personal.offline.ApiClient;
import xyz.haoduoyu.personal.offline.DraftExportFile;

/** Device-local content review with the same six primary sections as the website. */
public final class NativeContentReviewActivity extends Activity {
    private static final int FIRST_FILE_REQUEST = 7311;
    private static final int BENCHMARKS_PER_PAGE = 20;
    private static final String[] METRICS = {"reads", "impressions", "fan_impressions", "fan_reads", "ctr", "avg_read_seconds", "completion_rate"};
    private static final String[] NAMES = {"阅读", "展现", "粉丝展现", "粉丝阅读", "CTR", "平均阅读时长", "平均阅读完成率"};
    interface Clock { String now(); }
    static Clock clock = () -> Instant.now().toString();
    interface RemoteLoader { Future<?> load(Activity owner, String key, ModuleRuntime.Fetcher fetcher, ModuleRuntime.Callback callback); }
    static RemoteLoader remoteLoader = (owner,key,fetcher,callback) -> ModuleRuntime.get(owner).load(key,true,fetcher,callback);
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final ExecutorService files = Executors.newSingleThreadExecutor();
    private Future<?> request, fileWork;
    private NativePageShell shell;
    private LinearLayout body, articlePanel, collapseDock;
    private TextView state;
    private Button refresh;
    private JSONObject data;
    private NativeReviewPatterns patterns = new NativeReviewPatterns(new JSONObject(), "");
    private JSONArray enriched = new JSONArray();
    private String account = "V字", range = "this", articleRange = "30d", verdict = "", secondary = "cockpit", articleId = "";
    private final Set<String> columns = new HashSet<>(Collections.singleton("reads"));
    private final Set<String> closedRuleGroups = new HashSet<>();
    private boolean expanded, fullscreen, alive, resumed, loading, importPickerPending, preparingExport;
    private volatile boolean exportingWrite;
    private volatile long generation;
    private long retryAt;
    private int scrollY, listPosition, listOffset, benchmarkPage;
    private int patternKind = -1;
    private String patternGroup = "";
    private int nextFileRequest=FIRST_FILE_REQUEST, importRequest, exportRequest;
    private ListView articleList;
    private FrameLayout overlay;
    private LinearLayout sheetBody;
    private TextView sheetTitle;
    private String exportToken = "";
    private Uri deferredImport;
    private String importPickerAccount="";
    private ModuleCache.Entry offlineCandidate;
    private final Runnable cooldown = () -> { if (alive && resumed && refresh != null) refresh.setEnabled(!loading && android.os.SystemClock.elapsedRealtime() >= retryAt); };

    @Override protected void onCreate(Bundle saved) {
        super.onCreate(saved); alive = true;
        String preference = getPreferences(MODE_PRIVATE).getString("columns", "reads");
        columns.clear(); for (String key : preference.split(",", -1)) if (Arrays.asList(METRICS).contains(key)) columns.add(key);
        if (saved != null) {
            account = saved.getString("review.account", "V字"); range = saved.getString("review.range", "this");
            articleRange = saved.getString("review.articleRange", "30d"); verdict = saved.getString("review.verdict", "");
            secondary = saved.getString("review.secondary", "cockpit"); expanded = saved.getBoolean("review.expanded");
            fullscreen = saved.getBoolean("review.fullscreen"); articleId = saved.getString("review.article", "");
            scrollY = saved.getInt("review.scroll"); listPosition = saved.getInt("review.position"); listOffset = saved.getInt("review.offset");
            benchmarkPage = Math.max(0, saved.getInt("review.benchmarkPage"));
            patternKind = saved.getInt("review.patternKind", -1);
            if (patternKind < -1 || patternKind > NativeReviewPatterns.ARTICLE) patternKind = -1;
            patternGroup = saved.getString("review.patternGroup", "");
            exportToken = saved.getString("review.export", ""); retryAt = saved.getLong("review.retryAt");
            importPickerPending=saved.getBoolean("review.importPickerPending");importPickerAccount=saved.getString("review.importPickerAccount","");nextFileRequest=saved.getInt("review.nextFileRequest",FIRST_FILE_REQUEST);importRequest=saved.getInt("review.importRequest");exportRequest=saved.getInt("review.exportRequest");
        }
        try { account = ReviewReader.account(account); } catch (Exception invalid) { account = "V字"; }
        if (!range.matches("this|last|30d")) range = "this";
        if (!articleRange.matches("7d|30d|all")) articleRange = "30d";
        if (!verdict.matches("爆|中|扑|")) verdict = "";
        if ("review".equals(secondary)) secondary = "rules";
        if (!secondary.matches("cockpit|articles|benchmarks|library|rules|prompts")) secondary = "cockpit";
        if (saved != null && !saved.containsKey("review.currentSections")
                && (fullscreen || expanded || !articleId.isEmpty())) secondary = "articles";
        shell = new NativePageShell(this, "review", new NativePageShell.Callbacks() {
            public void onSettings(View anchor) { NativeNavigation.openSettings(NativeContentReviewActivity.this); }
            public void onNavigate(String tab) { navigate(tab); }
        });
        shell.host.setTag("content_review_host"); shell.setHeading("内容复盘");
        Button more = button("⋯", null); more.setTextSize(20); more.setContentDescription("内容复盘操作"); more.setOnClickListener(v -> showMenu(more));
        shell.addHeadingAction(more); setContentView(shell.host);
        state = text("正在读取本机复盘数据…", 12, WorkbenchTheme.MUTED); state.setTag("content_review_status");
        state.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE); shell.content.addView(state);
        body = column(); body.setTag("content_review_body"); shell.content.addView(body, new LinearLayout.LayoutParams(-1,-2));
        render();
    }

    private void loadLocal() {
        cancel(); final long ticket = generation; final String selected = account; loading = true;
        String restoreArticle=articleId; closeSheet(); articleId=restoreArticle; data = null; enriched = new JSONArray(); render(); status("正在读取本机复盘数据…");
        request = ModuleRuntime.get(this).loadLocal(() -> {
            ContentReviewLocalStore.Entry entry = new ContentReviewLocalStore(this).read(selected);
            if (entry == null) throw new EmptyLocal();
            return new ModuleData(entry.data.payload, true, "本机复盘数据 · " + ReviewMetrics.dateTime(Instant.ofEpochMilli(entry.savedAt).toString()) + " · 未联网更新");
        }, new ModuleRuntime.Callback() {
            private boolean current() { return alive && resumed && ticket == generation && selected.equals(account); }
            public void cached(ModuleCache.Entry entry) { }
            public void scopeChanged() { }
            public void loaded(ModuleData result,long at,boolean saved) { if (!current()) return; loading = false; try { showData(result); status(result.note); restoreReadingState(); } catch (Exception invalid) { failed(invalid,false); } }
            public void failed(Exception failure,boolean cached) { if (!current()) return; loading = false; data = null; render(); status(failure instanceof EmptyLocal ? "本机尚无“" + account + "”的完整复盘数据。可导入本机文件；不会自动联网。" : "本机复盘文件无法完整核验，原文件保留；未自动联网。"); }
        });
    }
    private static final class EmptyLocal extends java.io.IOException { }

    private void readRemote() {
        if (!alive || !resumed || android.os.SystemClock.elapsedRealtime() < retryAt) return;
        rememberReadingState(); cancel(); closeSheet(); final long ticket = generation; final String selected = account;
        loading = true; offlineCandidate = null; status("正在手动读取网站复盘数据…");
        request = remoteLoader.load(this, "review:v2:" + selected, api -> {
            ModuleData result = NativeReviewParity.read(api, selected);
            ContentReviewLocalStore.validate(result.payload, selected);
            return result;
        }, new ModuleRuntime.Callback() {
            private boolean current() { return alive && resumed && ticket == generation && selected.equals(account); }
            public void scopeChanged() { if (!current()) return; data = null; enriched = new JSONArray(); offlineCandidate = null; closeSheet(); render(); }
            public void cached(ModuleCache.Entry entry) { if (!current()) return; try { showData(entry.data); status("上次已核实身份的完整副本 · 正在手动读取最新数据"); } catch (Exception invalid) { } }
            public void offlineAvailable(ModuleCache.Entry entry,Exception failure) { if (current()) offlineCandidate = entry; }
            public void loaded(ModuleData result,long at,boolean saved) { if (!current()) return; loading = false; try { if (!result.complete) throw new java.io.IOException("本次读取未完成"); showData(result); status("完整数据已读取；未获得新的在线来源范围，不替换独立本机副本。"); restoreReadingState(); } catch (Exception invalid) { failed(invalid,data != null); } }
            public void scopedLoaded(ModuleData result,String verifiedScope,long at,boolean saved) {
                if(!current())return;loading=false;try{showData(result);status("完整数据已读取，正在保存独立本机副本…");restoreReadingState();}
                catch(Exception invalid){failed(invalid,data!=null);return;}
                fileWork=files.submit(()->{String message;try{new ContentReviewLocalStore(NativeContentReviewActivity.this).save(selected,result,at,"explicit_remote_read",verifiedScope);message="完整数据已保存至本机 · 不会自动继续联网";}catch(Exception storage){message="完整数据已读取，但独立本机副本保存失败，旧本机资料保留。";}final String outcome=message;ui.post(()->{if(current())status(outcome);});});
            }
            public void failed(Exception failure,boolean cached) {
                if (!current()) return; loading = false;
                boolean denied = failure instanceof ApiClient.ApiException && (((ApiClient.ApiException)failure).status == 401 || ((ApiClient.ApiException)failure).status == 403);
                if (denied) { scopeChanged(); status("网站访问权限需要核对，未自动重试。本机独立资料仍保留。"); return; }
                if (failure instanceof ApiClient.ApiException && ((ApiClient.ApiException)failure).status == 429) {
                    long delay = ((ApiClient.ApiException)failure).retryAfterMillis; retryAt = android.os.SystemClock.elapsedRealtime() + (delay > 0 ? Math.min(delay,86400000L) : 60000L);
                    ui.removeCallbacks(cooldown); ui.postDelayed(cooldown, retryAt - android.os.SystemClock.elapsedRealtime());
                }
                status(android.os.SystemClock.elapsedRealtime()<retryAt ? "网站读取过于频繁，暂停手动刷新；已有本机资料保留。" : data != null ? "本次读取未完成，保留上次完整数据。" : "网站数据未完整取得。可继续使用本机资料或稍后手动重试。"); render();
                if (offlineCandidate != null) body.addView(button("查看上次身份的离线副本", () -> confirmOffline()));
            }
        });
    }
    private void showData(ModuleData result) throws Exception {
        if (!result.complete) throw new java.io.IOException("未完成读取不能替换完整复盘资料");
        data = ContentReviewLocalStore.validate(result.payload, account);
        patterns = new NativeReviewPatterns(data, account);
        enriched = ReviewMetrics.enrichArticles(data, account);
        render();
    }
    private void confirmOffline() {
        final ModuleCache.Entry candidate = offlineCandidate; if (candidate == null) return;
        createSheet("离线副本"); sheetBody.addView(text("当前在线身份无法核实。此副本属于上次身份，可能过时；确认后才显示。",14,WorkbenchTheme.INK));
        sheetBody.addView(button("确认查看该离线副本", () -> { try { closeSheet(); showData(candidate.data); status("上次身份的离线副本 · 当前在线身份未核实"); } catch (Exception invalid) { status("离线副本账号或格式无法核对，没有显示。"); } }));
    }

    private void render() {
        if (body == null) return;
        boolean desiredFullscreen = fullscreen;
        if (shell.isFullscreen()) shell.setFullscreen(articlePanel,false);
        if (collapseDock != null && collapseDock.getParent() instanceof ViewGroup) {
            ((ViewGroup) collapseDock.getParent()).removeView(collapseDock);
        }
        collapseDock = null;
        body.removeAllViews();
        articleList = null;
        articlePanel = null;
        renderSectionTabs();
        if (data == null) {
            LinearLayout empty = card(24); TextView title = heading("暂无本机内容复盘数据",18); empty.addView(title);
            empty.addView(text("未取得完整数据，不能计算发文数、阅读或表现判定。",14,WorkbenchTheme.MUTED));
            empty.addView(button("导入本机复盘 JSON", () -> chooseImport())); addCard(empty,20); return;
        }
        try {
            String updated = NativeReviewParity.updateLine(data, secondary);
            if (!updated.isEmpty()) {
                TextView line = text(updated, 12, WorkbenchTheme.MUTED);
                line.setTag("review_updated_at");
                line.setPadding(0, 0, 0, dp(12));
                body.addView(line);
            }
            boolean any = false;
            for (String key : new String[]{"articles", "snapshots", "reports", "playbooks", "benchmarkAccounts", "benchmarkArticles", "notes", "prompts"}) {
                JSONArray rows = data.optJSONArray(key);
                any |= rows != null && rows.length() > 0;
            }
            if (!any) { LinearLayout empty = card(24); empty.addView(heading("暂无内容复盘数据",18)); empty.addView(text("当前账号的完整本机数据集为空。",14,WorkbenchTheme.MUTED));empty.addView(button("刷新",()->readRemote())); addCard(empty,20); return; }
            if ("cockpit".equals(secondary)) renderMetrics();
            else if ("articles".equals(secondary)) renderArticles();
            else {
                LinearLayout panel = card(18);
                switch (secondary) {
                    case "benchmarks": renderBenchmarks(panel); break;
                    case "library": renderLibrary(panel); break;
                    case "rules": renderRules(panel); break;
                    case "prompts": renderPrompts(panel); break;
                    default: break;
                }
                addCard(panel, 20);
            }
            if (desiredFullscreen && expanded && articlePanel != null) { fullscreen = true; shell.setFullscreen(articlePanel,true); }
        } catch (Exception invalid) { status("本机复盘资料无法完整呈现，原数据保留。"); }
    }

    private void renderSectionTabs() {
        Button scope = button(account, this::chooseAccount);
        scope.setTag("review_account");
        scope.setContentDescription("切换复盘账号，当前 " + account);
        LinearLayout.LayoutParams scopeLayout = new LinearLayout.LayoutParams(-2, -2);
        scopeLayout.gravity = Gravity.END;
        body.addView(scope, scopeLayout);
        HorizontalScrollView track = new HorizontalScrollView(this);
        track.setTag("review_sections");
        track.setHorizontalScrollBarEnabled(false);
        LinearLayout tabs = new LinearLayout(this);
        Button active = null;
        for (String[] tab : NativeReviewParity.SECTIONS) {
            Button button = button(tab[1], () -> switchSection(tab[0]));
            button.setTag("review_secondary_" + tab[0]);
            button.setSelected(tab[0].equals(secondary));
            button.setSingleLine(true);
            if (button.isSelected()) active = button;
            tabs.addView(button, new LinearLayout.LayoutParams(-2, -2));
        }
        track.addView(tabs, new FrameLayout.LayoutParams(-2, -2));
        addCard(track, 8);
        final Button selected = active;
        if (selected != null) track.post(() -> track.scrollTo(Math.max(0, selected.getRight() - track.getWidth()), 0));
    }

    private void switchSection(String next) {
        if (next.equals(secondary)) return;
        rememberReadingState();
        secondary = next;
        scrollY = 0;
        fullscreen = false;
        if ("articles".equals(next)) expanded = true;
        render();
        restoreReadingState();
    }
    private void renderMetrics() throws Exception {
        LinearLayout controls = new LinearLayout(this); controls.setGravity(Gravity.BOTTOM);
        LinearLayout time = column(); time.addView(text("统计时间",12,WorkbenchTheme.MUTED));
        List<String> ranges = Arrays.asList("this", "last", "30d");
        Spinner period = select(Arrays.asList("本周", "上周", "近30天"), Math.max(0, ranges.indexOf(range)));
        period.setTag("review_week"); period.setContentDescription("复盘统计时间");
        period.setOnItemSelectedListener(new Selected(index -> { String next = ranges.get(index); if (!next.equals(range)) { rememberReadingState(); range=next; render(); restoreReadingState(); } }));
        time.addView(period,new LinearLayout.LayoutParams(-1,dp(44))); controls.addView(time,new LinearLayout.LayoutParams(0,-2,1));
        refresh=button("刷新", () -> readRemote()); refresh.setTag("review_remote_refresh"); refresh.setContentDescription("手动从网站读取复盘数据"); refresh.setEnabled(!loading&&android.os.SystemClock.elapsedRealtime()>=retryAt);
        controls.addView(refresh,new LinearLayout.LayoutParams(dp(72),dp(44))); LinearLayout.LayoutParams cp=new LinearLayout.LayoutParams(-1,-2);cp.bottomMargin=dp(16);body.addView(controls,cp);
        String now = clock.now();
        JSONObject stats = ReviewMetrics.overview(enriched, range, now, true);
        boolean immature = !"last".equals(range) && stats.optInt("observedCount") == 0;
        String[] labels={"发文数","爆 / 中 / 扑","阅读中位数","CTR 中位数","平均阅读时长","平均阅读完成率"};
        String[] values={format(stats.opt("count"),"")+" 篇",format(stats.opt("hits"),"")+" / "+format(stats.opt("middle"),"")+" / "+format(stats.opt("flops"),""),format(stats.opt("readsMedian"),""),format(stats.opt("ctrMedian"),"ctr"),ReviewMetrics.reviewDuration(stats.opt("avgReadSeconds")),format(stats.opt("completion"),"completion_rate")};
        LinearLayout grid=column();grid.setTag("review_stats");
        String[] keys = {"count", "hits", "readsMedian", "ctrMedian", "avgReadSeconds", "completion"};
        JSONObject previous = stats.getJSONObject("previous");
        for (int i = 0; i < labels.length; i += 2) {
            LinearLayout row = new LinearLayout(this);
            for (int j = i; j < i + 2; j++) {
                LinearLayout stat = card(16);
                stat.setTag("review_stat_" + j);
                stat.addView(text(labels[j], 12, WorkbenchTheme.MUTED));
                boolean waiting = j >= 2 && immature;
                TextView value = heading(waiting ? "数据未满24h" : values[j], waiting ? 16 : j == 1 ? 20 : 26);
                value.setPadding(0, dp(12), 0, dp(8));
                stat.addView(value);
                String delta = ReviewMetrics.change(stats.opt(keys[j]), previous.opt(keys[j]));
                stat.addView(text(stats.getString("comparisonLabel") + (j == 1 ? " 爆 " : " ") + delta, 12, WorkbenchTheme.MUTED));
                LinearLayout.LayoutParams cell = new LinearLayout.LayoutParams(0, -1, 1);
                if (j % 2 == 0) cell.rightMargin = dp(12);
                row.addView(stat, cell);
            }
            LinearLayout.LayoutParams layout = new LinearLayout.LayoutParams(-1, -2);
            layout.bottomMargin = dp(12);
            grid.addView(row, layout);
        }
        addCard(grid, 12);
        String published = "待发布 " + stats.getInt("pendingCount") + "　已发布 " + stats.getInt("count");
        if (stats.getInt("unmatchedCount") > 0) published += "　未能对上 " + stats.getInt("unmatchedCount");
        TextView publication = text(published, 14, WorkbenchTheme.INK);
        publication.setTag("review_publication_summary");
        body.addView(publication);
        ReviewTrends trends = new ReviewTrends(enriched, data.optJSONArray("snapshots"), LocalDate.parse(stats.getString("start")),
                LocalDate.parse(stats.getString("end")), now);
        renderTrends(trends);
    }

    private void renderTrends(ReviewTrends series) {
        LinearLayout panel = card(16);
        panel.setTag("review_trends");
        if ("30d".equals(range)) {
            panel.addView(text("圆点为每篇文章的观测值，空心点为暂定。折线为过去 7 天的中位数，少于 3 篇时断开。", 12, WorkbenchTheme.MUTED));
            addChart(panel, series, NativeReviewChart.Mode.READS, "阅读走势");
            if (series.hit != null) panel.addView(text("爆款线 " + format(series.hit, ""), 12, WorkbenchTheme.MUTED));
            addChart(panel, series, NativeReviewChart.Mode.CTR, "点击率走势");
        } else {
            addChart(panel, series, NativeReviewChart.Mode.QUADRANT, "本期每篇文章卡在哪");
            String guide = "横轴为点击率，纵轴为阅读量。";
            if (series.hit != null) guide += " 爆款线 " + format(series.hit, "") + "。";
            if (series.ctrGuide != null) guide += (series.priorGuide ? " 上期" : " 本期") + "点击率中位 " + format(series.ctrGuide, "ctr") + "。";
            panel.addView(text(guide, 12, WorkbenchTheme.MUTED));
            panel.addView(heading("本期文章排行", 17));
            List<ReviewTrends.Point> ranked = new ArrayList<>(series.points);
            ranked.sort(Comparator.comparing((ReviewTrends.Point p) -> p.reads, Comparator.nullsLast(Comparator.reverseOrder())));
            if (ranked.isEmpty()) panel.addView(text("当前范围没有已发布文章。", 14, WorkbenchTheme.MUTED));
            else {
                ListView list = new ListView(this);
                list.setTag("review_trend_ranking");
                list.setNestedScrollingEnabled(true);
                list.setAdapter(new BaseAdapter() {
                    public int getCount() { return ranked.size(); }
                    public Object getItem(int index) { return ranked.get(index); }
                    public long getItemId(int index) { return index; }
                    public View getView(int index, View recycled, ViewGroup parent) {
                        ReviewTrends.Point p = ranked.get(index);
                        Button entry = button((index + 1) + ". " + fallback(p.title, "未命名文章") + "\n"
                                + p.date + "　阅读 " + format(p.reads, "") + "　点击率 " + format(p.ctr, "ctr")
                                + (p.provisional ? "　暂定" : ""), () -> openArticle(p.id));
                        entry.setAllCaps(false);
                        entry.setSingleLine(false);
                        entry.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
                        return entry;
                    }
                });
                panel.addView(list, new LinearLayout.LayoutParams(-1, dp(Math.min(264, ranked.size() * 72))));
            }
        }
        addCard(panel, 16);
    }

    private void addChart(LinearLayout panel, ReviewTrends series, NativeReviewChart.Mode mode, String heading) {
        panel.addView(heading(heading, 17));
        NativeReviewChart chart = new NativeReviewChart(this, series, mode, this::openArticle);
        chart.setTag("review_chart_" + mode.name());
        panel.addView(chart, new LinearLayout.LayoutParams(-1, dp(162)));
    }
    private void renderArticles() throws Exception {
        articlePanel = card(12);
        articlePanel.setTag("review_articles_panel");
        LinearLayout toolbar = new LinearLayout(this);
        toolbar.setGravity(Gravity.CENTER_VERTICAL);
        Button toggle = button("文章列表 · " + enriched.length() + " 篇 · " + (expanded ? "收起 ↑" : "展开 ↓"),
                this::toggleArticles);
        toggle.setTag("review_expand_articles");
        toggle.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
        toolbar.addView(toggle, new LinearLayout.LayoutParams(0, -2, 1));
        articlePanel.addView(toolbar);
        if (!expanded) {
            addCard(articlePanel, 20);
            return;
        }
        Button full = button(fullscreen ? "退出全屏" : "全屏显示", () -> {
            rememberReadingState();
            fullscreen = !fullscreen;
            render();
            restoreReadingState();
        });
        full.setTag("review_fullscreen");
        toolbar.addView(full, new LinearLayout.LayoutParams(-2, -2));

        LinearLayout contents = column();
        articlePanel.addView(contents, new LinearLayout.LayoutParams(-1, fullscreen ? 0 : -2, fullscreen ? 1 : 0));
        List<JSONObject> rows = filteredArticles();
        contents.addView(patternFilters(rows));
        if (patternKind != -1 && !patternGroup.isEmpty()) {
            rows.removeIf(row -> !patternGroup.equals(fallback(patterns.name(row, patternKind), "未分类")));
        }
        contents.addView(articleFilters(rows.size()));
        if (rows.isEmpty()) {
            contents.addView(text("当前筛选下没有文章", 14, WorkbenchTheme.MUTED));
        } else {
            articleList = new ListView(this);
            articleList.setTag("review_article_list");
            articleList.setDivider(null);
            articleList.setDividerHeight(dp(8));
            articleList.setBackgroundColor(Color.TRANSPARENT);
            articleList.setAdapter(new ArticleAdapter(rows));
            articleList.setItemsCanFocus(true);
            articleList.setOnItemClickListener((parent, view, position, id) -> openArticle(rows.get(position).optString("id")));
            articleList.setNestedScrollingEnabled(true);
            int height = Math.min(420, Math.max(160, rows.size() * 180));
            contents.addView(articleList, new LinearLayout.LayoutParams(-1, fullscreen ? 0 : dp(height), fullscreen ? 1 : 0));
            articleList.setSelectionFromTop(listPosition, listOffset);
        }

        collapseDock = column();
        collapseDock.setTag("review_collapse_dock");
        collapseDock.setPadding(dp(16), dp(8), dp(16), dp(8));
        collapseDock.setBackgroundColor(getColor(xyz.haoduoyu.personal.R.color.color_surface));
        collapseDock.addView(button("收起文章列表 ↑", this::toggleArticles), new LinearLayout.LayoutParams(-1, -2));
        if (fullscreen) articlePanel.addView(collapseDock, new LinearLayout.LayoutParams(-1, -2));
        else shell.root.addView(collapseDock, shell.root.indexOfChild(shell.navigation), new LinearLayout.LayoutParams(-1, -2));
        addCard(articlePanel, 20);
    }

    private void toggleArticles() {
        rememberReadingState();
        expanded = !expanded;
        if (!expanded) fullscreen = false;
        render();
        restoreReadingState();
    }

    private View patternFilters(List<JSONObject> rows) {
        LinearLayout filters = column();
        List<String> names = new ArrayList<>(Collections.singletonList("全部套路"));
        List<Integer> kinds = new ArrayList<>(Collections.singletonList(-1));
        List<List<NativeReviewPatterns.Group>> byKind = new ArrayList<>();
        for (int i = NativeReviewPatterns.TITLE; i <= NativeReviewPatterns.ARTICLE; i++) {
            List<NativeReviewPatterns.Group> groups = patterns.groups(rows, i);
            byKind.add(groups);
            if (!groups.isEmpty()) {
                names.add(NativeReviewPatterns.LABELS[i]);
                kinds.add(i);
            }
        }
        if (!kinds.contains(patternKind)) {
            patternKind = -1;
            patternGroup = "";
        }
        if (kinds.size() == 1) return filters;
        LinearLayout controls = new LinearLayout(this);
        Spinner kind = select(names, kinds.indexOf(patternKind));
        kind.setTag("review_pattern_dimension");
        kind.setContentDescription("文章套路筛选维度");
        kind.setOnItemSelectedListener(new Selected(index -> {
            int selected = kinds.get(index);
            if (selected != patternKind) selectPattern(selected, "");
        }));
        addHalf(controls, labelledFilter("按套路筛选", kind), false);
        if (patternKind != -1) {
            List<NativeReviewPatterns.Group> groups = byKind.get(patternKind);
            List<String> labels = new ArrayList<>(Collections.singletonList("全部分类"));
            NativeReviewPatterns.Group current = null;
            int selectedIndex = 0;
            for (NativeReviewPatterns.Group group : groups) {
                labels.add(group.name + " · " + group.count + " 篇");
                if (group.name.equals(patternGroup)) {
                    current = group;
                    selectedIndex = labels.size() - 1;
                }
            }
            if (current == null) patternGroup = "";
            Spinner choices = select(labels, selectedIndex);
            choices.setTag("review_pattern_group");
            choices.setContentDescription("套路分类");
            choices.setOnItemSelectedListener(new Selected(index -> {
                String group = index == 0 ? "" : groups.get(index - 1).name;
                if (!group.equals(patternGroup)) selectPattern(patternKind, group);
            }));
            addHalf(controls, labelledFilter("分类", choices), true);
            filters.addView(controls);
            if (current != null) {
                String details = current.details();
                if (!details.isEmpty()) {
                    TextView note = text(details, 12, WorkbenchTheme.MUTED);
                    note.setTag("review_pattern_annotation");
                    filters.addView(note);
                }
            }
        } else {
            filters.addView(controls);
        }
        return filters;
    }

    private void selectPattern(int kind, String group) {
        rememberReadingState();
        patternKind = kind;
        patternGroup = group;
        listPosition = 0;
        listOffset = 0;
        render();
        restoreReadingState();
    }

    private void addArticlePatterns(LinearLayout parent, JSONObject row, boolean filters) {
        for (int index = NativeReviewPatterns.TITLE; index <= NativeReviewPatterns.ARTICLE; index++) {
            final int kind = index;
            String name = patterns.name(row, kind);
            if (name.isEmpty()) continue;
            String label = NativeReviewPatterns.LABELS[kind] + " · " + name;
            if (filters) {
                Button pattern = button(label, () -> selectPattern(kind, name));
                pattern.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
                pattern.setTag("review_article_pattern_" + kind);
                parent.addView(pattern);
            } else {
                parent.addView(text(label, 13, WorkbenchTheme.ACCENT));
            }
        }
    }

    private LinearLayout articleFilters(int count) {
        LinearLayout filters = column();
        filters.setTag("review_article_filters");
        Spinner date = select(Arrays.asList("近 7 天", "近 30 天", "全部时间"),
                "7d".equals(articleRange) ? 0 : "all".equals(articleRange) ? 2 : 1);
        date.setTag("review_article_range");
        date.setOnItemSelectedListener(new Selected(index -> {
            String next = new String[]{"7d", "30d", "all"}[index];
            if (!next.equals(articleRange)) { articleRange = next; listPosition = 0; render(); }
        }));
        Spinner judgement = select(Arrays.asList("全部判定", "爆", "中", "扑"),
                Arrays.asList("", "爆", "中", "扑").indexOf(verdict));
        judgement.setTag("review_verdict_filter");
        judgement.setOnItemSelectedListener(new Selected(index -> {
            String next = new String[]{"", "爆", "中", "扑"}[index];
            if (!next.equals(verdict)) { verdict = next; listPosition = 0; render(); }
        }));
        LinearLayout first = new LinearLayout(this);
        addHalf(first, labelledFilter("发布时间", date), false);
        addHalf(first, labelledFilter("表现判定", judgement), true);
        filters.addView(first);
        LinearLayout second = new LinearLayout(this);
        second.setGravity(Gravity.CENTER_VERTICAL);
        Button metricChoice = button("显示指标", this::chooseColumns);
        metricChoice.setTag("review_choose_metrics");
        addHalf(second, metricChoice, false);
        TextView total = text(count + " 篇", 12, WorkbenchTheme.MUTED);
        total.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
        addHalf(second, total, true);
        filters.addView(second);
        return filters;
    }

    private LinearLayout labelledFilter(String label, Spinner choice) {
        LinearLayout field = column();
        field.addView(text(label, 12, WorkbenchTheme.MUTED));
        field.addView(choice, new LinearLayout.LayoutParams(-1, dp(44)));
        return field;
    }

    private void addHalf(LinearLayout row, View cell, boolean second) {
        LinearLayout.LayoutParams layout = new LinearLayout.LayoutParams(0, -2, 1);
        if (second) layout.setMarginStart(dp(12));
        row.addView(cell, layout);
    }

    private List<JSONObject> filteredArticles() {
        String today=ReviewMetrics.day(clock.now());String start="all".equals(articleRange)?"":LocalDate.parse(today).minusDays("7d".equals(articleRange)?6:29).toString();List<JSONObject> result=new ArrayList<>();
        for(JSONObject row:objects(enriched)){String day=ReviewMetrics.day(row.optString("published_at"));if(!start.isEmpty()&&(day.isEmpty()||day.compareTo(start)<0||day.compareTo(today)>0))continue;if(!verdict.isEmpty()&&!verdict.equals(row.optString("verdict")))continue;result.add(row);}result.sort(Comparator.comparing((JSONObject row)->ReviewMetrics.day(row.optString("published_at"))).reversed().thenComparing(row->row.optString("published_at"),Comparator.reverseOrder()).thenComparing(row->row.optString("id")));return result;
    }
    private final class ArticleAdapter extends BaseAdapter {
        final List<JSONObject> rows;
        final NativeArticleFunnel funnel;
        ArticleAdapter(List<JSONObject> rows) throws org.json.JSONException {
            this.rows = rows;
            funnel = new NativeArticleFunnel(rows, data.optJSONArray("snapshots"), clock.now());
        }
        public int getCount() { return rows.size(); }
        public JSONObject getItem(int position) { return rows.get(position); }
        public long getItemId(int position) { return position; }
        public View getView(int position, View recycled, ViewGroup parent) {
            JSONObject row = getItem(position);
            return compactArticle(row, funnel.observation(row), funnel.diagnosis(row));
        }
    }
    private View compactArticle(JSONObject row, JSONObject observation, String diagnosis) {
        String id = row.optString("id");
        LinearLayout item = card(12);
        item.setTag("review_article_" + id);
        item.addView(text(ReviewMetrics.dateTime(row.optString("published_at")), 12, WorkbenchTheme.MUTED));
        Button title = button(row.optString("title", "未命名文章"), () -> openArticle(id));
        title.setTag("review_article_title");
        title.setTextSize(15);
        title.setTypeface(null, Typeface.BOLD);
        title.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
        title.setSingleLine(false);
        title.setEllipsize(null);
        title.setPadding(0, dp(6), 0, dp(6));
        title.setBackgroundColor(Color.TRANSPARENT);
        item.addView(title, new LinearLayout.LayoutParams(-1, -2));
        addArticlePatterns(item, row, true);
        sampleLabel(item, row);
        item.addView(articleMetric("卡在哪", diagnosis, "", WorkbenchTheme.INK));
        List<View> cells = new ArrayList<>();
        String age = observation.isNull("hours") ? "" : "发布后 "
                + ReviewMetrics.observationHours(observation.opt("hours")) + " 小时";
        for (int i = 0; i < METRICS.length; i++) {
            if (!columns.contains(METRICS[i])) continue;
            String metric = METRICS[i];
            JSONObject source = NativeArticleFunnel.metricObservation(observation, metric);
            String value = ReviewMetrics.formatListMetric(source, metric);
            String detail = "reads".equals(metric) ? age : "";
            if (source != observation && !"—".equals(value)) {
                String hours = ReviewMetrics.observationHours(source.opt("hours"));
                detail = hours.isEmpty() ? "最近一次采集" : "最近采集 · 发布后 " + hours + " 小时";
            }
            cells.add(articleMetric(NAMES[i], value, detail, WorkbenchTheme.INK));
        }
        String kind = observation.optString("kind");
        String judgement = "longtail".equals(kind) ? "长尾" : articleVerdict(row);
        String supplement = columns.contains("reads") ? "" : "immature".equals(kind) ? "未满24h" : age;
        if (!judgement.isEmpty() || !supplement.isEmpty()) {
            cells.add(articleMetric("判定", judgement, supplement, WorkbenchTheme.ACCENT));
        }
        for (int index = 0; index < cells.size(); index += 2) {
            LinearLayout metrics = new LinearLayout(this);
            metrics.setTag("review_metric_pair");
            addHalf(metrics, cells.get(index), false);
            addHalf(metrics, index + 1 < cells.size() ? cells.get(index + 1) : new View(this), true);
            LinearLayout.LayoutParams layout = new LinearLayout.LayoutParams(-1, -2);
            layout.topMargin = dp(6);
            item.addView(metrics, layout);
        }
        return item;
    }

    private View articleMetric(String label, String value, String detail, int color) {
        LinearLayout metric = column();
        metric.addView(text(label, 11, WorkbenchTheme.MUTED));
        if (!value.isEmpty()) metric.addView(text(value, 13, color));
        if (!detail.isEmpty()) metric.addView(text(detail, 11, WorkbenchTheme.MUTED));
        return metric;
    }

    private static String articleVerdict(JSONObject row) {
        String verdict = row.optString("verdict");
        return "爆".equals(verdict) || "中".equals(verdict) || "扑".equals(verdict) ? verdict : "";
    }

    private static String optionalText(JSONObject row, String key) {
        return row == null || row.isNull(key) ? "" : row.optString(key).trim();
    }
    private void chooseColumns(){createSheet("显示指标");for(int i=0;i<METRICS.length;i++){final String key=METRICS[i];CheckBox check=new CheckBox(this);check.setText(NAMES[i]);check.setTextSize(16);check.setMinHeight(dp(44));check.setChecked(columns.contains(key));check.setTag("review_column_"+key);check.setOnCheckedChangeListener((view,checked)->{rememberReadingState();if(checked)columns.add(key);else columns.remove(key);List<String> ordered=new ArrayList<>();for(String allowed:METRICS)if(columns.contains(allowed))ordered.add(allowed);getPreferences(MODE_PRIVATE).edit().putString("columns",android.text.TextUtils.join(",",ordered)).apply();render();restoreReadingState();});sheetBody.addView(check,new LinearLayout.LayoutParams(-1,dp(44)));}}

    private void renderBenchmarks(LinearLayout parent) throws Exception {
        JSONArray benchmarks=data.optJSONArray("benchmarkAccounts");if(benchmarks.length()==0)parent.addView(heading("暂无对标账号",16));
        for(JSONObject benchmark:objects(benchmarks)){String name=benchmark.optString("name","未命名账号");if(safe(benchmark.optString("profile_url")))parent.addView(link(name,benchmark.optString("profile_url")));else parent.addView(heading(name,18));feature(parent,"选题方向",benchmark.optString("topic_focus"));JSONArray patterns=arrayValue(benchmark.opt("title_patterns"));if(patterns.length()>0){section(parent,"标题特点");for(int i=0;i<patterns.length();i++)parent.addView(prose(patterns.optString(i)));}feature(parent,"其他特点",benchmark.optString("structure_notes_md"));rule(parent);}
    }

    private List<JSONObject> benchmarkReferences() {
        List<JSONObject> references = objects(data.optJSONArray("benchmarkArticles"));
        references.sort(Comparator.comparing((JSONObject row) -> ReviewMetrics.day(row.optString("published_at")))
                .reversed().thenComparing(row -> row.optString("id")));
        return references;
    }

    private void showBenchmark(String id) {
        closeSheet();
        List<JSONObject> references = benchmarkReferences();
        for (int index = 0; index < references.size(); index++) {
            if (id.equals(references.get(index).optString("id"))) {
                benchmarkPage = index / BENCHMARKS_PER_PAGE;
                break;
            }
        }
        if ("library".equals(secondary)) render();
        else switchSection("library");
        View target = body.findViewWithTag("review_benchmark_" + id);
        if (target != null) target.post(() -> target.requestRectangleOnScreen(
                new android.graphics.Rect(0, 0, target.getWidth(), target.getHeight()), true));
    }

    private void renderLibrary(LinearLayout parent) {
        JSONArray benchmarks = data.optJSONArray("benchmarkAccounts");
        List<JSONObject> references = benchmarkReferences();
        if (references.isEmpty()) {
            parent.addView(text("暂无爆文", 14, WorkbenchTheme.MUTED));
            return;
        }
        int pages = (references.size() + BENCHMARKS_PER_PAGE - 1) / BENCHMARKS_PER_PAGE;
        benchmarkPage = Math.min(benchmarkPage, pages - 1);
        int start = benchmarkPage * BENCHMARKS_PER_PAGE;
        int end = Math.min(start + BENCHMARKS_PER_PAGE, references.size());
        benchmarkPaging(parent, pages, references.size());
        java.util.Map<String, List<JSONObject>> imitations = new java.util.HashMap<>();
        for (JSONObject article : objects(enriched)) {
            String id = optionalText(article, "reference_article_id");
            if (!id.isEmpty()) imitations.computeIfAbsent(id, key -> new ArrayList<>()).add(article);
        }
        for (JSONObject reference : references.subList(start, end)) {
            String id = reference.optString("id");
            LinearLayout item = card(16);
            item.setTag("review_benchmark_" + id);
            JSONObject owner = ContentReviewPresentation.find(benchmarks, "id", reference.optString("benchmark_account_id"));
            item.addView(text("发布时间 " + fallback(ReviewMetrics.dateTime(reference.optString("published_at")), "未知")
                    + "\n账号 " + (owner == null ? "未命名账号" : owner.optString("name")), 12, WorkbenchTheme.MUTED));
            String title = reference.optString("title", "未命名文章"), url = reference.optString("url");
            item.addView(safe(url) ? link(title, url) : heading(title, 15));
            item.addView(text("阅读 " + format(reference.opt("reads"), "") + " · 配图数 " + format(reference.opt("image_count"), "")
                    + "\n收录日期 " + fallback(ReviewMetrics.dateTime(reference.optString("collected_on")), "未知"), 13, WorkbenchTheme.INK));
            List<JSONObject> usedBy = imitations.getOrDefault(id, Collections.emptyList());
            for (JSONObject article : usedBy) {
                item.addView(button("已仿：" + article.optString("title"), () -> openArticle(article.optString("id"))));
            }
            if (usedBy.isEmpty()) item.addView(text("已仿 —", 12, WorkbenchTheme.MUTED));
            LinearLayout.LayoutParams layout = new LinearLayout.LayoutParams(-1, -2);
            layout.topMargin = dp(12);
            parent.addView(item, layout);
        }
        if (pages > 1) benchmarkPaging(parent, pages, references.size());
    }

    private void benchmarkPaging(LinearLayout parent, int pages, int total) {
        TextView count = text("共 " + total + " 篇" + (pages > 1 ? " · " + (benchmarkPage + 1) + " / " + pages + " 页" : ""),
                13, WorkbenchTheme.MUTED);
        count.setGravity(Gravity.CENTER);
        count.setTag("review_benchmark_page");
        parent.addView(count);
        if (pages <= 1) return;
        LinearLayout controls = new LinearLayout(this);
        Button previous = button("上一页", () -> moveBenchmarkPage(-1));
        previous.setEnabled(benchmarkPage > 0);
        previous.setTag("review_benchmark_previous");
        addHalf(controls, previous, false);
        Button next = button("下一页", () -> moveBenchmarkPage(1));
        next.setEnabled(benchmarkPage + 1 < pages);
        next.setTag("review_benchmark_next");
        addHalf(controls, next, true);
        parent.addView(controls);
    }

    private void moveBenchmarkPage(int offset) {
        benchmarkPage += offset;
        scrollY = 0;
        render();
        restoreReadingState();
    }

    private void renderPrompts(LinearLayout parent) {
        List<NativeReviewParity.PromptCard> prompts = NativeReviewParity.displayedPrompts(data, account);
        if (prompts.isEmpty()) {
            parent.addView(heading("本机暂无提示词", 16));
            return;
        }
        TextView summary = text("共 " + prompts.size() + " 份提示词", 13, WorkbenchTheme.MUTED);
        summary.setTag("review_prompt_summary");
        summary.setPadding(0, 0, 0, dp(12));
        parent.addView(summary);
        for (NativeReviewParity.PromptCard prompt : prompts) {
            JSONObject source = prompt.source;
            List<String> detail = new ArrayList<>();
            if (prompt.fromHandbook) detail.add("规则手册中的提示词");
            else {
                String label = optionalText(source, "title");
                if (!label.isEmpty() && !label.equals(prompt.title)) detail.add(label);
                if (!source.isNull("version")) detail.add("v" + source.optString("version"));
            }
            String dates = updateMeta(ReviewMetrics.dateTime(source.optString("created_at")),
                    ReviewMetrics.dateTime(source.optString("updated_at")));
            String meta = String.join(" · ", detail);
            if (!dates.isEmpty()) meta += (meta.isEmpty() ? "" : "\n") + dates;
            addPromptCard(parent, prompt.title, meta, prompt.content);
        }
    }

    private void addPromptCard(LinearLayout parent, String title, String detail, String content) {
        LinearLayout panel = card(14);
        panel.addView(heading(title, 16));
        if (!detail.isEmpty()) panel.addView(text(detail, 12, WorkbenchTheme.MUTED));
        TextView source = text(content, 13, WorkbenchTheme.INK);
        source.setTag("review_prompt_source");
        source.setTextIsSelectable(true);
        panel.addView(source);
        if (content.length() > 600 || content.chars().filter(value -> value == '\n').count() >= 10) {
            source.setMaxLines(6);
            Button toggle = button("展开全文", null);
            toggle.setOnClickListener(v -> {
                boolean expanded = source.getMaxLines() != Integer.MAX_VALUE;
                source.setMaxLines(expanded ? Integer.MAX_VALUE : 6);
                toggle.setText(expanded ? "收起全文" : "展开全文");
            });
            panel.addView(toggle);
        }
        panel.addView(button("复制完整提示词", () -> {
            ClipboardManager clipboard = getSystemService(ClipboardManager.class);
            if (clipboard != null) clipboard.setPrimaryClip(ClipData.newPlainText(title, content));
        }));
        LinearLayout.LayoutParams layout = new LinearLayout.LayoutParams(-1, -2);
        layout.bottomMargin = dp(12);
        parent.addView(panel, layout);
    }

    private String updateMeta(String since, String updated) {
        List<String> times = new ArrayList<>();
        if (!since.isEmpty()) times.add("生效 " + since);
        if (!updated.isEmpty()) times.add("最后更新 " + updated);
        return times.isEmpty() ? "" : String.join(" · ", times) + " · 北京时间";
    }
    private void renderRules(LinearLayout parent) throws Exception {
        List<JSONObject> books=objects(data.optJSONArray("playbooks"));books.removeIf(book->!"active".equals(book.optString("status")));books.sort(Comparator.comparingDouble((JSONObject book)->book.optDouble("version")).reversed().thenComparing(book->book.optString("published_on"),Comparator.reverseOrder()));
        if (books.isEmpty()) {
            parent.addView(heading("暂无生效手册", 16));
            return;
        }
        JSONObject book = books.get(0);
        String markdown = book.optString("content_md");
        String title = "规则手册 " + format(book.opt("version"), "");
        String first = markdown.split("\\R", 2)[0];
        if (first.startsWith("# ")) title = first.substring(2).trim();
        parent.addView(heading(title, 20));
        JSONArray rules = arrayValue(book.opt("rules"));
        parent.addView(text("共 " + rules.length() + " 条规则", 12, WorkbenchTheme.MUTED));
        String since = fallback(ReviewMetrics.dateTime(book.optString("created_at")), ReviewMetrics.day(book.optString("published_on")));
        Instant updated = NativeReviewParity.updateTime(book);
        String times = updateMeta(since, updated == null ? "" : ReviewMetrics.dateTime(updated.toString()));
        if (!times.isEmpty()) parent.addView(text(times, 12, WorkbenchTheme.MUTED));
        String intro = NativeReviewParity.rulesIntro(markdown);
        if (!intro.isEmpty()) parent.addView(prose(intro));
        String[][] groups={{"keep_topic","选题"},{"drop_topic","放弃选题"},{"title","标题"},{"body","正文"},{"audience","读者"},{"checklist","自检清单"},{"other","其他"}};Set<String> known=new HashSet<>();for(String[] group:groups)known.add(group[0]);for(String[] group:groups){List<JSONObject> members=new ArrayList<>();for(JSONObject r:objects(rules))if(group[0].equals(r.optString("section"))||"other".equals(group[0])&&!known.contains(r.optString("section")))members.add(r);if("other".equals(group[0])&&members.isEmpty())continue;LinearLayout content=column();Button toggle=button((closedRuleGroups.contains(group[0])?"▸ ":"▾ ")+group[1]+" · "+members.size()+" 条",()->{if(!closedRuleGroups.remove(group[0]))closedRuleGroups.add(group[0]);render();});toggle.setTag("review_rules_"+group[0]);parent.addView(toggle);content.setVisibility(closedRuleGroups.contains(group[0])?View.GONE:View.VISIBLE);for(JSONObject r:members){LinearLayout row=new LinearLayout(this);TextView id=text(r.optString("rule_id"),12,WorkbenchTheme.MUTED);row.addView(id,new LinearLayout.LayoutParams(dp(70),-2));LinearLayout full=column();full.addView(prose(r.optString("text","未提供规则内容")));String evidence=r.optString("evidence_note");if(evidence.isEmpty())evidence=evidence(r.opt("evidence"));if(!evidence.isEmpty())full.addView(text(firstSentence(evidence),12,WorkbenchTheme.MUTED));row.addView(full,new LinearLayout.LayoutParams(0,-2,1));row.setPadding(dp(4),dp(14),dp(4),dp(14));content.addView(row);rule(content);}parent.addView(content);}
    }

    private void openArticle(String id) {
        JSONObject row=ContentReviewPresentation.find(enriched,"id",id);rememberReadingState();articleId=id;createSheet(row==null?"未找到文章":"文章详情");
        if(row==null){sheetBody.addView(text("文章可能已移除或不属于当前账号。",14,WorkbenchTheme.MUTED));return;}
        sheetBody.addView(text(fallback(ReviewMetrics.dateTime(row.optString("published_at")),"发布时间未提供")+" · 上海时间",12,WorkbenchTheme.MUTED));sheetBody.addView(heading(row.optString("title","未命名文章"),22));
        addArticlePatterns(sheetBody, row, false);
        String judgement = articleVerdict(row);
        if(!judgement.isEmpty())sheetBody.addView(text(judgement,14,WorkbenchTheme.ACCENT));if(safe(row.optString("url")))sheetBody.addView(link("查看原文 ↗",row.optString("url")));else sheetBody.addView(text("未提供原文链接",12,WorkbenchTheme.MUTED));
        JSONObject snapshot=latestSnapshot(row.optString("id"));LinearLayout traffic=card(16);traffic.setTag("review_traffic_card");if(snapshot!=null)traffic.addView(text("数据日期 "+snapshot.optString("snapshot_date"),12,WorkbenchTheme.MUTED));LinearLayout primary=new LinearLayout(this);for(String[] metric:new String[][]{{"impressions","展现量","fan_impressions","粉丝展现量"},{"reads","阅读量","fan_reads","粉丝阅读量"}}){LinearLayout cell=column();cell.addView(text(metric[1],12,WorkbenchTheme.MUTED));cell.addView(heading(trafficNumber(snapshot,metric[0]),24));cell.addView(text(metric[3]+" "+trafficNumber(snapshot,metric[2]),12,WorkbenchTheme.MUTED));primary.addView(cell,new LinearLayout.LayoutParams(0,-2,1));}traffic.addView(primary);rule(traffic);LinearLayout other=new LinearLayout(this);for(String[] metric:new String[][]{{"ctr","点击率"},{"completion_rate","平均阅读完成率"},{"avg_read_seconds","平均阅读时长"}}){LinearLayout cell=column();cell.addView(text(metric[1],12,WorkbenchTheme.MUTED));cell.addView(heading(trafficNumber(snapshot,metric[0]),14));other.addView(cell,new LinearLayout.LayoutParams(0,-2,1));}traffic.addView(other);LinearLayout.LayoutParams p=new LinearLayout.LayoutParams(-1,-2);p.topMargin=dp(20);p.bottomMargin=dp(24);sheetBody.addView(traffic,p);
        articleSection("流量来源",ReportDetails.percentages(snapshot==null?null:snapshot.opt("traffic_sources"),false));
        Object curve=snapshot==null?null:snapshot.opt("completion_curve");
        java.util.List<ReportDetails.Share> points=ReportDetails.shares(curve,true);
        articleSection("读完曲线",ReportDetails.percentages(curve,true),points.isEmpty()?null:new RetentionCurve(this,points));
        articleSection("文章备注",ReportDetails.remarks(data.optJSONArray("notes"),id));
        LinearLayout imitation=card(16);imitation.addView(text("仿",12,WorkbenchTheme.MUTED));JSONObject reference=sampleReference(row);if(reference!=null)imitation.addView(button(fallback(optionalText(reference,"title"),"未命名文章"),()->showBenchmark(reference.optString("id"))));else{String title=optionalText(row,"sample_title"),url=optionalText(row,"sample_url");String label=fallback(title,safe(url)?"参考文章":"自选题");if(safe(url))imitation.addView(link(label,url));else imitation.addView(text(label,14,WorkbenchTheme.INK));}sheetBody.addView(imitation);
    }
    private void articleSection(String title,java.util.List<String> lines) {
        articleSection(title,lines,null);
    }
    private void articleSection(String title,java.util.List<String> lines,View chart) {
        LinearLayout section=column(),details=column();
        if(chart!=null)details.addView(chart,new LinearLayout.LayoutParams(-1,dp(120)));
        TextView content=text(lines.isEmpty()?"尚无记录":String.join("\n",lines),16,WorkbenchTheme.INK);
        details.addView(content);details.setVisibility(View.GONE);
        Button toggle=button(title+" ▾",null);toggle.setOnClickListener(v->{boolean open=details.getVisibility()!=View.VISIBLE;
            details.setVisibility(open?View.VISIBLE:View.GONE);toggle.setText(title+(open?" ▴":" ▾"));});
        section.addView(toggle);section.addView(details);sheetBody.addView(section);
    }
    private JSONObject latestSnapshot(String article){JSONObject newest=null;for(JSONObject snapshot:objects(data.optJSONArray("snapshots"))){if(!article.equals(snapshot.optString("article_id")))continue;String date=ReviewMetrics.day(snapshot.optString("snapshot_date"));if(date.isEmpty())continue;if(newest==null||date.compareTo(ReviewMetrics.day(newest.optString("snapshot_date")))>0||date.equals(ReviewMetrics.day(newest.optString("snapshot_date")))&&snapshot.optString("id").compareTo(newest.optString("id"))>0)newest=snapshot;}return newest;}
    private String trafficNumber(JSONObject snapshot,String key){Object value=snapshot==null?null:snapshot.opt(key);Double n=ReviewMetrics.finiteNumber(value);if(n==null||n<0||("ctr".equals(key)||"completion_rate".equals(key))&&n>100)return "—";if("avg_read_seconds".equals(key)){long seconds=(long)Math.floor(n+.5);return seconds/60+"分"+seconds%60+"秒";}if("ctr".equals(key)||"completion_rate".equals(key))return format(n,key);return ContentReviewPresentation.number(n);}
    private JSONObject sampleReference(JSONObject row) {
        String id = optionalText(row, "reference_article_id");
        return id.isEmpty() ? null : ContentReviewPresentation.find(data.optJSONArray("benchmarkArticles"), "id", id);
    }
    private void sampleLabel(LinearLayout parent, JSONObject row) {
        JSONObject reference = sampleReference(row);
        String title = fallback(optionalText(reference, "title"), optionalText(row, "sample_title"));
        if (title.isEmpty() && !safe(optionalText(reference, "url")) && !safe(optionalText(row, "sample_url"))) return;
        Double reads = reference == null ? null : ReviewMetrics.finiteNumber(reference.opt("reads"));
        String count = reads != null && reads >= 0 ? "（阅读 " + ContentReviewPresentation.number(reads) + "）" : "";
        parent.addView(text("仿：" + fallback(title, "参考文章") + count, 12, WorkbenchTheme.MUTED));
    }

    private void showMenu(View anchor){PopupMenu menu=new PopupMenu(this,anchor);menu.getMenu().add("每日指标（只读）").setOnMenuItemClickListener(item->{DailyMetricsSheet.open(this,RemindersReader.today(System.currentTimeMillis()));return true;});menu.getMenu().add(0,1,0,"导入本机复盘 JSON").setOnMenuItemClickListener(item->{chooseImport();return true;});menu.getMenu().add(0,2,1,"导出本机复盘 JSON").setEnabled(data!=null).setOnMenuItemClickListener(item->{chooseExport();return true;});menu.getMenu().add(0,3,2,"切换复盘账号").setOnMenuItemClickListener(item->{chooseAccount();return true;});menu.getMenu().add(0,4,3,"手动读取网站数据").setEnabled(android.os.SystemClock.elapsedRealtime()>=retryAt).setOnMenuItemClickListener(item->{readRemote();return true;});menu.show();}
    private void chooseAccount(){createSheet("切换复盘账号");EditText input=new EditText(this);input.setSingleLine(true);input.setText(account);input.setTextSize(16);input.setContentDescription("复盘账号名称");sheetBody.addView(input,new LinearLayout.LayoutParams(-1,dp(44)));sheetBody.addView(text("只切换本机数据集，不自动联网。",12,WorkbenchTheme.MUTED));sheetBody.addView(button("切换",()->{try{String next=ReviewReader.account(input.getText().toString());closeSheet();if(!next.equals(account)){account=next;articleId="";expanded=false;fullscreen=false;listPosition=0;benchmarkPage=0;patternKind=-1;patternGroup="";loadLocal();}}catch(Exception invalid){input.setError(invalid.getMessage());}}));}
    private void chooseImport(){if(!resumed||importPickerPending)return;if(nextFileRequest>65534){status("本页文件选择次数已达安全上限，请重新打开复盘页面。");return;}Intent intent=new Intent(Intent.ACTION_OPEN_DOCUMENT).setType("application/json").addCategory(Intent.CATEGORY_OPENABLE);try{importPickerPending=true;importPickerAccount=account;importRequest=nextFileRequest++;startActivityForResult(intent,importRequest);}catch(android.content.ActivityNotFoundException missing){importPickerPending=false;importPickerAccount="";importRequest=0;status("没有可用的系统文件选择器，未读取文件。");}}
    private File exportDirectory(){return new File(getCacheDir(),"native-review-export");}
    private void chooseExport(){if(data==null||!resumed||preparingExport||exportingWrite||!exportToken.isEmpty())return;if(nextFileRequest>65534){status("本页文件选择次数已达安全上限，请重新打开复盘页面。");return;}final String selected=account;final JSONObject snapshot;try{snapshot=ContentReviewLocalStore.exportData(ModuleData.complete(data),account);}catch(Exception invalid){status("当前资料未完整核验，未导出。");return;}preparingExport=true;fileWork=files.submit(()->{try{String token=DraftExportFile.stage(exportDirectory(),"application/json","content-review.json",snapshot.toString());ui.post(()->{preparingExport=false;if(!alive||!resumed){DraftExportFile.discard(exportDirectory(),token);return;}exportToken=token;exportRequest=nextFileRequest++;try{startActivityForResult(new Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("application/json").putExtra(Intent.EXTRA_TITLE,"content-review-"+selected.replaceAll("[^a-zA-Z0-9\\p{L}]","_")+".json"),exportRequest);}catch(android.content.ActivityNotFoundException missing){DraftExportFile.discard(exportDirectory(),exportToken);exportToken="";exportRequest=0;status("没有系统文件保存器，未导出。");}});}catch(Exception failure){ui.post(()->{preparingExport=false;if(alive)status("本机导出准备未完成，原资料保留。");});}});}
    @Override protected void onActivityResult(int requestCode,int resultCode,Intent result){super.onActivityResult(requestCode,resultCode,result);if(requestCode==importRequest&&importRequest!=0){if(!importPickerPending||!account.equals(importPickerAccount)){status("文件选择结果已失效，没有读取。");return;}importPickerPending=false;importPickerAccount="";importRequest=0;if(resultCode!=RESULT_OK||result==null||result.getData()==null){status("已取消导入，原资料保持不变。");return;}if(!"content".equalsIgnoreCase(result.getData().getScheme())||result.getClipData()!=null&&result.getClipData().getItemCount()>1){status("请选择一个系统文件提供的复盘 JSON。");return;}deferredImport=result.getData();if(resumed)importSelected();}
        else if(requestCode==exportRequest&&exportRequest!=0){final String token=exportToken;exportToken="";exportRequest=0;if(token.isEmpty())return;if(resultCode!=RESULT_OK||result==null||result.getData()==null){DraftExportFile.discard(exportDirectory(),token);status("已取消导出，原资料保持不变。");return;}final Uri destination=result.getData();if(!"content".equalsIgnoreCase(destination.getScheme())){DraftExportFile.discard(exportDirectory(),token);status("保存位置无效，未写入。");return;}exportingWrite=true;fileWork=files.submit(()->{String message;try{JSONObject frozen=DraftExportFile.read(exportDirectory(),token);try(OutputStream output=getContentResolver().openOutputStream(destination,"wt")){if(output==null)throw new java.io.IOException("No destination stream");output.write(frozen.getString("content").getBytes(java.nio.charset.StandardCharsets.UTF_8));output.flush();}message="完整本机复盘 JSON 已保存，网站记录未改变。";}catch(Exception failure){message="导出结果未完成，请核对目标文件；未自动重试。";}finally{DraftExportFile.discard(exportDirectory(),token);exportingWrite=false;}final String outcome=message;ui.post(()->{if(alive)status(outcome);});});}else if(requestCode>=FIRST_FILE_REQUEST){status("文件选择结果已失效，没有读取或写入。");}}
    private void importSelected(){final Uri selected=deferredImport;deferredImport=null;if(selected==null)return;cancel();final long ticket=generation;final String target=account;status("正在核验所选本机复盘文件…");fileWork=files.submit(()->{try{ModuleData imported;try(InputStream input=getContentResolver().openInputStream(selected)){imported=ContentReviewLocalStore.importData(input,target);}if(Thread.currentThread().isInterrupted()||ticket!=generation)throw new InterruptedException();ContentReviewLocalStore.Entry saved=new ContentReviewLocalStore(this).save(target,imported,System.currentTimeMillis(),"user_import");ui.post(()->{if(!alive||!resumed||ticket!=generation||!target.equals(account))return;try{closeSheet();showData(saved.data);status("完整复盘文件已导入本机 · 未上传、未联网");}catch(Exception invalid){status("导入后显示核验未完成，文件仍保留。");}});}catch(Exception failure){ui.post(()->{if(alive&&resumed&&ticket==generation)status("导入未完成：文件格式、账号或完整性无法核对。已有本机资料保持不变。");});}});}

    private void createSheet(String title){closeSheet();overlay=new FrameLayout(this);overlay.setTag("review_sheet");overlay.setBackgroundColor(0x5524323f);overlay.setOnClickListener(v->closeSheet());LinearLayout panel=column();panel.setClickable(true);GradientDrawable background=WorkbenchTheme.surface(this,0xfff8f4f0,24,true);background.setCornerRadii(new float[]{dp(24),dp(24),dp(24),dp(24),0,0,0,0});panel.setBackground(background);FrameLayout.LayoutParams p=new FrameLayout.LayoutParams(-1,-1,Gravity.BOTTOM);p.topMargin=dp(12);overlay.addView(panel,p);LinearLayout header=new LinearLayout(this);header.setGravity(Gravity.CENTER_VERTICAL);header.setPadding(dp(16),dp(16),dp(16),dp(16));sheetTitle=heading(title,18);header.addView(sheetTitle,new LinearLayout.LayoutParams(0,-2,1));Button close=button("×",()->closeSheet());close.setTextSize(24);close.setContentDescription("关闭文章详情");header.addView(close,new LinearLayout.LayoutParams(dp(44),dp(44)));panel.addView(header);rule(panel);ScrollView scroll=new ScrollView(this);sheetBody=column();sheetBody.setPadding(dp(16),dp(16),dp(16),dp(24));scroll.addView(sheetBody,new ScrollView.LayoutParams(-1,-2));panel.addView(scroll,new LinearLayout.LayoutParams(-1,0,1));shell.host.addView(overlay,new FrameLayout.LayoutParams(-1,-1));shell.root.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);if(articlePanel!=null)articlePanel.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);}
    private void closeSheet(){if(overlay!=null){shell.host.removeView(overlay);overlay=null;sheetBody=null;articleId="";}if(shell!=null)shell.root.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_AUTO);if(articlePanel!=null)articlePanel.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_AUTO);}
    private void rememberReadingState(){if(shell!=null&&!shell.isFullscreen())scrollY=shell.scroll.getScrollY();if(articleList!=null){listPosition=articleList.getFirstVisiblePosition();View first=articleList.getChildAt(0);listOffset=first==null?0:first.getTop();}}
    private void restoreReadingState(){if(!fullscreen)shell.scroll.post(()->shell.scroll.scrollTo(0,scrollY));if(articleList!=null)articleList.setSelectionFromTop(listPosition,listOffset);if(!articleId.isEmpty()){String id=articleId;articleId="";openArticle(id);}}
    private void navigate(String tab){if("review".equals(tab))return;String normalized=NativeModuleCatalog.normalize(tab);if(normalized.isEmpty())return;NativeNavigation.open(this,normalized);}
    @Override public void onBackPressed(){if(overlay!=null){closeSheet();return;}if(fullscreen){rememberReadingState();fullscreen=false;render();restoreReadingState();return;}super.onBackPressed();}
    private void cancel(){generation++;if(request!=null)request.cancel(true);request=null;loading=false;}
    private void status(String value){state.setText(value);state.setVisibility(value.isEmpty()?View.GONE:View.VISIBLE);if(refresh!=null)refresh.setEnabled(!loading&&android.os.SystemClock.elapsedRealtime()>=retryAt);ui.removeCallbacks(cooldown);if(alive&&resumed&&retryAt>android.os.SystemClock.elapsedRealtime())ui.postDelayed(cooldown,retryAt-android.os.SystemClock.elapsedRealtime());}
    private int dp(int value){return WorkbenchTheme.dp(this,value);}
    private LinearLayout column(){LinearLayout view=new LinearLayout(this);view.setOrientation(LinearLayout.VERTICAL);return view;}
    private Button button(String value,Runnable action){Button view=shell.button(value);if(action!=null)view.setOnClickListener(v->action.run());return view;}
    private TextView text(String value,int size,int color){TextView view=new TextView(this);view.setText(value);view.setTextSize(size);view.setTextColor(xyz.haoduoyu.personal.WorkbenchTheme.color(view.getContext(),color));android.graphics.Paint.FontMetrics metrics=view.getPaint().getFontMetrics();view.setLineSpacing(Math.max(0,view.getTextSize()*1.6f-(metrics.descent-metrics.ascent)),1);return view;}
    private TextView prose(String value){TextView view=text(markdown(value),14,WorkbenchTheme.INK);android.graphics.Paint.FontMetrics metrics=view.getPaint().getFontMetrics();view.setLineSpacing(Math.max(0,view.getTextSize()*1.8f-(metrics.descent-metrics.ascent)),1);return view;}
    private TextView heading(String value,int size){TextView view=text(value,size,WorkbenchTheme.INK);view.setTypeface(null,Typeface.BOLD);android.graphics.Paint.FontMetrics metrics=view.getPaint().getFontMetrics();view.setLineSpacing(Math.max(0,view.getTextSize()*1.35f-(metrics.descent-metrics.ascent)),1);return view;}
    private LinearLayout card(int padding){LinearLayout view=column();view.setPadding(dp(padding),dp(padding),dp(padding),dp(padding));view.setBackground(WorkbenchTheme.surface(this,0x91ffffff,20,true));return view;}
    private void addCard(View card,int bottom){LinearLayout.LayoutParams p=new LinearLayout.LayoutParams(-1,-2);p.bottomMargin=dp(bottom);body.addView(card,p);}
    private void rule(LinearLayout parent){View line=new View(this);line.setBackgroundColor(0x1f514944);LinearLayout.LayoutParams p=new LinearLayout.LayoutParams(-1,dp(1));p.topMargin=dp(12);p.bottomMargin=dp(12);parent.addView(line,p);}
    private void section(LinearLayout parent,String title){TextView view=heading(title,16);view.setPadding(0,dp(20),0,dp(12));parent.addView(view);}
    private void feature(LinearLayout parent,String title,String value){if(value.trim().isEmpty())return;section(parent,title);parent.addView(prose(value));}
    private Button link(String label,String url){Button view=button(label,()->openUrl(url));view.setTextColor(xyz.haoduoyu.personal.WorkbenchTheme.color(view.getContext(),WorkbenchTheme.ACCENT));view.setGravity(Gravity.LEFT|Gravity.CENTER_VERTICAL);return view;}
    private boolean safe(String url){return ContentReviewPresentation.safeHttpURL(url);}
    private void openUrl(String url){if(!safe(url))return;try{startActivity(new Intent(Intent.ACTION_VIEW,Uri.parse(url)).addCategory(Intent.CATEGORY_BROWSABLE));}catch(android.content.ActivityNotFoundException missing){status("没有可打开此链接的浏览器。");}}
    private String format(Object value,String metric){Double n=ReviewMetrics.finiteNumber(value);if(n==null)return "—";if("ctr".equals(metric)||"completion_rate".equals(metric))return ContentReviewPresentation.fixed(n)+"%";if(Math.abs(n)>=10000)return ContentReviewPresentation.fixed(n/10000)+" 万";return ContentReviewPresentation.number(n);}
    private String evidence(Object value){if(value==null||value==JSONObject.NULL)return "";if(!(value instanceof JSONObject))return String.valueOf(value);JSONObject e=(JSONObject)value;if(e.optString("metric").isEmpty())return "";String metric=e.optString("metric");return "命中 "+format(e.opt("n_with"),"")+" 篇，"+metric+" "+format(e.opt("with_median"),metric)+"；未命中 "+format(e.opt("n_without"),"")+" 篇，"+metric+" "+format(e.opt("without_median"),metric);}
    private String firstSentence(String value){java.util.regex.Matcher match=java.util.regex.Pattern.compile("^[\\s\\S]*?[。！？!?](?:[”」』])?|^[^\\n]+").matcher(value.trim());return match.find()?match.group():value;}
    private String markdown(String value){return value.replaceAll("(?m)^#{1,6}\\s+","").replace("**","").replaceAll("\\[([^]\\n]+)]\\([^)\\n]+\\)","$1");}
    private String fallback(String value,String fallback){return value.isEmpty()?fallback:value;}
    private static List<JSONObject> objects(JSONArray values){List<JSONObject> rows=new ArrayList<>();if(values!=null)for(int i=0;i<values.length();i++)if(values.optJSONObject(i)!=null)rows.add(values.optJSONObject(i));return rows;}
    private JSONArray arrayValue(Object raw){if(raw instanceof JSONArray)return (JSONArray)raw;if(raw instanceof String)try{return new JSONArray((String)raw);}catch(Exception ignored){}return new JSONArray();}
    private Spinner select(List<String> items,int selected){Spinner view=new Spinner(this);ArrayAdapter<String> adapter=new ArrayAdapter<String>(this,android.R.layout.simple_spinner_item,items){@Override public View getView(int position,View recycled,ViewGroup parent){TextView item=(TextView)super.getView(position,recycled,parent);item.setTextSize(16);item.setTextColor(xyz.haoduoyu.personal.WorkbenchTheme.color(item.getContext(),WorkbenchTheme.INK));return item;}};adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);view.setAdapter(adapter);view.setSelection(Math.max(0,selected),false);view.setBackground(WorkbenchTheme.input(this,0xbdffffff));return view;}
    private static final class Selected implements android.widget.AdapterView.OnItemSelectedListener {interface Action{void run(int value);}final Action action;Selected(Action action){this.action=action;}public void onNothingSelected(android.widget.AdapterView<?> parent){}public void onItemSelected(android.widget.AdapterView<?> parent,View view,int position,long id){action.run(position);}}
    @Override protected void onResume(){super.onResume();resumed=true;if(deferredImport!=null)importSelected();else loadLocal();}
    @Override protected void onPause(){rememberReadingState();resumed=false;preparingExport=false;ui.removeCallbacks(cooldown);cancel();if(fileWork!=null&&!exportingWrite)fileWork.cancel(true);if(overlay!=null&&articleId.isEmpty())closeSheet();super.onPause();}
    @Override protected void onSaveInstanceState(Bundle out){rememberReadingState();out.putString("review.account",account);out.putString("review.range",range);out.putString("review.articleRange",articleRange);out.putString("review.verdict",verdict);out.putInt("review.benchmarkPage",benchmarkPage);out.putInt("review.patternKind",patternKind);out.putString("review.patternGroup",patternGroup);out.putString("review.secondary",secondary);out.putBoolean("review.currentSections",true);out.putBoolean("review.expanded",expanded);out.putBoolean("review.fullscreen",fullscreen);out.putString("review.article",articleId);out.putInt("review.scroll",scrollY);out.putInt("review.position",listPosition);out.putInt("review.offset",listOffset);out.putString("review.export",exportToken);out.putLong("review.retryAt",retryAt);out.putBoolean("review.importPickerPending",importPickerPending);out.putString("review.importPickerAccount",importPickerAccount);out.putInt("review.nextFileRequest",nextFileRequest);out.putInt("review.importRequest",importRequest);out.putInt("review.exportRequest",exportRequest);super.onSaveInstanceState(out);}
    @Override protected void onDestroy(){alive=false;cancel();ui.removeCallbacksAndMessages(null);files.shutdown();if(isFinishing()&&!exportToken.isEmpty())DraftExportFile.discard(exportDirectory(),exportToken);closeSheet();super.onDestroy();}
}
