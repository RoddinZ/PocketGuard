package com.pocketguard.app;

import android.Manifest;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.app.admin.DevicePolicyManager;
import android.bluetooth.BluetoothA2dp;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothHeadset;
import android.bluetooth.BluetoothProfile;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.content.pm.ServiceInfo;
import android.hardware.Sensor;
import android.hardware.SensorEvent;
import android.hardware.SensorEventListener;
import android.hardware.SensorManager;
import android.hardware.display.DisplayManager;
import android.media.AudioManager;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;
import android.telephony.TelephonyCallback;
import android.telephony.TelephonyManager;
import android.view.Display;

import java.util.Locale;

/**
 * Core foreground state machine (specialUse) managing Keep-Alive timeout settings,
 * 10s-transition / persistent OLED black mask, call & VoIP proximity shielding,
 * on-demand pocket nav shielding, temporary guard suspension, BT auto-lock, and self-guard.
 */
public class PocketGuardService extends Service {

    private static final String CHANNEL_ID = "pocket_guard_status";
    private static final int NOTIFICATION_ID = 3001;
    private static final long NAV_PROX_HOLD_MS = 1500L;
    private static final long CALL_ACTIVE_PROX_HOLD_MS = 1500L;
    private static final long RINGING_PROX_WAIT_MS = 250L;

    public static final int CALL_PHASE_IDLE = 0;
    public static final int CALL_PHASE_RINGING = 1;
    public static final int CALL_PHASE_ACTIVE = 2;

    public static final String ACTION_START_KEEP_ALIVE = "com.pocketguard.app.START_KEEP_ALIVE";
    public static final String ACTION_STOP_KEEP_ALIVE = "com.pocketguard.app.STOP_KEEP_ALIVE";
    public static final String ACTION_SLEEP_NOW = "com.pocketguard.app.SLEEP_NOW";
    public static final String ACTION_SHOW_PERSISTENT_MASK = "com.pocketguard.app.SHOW_PERSISTENT_MASK";
    public static final String ACTION_HIDE_MASK = "com.pocketguard.app.HIDE_MASK";
    public static final String ACTION_TEMP_SUSPEND_GUARD = "com.pocketguard.app.TEMP_SUSPEND_GUARD";
    public static final String ACTION_APPLY_CONFIG = "com.pocketguard.app.APPLY_CONFIG";
    public static final String ACTION_LOCK_NOW = "com.pocketguard.app.LOCK_NOW";
    public static final String ACTION_FOREGROUND_WINDOW = "com.pocketguard.app.FOREGROUND_WINDOW";
    public static final String ACTION_SYNC_STATE = "com.pocketguard.app.SYNC_STATE";
    public static final String ACTION_SELF_CHECK_NOW = "com.pocketguard.app.SELF_CHECK_NOW";
    public static final String ACTION_SELF_CHECK_SCHEDULED = "com.pocketguard.app.SELF_CHECK_SCHEDULED";

    public static final String EXTRA_PKG = "pkg";
    public static final String EXTRA_CLS = "cls";
    public static final String EXTRA_TIMEOUT_MS = "timeoutMs";
    public static final String EXTRA_REASON = "reason";
    public static final String EXTRA_GEN = "gen";

    public static volatile boolean isRunning = false;
    public static volatile int currentMaskMode = BlackMaskOverlay.MODE_NONE;
    public static volatile boolean voipWindowActive = false;
    public static volatile int telephonyCallState = TelephonyManager.CALL_STATE_IDLE;
    public static volatile int currentAudioMode = AudioManager.MODE_NORMAL;
    public static volatile String lastForegroundPkg = "";
    public static volatile SelfAccessibilityGuardian.HealthSnapshot latestHealthSnapshot = null;

    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private BlackMaskOverlay overlay;
    private SelfWatchdog selfWatchdog;
    private PowerManager powerManager;
    private DisplayManager displayManager;
    private AudioManager audioManager;
    private TelephonyManager telephonyManager;
    private SensorManager sensorManager;
    private Sensor proximitySensor;

    private boolean listenersRegistered = false;
    private Object callStateCallback;
    private Object audioModeListener;

    private long guardSuspendedUntilElapsed = 0L;

    private final Runnable escalationRunnable = this::escalateTransitionToPersistent;
    private final Runnable proxConfirmRunnable = this::onProximityHoldConfirmed;
    private final Runnable proxWindowExpireRunnable = () -> stopProximityMonitor(null);
    private final Runnable btDisconnectLockRunnable = this::executeBtDisconnectLock;
    private final Runnable resumeGuardRunnable = this::onGuardSuspensionExpired;
    private final Runnable ringingFallbackDismissRunnable = this::onRingingProxReadTimeout;
    private final Runnable callActiveNearConfirmRunnable = this::onCallActiveNearConfirmed;

    // On-demand proximity monitor for nav / wake shielding
    private boolean proxMonitoring = false;
    private boolean proxIsNear = false;
    private String proxReason = "";
    private long proxHoldMs = NAV_PROX_HOLD_MS;

    // Call-linked proximity monitor (only active while CALL_PHASE != IDLE)
    private boolean callProxRegistered = false;
    private boolean callProxHasReading = false;
    private boolean callProxNear = false;
    private boolean callActiveNearScheduled = false;
    private boolean callUserUnlockedThisNear = false;

    public static void startAction(Context ctx, String action) {
        Intent intent = new Intent(ctx, PocketGuardService.class);
        intent.setAction(action);
        ctx.startForegroundService(intent);
    }

    public static void startTempSuspendGuard(Context ctx, long timeoutMs) {
        Intent intent = new Intent(ctx, PocketGuardService.class);
        intent.setAction(ACTION_TEMP_SUSPEND_GUARD);
        intent.putExtra(EXTRA_TIMEOUT_MS, timeoutMs);
        ctx.startForegroundService(intent);
    }

