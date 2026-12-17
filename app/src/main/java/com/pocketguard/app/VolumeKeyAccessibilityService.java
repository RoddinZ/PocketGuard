package com.pocketguard.app;

import android.accessibilityservice.AccessibilityService;
import android.media.AudioManager;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.os.VibrationEffect;
import android.os.Vibrator;
import android.os.VibratorManager;
import android.util.Log;
import android.view.KeyEvent;
import android.view.accessibility.AccessibilityEvent;

import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Lightweight AccessibilityService providing:
 * 1. Zero-lag volume-up or volume-down double-tap (or VolUp+VolDown combo) shortcut to trigger
 *    sleep-without-lock, with stream-exact delayed bidirectional volume restoration after tap #1 passes through.
 * 2. Foreground package/class observation for pocket nav auto-shield and cellular/VoIP auto-yield.
 * 3. Instant notification shade dismissal for Quick Settings tiles.
 */
public class VolumeKeyAccessibilityService extends AccessibilityService {

    private static final String TAG = "PocketGuardKey";
    private static volatile VolumeKeyAccessibilityService instance;

    private final Handler mainHandler = new Handler(Looper.getMainLooper());

    private int lastDoubleTapKeyCode = 0;
    private long lastDoubleTapDownTime = 0L;
    private int consumingSecondUpKeyCode = 0;

    private int preTapMusicVol = -1;
    private int preTapRingVol = -1;
    private int preTapNotifVol = -1;
    private int preTapRingerMode = -1;

    private boolean volUpHeld = false;
    private boolean volDownHeld = false;
    private long volUpDownTime = 0L;
    private long volDownDownTime = 0L;
    private boolean consumeComboVolUpRelease = false;
    private boolean consumeComboVolDownRelease = false;

    public static boolean isConnected() {
        return instance != null;
    }

