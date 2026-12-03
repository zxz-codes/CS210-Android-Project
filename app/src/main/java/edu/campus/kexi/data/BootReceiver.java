package edu.campus.kexi.data;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.SystemClock;

public final class BootReceiver extends BroadcastReceiver {
    @Override public void onReceive(Context context, Intent intent) {
        if (!Intent.ACTION_BOOT_COMPLETED.equals(intent.getAction())) return;
        int boot = AppPrefs.bootCount(context);
        long elapsed = SystemClock.elapsedRealtime();
        try (Repository real = new Repository(context, false);
             Repository demo = new Repository(context, true)) {
            FocusController.restore(real, boot, elapsed);
            FocusController.restore(demo, boot, elapsed);
        }
        AppPrefs prefs = new AppPrefs(context);
        new FocusController(context, prefs).refreshReminders();
    }
}
