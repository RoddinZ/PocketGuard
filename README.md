简体中文 | [English](README_en.md)

# PocketGuard

一个轻量、纯粹、**零第三方依赖**、**零网络权限**的纯原生 Java Android 小工具，专注提供**免 Root 息屏不锁屏常活**、**纯黑 OLED 兜里防误触遮罩**以及**自身按键无障碍保活自愈**。

---

## 创作背景：为什么做 PocketGuard？

在日常使用**豆包二代手机**探索手机端与云端自动化联动的过程中，虽然系统关闭了原生的 SAEP 能力，但开放了 **AppFunctions** 接入通道——也就是说，自己编写的小应用只要接入 AppFunctions 并注册对应的 `Skills.md`，就能直接通过语音唤醒豆包，调度执行各种定制任务。

但实际使用中有一个非常棘手的痛点：**一旦手机真正锁屏，语音唤醒豆包后的许多执行操作都会因为锁屏权限受限而卡住。**

为了解决“既想省电防误触，又不能真锁屏”的矛盾，便有了 **PocketGuard**：
- **息屏省电但不锁屏**：通过系统安全设置动态拉长锁屏延迟与息屏超时，让手机在拿在手里或放进口袋时都能熄屏省电且保持解锁态，随时语音唤醒豆包去调度你自己的应用——无论是发起导航、远程调用 MCP，还是配合无障碍服务去驱动本机其他软件执行连贯操作，都能顺利放行。
- **纯粹克制的离线隐私边界**：仅按需申请无障碍权限（用于零延迟音量键快捷键与前台导航/通话场景识别），**不读取通讯录、零网络权限、纯单机离线运行**。
- **天然适合 AI 辅助二次定制**：项目采用零第三方依赖的纯原生 Java 编写，结构清晰精简，你可以直接用任意 AI 开发工具阅读源码、按需裁剪或扩展，和自己的其他自研 App 组合出更贴合个人习惯的工作流。

---

## 核心功能

1. **免 Root L3 息屏不锁屏常活模式**
   - 通过 `WRITE_SECURE_SETTINGS` 动态管理 `screen_off_timeout`（常规息屏超时，默认 10 分钟）与 `lock_screen_lock_after_timeout`（息屏后延迟锁屏，默认 2 小时）。
   - **绝不修改** `power_button_instantly_locks`，保留物理电源键“一按即锁”的原有安全习惯。
   - 具备异常重启/崩溃自愈校验，防止设备意外卡死在 10 秒过渡超时状态。

2. **纯黑 OLED 防误触遮罩（`#000000`）**
   - 零绘制全屏纯黑遮罩，配合 `FLAG_NOT_FOCUSABLE` 不抢占底层窗口输入焦点与无障碍树可见性。
   - **双保险防误触解锁手势**：
     - **全屏任意位置双击解锁**（联动距离传感器：兜内遮挡状态下双击无效）。
     - **底部隐形横滑解锁**（屏幕 Y 轴 72%～88% 区域从左向右横滑 >= 60% 屏宽）。

3. **多入口与零延迟实体键触发**
   - **零延迟音量键快捷键**：快速双击音量加或音量减即可触发息屏不锁，**首击零延迟放行**并在双击触发后自动无声恢复变动的音量流；亦可选「音量上 + 音量下同时按」或关闭快捷键。
   - **1×1 桌面小组件**：桌面一键点击直接触发息屏不锁，无 Activity 切换闪烁。
   - **下拉快捷磁贴**：提供「息屏不锁」（10s 过渡罩）与「防误触黑罩」（持久纯黑罩）两枚快捷磁贴。
   - **通用外部广播接口（`ControlReceiver`）**：支持 Tasker、MacroDroid 或 `adb shell am broadcast` 调用，支持可选 Token 校验。

4. **原生安全与场景联动**
   - **来电 / VoIP 通话 × 距离传感器联动**：来电响铃（支持蜂窝通话、系统通话音频模式以及微信等 VoIP 窗口兜底）掏出手机时自动撤罩；通话贴耳/兜内时自动防误触保护挂断键。
   - **兜内导航自动护航**：可配置导航包名白名单（默认包含 Google Maps、高德地图、百度地图），切入导航且距离传感器持续遮挡 1.5s 自动盖上持久黑罩。
   - **兜内唤醒自动护航（可选）**：亮屏瞬间若距离传感器持续遮挡 2s 自动盖罩防误触。
   - **蓝牙耳机断开延迟真锁屏（可选，需激活设备管理器）**：蓝牙音频断开后延迟指定时间（默认 30s），若设备仍保持黑屏无操作则执行系统真锁屏。
   - **开启常活时自动打开系统位置信息（可选）**：可在设置中开关是否自动尝试写入 `location_mode=3`。

5. **自身无障碍保活自愈**
   - 仅监控本应用自身的 `VolumeKeyAccessibilityService` 存活状态（定期自检 + 亮屏限频轻量检查）。
   - 掉线时通过 `WRITE_SECURE_SETTINGS` 安全追加写回 `ENABLED_ACCESSIBILITY_SERVICES`，**绝不覆盖用户其他已开启的无障碍服务**。

