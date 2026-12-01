package xyz.haoduoyu.personal.modules;

import android.Manifest;
import android.app.AlarmManager;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.os.Build;

import java.time.Instant;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.Locale;

/** Local opt-in only. This class never reads the network or writes server reminder fields. */
public final class ReminderNotifications {
    public static final String CHANNEL_ID = "haoduoyu_local_daily_reminder";
    public static final String ACTION_ALARM = "xyz.haoduoyu.personal.LOCAL_DAILY_REMINDER";
    public static final String EXTRA_OPEN_TODAY = "haoduoyu.reminders.open_today";
    public static final String SCHEDULE_NOTE = "每日按北京时间提醒；系统省电策略可能延迟送达。";
    public static final int NOTIFICATION_ID = 44101;
    static final String PREFERENCES = "haoduoyu-local-daily-reminder-v1";
    private static final int ALARM_REQUEST = 44102;
    private static final int OPEN_REQUEST = 44103;
    private static final ZoneId BEIJING = ZoneId.of("Asia/Shanghai");

    interface Clock { long now(); }
    interface Platform {
        boolean permissionGranted();
        boolean appNotificationsEnabled();
        boolean channelCreated();
        boolean channelBlocked();
        void ensureChannel();
        void schedule(long atMillis);
        default boolean snooze(String day,long at){return false;}
        void cancelAlarm();
        void cancelNotification();
        void postNotification();
    }

    public static final class State {
        public final boolean requested, enabled, permissionGranted, appNotificationsEnabled;
        public final boolean channelCreated, channelBlocked, scheduled, cancelUnconfirmed, statusAvailable;
        public final int hour, minute;
        public final long nextTriggerAt;
        public final String message;
        State(boolean requested, boolean enabled, boolean permissionGranted,
              boolean appNotificationsEnabled, boolean channelCreated, boolean channelBlocked, boolean scheduled,
              boolean cancelUnconfirmed, boolean statusAvailable, int hour, int minute, long nextTriggerAt, String message) {
            this.requested = requested;
            this.enabled = enabled;
            this.permissionGranted = permissionGranted;
            this.appNotificationsEnabled = appNotificationsEnabled;
            this.channelCreated = channelCreated;
            this.channelBlocked = channelBlocked;
            this.scheduled = scheduled;
            this.cancelUnconfirmed = cancelUnconfirmed;
            this.statusAvailable = statusAvailable;
            this.hour = hour;
            this.minute = minute;
            this.nextTriggerAt = nextTriggerAt;
            this.message = message;
        }
    }

    public static final class Result {
        public final boolean success;
        public final String message;
        public final State state;
        Result(boolean success, String message, State state) {
            this.success = success;
            this.message = message;
            this.state = state;
        }
    }

    private final SharedPreferences preferences;
    private final Platform platform;
    private final Clock clock;
    private String storageError = "";

    public ReminderNotifications(Context context) {
        this(context, new AndroidPlatform(application(context)), System::currentTimeMillis);
    }

