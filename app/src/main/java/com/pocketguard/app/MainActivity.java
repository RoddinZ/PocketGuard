package com.pocketguard.app;

import android.Manifest;
import android.app.Activity;
import android.app.admin.DevicePolicyManager;
import android.appwidget.AppWidgetManager;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.ComponentName;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.graphics.Insets;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.provider.Settings;
import android.text.InputType;
import android.view.Gravity;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Spinner;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.List;

/**
 * Pure native configuration, permission self-check, quick triggers, and live log UI for PocketGuard.
 */
public class MainActivity extends Activity {

    private TextView tvStatus;
    private TextView tvSelfCheck;
    private TextView tvLogs;
    private Switch swKeepAlive;

    private EditText etActiveTimeoutSec;
    private EditText etLockAfterMin;
    private EditText etBaselineTimeoutSec;
    private EditText etDoublePressMs;
    private Spinner spShortcutMode;

    private CheckBox cbPocketNavShield;
    private EditText etNavWhitelist;
    private CheckBox cbPocketWakeShield;
    private CheckBox cbAutoLocation;
    private CheckBox cbBtDisconnectLock;
    private EditText etBtLockDelaySec;
    private Switch swSelfGuardEnabled;
    private EditText etSelfGuardIntervalSec;
    private EditText etControlToken;

    private Button btnMaskToggle;

    private boolean suppressSwitch = false;

