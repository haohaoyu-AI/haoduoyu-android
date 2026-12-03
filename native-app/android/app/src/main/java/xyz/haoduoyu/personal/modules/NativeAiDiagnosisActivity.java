package xyz.haoduoyu.personal.modules;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Intent;
import android.graphics.Typeface;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;
import org.json.JSONArray;
import org.json.JSONObject;
import xyz.haoduoyu.personal.NativePageShell;
import xyz.haoduoyu.personal.NativeNavigation;
import xyz.haoduoyu.personal.WorkbenchTheme;
import xyz.haoduoyu.personal.offline.ApiClient;
import java.io.IOException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.format.DateTimeFormatter;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.Future;

/** Native, local-first AI诊断. Merely entering, returning or selecting a date does no HTTP.
 * The only online action is an explicitly tapped GET-only import of existing records. */
public final class NativeAiDiagnosisActivity extends Activity {
    private NativePageShell shell;
    private LocalDiagnosisStore store;
    private NativeReportCalendar calendar;
    private LinearLayout helpPanel, reportsPanel, reportList;
    private TextView localState, operationState, selectedDay, helpLatest;
    private Button helpTab, reportsTab, importButton, sourceButton, localButton;
    private JSONObject local;
    private JSONArray rows = new JSONArray();
    private String tab = "help", date = DiagnosisReader.today(), month = date.substring(0, 7), detailId = "";
    private String latestReportDay = "";
    private AlertDialog dialog;
    private Future<?> current;
    private boolean alive, resumed, busy;
    private long generation, retryAt;
    private int pendingScroll;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Runnable unlock = this::updateActions;
    private android.window.OnBackInvokedCallback backCallback;

