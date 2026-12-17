package com.pocketguard.app;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.Bundle;

/**
 * External automation broadcast receiver (e.g. Tasker, MacroDroid, or ADB shell commands).
 * Supports optional token verification via GuardPrefs.
 */
public class ControlReceiver extends BroadcastReceiver {

    public static final String ACTION_ENABLE_KEEP_ALIVE = "com.pocketguard.app.action.ENABLE_KEEP_ALIVE";
    public static final String ACTION_DISABLE_KEEP_ALIVE = "com.pocketguard.app.action.DISABLE_KEEP_ALIVE";
    public static final String ACTION_SLEEP_NOW = "com.pocketguard.app.action.SLEEP_NOW";
    public static final String ACTION_TRIGGER_L3_SLEEP = "com.pocketguard.app.action.TRIGGER_L3_SLEEP";
    public static final String ACTION_SHOW_MASK = "com.pocketguard.app.action.SHOW_MASK";
    public static final String ACTION_ENGAGE_PERSISTENT_MASK = "com.pocketguard.app.action.ENGAGE_PERSISTENT_MASK";
    public static final String ACTION_HIDE_MASK = "com.pocketguard.app.action.HIDE_MASK";
    public static final String ACTION_TEMP_SUSPEND_GUARD = "com.pocketguard.app.action.TEMP_SUSPEND_GUARD";
    public static final String ACTION_LOCK_NOW = "com.pocketguard.app.action.LOCK_NOW";
    public static final String ACTION_SELF_CHECK_NOW = "com.pocketguard.app.action.SELF_CHECK_NOW";

    public static final String EXTRA_TIMEOUT_MS = "timeoutMs";
    public static final String EXTRA_TOKEN = "token";
    public static final long DEFAULT_SUSPEND_TIMEOUT_MS = 15_000L;

    @Override
    public void onReceive(Context context, Intent intent) {
        if (intent == null || intent.getAction() == null) return;

        String requiredToken = GuardPrefs.getControlToken(context);
        if (!requiredToken.isEmpty()) {
            String supplied = intent.getStringExtra(EXTRA_TOKEN);
            if (!requiredToken.equals(supplied)) {
                GuardPrefs.appendLogRes(context, R.string.log_ctrl_unauthorized_fmt, intent.getAction());
                return;
            }
        }

        String action = intent.getAction();
        switch (action) {
            case ACTION_ENABLE_KEEP_ALIVE:
                GuardPrefs.appendLogRes(context, R.string.log_ctrl_enable_keep_alive);
                PocketGuardService.startAction(context, PocketGuardService.ACTION_START_KEEP_ALIVE);
                break;
            case ACTION_DISABLE_KEEP_ALIVE:
                GuardPrefs.appendLogRes(context, R.string.log_ctrl_disable_keep_alive);
                PocketGuardService.startAction(context, PocketGuardService.ACTION_STOP_KEEP_ALIVE);
                break;
            case ACTION_SLEEP_NOW:
            case ACTION_TRIGGER_L3_SLEEP:
                GuardPrefs.appendLogRes(context, R.string.log_ctrl_sleep_now);
                PocketGuardService.startAction(context, PocketGuardService.ACTION_SLEEP_NOW);
                break;
            case ACTION_SHOW_MASK:
            case ACTION_ENGAGE_PERSISTENT_MASK:
                GuardPrefs.appendLogRes(context, R.string.log_ctrl_show_mask);
                PocketGuardService.startAction(context, PocketGuardService.ACTION_SHOW_PERSISTENT_MASK);
                break;
            case ACTION_HIDE_MASK:
                GuardPrefs.appendLogRes(context, R.string.log_ctrl_hide_mask);
                PocketGuardService.startAction(context, PocketGuardService.ACTION_HIDE_MASK);
                break;
            case ACTION_TEMP_SUSPEND_GUARD:
                long timeoutMs = readTimeoutMs(intent);
                GuardPrefs.appendLogRes(context, R.string.log_ctrl_temp_suspend_fmt, timeoutMs);
                PocketGuardService.startTempSuspendGuard(context, timeoutMs);
                break;
            case ACTION_LOCK_NOW:
                GuardPrefs.appendLogRes(context, R.string.log_ctrl_lock_now);
                PocketGuardService.startAction(context, PocketGuardService.ACTION_LOCK_NOW);
                break;
            case ACTION_SELF_CHECK_NOW:
                GuardPrefs.appendLogRes(context, R.string.log_ctrl_self_check);
                PocketGuardService.startAction(context, PocketGuardService.ACTION_SELF_CHECK_NOW);
                break;
            default:
                break;
        }
    }

    @SuppressWarnings("deprecation")
    private static long readTimeoutMs(Intent intent) {
        Bundle extras = intent.getExtras();
        if (extras != null && extras.containsKey(EXTRA_TIMEOUT_MS)) {
            Object raw = extras.get(EXTRA_TIMEOUT_MS);
            if (raw instanceof Number) {
                return clampTimeout(((Number) raw).longValue());
            }
            if (raw instanceof String) {
                try {
                    return clampTimeout(Long.parseLong(((String) raw).trim()));
                } catch (NumberFormatException ignored) {
                }
            }
        }
        return DEFAULT_SUSPEND_TIMEOUT_MS;
    }

    private static long clampTimeout(long ms) {
        return Math.max(1_000L, Math.min(120_000L, ms));
    }
}
