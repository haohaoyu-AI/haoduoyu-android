package xyz.haoduoyu.personal.modules;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/** Explicit, non-exported alarm target; delivery never accesses the network. */
public final class ReminderReceiver extends BroadcastReceiver {
    @Override public void onReceive(Context context, Intent intent) {
        if (context != null && intent != null && ReminderNotifications.ACTION_ALARM.equals(intent.getAction())) {
            new ReminderNotifications(context).onAlarm();
        } else if(context!=null && intent!=null)ReminderNotifications.handleAction(context,intent);
    }
}
