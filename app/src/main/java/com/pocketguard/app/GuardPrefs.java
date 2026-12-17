package com.pocketguard.app;

import android.content.Context;
import android.content.SharedPreferences;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/**
 * SharedPreferences store for PocketGuard configuration, recovery flags, and ring-buffer logs.
 */
public final class GuardPrefs {
    private static final String PREF_NAME = "pocket_guard_prefs";
    private static final int MAX_LOG_CHARS = 8000;

    public static final int DEFAULT_ACTIVE_SCREEN_TIMEOUT_MS = 600_000;      // 10 min
    public static final int DEFAULT_LOCK_AFTER_TIMEOUT_MS = 7_200_000;      // 2 hours
    public static final int DEFAULT_TRANSITION_TIMEOUT_MS = 10_000;         // 10 sec
    public static final int DEFAULT_BASELINE_SCREEN_TIMEOUT_MS = 1_800_000; // 30 min
    public static final int DEFAULT_DOUBLE_PRESS_MS = 350;
    public static final int DEFAULT_ESCALATION_MS = 15_000;
    public static final int DEFAULT_BT_LOCK_DELAY_SEC = 30;
    public static final int DEFAULT_SELF_GUARD_INTERVAL_SEC = 1200;
    public static final String DEFAULT_NAV_WHITELIST =
            "com.google.android.apps.maps,com.autonavi.minimap,com.baidu.BaiduMap";

    public static final int SHORTCUT_DOUBLE_VOL_DOWN = 0;
    public static final int SHORTCUT_VOL_COMBO = 1;
    public static final int SHORTCUT_DISABLED = 2;

    private static final String KEY_KEEP_ALIVE_ENABLED = "keep_alive_enabled";
    private static final String KEY_PENDING_RESTORE = "pending_timeout_restore";
    private static final String KEY_ACTIVE_TIMEOUT_MS = "active_screen_timeout_ms";
    private static final String KEY_LOCK_AFTER_MS = "lock_after_timeout_ms";
    private static final String KEY_BASELINE_TIMEOUT_MS = "baseline_screen_timeout_ms";
    private static final String KEY_DOUBLE_PRESS_MS = "double_press_window_ms";
    private static final String KEY_SHORTCUT_MODE = "shortcut_mode";
    private static final String KEY_POCKET_NAV_SHIELD = "pocket_nav_shield";
    private static final String KEY_POCKET_WAKE_SHIELD = "pocket_wake_shield";
    private static final String KEY_AUTO_LOCATION = "auto_location_on_enable";
    private static final String KEY_BT_DISCONNECT_LOCK = "bt_disconnect_lock";
    private static final String KEY_BT_LOCK_DELAY_SEC = "bt_lock_delay_sec";
    private static final String KEY_NAV_WHITELIST = "nav_whitelist_csv";
    private static final String KEY_CONTROL_TOKEN = "control_token";
    private static final String KEY_LAST_STATUS = "last_status";
    private static final String KEY_LOGS = "logs";

    // Self-accessibility guardian keys
    private static final String KEY_SELF_GUARD_ENABLED = "self_guard_enabled";
    private static final String KEY_SELF_GUARD_INTERVAL_SEC = "self_guard_interval_sec";
    private static final String KEY_GUARD_LAST_SUMMARY = "guard_last_summary";

    private static final Object LOG_LOCK = new Object();

    private GuardPrefs() {}

