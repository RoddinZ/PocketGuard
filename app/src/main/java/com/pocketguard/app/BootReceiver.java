package com.pocketguard.app;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/**
 * Heals any stuck 10s transition timeout after reboot/package update and restores Keep-Alive service.
 */
public class BootReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context context, Intent intent) {
        if (intent == null) return;
        String action = intent.getAction();
        if (!Intent.ACTION_BOOT_COMPLETED.equals(action)
                && !Intent.ACTION_MY_PACKAGE_REPLACED.equals(action)) {
            return;
        }
        SystemSettingsHelper.healIfStuckAtTransition(context);
        if (GuardPrefs.isKeepAliveEnabled(context)) {
            GuardPrefs.appendLogRes(context, R.string.log_boot_restore_keep_alive_fmt, action);
            PocketGuardService.startAction(context, PocketGuardService.ACTION_START_KEEP_ALIVE);
        } else if (GuardPrefs.isAnySubsystemEnabled(context)) {
            GuardPrefs.appendLogRes(context, R.string.log_boot_restore_guard_fmt, action);
            PocketGuardService.startAction(context, PocketGuardService.ACTION_SYNC_STATE);
        }
        PocketGuardWidgetProvider.updateAllWidgets(context);
    }
}
