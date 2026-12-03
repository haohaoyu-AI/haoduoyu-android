package xyz.haoduoyu.personal.modules;

import android.app.Activity;
import android.app.DatePickerDialog;
import android.app.Dialog;
import android.app.TimePickerDialog;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.Gravity;
import android.view.View;
import android.view.Window;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.concurrent.Future;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import xyz.haoduoyu.personal.NativePageShell;
import xyz.haoduoyu.personal.NativeNavigation;
import xyz.haoduoyu.personal.NativeModuleCatalog;
import xyz.haoduoyu.personal.WorkbenchTheme;
import xyz.haoduoyu.personal.offline.ApiClient;

/** Android Views reconstruction of deployed b242's APP 3.0.1 daily reminder page. */
public final class NativeRemindersActivity extends Activity implements NativePageShell.Callbacks {
    public static final String EXTRA_NOTIFICATION_SETTINGS = "native_reminders.notification_settings";
    public static final String EXTRA_NATIVE_TAB = "open_native_tab";
    private static final String POST_NOTIFICATIONS = "android.permission.POST_NOTIFICATIONS";
    private static final int REQUEST_NOTIFICATIONS = 5352;
    private NativePageShell shell;
    private Button dateButton, offlineCopy, refresh, timeButton, enableButton, disableButton;
    private TextView status, localStatus, permissionStatus;
    private LinearLayout cards;
    private Dialog sheet;
    private DatePickerDialog datePicker;
    private TimePickerDialog timePicker;
    private String selectedDate, visibleDate, sheetKind = "";
    private Future<?> request;
    private volatile long sequence;
    private long retryAt;
    private volatile boolean alive;
    private boolean hasResumed, visibleCopy, pendingEnable;
    private int chosenHour, chosenMinute, pendingHour, pendingMinute;
    private ReminderNotifications notifications;
    private LocalRemindersStore localStore;
    private ModuleData offlineCandidate;
    private String offlineCandidateDate;
    private final ExecutorService localReader = Executors.newSingleThreadExecutor();
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final Runnable unlockRefresh = this::updateRefreshState;

    @Override public void onCreate(Bundle saved) {
        super.onCreate(saved); alive = true;
        selectedDate = RemindersReader.today(System.currentTimeMillis());
        if (saved != null && !opensToday(getIntent())) {
            String day = saved.getString("reminders.date", selectedDate);
            try { RemindersReader.requireDay(day); selectedDate = day; } catch (IllegalArgumentException ignored) { }
        }
        consumeTodayIntent();
        notifications = new ReminderNotifications(this);
        localStore = new LocalRemindersStore(this);
        ReminderNotifications.State local = notifications.state();
        chosenHour = saved == null ? local.hour : validHour(saved.getInt("reminders.hour", local.hour), local.hour);
        chosenMinute = saved == null ? local.minute : validMinute(saved.getInt("reminders.minute", local.minute), local.minute);
        pendingEnable = saved != null && saved.getBoolean("reminders.pendingEnable", false);
        pendingHour = saved == null ? chosenHour : validHour(saved.getInt("reminders.pendingHour", chosenHour), chosenHour);
        pendingMinute = saved == null ? chosenMinute : validMinute(saved.getInt("reminders.pendingMinute", chosenMinute), chosenMinute);
        retryAt = saved == null ? 0 : saved.getLong("reminders.retryAt", 0);
        shell = new NativePageShell(this, "reminders", this);
        shell.setHeading("每日工作提醒"); setContentView(shell.host);
        buildPage(); reload();
        String restoreSheet = saved == null ? "" : saved.getString("reminders.sheet", "");
        if ("notifications".equals(restoreSheet) || getIntent()!=null && getIntent().getBooleanExtra(EXTRA_NOTIFICATION_SETTINGS,false)) {
            if(getIntent()!=null)getIntent().removeExtra(EXTRA_NOTIFICATION_SETTINGS);
            showNotificationSettings();
        }
        else if ("settings".equals(restoreSheet)) showSettings();
    }

