[简体中文](README.md) | English

# PocketGuard

A lightweight, pure-native Android utility (written in Java 17 with **zero third-party dependencies** and **zero network permissions**) for **rootless Keep-Alive (sleep without immediate lock)**, **pure-black OLED pocket anti-touch masking**, and **self-healing accessibility shortcuts**.

---

## Background: Why PocketGuard?

While building personal on-device and cloud-connected utilities for the **Doubao Gen-2 phone**, the native SAEP capability was disabled, while **AppFunctions** remained open—meaning custom apps that implement AppFunctions and register a `Skills.md` can be triggered directly via voice wake-up.

However, a major limitation remained: **once the screen locks, many actions triggered after voice wake-up fail due to lock-screen permission restrictions.**

**PocketGuard** was created to solve that exact problem:
- **Screen-off power saving without locking**: Dynamically manages system timeouts so your phone can turn off its display (or hide behind a pure-black OLED pocket mask) while staying unlocked—ready for voice wake-up whether in hand or in your pocket, so your assistant can launch navigation, invoke remote MCP tools, or automate local apps via accessibility.
- **Strictly offline & privacy-first**: Requests accessibility permission only for volume-key shortcuts and foreground navigation/call coordination. **Never reads contacts, declares zero network permissions, and runs 100% offline.**
- **Built for easy AI customization**: Written in clean, dependency-free native Java so any AI coding assistant can read, customize, and combine it with your own companion apps.

---

## Core Features

1. **Rootless Keep-Alive (Sleep Without Lock)**
   - Uses `WRITE_SECURE_SETTINGS` to dynamically manage `screen_off_timeout` and `lock_screen_lock_after_timeout` (e.g., 10-minute screen timeout and 2-hour delayed lock).
   - **Never modifies** `power_button_instantly_locks`, keeping your physical power button's instant lock intact.
   - Automatic crash/reboot self-healing prevents the device from ever getting stuck on the 10-second transition timeout.

2. **Pure-Black OLED Anti-Touch Mask (`#000000`)**
   - Zero-draw `#000000` full-screen overlay (`FLAG_NOT_FOCUSABLE`) that preserves underlying window focus and accessibility visibility.
   - **Dual anti-accidental unlock gestures**:
     - **Double-tap anywhere** (guarded by the proximity sensor so pocket touches cannot unlock).
     - **Invisible bottom horizontal swipe** (left-to-right >= 60% screen width in the 72%–88% Y band).

3. **Zero-Lag Physical Key Triggers & Quick Entry Points**
   - **Volume Key Shortcut**: Quick double-tap Volume Up or Volume Down triggers sleep-without-lock immediately while passing the first tap through with zero delay and silently restoring stream volumes afterwards. Optional **Vol+ & Vol- combo** mode or disabled mode is also supported.
   - **1×1 Home-Screen Widget**: One-tap sleep-without-lock directly from the launcher without Activity flashes.
   - **Quick Settings Tiles**: *Sleep Guard* (10s transition mask) and *Black Mask* (persistent OLED mask).
   - **External Broadcast Interface (`ControlReceiver`)**: Integrates cleanly with Tasker, MacroDroid, or `adb shell am broadcast`, with optional token verification.

4. **Smart Scenario Coordination**
   - **Call & VoIP Proximity Shielding**: Automatically dismisses the black mask on incoming cellular or VoIP calls (including WeChat VoIP windows and standard `AudioManager` / `TelephonyManager` call states) when out of pocket, and prevents accidental hang-ups when near the ear/pocket.
   - **Pocket Navigation Auto-Shield**: Configurable package whitelist (defaults to Google Maps, Amap/AutoNavi, and Baidu Maps) that engages the black mask after 1.5s of sustained proximity occlusion.
   - **Pocket Wake Auto-Shield** (optional): Engages the mask if the screen wakes inside a pocket for 2s.
   - **Bluetooth Audio Disconnect Auto-Lock** (optional, via Device Admin): Locks the screen automatically after a configurable delay (default 30s) if Bluetooth audio disconnects while the screen remains off.
   - **Auto-Enable System Location** (optional): Attempts to enable `location_mode=3` when Keep-Alive turns on.

5. **Self-Only Accessibility Keep-Alive**
   - Periodically and on screen-on checks whether PocketGuard's own `VolumeKeyAccessibilityService` was killed by the system and safely re-enables it via `WRITE_SECURE_SETTINGS` **without overwriting any other enabled accessibility services**.

---

## Setup & Rootless ADB Permission

