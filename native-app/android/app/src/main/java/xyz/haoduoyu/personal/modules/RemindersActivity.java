package xyz.haoduoyu.personal.modules;

import android.app.AlertDialog;
import android.app.DatePickerDialog;
import android.app.TimePickerDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Bundle;
import android.text.Editable;
import android.text.TextWatcher;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import java.time.LocalDate;

/** Native text reminders and an explicitly separate, opt-in local daily notification. */
public final class RemindersActivity extends NativeReadActivity {
    private static final int REQUEST_NOTIFICATIONS = 5351;
    private static final String POST_NOTIFICATIONS = "android.permission.POST_NOTIFICATIONS";
    private String selectedDate, renderedDate;
    private JSONObject currentDay;
    private Button dateButton, timeButton, enableButton, disableButton;
    private TextView count, localStatus, permissionStatus;
    private LinearLayout cards;
    private LinearLayout page;
    private AlertDialog detailDialog;
    private AlertDialog settingsDialog;
    private LinearLayout settingsPanel;
    private Button notificationSummary;
    private EditText search;
    private ReminderNotifications localNotifications;
    private int chosenHour, chosenMinute;
    private boolean pendingEnable;

    @Override public void onCreate(Bundle saved) {
        super.onCreate(saved);
        selectedDate = RemindersReader.today(System.currentTimeMillis());
        if (saved != null && !opensToday(getIntent())) {
            String restored = saved.getString("reminders.date", selectedDate);
            try { RemindersReader.requireDay(restored); selectedDate = restored; } catch (IllegalArgumentException ignored) { }
        }
        if (getIntent() != null) getIntent().removeExtra(ReminderNotifications.EXTRA_OPEN_TODAY);
        localNotifications = new ReminderNotifications(this);
        ReminderNotifications.State local = localNotifications.state();
        chosenHour = saved == null ? local.hour : saved.getInt("reminders.hour", local.hour);
        chosenMinute = saved == null ? local.minute : saved.getInt("reminders.minute", local.minute);
        pendingEnable = saved != null && saved.getBoolean("reminders.pendingEnable", false);
        createPage("每日工作提醒");
        buildPage(saved == null ? "" : saved.getString("reminders.query", ""));
        renderNotificationState();
        reload();
    }

