package com.pocketguard.app;

import android.app.AlarmManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.os.PowerManager;
import android.os.SystemClock;
import android.util.Log;

import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Lightweight periodic and screen-on self-check controller owned by PocketGuardService.
 * Only monitors PocketGuard's own VolumeKeyAccessibilityService and revives it when needed.
 */
public final class SelfWatchdog {

    private static final String TAG = "PocketGuardWatchdog";
    private static final int REQUEST_CODE_SELF_CHECK_ALARM = 3002;
    private static final long SCREEN_ON_MIN_INTERVAL_MS = 60_000L;

    private final Context ctx;
    private final Runnable onStateChanged;
    private final ScheduledExecutorService scheduler = Executors.newSingleThreadScheduledExecutor();
    private final AtomicBoolean checkInFlight = new AtomicBoolean(false);

    private PowerManager.WakeLock checkWakeLock;
    private long scheduleGeneration = 0L;
    private long lastScreenOnCheckElapsed = 0L;
    private volatile SelfAccessibilityGuardian.HealthSnapshot lastHealthSnapshot;

    public SelfWatchdog(Context ctx, Runnable onStateChanged) {
        this.ctx = ctx.getApplicationContext();
        this.onStateChanged = onStateChanged;
        PowerManager pm = this.ctx.getSystemService(PowerManager.class);
        if (pm != null) {
            checkWakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "PocketGuard:SelfCheck");
            checkWakeLock.setReferenceCounted(false);
        }
    }

    public void start() {
        if (GuardPrefs.isSelfGuardEnabled(ctx)) {
            triggerSelfCheck(ctx.getString(R.string.log_svc_patrol_startup), false);
        } else {
            lastHealthSnapshot = null;
        }
    }

    public void applyConfig() {
        cancelAllScheduled();
        if (GuardPrefs.isSelfGuardEnabled(ctx)) {
            GuardPrefs.appendLogRes(ctx, R.string.log_self_check_config_fmt,
                    GuardPrefs.getSelfGuardIntervalSec(ctx));
            triggerSelfCheck(ctx.getString(R.string.log_svc_patrol_config), false);
        } else {
            lastHealthSnapshot = null;
            notifyChanged();
        }
    }

    public void onScheduledCheck(String reason, long gen) {
        scheduler.execute(() -> {
            if (gen < 0L || isCurrentGeneration(gen)) {
                String label = reason != null ? reason : ctx.getString(R.string.log_svc_patrol_scheduled);
                runCheck(label, false, false);
            }
        });
    }

    public void triggerSelfCheck(String reason, boolean ignoreCooldown) {
        scheduler.execute(() -> runCheck(reason, true, ignoreCooldown));
    }

    public void onScreenOnLightweightCheck() {
        if (!GuardPrefs.isSelfGuardEnabled(ctx)) return;
        long now = SystemClock.elapsedRealtime();
        if (now - lastScreenOnCheckElapsed < SCREEN_ON_MIN_INTERVAL_MS) {
            return;
        }
        lastScreenOnCheckElapsed = now;
        scheduler.execute(() -> {
            if (!GuardPrefs.isSelfGuardEnabled(ctx)) return;
            boolean prevAlert = lastHealthSnapshot != null && lastHealthSnapshot.hasActiveAlert();
            String prevSeg = lastHealthSnapshot != null
                    ? lastHealthSnapshot.toCompactNotificationSegment(ctx)
                    : "";
            SelfAccessibilityGuardian.HealthSnapshot snap =
                    SelfAccessibilityGuardian.checkAndRevive(ctx, true, false);
            lastHealthSnapshot = snap;
            boolean nextAlert = snap.hasActiveAlert();
            String nextSeg = snap.toCompactNotificationSegment(ctx);
            if (prevAlert != nextAlert || !prevSeg.equals(nextSeg)) {
                notifyChanged();
            }
        });
    }

    public boolean hasActiveAlert() {
        return GuardPrefs.isSelfGuardEnabled(ctx)
                && lastHealthSnapshot != null
                && lastHealthSnapshot.hasActiveAlert();
    }

    public String getGuardianCompactText() {
        if (!GuardPrefs.isSelfGuardEnabled(ctx)) {
            return "";
        }
        if (lastHealthSnapshot != null) {
            return lastHealthSnapshot.toCompactNotificationSegment(ctx);
        }
        return GuardPrefs.getGuardLastSummary(ctx);
    }

    public SelfAccessibilityGuardian.HealthSnapshot getLastHealthSnapshot() {
        return lastHealthSnapshot;
    }

    private void runCheck(String reason, boolean forceCheck, boolean ignoreCooldown) {
        boolean guardEnabled = GuardPrefs.isSelfGuardEnabled(ctx);
        if (!guardEnabled && !forceCheck) {
            cancelAllScheduled();
            lastHealthSnapshot = null;
            notifyChanged();
            return;
        }
        if (!checkInFlight.compareAndSet(false, true)) {
            return;
        }
        acquireWakeLock();
        try {
            lastHealthSnapshot = SelfAccessibilityGuardian.checkAndRevive(
                    ctx, guardEnabled, ignoreCooldown);
        } catch (Exception e) {
            Log.e(TAG, "runCheck error: " + reason, e);
            GuardPrefs.appendLogRes(ctx, R.string.log_self_check_error_fmt, e.getMessage());
        } finally {
            releaseWakeLock();
            checkInFlight.set(false);
            notifyChanged();
            if (GuardPrefs.isSelfGuardEnabled(ctx)) {
                scheduleNextCheck();
            } else {
                cancelAllScheduled();
            }
        }
    }

    private synchronized void scheduleNextCheck() {
        cancelAllScheduled();
        if (!GuardPrefs.isSelfGuardEnabled(ctx)) {
            return;
        }
        final long gen = scheduleGeneration;
        int delaySec = GuardPrefs.getSelfGuardIntervalSec(ctx);
        String reason = ctx.getString(R.string.log_svc_patrol_scheduled);
        AlarmManager am = ctx.getSystemService(AlarmManager.class);
        if (am != null) {
            long triggerAt = SystemClock.elapsedRealtime() + delaySec * 1000L;
            am.setAndAllowWhileIdle(
                    AlarmManager.ELAPSED_REALTIME_WAKEUP,
                    triggerAt,
                    buildAlarmPendingIntent(reason, gen)
            );
        }
    }

    private synchronized boolean isCurrentGeneration(long gen) {
        return gen == scheduleGeneration;
    }

    private synchronized void cancelAllScheduled() {
        scheduleGeneration++;
        AlarmManager am = ctx.getSystemService(AlarmManager.class);
        if (am != null) {
            am.cancel(buildAlarmPendingIntent(
                    ctx.getString(R.string.log_svc_patrol_scheduled), 0L));
        }
    }

    private PendingIntent buildAlarmPendingIntent(String reason, long gen) {
        Intent intent = new Intent(ctx, PocketGuardService.class);
        intent.setAction(PocketGuardService.ACTION_SELF_CHECK_SCHEDULED);
        intent.putExtra(PocketGuardService.EXTRA_REASON, reason);
        intent.putExtra(PocketGuardService.EXTRA_GEN, gen);
        return PendingIntent.getForegroundService(
                ctx,
                REQUEST_CODE_SELF_CHECK_ALARM,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE
        );
    }

    private void notifyChanged() {
        if (onStateChanged != null) {
            onStateChanged.run();
        }
    }

    private void acquireWakeLock() {
        if (checkWakeLock != null) {
            checkWakeLock.acquire(15_000L);
        }
    }

    private void releaseWakeLock() {
        if (checkWakeLock != null && checkWakeLock.isHeld()) {
            try {
                checkWakeLock.release();
            } catch (Exception ignored) {
            }
        }
    }

    public void shutdown() {
        cancelAllScheduled();
        releaseWakeLock();
        scheduler.shutdownNow();
    }
}
