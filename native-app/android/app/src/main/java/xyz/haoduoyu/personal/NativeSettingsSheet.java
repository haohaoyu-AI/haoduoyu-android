package xyz.haoduoyu.personal;

import android.app.Activity;
import android.app.Dialog;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.os.Build;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.view.Window;
import android.view.WindowInsets;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

/** Bounded native settings. Navigation never grants sync consent or reads the network. */
public final class NativeSettingsSheet {
    public static final int READ_WEBSITE = 100, EXPORT_MODULES = 101, EXPORT_SELECTED_MODULE = 102, WEBSITE_TODO_FEATURES = 103, COMPLETED_MODE = 104;
    public static final String ACTION_TAG = "native_settings_action_";
    public interface Callbacks { void onAction(int action); }
    private final Activity activity;
    private final Callbacks callbacks;
    private final boolean notes;
    private Dialog dialog;
    private LinearLayout panel, body;
    private ScrollView scroll;
    private TextView title;
    private Button back;
    private String page = "home";
    private String completedMode = "strike";
    private LinearLayout completedModeRow;
    private int insetLeft, insetTop, insetRight, insetBottom;

    public NativeSettingsSheet(Activity activity, boolean notes, Callbacks callbacks) {
        this.activity = activity; this.notes = notes; this.callbacks = callbacks;
    }
    public boolean isShowing() { return dialog != null && dialog.isShowing(); }
    public void setCompletedMode(String mode) {
        completedMode = "hide".equals(mode) ? "hide" : "strike";
        if (completedModeRow != null) {
            String label = "hide".equals(completedMode) ? "隐藏已完成" : "划线显示";
            ((TextView) completedModeRow.findViewWithTag("native_settings_detail")).setText(label);
            completedModeRow.setContentDescription("完成后显示方式，" + label);
        }
    }
    public void show() { show("home", 0); }
    public void restore(Bundle state) {
        if (state != null && state.getBoolean("settings.open", false))
            show(state.getString("settings.page", "home"), state.getInt("settings.scroll", 0));
    }
    public void saveState(Bundle out) {
        out.putBoolean("settings.open", isShowing());
        if (isShowing()) { out.putString("settings.page", page); out.putInt("settings.scroll", scroll.getScrollY()); }
    }
    public void dismiss() { if (dialog != null) dialog.dismiss(); }
    public boolean handleBack() {
        if (!isShowing()) return false;
        if (!"home".equals(page)) openPage("home"); else dismiss();
        return true;
    }
    private void show(String requestedPage, int savedScroll) {
        if (isShowing()) return;
        dialog = new Dialog(activity, android.R.style.Theme_Material_Light_NoActionBar) {
            @SuppressWarnings("deprecation") @Override public void onBackPressed() { handleBack(); }
        };
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
        FrameLayout host = new FrameLayout(activity); host.setBackground(WorkbenchTheme.backdrop(activity));
        host.setTag("native_settings_host");
        panel = new LinearLayout(activity); panel.setOrientation(LinearLayout.VERTICAL);
        host.addView(panel, new FrameLayout.LayoutParams(-1, -1));
        LinearLayout header = new LinearLayout(activity); header.setGravity(Gravity.CENTER_VERTICAL);
        header.setPadding(dp(12), dp(8), dp(12), dp(8)); header.setBackgroundColor(0x66ffffff);
        back = button("返回"); back.setTag("native_settings_back"); back.setTextSize(13); back.setPadding(dp(4), dp(6), dp(4), dp(6)); back.setMaxLines(1);
        back.setOnClickListener(v -> handleBack()); header.addView(back, new LinearLayout.LayoutParams(dp(52), -2));
        title = text("设置", 23, WorkbenchTheme.INK); title.setTypeface(null, Typeface.BOLD);
        if (Build.VERSION.SDK_INT >= 28) title.setAccessibilityHeading(true); title.setPadding(dp(4), 0, dp(4), 0);
        header.addView(title, new LinearLayout.LayoutParams(0, -2, 1));
        Button close = button("关闭"); close.setTag("native_settings_close"); close.setTextSize(13); close.setPadding(dp(4), dp(6), dp(4), dp(6)); close.setMaxLines(1);
        close.setOnClickListener(v -> dismiss()); header.addView(close, new LinearLayout.LayoutParams(dp(52), -2));
        panel.addView(header, new LinearLayout.LayoutParams(-1, -2));
        scroll = new ScrollView(activity); scroll.setTag("native_settings_scroll"); scroll.setFillViewport(false);
        scroll.setClipToPadding(false); scroll.setVerticalScrollBarEnabled(false);
        body = new LinearLayout(activity); body.setOrientation(LinearLayout.VERTICAL);
        body.setPadding(dp(16), dp(18), dp(16), dp(24)); scroll.addView(body, new ScrollView.LayoutParams(-1, -2));
        panel.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));
        dialog.setContentView(host); dialog.setCanceledOnTouchOutside(false);
        Window window = dialog.getWindow();
        if (window != null) {
            window.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            window.setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE | android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN);
            if (Build.VERSION.SDK_INT >= 30) {
                window.setDecorFitsSystemWindows(false);
                host.setOnApplyWindowInsetsListener((v, insets) -> {
                    android.graphics.Insets bars = insets.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
                    insetLeft = bars.left; insetTop = bars.top; insetRight = bars.right; insetBottom = bars.bottom;
                    panel.setPadding(insetLeft, insetTop, insetRight, insetBottom); return WindowInsets.CONSUMED;
                });
            } else host.setFitsSystemWindows(true);
        }
        dialog.show();
        if (window != null) window.setLayout(-1, -1);
        if (Build.VERSION.SDK_INT >= 33) dialog.getOnBackInvokedDispatcher().registerOnBackInvokedCallback(
                android.window.OnBackInvokedDispatcher.PRIORITY_DEFAULT, this::handleBack);
        openPage(requestedPage);
        if (savedScroll > 0) scroll.post(() -> scroll.scrollTo(0, savedScroll));
    }
    private void openPage(String next) {
        page = ("todo".equals(next) || "sync".equals(next) || "backup".equals(next)
                || "recovery".equals(next) || "tools".equals(next)) ? next : "home";
        body.removeAllViews(); completedModeRow = null; back.setVisibility("home".equals(page) ? View.GONE : View.VISIBLE);
        if ("home".equals(page)) {
            title.setText("设置");
            hint("本机记录与网页版数据，各自保留、按需连接。");
            action(READ_WEBSITE, "从网页版读取数据", "读取已有资料，保留本机输入；上传另行授权。", true);
            section("工作台设置");
            category("todo", "待办切换", "调整已完成待办的显示方式");
            category("sync", "数据与同步", "同步授权、本机状态、冲突副本");
            category("backup", "本机备份", "导出记录与备份只读检查");
            category("recovery", "找回与恢复", "草稿、回收站、已保留内容");
            category("tools", "工作台工具", "每日待办、未来待办与操作日志");
            action(8, "关于好多鱼", "版本、离线范围与数据保留说明", false);
        } else if ("todo".equals(page)) {
            title.setText("待办切换");
            section("今日待办设置");
            completedModeRow = row("完成后显示方式", "", false);
            completedModeRow.setTag(ACTION_TAG + COMPLETED_MODE);
            completedModeRow.setOnClickListener(v -> { if (isShowing()) callbacks.onAction(COMPLETED_MODE); });
            body.addView(completedModeRow, rowParams());
            setCompletedMode(completedMode);
        } else if ("sync".equals(page)) {
            title.setText("数据与同步");
            hint("读取网页资料与上传本机修改分别授权。进入设置不会联网，也不会开启上传。");
            action(READ_WEBSITE, "从网页版读取数据", "读取网页已有记录，保留当前输入。", true);
            action(16, "本机与同步状态", "查看账号范围、待处理操作及同步状态。", false);
            action(1, "工作台与同步授权", "核实目标；上传、暂停上传均需明确操作。", false);
            action(0, "立即同步", "按现有绑定与授权执行；未授权时不会上传。", false);
            action(2, "冲突与保留副本", "先核对版本，再决定如何处理。", false);
        } else if ("backup".equals(page)) {
            title.setText("本机备份");
            hint("合并备份包括核心记录与已存本机的复盘、AI 日报、提醒和诊断历史。各库依次冻结，合计上限 40 MiB；超限或损坏不导出部分资料。旧网页、通知设置与已保留的独立副本不在内。");
            action(EXPORT_MODULES, "导出记录与模块资料", "完整读取后保存；只归档，不覆盖恢复或开启同步。", true);
            action(EXPORT_SELECTED_MODULE, "按模块范围单独导出", "只冻结一个账号、日期、日报集合或诊断来源，其他范围未包含。", false);
            action(4, "单独导出核心记录", "保留旧版备份入口；独立模块异常时仍可导出。", false);
            action(10, "本机备份只读检查", "检查备份结构与记录，不覆盖当前资料。", false);
            action(12, "整份备份独立副本", "查看已导入的独立备份，与当前资料分开。", false);
            action(9, "导出已发布记录 CSV", "从已绑定工作台读取导出。", false);
        } else if ("recovery".equals(page)) {
            title.setText("找回与恢复");
            hint("先查看与保留内容；恢复、删除及旧资料处理继续使用原有确认步骤。");
            action(5, "本机草稿", "查看尚未完成的输入与恢复副本。", false);
            action(3, "回收站", "查看已删除的待办和碎碎念，按需恢复。", false);
            action(11, "已保留正文副本", "只读查看已保存的恢复正文。", false);
            action(7, "旧版资料", "旧网页与旧本机恢复，原资料保留。", false);
            action(2, "冲突与保留副本", "核对不同版本，不自动覆盖正文。", false);
        } else {
            title.setText("工作台工具");
            hint("常用页面仍可从底栏打开。这里保留待办切换与本机管理工具。");
            action(15, "返回每日待办", "查看每天的待办与常用事项。", false);
            action(14, "未来待办", "查看尚未安排日期的待办。", false);
            action(WEBSITE_TODO_FEATURES, "网站常用与显示", "联网管理网站常用及归档，与本机目录分开保留。", false);
            action(6, "工作台原生页面", "复盘、AI 日报、AI诊断与操作日志。", false);
            if (notes) {
                section("碎碎念");
                action(17, "碎碎念历史", "按月查看已保存在本机的记录。", false);
                action(18, "本机碎碎念标签", "管理本机标签目录。", false);
                action(19, "当前碎碎念标签", "选择当前记录使用的标签。", false);
            }
        }
        scroll.scrollTo(0, 0); title.announceForAccessibility(title.getText());
    }
    private void hint(String value) {
        TextView hint = text(value, 13, WorkbenchTheme.MUTED); hint.setLineSpacing(dp(3), 1);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2); lp.bottomMargin = dp(14); body.addView(hint, lp);
    }
    private void section(String value) {
        TextView heading = text(value, 13, WorkbenchTheme.MUTED); heading.setTypeface(null, Typeface.BOLD);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2); lp.topMargin = dp(12); lp.bottomMargin = dp(10); body.addView(heading, lp);
    }
    private void category(String target, String name, String description) {
        LinearLayout row = row(name, description, false);
        row.setTag("native_settings_page_" + target);
        row.setOnClickListener(v -> openPage(target));
        body.addView(row, rowParams());
    }
    private void action(int id, String name, String description, boolean prominent) {
        LinearLayout row = row(name, description, prominent); row.setTag(ACTION_TAG + id);
        row.setOnClickListener(v -> { if (!isShowing()) return; dismiss(); callbacks.onAction(id); });
        body.addView(row, rowParams());
    }
    private LinearLayout row(String name, String description, boolean prominent) {
        LinearLayout row = new LinearLayout(activity); row.setOrientation(LinearLayout.HORIZONTAL); row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(16), dp(14), dp(12), dp(14)); row.setMinimumHeight(dp(74));
        row.setBackground(new android.graphics.drawable.RippleDrawable(android.content.res.ColorStateList.valueOf(0x25a44e38),
                WorkbenchTheme.surface(activity, prominent ? 0xfff7e2d7 : WorkbenchTheme.SURFACE, 18, true), null));
        row.setFocusable(true); row.setClickable(true); row.setContentDescription(name + "，" + description);
        row.setAccessibilityDelegate(new View.AccessibilityDelegate() {
            @Override public void onInitializeAccessibilityNodeInfo(View host, android.view.accessibility.AccessibilityNodeInfo info) {
                super.onInitializeAccessibilityNodeInfo(host, info); info.setClassName(Button.class.getName());
            }
        });
        LinearLayout words = new LinearLayout(activity); words.setOrientation(LinearLayout.VERTICAL);
        TextView label = text(name, 16, prominent ? WorkbenchTheme.ACCENT : WorkbenchTheme.INK); label.setTypeface(null, Typeface.BOLD); label.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        TextView detail = text(description, 12, WorkbenchTheme.MUTED); detail.setTag("native_settings_detail"); detail.setLineSpacing(dp(2), 1); detail.setPadding(0, dp(5), 0, 0); detail.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        words.addView(label, new LinearLayout.LayoutParams(-1, -2)); words.addView(detail, new LinearLayout.LayoutParams(-1, -2));
        row.addView(words, new LinearLayout.LayoutParams(0, -2, 1));
        TextView arrow = text("›", 25, WorkbenchTheme.MUTED); arrow.setGravity(Gravity.CENTER); arrow.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        row.addView(arrow, new LinearLayout.LayoutParams(dp(24), -2)); return row;
    }
    private LinearLayout.LayoutParams rowParams() { LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2); lp.bottomMargin = dp(10); return lp; }
    private int dp(int value) { return WorkbenchTheme.dp(activity, value); }
    private TextView text(String value, int size, int color) { TextView v = new TextView(activity); v.setText(value); v.setTextSize(size); v.setTextColor(xyz.haoduoyu.personal.WorkbenchTheme.color(v.getContext(),color)); return v; }
    private Button button(String value) { Button v = new Button(activity); v.setText(value); WorkbenchTheme.button(v); return v; }
}