    private void buildPage() {
        LinearLayout dates = new LinearLayout(this); dates.setGravity(Gravity.CENTER_VERTICAL);
        dateButton = action(selectedDate, this::pickDate); dateButton.setTag("reminder_date");
        dateButton.setContentDescription("提醒日期"); dateButton.setTextSize(16);
        dateButton.setTypeface(Typeface.create("sans-serif", Typeface.NORMAL)); dateButton.setGravity(Gravity.CENTER_VERTICAL | Gravity.START);
        dateButton.setCompoundDrawables(null, null, shell.icon("reminders", WorkbenchTheme.MUTED, 16), null); dateButton.setCompoundDrawablePadding(dp(8));
        dateButton.setPadding(dp(12), dp(9), dp(12), dp(9));
        dateButton.setBackground(WorkbenchTheme.input(this, 0xbdffffff));
        dates.addView(dateButton, new LinearLayout.LayoutParams(dp(160), dp(44)));
        Button today = action("今天", () -> selectDate(RemindersReader.today(System.currentTimeMillis())));
        today.setTextColor(WorkbenchTheme.color(today.getContext(),WorkbenchTheme.MUTED));
        LinearLayout.LayoutParams todayParams = new LinearLayout.LayoutParams(-2, dp(44)); todayParams.leftMargin = dp(12);
        dates.addView(today, todayParams);
        LinearLayout.LayoutParams toolbar = new LinearLayout.LayoutParams(-1, -2); toolbar.bottomMargin = dp(20);
        shell.content.addView(dates, toolbar);
        status = text("正在读取…", 14, WorkbenchTheme.MUTED); status.setTag("reminder_status");
        status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        LinearLayout.LayoutParams statusParams = new LinearLayout.LayoutParams(-1, -2); statusParams.bottomMargin = dp(12);
        shell.content.addView(status, statusParams);
        offlineCopy = action("查看上次离线副本", null); offlineCopy.setVisibility(View.GONE);
        shell.content.addView(offlineCopy, new LinearLayout.LayoutParams(-1, dp(44)));
        cards = new LinearLayout(this); cards.setOrientation(LinearLayout.VERTICAL); cards.setTag("reminder_cards");
        cards.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        shell.content.addView(cards, new LinearLayout.LayoutParams(-1, -2));
    }

    private void selectDate(String day) {
        try { RemindersReader.requireDay(day); } catch (IllegalArgumentException invalid) { return; }
        selectedDate = day; dateButton.setText(day); shell.scroll.scrollTo(0, 0); reload();
    }
    private void pickDate() {
        LocalDate day = LocalDate.parse(selectedDate);
        datePicker = new DatePickerDialog(this, (picker, year, month, date) -> {
            datePicker = null; selectDate(LocalDate.of(year, month + 1, date).toString());
        }, day.getYear(), day.getMonthValue() - 1, day.getDayOfMonth());
        datePicker.setOnDismissListener(dialog -> datePicker = null); datePicker.show();
    }

    /** Initial/date/resume reads are phone-local and never open an HTTP session or remote identity cache. */
    private void reload() {
        if (shell == null) return;
        cancelRead(); dismissOfflineSheet(); offlineCopy.setVisibility(View.GONE); offlineCandidate = null; offlineCandidateDate = null;
        final long target = ++sequence; final String day = selectedDate;
        clearCards(); setStatus("正在读取…", true);
        request = localReader.submit(() -> {
            try {
                LocalRemindersStore.Entry entry = localStore.readDay(day);
                ui.post(() -> {
                    if (!isCurrent(target, day)) return; request = null; updateRefreshState();
                    try { renderLocalDay(entry, day); }
                    catch (Exception invalid) { clearCards(); setStatus("本机提醒副本无法验证；原资料保留", true); }
                });
            } catch (Exception failure) {
                ui.post(() -> { if (isCurrent(target, day)) { request = null; clearCards(); setStatus("本机提醒读取失败；原副本保留", true); updateRefreshState(); } });
            }
        });
    }
    private boolean isCurrent(long target, String day) { return alive && target == sequence && day.equals(selectedDate); }
    private void renderLocalDay(LocalRemindersStore.Entry entry, String day) throws Exception {
        if (entry == null) { renderCards(java.util.Collections.emptyList(), true); setStatus("", false); return; }
        renderCards(ReminderPresentation.cards(entry.data, day), true); visibleDate = day; visibleCopy = true;
        setStatus("本机保存的提醒 · " + savedTime(entry.importedAt) + " 导入", true);
    }