    public static void notifyForegroundWindow(Context ctx, String pkg, String cls) {
        Intent intent = new Intent(ctx, PocketGuardService.class);
        intent.setAction(ACTION_FOREGROUND_WINDOW);
        intent.putExtra(EXTRA_PKG, pkg);
        intent.putExtra(EXTRA_CLS, cls);
        if (isRunning) {
            ctx.startService(intent);
        } else if (GuardPrefs.isKeepAliveEnabled(ctx)) {
            ctx.startForegroundService(intent);
        }
    }

    public static boolean isMaskShowing() {
        return currentMaskMode != BlackMaskOverlay.MODE_NONE;
    }

    @SuppressWarnings("deprecation")
    public static boolean isInCallOrRinging(Context ctx) {
        if (voipWindowActive || telephonyCallState != TelephonyManager.CALL_STATE_IDLE) {
            return true;
        }
        AudioManager am = ctx.getSystemService(AudioManager.class);
        if (am != null) {
            int mode = am.getMode();
            if (mode == AudioManager.MODE_RINGTONE
                    || mode == AudioManager.MODE_IN_CALL
                    || mode == AudioManager.MODE_IN_COMMUNICATION) {
                return true;
            }
        }
        if (ctx.checkSelfPermission(Manifest.permission.READ_PHONE_STATE)
                == PackageManager.PERMISSION_GRANTED) {
            TelephonyManager tm = ctx.getSystemService(TelephonyManager.class);
            if (tm != null) {
                try {
                    if (tm.getCallState() != TelephonyManager.CALL_STATE_IDLE) {
                        return true;
                    }
                } catch (SecurityException ignored) {
                }
            }
        }
        return false;
    }

    @SuppressWarnings("deprecation")
    @Override
    public void onCreate() {
        super.onCreate();
        isRunning = true;
        powerManager = getSystemService(PowerManager.class);
        displayManager = getSystemService(DisplayManager.class);
        audioManager = getSystemService(AudioManager.class);
        telephonyManager = getSystemService(TelephonyManager.class);
        sensorManager = getSystemService(SensorManager.class);
        if (sensorManager != null) {
            proximitySensor = sensorManager.getDefaultSensor(Sensor.TYPE_PROXIMITY);
        }

        if (audioManager != null) {
            currentAudioMode = audioManager.getMode();
        }
        if (telephonyManager != null
                && checkSelfPermission(Manifest.permission.READ_PHONE_STATE)
                == PackageManager.PERMISSION_GRANTED) {
            try {
                telephonyCallState = telephonyManager.getCallState();
            } catch (SecurityException ignored) {
            }
        }

        overlay = new BlackMaskOverlay(this, this::onOverlayUnlockedByUser);
        selfWatchdog = new SelfWatchdog(this, () -> mainHandler.post(this::syncUiAndNotification));

        createNotificationChannel();
        Notification notification = buildNotification(
                getString(R.string.notif_title_starting),
                getString(R.string.notif_text_starting));
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
        } else {
            startForeground(NOTIFICATION_ID, notification);
        }

        registerSystemListeners();
        SystemSettingsHelper.healIfStuckAtTransition(this);
        selfWatchdog.start();
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        String action = intent != null && intent.getAction() != null
                ? intent.getAction()
                : ACTION_SYNC_STATE;

