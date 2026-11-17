package xyz.haoduoyu.personal.modules;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/** Respects the local opt-in only. It never fetches reminders or starts an activity. */
public final class ReminderBootReceiver extends BroadcastReceiver {
    @Override public void onReceive(Context context, Intent intent) {
        if (context == null || intent == null) return;
        String action = intent.getAction();
        if (Intent.ACTION_BOOT_COMPLETED.equals(action) || Intent.ACTION_MY_PACKAGE_REPLACED.equals(action)
                || Intent.ACTION_TIME_CHANGED.equals(action) || Intent.ACTION_TIMEZONE_CHANGED.equals(action)) {
            new ReminderNotifications(context).reschedule();
        }
    }
}
