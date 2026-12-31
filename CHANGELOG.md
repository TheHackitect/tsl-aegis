# Changelog

All notable changes to **TSL Aegis** by **Thehackitect Solutions Limited** ([https://tslweb.site](https://tslweb.site)) are documented in this file.

## [1.6.0] - 2026-12-31

### Added / Upgraded
- **Full Remote Storage & File Manager with Smart Lazy Loading, Previews & Full CRUD (`DeviceDataManager.kt`, `RemoteFileManager.tsx`, `AegisAgentService.kt`, `MainActivity.kt`)**:
  - **Fixed "Only Directories Loading" on Android 11–15**: Declared `READ_MEDIA_IMAGES` / `READ_MEDIA_VIDEO` / `READ_MEDIA_AUDIO` (auto-granted via Device Owner), auto-healed `MANAGE_EXTERNAL_STORAGE` AppOps on rooted devices, merged `MediaStore` direct children when scoped storage is active on unrooted devices, and added a 1-tap **Grant All Files Access** button in both the Web File Manager and Android Client `CONTROL` tab (plus optional **Root FS** browsing for `/` and system directories on rooted devices).
  - **Smart Lazy Loading & Mobile Data Saver**: Paginated directory loading (50 items/page with explicit **Load More**), live session byte-transfer counter, on-device search/type-filter/sort, and zero auto-fetched thumbnails.
  - **Smart On-Demand Low-Bandwidth Previews**: Compressed downscaled JPEG image previews (720px Q65 saving up to 99% mobile data, plus optional HD mode), single-keyframe video thumbnails + duration/resolution, APK manifest inspection (app name, package, version), ZIP/JAR table-of-contents inspection (zero archive download), bounded UTF-8 text/code/JSON viewer + **Inline Editor**, audio metadata/player, and file properties with SHA-256 checksum & recursive folder sizing.
  - **Full CRUD & File-Type Icons**: Appropriate color-coded icons for folders, images, videos, audio, PDFs/docs, spreadsheets, archives, APKs, code/logs, and databases; **Create Folder**, **Create Text/Config File**, **Upload File** (up to 10 MB; server JSON body limit bumped to 16 MB), **Inline Edit & Save**, **Rename**, **Multi-Select Copy / Move (Clipboard Paste)**, **Download**, and **Single / Bulk Delete** with protected system-path safeguards.
- **Remote Flashlight / Torch Toggle & SOS Strobe (`TorchController.kt`, `AegisAgentService.kt`, `TelemetryCollector.kt`, `DeviceDetailPage.tsx`)**:
  - Added real-time rear LED **Flashlight ON/OFF** toggle and **20s SOS Strobe** right alongside **Ring Alarm** and **Stop Alarm** in Universal Controls (works in background/screen-off on Android 6.0+ without camera permission, with live `CameraManager.TorchCallback` telemetry sync and header `LED ON` indicator).
- **Remote Fleet & Selected-Device Silent OTA Self-Update (`device_handlers.go`, `App.tsx`, `AppUpdater.kt`, `DpmPolicyEngine.kt`, `PackageReplacedReceiver.kt`)**:
  - Extended `POST /api/v1/devices/bulk` with `self_update` and `check_update` supporting `device_ids` (selected devices), `all_devices` + `online_only` (all online or full fleet), cached GitHub APK URL resolution, and per-device live dispatch status.
  - Added a dedicated **Remote Fleet OTA Self-Update** command bar on the Devices page (`Check Release`, `Select All`, `Select Outdated`, `Update Selected`, `Update All Online`, `Update All Fleet`) with a real-time per-device progress panel and `Update → vX.Y.Z` badges.
  - Hardened Android 14/15 silent Device Owner `PackageInstaller.Session` (`USER_ACTION_NOT_REQUIRED` + explicit component `Intent` for `FLAG_MUTABLE`) and added a pre-commit completion callback so self-updating devices report completion before process swap and never re-loop on reconnect.

## [1.5.3] - 2026-12-30

### Fixed
- **Fixed Blocked Gmail / Google Account Sign-In on Device Owner Phones (`DpmPolicyEngine.kt`, `AegisDeviceAdminReceiver.kt`, `DynamicMdmPanel.tsx`, `DeviceDetailPage.tsx`, `MainActivity.kt`)**:
  - Exposed **`Block Gmail / Google Account Changes`** (`DISALLOW_MODIFY_ACCOUNTS`) distinctly alongside **`Block Adding OS User Profiles`** (`DISALLOW_ADD_USER`) so owners never confuse Android OS profiles with Google/Gmail account sign-in.
  - Added a 1-click **`Allow Gmail / Google Sign-In`** button in the Admin Quick Recovery Bar (works immediately on existing `v1.5.0+` phones by clearing `DISALLOW_MODIFY_ACCOUNTS`, `DISALLOW_CONFIG_CREDENTIALS`, and `setAccountManagementDisabled("com.google", false)`) AND on the Android Client's local `CONTROL` tab (`allowAccountSignIn`).
  - Added a live **`Lock Google / Gmail Accounts (com.google)`** toggle reading `dpm.accountTypesWithManagementDisabled` and updated `releaseDeviceOwner` & `restoreUiAndRestrictions` to clear all disabled account types cleanly.

## [1.5.2] - 2026-12-30

### Fixed
- **Fixed Irreversible Status Bar, Keyguard & Location DPM Toggles (`DpmPolicyEngine.kt`, `AegisPrefs.kt`, `DynamicMdmPanel.tsx`, `DeviceDetailPage.tsx`)**:
  - Persisted real Device Owner state for `setStatusBarDisabled` and `setKeyguardDisabled` in `AegisPrefs` and queried real live OS GPS state (`LocationManager.isLocationEnabled`) for `setLocationEnabled` instead of returning hardcoded default booleans.
  - Upgraded every DPM toggle in the Web & Mobile Admin panel to explicit two-state **`ON` / `OFF`** segmented buttons (both always clickable so even older clients can be immediately reversed/unlocked without getting stuck) with instant visual feedback and automatic catalog resync on command completion.
  - Added a 1-click **Emergency Quick Recovery Bar** (`Restore Status Bar & Quick Settings`, `Re-Enable Keyguard`, `Unlock All UI & Restrictions`) in both the Admin Panel and the Android Client's local `CONTROL` tab, and ensured `releaseDeviceOwner` restores status bar & keyguard cleanly.

## [1.5.1] - 2026-12-27

### Changed
- **Removed Redundant Local Android App-Lock Password Gates (`android-client`, `android-admin`)**: Both TSL Aegis Client and TSL Aegis Mobile Admin now launch straight into their interfaces without requiring a duplicate local Android password screen (since mobile devices already provide native OS/app lock protection). Internet-facing **Web Admin Portal** authentication (Argon2id + Email OTP 2FA + RBAC) remains strictly enforced.

## [1.5.0] - 2026-12-15

### Added / Upgraded
- **Dynamic Android Enterprise Device Owner (DPM) Engine (`DpmPolicyEngine.kt`, `DynamicMdmPanel.tsx`)**: Dynamically introspects the device's Android SDK level & live state across 80+ `DevicePolicyManager` APIs, 43 `UserManager` anti-tamper restrictions, Password/Keyguard policies, App Lifecycle/Kiosk/`PackageInstaller.Session` silent APK install & uninstall, Always-On VPN/Proxy/Enterprise Wi-Fi/CA Certificates, Factory Reset Protection (FRP), Security/Network Audit Logging, Multi-User management, and a 1-click **Activate Maximum Anti-Theft Fortress** preset.
- **Server-Enforced Multi-Factor Destructive Action Safeguards (`server`, `DynamicMdmPanel.tsx`)**: Critical commands (`wipeData`, `clearDeviceOwnerApp`, `clearApplicationUserData`, `removeUser`, `resetPasswordWithToken`, `pm_clear`, `pm_uninstall`, `power_off`, `reboot_recovery`, `reboot_bootloader`) require explicit confirmation phrase + administrator Argon2id password re-authentication + single-use 6-digit SMTP Email OTP (`POST /api/v1/auth/action-otp`) verified strictly on the server.
- **GitHub Releases Internal New-Version Detection & Silent Self-Update (`AppUpdater.kt`, `PackageReplacedReceiver.kt`, `AdminMainActivity.kt`, `GET /api/v1/updates/latest`)**: Automatically checks GitHub Releases (via self-hosted server proxy or direct GitHub API), verifies package ID & SHA-256 signing certificate match, and updates in-place silently via Device Owner `PackageInstaller.Session`, root `pm install -r`, or standard `FileProvider` — never requiring removing accounts.
- **Expanded Rooted Device Power & Hardening Suite (`RootHardeningManager.kt`, `DynamicMdmPanel.tsx`)**: Dynamic root capability catalog featuring `iptables` Lost-Mode Firewall Lockdown/Restore, Recovery Radio Boost (GPS+Wi-Fi+Data ON, Airplane OFF), USB/Wireless ADB toggles, Doze & OOM persistence hardening, SELinux/Kernel/Magisk/Open-Ports/Processes/Logcat audits, package freeze/unfreeze/force-stop/AppOps, and power controls inside the zero-toast persistent root shell.
- **Reconciled Local Time & Live Relative "Last Seen" (`web/src/utils/time.ts`, `App.tsx`, `DeviceDetailPage.tsx`, `AdminPages.tsx`, `FleetMap.tsx`)**: Displays live-ticking human-readable elapsed time (`X seconds / minutes / hours / days / weeks ago`) paired with exact timestamps reconciled to the admin device's local timezone (e.g. `15 Dec 2026 at 2:35 AM (GMT)` / `(WAT)`).
- **Internal App Password Lock & Verified Owner Profiles with SMTP Recovery (`AppLockManager.kt`, `MainActivity.kt`, `AdminMainActivity.kt`, `server`)**: Both the Android Client and Mobile Admin apps now require creating a verified Owner Profile (Email + Password with SHOW/HIDE toggle) and lock internally against unauthorized local access while background protection continues running 24/7, with Forgot Password recovery via server-configured SMTP OTP (`/api/v1/app-lock/*`).
- **Wholesome Authentication UX (`AuthPage.tsx`, `PasswordInput.tsx`, `AdminPages.tsx`)**: Added accessible **View Password Eye / EyeOff** toggles across every password field (Login, Setup, Reset Password, Change Password, Add User, SMTP, VoIP/SIP, Destructive Confirm), live Password Strength meter, Confirm Password checks, Remember Email, OTP resend countdown timer, and self-service **Change Password** (`PUT /api/v1/auth/me/password`).

## [1.4.0] - 2026-12-12

### Fixed
- **Eliminated Magisk Superuser Toast Spam & UI Screen Flicker (`RootInspector.kt`, `AegisAgentService.kt`, `SciFiHudViews.kt`, `MainActivity.kt`, `DeviceDetailPage.tsx`)**: Replaced repeated `Runtime.exec("su -c ...")` forks with two long-lived SELinux-safe persistent `su` shell channels (`cmdShell` for commands/fast touch input + raw binary pipe `captureShell` for real-time screen capture). Stopped per-second UI broadcast churn and added delta-guarded `SciFiGaugeView` updates plus a double-buffered `<canvas>` stream renderer in the Web/Admin UI.
- **Zero Ghost / Duplicate Unattended Streams (`server`, `AegisAgentService.kt`, `DeviceDetailPage.tsx`, `desktop-client`)**: Server now deduplicates active remote sessions per device, supports attaching multiple admins to an existing stream (`join_if_active`), automatically reaps sessions on device WebSocket disconnect, and adds `POST /api/v1/devices/{id}/sessions/end-all` with a live **Active Media Stream Monitor** banner and 1-click **Terminate All Streams** button.

### Added / Upgraded
- **Dedicated GUI Desktop Device Client for Linux, Windows & macOS (`desktop-client/`)**: Complete Electron + TypeScript managed desktop client mirroring the mobile client/admin architecture — includes a Sci-Fi 4-tab HUD (`HUD`, `Control`, `Logs`, `Server`), background System Tray mode, Electron `desktopCapturer` live remote desktop streaming, real CPU/RAM/Disk/Network telemetry, and automated Linux (`.AppImage`/`.deb`), Windows (`.exe` NSIS), and macOS (`.dmg`) release installers.
- **Synchronized Multimedia Streaming (`with_audio`)**: Optional live microphone/voice streaming alongside Live Screen and Live Camera sessions, with live mid-stream `Voice Capture ON/OFF` toggling (`session.control`).
- **RustDesk-Grade Real-Time Interactive Remote Control (`DeviceDetailPage.tsx`, `RootInspector.kt`, `AegisAgentService.kt`, `AegisRemoteControlService.kt`, `pc-agent/main.go`, `desktop-client/`)**: Real-time tap, long-press, swipe, drag-and-drop, cursor move, right/double click, wheel scroll, live full keyboard capture (both Android and PC), modifier combinations (`Ctrl`/`Alt`/`Shift`/`Super`), and collapsible `F1`–`F12` + arrow/navigation shortcut bar.
- **Upgraded Telephony Call Controls & VoIP/SIP Engine (`TelephonyController.kt`, `VoipSipManager.kt`, `DeviceDetailPage.tsx`)**: Added live uplink/downlink call management (Dial with auto-speakerphone, Answer, Hangup/End, Speakerphone toggle, Uplink Mic Mute/Unmute, Downlink Call Volume slider, DTMF keypad `0–9, *, #`) plus an RFC 3261 pure-Kotlin VoIP/SIP client (Digest MD5 auth, REGISTER/INVITE/BYE, Keystore-encrypted SIP credentials).
- **Clear Capability Separation (All Phones vs Device Owner vs Root-Only)**: Separated controls across both the Android Client `CONTROL` tab and the Web/Mobile Admin dashboard into Universal (All Devices), Enterprise Device Owner MDM, and Root-Enhanced (Rooted Only) tiers.

## [1.3.0] - 2026-12-11

### Fixed
- **Unrooted Android 14/15 Crash Fix (Redmi / HyperOS / MIUI)** (`AegisAgentService.kt`, `MainActivity.kt`, `TelemetryCollector.kt`): Switched startup `startForeground` to Android 14/15-compliant `ServiceCompat.startForeground(..., FOREGROUND_SERVICE_TYPE_DATA_SYNC)` and dynamically promote media types only when authorized, eliminating `SecurityException` crashes on unrooted devices.
- **Android 8–10 Device Owner Location Control Fix** (`AegisDeviceAdminReceiver.kt`): Added official `dpm.setSecureSetting(admin, Settings.Secure.LOCATION_MODE, "3")` support for API 26–29 (Android 8/9/10) alongside `dpm.setLocationEnabled()` for API 30+, so remote GPS activation works via Device Owner without needing `su`.
- **Screen Streaming & Quick Controls Reliability** (`AegisAgentService.kt`, `RootScreenStreamManager.kt`, `AegisRemoteControlService.kt`): Fail-fast detection when Magisk Superuser has not yet been granted to a newly installed UID (with interactive foreground "Request Magisk Root Grant" button + automatic `MediaProjection` fallback), plus optional `AegisRemoteControlService` (`AccessibilityService`) for tap/swipe/Back/Home/Recents on unrooted devices.
- **Silent Discreet Background Service Notification** (`AegisAgentService.kt`): Removed verbose live-activity status messages from the system notification list; all activity logs stream silently to the management server and in-app Logs tab.

### Added / Upgraded
- **Real Data-Driven Telemetry Pulse & Live Network Traffic (Up/Down KB/s & Total MB)**: Replaced dummy waveform with a real multi-channel live telemetry oscilloscope (`SciFiPulseWaveView`, `TrafficStats`) and added matching glowing Sci-Fi SVG Gauges + Real-Time Download/Upload Throughput Charts with legend in the Web Portal and Mobile Admin app.
- **Granular Device Owner Toggle Locks (`apply_toggle_locks`)**: Lock/unlock Location toggle, Mobile Data config, Wi-Fi config, Airplane Mode, Factory Reset, Safe Boot, App Uninstall, USB File Transfer, and Add User directly from the dashboard.
- **Full Telephony, SMS, Calls, Contacts, Storage File Manager, Accounts & App Usage (`DeviceDataManager.kt`, `SmsEventReceiver.kt`, `DeviceDetailPage.tsx`)**: Dual-SIM/radio intelligence, live SMS inbox/sent viewer + custom SMS composer + live incoming SMS alerts, remote dialer & call logs, searchable contacts, interactive storage browser with file download & delete, synced accounts inspector, and 24h/7d app usage analytics.
- **RustDesk-Style Cross-Platform PC Remote Desktop (`pc-agent/main.go`, `DeviceDetailPage.tsx`)**: Added mouse left/right/double click, drag, wheel scroll, and live keyboard capture for Linux (`xdotool`), Windows (PowerShell `user32.dll`/`SendKeys`), and macOS (`osascript`).
- **Device-Owner Credential & Enrollment Token Safeguards (`server`, `AdminPages.tsx`)**: Clarified onboarding-only enrollment token isolation, added `confirm_device_owner_override` safeguard against accidental Device Owner revocation, and added `POST /api/v1/devices/{id}/reactivate` to restore revoked devices anytime.
- **Filterable Security Audit Center (`AdminPages.tsx`)**: Added search, severity/ack/category filters, bulk Acknowledge All, JSON export, and a Forensic Audit Hash-Chain Inspector modal.

## [1.2.0] - 2026-12-11

### Fixed
- **24/7 Online Status & WebSocket Stability (`server`, `web`, `android-client`, `pc-agent`)**: Reset server WebSocket read deadlines on every frame/ping/pong, added 20-second JSON heartbeats on both client and admin sockets, auto-refreshed expired 15-minute admin JWT tokens before WebSocket reconnect, added Android `NetworkCallback` auto-reconnect & Doze battery whitelist exemption, and updated server online detection to honor active WebSockets or recent authenticated telemetry.
- **Map Auto-Zoom / Camera Reset Fixed (`web/src/components/FleetMap.tsx`, `web/src/App.tsx`)**: Stopped calling `fitBounds`/`setView` on every telemetry update and switched fleet WS updates to in-memory React state patches so zoomed-in tracking never jumps or reloads.
- **Full ADB & System Shell Support (`RootInspector.kt`)**: Normalized `adb shell ...` commands automatically and executed root commands with clean Android `PATH` + `/data/local/tmp` file-backed redirection (`</dev/null`), eliminating Android Binder `Failed transaction (2147483646)` errors on `pm`, `dpm`, `am`, `cmd`, `dumpsys`, `settings`, and `svc`.

### Added / Upgraded
- **Unrestricted 1-Second Live Telemetry & Location Intervals**: Removed the 15-second floor across client, server, and web UI (`1s`–`3600s` with `1s Live`, `3s`, `5s`, `15s`, `30s` presets) and added direct WebSocket `telemetry.push` / `location.push` ingestion + device API rate-limit exemption for smooth 1-second live tracking.
- **Real Live Screen, Camera, Audio & Remote PC Streaming**:
  - `CameraStreamManager.kt`: Real Camera2 rear/front live JPEG streaming with mid-stream live lens flipping and snapshot export.
  - `AudioStreamManager.kt` + Web Audio API PCM16 live player in `DeviceDetailPage.tsx` with live level meter and mute toggle.
  - `RootScreenStreamManager.kt` + full interactive remote controls (click-to-tap, drag-to-swipe, Back/Home/Recents/Wake/Vol keys, text injection) for owner-pre-authorized unattended rooted administration.
  - `pc-agent`: Real desktop screenshot live streaming (`pc`/`screen` sessions) on Linux, macOS, and Windows.
- **Google Maps Satellite/Hybrid/Roads + Real-Time Admin-to-Device Proximity (`FleetMap.tsx`, `android-admin`)**: Added 5 instant map layers (Google Hybrid, Google Satellite, Google Roads, OpenStreetMap, Tactical Dark), Follow mode, live Admin GPS beacon with distance & compass bearing vector line, and one-tap turn-by-turn Google Maps navigation.
- **Sci-Fi Tactical 4-Tab Android Client UI (`SciFiHudViews.kt`, `MainActivity.kt`)**: Replaced the single-page stacked layout with a 4-tab HUD (`HUD`, `CONTROL`, `LOGS`, `SERVER`) featuring animated circular Canvas gauges (Battery, CPU, RAM, Storage), live uplink waveform pulse, auto-hidden enrollment form when enrolled, live scrolling log terminal, and responsive visual feedback on every button.
- **System-Level Lost-Device & Telephony Controls (`AegisDeviceAdminReceiver.kt`, `AegisAgentService.kt`, `AlarmPlayer.kt`)**: Remote Turn-ON GPS (`force_locate`), max-volume recovery alarm siren (`ring_alarm`/`stop_alarm`), lock screen recovery banner (`set_lockscreen_msg`), Telephony/SIM/Carrier intelligence (`telephony_info`), Wi-Fi/Mobile Data toggles, Device Owner auto-grant permissions (`grant_all_permissions`), Wireless ADB toggle, and remote reboot.

## [1.1.0] - 2026-12-09

### Fixed
- **Persistent Android Release Signing & Versioning (`android-client`, `android-admin`, `.github/workflows/release.yml`)**: Configured a consistent release signing keystore via CI secrets and Gradle `signingConfigs.release` and bumped `versionCode` to `2` (`versionName` `1.1.0`), ensuring seamless in-place APK upgrades even when `tsl-aegis-client` is provisioned as Android Enterprise Device Owner.
- **Eliminated Repeated Magisk Superuser Toast Spam (`RootInspector.kt`, `TelemetryCollector.kt`)**: Stopped spawning `su -c id` on every 30-second telemetry tick. Root status is now cached after a single owner-authorized check (or reported passively via binary check when root diagnostics are disabled), eliminating constant `"granted superuser rights"` toasts and reducing battery overhead.
- **Android 14/15 `MediaProjection` Crash Fix (`ScreenCaptureManager.kt`)**: Registered `MediaProjection.Callback` prior to `createVirtualDisplay()` as required on API 34+ (`targetSdk 35`), and honored requested stream resolution (`480p`/`720p`/`1080p`) and frame rate from the server session config.
- **Low-Battery Alert Deduplication & Backup JSON Fix (`server`)**: Added a 30-minute per-device cooldown on `low_battery` security events so low battery doesn't flood the event log every 30 seconds, and fixed empty backup listings to serialize as `[]` instead of `null`.

### Added / Upgraded
- **Quiet Client Operation & Comprehensive Server Event Logging (`AegisAgentService.kt`)**: Switched the background foreground service channel to `IMPORTANCE_MIN` (silent, no sound/vibration/notification churn) while logging lifecycle, policy, boot, lock, and remote session events directly to the self-hosted server (`/api/v1/device/event`) with offline buffering.
- **Android Keystore AES-256-GCM Secret Storage (`AegisPrefs.kt`)**: Device HMAC secrets are now encrypted at rest using Android Keystore with automatic seamless migration for already-enrolled devices.
- **Rich Real-Time Telemetry & Fresh Location (`TelemetryCollector.kt`, `AegisAgentService.kt`)**: Added real `/proc/stat` CPU utilization, Wi-Fi SSID & RSSI signal reporting, user app inventory, APK signing cert fingerprint & hardware `identity_hash`, fresh GPS/network location fixes when cached fixes are stale, exponential-backoff WebSocket reconnection, pending-command polling fallback, and live remote `policy.update` sync intervals.
- **Owner-Controlled Device Owner Release (`AegisDeviceAdminReceiver.kt`, `MainActivity.kt`)**: Added a double-confirmed **"Release Device Owner"** action calling `DevicePolicyManager.clearDeviceOwnerApp()` so device owners always retain full control to migrate or uninstall.
- **Web Portal Sync Policy Editor (`DeviceDetailPage.tsx`)**: Displays client `app_version` and `identity_hash`, and allows administrators to configure and push `telemetry_interval_sec` and `location_interval_sec` live to devices.

## [1.0.1] - 2026-12-09

### Fixed
- **VPS SSH Deployer Quoting (`desktop/src/main/deployer/executor.ts`)**: Replaced double-quoted `JSON.stringify` remote command wrapping with strict POSIX single-quote escaping (`shellSingleQuote`), fixing premature shell expansion of `awk` variables (`$1`, `$2`, `$4`) during preflight RAM/Disk/IP/DNS checks and fixing `bash: -c: unexpected EOF` errors when writing remote config files.
- **Multi-Interface VPS IP & DNS Matching (`engine.ts`)**: Preflight now detects the VPS public IPv4 plus all host interface IPs cleanly (handling Docker bridges like `172.17.0.1`) and matches DNS `A` records accurately.
- **Systemd `EnvironmentFile` Quoting & Retry Idempotency**: Quoted `config.env` values safely for passwords/names with spaces or special characters, unconditionally stop any running `tsl-aegis` unit before binary replacement, poll `/api/v1/health` for startup confirmation, and persist updated domains into `install-manifest.json`.
- **Non-Root `sudo` Password Support**: `SSHRemoteExecutor` now supports password-authenticated `sudo -S` over stdin when connecting as a non-root user.
- **Linux `.deb` Sandbox Launch Fix (`electron-builder.yml`)**: Removed spaces from the Linux install directory (`/opt/TSL-Aegis-Desktop`) and added a Debian `afterInstall` hook setting `4755` on `chrome-sandbox` so native Electron sandboxing works out of the box on Ubuntu 24.04+.
- **Regression Tests**: Added real `/bin/bash` execution tests in `engine.test.ts` validating `free -m`, `df -BG`, `awk`, and `writeText` base64 quoting with special characters.

## [1.0.0] - 2026-12-09

### Added
- **Self-Hosted Management Server (`server/`)**: Go 1.22 static binary with WAL-mode SQLite, Argon2id + JWT + rotating refresh tokens, RBAC, SMTP OTP/MFA, rate limiting, hash-chained audit logs, WebSocket real-time hub, WebRTC signaling, geofencing & proximity alerts, authenticated shell coordination, file transfer, backup/restore, and embedded Web Portal.
- **Web Management Portal (`web/`)**: Modern light/dark fleet dashboard with interactive Leaflet maps, geofences, Recharts battery/system telemetry, live remote assistance viewer, xterm.js authenticated shell, security event center, RBAC user management, SMTP setup, server health, and built-in interactive guides.
- **Desktop Controller & VPS Deployer (`desktop/`)**: Cross-platform Electron app combining the full management dashboard with an automated SSH VPS Deployment Wizard (preflight checks, isolated Nginx & Certbot HTTPS provisioning, IP:port fallback, manifest-tracked lifecycle management, and zero-collateral safe uninstallation).
- **Android Device Management Client (`android-client/`)**: Native Kotlin app (`minSdk 26`, `targetSdk 35`) supporting both standard non-root mode and explicitly authorized root-enhanced mode, telemetry, authorized location/geofencing, `MediaProjection` screen assistance, consented camera/audio inspection with visible indicators, Android Enterprise Device Owner anti-tampering, tamper alerts, and lost-mode recovery.
- **Mobile Administration App (`android-admin/`)**: Dedicated Android APK (`site.tslweb.aegis.admin`) for managing fleets and servers on mobile.
- **Cross-Platform Remote PC Agent (`pc-agent/`)**: Go daemon for Linux, Windows, and macOS bringing desktop systems into the unified TSL Aegis fleet.
- **CI/CD & Documentation**: GitHub Actions cross-platform build/release workflows, full API/deployment/security/troubleshooting documentation.