        switch (action) {
            case ACTION_START_KEEP_ALIVE:
                handleStartKeepAlive();
                break;
            case ACTION_STOP_KEEP_ALIVE:
                handleStopKeepAlive();
                return START_NOT_STICKY;
            case ACTION_SLEEP_NOW:
                handleSleepNow();
                break;
            case ACTION_SHOW_PERSISTENT_MASK:
                handleShowPersistentMask(getString(R.string.log_svc_show_persistent));
                break;
            case ACTION_HIDE_MASK:
                handleHideMask(getString(R.string.log_svc_hide_mask));
                break;
            case ACTION_TEMP_SUSPEND_GUARD:
                long timeoutMs = intent != null
                        ? intent.getLongExtra(EXTRA_TIMEOUT_MS, ControlReceiver.DEFAULT_SUSPEND_TIMEOUT_MS)
                        : ControlReceiver.DEFAULT_SUSPEND_TIMEOUT_MS;
                handleTempSuspendGuard(timeoutMs);
                break;
            case ACTION_APPLY_CONFIG:
                handleApplyConfig();
                break;
            case ACTION_LOCK_NOW:
                handleLockNow(getString(R.string.log_svc_lock_cmd));
                break;
            case ACTION_SELF_CHECK_NOW:
                if (selfWatchdog != null) {
                    selfWatchdog.triggerSelfCheck(getString(R.string.log_svc_patrol_manual), true);
                }
                break;
            case ACTION_SELF_CHECK_SCHEDULED:
                if (selfWatchdog != null) {
                    String reason = intent != null ? intent.getStringExtra(EXTRA_REASON) : null;
                    long gen = intent != null ? intent.getLongExtra(EXTRA_GEN, -1L) : -1L;
                    selfWatchdog.onScheduledCheck(reason, gen);
                }
                break;
            case ACTION_FOREGROUND_WINDOW:
                if (intent != null) {
                    handleForegroundWindow(
                            intent.getStringExtra(EXTRA_PKG),
                            intent.getStringExtra(EXTRA_CLS)
                    );
                }
                break;
            default:
                if (!GuardPrefs.isAnySubsystemEnabled(this)
                        && !overlay.isShowing()
                        && !isGuardSuspended()) {
                    stopForeground(STOP_FOREGROUND_REMOVE);
                    stopSelf();
                    return START_NOT_STICKY;
                }
                syncUiAndNotification();
                break;
        }
        return START_STICKY;
    }

    private boolean isGuardSuspended() {
        return SystemClock.elapsedRealtime() < guardSuspendedUntilElapsed;
    }

    private void clearGuardSuspension() {
        mainHandler.removeCallbacks(resumeGuardRunnable);
        guardSuspendedUntilElapsed = 0L;
    }

    private void handleTempSuspendGuard(long timeoutMs) {
        long clamped = Math.max(1_000L, Math.min(120_000L, timeoutMs));
        clearGuardSuspension();
        guardSuspendedUntilElapsed = SystemClock.elapsedRealtime() + clamped;

        cancelTransitionEscalation();
        stopProximityMonitor(null);
        cancelCallActiveNearConfirm();
        mainHandler.removeCallbacks(ringingFallbackDismissRunnable);

        if (currentMaskMode != BlackMaskOverlay.MODE_NONE) {
            dismissOverlay();
        }
        if (GuardPrefs.isPendingTimeoutRestore(this)) {
            SystemSettingsHelper.restoreActiveTimeoutOnly(this);
        }

        mainHandler.postDelayed(resumeGuardRunnable, clamped);
        syncUiAndNotification();
    }

    private void onGuardSuspensionExpired() {
        guardSuspendedUntilElapsed = 0L;
        GuardPrefs.appendLogRes(this, R.string.log_svc_suspend_expired);
        syncUiAndNotification();
        if (getEffectiveCallPhase() != CALL_PHASE_IDLE) {
            evaluateCallPhaseChanged("SuspendExpired");
        } else if (GuardPrefs.isKeepAliveEnabled(this)
                && GuardPrefs.isPocketNavShieldEnabled(this)
                && GuardPrefs.isNavPackage(this, lastForegroundPkg)
                && currentMaskMode == BlackMaskOverlay.MODE_NONE
                && powerManager != null && powerManager.isInteractive()) {
            startProximityMonitor("nav:" + lastForegroundPkg, NAV_PROX_HOLD_MS, 10_000L);
        }
    }

    private void handleStartKeepAlive() {
        GuardPrefs.setKeepAliveEnabled(this, true);
        boolean ok = SystemSettingsHelper.applyKeepAliveNormalSettings(this);
        if (ok) {
            GuardPrefs.appendLogRes(this, R.string.log_svc_keep_alive_started_fmt,
                    GuardPrefs.getActiveScreenTimeoutMs(this) / 1000,
                    GuardPrefs.getLockAfterTimeoutMs(this) / 60000);
        }
        checkLocationOnEnable();
        checkStayOnWarning();
        syncUiAndNotification();
    }

    private void handleStopKeepAlive() {
        clearGuardSuspension();
        cancelTransitionEscalation();
        stopProximityMonitor(null);
        stopCallProximityMonitor();
        mainHandler.removeCallbacks(btDisconnectLockRunnable);
        dismissOverlay();
        GuardPrefs.setKeepAliveEnabled(this, false);
        SystemSettingsHelper.restoreStandardSettings(this);
        GuardPrefs.setLastStatus(this, getString(R.string.status_standard_lock));
        GuardPrefs.appendLogRes(this, R.string.log_svc_keep_alive_stopped_fmt,
                GuardPrefs.getBaselineScreenTimeoutMs(this) / 1000);
        notifyAllSurfaces();
        if (!GuardPrefs.isAnySubsystemEnabled(this)) {
            stopForeground(STOP_FOREGROUND_REMOVE);
            stopSelf();
        } else {
            syncUiAndNotification();
        }
    }

    private void handleSleepNow() {
        clearGuardSuspension();
        if (isInCallOrRinging(this)) {
            GuardPrefs.appendLogRes(this, R.string.log_svc_sleep_skipped_call);
            syncUiAndNotification();
            return;
        }
        if (currentMaskMode != BlackMaskOverlay.MODE_NONE) {
            GuardPrefs.appendLogRes(this, R.string.log_svc_sleep_mask_already);
            return;
        }

        GuardPrefs.setKeepAliveEnabled(this, true);
        boolean ok = SystemSettingsHelper.applyTransition10sSettings(this);
        if (!ok) {
            GuardPrefs.appendLogRes(this, R.string.log_svc_sleep_no_write_perm);
        }

        mainHandler.removeCallbacks(escalationRunnable);
        currentMaskMode = BlackMaskOverlay.MODE_TRANSITION_10S;
        overlay.show(BlackMaskOverlay.MODE_TRANSITION_10S);
        mainHandler.postDelayed(escalationRunnable, GuardPrefs.DEFAULT_ESCALATION_MS);

        GuardPrefs.appendLogRes(this, R.string.log_svc_sleep_triggered);
        syncUiAndNotification();
    }

    private void handleShowPersistentMask(String reason) {
        clearGuardSuspension();
        // Avoid covering an incoming ringtone screen when phone is clearly out of pocket (FAR).
        if (getEffectiveCallPhase() == CALL_PHASE_RINGING && (!callProxHasReading || !callProxNear)) {
            GuardPrefs.appendLogRes(this, R.string.log_svc_ringing_far_suppress_fmt, reason);
            return;
        }
        engagePersistentMaskInternal(reason);
    }

    private void engagePersistentMaskInternal(String reason) {
        cancelTransitionEscalation();
        if (GuardPrefs.isPendingTimeoutRestore(this)) {
            SystemSettingsHelper.restoreActiveTimeoutOnly(this);
        }
        currentMaskMode = BlackMaskOverlay.MODE_PERSISTENT;
        overlay.show(BlackMaskOverlay.MODE_PERSISTENT);
        GuardPrefs.appendLogRes(this, R.string.log_svc_persistent_engaged_fmt, reason);
        syncUiAndNotification();
    }

    private void handleHideMask(String reason) {
        cancelTransitionEscalation();
        dismissOverlay();
        if (GuardPrefs.isPendingTimeoutRestore(this)) {
            SystemSettingsHelper.restoreActiveTimeoutOnly(this);
        }
        GuardPrefs.appendLog(this, reason);
        syncUiAndNotification();
        if (!GuardPrefs.isAnySubsystemEnabled(this) && !isGuardSuspended()) {
            stopForeground(STOP_FOREGROUND_REMOVE);
            stopSelf();
        }
    }

    private void handleApplyConfig() {
        if (GuardPrefs.isKeepAliveEnabled(this) && currentMaskMode != BlackMaskOverlay.MODE_TRANSITION_10S) {
            SystemSettingsHelper.applyKeepAliveNormalSettings(this);
            GuardPrefs.appendLogRes(this, R.string.log_svc_config_applied_fmt,
                    GuardPrefs.getActiveScreenTimeoutMs(this) / 1000,
                    GuardPrefs.getLockAfterTimeoutMs(this) / 60000);
        }
        if (selfWatchdog != null) {
            selfWatchdog.applyConfig();
        }
        syncUiAndNotification();
        if (!GuardPrefs.isAnySubsystemEnabled(this)
                && currentMaskMode == BlackMaskOverlay.MODE_NONE
                && !isGuardSuspended()) {
            stopForeground(STOP_FOREGROUND_REMOVE);
            stopSelf();
        }
    }

    private void handleLockNow(String reason) {
        DevicePolicyManager dpm = getSystemService(DevicePolicyManager.class);
        if (dpm != null && SystemSettingsHelper.isDeviceAdminActive(this)) {
            clearGuardSuspension();
            dismissOverlay();
            if (GuardPrefs.isPendingTimeoutRestore(this)) {
                SystemSettingsHelper.restoreActiveTimeoutOnly(this);
            }
            GuardPrefs.appendLogRes(this, R.string.log_svc_lock_executed_fmt, reason);
            dpm.lockNow();
        } else {
            GuardPrefs.appendLogRes(this, R.string.log_svc_lock_no_admin_fmt, reason);
        }
        syncUiAndNotification();
    }

    private void handleForegroundWindow(String pkg, String cls) {
        if (pkg == null) pkg = "";
        if (cls == null) cls = "";
        lastForegroundPkg = pkg;

        // Track WeChat VoIP/MultiTalk windows as well as generic VoIP call activity windows
        // to cover incoming-ringing phases before AudioManager enters MODE_IN_COMMUNICATION.
        boolean isVoipWindow = isVoipCallWindow(pkg, cls);
        if (isVoipWindow != voipWindowActive) {
            voipWindowActive = isVoipWindow;
            evaluateCallPhaseChanged("VoIP:" + cls);
        }

        if (isGuardSuspended() || getEffectiveCallPhase() != CALL_PHASE_IDLE) {
            return;
        }
        if (!GuardPrefs.isKeepAliveEnabled(this) || !GuardPrefs.isPocketNavShieldEnabled(this)) {
            return;
        }
        if (GuardPrefs.isNavPackage(this, pkg)
                && currentMaskMode == BlackMaskOverlay.MODE_NONE
                && powerManager != null && powerManager.isInteractive()) {
            startProximityMonitor("nav:" + pkg, NAV_PROX_HOLD_MS, 10_000L);
        }
    }

    private boolean isVoipCallWindow(String pkg, String cls) {
        if (getPackageName().equals(pkg) || "com.android.systemui".equals(pkg)) {
            return false;
        }
        if ("com.tencent.mm".equals(pkg)) {
            return containsIgnoreCase(cls, "voip")
                    || containsIgnoreCase(cls, "multitalk")
                    || containsIgnoreCase(cls, "talkroom");
        }
        return containsIgnoreCase(cls, "voipactivity")
                || containsIgnoreCase(cls, "incallactivity")
                || containsIgnoreCase(cls, "voip")
                || containsIgnoreCase(cls, "multitalk")
                || containsIgnoreCase(cls, "talkroom");
    }

    private int getEffectiveCallPhase() {
        if (telephonyCallState == TelephonyManager.CALL_STATE_OFFHOOK
                || currentAudioMode == AudioManager.MODE_IN_CALL
                || currentAudioMode == AudioManager.MODE_IN_COMMUNICATION) {
            return CALL_PHASE_ACTIVE;
        }
        if (telephonyCallState == TelephonyManager.CALL_STATE_RINGING
                || currentAudioMode == AudioManager.MODE_RINGTONE
                || voipWindowActive) {
            return CALL_PHASE_RINGING;
        }
        return CALL_PHASE_IDLE;
    }

    private void evaluateCallPhaseChanged(String source) {
        mainHandler.post(() -> {
            int phase = getEffectiveCallPhase();
            if (phase == CALL_PHASE_IDLE) {
                stopCallProximityMonitor();
                return;
            }

            stopProximityMonitor(null);
            if (phase == CALL_PHASE_RINGING) {
                cancelCallActiveNearConfirm();
                startCallProximityMonitor();
                if (proximitySensor == null) {
                    dismissOverlayForCall(getString(R.string.log_call_no_prox));
                    return;
                }
                if (callProxHasReading) {
                    applyRingingProximityPolicy(source, false);
                } else {
                    mainHandler.removeCallbacks(ringingFallbackDismissRunnable);
                    mainHandler.postDelayed(ringingFallbackDismissRunnable, RINGING_PROX_WAIT_MS);
                }
            } else {
                mainHandler.removeCallbacks(ringingFallbackDismissRunnable);
                startCallProximityMonitor();
                if (callProxHasReading && callProxNear) {
                    scheduleCallActiveNearConfirmIfEligible();
                } else {
                    cancelCallActiveNearConfirm();
                }
            }
        });
    }

    private void applyRingingProximityPolicy(String source, boolean fromNearToFar) {
        if (!callProxNear) {
            dismissOverlayForCall(fromNearToFar
                    ? getString(R.string.log_call_near_to_far)
                    : getString(R.string.log_call_ringing_far_fmt, source));
            return;
        }
        boolean interactive = powerManager != null && powerManager.isInteractive();
        if (!isGuardSuspended()
                && currentMaskMode == BlackMaskOverlay.MODE_NONE
                && interactive
                && !callUserUnlockedThisNear) {
            engagePersistentMaskInternal(getString(R.string.log_call_ringing_near_fmt, source));
        }
    }

    private void onRingingProxReadTimeout() {
        if (getEffectiveCallPhase() == CALL_PHASE_RINGING && !callProxHasReading) {
            dismissOverlayForCall(getString(R.string.log_call_ringing_timeout));
        }
    }

    private void scheduleCallActiveNearConfirmIfEligible() {
        if (callActiveNearScheduled) return;
        if (isGuardSuspended() || currentMaskMode != BlackMaskOverlay.MODE_NONE) return;
        if (powerManager == null || !powerManager.isInteractive()) return;
        if (callUserUnlockedThisNear) return;
        callActiveNearScheduled = true;
        mainHandler.postDelayed(callActiveNearConfirmRunnable, CALL_ACTIVE_PROX_HOLD_MS);
    }

    private void cancelCallActiveNearConfirm() {
        callActiveNearScheduled = false;
        mainHandler.removeCallbacks(callActiveNearConfirmRunnable);
    }

    private void onCallActiveNearConfirmed() {
        callActiveNearScheduled = false;
        if (getEffectiveCallPhase() != CALL_PHASE_ACTIVE) return;
        if (!callProxHasReading || !callProxNear) return;
        if (isGuardSuspended() || currentMaskMode != BlackMaskOverlay.MODE_NONE) return;
        if (powerManager == null || !powerManager.isInteractive()) return;
        if (callUserUnlockedThisNear) return;
        engagePersistentMaskInternal(getString(R.string.log_call_active_near));
    }

    private void dismissOverlayForCall(String logMsg) {
        if (currentMaskMode != BlackMaskOverlay.MODE_NONE) {
            cancelTransitionEscalation();
            dismissOverlay();
            if (GuardPrefs.isPendingTimeoutRestore(this)) {
                SystemSettingsHelper.restoreActiveTimeoutOnly(this);
            }
            GuardPrefs.appendLog(this, logMsg);
            syncUiAndNotification();
        }
    }

    private void startCallProximityMonitor() {
        if (callProxRegistered || sensorManager == null || proximitySensor == null) return;
        callProxHasReading = false;
        callProxNear = false;
        callProxRegistered = sensorManager.registerListener(
                callProxListener, proximitySensor, SensorManager.SENSOR_DELAY_UI);
    }

    private void stopCallProximityMonitor() {
        mainHandler.removeCallbacks(ringingFallbackDismissRunnable);
        cancelCallActiveNearConfirm();
        if (callProxRegistered && sensorManager != null) {
            sensorManager.unregisterListener(callProxListener);
        }
        callProxRegistered = false;
        callProxHasReading = false;
        callProxNear = false;
        callUserUnlockedThisNear = false;
    }

    private final SensorEventListener callProxListener = new SensorEventListener() {
        @Override
        public void onSensorChanged(SensorEvent event) {
            if (!callProxRegistered || proximitySensor == null
                    || event.values == null || event.values.length == 0) {
                return;
            }
            float threshold = Math.min(proximitySensor.getMaximumRange(), 5.0f);
            boolean near = event.values[0] < threshold;
            mainHandler.removeCallbacks(ringingFallbackDismissRunnable);

            boolean hadReading = callProxHasReading;
            boolean wasNear = callProxNear;
            callProxHasReading = true;
            callProxNear = near;

            if (!near) {
                cancelCallActiveNearConfirm();
                callUserUnlockedThisNear = false;
            }

            int phase = getEffectiveCallPhase();
            if (phase == CALL_PHASE_RINGING) {
                boolean nearToFar = hadReading && wasNear && !near;
                applyRingingProximityPolicy("Sensor", nearToFar);
            } else if (phase == CALL_PHASE_ACTIVE) {
                if (near) {
                    scheduleCallActiveNearConfirmIfEligible();
                } else {
                    cancelCallActiveNearConfirm();
                }
            }
        }

        @Override
        public void onAccuracyChanged(Sensor sensor, int accuracy) {}
    };

    private void escalateTransitionToPersistent() {
        if (currentMaskMode != BlackMaskOverlay.MODE_TRANSITION_10S) return;
        boolean interactive = powerManager != null && powerManager.isInteractive();
        if (!interactive) {
            onHardwareScreenOff(getString(R.string.log_escalate_hw_off));
            return;
        }
        SystemSettingsHelper.restoreActiveTimeoutOnly(this);
        currentMaskMode = BlackMaskOverlay.MODE_PERSISTENT;
        overlay.updateMode(BlackMaskOverlay.MODE_PERSISTENT);
        GuardPrefs.appendLogRes(this, R.string.log_escalate_to_persistent);
        syncUiAndNotification();
    }

    private void onHardwareScreenOff(String source) {
        mainHandler.post(() -> {
            cancelTransitionEscalation();
            stopProximityMonitor(null);
            cancelCallActiveNearConfirm();
            boolean hadMask = currentMaskMode != BlackMaskOverlay.MODE_NONE;
            boolean hadPending = GuardPrefs.isPendingTimeoutRestore(this);

            if (hadMask) {
                dismissOverlay();
            }
            if (hadPending || (GuardPrefs.isKeepAliveEnabled(this)
                    && SystemSettingsHelper.getScreenOffTimeout(this)
                    <= GuardPrefs.DEFAULT_TRANSITION_TIMEOUT_MS)) {
                SystemSettingsHelper.restoreActiveTimeoutOnly(this);
                GuardPrefs.appendLogRes(this, R.string.log_hw_off_restored_fmt,
                        source, GuardPrefs.getActiveScreenTimeoutMs(this) / 1000);
            } else if (hadMask) {
                GuardPrefs.appendLogRes(this, R.string.log_hw_off_mask_only_fmt, source);
            }
            syncUiAndNotification();
        });
    }

    private void onHardwareScreenOn() {
        mainHandler.post(() -> {
            mainHandler.removeCallbacks(btDisconnectLockRunnable);
            if (GuardPrefs.isPendingTimeoutRestore(this)
                    && currentMaskMode != BlackMaskOverlay.MODE_TRANSITION_10S) {
                SystemSettingsHelper.restoreActiveTimeoutOnly(this);
                GuardPrefs.appendLogRes(this, R.string.log_hw_on_fallback_restore);
            }
            if (selfWatchdog != null) {
                selfWatchdog.onScreenOnLightweightCheck();
            }
            int phase = getEffectiveCallPhase();
            if (phase != CALL_PHASE_IDLE) {
                evaluateCallPhaseChanged("SCREEN_ON");
            } else if (!isGuardSuspended()
                    && GuardPrefs.isKeepAliveEnabled(this)
                    && GuardPrefs.isPocketWakeShieldEnabled(this)
                    && currentMaskMode == BlackMaskOverlay.MODE_NONE) {
                startProximityMonitor("wake:screen_on", 2000L, 6000L);
            }
            syncUiAndNotification();
        });
    }

    private void onOverlayUnlockedByUser(String reason) {
        cancelTransitionEscalation();
        currentMaskMode = BlackMaskOverlay.MODE_NONE;
        if (getEffectiveCallPhase() != CALL_PHASE_IDLE && callProxNear) {
            callUserUnlockedThisNear = true;
        }
        if (GuardPrefs.isPendingTimeoutRestore(this)) {
            SystemSettingsHelper.restoreActiveTimeoutOnly(this);
        }
        GuardPrefs.appendLog(this, reason != null ? reason : getString(R.string.log_unlock_manual));
        syncUiAndNotification();
        if (!GuardPrefs.isAnySubsystemEnabled(this) && !isGuardSuspended()) {
            stopForeground(STOP_FOREGROUND_REMOVE);
            stopSelf();
        }
    }

    private void cancelTransitionEscalation() {
        mainHandler.removeCallbacks(escalationRunnable);
    }

    private void dismissOverlay() {
        currentMaskMode = BlackMaskOverlay.MODE_NONE;
        if (overlay != null) {
            overlay.hide();
        }
    }

    private void startProximityMonitor(String reason, long holdMs, long windowMs) {
        if (isGuardSuspended() || sensorManager == null || proximitySensor == null) return;
        stopProximityMonitor(null);
        proxReason = reason;
        proxHoldMs = holdMs;
        proxIsNear = false;
        proxMonitoring = true;
        sensorManager.registerListener(proxListener, proximitySensor, SensorManager.SENSOR_DELAY_NORMAL);
        mainHandler.postDelayed(proxWindowExpireRunnable, windowMs);
    }

    private void stopProximityMonitor(String ignoredReason) {
        mainHandler.removeCallbacks(proxConfirmRunnable);
        mainHandler.removeCallbacks(proxWindowExpireRunnable);
        if (proxMonitoring && sensorManager != null) {
            sensorManager.unregisterListener(proxListener);
        }
        proxMonitoring = false;
        proxIsNear = false;
    }

    private void onProximityHoldConfirmed() {
        String reason = proxReason;
        stopProximityMonitor(null);
        if (isGuardSuspended() || !GuardPrefs.isKeepAliveEnabled(this)) return;
        if (currentMaskMode != BlackMaskOverlay.MODE_NONE) return;
        if (powerManager == null || !powerManager.isInteractive()) return;
        if (getEffectiveCallPhase() != CALL_PHASE_IDLE) return;
        engagePersistentMaskInternal(getString(R.string.log_prox_nav_fmt, reason));
    }

    private final SensorEventListener proxListener = new SensorEventListener() {
        @Override
        public void onSensorChanged(SensorEvent event) {
            if (!proxMonitoring || proximitySensor == null) return;
            float threshold = Math.min(proximitySensor.getMaximumRange(), 5.0f);
            boolean near = event.values != null && event.values.length > 0 && event.values[0] < threshold;
            if (near && !proxIsNear) {
                proxIsNear = true;
                mainHandler.removeCallbacks(proxConfirmRunnable);
                mainHandler.postDelayed(proxConfirmRunnable, proxHoldMs);
            } else if (!near && proxIsNear) {
                proxIsNear = false;
                mainHandler.removeCallbacks(proxConfirmRunnable);
            }
        }

        @Override
        public void onAccuracyChanged(Sensor sensor, int accuracy) {}
    };

    private void scheduleBtDisconnectLockIfEligible() {
        if (!GuardPrefs.isKeepAliveEnabled(this) || !GuardPrefs.isBtDisconnectLockEnabled(this)) {
            return;
        }
        if (!SystemSettingsHelper.isDeviceAdminActive(this)) {
            return;
        }
        int delaySec = GuardPrefs.getBtLockDelaySec(this);
        mainHandler.removeCallbacks(btDisconnectLockRunnable);
        mainHandler.postDelayed(btDisconnectLockRunnable, delaySec * 1000L);
        GuardPrefs.appendLogRes(this, R.string.log_bt_disconnect_scheduled_fmt, delaySec);
    }

    private void executeBtDisconnectLock() {
        if (!GuardPrefs.isKeepAliveEnabled(this) || !GuardPrefs.isBtDisconnectLockEnabled(this)) {
            return;
        }
        if (powerManager != null && powerManager.isInteractive()) {
            GuardPrefs.appendLogRes(this, R.string.log_bt_lock_cancel_interactive);
            return;
        }
        if (isAnyBluetoothAudioConnected()) {
            GuardPrefs.appendLogRes(this, R.string.log_bt_lock_cancel_reconnected);
            return;
        }
        int delaySec = GuardPrefs.getBtLockDelaySec(this);
        handleLockNow(getString(R.string.log_bt_lock_reason_fmt, delaySec));
    }

    @SuppressWarnings("deprecation")
    private boolean isAnyBluetoothAudioConnected() {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
                    && checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT)
                    != PackageManager.PERMISSION_GRANTED) {
                return false;
            }
            BluetoothAdapter adapter = BluetoothAdapter.getDefaultAdapter();
            if (adapter == null || !adapter.isEnabled()) return false;
            return adapter.getProfileConnectionState(BluetoothProfile.A2DP) == BluetoothProfile.STATE_CONNECTED
                    || adapter.getProfileConnectionState(BluetoothProfile.HEADSET) == BluetoothProfile.STATE_CONNECTED;
        } catch (Exception ignored) {
            return false;
        }
    }

    private void checkLocationOnEnable() {
        int mode = SystemSettingsHelper.getLocationMode(this);
        if (mode != 0) return;
        if (GuardPrefs.isAutoLocationOnEnable(this)) {
            boolean ok = SystemSettingsHelper.tryEnableLocationMode(this);
            GuardPrefs.appendLogRes(this, ok ? R.string.log_loc_auto_ok : R.string.log_loc_auto_fail);
        } else {
            GuardPrefs.appendLogRes(this, R.string.log_loc_warn_off);
        }
    }

    private void checkStayOnWarning() {
        int stayOn = SystemSettingsHelper.getStayOnWhilePluggedIn(this);
        if (stayOn != 0) {
            GuardPrefs.appendLogRes(this, R.string.log_stay_on_warn_fmt, stayOn);
        }
    }

    private final BroadcastReceiver systemReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            if (intent == null || intent.getAction() == null) return;
            String action = intent.getAction();
            switch (action) {
                case Intent.ACTION_SCREEN_OFF:
                    onHardwareScreenOff("ACTION_SCREEN_OFF");
                    break;
                case Intent.ACTION_SCREEN_ON:
                    onHardwareScreenOn();
                    break;
                case BluetoothA2dp.ACTION_CONNECTION_STATE_CHANGED:
                case BluetoothHeadset.ACTION_CONNECTION_STATE_CHANGED:
                    int state = intent.getIntExtra(BluetoothProfile.EXTRA_STATE, -1);
                    if (state == BluetoothProfile.STATE_CONNECTED) {
                        mainHandler.removeCallbacks(btDisconnectLockRunnable);
                    } else if (state == BluetoothProfile.STATE_DISCONNECTED) {
                        scheduleBtDisconnectLockIfEligible();
                    }
                    break;
                default:
                    break;
            }
        }
    };

    private final DisplayManager.DisplayListener displayListener = new DisplayManager.DisplayListener() {
        @Override
        public void onDisplayAdded(int displayId) {}

        @Override
        public void onDisplayRemoved(int displayId) {}

        @Override
        public void onDisplayChanged(int displayId) {
            if (displayId != Display.DEFAULT_DISPLAY || displayManager == null) return;
            Display display = displayManager.getDisplay(Display.DEFAULT_DISPLAY);
            if (display == null) return;
            int st = display.getState();
            if (st == Display.STATE_OFF || st == Display.STATE_DOZE || st == Display.STATE_DOZE_SUSPEND) {
                if (currentMaskMode != BlackMaskOverlay.MODE_NONE
                        || GuardPrefs.isPendingTimeoutRestore(PocketGuardService.this)) {
                    onHardwareScreenOff("DisplayState=" + st);
                }
            }
        }
    };

    private void registerSystemListeners() {
        if (listenersRegistered) return;
        listenersRegistered = true;

        IntentFilter filter = new IntentFilter();
        filter.addAction(Intent.ACTION_SCREEN_OFF);
        filter.addAction(Intent.ACTION_SCREEN_ON);
        filter.addAction(BluetoothA2dp.ACTION_CONNECTION_STATE_CHANGED);
        filter.addAction(BluetoothHeadset.ACTION_CONNECTION_STATE_CHANGED);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            registerReceiver(systemReceiver, filter, Context.RECEIVER_EXPORTED);
        } else {
            registerReceiver(systemReceiver, filter);
        }

        if (displayManager != null) {
            displayManager.registerDisplayListener(displayListener, mainHandler);
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            if (audioManager != null) {
                AudioManager.OnModeChangedListener listener = mode -> {
                    currentAudioMode = mode;
                    if (mode == AudioManager.MODE_NORMAL) {
                        voipWindowActive = false;
                    }
                    evaluateCallPhaseChanged("AudioMode=" + mode);
                };
                audioManager.addOnModeChangedListener(getMainExecutor(), listener);
                audioModeListener = listener;
            }
            if (telephonyManager != null
                    && checkSelfPermission(Manifest.permission.READ_PHONE_STATE)
                    == PackageManager.PERMISSION_GRANTED) {
                try {
                    CallStateListenerImpl cb = new CallStateListenerImpl();
                    telephonyManager.registerTelephonyCallback(getMainExecutor(), cb);
                    callStateCallback = cb;
                } catch (SecurityException ignored) {
                }
            }
        }
    }

    private void unregisterSystemListeners() {
        if (!listenersRegistered) return;
        listenersRegistered = false;
        try {
            unregisterReceiver(systemReceiver);
        } catch (Exception ignored) {
        }
        if (displayManager != null) {
            try {
                displayManager.unregisterDisplayListener(displayListener);
            } catch (Exception ignored) {
            }
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            if (audioManager != null && audioModeListener != null) {
                try {
                    audioManager.removeOnModeChangedListener(
                            (AudioManager.OnModeChangedListener) audioModeListener);
                } catch (Exception ignored) {
                }
            }
            if (telephonyManager != null && callStateCallback != null) {
                try {
                    telephonyManager.unregisterTelephonyCallback((TelephonyCallback) callStateCallback);
                } catch (Exception ignored) {
                }
            }
        }
    }

    private final class CallStateListenerImpl extends TelephonyCallback
            implements TelephonyCallback.CallStateListener {
        @Override
        public void onCallStateChanged(int state) {
            telephonyCallState = state;
            evaluateCallPhaseChanged("Telephony=" + state);
        }
    }

    private void syncUiAndNotification() {
        String keepAliveCompact;
        String stateText;
        if (isGuardSuspended()) {
            long leftSec = Math.max(1L, (guardSuspendedUntilElapsed - SystemClock.elapsedRealtime()) / 1000L);
            stateText = getString(R.string.state_suspended_fmt, leftSec);
            keepAliveCompact = getString(R.string.state_compact_suspended);
        } else if (currentMaskMode == BlackMaskOverlay.MODE_TRANSITION_10S) {
            stateText = getString(R.string.state_transition_10s);
            keepAliveCompact = getString(R.string.state_compact_masked);
        } else if (currentMaskMode == BlackMaskOverlay.MODE_PERSISTENT) {
            stateText = getString(R.string.state_persistent_mask);
            keepAliveCompact = getString(R.string.state_compact_masked);
        } else if (GuardPrefs.isKeepAliveEnabled(this)) {
            stateText = getString(R.string.state_keep_alive_fmt,
                    GuardPrefs.getActiveScreenTimeoutMs(this) / 60000,
                    GuardPrefs.getLockAfterTimeoutMs(this) / 60000);
            keepAliveCompact = getString(R.string.state_compact_keep_alive);
        } else {
            stateText = getString(R.string.status_standard_lock);
            keepAliveCompact = getString(R.string.status_standard_lock);
        }
        GuardPrefs.setLastStatus(this, stateText);

        boolean hasAlert = false;
        String guardSeg = "";
        if (selfWatchdog != null) {
            latestHealthSnapshot = selfWatchdog.getLastHealthSnapshot();
            hasAlert = selfWatchdog.hasActiveAlert();
            guardSeg = selfWatchdog.getGuardianCompactText();
        }

        String title;
        if (currentMaskMode != BlackMaskOverlay.MODE_NONE) {
            title = getString(R.string.notif_title_masked);
        } else if (hasAlert) {
            title = getString(R.string.notif_title_alert);
        } else {
            title = getString(R.string.notif_title_normal);
        }

        StringBuilder content = new StringBuilder(keepAliveCompact);
        if (!guardSeg.isEmpty()) {
            content.append(" · ").append(guardSeg);
        }

        NotificationManager nm = getSystemService(NotificationManager.class);
        if (nm != null) {
            nm.notify(NOTIFICATION_ID, buildNotification(title, content.toString()));
        }
        notifyAllSurfaces();
    }

    private void notifyAllSurfaces() {
        PocketGuardWidgetProvider.updateAllWidgets(this);
        SleepNowTileService.requestTileUpdate(this);
        PersistentMaskTileService.requestTileUpdate(this);
    }

    private void createNotificationChannel() {
        NotificationChannel channel = new NotificationChannel(
                CHANNEL_ID,
                getString(R.string.notif_channel_name),
                NotificationManager.IMPORTANCE_LOW
        );
        channel.setDescription(getString(R.string.notif_channel_desc));
        channel.setShowBadge(false);
        NotificationManager nm = getSystemService(NotificationManager.class);
        if (nm != null) {
            nm.createNotificationChannel(channel);
        }
    }

    private Notification buildNotification(String title, String statusText) {
        Intent openIntent = new Intent(this, MainActivity.class);
        PendingIntent openPi = PendingIntent.getActivity(
                this, 0, openIntent, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);

        PendingIntent sleepPi = serviceActionPendingIntent(10, ACTION_SLEEP_NOW);
        PendingIntent checkPi = serviceActionPendingIntent(13, ACTION_SELF_CHECK_NOW);
        boolean maskShowing = currentMaskMode != BlackMaskOverlay.MODE_NONE;
        PendingIntent maskPi = serviceActionPendingIntent(
                11, maskShowing ? ACTION_HIDE_MASK : ACTION_SHOW_PERSISTENT_MASK);

        return new Notification.Builder(this, CHANNEL_ID)
                .setContentTitle(title)
                .setContentText(statusText)
                .setSmallIcon(R.drawable.ic_notify)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setContentIntent(openPi)
                .addAction(new Notification.Action.Builder(
                        null, getString(R.string.notif_action_sleep), sleepPi).build())
                .addAction(new Notification.Action.Builder(
                        null, getString(R.string.notif_action_self_check), checkPi).build())
                .addAction(new Notification.Action.Builder(
                        null,
                        getString(maskShowing ? R.string.notif_action_mask_hide : R.string.notif_action_mask_show),
                        maskPi).build())
                .build();
    }

    private PendingIntent serviceActionPendingIntent(int reqCode, String action) {
        Intent intent = new Intent(this, PocketGuardService.class);
        intent.setAction(action);
        return PendingIntent.getForegroundService(
                this, reqCode, intent, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }

    private static boolean containsIgnoreCase(String src, String needle) {
        return src != null && needle != null
                && src.toLowerCase(Locale.ROOT).contains(needle.toLowerCase(Locale.ROOT));
    }

    @Override
    public void onDestroy() {
        isRunning = false;
        latestHealthSnapshot = null;
        mainHandler.removeCallbacksAndMessages(null);
        stopProximityMonitor(null);
        stopCallProximityMonitor();
        if (selfWatchdog != null) {
            selfWatchdog.shutdown();
            selfWatchdog = null;
        }
        dismissOverlay();
        unregisterSystemListeners();
        notifyAllSurfaces();
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }
}