    private void buildPage(String query) {
        ScrollView scroll = new ScrollView(this);
        page = new LinearLayout(this); page.setOrientation(LinearLayout.VERTICAL);
        scroll.addView(page); content.addView(scroll, new LinearLayout.LayoutParams(-1, -1));
        page.addView(label("按北京时间浏览每日摘要。日期切换后可阅读历史副本；页面内容不会自动变成定时通知。", 14));
        LinearLayout dates = row();
        dates.addView(action("前一天", () -> moveDate(-1)));
        dateButton = action(selectedDate + " · 北京", this::pickDate);
        dates.addView(dateButton, new LinearLayout.LayoutParams(0, -2, 1));
        dates.addView(action("后一天", () -> moveDate(1)));
        page.addView(dates);
        page.addView(action("今天", () -> selectDate(RemindersReader.today(System.currentTimeMillis()))));
        search = new EditText(this);
        search.setSingleLine(true);
        search.setHint("搜索本日摘要、来源");
        search.setContentDescription("搜索本日工作提醒");
        search.setText(query);
        page.addView(search);
        count = label("", 14); page.addView(count);
        cards = new LinearLayout(this); cards.setOrientation(LinearLayout.VERTICAL); page.addView(cards);
        search.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int before, int after) { }
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) { renderCards(); }
            @Override public void afterTextChanged(Editable value) { }
        });

        notificationSummary = action("本机每日通知 · 设置", this::showNotificationSettings);
        notificationSummary.setMaxLines(3); notificationSummary.setTextSize(13);
        localControls.addView(notificationSummary, new LinearLayout.LayoutParams(-1, -2));
        settingsPanel = new LinearLayout(this); settingsPanel.setOrientation(LinearLayout.VERTICAL);
        settingsPanel.setPadding(px(18), px(8), px(18), px(8));
        settingsPanel.addView(label("默认关闭，需你主动启用。每天按北京时间发送通用提醒；系统可能延迟，不保证准点。锁屏不显示摘要正文，点击通知打开今天的提醒。此设置只保存在本机。", 14));
        localStatus = label("", 15); settingsPanel.addView(localStatus);
        permissionStatus = label("", 13); settingsPanel.addView(permissionStatus);
        timeButton = action("", this::pickTime); settingsPanel.addView(timeButton);
        enableButton = action("启用本机每日通知", this::enableLocalReminder); settingsPanel.addView(enableButton);
        disableButton = action("关闭本机每日通知", () -> {
            pendingEnable = false;
            ReminderNotifications.Result result = localNotifications.disable();
            renderNotificationState();
            Toast.makeText(this, result.message, Toast.LENGTH_LONG).show();
        });
        settingsPanel.addView(disableButton);
    }

    @Override protected void reload() {
        if (cards == null) return;
        final String requestedDate = selectedDate;
        if (!requestedDate.equals(renderedDate)) {
            currentDay = null;
            cards.removeAllViews();
            cards.addView(label("尚未载入该日期的提醒。", 15));
            count.setText("");
        }
        request("work-reminders:" + requestedDate, false,
                api -> RemindersReader.fetch(api, requestedDate),
                (data, cached, fetchedAt) -> {
                    if (!requestedDate.equals(selectedDate)) return;
                    try {
                        currentDay = RemindersReader.validateDay(data.payload, requestedDate);
                        renderedDate = requestedDate;
                        renderCards();
                    } catch (JSONException | IllegalArgumentException invalid) {
                        if (currentDay == null) {
                            cards.removeAllViews(); cards.addView(label("该日期的副本格式不完整，请重新刷新。", 15));
                        }
                        throw new IllegalArgumentException("提醒副本不可用：" + invalid.getMessage(), invalid);
                    }
                });
    }

    private void renderCards() {
        if (cards == null || currentDay == null) return;
        cards.removeAllViews();
        try {
            JSONArray items = currentDay.getJSONArray("items");
            JSONArray visible = RemindersReader.matching(currentDay, search.getText().toString());
            count.setText(selectedDate + " · 北京日期 · 共 " + items.length() + " 条" +
                    (search.length() == 0 ? "" : "，匹配 " + visible.length() + " 条"));
            if (visible.length() == 0) {
                cards.addView(label(items.length() == 0 ? "这一天没有工作提醒。可切换日期阅读历史摘要。" : "本日没有匹配的摘要或来源。", 15));
            }
            for (int i = 0; i < visible.length(); i++) {
                JSONObject item = visible.getJSONObject(i);
                String summary = item.getString("summary"), source = item.getString("source_key");
                LinearLayout card = new LinearLayout(this); card.setOrientation(LinearLayout.VERTICAL);
                card.setPadding(px(12), px(12), px(12), px(12)); card.setBackgroundColor(0xfff0f2f0);
                LinearLayout.LayoutParams spacing = new LinearLayout.LayoutParams(-1, -2); spacing.bottomMargin = px(10);
                cards.addView(card, spacing);
                card.addView(label("来源：" + source, 14));
                int length = summary.codePointCount(0, summary.length());
                String preview = length > 480 ? summary.substring(0, summary.offsetByCodePoints(0, 480)) + "\n…阅读完整摘要" : summary;
                card.addView(label(summary.isEmpty() ? "（空摘要）" : preview, 16));
                LinearLayout actions = row();
                actions.addView(action("阅读完整摘要", () -> showReminder(item)));
                actions.addView(action("复制原文", () -> copySummary(summary)));
                card.addView(actions);
            }
        } catch (JSONException invalid) {
            cards.addView(label("提醒内容格式不完整，请重新刷新。", 15));
        }
    }

    private void showReminder(JSONObject item) {
        String summary = item.optString("summary", "");
        LinearLayout detail = new LinearLayout(this); detail.setOrientation(LinearLayout.VERTICAL);
        detail.setPadding(px(18), px(10), px(18), px(10));
        detail.addView(label("日期：" + item.optString("date") + "（北京）\n来源：" + item.optString("source_key") +
                "\n创建：" + item.optString("created_at", "未提供") + "\n更新：" + item.optString("updated_at", "未提供"), 13));
        detail.addView(label(summary.isEmpty() ? "（空摘要）" : summary, 17));
        ScrollView scroll = new ScrollView(this); scroll.addView(detail);
        if (detailDialog != null) detailDialog.dismiss();
        detailDialog = new AlertDialog.Builder(this).setTitle("工作提醒原文").setView(scroll)
                .setPositiveButton("复制原文", (dialog, which) -> copySummary(summary))
                .setNegativeButton("返回", null).create();
        detailDialog.setOnDismissListener(dialog -> detailDialog = null);
        detailDialog.show();
    }

    private void copySummary(String value) {
        ClipboardManager clipboard = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
        if (clipboard == null) { Toast.makeText(this, "系统剪贴板暂不可用", Toast.LENGTH_SHORT).show(); return; }
        clipboard.setPrimaryClip(ClipData.newPlainText("工作提醒原文", value));
        Toast.makeText(this, "已复制原文", Toast.LENGTH_SHORT).show();
    }

    private void moveDate(int amount) {
        try { selectDate(RemindersReader.shifted(selectedDate, amount)); }
        catch (IllegalArgumentException invalid) { Toast.makeText(this, "日期超出支持范围", Toast.LENGTH_SHORT).show(); }
    }
    private void selectDate(String day) {
        RemindersReader.requireDay(day);
        selectedDate = day; dateButton.setText(day + " · 北京"); reload();
    }
    private void pickDate() {
        LocalDate date = LocalDate.parse(selectedDate);
        new DatePickerDialog(this, (picker, year, month, day) -> selectDate(LocalDate.of(year, month + 1, day).toString()),
                date.getYear(), date.getMonthValue() - 1, date.getDayOfMonth()).show();
    }
    private void pickTime() {
        new TimePickerDialog(this, (picker, hour, minute) -> {
            chosenHour = hour; chosenMinute = minute; renderNotificationState();
        }, chosenHour, chosenMinute, true).show();
    }
    private void showNotificationSettings() {
        renderNotificationState();
        if (settingsDialog == null) {
            ScrollView scroll = new ScrollView(this); scroll.addView(settingsPanel);
            settingsDialog = new AlertDialog.Builder(this).setTitle("本机每日通知 · 北京时间")
                    .setView(scroll).setPositiveButton("返回", null).create();
        }
        settingsDialog.show();
    }
    private void enableLocalReminder() {
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            pendingEnable = true;
            requestPermissions(new String[]{POST_NOTIFICATIONS}, REQUEST_NOTIFICATIONS);
            localStatus.setText("尚未启用：等待你允许通知权限。");
            return;
        }
        pendingEnable = false;
        ReminderNotifications.Result result = localNotifications.enable(chosenHour, chosenMinute);
        renderNotificationState();
        Toast.makeText(this, result.message, Toast.LENGTH_LONG).show();
    }
    @Override public void onRequestPermissionsResult(int request, String[] permissions, int[] grants) {
        super.onRequestPermissionsResult(request, permissions, grants);
        if (request != REQUEST_NOTIFICATIONS || !pendingEnable) return;
        pendingEnable = false;
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED)
            enableLocalReminder();
        else {
            renderNotificationState();
            localStatus.setText("未启用：通知权限未允许。只有你再次点击启用时才会重新尝试。");
        }
    }
    private void renderNotificationState() {
        if (localStatus == null) return;
        ReminderNotifications.State local = localNotifications.state();
        notificationSummary.setText("本机每日通知 · " + local.message + "\n点此设置");
        localStatus.setText(local.message);
        permissionStatus.setText(local.statusAvailable ? "通知权限：" + (local.permissionGranted ? "允许" : "未允许") +
                " · 应用通知：" + (local.appNotificationsEnabled ? "允许" : "已关闭") +
                " · 通知频道：" + (!local.channelCreated ? "尚未创建（启用时创建）" : local.channelBlocked ? "已关闭" : "允许") +
                "\n本机通知不会修改服务器提醒。" : "系统通知状态暂时无法读取，尚未确认启用。\n本机通知不会修改服务器提醒。");
        timeButton.setText("选择时间：" + ReminderNotifications.formatTime(chosenHour, chosenMinute) + "（北京时间）");
        enableButton.setText(local.enabled ? "保存时间并继续启用" : "启用本机每日通知");
        disableButton.setEnabled(local.requested || local.enabled || local.cancelUnconfirmed);
        if (local.enabled && (chosenHour != local.hour || chosenMinute != local.minute))
            localStatus.append("\n新时间尚未保存；当前仍按 " + ReminderNotifications.formatTime(local.hour, local.minute) + "（北京）提醒。");
    }
    @Override protected void onResume() { super.onResume(); renderNotificationState(); }
    @Override protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent); setIntent(intent);
        if (opensToday(intent) && dateButton != null) selectDate(RemindersReader.today(System.currentTimeMillis()));
        if (intent != null) intent.removeExtra(ReminderNotifications.EXTRA_OPEN_TODAY);
    }
    @Override protected void onReadAccessChanged() {
        if (detailDialog != null) detailDialog.dismiss();
        currentDay = null; renderedDate = null;
        if (cards != null) cards.removeAllViews();
        if (count != null) count.setText("");
    }
    @Override protected void onDestroy() {
        if (detailDialog != null) detailDialog.dismiss();
        if (settingsDialog != null) settingsDialog.dismiss();
        super.onDestroy();
    }
    private static boolean opensToday(Intent intent) {
        return intent != null && intent.getBooleanExtra(ReminderNotifications.EXTRA_OPEN_TODAY, false);
    }
    @Override protected void onSaveInstanceState(Bundle saved) {
        saved.putString("reminders.date", selectedDate);
        saved.putString("reminders.query", search == null ? "" : search.getText().toString());
        saved.putInt("reminders.hour", chosenHour); saved.putInt("reminders.minute", chosenMinute);
        saved.putBoolean("reminders.pendingEnable", pendingEnable); super.onSaveInstanceState(saved);
    }
    private int px(int value) { return Math.round(value * getResources().getDisplayMetrics().density); }
    private LinearLayout row() { LinearLayout view = new LinearLayout(this); view.setOrientation(LinearLayout.HORIZONTAL); return view; }
    private TextView label(String value, int size) {
        TextView view = new TextView(this); view.setText(value); view.setTextSize(size); view.setTextColor(0xff1c302e);
        view.setTextIsSelectable(true); view.setPadding(0, px(6), 0, px(6)); return view;
    }
    private Button action(String title, Runnable clicked) {
        Button view = new Button(this); view.setText(title); view.setAllCaps(false);
        view.setOnClickListener(ignored -> clicked.run()); return view;
    }
}
