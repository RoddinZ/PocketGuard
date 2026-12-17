package com.pocketguard.app;

import android.accessibilityservice.AccessibilityServiceInfo;
import android.content.ComponentName;
import android.content.ContentResolver;
import android.content.Context;
import android.content.pm.ResolveInfo;
import android.content.pm.ServiceInfo;
import android.os.SystemClock;
import android.provider.Settings;
import android.text.TextUtils;
import android.util.Log;
import android.view.accessibility.AccessibilityManager;

import java.util.ArrayList;
import java.util.List;

/**
 * Monitors PocketGuard's own VolumeKeyAccessibilityService health and safely revives it
 * via WRITE_SECURE_SETTINGS without clobbering any other enabled accessibility services.
 */
public final class SelfAccessibilityGuardian {

    private static final String TAG = "PocketGuardSelfGuard";
    private static final long REVIVE_COOLDOWN_MS = 120_000L;

    private static final Object REVIVE_LOCK = new Object();
    private static long lastSelfReviveElapsed = 0L;

    public static final class HealthSnapshot {
        public final boolean selfRequired;
        public final boolean selfBound;

        public HealthSnapshot(boolean selfRequired, boolean selfBound) {
            this.selfRequired = selfRequired;
            this.selfBound = selfBound;
        }

        public boolean hasActiveAlert() {
            return selfRequired && !selfBound;
        }

        public String toCompactNotificationSegment(Context ctx) {
            if (!selfRequired) {
                return ctx.getString(R.string.guard_compact_not_required);
            }
            return ctx.getString(selfBound ? R.string.guard_compact_ok : R.string.guard_compact_offline);
        }

        public String toDetailText(Context ctx) {
            String state = ctx.getString(selfBound ? R.string.guard_online : R.string.guard_offline);
            return ctx.getString(R.string.guard_detail_fmt, state);
        }
    }

    private SelfAccessibilityGuardian() {}

    public static ComponentName selfComponent(Context ctx) {
        return new ComponentName(ctx.getPackageName(), VolumeKeyAccessibilityService.class.getName());
    }

    public static boolean isAccessibilityServiceBound(Context ctx, ComponentName target) {
        AccessibilityManager am = ctx.getSystemService(AccessibilityManager.class);
        if (am == null || target == null) return false;
        try {
            List<AccessibilityServiceInfo> list =
                    am.getEnabledAccessibilityServiceList(AccessibilityServiceInfo.FEEDBACK_ALL_MASK);
            if (list == null) return false;
            for (AccessibilityServiceInfo info : list) {
                if (info == null) continue;
                ResolveInfo ri = info.getResolveInfo();
                ServiceInfo si = ri != null ? ri.serviceInfo : null;
                if (si != null && target.equals(new ComponentName(si.packageName, si.name))) {
                    return true;
                }
                String id = info.getId();
                if (id != null) {
                    ComponentName parsed = ComponentName.unflattenFromString(id);
                    if (target.equals(parsed)) {
                        return true;
                    }
                }
            }
        } catch (Exception e) {
            Log.w(TAG, "isAccessibilityServiceBound error", e);
        }
        return false;
    }

    public static HealthSnapshot checkAndRevive(
            Context ctx, boolean allowRevive, boolean ignoreCooldown) {
        ComponentName selfComp = selfComponent(ctx);
        boolean selfRequired = GuardPrefs.isKeepAliveEnabled(ctx);
        boolean selfBound = VolumeKeyAccessibilityService.isConnected()
                || isAccessibilityServiceBound(ctx, selfComp);

        if (allowRevive
                && GuardPrefs.isSelfGuardEnabled(ctx)
                && selfRequired
                && !selfBound
                && SystemSettingsHelper.hasWriteSecureSettings(ctx)) {
            long now = SystemClock.elapsedRealtime();
            if (ignoreCooldown || now - lastSelfReviveElapsed >= REVIVE_COOLDOWN_MS) {
                lastSelfReviveElapsed = now;
                selfBound = reviveSelfService(ctx, selfComp);
            }
        }

        HealthSnapshot snapshot = new HealthSnapshot(selfRequired, selfBound);
        GuardPrefs.setGuardLastSummary(ctx, snapshot.toCompactNotificationSegment(ctx));
        return snapshot;
    }

    private static boolean reviveSelfService(Context ctx, ComponentName target) {
        synchronized (REVIVE_LOCK) {
            try {
                ContentResolver cr = ctx.getContentResolver();
                String current = Settings.Secure.getString(
                        cr, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES);
                List<String> entries = parseServices(current);
                if (containsTarget(entries, target)) {
                    List<String> withoutTarget = filterOutTarget(entries, target);
                    Settings.Secure.putString(
                            cr,
                            Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
                            TextUtils.join(":", withoutTarget)
                    );
                    Thread.sleep(600L);
                }

                String fresh = Settings.Secure.getString(
                        cr, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES);
                List<String> nextEntries = parseServices(fresh);
                if (!containsTarget(nextEntries, target)) {
                    nextEntries.add(target.flattenToString());
                }
                Settings.Secure.putString(
                        cr,
                        Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
                        TextUtils.join(":", nextEntries)
                );
                Settings.Secure.putInt(cr, Settings.Secure.ACCESSIBILITY_ENABLED, 1);

                Thread.sleep(1500L);
                boolean ok = isAccessibilityServiceBound(ctx, target);
                GuardPrefs.appendLogRes(ctx, ok
                        ? R.string.log_guardian_revive_ok
                        : R.string.log_guardian_revive_pending);
                return ok;
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return false;
            } catch (SecurityException se) {
                GuardPrefs.appendLogRes(ctx, R.string.log_guardian_no_perm);
                return false;
            } catch (Exception e) {
                Log.w(TAG, "reviveSelfService error", e);
                GuardPrefs.appendLogRes(ctx, R.string.log_guardian_error_fmt, e.getMessage());
                return false;
            }
        }
    }

    private static List<String> parseServices(String raw) {
        List<String> list = new ArrayList<>();
        if (TextUtils.isEmpty(raw)) return list;
        for (String item : raw.split(":")) {
            String trimmed = item.trim();
            if (!trimmed.isEmpty()) {
                list.add(trimmed);
            }
        }
        return list;
    }

    private static boolean containsTarget(List<String> entries, ComponentName target) {
        for (String entry : entries) {
            ComponentName parsed = ComponentName.unflattenFromString(entry);
            if (target.equals(parsed)) {
                return true;
            }
        }
        return false;
    }

    private static List<String> filterOutTarget(List<String> entries, ComponentName target) {
        List<String> kept = new ArrayList<>();
        for (String entry : entries) {
            ComponentName parsed = ComponentName.unflattenFromString(entry);
            if (!target.equals(parsed)) {
                kept.add(entry);
            }
        }
        return kept;
    }
}
