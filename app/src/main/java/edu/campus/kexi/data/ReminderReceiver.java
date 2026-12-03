package edu.campus.kexi.data;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

public final class ReminderReceiver extends BroadcastReceiver {
    @Override public void onReceive(Context context, Intent intent) {
        if (!FocusReminders.ACTION.equals(intent.getAction())) return;
        new FocusController(context, new AppPrefs(context)).onReminder(
                intent.getStringExtra(FocusReminders.KIND),
                intent.getLongExtra(FocusReminders.SESSION, -1L),
                intent.getLongExtra(FocusReminders.OCCURRENCE, -1L));
    }
}