Download the latest signed APK from [GitHub Releases](https://github.com/RoddinZ/PocketGuard/releases/latest) (or build from source below).

Most core features (dynamic timeout control, automatic self-revival) require `WRITE_SECURE_SETTINGS`, which only needs a one-time grant via ADB (no root required):

```bash
adb shell pm grant com.pocketguard.app android.permission.WRITE_SECURE_SETTINGS
```

You can also tap **Copy ADB Grant** inside the app's self-check section.

### Recommended In-App Permissions
1. **Display over other apps** (`SYSTEM_ALERT_WINDOW`) — required for the pure-black anti-touch mask.
2. **Battery optimization exemption** — keeps the foreground service alive in Doze.
3. **Accessibility Service** (*PocketGuard Key & Shield Service*) — required for physical key shortcuts, foreground navigation/VoIP detection, and shade collapse. *(On Android 13+, sideloaded APKs may require tapping "Allow restricted settings" in App Info -> 3-dot menu first.)*
4. **Notifications / Phone State / Bluetooth Connect** — runtime permissions for ongoing status, call state coordination, and BT disconnect auto-lock.
5. **Device Administrator** (optional) — only needed for *Lock Now* and *BT Disconnect Auto-Lock*.

---

## OEM / Chinese ROM Anti-Freeze Checklist

Aggressive background killers on custom Android ROMs (Doubao, MIUI / HyperOS, ColorOS / RealmeUI, OriginOS, HarmonyOS / MagicOS, OneUI, etc.) may freeze background services or strip accessibility bindings. To ensure reliable operation:
- Lock **PocketGuard** in the Recent Apps overview.
- Set Battery usage to **Unrestricted / No restrictions**.
- Enable **Auto-start / Secondary launch / Background activity**.
- Verify Developer Options -> **Stay awake while charging** (`stay_on_while_plugged_in`) is OFF if you want 10s sleep transition to turn off the screen while plugged in.

---

## External Broadcast API (`ControlReceiver`)

All actions are sent to `com.pocketguard.app/.ControlReceiver`. If you configured a token in the app settings, pass `--es token "<your_token>"`.

| Action | Description |
| :--- | :--- |
| `com.pocketguard.app.action.ENABLE_KEEP_ALIVE` | Enable Keep-Alive mode |
| `com.pocketguard.app.action.DISABLE_KEEP_ALIVE` | Disable Keep-Alive and restore baseline settings |
| `com.pocketguard.app.action.SLEEP_NOW` | Trigger 10s transition mask + sleep-without-lock |
| `com.pocketguard.app.action.SHOW_MASK` | Show persistent `#000000` black mask |
| `com.pocketguard.app.action.HIDE_MASK` | Dismiss active black mask |
| `com.pocketguard.app.action.TEMP_SUSPEND_GUARD` | Suspend shielding temporarily (`--el timeoutMs 15000`, 1s–120s) |
| `com.pocketguard.app.action.LOCK_NOW` | Execute real `lockNow()` (requires Device Admin) |
| `com.pocketguard.app.action.SELF_CHECK_NOW` | Run self accessibility health check immediately |

Example via ADB:
```bash
adb shell am broadcast -a com.pocketguard.app.action.SLEEP_NOW -n com.pocketguard.app/.ControlReceiver
```

---

## Building from Source

Requires JDK 17 and Android SDK (Platform 35).

```bash
./gradlew assembleDebug
```

On Windows PowerShell:
```powershell
.\gradlew.bat assembleDebug
```

The debug APK will be generated at `app/build/outputs/apk/debug/app-debug.apk`.

To build a signed release APK locally, either create a gitignored `signing/keystore.properties` (`storeFile`, `storePassword`, `keyAlias`, `keyPassword`) or pass `POCKETGUARD_KEYSTORE_PATH`, `POCKETGUARD_KEYSTORE_PASSWORD`, `POCKETGUARD_KEY_ALIAS`, and `POCKETGUARD_KEY_PASSWORD` via environment variables / Gradle properties and run `./gradlew assembleRelease`.

---

## Disclaimer & License

- **Disclaimer**: This project was originally built as a personal utility on a Doubao Gen-2 device and is shared as-is for educational and personal use. Behavior around `WRITE_SECURE_SETTINGS`, Accessibility Services, and VoIP/OEM window handling has only been verified on a limited personal device setup; full compatibility across all Android versions, manufacturers, or third-party apps is **not guaranteed**.
- **License**: Released under the [MIT License](LICENSE).