    public static SharedPreferences prefs(Context ctx) {
        return ctx.getApplicationContext().getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE);
    }

    public static boolean isKeepAliveEnabled(Context ctx) {
        return prefs(ctx).getBoolean(KEY_KEEP_ALIVE_ENABLED, false);
    }

    public static void setKeepAliveEnabled(Context ctx, boolean enabled) {
        prefs(ctx).edit().putBoolean(KEY_KEEP_ALIVE_ENABLED, enabled).apply();
    }

    public static boolean isPendingTimeoutRestore(Context ctx) {
        return prefs(ctx).getBoolean(KEY_PENDING_RESTORE, false);
    }

    public static void setPendingTimeoutRestore(Context ctx, boolean pending) {
        // Use commit() so a sudden reboot never loses the self-heal flag.
        prefs(ctx).edit().putBoolean(KEY_PENDING_RESTORE, pending).commit();
    }

    public static int getActiveScreenTimeoutMs(Context ctx) {
        return Math.max(10_000, prefs(ctx).getInt(KEY_ACTIVE_TIMEOUT_MS, DEFAULT_ACTIVE_SCREEN_TIMEOUT_MS));
    }

    public static int getLockAfterTimeoutMs(Context ctx) {
        return Math.max(0, prefs(ctx).getInt(KEY_LOCK_AFTER_MS, DEFAULT_LOCK_AFTER_TIMEOUT_MS));
    }

    public static int getBaselineScreenTimeoutMs(Context ctx) {
        return Math.max(10_000, prefs(ctx).getInt(KEY_BASELINE_TIMEOUT_MS, DEFAULT_BASELINE_SCREEN_TIMEOUT_MS));
    }

    public static int getDoublePressWindowMs(Context ctx) {
        int v = prefs(ctx).getInt(KEY_DOUBLE_PRESS_MS, DEFAULT_DOUBLE_PRESS_MS);
        return Math.max(180, Math.min(600, v));
    }

    public static int getShortcutMode(Context ctx) {
        return prefs(ctx).getInt(KEY_SHORTCUT_MODE, SHORTCUT_DOUBLE_VOL_DOWN);
    }

    public static boolean isPocketNavShieldEnabled(Context ctx) {
        return prefs(ctx).getBoolean(KEY_POCKET_NAV_SHIELD, true);
    }

    public static boolean isPocketWakeShieldEnabled(Context ctx) {
        return prefs(ctx).getBoolean(KEY_POCKET_WAKE_SHIELD, false);
    }

    public static boolean isAutoLocationOnEnable(Context ctx) {
        return prefs(ctx).getBoolean(KEY_AUTO_LOCATION, false);
    }

    public static boolean isBtDisconnectLockEnabled(Context ctx) {
        return prefs(ctx).getBoolean(KEY_BT_DISCONNECT_LOCK, false);
    }

    public static int getBtLockDelaySec(Context ctx) {
        return Math.max(5, prefs(ctx).getInt(KEY_BT_LOCK_DELAY_SEC, DEFAULT_BT_LOCK_DELAY_SEC));
    }

    public static String getNavWhitelistCsv(Context ctx) {
        String val = prefs(ctx).getString(KEY_NAV_WHITELIST, DEFAULT_NAV_WHITELIST);
        return val != null ? val : DEFAULT_NAV_WHITELIST;
    }

    public static boolean isNavPackage(Context ctx, String pkg) {
        if (pkg == null || pkg.isEmpty()) return false;
        String[] parts = getNavWhitelistCsv(ctx).split(",");
        for (String item : parts) {
            if (pkg.equals(item.trim())) return true;
        }
        return false;
    }

    public static boolean isSelfGuardEnabled(Context ctx) {
        return prefs(ctx).getBoolean(KEY_SELF_GUARD_ENABLED, true);
    }

    public static int getSelfGuardIntervalSec(Context ctx) {
        return Math.max(60, prefs(ctx).getInt(KEY_SELF_GUARD_INTERVAL_SEC, DEFAULT_SELF_GUARD_INTERVAL_SEC));
    }

    public static String getControlToken(Context ctx) {
        return prefs(ctx).getString(KEY_CONTROL_TOKEN, "");
    }

    public static void saveConfig(
            Context ctx,
            int activeTimeoutMs,
            int lockAfterTimeoutMs,
            int baselineTimeoutMs,
            int doublePressMs,
            int shortcutMode,
            boolean pocketNavShield,
            String navWhitelistCsv,
            boolean pocketWakeShield,
            boolean autoLocation,
            boolean btDisconnectLock,
            int btLockDelaySec,
            boolean selfGuardEnabled,
            int selfGuardIntervalSec,
            String controlToken
    ) {
        String cleanNav = navWhitelistCsv != null ? navWhitelistCsv.trim() : "";
        String cleanToken = controlToken != null ? controlToken.trim() : "";
        prefs(ctx).edit()
                .putInt(KEY_ACTIVE_TIMEOUT_MS, Math.max(10_000, activeTimeoutMs))
                .putInt(KEY_LOCK_AFTER_MS, Math.max(0, lockAfterTimeoutMs))
                .putInt(KEY_BASELINE_TIMEOUT_MS, Math.max(10_000, baselineTimeoutMs))
                .putInt(KEY_DOUBLE_PRESS_MS, Math.max(180, Math.min(600, doublePressMs)))
                .putInt(KEY_SHORTCUT_MODE, shortcutMode)
                .putBoolean(KEY_POCKET_NAV_SHIELD, pocketNavShield)
                .putString(KEY_NAV_WHITELIST, cleanNav)
                .putBoolean(KEY_POCKET_WAKE_SHIELD, pocketWakeShield)
                .putBoolean(KEY_AUTO_LOCATION, autoLocation)
                .putBoolean(KEY_BT_DISCONNECT_LOCK, btDisconnectLock)
                .putInt(KEY_BT_LOCK_DELAY_SEC, Math.max(5, btLockDelaySec))
                .putBoolean(KEY_SELF_GUARD_ENABLED, selfGuardEnabled)
                .putInt(KEY_SELF_GUARD_INTERVAL_SEC, Math.max(60, selfGuardIntervalSec))
                .putString(KEY_CONTROL_TOKEN, cleanToken)
                .apply();
    }

    public static String getLastStatus(Context ctx) {
        String val = prefs(ctx).getString(KEY_LAST_STATUS, "");
        return val.isEmpty() ? ctx.getString(R.string.status_idle) : val;
    }

    public static void setLastStatus(Context ctx, String status) {
        prefs(ctx).edit().putString(KEY_LAST_STATUS, status != null ? status : "").apply();
    }

    public static String getGuardLastSummary(Context ctx) {
        String val = prefs(ctx).getString(KEY_GUARD_LAST_SUMMARY, "");
        return val.isEmpty() ? ctx.getString(R.string.status_pending_check) : val;
    }

    public static void setGuardLastSummary(Context ctx, String summary) {
        prefs(ctx).edit().putString(KEY_GUARD_LAST_SUMMARY, summary != null ? summary : "").apply();
    }

    public static boolean isAnySubsystemEnabled(Context ctx) {
        return isKeepAliveEnabled(ctx) || isSelfGuardEnabled(ctx);
    }

    public static void appendLog(Context ctx, String line) {
        String entry = "[" + nowStr() + "] " + line;
        synchronized (LOG_LOCK) {
            String prev = prefs(ctx).getString(KEY_LOGS, "");
            String next = prev.isEmpty() ? entry : (entry + "\n" + prev);
            if (next.length() > MAX_LOG_CHARS) {
                next = next.substring(0, MAX_LOG_CHARS);
            }
            prefs(ctx).edit().putString(KEY_LOGS, next).apply();
        }
    }

    public static void appendLogRes(Context ctx, int resId, Object... args) {
        appendLog(ctx, ctx.getString(resId, args));
    }

    public static String getLogs(Context ctx) {
        return prefs(ctx).getString(KEY_LOGS, "");
    }

    public static void clearLogs(Context ctx) {
        synchronized (LOG_LOCK) {
            prefs(ctx).edit().putString(KEY_LOGS, "").apply();
        }
    }

    public static String nowStr() {
        return new SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(new Date());
    }
}