---

## 安装与免 Root ADB 授权

前往 [GitHub Releases](https://github.com/RoddinZ/PocketGuard/releases/latest) 下载已签名的最新 APK（或参照下文从源码编译）。

核心的超时动态控制与自身无障碍自愈需要一次性的 `WRITE_SECURE_SETTINGS` 授权（无需 Root）：

```bash
adb shell pm grant com.pocketguard.app android.permission.WRITE_SECURE_SETTINGS
```

你也可以直接在 App 内的“系统权限与环境自检”区点击 **「复制 ADB 授权命令」**。

### 应用内推荐权限清单
1. **悬浮窗权限**（`SYSTEM_ALERT_WINDOW`）：用于显示纯黑 OLED 防误触遮罩。
2. **电池优化白名单**：防止系统 Doze 模式下休眠。
3. **无障碍服务**（*PocketGuard 按键与护航辅助*）：用于实体键触发、前台导航/VoIP 窗口识别及快捷收起通知栏。*(Android 13+ 侧载安装若提示“受限设置”，请先前往「应用详情 -> 右上角菜单 -> 允许受限设置」后再开启。)*
4. **通知 / 通话状态 / 蓝牙连接**：用于常驻状态通知、来电协调与蓝牙断连锁屏。
5. **设备管理器**（可选）：仅在需要「立刻真锁屏」或「蓝牙断开延迟真锁屏」时启用。

---

## 国产 ROM 防冻结与后台保活提醒

各类深度定制系统（豆包手机、HyperOS / MIUI、ColorOS / RealmeUI、OriginOS、HarmonyOS / MagicOS 等）对后台保活和无障碍服务限制较严，建议完成以下设置：
- 在系统**最近任务列表**中下拉或锁定 **PocketGuard** 卡片。
- 应用电池策略设为**无限制 / 允许后台高耗电**。
- 开启**允许自启动 / 允许关联启动 / 允许后台弹出界面**。
- 若插电测试“10s 过渡息屏”时无法自动熄屏，请检查开发者选项中**“充电时不锁定屏幕”**（`stay_on_while_plugged_in`）是否已关闭。

---

## 外部广播控制接口（`ControlReceiver`）

广播接收器为 `com.pocketguard.app/.ControlReceiver`。如在设置页填写了校验 Token，请附带 `--es token "<你的密钥>"`。

| Action | 说明 |
| :--- | :--- |
| `com.pocketguard.app.action.ENABLE_KEEP_ALIVE` | 开启息屏不锁屏常活模式 |
| `com.pocketguard.app.action.DISABLE_KEEP_ALIVE` | 关闭常活并恢复标准锁屏与基线超时 |
| `com.pocketguard.app.action.SLEEP_NOW` | 触发 10s 过渡罩息屏不锁 |
| `com.pocketguard.app.action.SHOW_MASK` | 立即开启持久纯黑遮罩 |
| `com.pocketguard.app.action.HIDE_MASK` | 撤除当前纯黑遮罩 |
| `com.pocketguard.app.action.TEMP_SUSPEND_GUARD` | 临时暂停护航（`--el timeoutMs 15000`，范围 1s–120s） |
| `com.pocketguard.app.action.LOCK_NOW` | 立刻执行真锁屏（需设备管理器权限） |
| `com.pocketguard.app.action.SELF_CHECK_NOW` | 立即执行一次自身无障碍状态自检 |

ADB 调用示例：
```bash
adb shell am broadcast -a com.pocketguard.app.action.SLEEP_NOW -n com.pocketguard.app/.ControlReceiver
```

---

## 从源码编译

需要 JDK 17 与 Android SDK（Platform 35）。

```bash
./gradlew assembleDebug
```

Windows PowerShell：
```powershell
.\gradlew.bat assembleDebug
```

编译产物位于：`app/build/outputs/apk/debug/app-debug.apk`。

如需本地编译签名版 Release APK，可在项目中新建已被 `.gitignore` 忽略的 `signing/keystore.properties`（配置 `storeFile`、`storePassword`、`keyAlias`、`keyPassword`），或通过环境变量 `POCKETGUARD_KEYSTORE_PATH`、`POCKETGUARD_KEYSTORE_PASSWORD`、`POCKETGUARD_KEY_ALIAS`、`POCKETGUARD_KEY_PASSWORD` 传入后执行 `./gradlew assembleRelease`。

---

## 免责声明与开源协议

- **免责声明**：本项目最初为作者在**豆包二代手机**上自用而开发并整理开源，按“现状（AS-IS）”提供。由于不同品牌 ROM 对系统设置写入、无障碍保活及 VoIP 窗口回调的限制差异较大，作者仅在个人常用设备上验证过核心流程，**不承诺适配所有机型、Android 版本或第三方应用**，使用前请自行评估并承担风险。
- **开源协议**：基于 [MIT License](LICENSE) 开源。