    /** Explicit secondary import only. The legacy pipeline still verifies remote identity and cache scope. */
    private void importOnline() {
        if (shell == null) return;
        cancelRead(); dismissOfflineSheet();
        final long target = ++sequence;
        final String day = selectedDate;
        clearCards(); offlineCopy.setVisibility(View.GONE); offlineCandidate = null; offlineCandidateDate = null;
        if (SystemClock.elapsedRealtime() < retryAt) {
            setStatus("服务暂时限制读取，请稍后再试", true); updateRefreshState(); return;
        }
        retryAt = 0; setStatus("正在读取…", true); updateRefreshState();
        request = ModuleRuntime.get(this).load("work-reminders:" + day, false,
                api -> RemindersReader.fetch(api, day), new ModuleRuntime.Callback() {
            private boolean current() { return alive && target == sequence && day.equals(selectedDate); }
            private boolean render(ModuleData data, boolean old, long at) {
                if (!current()) return false;
                try {
                    List<ReminderPresentation.Card> parsed = ReminderPresentation.cards(data, day);
                    renderCards(parsed, false); visibleDate = day; visibleCopy = old;
                    return true;
                } catch (Exception invalid) {
                    clearCards(); setStatus("副本格式无法验证，请刷新重新读取", true); return false;
                }
            }
            @Override public void cached(ModuleCache.Entry entry) {
                if (render(entry.data, true, entry.fetchedAt))
                    setStatus("上次完整副本 · " + savedTime(entry.fetchedAt) + " · 正在刷新", true);
            }
            @Override public void scopeChanged() {
                if (!current()) return; clearCards();
                setStatus("工作台身份需要核对；旧副本单独保留", true);
            }
            @Override public void offlineAvailable(ModuleCache.Entry entry, Exception failure) {
                if (!current()) return;
                offlineCopy.setVisibility(View.VISIBLE);
                offlineCopy.setOnClickListener(v -> {
                    if (!current()) return;
                    showOfflineChoice(entry, () -> {
                        if (render(entry.data, true, entry.fetchedAt)) {
                            offlineCandidate = entry.data; offlineCandidateDate = day;
                            setStatus("离线副本 · " + savedTime(entry.fetchedAt) + " · 当前工作台身份未在线核实；未存入本机", true);
                        }
                    });
                });
            }
            @Override public void loaded(ModuleData data, long at, boolean saved) {
                if (!current()) return; request = null; updateRefreshState();
                offlineCopy.setVisibility(View.GONE); dismissOfflineSheet();
                if (!render(data, false, at)) return;
                // Only this explicit import action can populate the independent local dataset.
                saveImportedDay(data, day, target, LocalRemindersStore.Origin.VERIFIED_ONLINE);
            }
            @Override public void failed(Exception failure, boolean hasCachedCopy) {
                if (!current()) return; request = null;
                boolean access = failure instanceof ApiClient.ApiException &&
                        (((ApiClient.ApiException) failure).status == 401 || ((ApiClient.ApiException) failure).status == 403);
                if (access) { clearCards(); offlineCopy.setVisibility(View.GONE); dismissOfflineSheet(); }
                String prefix = hasCachedCopy && visibleCopy && day.equals(visibleDate)
                        ? "刷新未完成，保留上次完整副本 · " : "读取未完成 · ";
                setStatus(prefix + (access ? "登录或访问权限需要核对" : safeMessage(failure)), true);
                long delay = failure instanceof ApiClient.ApiException ? ((ApiClient.ApiException) failure).retryAfterMillis : 0;
                if (delay > 0) retryAt = SystemClock.elapsedRealtime() + Math.min(delay, 86400000L);
                updateRefreshState();
            }
        });
    }

