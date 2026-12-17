package com.pocketguard.app;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.hardware.Sensor;
import android.hardware.SensorEvent;
import android.hardware.SensorEventListener;
import android.hardware.SensorManager;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.VibrationEffect;
import android.os.Vibrator;
import android.os.VibratorManager;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.view.WindowManager;

import java.util.Arrays;

/**
 * Full-screen 100% pure-black (#000000) anti-touch overlay with FLAG_NOT_FOCUSABLE so underlying
 * windows keep accessibility tree visibility and input focus.
 * Supports dual unlock gestures:
 * 1. Double-tap anywhere on screen (guarded by proximity sensor so pocket touches cannot unlock).
 * 2. Invisible bottom-upper horizontal left-to-right slide (>= 60% screen width in 72%~88% Y).
 */
public final class BlackMaskOverlay {

    public static final int MODE_NONE = 0;
    public static final int MODE_TRANSITION_10S = 1;
    public static final int MODE_PERSISTENT = 2;

    public interface Callback {
        void onUnlocked(String reason);
    }

    private final Context appContext;
    private final WindowManager windowManager;
    private final SensorManager sensorManager;
    private final Sensor proximitySensor;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final Callback callback;

    private MaskView maskView;
    private int currentMode = MODE_NONE;
    private boolean proxRegistered = false;
    private volatile boolean proximityNear = false;

    private final SensorEventListener proxListener = new SensorEventListener() {
        @Override
        public void onSensorChanged(SensorEvent event) {
            if (proximitySensor == null || event.values == null || event.values.length == 0) return;
            float threshold = Math.min(proximitySensor.getMaximumRange(), 5.0f);
            proximityNear = event.values[0] < threshold;
        }

        @Override
        public void onAccuracyChanged(Sensor sensor, int accuracy) {}
    };

    public BlackMaskOverlay(Context context, Callback callback) {
        this.appContext = context.getApplicationContext();
        this.windowManager = appContext.getSystemService(WindowManager.class);
        this.sensorManager = appContext.getSystemService(SensorManager.class);
        this.proximitySensor = sensorManager != null
                ? sensorManager.getDefaultSensor(Sensor.TYPE_PROXIMITY)
                : null;
        this.callback = callback;
    }

    public int getMode() {
        return currentMode;
    }

    public boolean isShowing() {
        return maskView != null && currentMode != MODE_NONE;
    }

    public void show(int mode) {
        if (mode == MODE_NONE || windowManager == null) return;
        mainHandler.post(() -> showInternal(mode));
    }

    public void updateMode(int mode) {
        if (mode == MODE_NONE) {
            hide();
            return;
        }
        mainHandler.post(() -> {
            if (maskView == null) {
                showInternal(mode);
            } else {
                currentMode = mode;
            }
        });
    }

    public void hide() {
        mainHandler.post(this::hideInternal);
    }