    private final SharedPreferences.OnSharedPreferenceChangeListener prefListener =
            (prefs, key) -> runOnUiThread(this::refreshUi);

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setTitle(R.string.main_title);
        buildLayout();
        loadConfigIntoInputs();
        requestRuntimePermissions();
        SystemSettingsHelper.healIfStuckAtTransition(this);
        if (GuardPrefs.isKeepAliveEnabled(this)) {
            PocketGuardService.startAction(this, PocketGuardService.ACTION_START_KEEP_ALIVE);
        } else if (GuardPrefs.isAnySubsystemEnabled(this)) {
            PocketGuardService.startAction(this, PocketGuardService.ACTION_SYNC_STATE);
        }
        refreshUi();
    }

    @Override
    protected void onResume() {
        super.onResume();
        GuardPrefs.prefs(this).registerOnSharedPreferenceChangeListener(prefListener);
        refreshUi();
    }

    @Override
    protected void onPause() {
        GuardPrefs.prefs(this).unregisterOnSharedPreferenceChangeListener(prefListener);
        super.onPause();
    }

    @SuppressWarnings("deprecation")
    private void buildLayout() {
        int pad = dp(14);
        ScrollView scroll = new ScrollView(this);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(pad, pad, pad, pad);

        scroll.setOnApplyWindowInsetsListener((v, insets) -> {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                Insets sys = insets.getInsets(
                        WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
                v.setPadding(sys.left, sys.top, sys.right, sys.bottom);
            } else {
                v.setPadding(
                        insets.getSystemWindowInsetLeft(),
                        insets.getSystemWindowInsetTop(),
                        insets.getSystemWindowInsetRight(),
                        insets.getSystemWindowInsetBottom());
            }
            return insets;
        });

        // Section 1: Status card + Keep-Alive switch + Quick Actions
        tvStatus = new TextView(this);
        tvStatus.setTextSize(13.5f);
        tvStatus.setPadding(dp(10), dp(10), dp(10), dp(10));
        tvStatus.setBackgroundColor(0x18888888);
        root.addView(tvStatus, matchWrap(0, dp(10)));

        swKeepAlive = new Switch(this);
        swKeepAlive.setText(R.string.switch_keep_alive);
        swKeepAlive.setTextSize(16f);
        swKeepAlive.setOnCheckedChangeListener((buttonView, isChecked) -> {
            if (suppressSwitch) return;
            if (isChecked) {
                PocketGuardService.startAction(this, PocketGuardService.ACTION_START_KEEP_ALIVE);
            } else {
                PocketGuardService.startAction(this, PocketGuardService.ACTION_STOP_KEEP_ALIVE);
            }
            refreshUi();
        });
        root.addView(swKeepAlive, matchWrap(0, dp(10)));

        LinearLayout actionRow1 = new LinearLayout(this);
        actionRow1.setOrientation(LinearLayout.HORIZONTAL);
        Button btnSleepNow = makeButton(getString(R.string.btn_sleep_now), () ->
                PocketGuardService.startAction(this, PocketGuardService.ACTION_SLEEP_NOW));
        btnMaskToggle = makeButton(getString(R.string.btn_mask_show), () -> {
            String action = PocketGuardService.isMaskShowing()
                    ? PocketGuardService.ACTION_HIDE_MASK
                    : PocketGuardService.ACTION_SHOW_PERSISTENT_MASK;
            PocketGuardService.startAction(this, action);
        });
        actionRow1.addView(btnSleepNow, weightParams());
        actionRow1.addView(btnMaskToggle, weightParams());
        root.addView(actionRow1, matchWrap(0, dp(6)));

        LinearLayout actionRow2 = new LinearLayout(this);
        actionRow2.setOrientation(LinearLayout.HORIZONTAL);
        Button btnPinWidget = makeButton(getString(R.string.btn_pin_widget), this::pinWidget);
        Button btnLockNow = makeButton(getString(R.string.btn_lock_now), () ->
                PocketGuardService.startAction(this, PocketGuardService.ACTION_LOCK_NOW));
        actionRow2.addView(btnPinWidget, weightParams());
        actionRow2.addView(btnLockNow, weightParams());
        root.addView(actionRow2, matchWrap(0, dp(12)));

        // Section 2: Permissions & Environment Self-Check
        root.addView(makeSectionTitle(getString(R.string.section_self_check)), matchWrap(0, dp(4)));
        tvSelfCheck = new TextView(this);
        tvSelfCheck.setTextSize(12.5f);
        tvSelfCheck.setPadding(dp(10), dp(8), dp(10), dp(8));
        tvSelfCheck.setBackgroundColor(0x14888888);
        root.addView(tvSelfCheck, matchWrap(0, dp(6)));

        LinearLayout permRow1 = new LinearLayout(this);
        permRow1.setOrientation(LinearLayout.HORIZONTAL);
        permRow1.addView(makeButton(getString(R.string.btn_copy_adb), this::copyAdbGrantCommand), weightParams());
        permRow1.addView(makeButton(getString(R.string.btn_perm_overlay), this::openOverlaySettings), weightParams());
        permRow1.addView(makeButton(getString(R.string.btn_perm_battery), this::openBatteryOptimization), weightParams());
        root.addView(permRow1, matchWrap(0, dp(4)));

        LinearLayout permRow2 = new LinearLayout(this);
        permRow2.setOrientation(LinearLayout.HORIZONTAL);
        permRow2.addView(makeButton(getString(R.string.btn_perm_accessibility), this::openAccessibilitySettings), weightParams());
        permRow2.addView(makeButton(getString(R.string.btn_perm_app_info), this::openAppDetails), weightParams());
        permRow2.addView(makeButton(getString(R.string.btn_perm_location), this::handleLocationAction), weightParams());
        permRow2.addView(makeButton(getString(R.string.btn_perm_device_admin), this::openDeviceAdmin), weightParams());
        root.addView(permRow2, matchWrap(0, dp(12)));

        // Section 3: Sleep & Physical Key Parameters
        root.addView(makeSectionTitle(getString(R.string.section_sleep_key_params)), matchWrap(0, dp(6)));

        LinearLayout row1 = new LinearLayout(this);
        row1.setOrientation(LinearLayout.HORIZONTAL);
        etActiveTimeoutSec = makeNumInput(row1, getString(R.string.label_active_timeout_sec));
        etLockAfterMin = makeNumInput(row1, getString(R.string.label_lock_after_min));
        root.addView(row1, matchWrap(0, dp(6)));

        LinearLayout row2 = new LinearLayout(this);
        row2.setOrientation(LinearLayout.HORIZONTAL);
        etBaselineTimeoutSec = makeNumInput(row2, getString(R.string.label_baseline_timeout_sec));
        etDoublePressMs = makeNumInput(row2, getString(R.string.label_double_press_ms));
        root.addView(row2, matchWrap(0, dp(6)));

        root.addView(makeLabel(getString(R.string.label_shortcut_mode)));
        spShortcutMode = new Spinner(this);
        ArrayAdapter<String> adapter = new ArrayAdapter<>(
                this,
                android.R.layout.simple_spinner_dropdown_item,
                new String[]{
                        getString(R.string.shortcut_double_vol),
                        getString(R.string.shortcut_vol_combo),
                        getString(R.string.shortcut_disabled)
                }
        );
        spShortcutMode.setAdapter(adapter);
        root.addView(spShortcutMode, matchWrap(dp(2), dp(10)));

        // Section 4: Scenario Shields, Safety & Self-Guard
        root.addView(makeSectionTitle(getString(R.string.section_shields_safety)), matchWrap(0, dp(6)));

        cbPocketNavShield = new CheckBox(this);
        cbPocketNavShield.setText(R.string.cb_pocket_nav_shield);
        root.addView(cbPocketNavShield, matchWrap(0, dp(4)));

        root.addView(makeLabel(getString(R.string.label_nav_whitelist)));
        etNavWhitelist = new EditText(this);
        etNavWhitelist.setSingleLine(true);
        etNavWhitelist.setTextSize(13f);
        root.addView(etNavWhitelist, matchWrap(0, dp(6)));

        cbPocketWakeShield = new CheckBox(this);
        cbPocketWakeShield.setText(R.string.cb_pocket_wake_shield);
        root.addView(cbPocketWakeShield, matchWrap(0, dp(4)));

        cbAutoLocation = new CheckBox(this);
        cbAutoLocation.setText(R.string.cb_auto_location);
        root.addView(cbAutoLocation, matchWrap(0, dp(4)));

        cbBtDisconnectLock = new CheckBox(this);
        cbBtDisconnectLock.setText(R.string.cb_bt_disconnect_lock);
        root.addView(cbBtDisconnectLock, matchWrap(0, dp(4)));

        LinearLayout btDelayRow = new LinearLayout(this);
        btDelayRow.setOrientation(LinearLayout.HORIZONTAL);
        etBtLockDelaySec = makeNumInput(btDelayRow, getString(R.string.label_bt_lock_delay_sec));
        root.addView(btDelayRow, matchWrap(0, dp(8)));

        swSelfGuardEnabled = new Switch(this);
        swSelfGuardEnabled.setText(R.string.switch_self_guard);
        root.addView(swSelfGuardEnabled, matchWrap(0, dp(4)));

        LinearLayout selfGuardRow = new LinearLayout(this);
        selfGuardRow.setOrientation(LinearLayout.HORIZONTAL);
        selfGuardRow.setGravity(Gravity.BOTTOM);
        etSelfGuardIntervalSec = makeNumInput(selfGuardRow, getString(R.string.label_self_guard_interval_sec));
        Button btnSelfCheckNow = makeButton(getString(R.string.btn_self_check_now), () -> {
            PocketGuardService.startAction(this, PocketGuardService.ACTION_SELF_CHECK_NOW);
            Toast.makeText(this, R.string.toast_self_check_triggered, Toast.LENGTH_SHORT).show();
        });
        selfGuardRow.addView(btnSelfCheckNow, weightParams());
        root.addView(selfGuardRow, matchWrap(0, dp(8)));

        root.addView(makeLabel(getString(R.string.label_control_token)));
        etControlToken = new EditText(this);
        etControlToken.setSingleLine(true);
        etControlToken.setTextSize(13.5f);
        etControlToken.setHint(R.string.hint_control_token);
        root.addView(etControlToken, matchWrap(0, dp(10)));

        Button btnSave = makeButton(getString(R.string.btn_save_apply), () -> {
            saveInputs();
            PocketGuardService.startAction(this, PocketGuardService.ACTION_APPLY_CONFIG);
            Toast.makeText(this, R.string.toast_config_saved, Toast.LENGTH_SHORT).show();
        });
        root.addView(btnSave, matchWrap(0, dp(12)));

        // Section 5: Runtime Logs
        LinearLayout logHeader = new LinearLayout(this);
        logHeader.setOrientation(LinearLayout.HORIZONTAL);
        logHeader.setGravity(Gravity.CENTER_VERTICAL);
        TextView tvLogTitle = makeSectionTitle(getString(R.string.section_logs));
        Button btnClear = new Button(this);
        btnClear.setText(R.string.btn_clear_logs);
        btnClear.setOnClickListener(v -> GuardPrefs.clearLogs(this));
        logHeader.addView(tvLogTitle, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        logHeader.addView(btnClear);
        root.addView(logHeader, matchWrap(0, dp(4)));

        tvLogs = new TextView(this);
        tvLogs.setTextSize(11.5f);
        tvLogs.setTypeface(Typeface.MONOSPACE);
        tvLogs.setPadding(dp(8), dp(8), dp(8), dp(8));
        tvLogs.setBackgroundColor(0x14888888);
        root.addView(tvLogs, matchWrap(0, dp(16)));

        scroll.addView(root);
        setContentView(scroll);
    }

    private void loadConfigIntoInputs() {
        suppressSwitch = true;
        swKeepAlive.setChecked(GuardPrefs.isKeepAliveEnabled(this));
        suppressSwitch = false;

        etActiveTimeoutSec.setText(String.valueOf(GuardPrefs.getActiveScreenTimeoutMs(this) / 1000));
        etLockAfterMin.setText(String.valueOf(GuardPrefs.getLockAfterTimeoutMs(this) / 60000));
        etBaselineTimeoutSec.setText(String.valueOf(GuardPrefs.getBaselineScreenTimeoutMs(this) / 1000));
        etDoublePressMs.setText(String.valueOf(GuardPrefs.getDoublePressWindowMs(this)));
        spShortcutMode.setSelection(Math.max(0, Math.min(2, GuardPrefs.getShortcutMode(this))));

        cbPocketNavShield.setChecked(GuardPrefs.isPocketNavShieldEnabled(this));
        etNavWhitelist.setText(GuardPrefs.getNavWhitelistCsv(this));
        cbPocketWakeShield.setChecked(GuardPrefs.isPocketWakeShieldEnabled(this));
        cbAutoLocation.setChecked(GuardPrefs.isAutoLocationOnEnable(this));
        cbBtDisconnectLock.setChecked(GuardPrefs.isBtDisconnectLockEnabled(this));
        etBtLockDelaySec.setText(String.valueOf(GuardPrefs.getBtLockDelaySec(this)));

        swSelfGuardEnabled.setChecked(GuardPrefs.isSelfGuardEnabled(this));
        etSelfGuardIntervalSec.setText(String.valueOf(GuardPrefs.getSelfGuardIntervalSec(this)));
        etControlToken.setText(GuardPrefs.getControlToken(this));
    }

    private void saveInputs() {
        int activeSec = Math.max(10, parseIntOr(etActiveTimeoutSec.getText().toString(), 600));
        int lockAfterMin = Math.max(0, parseIntOr(etLockAfterMin.getText().toString(), 120));
        int baselineSec = Math.max(10, parseIntOr(etBaselineTimeoutSec.getText().toString(), 1800));
        int doubleMs = Math.max(180, Math.min(600, parseIntOr(etDoublePressMs.getText().toString(), 350)));
        int mode = spShortcutMode.getSelectedItemPosition();
        int btDelaySec = Math.max(5, parseIntOr(etBtLockDelaySec.getText().toString(),
                GuardPrefs.DEFAULT_BT_LOCK_DELAY_SEC));
        int selfGuardInterval = Math.max(60, parseIntOr(etSelfGuardIntervalSec.getText().toString(),
                GuardPrefs.DEFAULT_SELF_GUARD_INTERVAL_SEC));

        GuardPrefs.saveConfig(
                this,
                activeSec * 1000,
                lockAfterMin * 60_000,
                baselineSec * 1000,
                doubleMs,
                mode,
                cbPocketNavShield.isChecked(),
                etNavWhitelist.getText().toString(),
                cbPocketWakeShield.isChecked(),
                cbAutoLocation.isChecked(),
                cbBtDisconnectLock.isChecked(),
                btDelaySec,
                swSelfGuardEnabled.isChecked(),
                selfGuardInterval,
                etControlToken.getText().toString()
        );
        loadConfigIntoInputs();
    }

    private void refreshUi() {
        boolean keepAlive = GuardPrefs.isKeepAliveEnabled(this);
        suppressSwitch = true;
        swKeepAlive.setChecked(keepAlive);
        suppressSwitch = false;

        btnMaskToggle.setText(PocketGuardService.isMaskShowing()
                ? R.string.btn_mask_hide
                : R.string.btn_mask_show);

        int curScreenTimeout = SystemSettingsHelper.getScreenOffTimeout(this);
        int curLockAfter = SystemSettingsHelper.getLockAfterTimeout(this);
        int stayOn = SystemSettingsHelper.getStayOnWhilePluggedIn(this);
        int locMode = SystemSettingsHelper.getLocationMode(this);

        SelfAccessibilityGuardian.HealthSnapshot snap = PocketGuardService.latestHealthSnapshot;
        String guardText;
        if (!GuardPrefs.isSelfGuardEnabled(this)) {
            guardText = getString(R.string.status_disabled);
        } else if (snap != null) {
            guardText = snap.toDetailText(this);
        } else {
            guardText = GuardPrefs.getGuardLastSummary(this);
        }

        String stayOnStr = stayOn == 0
                ? "0"
                : getString(R.string.stay_on_warn_fmt, stayOn);
        String locStr = locMode == 0
                ? getString(R.string.loc_off_warn)
                : getString(R.string.loc_on_fmt, getString(R.string.status_on), locMode);
        String svcState = getString(PocketGuardService.isRunning
                ? R.string.status_service_online
                : R.string.status_service_standby);

        String summary = getString(R.string.status_summary_fmt,
                GuardPrefs.getLastStatus(this),
                svcState,
                curScreenTimeout / 1000,
                curLockAfter / 60000,
                stayOnStr,
                locStr,
                guardText);
        tvStatus.setText(summary);

        boolean writeSecure = SystemSettingsHelper.hasWriteSecureSettings(this);
        boolean overlay = SystemSettingsHelper.canDrawOverlays(this);
        boolean battery = SystemSettingsHelper.isIgnoringBatteryOptimizations(this);
        boolean accessEnabled = SystemSettingsHelper.isAccessibilityEnabled(this);
        boolean accessBound = VolumeKeyAccessibilityService.isConnected();
        boolean notif = Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU
                || checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED;
        boolean phone = checkSelfPermission(Manifest.permission.READ_PHONE_STATE) == PackageManager.PERMISSION_GRANTED;
        boolean btPerm = Build.VERSION.SDK_INT < Build.VERSION_CODES.S
                || checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED;
        boolean admin = SystemSettingsHelper.isDeviceAdminActive(this);

        String accessLine = getString(accessBound
                ? R.string.check_access_online
                : (accessEnabled ? R.string.check_access_frozen : R.string.check_access_off));

        String checkText = getString(R.string.check_body_fmt,
                okTag(writeSecure),
                okTag(overlay),
                okTag(battery),
                accessLine,
                okTag(notif),
                okTag(phone),
                okTag(btPerm),
                okTag(locMode != 0),
                admin ? "✅" : "⚪");
        tvSelfCheck.setText(checkText);
        tvLogs.setText(GuardPrefs.getLogs(this));
    }

    private static String okTag(boolean ok) {
        return ok ? "✅" : "❌";
    }

    private void requestRuntimePermissions() {
        List<String> req = new ArrayList<>();
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
                && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            req.add(Manifest.permission.POST_NOTIFICATIONS);
        }
        if (checkSelfPermission(Manifest.permission.READ_PHONE_STATE) != PackageManager.PERMISSION_GRANTED) {
            req.add(Manifest.permission.READ_PHONE_STATE);
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
                && checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED) {
            req.add(Manifest.permission.BLUETOOTH_CONNECT);
        }
        if (!req.isEmpty()) {
            requestPermissions(req.toArray(new String[0]), 201);
        }
    }

    private void openOverlaySettings() {
        if (SystemSettingsHelper.canDrawOverlays(this)) {
            Toast.makeText(this, R.string.toast_overlay_granted, Toast.LENGTH_SHORT).show();
            return;
        }
        try {
            Intent intent = new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                    Uri.parse("package:" + getPackageName()));
            startActivity(intent);
        } catch (Exception e) {
            Toast.makeText(this, getString(R.string.toast_open_failed_fmt, e.getMessage()),
                    Toast.LENGTH_SHORT).show();
        }
    }

    private void openBatteryOptimization() {
        if (SystemSettingsHelper.isIgnoringBatteryOptimizations(this)) {
            Toast.makeText(this, R.string.toast_battery_granted, Toast.LENGTH_SHORT).show();
            return;
        }
        try {
            Intent intent = new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                    Uri.parse("package:" + getPackageName()));
            startActivity(intent);
        } catch (Exception e) {
            Toast.makeText(this, getString(R.string.toast_open_failed_fmt, e.getMessage()),
                    Toast.LENGTH_SHORT).show();
        }
    }

    private void openAccessibilitySettings() {
        try {
            startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS));
        } catch (Exception e) {
            Toast.makeText(this, getString(R.string.toast_open_failed_fmt, e.getMessage()),
                    Toast.LENGTH_SHORT).show();
        }
    }

    private void handleLocationAction() {
        if (SystemSettingsHelper.getLocationMode(this) == 0 && SystemSettingsHelper.hasWriteSecureSettings(this)) {
            if (SystemSettingsHelper.tryEnableLocationMode(this)) {
                Toast.makeText(this, R.string.toast_location_enabled, Toast.LENGTH_SHORT).show();
                refreshUi();
                return;
            }
        }
        try {
            startActivity(new Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS));
        } catch (Exception e) {
            Toast.makeText(this, getString(R.string.toast_open_failed_fmt, e.getMessage()),
                    Toast.LENGTH_SHORT).show();
        }
    }

    private void openDeviceAdmin() {
        if (SystemSettingsHelper.isDeviceAdminActive(this)) {
            Toast.makeText(this, R.string.toast_admin_active, Toast.LENGTH_SHORT).show();
            return;
        }
        try {
            Intent intent = new Intent(DevicePolicyManager.ACTION_ADD_DEVICE_ADMIN);
            intent.putExtra(DevicePolicyManager.EXTRA_DEVICE_ADMIN,
                    new ComponentName(this, PocketDeviceAdminReceiver.class));
            intent.putExtra(DevicePolicyManager.EXTRA_ADD_EXPLANATION,
                    getString(R.string.device_admin_description));
            startActivity(intent);
        } catch (Exception e) {
            Toast.makeText(this, getString(R.string.toast_open_failed_fmt, e.getMessage()),
                    Toast.LENGTH_SHORT).show();
        }
    }

    private void openAppDetails() {
        try {
            Intent intent = new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    Uri.parse("package:" + getPackageName()));
            startActivity(intent);
        } catch (Exception e) {
            Toast.makeText(this, getString(R.string.toast_open_failed_fmt, e.getMessage()),
                    Toast.LENGTH_SHORT).show();
        }
    }

    private void copyAdbGrantCommand() {
        String cmd = "adb shell pm grant " + getPackageName()
                + " android.permission.WRITE_SECURE_SETTINGS";
        ClipboardManager cm = getSystemService(ClipboardManager.class);
        if (cm != null) {
            cm.setPrimaryClip(ClipData.newPlainText("adb_grant", cmd));
        }
        Toast.makeText(this, R.string.toast_adb_copied, Toast.LENGTH_SHORT).show();
    }

    private void pinWidget() {
        AppWidgetManager awm = getSystemService(AppWidgetManager.class);
        if (awm != null && awm.isRequestPinAppWidgetSupported()) {
            boolean requested = awm.requestPinAppWidget(
                    new ComponentName(this, PocketGuardWidgetProvider.class), null, null);
            Toast.makeText(this,
                    requested ? R.string.toast_widget_pin_requested : R.string.toast_widget_pin_unsupported,
                    Toast.LENGTH_SHORT).show();
        } else {
            Toast.makeText(this, R.string.toast_widget_pin_unsupported, Toast.LENGTH_SHORT).show();
        }
    }

    private EditText makeNumInput(LinearLayout parent, String label) {
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.addView(makeLabel(label));
        EditText et = new EditText(this);
        et.setInputType(InputType.TYPE_CLASS_NUMBER);
        et.setSingleLine(true);
        et.setTextSize(14f);
        col.addView(et);
        parent.addView(col, weightParams());
        return et;
    }

    private TextView makeSectionTitle(String text) {
        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextSize(14f);
        tv.setTypeface(null, Typeface.BOLD);
        return tv;
    }

    private TextView makeLabel(String text) {
        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextSize(12f);
        return tv;
    }

    private Button makeButton(String text, Runnable onClick) {
        Button btn = new Button(this);
        btn.setText(text);
        btn.setAllCaps(false);
        btn.setTextSize(12f);
        btn.setOnClickListener(v -> onClick.run());
        return btn;
    }

    private LinearLayout.LayoutParams matchWrap(int top, int bottom) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
        );
        lp.topMargin = top;
        lp.bottomMargin = bottom;
        return lp;
    }

    private LinearLayout.LayoutParams weightParams() {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                0,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                1f
        );
        lp.leftMargin = dp(2);
        lp.rightMargin = dp(2);
        return lp;
    }

    private int parseIntOr(String s, int fallback) {
        try {
            return Integer.parseInt(s.trim());
        } catch (Exception e) {
            return fallback;
        }
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }
}