    private void saveImportedDay(ModuleData data, String day, long target, LocalRemindersStore.Origin origin) {
        setStatus("正在存入本机…", true);
        request = localReader.submit(() -> {
            try {
                if (!isCurrent(target, day)) return;
                LocalRemindersStore.Entry entry = localStore.importCompleteDay(day, data, System.currentTimeMillis(), origin);
                ui.post(() -> {
                    if (!isCurrent(target, day)) return; request = null; updateRefreshState();
                    try { renderLocalDay(entry, day); offlineCandidate = null; offlineCandidateDate = null; }
                    catch (Exception invalid) { clearCards(); setStatus("本机提醒副本无法验证；原资料保留", true); }
                });
            } catch (Exception failure) {
                ui.post(() -> { if (isCurrent(target, day)) { request = null; setStatus("在线副本已读取；未存入本机，原本机资料保留", true); updateRefreshState(); } });
            }
        });
    }
    private void adoptOfflineCandidate() {
        if (offlineCandidate == null || !selectedDate.equals(offlineCandidateDate)) return;
        ModuleData chosen = offlineCandidate; String day = selectedDate;
        dismissSheet(); cancelRead(); long target = ++sequence;
        saveImportedDay(chosen, day, target, LocalRemindersStore.Origin.EXPLICIT_OFFLINE_CHOICE);
    }
    private void clearCards() { cards.removeAllViews(); visibleDate = null; visibleCopy = false; }
    private void renderCards(List<ReminderPresentation.Card> parsed, boolean local) {
        clearCards();
        if (parsed.isEmpty()) {
            LinearLayout card = card(28); card.addView(text(local ? "本机暂无工作提醒" : "暂无工作提醒", 14, WorkbenchTheme.MUTED));
            cards.addView(card, new LinearLayout.LayoutParams(-1, -2)); return;
        }
        for (ReminderPresentation.Card item : parsed) {
            LinearLayout card = card(24); card.setTag("reminder_card");
            TextView time = text(item.time, 12, WorkbenchTheme.MUTED); time.setTag("reminder_time");
            card.addView(time, new LinearLayout.LayoutParams(-1, -2));
            TextView summary = text(item.summary, 14, WorkbenchTheme.INK); summary.setTag("reminder_summary");
            summary.setTextIsSelectable(true); setCssLineHeight(summary, 1.8f);
            LinearLayout.LayoutParams prose = new LinearLayout.LayoutParams(-1, -2); prose.topMargin = dp(12);
            card.addView(summary, prose);
            LinearLayout.LayoutParams space = new LinearLayout.LayoutParams(-1, -2); space.bottomMargin = dp(16);
            cards.addView(card, space);
        }
    }
    private LinearLayout card(int padding) {
        LinearLayout card = new LinearLayout(this); card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(dp(padding), dp(padding), dp(padding), dp(padding));
        card.setBackground(WorkbenchTheme.surface(this, 0x91ffffff, 20, true));
        // b242 uses only a very faint, mostly negative-spread card shadow.
        card.setElevation(dp(1)); return card;
    }
    private void setStatus(String message, boolean visible) { status.setText(message); status.setVisibility(visible ? View.VISIBLE : View.GONE); }

