package xyz.haoduoyu.personal.modules;

import android.app.Notification;
import android.content.Context;
import android.content.Intent;

import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.Shadows;
import org.robolectric.annotation.Config;

import java.time.Instant;
import java.util.HashMap;
import java.util.Map;
import java.util.TimeZone;

import static org.junit.Assert.*;

/** Synthetic preferences/platform only; never changes a real device or requests the network. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 28)
public final class ReminderNotificationsTest {
    private Context context;
    private FakePlatform platform;
    private long now;
    private ReminderNotifications notifications;

    @Before public void prepare() {
        context = RuntimeEnvironment.getApplication();
        assertTrue(context.getSharedPreferences(ReminderNotifications.PREFERENCES, Context.MODE_PRIVATE)
                .edit().clear().commit());
        platform = new FakePlatform();
        now = millis("2026-11-04T00:30:00Z");
        notifications = new ReminderNotifications(context, platform, () -> now);
    }

    @Test public void nextBeijingTimeUsesStrictFutureOccurrence() {
        assertEquals(millis("2026-11-04T01:00:00Z"),
                ReminderNotifications.nextTriggerMillis(millis("2026-11-04T00:59:59Z"), 9, 0));
        assertEquals(millis("2026-11-05T01:00:00Z"),
                ReminderNotifications.nextTriggerMillis(millis("2026-11-04T01:00:00Z"), 9, 0));
        assertEquals(millis("2027-01-01T16:00:00Z"),
                ReminderNotifications.nextTriggerMillis(millis("2026-12-31T16:01:00Z"), 0, 0));
        assertEquals("09:05", ReminderNotifications.formatTime(9, 5));
    }

    @Test public void changingTheDeviceTimezoneCannotChangeBeijingAlarm() {
        TimeZone previous = TimeZone.getDefault();
        try {
            TimeZone.setDefault(TimeZone.getTimeZone("America/Los_Angeles"));
            long first = ReminderNotifications.nextTriggerMillis(now, 9, 15);
            TimeZone.setDefault(TimeZone.getTimeZone("Pacific/Auckland"));
            assertEquals(first, ReminderNotifications.nextTriggerMillis(now, 9, 15));
        } finally { TimeZone.setDefault(previous); }
    }

    @Test(expected = IllegalArgumentException.class)
    public void invalidTimeCannotBeScheduled() { ReminderNotifications.nextTriggerMillis(now, 24, 0); }

    @Test public void defaultIsOffAndReadingDoesNotCreateAChannelOrAlarm() {
        ReminderNotifications.State state = notifications.state();
        assertFalse(state.requested);
        assertFalse(state.enabled);
        assertFalse(state.channelCreated);
        assertEquals(0, platform.channelCreations);
        assertEquals(0, platform.schedules);
    }

    @Test public void explicitEnableCreatesChannelAndSchedulesBeijingTime() {
        ReminderNotifications.Result result = notifications.enable(9, 5);
        assertTrue(result.success);
        assertTrue(result.state.enabled);
        assertTrue(result.state.requested);
        assertTrue(result.state.channelCreated);
        assertEquals(1, platform.channelCreations);
        assertEquals(1, platform.schedules);
        assertEquals(millis("2026-11-04T01:05:00Z"), platform.scheduledAt);
        assertTrue(result.message.contains("北京时间 09:05"));
        assertTrue(result.message.contains("可能延迟"));
    }

    @Test public void permissionDenialCannotCreateChannelScheduleOrPost() {
        platform.permission = false;
        ReminderNotifications.Result result = notifications.enable(9, 0);
        assertFalse(result.success);
        assertFalse(result.state.enabled);
        assertEquals(0, platform.channelCreations);
        assertEquals(0, platform.schedules);
        notifications.onAlarm();
        assertEquals(0, platform.posts);
        assertEquals(0, platform.schedules);
    }

    @Test public void disabledAppNotificationsCannotBeCalledEnabled() {
        platform.appAllowed = false;
        assertFalse(notifications.enable(9, 0).success);
        assertFalse(notifications.state().enabled);
        assertEquals(0, platform.schedules);
    }

    @Test public void userBlockedChannelIsNeverRecreatedToBypassChoice() {
        platform.created = true;
        platform.blocked = true;
        ReminderNotifications.Result result = notifications.enable(9, 0);
        assertFalse(result.success);
        assertTrue(result.state.channelBlocked);
        assertFalse(result.state.enabled);
        assertEquals(0, platform.channelCreations);
        assertEquals(0, platform.schedules);
    }

    @Test public void unavailableSystemStateDoesNotSchedule() {
        platform.statusFailure = true;
        ReminderNotifications.Result result = notifications.enable(9, 0);
        assertFalse(result.success);
        assertFalse(result.state.statusAvailable);
        assertFalse(result.state.enabled);
        assertEquals(0, platform.schedules);
    }

    @Test public void failedAlarmSchedulingCannotBeShownAsEnabled() {
        platform.scheduleFailure = true;
        ReminderNotifications.Result result = notifications.enable(9, 0);
        assertFalse(result.success);
        assertFalse(result.state.scheduled);
        assertFalse(result.state.enabled);
        assertTrue(result.message.contains("未能安排"));
        notifications.onAlarm();
        assertEquals(0, platform.posts);
    }

    @Test public void disablePersistsOptOutEvenIfSystemCancellationFails() {
        assertTrue(notifications.enable(9, 0).success);
        platform.cancelFailure = true;
        ReminderNotifications.Result result = notifications.disable();
        assertFalse(result.success);
        assertFalse(result.state.requested);
        assertFalse(result.state.enabled);
        assertTrue(result.state.cancelUnconfirmed);
        assertTrue(result.message.contains("取消未确认"));
        now = millis("2026-11-05T10:00:00Z");
        notifications.onAlarm();
        assertEquals(0, platform.posts);
        platform.cancelFailure = false;
        assertTrue(notifications.disable().success);
        assertFalse(notifications.state().cancelUnconfirmed);
    }

    @Test public void revokedPermissionStopsAnExistingOptInWithoutSelfEnabling() {
        ReminderNotifications.Result enabled = notifications.enable(9, 0);
        platform.permission = false;
        now = enabled.state.nextTriggerAt + 1;
        assertFalse(notifications.state().enabled);
        notifications.onAlarm();
        assertEquals(0, platform.posts);
        assertFalse(notifications.state().scheduled);
        platform.permission = true;
        assertFalse(notifications.state().enabled);
        assertEquals(1, platform.schedules);
    }

    @Test public void bootOrTimeRescheduleRestoresOnlyAnExistingUserOptIn() {
        assertTrue(notifications.reschedule().success);
        assertEquals(0, platform.schedules);
        assertTrue(notifications.enable(16, 25).success);
        now = millis("2026-11-06T12:00:00Z");
        ReminderNotifications recreated = new ReminderNotifications(context, platform, () -> now);
        assertTrue(recreated.reschedule().success);
        assertEquals(2, platform.schedules);
        assertEquals(ReminderNotifications.nextTriggerMillis(now, 16, 25), platform.scheduledAt);
    }

    @Test public void aDueAlarmPostsOnceAndAnOldOrDuplicateBroadcastCannotPostAgain() {
        ReminderNotifications.Result enabled = notifications.enable(9, 0);
        notifications.onAlarm();
        assertEquals(0, platform.posts);
        now = enabled.state.nextTriggerAt + 120000;
        notifications.onAlarm();
        assertEquals(1, platform.posts);
        assertTrue(notifications.state().nextTriggerAt > now);
        notifications.onAlarm();
        assertEquals(1, platform.posts);
        assertEquals(1, platform.schedules); // The existing OS inexact repeating alarm is retained.
    }

    @Test public void notificationDeliveryFailurePausesInsteadOfClaimingSuccess() {
        ReminderNotifications.Result enabled = notifications.enable(9, 0);
        platform.postFailure = true;
        now = enabled.state.nextTriggerAt + 1;
        notifications.onAlarm();
        assertFalse(notifications.state().enabled);
        assertFalse(notifications.state().scheduled);
        assertTrue(notifications.state().message.contains("未能显示"));
    }

    @Test public void notificationIsPrivateGenericAndAlwaysOpensBeijingToday() {
        Notification notification = ReminderNotifications.createNotification(context);
        assertEquals(2,notification.actions.length);assertEquals("完成",notification.actions[0].title);
        assertTrue(notification.actions[1].title.toString().contains("15"));assertNotNull(notification.publicVersion);
        assertEquals("解锁后查看",notification.publicVersion.extras.getCharSequence(Notification.EXTRA_TEXT));
        assertEquals(Notification.VISIBILITY_PRIVATE, notification.visibility);
        assertEquals("好多鱼 · 今日提醒", notification.extras.getCharSequence(Notification.EXTRA_TITLE).toString());
        assertEquals("打开应用查看今天的工作提醒。", notification.extras.getCharSequence(Notification.EXTRA_TEXT).toString());
        Intent open = Shadows.shadowOf(notification.contentIntent).getSavedIntent();
        assertEquals(NativeAiDailyActivity.class.getName(), open.getComponent().getClassName());
        assertTrue(open.getBooleanExtra(ReminderNotifications.EXTRA_OPEN_TODAY, false));
        assertTrue((open.getFlags() & Intent.FLAG_ACTIVITY_CLEAR_TOP) != 0);
        assertTrue((open.getFlags() & Intent.FLAG_ACTIVITY_SINGLE_TOP) != 0);
    }

    @Test public void receiversIgnoreUnknownActionsAndCannotOptInWhenDisabled() {
        Map<String, ?> initial = new HashMap<>(context.getSharedPreferences(
                ReminderNotifications.PREFERENCES, Context.MODE_PRIVATE).getAll());
        new ReminderReceiver().onReceive(context, new Intent("unexpected"));
        new ReminderBootReceiver().onReceive(context, new Intent("unexpected"));
        assertEquals(initial, context.getSharedPreferences(ReminderNotifications.PREFERENCES, Context.MODE_PRIVATE).getAll());
        new ReminderBootReceiver().onReceive(context, new Intent(Intent.ACTION_BOOT_COMPLETED));
        new ReminderReceiver().onReceive(context, new Intent(ReminderNotifications.ACTION_ALARM));
        assertFalse(new ReminderNotifications(context).state().requested);
        assertFalse(new ReminderNotifications(context).state().enabled);
    }

    private static long millis(String instant) { return Instant.parse(instant).toEpochMilli(); }

    @Test public void snoozeAndCompletionAreDayBoundIdempotentAndPrivate(){
        assertTrue(notifications.enable(9,0).success);String day=RemindersReader.today(now);
        notifications.performAction(day,ReminderNotifications.DONE,true);assertFalse(notifications.done(day));
        long daily=platform.scheduledAt;
        notifications.performAction(day,ReminderNotifications.LATER,false);assertEquals(now+900000L,platform.snoozedAt);
        notifications.performAction(day,ReminderNotifications.SNOOZED,false);assertEquals(0,platform.posts);
        now=platform.snoozedAt;notifications.performAction(day,ReminderNotifications.SNOOZED,false);
        notifications.performAction(day,ReminderNotifications.SNOOZED,false);assertEquals(1,platform.posts);
        notifications.performAction(day,ReminderNotifications.DONE,false);assertTrue(notifications.done(day));
        notifications.performAction(day,ReminderNotifications.LATER,false);assertEquals(daily,platform.scheduledAt);
        now+=86400000;assertFalse(notifications.done(RemindersReader.today(now)));
    }
    private static final class FakePlatform implements ReminderNotifications.Platform {
        long snoozedAt;
        @Override public boolean snooze(String day,long at){snoozedAt=at;return true;}
        boolean permission = true, appAllowed = true, created, blocked;
        boolean statusFailure, scheduleFailure, cancelFailure, postFailure;
        int channelCreations, schedules, cancellations, posts;
        long scheduledAt;
        @Override public boolean permissionGranted() { return permission; }
        @Override public boolean appNotificationsEnabled() { return appAllowed; }
        @Override public boolean channelCreated() { return created; }
        @Override public boolean channelBlocked() {
            if (statusFailure) throw new IllegalStateException("Synthetic unavailable service");
            return blocked;
        }
        @Override public void ensureChannel() { channelCreations++; created = true; }
        @Override public void schedule(long atMillis) {
            schedules++;
            if (scheduleFailure) throw new SecurityException("Synthetic scheduling refusal");
            scheduledAt = atMillis;
        }
        @Override public void cancelAlarm() {
            cancellations++;
            if (cancelFailure) throw new IllegalStateException("Synthetic cancellation failure");
        }
        @Override public void cancelNotification() { }
        @Override public void postNotification() {
            if (postFailure) throw new SecurityException("Synthetic revoked permission");
            posts++;
        }
    }
}