    public static boolean collapseNotificationShade() {
        VolumeKeyAccessibilityService svc = instance;
        if (svc == null) return false;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            return svc.performGlobalAction(GLOBAL_ACTION_DISMISS_NOTIFICATION_SHADE);
        }
        return false;
    }

    @Override
    protected void onServiceConnected() {
        super.onServiceConnected();
        instance = this;
        GuardPrefs.appendLogRes(this, R.string.log_a11y_connected);
    }

    @Override
    public void onAccessibilityEvent(AccessibilityEvent event) {
        if (event == null || event.getEventType() != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
            return;
        }
        CharSequence pkgCs = event.getPackageName();
        CharSequence clsCs = event.getClassName();
        if (pkgCs == null) return;
        String pkg = pkgCs.toString();
        String cls = clsCs != null ? clsCs.toString() : "";

        // Ignore system volume dialog noise.
        if ("com.android.systemui".equals(pkg) && cls.contains("Volume")) {
            return;
        }
        if (PocketGuardService.isRunning || GuardPrefs.isKeepAliveEnabled(this)) {
            PocketGuardService.notifyForegroundWindow(this, pkg, cls);
        }
    }

    @Override
    protected boolean onKeyEvent(KeyEvent event) {
        int code = event.getKeyCode();
        if (code != KeyEvent.KEYCODE_VOLUME_DOWN && code != KeyEvent.KEYCODE_VOLUME_UP) {
            return false;
        }

        int mode = GuardPrefs.getShortcutMode(this);
        if (mode == GuardPrefs.SHORTCUT_DISABLED) {
            return false;
        }

        PowerManager pm = getSystemService(PowerManager.class);
        if (pm != null && !pm.isInteractive()) {
            resetKeyStates();
            return false;
        }
        if (PocketGuardService.isMaskShowing() || PocketGuardService.isInCallOrRinging(this)) {
            resetKeyStates();
            return false;
        }

        if (mode == GuardPrefs.SHORTCUT_VOL_COMBO) {
            return handleVolComboMode(event, code);
        }
        return handleDoubleVolMode(event, code);
    }

    private boolean handleDoubleVolMode(KeyEvent event, int code) {
        if (code != KeyEvent.KEYCODE_VOLUME_DOWN && code != KeyEvent.KEYCODE_VOLUME_UP) {
            return false;
        }
        int action = event.getAction();
        if (event.getRepeatCount() > 0) {
            lastDoubleTapKeyCode = 0;
            lastDoubleTapDownTime = 0L;
            return false;
        }

        if (action == KeyEvent.ACTION_DOWN) {
            long now = event.getEventTime();
            int windowMs = GuardPrefs.getDoublePressWindowMs(this);
            boolean sameKey = (code == lastDoubleTapKeyCode);
            long delta = (sameKey && lastDoubleTapDownTime > 0L) ? (now - lastDoubleTapDownTime) : -1L;
            String keyLabel = getString(code == KeyEvent.KEYCODE_VOLUME_UP
                    ? R.string.key_vol_up
                    : R.string.key_vol_down);
            Log.d(TAG, keyLabel + " DOWN t=" + now + " delta=" + delta + " window=" + windowMs);

            if (consumingSecondUpKeyCode == 0 && sameKey && delta >= 0L && delta <= windowMs) {
                consumingSecondUpKeyCode = code;
                lastDoubleTapKeyCode = 0;
                lastDoubleTapDownTime = 0L;
                int keyDirection = (code == KeyEvent.KEYCODE_VOLUME_UP) ? 1 : -1;
                scheduleExactVolumeRestore(keyDirection);
                triggerShortcutHaptic();
                GuardPrefs.appendLogRes(this, R.string.log_key_double_tap_fmt, keyLabel, delta);
                PocketGuardService.startAction(this, PocketGuardService.ACTION_SLEEP_NOW);
                return true;
            }
            // First press passes through immediately with zero delay; snapshot current stream volumes.
            snapshotVolumes();
            lastDoubleTapKeyCode = code;
            lastDoubleTapDownTime = now;
            return false;
        } else if (action == KeyEvent.ACTION_UP) {
            if (consumingSecondUpKeyCode == code) {
                consumingSecondUpKeyCode = 0;
                return true;
            }
            return false;
        }
        return false;
    }

    private boolean handleVolComboMode(KeyEvent event, int code) {
        int action = event.getAction();
        long now = event.getEventTime();

        if (action == KeyEvent.ACTION_DOWN) {
            if (event.getRepeatCount() > 0) {
                return false;
            }
            if (code == KeyEvent.KEYCODE_VOLUME_UP) {
                if (!volDownHeld) {
                    snapshotVolumes();
                }
                volUpHeld = true;
                volUpDownTime = now;
                if (volDownHeld && (now - volDownDownTime) <= 250L) {
                    consumeComboVolUpRelease = true;
                    scheduleExactVolumeRestore(0);
                    triggerShortcutHaptic();
                    GuardPrefs.appendLogRes(this, R.string.log_key_combo);
                    PocketGuardService.startAction(this, PocketGuardService.ACTION_SLEEP_NOW);
                    return true;
                }
            } else {
                if (!volUpHeld) {
                    snapshotVolumes();
                }
                volDownHeld = true;
                volDownDownTime = now;
                if (volUpHeld && (now - volUpDownTime) <= 250L) {
                    consumeComboVolDownRelease = true;
                    scheduleExactVolumeRestore(0);
                    triggerShortcutHaptic();
                    GuardPrefs.appendLogRes(this, R.string.log_key_combo);
                    PocketGuardService.startAction(this, PocketGuardService.ACTION_SLEEP_NOW);
                    return true;
                }
            }
            return false;
        } else if (action == KeyEvent.ACTION_UP) {
            if (code == KeyEvent.KEYCODE_VOLUME_UP) {
                volUpHeld = false;
                if (consumeComboVolUpRelease) {
                    consumeComboVolUpRelease = false;
                    return true;
                }
            } else {
                volDownHeld = false;
                if (consumeComboVolDownRelease) {
                    consumeComboVolDownRelease = false;
                    return true;
                }
            }
            return false;
        }
        return false;
    }

    private void resetKeyStates() {
        lastDoubleTapKeyCode = 0;
        lastDoubleTapDownTime = 0L;
        consumingSecondUpKeyCode = 0;
        volUpHeld = false;
        volDownHeld = false;
        consumeComboVolUpRelease = false;
        consumeComboVolDownRelease = false;
    }

    private void snapshotVolumes() {
        AudioManager am = getSystemService(AudioManager.class);
        if (am == null) return;
        try {
            preTapMusicVol = am.getStreamVolume(AudioManager.STREAM_MUSIC);
            preTapRingVol = am.getStreamVolume(AudioManager.STREAM_RING);
            preTapNotifVol = am.getStreamVolume(AudioManager.STREAM_NOTIFICATION);
            preTapRingerMode = am.getRingerMode();
        } catch (Exception ignored) {
        }
    }

    private void scheduleExactVolumeRestore(int keyDirection) {
        final int savedMusic = preTapMusicVol;
        final int savedRing = preTapRingVol;
        final int savedNotif = preTapNotifVol;
        final int savedRingerMode = preTapRingerMode;
        preTapMusicVol = -1;
        preTapRingVol = -1;
        preTapNotifVol = -1;
        preTapRingerMode = -1;

        final AtomicBoolean logged = new AtomicBoolean(false);
        Runnable restoreTask = () -> restoreIfChanged(
                savedMusic, savedRing, savedNotif, savedRingerMode, keyDirection, logged);
        mainHandler.postDelayed(restoreTask, 150L);
        mainHandler.postDelayed(restoreTask, 380L);
        mainHandler.postDelayed(restoreTask, 750L);
    }

    private void restoreIfChanged(
            int savedMusic,
            int savedRing,
            int savedNotif,
            int savedRingerMode,
            int keyDirection,
            AtomicBoolean logged) {
        AudioManager am = getSystemService(AudioManager.class);
        if (am == null) return;
        boolean restored = false;
        restored |= restoreStream(am, AudioManager.STREAM_MUSIC, savedMusic, keyDirection);
        restored |= restoreStream(am, AudioManager.STREAM_RING, savedRing, keyDirection);
        restored |= restoreStream(am, AudioManager.STREAM_NOTIFICATION, savedNotif, keyDirection);
        if (savedRing == 0
                && savedRingerMode == AudioManager.RINGER_MODE_VIBRATE
                && am.getRingerMode() != AudioManager.RINGER_MODE_VIBRATE
                && keyDirection >= 0) {
            try {
                am.setRingerMode(AudioManager.RINGER_MODE_VIBRATE);
                restored = true;
            } catch (Exception ignored) {
            }
        }
        if (restored && logged.compareAndSet(false, true)) {
            GuardPrefs.appendLogRes(this, R.string.log_key_vol_restored);
        }
    }

    private boolean restoreStream(AudioManager am, int streamType, int targetVol, int keyDirection) {
        if (targetVol < 0) return false;
        try {
            int cur = am.getStreamVolume(streamType);
            boolean shouldRestore = (keyDirection < 0 && cur < targetVol)
                    || (keyDirection > 0 && cur > targetVol)
                    || (keyDirection == 0 && cur != targetVol);
            if (shouldRestore) {
                try {
                    am.setStreamVolume(streamType, targetVol, 0);
                } catch (SecurityException se) {
                    am.adjustStreamVolume(
                            streamType,
                            cur < targetVol ? AudioManager.ADJUST_RAISE : AudioManager.ADJUST_LOWER,
                            0);
                }
                return true;
            }
        } catch (Exception ignored) {
        }
        return false;
    }

    @SuppressWarnings("deprecation")
    private void triggerShortcutHaptic() {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                VibratorManager vm = getSystemService(VibratorManager.class);
                if (vm != null) {
                    vm.getDefaultVibrator().vibrate(
                            VibrationEffect.createOneShot(25, VibrationEffect.DEFAULT_AMPLITUDE));
                }
            } else {
                Vibrator v = getSystemService(Vibrator.class);
                if (v != null) {
                    v.vibrate(VibrationEffect.createOneShot(25, VibrationEffect.DEFAULT_AMPLITUDE));
                }
            }
        } catch (Exception ignored) {
        }
    }

    @Override
    public void onInterrupt() {}

    @Override
    public void onDestroy() {
        mainHandler.removeCallbacksAndMessages(null);
        if (instance == this) {
            instance = null;
        }
        super.onDestroy();
    }
}