    @Override public void onSettings(View anchor) { showSettings(); }
    private void showSettings() {
        LinearLayout body = column();
        body.addView(action("工作台设置", () -> { dismissSheet(); NativeNavigation.openSettings(this); }));
        body.addView(action("重新读取本机提醒", () -> { dismissSheet(); reload(); }));
        Button onlineImport = action("导入在线提醒", () -> { dismissSheet(); importOnline(); }); body.addView(onlineImport);
        if (offlineCandidate != null && selectedDate.equals(offlineCandidateDate))
            body.addView(action("将当前离线副本存入本机", this::adoptOfflineCandidate));
        body.addView(action("本机每日通知", this::showNotificationSettings));
        openSheet("settings", "设置", body); refresh = onlineImport; updateRefreshState();
    }
    private void showOfflineChoice(ModuleCache.Entry entry, Runnable chosen) {
        LinearLayout body = column();
        body.addView(text("当前无法在线核实工作台身份。这是上次工作台保存于 " + savedTime(entry.fetchedAt) +
                " 的完整副本，可能不属于当前登录身份。仅在你确认需要时查看。", 14, WorkbenchTheme.INK));
        body.addView(action("查看离线副本", () -> { dismissSheet(); chosen.run(); }));
        body.addView(action("取消", this::dismissSheet));
        openSheet("offline", "查看保存的离线副本？", body);
    }
    private void showNotificationSettings() {
        LinearLayout body = column();
        body.addView(text("默认关闭，需你主动启用。每天按北京时间发送通用提醒；系统可能延迟，不保证准点。锁屏不显示摘要正文，点击通知打开今天的提醒。此设置只保存在本机，不修改工作记录。", 14, WorkbenchTheme.MUTED));
        localStatus = text("", 14, WorkbenchTheme.INK); body.addView(localStatus);
        permissionStatus = text("", 12, WorkbenchTheme.MUTED); body.addView(permissionStatus);
        timeButton = action("", this::pickTime); body.addView(timeButton);
        enableButton = action("启用本机每日通知", this::enableLocalReminder); body.addView(enableButton);
        disableButton = action("关闭本机每日通知", () -> {
            pendingEnable = false; ReminderNotifications.Result result = notifications.disable();
            renderNotificationState(); Toast.makeText(this, result.message, Toast.LENGTH_LONG).show();
        }); body.addView(disableButton);
        openSheet("notifications", "本机每日通知 · 北京时间", body); renderNotificationState();
    }
    private void pickTime() {
        timePicker = new TimePickerDialog(this, (picker, hour, minute) -> {
            chosenHour = hour; chosenMinute = minute; timePicker = null; renderNotificationState();
        }, chosenHour, chosenMinute, true);
        timePicker.setOnDismissListener(dialog -> timePicker = null); timePicker.show();
    }
    private void enableLocalReminder() {
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            pendingEnable = true; pendingHour = chosenHour; pendingMinute = chosenMinute;
            requestPermissions(new String[]{POST_NOTIFICATIONS}, REQUEST_NOTIFICATIONS);
            localStatus.setText("尚未启用：等待你允许通知权限。"); return;
        }
        pendingEnable = false; enableChosenTime(chosenHour, chosenMinute);
    }
    private void enableChosenTime(int hour, int minute) {
        ReminderNotifications.Result result = notifications.enable(hour, minute);
        renderNotificationState(); Toast.makeText(this, result.message, Toast.LENGTH_LONG).show();
    }
    @Override public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grants) {
        super.onRequestPermissionsResult(requestCode, permissions, grants);
        if (requestCode != REQUEST_NOTIFICATIONS || !pendingEnable) return;
        pendingEnable = false;
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED)
            enableChosenTime(pendingHour, pendingMinute);
        else {
            renderNotificationState();
            if (localStatus != null) localStatus.setText("未启用：通知权限未允许。只有你再次点击启用时才会重新尝试。");
        }
    }
    private void renderNotificationState() {
        if (localStatus == null || notifications == null) return;
        ReminderNotifications.State local = notifications.state(); localStatus.setText(local.message);
        permissionStatus.setText(local.statusAvailable ? "通知权限：" + (local.permissionGranted ? "允许" : "未允许") +
                " · 应用通知：" + (local.appNotificationsEnabled ? "允许" : "已关闭") + " · 通知频道：" +
                (!local.channelCreated ? "尚未创建（启用时创建）" : local.channelBlocked ? "已关闭" : "允许") : "系统通知状态暂时无法读取，尚未确认启用。");
        timeButton.setText("选择时间：" + ReminderNotifications.formatTime(chosenHour, chosenMinute) + "（北京时间）");
        enableButton.setText(local.enabled ? "保存时间并继续启用" : "启用本机每日通知");
        disableButton.setEnabled(local.requested || local.enabled || local.cancelUnconfirmed);
        if (local.enabled && (chosenHour != local.hour || chosenMinute != local.minute))
            localStatus.append("\n新时间尚未保存；当前仍按 " + ReminderNotifications.formatTime(local.hour, local.minute) + "（北京）提醒。");
    }

    /** Native, full-width mobile sheet. Header stays fixed while the body scrolls. */
    private void openSheet(String kind, String title, LinearLayout body) {
        dismissSheet(); sheetKind = kind;
        Dialog dialog = new Dialog(this); dialog.requestWindowFeature(Window.FEATURE_NO_TITLE); sheet = dialog;
        LinearLayout panel = column();
        GradientDrawable background = WorkbenchTheme.surface(this, 0xfff9f7f5, 24, true);
        background.setCornerRadii(new float[]{dp(24), dp(24), dp(24), dp(24), 0, 0, 0, 0}); panel.setBackground(background);
        LinearLayout head = new LinearLayout(this); head.setGravity(Gravity.CENTER_VERTICAL); head.setPadding(dp(16), dp(16), dp(16), dp(16));
        TextView heading = text(title, 18, WorkbenchTheme.INK); head.addView(heading, new LinearLayout.LayoutParams(0, -2, 1));
        Button close = action("×", this::dismissSheet); close.setContentDescription("关闭"); close.setTextSize(22);
        head.addView(close, new LinearLayout.LayoutParams(dp(44), dp(44))); panel.addView(head);
        body.setPadding(dp(16), dp(16), dp(16), dp(24)); ScrollView scroll = new ScrollView(this); scroll.setFillViewport(false); scroll.addView(body);
        panel.addView(scroll, new LinearLayout.LayoutParams(-1, -2));
        dialog.setContentView(panel); dialog.setCanceledOnTouchOutside(true);
        dialog.setOnDismissListener(ignored -> { if (sheet == dialog) { sheet = null; sheetKind = ""; pendingEnable = false; } });
        Window window = dialog.getWindow();
        if (window != null) {
            window.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT)); window.setGravity(Gravity.BOTTOM); window.setDimAmount(.25f);
        }
        dialog.show();
        if (window != null) {
            window.setLayout(-1, -2);
            panel.post(() -> {
                if (!dialog.isShowing()) return;
                int available = shell.host.getHeight() > 0 ? shell.host.getHeight() : getResources().getDisplayMetrics().heightPixels;
                int max = Math.max(dp(120), available - dp(12));
                if (panel.getHeight() > max) { window.setLayout(-1, max); scroll.setLayoutParams(new LinearLayout.LayoutParams(-1, 0, 1)); }
            });
        }
    }
    private void dismissSheet() {
        Dialog old = sheet; sheet = null; sheetKind = ""; refresh = null;
        if (old != null) { pendingEnable = false; old.dismiss(); }
    }
    private void dismissOfflineSheet() { if ("offline".equals(sheetKind)) dismissSheet(); }
    private void updateRefreshState() {
        ui.removeCallbacks(unlockRefresh);
        long remaining = retryAt - SystemClock.elapsedRealtime();
        if (refresh != null) refresh.setEnabled(request == null && remaining <= 0);
        if (alive && remaining > 0) ui.postDelayed(unlockRefresh, remaining);
    }
    private void cancelRead() { if (request != null) request.cancel(true); request = null; }
    @Override public void onNavigate(String tab) {
        if ("ai-reports".equals(NativeModuleCatalog.normalize(tab))) { NativeNavigation.open(this,"ai-reports"); finish(); return; }
        cancelRead(); sequence++;
        NativeNavigation.open(this,tab); finish();
    }
    @Override protected void onResume() {
        super.onResume(); alive = true; renderNotificationState();
        if (hasResumed) reload(); hasResumed = true; updateRefreshState();
    }
    @Override protected void onPause() { alive = false; sequence++; cancelRead(); ui.removeCallbacks(unlockRefresh); super.onPause(); }
    @Override protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent); setIntent(intent);
        if (opensToday(intent)) selectDate(RemindersReader.today(System.currentTimeMillis())); consumeTodayIntent();
    }
    @Override protected void onSaveInstanceState(Bundle saved) {
        saved.putString("reminders.date", selectedDate); saved.putString("reminders.sheet", sheetKind);
        saved.putInt("reminders.hour", chosenHour); saved.putInt("reminders.minute", chosenMinute);
        saved.putBoolean("reminders.pendingEnable", pendingEnable); saved.putInt("reminders.pendingHour", pendingHour); saved.putInt("reminders.pendingMinute", pendingMinute);
        saved.putLong("reminders.retryAt", retryAt); super.onSaveInstanceState(saved);
    }
    @Override protected void onDestroy() {
        alive = false; sequence++; cancelRead(); pendingEnable = false; dismissSheet();
        if (datePicker != null) datePicker.dismiss(); if (timePicker != null) timePicker.dismiss();
        localReader.shutdownNow(); ui.removeCallbacksAndMessages(null); super.onDestroy();
    }
    private void consumeTodayIntent() { if (getIntent() != null) getIntent().removeExtra(ReminderNotifications.EXTRA_OPEN_TODAY); }
    private static boolean opensToday(Intent intent) { return intent != null && intent.getBooleanExtra(ReminderNotifications.EXTRA_OPEN_TODAY, false); }
    private static int validHour(int value, int fallback) { return value >= 0 && value < 24 ? value : fallback; }
    private static int validMinute(int value, int fallback) { return value >= 0 && value < 60 ? value : fallback; }
    private static String savedTime(long value) { return DateTimeFormatter.ofPattern("MM-dd HH:mm").withZone(ZoneId.of("Asia/Shanghai")).format(Instant.ofEpochMilli(value)); }
    private static String safeMessage(Exception failure) {
        if (failure instanceof ApiClient.TransportException) return "当前无法连接网络";
        String message = failure.getMessage(); return message == null || message.isEmpty() ? "请稍后重试" : message.substring(0, Math.min(220, message.length()));
    }
    private int dp(int value) { return WorkbenchTheme.dp(this, value); }
    private LinearLayout column() { LinearLayout result = new LinearLayout(this); result.setOrientation(LinearLayout.VERTICAL); return result; }
    private static void setCssLineHeight(TextView view, float multiplier) {
        // CSS multiplies font-size, not the fallback font ascent/descent used by Android.
        int height = Math.round(view.getTextSize() * multiplier);
        int leading = Math.max(0, height - view.getPaint().getFontMetricsInt(null));
        if (Build.VERSION.SDK_INT >= 28) view.setFallbackLineSpacing(false);
        view.setLineSpacing(leading, 1f);
        // Android excludes last-line spacing. CSS gives every line its full line box.
        view.setPadding(0, leading / 2, 0, leading - leading / 2);
    }
    private TextView text(String value, int size, int color) { TextView result = shell.text(value, size, color); result.setIncludeFontPadding(false); setCssLineHeight(result, 1.6f); return result; }
    private Button action(String value, Runnable clicked) {
        Button result = shell.button(value); result.setOnClickListener(v -> { if (clicked != null) clicked.run(); }); return result;
    }
}