    @SuppressWarnings("deprecation")
    private void showInternal(int mode) {
        if (!SystemSettingsHelper.canDrawOverlays(appContext)) {
            GuardPrefs.appendLogRes(appContext, R.string.log_mask_no_overlay);
            return;
        }
        currentMode = mode;
        registerProximityGuard();
        if (maskView != null) {
            return;
        }

        MaskView view = new MaskView(appContext);
        WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                        | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                        | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS
                        | WindowManager.LayoutParams.FLAG_FULLSCREEN,
                PixelFormat.OPAQUE
        );
        lp.gravity = Gravity.TOP | Gravity.START;
        lp.screenBrightness = 0.01f;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            lp.layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
        }
        try {
            windowManager.addView(view, lp);
            maskView = view;
        } catch (Exception e) {
            currentMode = MODE_NONE;
            unregisterProximityGuard();
            GuardPrefs.appendLogRes(appContext, R.string.log_mask_add_error_fmt, e.getMessage());
        }
    }

    private void hideInternal() {
        currentMode = MODE_NONE;
        unregisterProximityGuard();
        if (maskView != null) {
            maskView.cleanup();
            try {
                windowManager.removeViewImmediate(maskView);
            } catch (Exception ignored) {
                try {
                    windowManager.removeView(maskView);
                } catch (Exception ignored2) {
                }
            }
            maskView = null;
        }
    }

    private void registerProximityGuard() {
        if (proxRegistered || sensorManager == null || proximitySensor == null) return;
        proximityNear = false;
        proxRegistered = sensorManager.registerListener(
                proxListener, proximitySensor, SensorManager.SENSOR_DELAY_UI);
    }

    private void unregisterProximityGuard() {
        if (proxRegistered && sensorManager != null) {
            sensorManager.unregisterListener(proxListener);
        }
        proxRegistered = false;
        proximityNear = false;
    }

    @SuppressWarnings("deprecation")
    private void triggerUnlockHaptic() {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                VibratorManager vm = appContext.getSystemService(VibratorManager.class);
                if (vm != null) {
                    vm.getDefaultVibrator().vibrate(
                            VibrationEffect.createOneShot(35, VibrationEffect.DEFAULT_AMPLITUDE));
                }
            } else {
                Vibrator v = appContext.getSystemService(Vibrator.class);
                if (v != null) {
                    v.vibrate(VibrationEffect.createOneShot(35, VibrationEffect.DEFAULT_AMPLITUDE));
                }
            }
        } catch (Exception ignored) {
        }
    }

    private final class MaskView extends View {
        private boolean trackingSlide = false;
        private float startX = 0f;
        private float startY = 0f;

        private boolean tapCandidate = false;
        private float downX = 0f;
        private float downY = 0f;
        private long downTime = 0L;

        private long lastTapUpTime = 0L;
        private float lastTapX = 0f;
        private float lastTapY = 0f;

        MaskView(Context context) {
            super(context);
            setKeepScreenOn(false);
            setBackgroundColor(Color.BLACK);
        }

        @Override
        protected void onAttachedToWindow() {
            super.onAttachedToWindow();
            applyImmersiveFullscreen();
        }

        @Override
        protected void onDetachedFromWindow() {
            cleanup();
            super.onDetachedFromWindow();
        }

        void cleanup() {
            lastTapUpTime = 0L;
            tapCandidate = false;
            trackingSlide = false;
        }

        @SuppressWarnings("deprecation")
        private void applyImmersiveFullscreen() {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                WindowInsetsController controller = getWindowInsetsController();
                if (controller != null) {
                    controller.hide(WindowInsets.Type.statusBars() | WindowInsets.Type.navigationBars());
                    controller.setSystemBarsBehavior(
                            WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
                }
            } else {
                setSystemUiVisibility(SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                        | SYSTEM_UI_FLAG_FULLSCREEN
                        | SYSTEM_UI_FLAG_HIDE_NAVIGATION
                        | SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                        | SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                        | SYSTEM_UI_FLAG_LAYOUT_STABLE);
            }
        }

        @Override
        protected void onLayout(boolean changed, int left, int top, int right, int bottom) {
            super.onLayout(changed, left, top, right, bottom);
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                int w = right - left;
                int h = bottom - top;
                int bandTop = Math.round(h * 0.72f);
                int bandBottom = Math.min(Math.round(h * 0.88f), bandTop + Math.round(dp(180f)));
                int edgeBandW = Math.round(dp(44f));
                Rect leftEdge = new Rect(0, bandTop, edgeBandW, bandBottom);
                Rect rightEdge = new Rect(Math.max(0, w - edgeBandW), bandTop, w, bandBottom);
                setSystemGestureExclusionRects(Arrays.asList(leftEdge, rightEdge));
            }
        }

        @Override
        public boolean onTouchEvent(MotionEvent event) {
            int w = getWidth();
            int h = getHeight();
            if (w <= 0 || h <= 0) return true;

            float trackTop = h * 0.72f;
            float trackBottom = h * 0.88f;
            float trackLeft = dp(32f);
            float x = event.getX();
            float y = event.getY();

            switch (event.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    downX = x;
                    downY = y;
                    downTime = event.getEventTime();
                    tapCandidate = true;

                    trackingSlide = (y >= trackTop && y <= trackBottom
                            && x >= dp(20f)
                            && x <= trackLeft + w * 0.35f);
                    if (trackingSlide) {
                        startX = x;
                        startY = y;
                    }
                    return true;

                case MotionEvent.ACTION_POINTER_DOWN:
                    tapCandidate = false;
                    trackingSlide = false;
                    lastTapUpTime = 0L;
                    return true;

                case MotionEvent.ACTION_MOVE:
                    if (tapCandidate && Math.hypot(x - downX, y - downY) > dp(24f)) {
                        tapCandidate = false;
                    }
                    if (!trackingSlide) {
                        return true;
                    }
                    if (event.getPointerCount() > 1 || Math.abs(y - startY) > h * 0.14f) {
                        trackingSlide = false;
                        return true;
                    }
                    if ((x - startX) >= w * 0.60f) {
                        trackingSlide = false;
                        tapCandidate = false;
                        lastTapUpTime = 0L;
                        triggerUnlockHaptic();
                        hideInternal();
                        if (callback != null) {
                            callback.onUnlocked(appContext.getString(R.string.log_unlock_swipe));
                        }
                        return true;
                    }
                    return true;

                case MotionEvent.ACTION_UP:
                    trackingSlide = false;
                    if (tapCandidate && (event.getEventTime() - downTime) <= 220L) {
                        long upTime = event.getEventTime();
                        if (!proximityNear
                                && lastTapUpTime > 0L
                                && (upTime - lastTapUpTime) <= 380L
                                && Math.hypot(x - lastTapX, y - lastTapY) <= dp(64f)) {
                            lastTapUpTime = 0L;
                            tapCandidate = false;
                            triggerUnlockHaptic();
                            hideInternal();
                            if (callback != null) {
                                callback.onUnlocked(appContext.getString(R.string.log_unlock_double_tap));
                            }
                            return true;
                        }
                        lastTapUpTime = upTime;
                        lastTapX = x;
                        lastTapY = y;
                    }
                    tapCandidate = false;
                    return true;

                case MotionEvent.ACTION_CANCEL:
                    trackingSlide = false;
                    tapCandidate = false;
                    return true;

                default:
                    return true;
            }
        }

        @Override
        protected void onDraw(Canvas canvas) {
            canvas.drawColor(Color.BLACK);
        }

        private float dp(float v) {
            return v * getResources().getDisplayMetrics().density;
        }
    }
}
