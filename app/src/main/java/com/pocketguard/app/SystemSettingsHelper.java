package com.pocketguard.app;

import android.Manifest;
import android.app.admin.DevicePolicyManager;
import android.content.ComponentName;
import android.content.ContentResolver;
import android.content.Context;
import android.content.pm.PackageManager;
import android.os.PowerManager;
import android.provider.Settings;
import android.text.TextUtils;

/**
 * Encapsulates system setting reads/writes (via WRITE_SECURE_SETTINGS) and permission checks.
 * Never modifies power_button_instantly_locks.
 */
public final class SystemSettingsHelper {

    public static final String KEY_LOCK_AFTER_TIMEOUT = "lock_screen_lock_after_timeout";
    public static final String KEY_LOCATION_MODE = "location_mode";

    private SystemSettingsHelper() {}

    public static boolean hasWriteSecureSettings(Context ctx) {
        return ctx.checkSelfPermission(Manifest.permission.WRITE_SECURE_SETTINGS)
                == PackageManager.PERMISSION_GRANTED;
    }

    public static boolean canDrawOverlays(Context ctx) {
        return Settings.canDrawOverlays(ctx);
    }

    public static boolean isIgnoringBatteryOptimizations(Context ctx) {
        PowerManager pm = ctx.getSystemService(PowerManager.class);
        return pm != null && pm.isIgnoringBatteryOptimizations(ctx.getPackageName());
    }

    public static boolean isAccessibilityEnabled(Context ctx) {
        int enabled = Settings.Secure.getInt(
                ctx.getContentResolver(), Settings.Secure.ACCESSIBILITY_ENABLED, 0);
        if (enabled != 1) return false;
        String services = Settings.Secure.getString(
                ctx.getContentResolver(), Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES);
        if (TextUtils.isEmpty(services)) return false;
        String target = new ComponentName(ctx, VolumeKeyAccessibilityService.class).flattenToString();
        String shortTarget = ctx.getPackageName() + "/." + VolumeKeyAccessibilityService.class.getSimpleName();
        for (String item : services.split(":")) {
            String trimmed = item.trim();
            if (target.equalsIgnoreCase(trimmed) || shortTarget.equalsIgnoreCase(trimmed)) {
                return true;
            }
        }
        return false;
    }

    public static boolean isDeviceAdminActive(Context ctx) {
        DevicePolicyManager dpm = ctx.getSystemService(DevicePolicyManager.class);
        if (dpm == null) return false;
        return dpm.isAdminActive(new ComponentName(ctx, PocketDeviceAdminReceiver.class));
    }

    public static int getScreenOffTimeout(Context ctx) {
        return Settings.System.getInt(
                ctx.getContentResolver(), Settings.System.SCREEN_OFF_TIMEOUT, -1);
    }

    public static boolean setScreenOffTimeout(Context ctx, int timeoutMs) {
        try {
            return Settings.System.putInt(
                    ctx.getContentResolver(), Settings.System.SCREEN_OFF_TIMEOUT, timeoutMs);
        } catch (SecurityException e) {
            GuardPrefs.appendLogRes(ctx, R.string.log_settings_write_timeout_fail_fmt, e.getMessage());
            return false;
        }
    }

    public static int getLockAfterTimeout(Context ctx) {
        return Settings.Secure.getInt(ctx.getContentResolver(), KEY_LOCK_AFTER_TIMEOUT, -1);
    }

    public static boolean setLockAfterTimeout(Context ctx, int timeoutMs) {
        try {
            return Settings.Secure.putInt(ctx.getContentResolver(), KEY_LOCK_AFTER_TIMEOUT, timeoutMs);
        } catch (SecurityException e) {
            GuardPrefs.appendLogRes(ctx, R.string.log_settings_write_lock_after_fail_fmt, e.getMessage());
            return false;
        }
    }

    public static int getStayOnWhilePluggedIn(Context ctx) {
        return Settings.Global.getInt(
                ctx.getContentResolver(), Settings.Global.STAY_ON_WHILE_PLUGGED_IN, 0);
    }

    public static int getLocationMode(Context ctx) {
        return Settings.Secure.getInt(ctx.getContentResolver(), KEY_LOCATION_MODE, 0);
    }

    @SuppressWarnings("deprecation")
    public static boolean tryEnableLocationMode(Context ctx) {
        try {
            ContentResolver cr = ctx.getContentResolver();
            Settings.Secure.putInt(cr, KEY_LOCATION_MODE, Settings.Secure.LOCATION_MODE_HIGH_ACCURACY);
            return getLocationMode(ctx) != 0;
        } catch (Exception e) {
            GuardPrefs.appendLogRes(ctx, R.string.log_settings_location_fail_fmt, e.getMessage());
            return false;
        }
    }

    public static boolean applyKeepAliveNormalSettings(Context ctx) {
        GuardPrefs.setPendingTimeoutRestore(ctx, false);
        int activeMs = GuardPrefs.getActiveScreenTimeoutMs(ctx);
        int lockAfterMs = GuardPrefs.getLockAfterTimeoutMs(ctx);
        boolean ok1 = setLockAfterTimeout(ctx, lockAfterMs);
        boolean ok2 = setScreenOffTimeout(ctx, activeMs);
        return ok1 && ok2;
    }

    public static boolean applyTransition10sSettings(Context ctx) {
        GuardPrefs.setPendingTimeoutRestore(ctx, true);
        int lockAfterMs = GuardPrefs.getLockAfterTimeoutMs(ctx);
        boolean ok1 = setLockAfterTimeout(ctx, lockAfterMs);
        boolean ok2 = setScreenOffTimeout(ctx, GuardPrefs.DEFAULT_TRANSITION_TIMEOUT_MS);
        return ok1 && ok2;
    }

    public static boolean restoreActiveTimeoutOnly(Context ctx) {
        GuardPrefs.setPendingTimeoutRestore(ctx, false);
        int activeMs = GuardPrefs.getActiveScreenTimeoutMs(ctx);
        return setScreenOffTimeout(ctx, activeMs);
    }

    public static boolean restoreStandardSettings(Context ctx) {
        GuardPrefs.setPendingTimeoutRestore(ctx, false);
        int baseMs = GuardPrefs.getBaselineScreenTimeoutMs(ctx);
        boolean ok1 = setLockAfterTimeout(ctx, 0);
        boolean ok2 = setScreenOffTimeout(ctx, baseMs);
        return ok1 && ok2;
    }

    /**
     * Self-heals if the device rebooted or restarted while stuck at the 10s transition timeout.
     */
    public static void healIfStuckAtTransition(Context ctx) {
        if (!hasWriteSecureSettings(ctx)) return;
        boolean pending = GuardPrefs.isPendingTimeoutRestore(ctx);
        int curTimeout = getScreenOffTimeout(ctx);
        if (pending || (curTimeout > 0 && curTimeout <= GuardPrefs.DEFAULT_TRANSITION_TIMEOUT_MS)) {
            if (GuardPrefs.isKeepAliveEnabled(ctx)) {
                applyKeepAliveNormalSettings(ctx);
                GuardPrefs.appendLogRes(ctx, R.string.log_heal_keep_alive_fmt,
                        GuardPrefs.getActiveScreenTimeoutMs(ctx) / 1000);
            } else {
                restoreStandardSettings(ctx);
                GuardPrefs.appendLogRes(ctx, R.string.log_heal_baseline_fmt,
                        GuardPrefs.getBaselineScreenTimeoutMs(ctx) / 1000);
            }
        }
    }
}