    @Override public void onCreate(Bundle saved) {
        int theme = getResources().getIdentifier("AppTheme", "style", getPackageName());
        setTheme(theme == 0 ? android.R.style.Theme_Material_Light_NoActionBar : theme);
        super.onCreate(saved); alive = true;
        if (saved != null) {
            tab = saved.getString("diagnosis_tab", "help"); date = saved.getString("diagnosis_date", date);
            month = saved.getString("diagnosis_month", date.substring(0, 7)); detailId = saved.getString("diagnosis_detail", "");
            pendingScroll = saved.getInt("diagnosis_scroll", 0); retryAt = saved.getLong("diagnosis_retry", 0);
        } else if (getIntent() != null) {
            tab = getIntent().getStringExtra("diagnosis_tab"); if (tab == null) tab = "help";
            String chosen = getIntent().getStringExtra("date"); if (DiagnosisReader.validDay(chosen)) date = chosen;
            month = date.substring(0, 7);
        }
        if (!"reports".equals(tab)) tab = "help";
        if (!DiagnosisReader.validDay(date)) date = DiagnosisReader.today();
        if (!DiagnosisReader.validDay(month + "-01")) month = date.substring(0, 7);
        shell = new NativePageShell(this, "ai-diagnosis", new NativePageShell.Callbacks() {
            @Override public void onSettings(View anchor) { NativeNavigation.openSettings(NativeAiDiagnosisActivity.this); }
            @Override public void onNavigate(String selected) { if (!"ai-diagnosis".equals(selected)) navigate(selected); }
        });
        shell.setHeading("AI诊断"); setContentView(shell.host);
        store = new LocalDiagnosisStore(this);
        buildPage(); selectTab(); readLocal(null);
        if (Build.VERSION.SDK_INT >= 33) {
            backCallback = this::handleBack;
            getOnBackInvokedDispatcher().registerOnBackInvokedCallback(android.window.OnBackInvokedDispatcher.PRIORITY_DEFAULT, backCallback);
        }
    }
    private int dp(int value) { return shell.dp(value); }
    private LinearLayout vertical() { LinearLayout view = new LinearLayout(this); view.setOrientation(LinearLayout.VERTICAL); return view; }
    private LinearLayout row() { LinearLayout view = new LinearLayout(this); view.setGravity(Gravity.CENTER_VERTICAL); return view; }
    private TextView text(String value, int size, int color) { return shell.text(value, size, color); }
    private Button button(String value, String tag) { Button view = shell.button(value); view.setTag(tag); return view; }
    private LinearLayout card() {
        LinearLayout view = vertical(); view.setPadding(dp(16), dp(18), dp(16), dp(18));
        view.setBackground(WorkbenchTheme.surface(this, 0x8affffff, 22, true)); return view;
    }
    private void spaced(LinearLayout parent, View child, int margin) {
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-1, -2); params.topMargin = dp(margin); parent.addView(child, params);
    }
    private void buildPage() {
        LinearLayout tabs = row(); tabs.setPadding(dp(4), dp(4), dp(4), dp(4));
        tabs.setBackground(WorkbenchTheme.surface(this, 0x80ffffff, 18, true));
        helpTab = button("求助API", "diagnosis_tab_help"); reportsTab = button("诊断报告", "diagnosis_tab_reports");
        tabs.addView(helpTab, new LinearLayout.LayoutParams(0, dp(48), 1)); tabs.addView(reportsTab, new LinearLayout.LayoutParams(0, dp(48), 1));
        helpTab.setOnClickListener(v -> { tab = "help"; selectTab(); }); reportsTab.setOnClickListener(v -> { tab = "reports"; selectTab(); });
        shell.content.addView(tabs, new LinearLayout.LayoutParams(-1, -2));
        localState = text("正在读取本机诊断资料…", 12, WorkbenchTheme.MUTED); localState.setTag("diagnosis_local_state");
        spaced(shell.content, localState, 14);
        operationState = text("", 13, WorkbenchTheme.ACCENT); operationState.setTag("diagnosis_operation_state");
        operationState.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE); operationState.setVisibility(View.GONE);
        spaced(shell.content, operationState, 8);
        helpPanel = card(); helpPanel.setTag("diagnosis_help_panel"); spaced(shell.content, helpPanel, 16);
        TextView heading = text("求助API", 20, WorkbenchTheme.INK); heading.setTypeface(null, Typeface.BOLD); helpPanel.addView(heading);
        spaced(helpPanel, text("原生版暂未接入发起诊断。已有诊断报告可以保存在本机，离线阅读。", 15, WorkbenchTheme.INK), 12);
        TextView modelLabel = text("模型", 14, WorkbenchTheme.INK);
        spaced(helpPanel, modelLabel, 16);
        Button model = button("由网页版管理", "diagnosis_model");
        model.setEnabled(false);
        model.setContentDescription("模型由网页版管理");
        spaced(helpPanel, model, 4);
        Button run = button("求助API", "diagnosis_run_unavailable"); run.setEnabled(false); run.setAlpha(.5f);
        run.setContentDescription("求助API，原生发起诊断尚未接入，不会调用模型"); spaced(helpPanel, run, 16);
        Button reports = button("查看诊断报告", "diagnosis_open_reports");
        reports.setOnClickListener(v -> {
            if (DiagnosisReader.validDay(latestReportDay)) {
                date = latestReportDay;
                month = date.substring(0, 7);
            }
            tab = "reports";
            selectTab();
        });
        spaced(helpPanel, reports, 8);
        helpLatest = text("", 13, WorkbenchTheme.MUTED); helpLatest.setTag("diagnosis_latest"); spaced(helpPanel, helpLatest, 12);
        reportsPanel = vertical(); reportsPanel.setTag("diagnosis_reports_panel"); spaced(shell.content, reportsPanel, 16);
        calendar = new NativeReportCalendar(this, "diagnosis_day:", this::moveMonth, day -> {
            date = day;
            renderCalendar();
            renderReports();
        });
        calendar.setTag("diagnosis_calendar");
        calendar.setControlTags("diagnosis_previous_month", "diagnosis_month", "diagnosis_next_month");
        spaced(reportsPanel, calendar, 4);
        spaced(reportsPanel, text("按北京时间归档，同一天每次诊断分别保留。", 12, WorkbenchTheme.MUTED), 12);
        localButton = button("刷新诊断报告", "diagnosis_reload_local");
        localButton.setContentDescription("刷新本机诊断报告");
        localButton.setOnClickListener(v -> readLocal(null));
        spaced(reportsPanel, localButton, 8);
        selectedDay = text("", 15, WorkbenchTheme.INK); selectedDay.setTag("diagnosis_selected_date"); selectedDay.setTypeface(null, Typeface.BOLD); spaced(reportsPanel, selectedDay, 16);
        reportList = vertical(); reportList.setTag("diagnosis_report_list"); spaced(reportsPanel, reportList, 10);
        sourceButton = button("本机资料来源", "diagnosis_sources"); sourceButton.setOnClickListener(v -> chooseSource());
        spaced(reportsPanel, sourceButton, 18);
        importButton = button("从网站只读导入诊断记录", "diagnosis_import_online");
        importButton.setBackground(WorkbenchTheme.surface(this, WorkbenchTheme.ACCENT, 14, false)); importButton.setTextColor(getColor(xyz.haoduoyu.personal.R.color.color_on_primary));
        importButton.setOnClickListener(v -> importOnline()); spaced(reportsPanel, importButton, 8);
        spaced(reportsPanel, text("只在点击时联网读取已有记录。不会调用模型、生成新报告或修改网站配置；旧来源资料独立保留。", 12, WorkbenchTheme.MUTED), 10);
        spaced(reportsPanel, text("诊断资料单独保存在本机，可在设置中选择“导出记录与模块资料”合并备份。单份报告及记录原文可复制。", 12, WorkbenchTheme.MUTED), 8);
    }
    private void selectTab() {
        boolean reports = "reports".equals(tab);
        helpTab.setSelected(!reports); reportsTab.setSelected(reports); helpTab.setTextColor(!reports ? WorkbenchTheme.ACCENT : WorkbenchTheme.INK); reportsTab.setTextColor(reports ? WorkbenchTheme.ACCENT : WorkbenchTheme.INK);
        helpPanel.setVisibility(reports ? View.GONE : View.VISIBLE); reportsPanel.setVisibility(reports ? View.VISIBLE : View.GONE);
        if (reports) { renderCalendar(); renderReports(); }
    }
    private void moveMonth(int amount) {
        try { String moved = YearMonth.parse(month).plusMonths(amount).toString(); if (DiagnosisReader.validDay(moved + "-01")) { month = moved; renderCalendar(); } }
        catch (RuntimeException invalid) { /* Keep the last valid native calendar. */ }
    }
    private void renderCalendar() {
        Set<String> saved = new HashSet<>();
        for (int i = 0; i < rows.length(); i++) saved.add(DiagnosisReader.day(rows.optJSONObject(i)));
        calendar.display(YearMonth.parse(month), date, saved);
    }
    private void renderReports() {
        selectedDay.setText(date + " · 本机已保存诊断"); reportList.removeAllViews();
        List<JSONObject> selected = DiagnosisReader.forDay(rows, date);
        if (selected.isEmpty()) {
            LinearLayout empty = card();
            empty.addView(text(local == null ? "正在读取本机资料…" : !local.optBoolean("has_source") ? "尚未保存本机诊断资料。可从网站只读导入已有记录。" : "这一天没有本机已保存诊断记录。", 14, WorkbenchTheme.MUTED));
            reportList.addView(empty); return;
        }
        int remainingInline = 65_536;
        for (JSONObject report : selected) {
            LinearLayout run = card(); run.setTag("diagnosis_run:" + report.optString("id"));
            LinearLayout heading = row();
            heading.setGravity(Gravity.TOP);
            TextView title = text(DiagnosisReader.status(report), 18, WorkbenchTheme.INK);
            title.setTypeface(null, Typeface.BOLD);
            heading.addView(title, new LinearLayout.LayoutParams(-2, -2));
            TextView timestamp = text(DiagnosisReader.stamp(report.optString("created_at")), 12, WorkbenchTheme.MUTED);
            timestamp.setGravity(Gravity.END);
            LinearLayout.LayoutParams timeSpace = new LinearLayout.LayoutParams(0, -2, 1);
            timeSpace.setMarginStart(dp(8));
            heading.addView(timestamp, timeSpace);
            run.addView(heading);
            String elapsed = DiagnosisReader.elapsed(report);
            spaced(run, text(DiagnosisReader.mode(report) + " · " + report.optString("model") + " · 指令版本 " + report.optLong("instruction_version") + (elapsed.isEmpty() ? "" : " · 用时 " + elapsed), 12, WorkbenchTheme.MUTED), 8);
            String body = report.optString("report_markdown");
            if (!body.isEmpty()) {
                String inline = body.length() <= remainingInline ? body : preview(body);
                remainingInline = Math.max(0, remainingInline - inline.length());
                TextView content = text("", 15, WorkbenchTheme.INK);
                content.setText(ReportsActivity.markdown(inline));
                content.setLineSpacing(dp(3), 1);
                content.setTextIsSelectable(true);
                content.setTag("diagnosis_inline_text");
                spaced(run, content, 12);
                Button full = button("阅读完整报告", "diagnosis_read:" + report.optString("id")); full.setOnClickListener(v -> showReport(report)); spaced(run, full, 8);
            }
            String status = report.optString("status");
            if (!"succeeded".equals(status)) {
                String explanation = report.isNull("error_message") ? "" : report.optString("error_message");
                if ("uncertain".equals(status)) explanation += (explanation.isEmpty() ? "" : "\n") + "这是导入时的待确认状态，可能已经计费。本页不会自动重试或发起分析。";
                else if ("running".equals(status)) explanation = "这是导入时的运行状态，不代表当前仍在分析。请手动只读导入核对最新记录；不会重复发起。";
                else if (explanation.isEmpty()) explanation = "未生成完整报告，已有历史记录仍保留。";
                spaced(run, text(explanation, 13, WorkbenchTheme.ACCENT), 10);
                if (body.isEmpty()) { Button detail = button("查看记录原文", "diagnosis_read:" + report.optString("id")); detail.setOnClickListener(v -> showReport(report)); spaced(run, detail, 8); }
            }
            spaced(reportList, run, reportList.getChildCount() == 0 ? 0 : 14);
        }
    }
    private static String preview(String body) { return body.codePointCount(0, body.length()) > 600 ? body.substring(0, body.offsetByCodePoints(0, 600)) + "…" : body; }
    private void showReport(JSONObject report) {
        if (dialog != null) dialog.dismiss(); detailId = report.optString("id");
        LinearLayout body = vertical(); body.setPadding(dp(20), dp(8), dp(20), dp(16));
        body.addView(text(DiagnosisReader.stamp(report.optString("created_at")), 12, WorkbenchTheme.MUTED));
        TextView provenance = text("本机独立保存的原文。在线身份与当前状态未重新核验。", 12, WorkbenchTheme.MUTED); spaced(body, provenance, 8);
        String original = report.optString("report_markdown");
        CheckBox raw = new CheckBox(this); raw.setText("显示原始 Markdown"); raw.setMinHeight(dp(48)); spaced(body, raw, 8);
        TextView content = text("", 16, WorkbenchTheme.INK); content.setTextIsSelectable(true); content.setLineSpacing(dp(4), 1); content.setTag("diagnosis_full_text");
        content.setText(original.isEmpty() ? "此记录未包含报告正文。\n" + (report.isNull("error_message") ? "" : report.optString("error_message")) : ReportsActivity.markdown(original)); spaced(body, content, 8);
        raw.setOnCheckedChangeListener((v, checked) -> content.setText(checked ? original : original.isEmpty() ? "此记录未包含报告正文。" : ReportsActivity.markdown(original)));
        ScrollView scroll = new ScrollView(this); scroll.addView(body);
        AlertDialog shown = new AlertDialog.Builder(this).setTitle(DiagnosisReader.status(report)).setView(scroll)
                .setPositiveButton("关闭", null).setNeutralButton("复制报告原文", (d, which) -> copy(original))
                .setNegativeButton("记录详情", (d, which) -> showRawRecord(report)).create();
        dialog = shown; shown.setOnDismissListener(d -> { if (dialog == shown) { dialog = null; detailId = ""; } }); shown.show();
    }
    private void showRawRecord(JSONObject report) {
        TextView text = text(report.toString(), 13, WorkbenchTheme.INK); text.setTextIsSelectable(true); text.setPadding(dp(18), dp(12), dp(18), dp(12));
        ScrollView scroll = new ScrollView(this); scroll.addView(text);
        AlertDialog shown = new AlertDialog.Builder(this).setTitle("诊断记录原文").setView(scroll).setPositiveButton("关闭", null)
                .setNeutralButton("复制完整记录", (d, which) -> copy(report.toString())).create();
        dialog = shown; detailId = report.optString("id");
        shown.setOnDismissListener(d -> { if (dialog == shown) { dialog = null; detailId = ""; } }); shown.show();
    }
    private void copy(String value) {
        ClipboardManager clipboard = (ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
        if (clipboard != null) { clipboard.setPrimaryClip(ClipData.newPlainText("诊断报告原文", value)); Toast.makeText(this, "已复制原文", Toast.LENGTH_SHORT).show(); }
    }
    private void readLocal(String scope) {
        if (busy) return;
        cancelCurrent(); final long ticket = ++generation;
        current = ModuleRuntime.get(this).loadLocal(() -> scope == null ? store.readSelected() : store.selectSource(scope), localCallback(ticket));
    }
    private ModuleRuntime.Callback localCallback(long ticket) {
        return new ModuleRuntime.Callback() {
            private boolean valid() { return alive && generation == ticket; }
            @Override public void cached(ModuleCache.Entry entry) { }
            @Override public void scopeChanged() { }
            @Override public void loaded(ModuleData data, long at, boolean saved) {
                if (!valid()) return; busy = false; displayLocal(data); updateActions();
            }
            @Override public void failed(Exception error, boolean old) {
                if (!valid()) return; busy = false;
                if (local == null) {
                    localState.setText("本机资料未完整读取，原数据保留");
                    helpLatest.setText("尚未完整读取本机记录，不能判断是否有报告。");
                    reportList.removeAllViews(); LinearLayout unavailable = card();
                    unavailable.addView(text("本机诊断资料暂时无法完整读取，可重读本机。未把读取失败当作没有报告。", 14, WorkbenchTheme.MUTED)); reportList.addView(unavailable);
                }
                message("本机资料未完整读取，原数据保留。" + safe(error)); updateActions();
            }
        };
    }
    private void displayLocal(ModuleData data) {
        if (!data.complete || !Boolean.TRUE.equals(data.payload.opt("local_only"))) { message("未取得本机独立资料，未显示其他来源缓存。"); return; }
        local = data.payload; rows = local.optJSONArray("items"); if (rows == null) rows = new JSONArray();
        localState.setText(!local.optBoolean("has_source") ? "本机阅读 · 无需联网 · 尚无已保存资料" : "本机来源 " + local.optLong("source_no") + " · 保存于 " + shortStamp(local.optLong("imported_at")) + "\n独立保存在本机，未核验当前网站身份；仅显示此来源。");
        List<JSONObject> all = new java.util.ArrayList<>(); for (int i = 0; i < rows.length(); i++) all.add(rows.optJSONObject(i));
        all.sort((a, b) -> b.optString("created_at").compareTo(a.optString("created_at")));
        latestReportDay = all.isEmpty() ? "" : DiagnosisReader.day(all.get(0));
        helpLatest.setText(all.isEmpty() ? "尚无本机已保存诊断记录。" : "最近保存：" + DiagnosisReader.status(all.get(0)) + "\n" + DiagnosisReader.stamp(all.get(0).optString("created_at")));
        renderCalendar(); renderReports();
        if (!detailId.isEmpty()) { String restore = detailId; detailId = ""; for (int i = 0; i < rows.length(); i++) if (restore.equals(rows.optJSONObject(i).optString("id"))) { showReport(rows.optJSONObject(i)); break; } }
        if (pendingScroll > 0) { int scroll = pendingScroll; pendingScroll = 0; shell.scroll.post(() -> { if (alive) shell.scroll.scrollTo(0, scroll); }); }
    }
    private void importOnline() {
        if (busy || android.os.SystemClock.elapsedRealtime() < retryAt) return;
        cancelCurrent(); busy = true; final long ticket = ++generation;
        updateActions(); message("正在核对网站访问范围并只读读取已有诊断；本机资料保留。");
        current = ModuleRuntime.get(this).load(DiagnosisReader.CACHE_KEY, true, new DiagnosisReader()::fetch, new ModuleRuntime.Callback() {
            private boolean valid() { return alive && generation == ticket; }
            @Override public void cached(ModuleCache.Entry entry) { /* Not a fresh response and never imported. */ }
            @Override public void offlineAvailable(ModuleCache.Entry entry, Exception error) { /* Never adopt an unverified cached identity. */ }
            @Override public void scopeChanged() { if (valid()) message("正在读取当前网站范围；已有本机来源独立保留。"); }
            @Override public void loaded(ModuleData data, long at, boolean saved) {
                if (!valid()) return; busy = false; message("未取得完整且身份已验证的在线结果，本机资料未替换。"); updateActions();
            }
            @Override public void scopedLoaded(ModuleData data, String verifiedScope, long at, boolean saved) {
                if (!valid()) return;
                message("完整在线记录已读取，正在原子保存本机独立副本。");
                current = ModuleRuntime.get(NativeAiDiagnosisActivity.this).loadLocal(() -> store.importVerified(verifiedScope, data, at), new ModuleRuntime.Callback() {
                    @Override public void cached(ModuleCache.Entry entry) { }
                    @Override public void scopeChanged() { }
                    @Override public void loaded(ModuleData localData, long loadedAt, boolean ignored) {
                        if (!valid()) return; busy = false; displayLocal(localData); message("已只读导入并保存本机。未调用模型或生成新诊断。"); updateActions();
                    }
                    @Override public void failed(Exception failure, boolean old) {
                        if (!valid()) return; busy = false; message("本次未完成本机导入，原资料保留。" + safe(failure)); updateActions();
                    }
                });
            }
            @Override public void failed(Exception error, boolean cached) {
                if (!valid()) return; busy = false;
                long delay = error instanceof ApiClient.ApiException ? ((ApiClient.ApiException) error).retryAfterMillis : 0;
                if (delay > 0) retryAt = android.os.SystemClock.elapsedRealtime() + Math.min(delay, 86400000L);
                message("只读导入未完成，本机资料保留。" + safe(error)); updateActions();
            }
        });
    }
    private void chooseSource() {
        if (busy || local == null) return;
        JSONArray sources = local.optJSONArray("sources"); if (sources == null || sources.length() == 0) { message("尚无本机已保存资料来源。"); return; }
        String[] labels = new String[sources.length()]; int selected = -1;
        for (int i = 0; i < labels.length; i++) {
            JSONObject source = sources.optJSONObject(i);
            labels[i] = "本机来源 " + source.optLong("source_no") + " · " + source.optInt("saved_count") + " 条\n" + shortStamp(source.optLong("imported_at"));
            if (source.optString("scope").equals(local.optString("scope"))) selected = i;
        }
        dialog = new AlertDialog.Builder(this).setTitle("选择本机独立来源").setSingleChoiceItems(labels, selected, (d, which) -> {
            d.dismiss(); if (dialog == d) dialog = null; readLocal(sources.optJSONObject(which).optString("scope"));
        }).setNegativeButton("关闭", null).show();
    }
    private void updateActions() {
        main.removeCallbacks(unlock);
        long remaining = retryAt - android.os.SystemClock.elapsedRealtime();
        importButton.setEnabled(!busy && remaining <= 0); localButton.setEnabled(!busy); sourceButton.setEnabled(!busy && local != null && local.optBoolean("has_source"));
        importButton.setText(busy ? "正在只读导入…" : remaining > 0 ? "网站暂时限流，请稍后只读导入" : "从网站只读导入诊断记录");
        if (alive && remaining > 0) main.postDelayed(unlock, remaining);
    }
    private void message(String value) { operationState.setText(value); operationState.setVisibility(value.isEmpty() ? View.GONE : View.VISIBLE); }
    private static String safe(Exception error) {
        if (error instanceof ApiClient.ApiException) {
            int status = ((ApiClient.ApiException) error).status;
            if (status == 401 || status == 403) return "当前网站身份或权限需要核对；没有采用旧身份缓存。";
            if (status == 429) return "网站暂时限制读取，请稍后再试。";
        }
        if (error instanceof IOException || error instanceof ApiClient.TransportException) return "网络或资料校验未完成，可稍后重试。";
        return "资料暂时不可读取，可稍后重试。";
    }
    private static String shortStamp(long value) { return DateTimeFormatter.ofPattern("MM-dd HH:mm").withZone(DiagnosisReader.BEIJING).format(Instant.ofEpochMilli(value)) + "（北京时间）"; }
    private void navigate(String target) {
        cancelCurrent();
        NativeNavigation.open(this, target);
    }
    private void cancelCurrent() { if (current != null) current.cancel(true); current = null; }
    private void handleBack() { if (dialog != null && dialog.isShowing()) { dialog.dismiss(); dialog = null; detailId = ""; } else navigate("todo"); }
    @Override public void onBackPressed() { handleBack(); }
    @Override protected void onSaveInstanceState(Bundle out) {
        out.putString("diagnosis_tab", tab); out.putString("diagnosis_date", date); out.putString("diagnosis_month", month); out.putString("diagnosis_detail", detailId);
        out.putInt("diagnosis_scroll", shell.scroll.getScrollY()); out.putLong("diagnosis_retry", retryAt); super.onSaveInstanceState(out);
    }
    @Override protected void onResume() {
        super.onResume(); alive = true;
        if (resumed) { busy = false; readLocal(null); } resumed = true; updateActions();
    }
    @Override protected void onPause() { alive = false; generation++; cancelCurrent(); main.removeCallbacks(unlock); super.onPause(); }
    @Override protected void onDestroy() {
        alive = false; generation++; cancelCurrent(); main.removeCallbacksAndMessages(null); if (dialog != null) dialog.dismiss();
        if (Build.VERSION.SDK_INT >= 33 && backCallback != null) getOnBackInvokedDispatcher().unregisterOnBackInvokedCallback(backCallback);
        if (store != null) store.close(); super.onDestroy();
    }
}