    ReminderNotifications(Context context, Platform platform, Clock clock) {
        this.preferences = application(context).getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE);
        this.platform = platform;
        this.clock = clock;
    }

    private static Context application(Context context) {
        Context app = context.getApplicationContext();
        return app == null ? context : app;
    }

    /** The next strict future occurrence of the chosen Beijing wall-clock time. */
    public static long nextTriggerMillis(long nowMillis, int hour, int minute) {
        if (hour < 0 || hour > 23 || minute < 0 || minute > 59) {
            throw new IllegalArgumentException("Invalid daily reminder time");
        }
        ZonedDateTime now = Instant.ofEpochMilli(nowMillis).atZone(BEIJING);
        ZonedDateTime next = now.toLocalDate().atTime(hour, minute).atZone(BEIJING);
        if (!next.toInstant().isAfter(now.toInstant())) next = next.plusDays(1);
        return next.toInstant().toEpochMilli();
    }

    public static String formatTime(int hour, int minute) {
        if (hour < 0 || hour > 23 || minute < 0 || minute > 59) {
            throw new IllegalArgumentException("Invalid daily reminder time");
        }
        return String.format(Locale.ROOT, "%02d:%02d", hour, minute);
    }

    public synchronized State state() {
        boolean requested = false, scheduled = false, cancellation = false;
        int hour = 9, minute = 0;
        long next = 0;
        String error = "";
        try {
            requested = preferences.getBoolean("requested", false);
            scheduled = preferences.getBoolean("scheduled", false);
            cancellation = preferences.getBoolean("cancel_unconfirmed", false);
            hour = preferences.getInt("hour", 9);
            minute = preferences.getInt("minute", 0);
            next = preferences.getLong("next", 0);
            error = preferences.getString("error", "");
            if (hour < 0 || hour > 23 || minute < 0 || minute > 59) {
                requested = false;
                scheduled = false;
                hour = 9;
                minute = 0;
                error = "本地提醒设置无效，请重新选择时间。";
            }
        } catch (RuntimeException invalidPreferences) {
            requested = false;
            scheduled = false;
            error = "本地提醒设置无法读取，请重新设置。";
        }
        boolean permission = false, appAllowed = false, channelCreated = false, channelBlocked = false;
        String gateError = "";
        try {
            permission = platform.permissionGranted();
            appAllowed = platform.appNotificationsEnabled();
            channelCreated = platform.channelCreated();
            channelBlocked = platform.channelBlocked();
        } catch (RuntimeException unavailable) {
            gateError = "无法读取系统通知状态；提醒未确认开启。";
        }
        boolean enabled = requested && scheduled && permission && appAllowed && channelCreated && !channelBlocked
                && gateError.isEmpty() && storageError.isEmpty();
        String message;
        if (!storageError.isEmpty()) message = storageError;
        else if (!requested) message = cancellation ? "已停止发送，但系统取消未确认，请重试关闭。"
                : !error.isEmpty() ? error : "本地每日提醒未开启。";
        else if (!gateError.isEmpty()) message = gateError;
        else if (!permission) message = "通知权限未允许，本地提醒未开启。";
        else if (!appAllowed) message = "应用通知已被系统关闭，本地提醒未开启。";
        else if (channelBlocked) message = "提醒通知频道已关闭，本地提醒未开启。";
        else if (!channelCreated) message = "提醒通知频道尚未创建，请点击启用。";
        else if (!scheduled) message = !error.isEmpty() ? error : "系统尚未安排提醒，当前未开启。";
        else message = "已安排每天北京时间 " + formatTime(hour, minute) + " 的本地提醒。" + SCHEDULE_NOTE;
        return new State(requested, enabled, permission, appAllowed, channelCreated, channelBlocked, scheduled,
                cancellation, gateError.isEmpty(), hour, minute, next, message);
    }

    /** Called only after the user opts in; never requests a permission itself. */
    public synchronized Result enable(int hour, int minute) {
        if (hour < 0 || hour > 23 || minute < 0 || minute > 59) {
            return new Result(false, "请选择有效的北京时间。", state());
        }
        if (!persist(true, false, hour, minute, 0, false, "系统尚未安排提醒。")) {
            return new Result(false, storageError, state());
        }
        try {
            platform.cancelAlarm();
        } catch (RuntimeException failure) {
            return fail(hour, minute, true, "系统未能更新提醒；当前未确认开启，请重试。");
        }
        State gate = state();
        if (!gate.statusAvailable || !gate.permissionGranted || !gate.appNotificationsEnabled || gate.channelBlocked) {
            return new Result(false, gate.message, gate);
        }
        try {
            platform.ensureChannel();
            gate = state();
            if (!gate.statusAvailable || !gate.permissionGranted || !gate.appNotificationsEnabled
                    || !gate.channelCreated || gate.channelBlocked) {
                return new Result(false, gate.message, gate);
            }
            long next = nextTriggerMillis(clock.now(), hour, minute);
            platform.schedule(next);
            if (!persist(true, true, hour, minute, next, false, "")) {
                try { platform.cancelAlarm(); } catch (RuntimeException ignored) { }
                return new Result(false, storageError, state());
            }
            State enabled = state();
            return new Result(enabled.enabled, enabled.message, enabled);
        } catch (RuntimeException failure) {
            try { platform.cancelAlarm(); } catch (RuntimeException ignored) { }
            return fail(hour, minute, false, "系统未能安排提醒；当前未开启，请重试。");
        }
    }

    /** Persist opt-out before cancellation so a queued broadcast cannot send a notification. */
    public synchronized Result disable() {
        State current = state();
        preferences.edit().remove("snooze_at").apply();
        boolean saved = persist(false, false, current.hour, current.minute, 0, false, "");
        boolean cancelled = true;
        try { platform.cancelAlarm(); } catch (RuntimeException failure) { cancelled = false; }
        try { platform.cancelNotification(); } catch (RuntimeException failure) { cancelled = false; }
        if (!cancelled) persist(false, false, current.hour, current.minute, 0, true,
                "已停止发送，但系统取消未确认，请重试关闭。");
        State disabled = state();
        return new Result(saved && cancelled, saved && cancelled ? "本地每日提醒已关闭。" : disabled.message, disabled);
    }

    /** Restore only an existing opt-in after boot/package/time changes; no network is used. */
    public synchronized Result reschedule() {
        State current = state();
        return current.requested ? enable(current.hour, current.minute) : disable();
    }

    /** Alarm delivery is generic and cannot opt in, request permissions, or read server content. */
    public synchronized void onAlarm() {
        State current = state();
        if (!current.requested) { disable(); return; }
        if (!current.enabled) {
            try { platform.cancelAlarm(); } catch (RuntimeException ignored) { }
            persist(true, false, current.hour, current.minute, 0, false, current.message);
            return;
        }
        long now = clock.now();
        // Ignore an already queued old broadcast after time changes, or a duplicate delivery.
        if (current.nextTriggerAt > now) return;
        try {
            if(!RemindersReader.today(now).equals(preferences.getString("done_day","")))platform.postNotification();
            if (!persist(true, true, current.hour, current.minute,
                    nextTriggerMillis(now, current.hour, current.minute), false, "")) {
                try { platform.cancelAlarm(); } catch (RuntimeException ignored) { }
            }
        } catch (RuntimeException revokedOrUnavailable) {
            try { platform.cancelAlarm(); } catch (RuntimeException ignored) { }
            fail(current.hour, current.minute, false, "系统未能显示通知；提醒已暂停，请检查通知权限和频道。");
        }
    }

    private Result fail(int hour, int minute, boolean cancelUnconfirmed, String message) {
        persist(true, false, hour, minute, 0, cancelUnconfirmed, message);
        return new Result(false, message, state());
    }

    private boolean persist(boolean requested, boolean scheduled, int hour, int minute,
                            long next, boolean cancelUnconfirmed, String error) {
        try {
            boolean saved = preferences.edit().putBoolean("requested", requested)
                    .putBoolean("scheduled", scheduled).putInt("hour", hour).putInt("minute", minute)
                    .putLong("next", next).putBoolean("cancel_unconfirmed", cancelUnconfirmed)
                    .putString("error", error).commit();
            storageError = saved ? "" : "本地提醒设置无法保存；当前状态未确认，请重试。";
            return saved;
        } catch (RuntimeException failure) {
            storageError = "本地提醒设置无法保存；当前状态未确认，请重试。";
            return false;
        }
    }

    static final String DONE="xyz.haoduoyu.personal.REMINDER_DONE", LATER="xyz.haoduoyu.personal.REMINDER_LATER", SNOOZED="xyz.haoduoyu.personal.REMINDER_SNOOZED";
    static PendingIntent action(Context context,String action,String day) {
        Intent intent=new Intent(context,ReminderReceiver.class).setAction(action)
                .setData(new android.net.Uri.Builder().scheme("haoduoyu-reminder").authority("local").appendPath(day).build());
        return PendingIntent.getBroadcast(context,0,intent,PendingIntent.FLAG_IMMUTABLE|PendingIntent.FLAG_UPDATE_CURRENT);
    }
    static void handleAction(Context context,Intent intent) {
        if(intent.getData()==null)return;
        android.app.KeyguardManager lock=context.getSystemService(android.app.KeyguardManager.class);
        new ReminderNotifications(context).performAction(intent.getData().getLastPathSegment(),intent.getAction(),lock==null||lock.isDeviceLocked());
    }
    boolean done(String day){return day.equals(preferences.getString("done_day",""));}
    synchronized void performAction(String day,String action,boolean locked){
        long now=clock.now();
        if(!RemindersReader.today(now).equals(day)||!state().enabled||done(day))return;
        if(SNOOZED.equals(action)){
            long at=preferences.getLong("snooze_at",0);if(at==0||at>now)return;
            preferences.edit().remove("snooze_at").apply();platform.postNotification();return;
        }
        if(locked)return;
        if(DONE.equals(action))preferences.edit().putString("done_day",day).remove("snooze_at").apply();
        else if(LATER.equals(action)){
            if(preferences.getLong("snooze_at",0)>now)return;
            long at=now+15*60000;
            if(!platform.snooze(day,at))return;
            preferences.edit().putLong("snooze_at",at).apply();
        }else return;
        platform.cancelNotification();
    }
    static Notification createNotification(Context context) {
        Intent open = new Intent(context, NativeAiDailyActivity.class)
                .putExtra(EXTRA_OPEN_TODAY, true)
                .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        PendingIntent content = PendingIntent.getActivity(context, OPEN_REQUEST, open,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        String day=RemindersReader.today(System.currentTimeMillis());
        Notification publicVersion=new Notification.Builder(context,CHANNEL_ID).setSmallIcon(android.R.drawable.ic_popup_reminder)
                .setContentTitle("好多鱼 · 提醒").setContentText("解锁后查看").build();
        return new Notification.Builder(context, CHANNEL_ID)
                .setSmallIcon(android.R.drawable.ic_popup_reminder)
                .setContentTitle("好多鱼 · 今日提醒")
                .setContentText("打开应用查看今天的工作提醒。")
                .addAction(android.R.drawable.checkbox_on_background,"完成",action(context,DONE,day))
                .addAction(android.R.drawable.ic_lock_idle_alarm,"稍后 15 分钟",action(context,LATER,day))
                .setPublicVersion(publicVersion).setVisibility(Notification.VISIBILITY_PRIVATE)
                .setCategory(Notification.CATEGORY_REMINDER)
                .setAutoCancel(true).setContentIntent(content).build();
    }

    private static final class AndroidPlatform implements Platform {
        private final Context context;
        AndroidPlatform(Context context) { this.context = context; }
        private NotificationManager notifications() {
            NotificationManager manager = context.getSystemService(NotificationManager.class);
            if (manager == null) throw new IllegalStateException("Notification service unavailable");
            return manager;
        }
        private PendingIntent alarm(int flags) {
            return PendingIntent.getBroadcast(context, ALARM_REQUEST,
                    new Intent(context, ReminderReceiver.class).setAction(ACTION_ALARM)
                            .setPackage(context.getPackageName()), flags | PendingIntent.FLAG_IMMUTABLE);
        }
        @Override public boolean permissionGranted() {
            return Build.VERSION.SDK_INT < 33 || context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
                    == PackageManager.PERMISSION_GRANTED;
        }
        @Override public boolean appNotificationsEnabled() { return notifications().areNotificationsEnabled(); }
        @Override public boolean channelCreated() { return notifications().getNotificationChannel(CHANNEL_ID) != null; }
        @Override public boolean channelBlocked() {
            NotificationChannel channel = notifications().getNotificationChannel(CHANNEL_ID);
            return channel != null && channel.getImportance() == NotificationManager.IMPORTANCE_NONE;
        }
        @Override public void ensureChannel() {
            NotificationChannel channel = new NotificationChannel(CHANNEL_ID, "本地每日工作提醒",
                    NotificationManager.IMPORTANCE_DEFAULT);
            channel.setDescription("仅用户主动启用的每日通用提醒，不含工作正文。");
            channel.setLockscreenVisibility(Notification.VISIBILITY_PRIVATE);
            notifications().createNotificationChannel(channel);
        }
        @Override public void schedule(long atMillis) {
            AlarmManager manager = context.getSystemService(AlarmManager.class);
            if (manager == null) throw new IllegalStateException("Alarm service unavailable");
            manager.setInexactRepeating(AlarmManager.RTC_WAKEUP, atMillis,
                    AlarmManager.INTERVAL_DAY, alarm(PendingIntent.FLAG_UPDATE_CURRENT));
        }
        @Override public boolean snooze(String day,long at){
            AlarmManager alarms=context.getSystemService(AlarmManager.class);if(alarms==null)return false;
            try{alarms.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP,at,action(context,SNOOZED,day));return true;}
            catch(RuntimeException failure){return false;}
        }
        @Override public void cancelAlarm() {
            PendingIntent intent = alarm(PendingIntent.FLAG_NO_CREATE);
            if (intent == null) return;
            try {
                AlarmManager manager = context.getSystemService(AlarmManager.class);
                if (manager == null) throw new IllegalStateException("Alarm service unavailable");
                manager.cancel(intent);
            } finally { intent.cancel(); }
        }
        @Override public void cancelNotification() { notifications().cancel(NOTIFICATION_ID); }
        @Override public void postNotification() { notifications().notify(NOTIFICATION_ID, createNotification(context)); }
    }
}
