package site.tslweb.aegis.client.admin

import android.annotation.SuppressLint
import android.app.PendingIntent
import android.app.admin.DevicePolicyManager
import android.app.admin.FactoryResetProtectionPolicy
import android.app.admin.SystemUpdatePolicy
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.location.LocationManager
import android.net.ProxyInfo
import android.net.wifi.WifiConfiguration
import android.net.wifi.WifiManager
import android.net.wifi.WifiNetworkSuggestion
import android.os.Build
import android.os.UserHandle
import android.os.UserManager
import android.provider.Settings
import android.util.Base64
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import site.tslweb.aegis.client.core.AegisPrefs
import java.io.File
import java.io.FileInputStream
import java.security.SecureRandom
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * Dynamic Android Enterprise Device Owner (DevicePolicyManager + UserManager + PackageInstaller + WifiManager)
 * Policy Catalog & Remote Execution Engine for TSL Aegis v1.5.0.
 *
 * Dynamically inspects the live Android SDK level & active state of every supported enterprise policy,
 * returning a structured catalog that the Web Portal & Mobile Admin render dynamically.
 */
object DpmPolicyEngine {

    private data class RestrictionSpec(
        val key: String,
        val label: String,
        val description: String,
        val minSdk: Int = Build.VERSION_CODES.O,
        val risk: String = "normal"
    )

    private val userRestrictionSpecs = listOf(
        RestrictionSpec(UserManager.DISALLOW_FACTORY_RESET, "Block Factory Reset", "Prevents factory reset from Settings.", 21, "sensitive"),
        RestrictionSpec(UserManager.DISALLOW_SAFE_BOOT, "Block Safe Boot", "Prevents booting into Safe Mode to bypass controls.", 23),
        RestrictionSpec(UserManager.DISALLOW_CONFIG_LOCATION, "Lock Location Toggle", "Prevents turning off GPS / Location Services.", 28),
        RestrictionSpec(UserManager.DISALLOW_CONFIG_MOBILE_NETWORKS, "Lock Mobile Data Config", "Prevents altering/disabling cellular data settings.", 21),
        RestrictionSpec(UserManager.DISALLOW_CONFIG_WIFI, "Lock Wi-Fi Configuration", "Prevents altering Wi-Fi configuration.", 21),
        RestrictionSpec(UserManager.DISALLOW_AIRPLANE_MODE, "Block Airplane Mode", "Prevents enabling Airplane Mode to cut connectivity.", 28),
        RestrictionSpec(UserManager.DISALLOW_USB_FILE_TRANSFER, "Block USB File Transfer (MTP)", "Prevents file transfer over USB.", 21),
        RestrictionSpec(UserManager.DISALLOW_MOUNT_PHYSICAL_MEDIA, "Block SD Card / OTG Mount", "Blocks mounting external USB/SD storage media.", 21),
        RestrictionSpec(UserManager.DISALLOW_DEBUGGING_FEATURES, "Block USB Debugging (ADB)", "Disables ADB & developer debugging features.", 21, "sensitive"),
        RestrictionSpec(UserManager.DISALLOW_INSTALL_APPS, "Block App Installation", "Prevents installing new applications.", 21),
        RestrictionSpec(UserManager.DISALLOW_UNINSTALL_APPS, "Block All App Uninstalls", "Prevents uninstalling any application.", 21),
        RestrictionSpec(UserManager.DISALLOW_INSTALL_UNKNOWN_SOURCES, "Block Unknown Sources (User)", "Blocks sideloading APKs for current user.", 21),
        RestrictionSpec("no_install_unknown_sources_globally", "Block Unknown Sources (Global)", "Blocks sideloading APKs device-wide.", 29),
        RestrictionSpec(UserManager.DISALLOW_MODIFY_ACCOUNTS, "Block Modifying Accounts (Gmail/Google)", "Prevents signing into or removing Google/Gmail/system accounts! Turn OFF to add a new Gmail.", 21),
        RestrictionSpec(UserManager.DISALLOW_ADD_USER, "Block Adding OS User Profiles / Guests", "Prevents creating secondary/guest Android user profiles (does NOT control Gmail accounts).", 21),
        RestrictionSpec(UserManager.DISALLOW_REMOVE_USER, "Block Removing Users", "Prevents removing user profiles.", 21),
        RestrictionSpec("no_user_switch", "Block User Switching", "Prevents switching between user profiles.", 28),
        RestrictionSpec(UserManager.DISALLOW_CONFIG_TETHERING, "Block Hotspot / Tethering", "Prevents configuring Wi-Fi/USB/BT tethering.", 21),
        RestrictionSpec("no_wifi_direct", "Block Wi-Fi Direct", "Disables Wi-Fi Direct peer-to-peer sharing (API 33+).", 33),
        RestrictionSpec("no_wifi_tethering", "Block Wi-Fi Hotspot (API 33+)", "Blocks Wi-Fi tethering specifically on Android 13+.", 33),
        RestrictionSpec(UserManager.ENSURE_VERIFY_APPS, "Enforce App Verification", "Forces Play Protect / package verification.", 21),
        RestrictionSpec(UserManager.DISALLOW_NETWORK_RESET, "Block Network Settings Reset", "Prevents wiping Wi-Fi/Mobile/Bluetooth settings.", 23),
        RestrictionSpec(UserManager.DISALLOW_CONFIG_VPN, "Block VPN Configuration", "Prevents tampering with VPN profiles.", 21),
        RestrictionSpec(UserManager.DISALLOW_CONFIG_BLUETOOTH, "Lock Bluetooth Settings", "Prevents changing Bluetooth configuration.", 21),
        RestrictionSpec(UserManager.DISALLOW_BLUETOOTH, "Disable Bluetooth Completely", "Blocks Bluetooth usage system-wide.", 26),
        RestrictionSpec(UserManager.DISALLOW_CONFIG_DATE_TIME, "Lock Date & Time", "Prevents changing clock/timezone to evade policies.", 28),
        RestrictionSpec(UserManager.DISALLOW_CONFIG_CREDENTIALS, "Lock Security Certificates", "Prevents installing/removing user CA credentials.", 21),
        RestrictionSpec(UserManager.DISALLOW_APPS_CONTROL, "Block App Settings Control", "Prevents force-stopping, clearing data, or disabling apps.", 21),
        RestrictionSpec(UserManager.DISALLOW_SHARE_LOCATION, "Disable Location Sharing", "Blocks apps from sharing location.", 21),
        RestrictionSpec(UserManager.DISALLOW_DATA_ROAMING, "Block Data Roaming", "Disables cellular data roaming.", 24),
        RestrictionSpec(UserManager.DISALLOW_OUTGOING_CALLS, "Block Outgoing Phone Calls", "Disables placing outgoing voice calls.", 21),
        RestrictionSpec(UserManager.DISALLOW_SMS, "Block SMS Messaging", "Disables sending/receiving SMS.", 21),
        RestrictionSpec(UserManager.DISALLOW_ADJUST_VOLUME, "Lock Volume Controls", "Prevents muting or lowering device volume.", 21),
        RestrictionSpec(UserManager.DISALLOW_UNMUTE_MICROPHONE, "Force Mute Microphone", "Prevents unmuting the microphone.", 21),
        RestrictionSpec("disallow_camera_toggle", "Block Camera Quick Toggle", "Prevents disabling camera from Quick Settings (API 31+).", 31),
        RestrictionSpec("disallow_microphone_toggle", "Block Mic Quick Toggle", "Prevents disabling microphone from Quick Settings (API 31+).", 31),
        RestrictionSpec(UserManager.DISALLOW_CONFIG_BRIGHTNESS, "Lock Screen Brightness", "Prevents changing screen brightness.", 28),
        RestrictionSpec(UserManager.DISALLOW_CONFIG_SCREEN_TIMEOUT, "Lock Screen Timeout", "Prevents altering display sleep timeout.", 28),
        RestrictionSpec(UserManager.DISALLOW_PRINTING, "Block Printing", "Disables Android Print framework.", 28),
        RestrictionSpec(UserManager.DISALLOW_AUTOFILL, "Disable Autofill Services", "Blocks password/form autofill services.", 26),
        RestrictionSpec("no_content_capture", "Disable Content Capture", "Blocks OS screen content capture (API 29+).", 29),
        RestrictionSpec(UserManager.DISALLOW_SYSTEM_ERROR_DIALOGS, "Suppress System Error Dialogs", "Hides crash/ANR dialogs (Kiosk hardening).", 28),
        RestrictionSpec(UserManager.DISALLOW_CREATE_WINDOWS, "Block Overlay Windows", "Blocks non-system alert/toast overlay windows.", 21)
    )

    @Suppress("DEPRECATION")
    fun buildDynamicCatalog(context: Context): JSONObject {
        val dpm = context.getSystemService(Context.DEVICE_POLICY_SERVICE) as DevicePolicyManager
        val um = context.getSystemService(Context.USER_SERVICE) as UserManager
        val admin = AegisDeviceAdminReceiver.componentName(context)
        val sdk = Build.VERSION.SDK_INT
        val isDo = try { dpm.isDeviceOwnerApp(context.packageName) } catch (_: Exception) { false }
        val isAdmin = try { dpm.isAdminActive(admin) } catch (_: Exception) { false }

        val items = JSONArray()

        fun addToggle(
            id: String,
            category: String,
            label: String,
            desc: String,
            minSdk: Int,
            currentVal: Boolean,
            risk: String = "normal",
            extraParam: JSONObject? = null
        ) {
            items.put(JSONObject().apply {
                put("id", id)
                put("category", category)
                put("label", label)
                put("description", desc)
                put("kind", "toggle")
                put("min_sdk", minSdk)
                put("supported", sdk >= minSdk && isDo)
                put("current_value", currentVal)
                put("risk", risk)
                if (extraParam != null) put("params", extraParam)
            })
        }

        fun addForm(
            id: String,
            category: String,
            label: String,
            desc: String,
            minSdk: Int,
            fields: List<JSONObject>,
            risk: String = "normal",
            requiresOtp: Boolean = false,
            currentSummary: String = ""
        ) {
            items.put(JSONObject().apply {
                put("id", id)
                put("category", category)
                put("label", label)
                put("description", desc)
                put("kind", if (fields.isEmpty()) "action" else "form")
                put("min_sdk", minSdk)
                put("supported", sdk >= minSdk && isDo)
                put("risk", risk)
                put("requires_otp", requiresOtp)
                if (currentSummary.isNotEmpty()) put("current_summary", currentSummary)
                val fArr = JSONArray()
                fields.forEach { fArr.put(it) }
                put("fields", fArr)
            })
        }

        fun field(name: String, label: String, type: String = "text", placeholder: String = "", defaultVal: Any = "", options: List<String>? = null): JSONObject {
            return JSONObject().apply {
                put("name", name)
                put("label", label)
                put("type", type)
                put("placeholder", placeholder)
                put("default", defaultVal)
                if (options != null) {
                    val oArr = JSONArray()
                    options.forEach { oArr.put(it) }
                    put("options", oArr)
                }
            }
        }

        // 1. Hardware, Privacy & Core System Toggles
        val prefs = AegisPrefs(context)
        val liveLocationEnabled = runCatching {
            val lm = context.getSystemService(Context.LOCATION_SERVICE) as? LocationManager
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P && lm != null) {
                lm.isLocationEnabled
            } else {
                Settings.Secure.getInt(context.contentResolver, Settings.Secure.LOCATION_MODE, 0) != Settings.Secure.LOCATION_MODE_OFF
            }
        }.getOrDefault(false)

        addToggle("setCameraDisabled", "hardware_privacy", "Disable All Cameras", "Disables front and rear cameras system-wide.", 21,
            if (isAdmin) runCatching { dpm.getCameraDisabled(admin) }.getOrDefault(false) else false)
        addToggle("setScreenCaptureDisabled", "hardware_privacy", "Disable Screenshots & Recording", "Blocks local screenshots and screen recording.", 21,
            if (isDo) runCatching { dpm.getScreenCaptureDisabled(admin) }.getOrDefault(false) else false)
        addToggle("setStatusBarDisabled", "hardware_privacy", "Lock / Hide Status Bar & Quick Settings", "Prevents pulling down Quick Settings to toggle Wi-Fi/GPS/Airplane Mode! Fully reversible via OFF / Restore.", 23,
            if (isDo) prefs.dpmStatusBarDisabled else false, "sensitive")
        addToggle("setKeyguardDisabled", "hardware_privacy", "Disable Lock Screen Keyguard", "Bypasses keyguard (Kiosk mode use). Fully reversible via OFF.", 23,
            if (isDo) prefs.dpmKeyguardDisabled else false, "sensitive")
        addToggle("setMasterVolumeMuted", "hardware_privacy", "Mute Master Volume", "Mutes all device audio output.", 21,
            if (isDo) runCatching { dpm.isMasterVolumeMuted(admin) }.getOrDefault(false) else false)
        addToggle("setBluetoothContactSharingDisabled", "hardware_privacy", "Disable Bluetooth Contact Sharing", "Blocks sharing contacts over Bluetooth car/headset kits.", 23,
            if (isDo) runCatching { dpm.getBluetoothContactSharingDisabled(admin) }.getOrDefault(false) else false)
        addToggle("setBackupServiceEnabled", "hardware_privacy", "Cloud Backup Service Enabled", "Enable/disable Android cloud backup service.", 26,
            if (isDo) runCatching { dpm.isBackupServiceEnabled(admin) }.getOrDefault(false) else false)
        addToggle("setLocationEnabled", "hardware_privacy", "System Location (GPS) Enabled", "Remotely turns system GPS ON or OFF.", 26, liveLocationEnabled)
        addToggle("setAutoTimeEnabled", "hardware_privacy", "Enforce Automatic Network Time", "Prevents manual clock rollback.", 30,
            if (isDo && sdk >= 30) runCatching { dpm.getAutoTimeEnabled(admin) }.getOrDefault(true) else true)
        addToggle("setAutoTimeZoneEnabled", "hardware_privacy", "Enforce Automatic Time Zone", "Locks timezone to network-provided zone.", 30,
            if (isDo && sdk >= 30) runCatching { dpm.getAutoTimeZoneEnabled(admin) }.getOrDefault(true) else true)
        addToggle("setUsbDataSignalingEnabled", "hardware_privacy", "USB Data Signaling Enabled", "Turn OFF to physically disable USB data lines (charge-only port!).", 31,
            if (isDo && sdk >= 31) runCatching { dpm.isUsbDataSignalingEnabled }.getOrDefault(true) else true, "sensitive")
        addToggle("setCommonCriteriaModeEnabled", "hardware_privacy", "Common Criteria Hardened Crypto Mode", "Enables strict FIPS/CC security posture (API 30+).", 30,
            if (isDo && sdk >= 30) runCatching { dpm.isCommonCriteriaModeEnabled(admin) }.getOrDefault(false) else false)
        addToggle("setPreferentialNetworkServiceEnabled", "hardware_privacy", "5G Enterprise Slice Priority", "Enables preferential enterprise network slicing (API 31+).", 31,
            if (isDo && sdk >= 31) runCatching { dpm.isPreferentialNetworkServiceEnabled }.getOrDefault(false) else false)
        addToggle("setSecurityLoggingEnabled", "audit_logging", "Enterprise Security Event Logging", "Captures OS-level lock/unlock, ADB, cert, and boot audit logs.", 24,
            if (isDo) runCatching { dpm.isSecurityLoggingEnabled(admin) }.getOrDefault(false) else false)
        addToggle("setNetworkLoggingEnabled", "audit_logging", "Enterprise DNS & TCP Network Logging", "Logs outbound DNS lookups & TCP connections across all apps.", 26,
            if (isDo) runCatching { dpm.isNetworkLoggingEnabled(admin) }.getOrDefault(false) else false)
        addToggle("setUninstallBlockedSelf", "anti_tamper", "Block Uninstalling TSL Aegis Client", "Prevents removing TSL Aegis from Settings or ADB.", 21,
            if (isDo) runCatching { dpm.isUninstallBlocked(admin, context.packageName) }.getOrDefault(false) else false)
        addToggle("setGoogleAccountManagementDisabled", "anti_tamper", "Lock Google / Gmail Accounts (com.google)", "Blocks adding or removing Google/Gmail accounts specifically via DPM account policy. Turn OFF to sign in a new Gmail.", 21,
            if (isDo) runCatching { dpm.accountTypesWithManagementDisabled?.contains("com.google") == true }.getOrDefault(false) else false)

        // 2. Dynamic Anti-Tamper User Restrictions (43 official flags)
        for (r in userRestrictionSpecs) {
            val active = runCatching { um.hasUserRestriction(r.key) }.getOrDefault(false)
            addToggle(
                id = "restriction:${r.key}",
                category = "user_restrictions",
                label = r.label,
                desc = "${r.description} (${r.key})",
                minSdk = r.minSdk,
                currentVal = active,
                risk = r.risk,
                extraParam = JSONObject().put("restriction", r.key)
            )
        }

        // 3. Anti-Theft One-Click Fortress Preset & Emergency Restore
        addForm("applyAntiTheftFortress", "anti_tamper", "Activate Maximum Anti-Theft Fortress",
            "Applies strongest legitimate Device Owner hardening: locks GPS ON, blocks Factory Reset, Safe Boot, Airplane Mode, Wi-Fi/Data tampering, USB transfer, ADB, Uninstall, Account changes, User Switch, and enables Security Logging.",
            26, emptyList(), "sensitive")

        addForm("restoreUiAndRestrictions", "anti_tamper", "Emergency Restore: Unlock Status Bar, Keyguard & All UI Locks",
            "Immediately restores Status Bar & Quick Settings, re-enables Lockscreen Keyguard, restores Camera/Screenshots/Volume, and optionally clears all active User Restrictions.",
            23, listOf(field("clear_restrictions", "Also Clear All User Restrictions", "boolean", "", false)), "normal")

        addForm("allowAccountSignIn", "anti_tamper", "Allow Gmail / Google Account Sign-In",
            "Clears DISALLOW_MODIFY_ACCOUNTS, DISALLOW_CONFIG_CREDENTIALS, and all locked account types (com.google, etc.) so you can add a new Gmail account immediately.",
            21, emptyList(), "normal")

        addForm("setFactoryResetProtectionPolicy", "anti_tamper", "Factory Reset Protection (FRP) Accounts",
            "Bind authorized Google Account IDs so even a bootloader/recovery reset locks the thief out permanently (Android 11+).",
            30, listOf(
                field("accounts", "Authorized Google Account IDs (comma-separated)", "text", "1092837465...,account2"),
                field("enabled", "Enable FRP Lock", "boolean", "", true)
            ), "sensitive")

        addForm("setNearbyStreamingPolicies", "hardware_privacy", "Nearby Notification & App Streaming Policy",
            "Control whether notifications or apps can stream to nearby Chromebooks/PCs (Android 12+).",
            31, listOf(
                field("notification_policy", "Notification Streaming", "select", "", "disabled", listOf("disabled", "same_managed_account", "enabled")),
                field("app_policy", "App Streaming", "select", "", "disabled", listOf("disabled", "same_managed_account", "enabled"))
            ))

        addForm("setMtePolicy", "hardware_privacy", "Memory Tagging Extension (MTE) Policy",
            "Hardware memory-safety protection against exploits on ARMv9 devices (Android 14+).",
            34, listOf(field("policy", "MTE Policy", "select", "", "enabled", listOf("not_controlled", "enabled", "disabled"))))

        // 4. Password, Lock Screen & Strong Auth Policies
        val curMinLen = if (isAdmin) runCatching { dpm.getPasswordMinimumLength(admin) }.getOrDefault(0) else 0
        val curMaxFail = if (isAdmin) runCatching { dpm.getMaximumFailedPasswordsForWipe(admin) }.getOrDefault(0) else 0
        addForm("setPasswordPolicy", "password_keyguard", "Configure Password Complexity & Rules",
            "Enforce password quality, minimum length, letters/digits/symbols, expiration, history, and strong-auth timeout.",
            26, listOf(
                field("quality", "Password Quality", "select", "", "alphanumeric", listOf("unspecified", "numeric", "numeric_complex", "alphabetic", "alphanumeric", "complex")),
                field("min_length", "Minimum Length", "number", "8", maxOf(6, curMinLen)),
                field("min_letters", "Min Letters", "number", "1", 0),
                field("min_upper", "Min Uppercase", "number", "1", 0),
                field("min_lower", "Min Lowercase", "number", "1", 0),
                field("min_numeric", "Min Digits", "number", "1", 0),
                field("min_symbols", "Min Symbols", "number", "0", 0),
                field("min_non_letter", "Min Non-Letters", "number", "0", 0),
                field("history_length", "Password History Count", "number", "3", 0),
                field("expiration_days", "Expiration (days, 0=never)", "number", "0", 0),
                field("max_time_to_lock_sec", "Auto-Lock Timeout (sec, 0=unset)", "number", "60", 0),
                field("strong_auth_hours", "Strong Auth Timeout (hours, 0=unset)", "number", "72", 0),
                field("max_failed_wipe", "Max Failed Unlocks Before Wipe (0=disabled!)", "number", "0", curMaxFail)
            ), "sensitive", false, "MinLen=$curMinLen, MaxFailWipe=$curMaxFail")

        addForm("setRequiredPasswordComplexity", "password_keyguard", "Set Password Complexity Tier (API 31+)",
            "Modern Android 12+ password complexity requirement (NONE, LOW, MEDIUM, HIGH).",
            31, listOf(field("complexity", "Complexity Level", "select", "", "high", listOf("none", "low", "medium", "high"))))

        addForm("setKeyguardDisabledFeatures", "password_keyguard", "Keyguard Lockscreen Restrictions",
            "Disable lockscreen camera, notifications, fingerprint, face, trust agents, or smart lock.",
            26, listOf(
                field("disable_camera", "Block Lockscreen Camera", "boolean", "", false),
                field("disable_notifications", "Hide All Lockscreen Notifications", "boolean", "", false),
                field("disable_unredacted", "Redact Sensitive Notifications", "boolean", "", true),
                field("disable_trust_agents", "Disable Smart Lock / Trust Agents", "boolean", "", false),
                field("disable_fingerprint", "Disable Fingerprint on Lockscreen", "boolean", "", false),
                field("disable_face", "Disable Face Unlock on Lockscreen", "boolean", "", false)
            ))

        addForm("provisionResetPasswordToken", "password_keyguard", "Provision Recovery Password Reset Token",
            "Generates & stores an encrypted DPM reset token on this device so you can remotely reset the lockscreen PIN/password later if locked out.",
            26, emptyList(), "sensitive")

        addForm("resetPasswordWithToken", "password_keyguard", "Remote Reset Device Lockscreen PIN/Password",
            "Uses the provisioned DPM token to change the device lockscreen password remotely!",
            26, listOf(field("new_password", "New Lockscreen PIN/Password (4+ chars)", "password", "New PIN or Password")),
            "destructive", true)

        // 5. App Lifecycle, Kiosk & Silent PackageInstaller
        addForm("setApplicationHidden", "apps_kiosk", "Hide / Unhide Any App",
            "Completely hides or restores a package from launcher & app drawer.",
            21, listOf(
                field("package", "Package Name", "text", "com.example.app"),
                field("hidden", "Hide App", "boolean", "", true)
            ))

        addForm("setPackagesSuspended", "apps_kiosk", "Suspend / Freeze Apps",
            "Suspends one or more apps (comma-separated) so users cannot launch them.",
            24, listOf(
                field("packages", "Packages (comma-separated)", "text", "com.app1,com.app2"),
                field("suspended", "Suspend Apps", "boolean", "", true)
            ))

        addForm("setUninstallBlocked", "apps_kiosk", "Block/Allow Uninstall For Package",
            "Prevents uninstalling a specific app package.",
            21, listOf(
                field("package", "Package Name", "text", context.packageName),
                field("blocked", "Block Uninstall", "boolean", "", true)
            ))

        addForm("setUserControlDisabledPackages", "apps_kiosk", "Protected Unstoppable Packages (API 30+)",
            "Blocks Force-Stop and Clear Data in Settings for listed packages (always keep Aegis included!).",
            30, listOf(field("packages", "Packages (comma-separated)", "text", context.packageName, context.packageName)))

        addForm("setKeepUninstalledPackages", "apps_kiosk", "Keep Uninstalled APKs Cached (API 28+)",
            "Retains APK packages on device for instant silent reinstallation.",
            28, listOf(field("packages", "Packages (comma-separated)", "text", context.packageName)))

        addForm("setPermissionPolicy", "apps_kiosk", "Global Runtime Permission Policy",
            "Control default permission behavior across apps (AUTO_GRANT, PROMPT, AUTO_DENY).",
            23, listOf(field("policy", "Policy", "select", "", "auto_grant", listOf("prompt", "auto_grant", "auto_deny"))))

        addForm("setPermissionGrantState", "apps_kiosk", "Grant/Deny Specific Permission For App",
            "Silently grant or deny any Android permission for any package.",
            23, listOf(
                field("package", "Package Name", "text", context.packageName, context.packageName),
                field("permission", "Permission", "text", "android.permission.ACCESS_FINE_LOCATION"),
                field("state", "Grant State", "select", "", "granted", listOf("granted", "denied", "default"))
            ))

        addForm("setLockTaskPackages", "apps_kiosk", "Configure Kiosk / Lock-Task Mode",
            "Allowlist packages for pinned Kiosk lock-task mode and configure allowed system UI features.",
            26, listOf(
                field("packages", "Allowed Kiosk Packages (comma-separated)", "text", context.packageName, context.packageName),
                field("allow_home", "Allow Home Button", "boolean", "", false),
                field("allow_notifications", "Allow Notifications", "boolean", "", false),
                field("allow_global_actions", "Allow Power Dialog", "boolean", "", false)
            ), "sensitive")

        addForm("silentInstallApk", "apps_kiosk", "Silent Remote APK Install (PackageInstaller)",
            "Silently downloads and installs/updates an APK via official Device Owner PackageInstaller.Session — zero prompts!",
            21, listOf(field("apk_url", "Direct HTTPS APK Download URL", "text", "https://github.com/.../app.apk")), "sensitive")

        addForm("silentUninstallPackage", "apps_kiosk", "Silent Uninstall Package",
            "Silently removes a third-party app package via Device Owner PackageInstaller.",
            21, listOf(field("package", "Package Name to Uninstall", "text", "com.unwanted.app")), "sensitive")

        addForm("setDefaultSmsApplication", "apps_kiosk", "Set Default SMS Application",
            "Assigns the default SMS handler package.",
            21, listOf(field("package", "SMS App Package", "text", "com.google.android.apps.messaging")))

        addForm("setPermittedInputMethods", "apps_kiosk", "Restrict Permitted Keyboards (IMEs)",
            "Comma-separated keyboard package names (leave empty to allow all keyboards).",
            21, listOf(field("packages", "Allowed Keyboard Packages (empty = all)", "text", "")))

        addForm("setPermittedAccessibilityServices", "apps_kiosk", "Restrict Accessibility Services",
            "Comma-separated allowed Accessibility packages (leave empty to allow all).",
            21, listOf(field("packages", "Allowed Accessibility Packages (empty = all)", "text", "")))

        // 6. Network, VPN, Proxy, Wi-Fi, System Updates & Certificates
        addForm("setAlwaysOnVpnPackage", "network_certs", "Always-On VPN Enforcement",
            "Forces all traffic through a VPN package with optional kill-switch lockdown.",
            24, listOf(
                field("package", "VPN Package (empty to clear)", "text", "com.wireguard.android"),
                field("lockdown", "Block Non-VPN Traffic (Kill-Switch)", "boolean", "", true)
            ))

        addForm("setRecommendedGlobalProxy", "network_certs", "Set Recommended Global HTTP Proxy",
            "Configures enterprise HTTP proxy host & port (leave host empty to clear).",
            21, listOf(
                field("host", "Proxy Host (empty to clear)", "text", "proxy.company.com"),
                field("port", "Proxy Port", "number", "8080", 8080)
            ))

        addForm("wifiAddNetwork", "network_certs", "Provision Enterprise Wi-Fi Network",
            "Silently adds a WPA2/WPA3 Wi-Fi network profile so a lost/managed device auto-connects.",
            26, listOf(
                field("ssid", "Wi-Fi SSID", "text", "Office-Secure-WiFi"),
                field("password", "Wi-Fi Passphrase", "password", "********")
            ))

        addForm("setSystemUpdatePolicy", "network_certs", "OTA System Update Policy",
            "Control OS updates: Automatic, Postpone (30 days), or Maintenance Window (minutes from midnight).",
            23, listOf(
                field("mode", "Update Policy", "select", "", "automatic", listOf("automatic", "postpone", "windowed", "clear")),
                field("window_start_min", "Window Start (0-1439 min)", "number", "120", 120),
                field("window_end_min", "Window End (0-1439 min)", "number", "240", 240)
            ))

        addForm("installCaCert", "network_certs", "Install Trusted CA Certificate (PEM/Base64)",
            "Installs a custom enterprise Root CA certificate silently.",
            21, listOf(field("pem_or_base64", "PEM Certificate Text", "textarea", "-----BEGIN CERTIFICATE-----...")))

        addForm("removeKeyPair", "network_certs", "Remove KeyChain Alias",
            "Removes a provisioned client certificate/keypair by alias.",
            24, listOf(field("alias", "Key Alias", "text", "corp-client-cert")))

        addForm("setAffiliationIds", "network_certs", "Set Organization Affiliation IDs",
            "Comma-separated affiliation IDs for multi-user enterprise features.",
            26, listOf(field("ids", "Affiliation IDs (comma-separated)", "text", "tsl-aegis-fleet")))

        // 7. Branding, Support Messages & Account Control
        val curOrg = if (isDo) runCatching { dpm.getOrganizationName(admin)?.toString() ?: "" }.getOrDefault("") else ""
        addForm("setBrandingMessages", "branding_settings", "Organization Name & Support Messages",
            "Set organization name, lockscreen info banner, short/long admin support messages, and user session notices.",
            24, listOf(
                field("org_name", "Organization Name", "text", "Thehackitect Solutions Limited", curOrg),
                field("lockscreen_info", "Lockscreen Recovery Banner", "text", "Protected by TSL Aegis — Return to owner"),
                field("short_support", "Short Support Message", "text", "Managed by TSL Aegis Security"),
                field("long_support", "Long Support Message", "textarea", "This device is managed by Thehackitect Solutions Limited."),
                field("start_session_msg", "Start Session Message (API 28+)", "text", ""),
                field("end_session_msg", "End Session Message (API 28+)", "text", "")
            ), "normal", false, curOrg)

        addForm("setAccountManagementDisabled", "branding_settings", "Lock Account Type (e.g. com.google)",
            "Prevents adding/removing accounts of a specific account type.",
            21, listOf(
                field("account_type", "Account Type", "text", "com.google", "com.google"),
                field("disabled", "Disable Account Changes", "boolean", "", true)
            ))

        addForm("setSystemSettings", "branding_settings", "Write Global / Secure / System Setting",
            "Directly writes whitelisted Android Settings via Device Owner API.",
            21, listOf(
                field("namespace", "Settings Table", "select", "", "global", listOf("global", "secure", "system")),
                field("key", "Setting Key", "text", "stay_on_while_plugged_in"),
                field("value", "Setting Value", "text", "3")
            ))

        // 8. Security & Network Audit Logs + Bugreport + Multi-User
        addForm("retrieveSecurityLogs", "audit_logging", "Retrieve OS Security Logs",
            "Pulls recorded enterprise security events (enable Security Logging first).",
            24, emptyList())
        addForm("requestBugreport", "audit_logging", "Request System Bugreport",
            "Triggers Android Device Owner diagnostic bugreport generation.",
            24, emptyList())
        addForm("listUsers", "multi_user", "List Secondary User Profiles",
            "Enumerates secondary user profiles managed by Device Owner (API 28+).",
            28, emptyList())
        addForm("createAndManageUser", "multi_user", "Create Managed Secondary User",
            "Creates a new managed user profile on the device (API 24+).",
            24, listOf(field("name", "New User Name", "text", "Guest Managed")))
        addForm("logoutUser", "multi_user", "Logout Current Secondary User",
            "Logs out an active secondary user back to primary owner (API 28+).",
            28, emptyList())

        // 9. CRITICAL / DESTRUCTIVE COMMANDS (Server-enforced Password + Phrase + Email OTP!)
        addForm("clearApplicationUserData", "destructive", "Clear App Data (Destructive)",
            "Permanently wipes all local data & logins of a target app package.",
            28, listOf(field("package", "Package Name", "text", "com.target.app")), "destructive", true)

        addForm("uninstallAllUserCaCerts", "destructive", "Purge All User CA Certificates",
            "Removes every user-installed CA certificate from the device.",
            21, emptyList(), "destructive", true)

        addForm("removeUser", "destructive", "Remove Secondary User Profile",
            "Permanently deletes a secondary user profile by serial index.",
            21, listOf(field("user_index", "Secondary User Index (from List Users)", "number", "0", 0)), "destructive", true)

        addForm("clearDeviceOwnerApp", "destructive", "Release Device Owner Authority",
            "Permanently clears TSL Aegis as Device Owner and removes all MDM restrictions! Requires ADB/factory reset to re-provision.",
            21, emptyList(), "destructive", true)

        addForm("wipeData", "destructive", "FACTORY WIPE DEVICE (IRREVERSIBLE!)",
            "PERMANENTLY ERASES ALL DATA AND FACTORY RESETS THE DEVICE IMMEDIATELY. Requires admin password, confirmation phrase, and email OTP!",
            21, listOf(
                field("wipe_external_storage", "Also Erase SD Card / External Storage", "boolean", "", false),
                field("wipe_reset_protection", "Wipe FRP Data (leave OFF to keep thief locked out!)", "boolean", "", false),
                field("reason", "Audit Reason", "text", "Device stolen - emergency remote wipe", "Remote wipe by owner")
            ), "destructive", true)

        return JSONObject().apply {
            put("sdk_int", sdk)
            put("android_release", Build.VERSION.RELEASE)
            put("is_device_owner", isDo)
            put("is_admin_active", isAdmin)
            put("total_controls", items.length())
            put("controls", items)
        }
    }

    @SuppressLint("MissingPermission")
    @Suppress("DEPRECATION")
    fun executeMethod(context: Context, method: String, params: JSONObject): Pair<Boolean, String> {
        val dpm = context.getSystemService(Context.DEVICE_POLICY_SERVICE) as DevicePolicyManager
        val admin = AegisDeviceAdminReceiver.componentName(context)
        val sdk = Build.VERSION.SDK_INT
        val isDo = runCatching { dpm.isDeviceOwnerApp(context.packageName) }.getOrDefault(false)
        val isAdmin = runCatching { dpm.isAdminActive(admin) }.getOrDefault(false)

        if (!isDo && method != "lockNow" && method != "setCameraDisabled") {
            return false to "Device Owner is NOT active on this device. Provision Device Owner to execute '$method'."
        }

        return try {
            // Dynamic User Restriction toggle (`restriction:no_factory_reset`, etc.)
            if (method.startsWith("restriction:")) {
                val rKey = params.optString("restriction", method.removePrefix("restriction:"))
                val enable = params.optBoolean("enabled", params.optBoolean("value", true))
                if (enable) {
                    if (rKey == UserManager.DISALLOW_CONFIG_LOCATION) {
                        AegisDeviceAdminReceiver.setLocationEnabled(context, true, allowRootFallback = false)
                    }
                    dpm.addUserRestriction(admin, rKey)
                    true to "UserRestriction ENABLED: $rKey"
                } else {
                    dpm.clearUserRestriction(admin, rKey)
                    true to "UserRestriction CLEARED: $rKey"
                }
            } else when (method) {
                "lockNow" -> {
                    if (!isAdmin) return false to "Device Admin not active"
                    dpm.lockNow()
                    true to "Device locked immediately via dpm.lockNow()."
                }
                "reboot" -> {
                    dpm.reboot(admin)
                    true to "Device reboot initiated via dpm.reboot()."
                }
                "wipeData" -> {
                    var flags = 0
                    if (params.optBoolean("wipe_external_storage", false)) flags = flags or DevicePolicyManager.WIPE_EXTERNAL_STORAGE
                    if (params.optBoolean("wipe_reset_protection", false)) flags = flags or DevicePolicyManager.WIPE_RESET_PROTECTION_DATA
                    val reason = params.optString("reason", "Remote factory wipe initiated by TSL Aegis owner")
                    if (sdk >= Build.VERSION_CODES.P) {
                        dpm.wipeData(flags, reason)
                    } else {
                        dpm.wipeData(flags)
                    }
                    true to "Factory wipeData(flags=$flags) executed."
                }
                "clearDeviceOwnerApp" -> AegisDeviceAdminReceiver.releaseDeviceOwner(context)
                "setCameraDisabled" -> {
                    val v = params.optBoolean("enabled", params.optBoolean("value", false))
                    dpm.setCameraDisabled(admin, v)
                    true to "Device cameras ${if (v) "DISABLED" else "ENABLED"}."
                }
                "setScreenCaptureDisabled" -> {
                    val v = params.optBoolean("enabled", params.optBoolean("value", false))
                    dpm.setScreenCaptureDisabled(admin, v)
                    true to "Local screen capture ${if (v) "DISABLED" else "ENABLED"}."
                }
                "setStatusBarDisabled" -> {
                    val v = params.optBoolean("enabled", params.optBoolean("value", false))
                    val ok = dpm.setStatusBarDisabled(admin, v)
                    if (ok) AegisPrefs(context).dpmStatusBarDisabled = v
                    ok to "Status bar & Quick Settings ${if (v) "LOCKED/HIDDEN" else "RESTORED"}."
                }
                "setKeyguardDisabled" -> {
                    val v = params.optBoolean("enabled", params.optBoolean("value", false))
                    val ok = dpm.setKeyguardDisabled(admin, v)
                    if (ok) AegisPrefs(context).dpmKeyguardDisabled = v
                    ok to "Keyguard ${if (v) "DISABLED" else "ENABLED"}."
                }
                "restoreUiAndRestrictions" -> {
                    runCatching { dpm.setStatusBarDisabled(admin, false) }
                    runCatching { dpm.setKeyguardDisabled(admin, false) }
                    runCatching { dpm.setCameraDisabled(admin, false) }
                    runCatching { dpm.setScreenCaptureDisabled(admin, false) }
                    runCatching { dpm.setMasterVolumeMuted(admin, false) }
                    runCatching { dpm.setKeyguardDisabledFeatures(admin, DevicePolicyManager.KEYGUARD_DISABLE_FEATURES_NONE) }
                    val prefs = AegisPrefs(context)
                    prefs.dpmStatusBarDisabled = false
                    prefs.dpmKeyguardDisabled = false
                    var cleared = 0
                    if (params.optBoolean("clear_restrictions", false)) {
                        for (r in userRestrictionSpecs) {
                            runCatching { dpm.clearUserRestriction(admin, r.key); cleared++ }
                        }
                        runCatching {
                            dpm.accountTypesWithManagementDisabled?.forEach { t ->
                                runCatching { dpm.setAccountManagementDisabled(admin, t, false) }
                            }
                        }
                    }
                    true to "Status bar, Quick Settings, keyguard, camera, screenshots & audio RESTORED${if (cleared > 0) " ($cleared restrictions cleared)" else ""}."
                }
                "setGoogleAccountManagementDisabled" -> {
                    val v = params.optBoolean("enabled", params.optBoolean("value", false))
                    dpm.setAccountManagementDisabled(admin, "com.google", v)
                    if (!v) {
                        runCatching { dpm.clearUserRestriction(admin, UserManager.DISALLOW_MODIFY_ACCOUNTS) }
                    }
                    true to "Google/Gmail account sign-in ${if (v) "LOCKED" else "ALLOWED (com.google + DISALLOW_MODIFY_ACCOUNTS cleared)"}."
                }
                "allowAccountSignIn" -> {
                    runCatching { dpm.clearUserRestriction(admin, UserManager.DISALLOW_MODIFY_ACCOUNTS) }
                    runCatching { dpm.clearUserRestriction(admin, UserManager.DISALLOW_CONFIG_CREDENTIALS) }
                    runCatching { dpm.setAccountManagementDisabled(admin, "com.google", false) }
                    var unlockedTypes = 0
                    runCatching {
                        dpm.accountTypesWithManagementDisabled?.forEach { t ->
                            runCatching { dpm.setAccountManagementDisabled(admin, t, false); unlockedTypes++ }
                        }
                    }
                    true to "Gmail & account sign-in UNLOCKED (cleared DISALLOW_MODIFY_ACCOUNTS, DISALLOW_CONFIG_CREDENTIALS & $unlockedTypes locked account type(s))."
                }
                "setMasterVolumeMuted" -> {
                    val v = params.optBoolean("enabled", params.optBoolean("value", false))
                    dpm.setMasterVolumeMuted(admin, v)
                    true to "Master volume ${if (v) "MUTED" else "UNMUTED"}."
                }
                "setBluetoothContactSharingDisabled" -> {
                    val v = params.optBoolean("enabled", params.optBoolean("value", false))
                    dpm.setBluetoothContactSharingDisabled(admin, v)
                    true to "Bluetooth contact sharing ${if (v) "DISABLED" else "ENABLED"}."
                }
                "setBackupServiceEnabled" -> {
                    val v = params.optBoolean("enabled", params.optBoolean("value", false))
                    dpm.setBackupServiceEnabled(admin, v)
                    true to "Cloud backup service ${if (v) "ENABLED" else "DISABLED"}."
                }
                "setLocationEnabled" -> {
                    val v = params.optBoolean("enabled", params.optBoolean("value", true))
                    AegisDeviceAdminReceiver.setLocationEnabled(context, v, allowRootFallback = true)
                }
                "setAutoTimeEnabled" -> {
                    if (sdk < 30) return false to "Requires Android 11+ (API 30)"
                    val v = params.optBoolean("enabled", params.optBoolean("value", true))
                    dpm.setAutoTimeEnabled(admin, v)
                    true to "Auto network time ${if (v) "ENFORCED" else "RELEASED"}."
                }
                "setAutoTimeZoneEnabled" -> {
                    if (sdk < 30) return false to "Requires Android 11+ (API 30)"
                    val v = params.optBoolean("enabled", params.optBoolean("value", true))
                    dpm.setAutoTimeZoneEnabled(admin, v)
                    true to "Auto time zone ${if (v) "ENFORCED" else "RELEASED"}."
                }
                "setUsbDataSignalingEnabled" -> {
                    if (sdk < 31) return false to "Requires Android 12+ (API 31)"
                    val v = params.optBoolean("enabled", params.optBoolean("value", true))
                    dpm.isUsbDataSignalingEnabled = v
                    true to "USB data signaling ${if (v) "ENABLED" else "BLOCKED (charge-only)"}."
                }
                "setCommonCriteriaModeEnabled" -> {
                    if (sdk < 30) return false to "Requires Android 11+ (API 30)"
                    val v = params.optBoolean("enabled", params.optBoolean("value", true))
                    dpm.setCommonCriteriaModeEnabled(admin, v)
                    true to "Common Criteria Mode ${if (v) "ENABLED" else "DISABLED"}."
                }
                "setPreferentialNetworkServiceEnabled" -> {
                    if (sdk < 31) return false to "Requires Android 12+ (API 31)"
                    val v = params.optBoolean("enabled", params.optBoolean("value", false))
                    dpm.isPreferentialNetworkServiceEnabled = v
                    true to "Preferential network service ${if (v) "ENABLED" else "DISABLED"}."
                }
                "setNearbyStreamingPolicies" -> {
                    if (sdk < 31) return false to "Requires Android 12+ (API 31)"
                    fun mapPol(s: String) = when (s.lowercase()) {
                        "enabled" -> DevicePolicyManager.NEARBY_STREAMING_ENABLED
                        "same_managed_account" -> DevicePolicyManager.NEARBY_STREAMING_SAME_MANAGED_ACCOUNT_ONLY
                        else -> DevicePolicyManager.NEARBY_STREAMING_DISABLED
                    }
                    val np = mapPol(params.optString("notification_policy", "disabled"))
                    val ap = mapPol(params.optString("app_policy", "disabled"))
                    dpm.nearbyNotificationStreamingPolicy = np
                    dpm.nearbyAppStreamingPolicy = ap
                    true to "Nearby streaming policies updated (notif=$np, app=$ap)."
                }
                "setMtePolicy" -> {
                    if (sdk < 34) return false to "Requires Android 14+ (API 34)"
                    val pol = when (params.optString("policy", "enabled").lowercase()) {
                        "enabled" -> DevicePolicyManager.MTE_ENABLED
                        "disabled" -> DevicePolicyManager.MTE_DISABLED
                        else -> DevicePolicyManager.MTE_NOT_CONTROLLED_BY_POLICY
                    }
                    dpm.mtePolicy = pol
                    true to "MTE policy set to $pol."
                }
                "setSecurityLoggingEnabled" -> {
                    val v = params.optBoolean("enabled", params.optBoolean("value", true))
                    dpm.setSecurityLoggingEnabled(admin, v)
                    true to "OS Security Logging ${if (v) "ENABLED" else "DISABLED"}."
                }
                "setNetworkLoggingEnabled" -> {
                    val v = params.optBoolean("enabled", params.optBoolean("value", true))
                    dpm.setNetworkLoggingEnabled(admin, v)
                    true to "OS Network Logging ${if (v) "ENABLED" else "DISABLED"}."
                }
                "setUninstallBlockedSelf" -> {
                    val v = params.optBoolean("enabled", params.optBoolean("value", true))
                    dpm.setUninstallBlocked(admin, context.packageName, v)
                    true to "TSL Aegis uninstall block ${if (v) "LOCKED" else "UNLOCKED"}."
                }
                "applyAntiTheftFortress" -> {
                    AegisDeviceAdminReceiver.setLocationEnabled(context, true, allowRootFallback = true)
                    val fortressFlags = listOf(
                        UserManager.DISALLOW_FACTORY_RESET,
                        UserManager.DISALLOW_SAFE_BOOT,
                        UserManager.DISALLOW_CONFIG_LOCATION,
                        UserManager.DISALLOW_CONFIG_MOBILE_NETWORKS,
                        UserManager.DISALLOW_CONFIG_WIFI,
                        UserManager.DISALLOW_AIRPLANE_MODE,
                        UserManager.DISALLOW_USB_FILE_TRANSFER,
                        UserManager.DISALLOW_MOUNT_PHYSICAL_MEDIA,
                        UserManager.DISALLOW_MODIFY_ACCOUNTS,
                        UserManager.DISALLOW_ADD_USER,
                        UserManager.DISALLOW_REMOVE_USER,
                        UserManager.DISALLOW_NETWORK_RESET,
                        UserManager.DISALLOW_APPS_CONTROL,
                        UserManager.ENSURE_VERIFY_APPS
                    )
                    var applied = 0
                    for (flag in fortressFlags) {
                        runCatching { dpm.addUserRestriction(admin, flag); applied++ }
                    }
                    if (sdk >= 28) runCatching { dpm.addUserRestriction(admin, "no_user_switch"); applied++ }
                    if (sdk >= 29) runCatching { dpm.addUserRestriction(admin, "no_install_unknown_sources_globally"); applied++ }
                    runCatching { dpm.setUninstallBlocked(admin, context.packageName, true) }
                    runCatching { dpm.setBackupServiceEnabled(admin, false) }
                    runCatching { dpm.setSecurityLoggingEnabled(admin, true) }
                    if (sdk >= 30) {
                        runCatching { dpm.setUserControlDisabledPackages(admin, listOf(context.packageName)) }
                        runCatching { dpm.setAutoTimeEnabled(admin, true) }
                    }
                    AegisDeviceAdminReceiver.grantAllPermissions(context, allowRootFallback = true)
                    true to "Anti-Theft Fortress ACTIVE: $applied OS restrictions locked, Aegis uninstall/force-stop blocked, GPS locked ON, Security Logging active, all permissions granted."
                }
                "setFactoryResetProtectionPolicy" -> {
                    if (sdk < 30) return false to "Factory Reset Protection Policy requires Android 11+ (API 30)."
                    val raw = params.optString("accounts", "").trim()
                    val enabled = params.optBoolean("enabled", true)
                    val list = raw.split(",").map { it.trim() }.filter { it.isNotEmpty() }
                    if (list.isEmpty()) {
                        dpm.setFactoryResetProtectionPolicy(admin, null)
                        true to "Factory Reset Protection policy cleared."
                    } else {
                        val policy = FactoryResetProtectionPolicy.Builder()
                            .setFactoryResetProtectionAccounts(list)
                            .setFactoryResetProtectionEnabled(enabled)
                            .build()
                        dpm.setFactoryResetProtectionPolicy(admin, policy)
                        true to "Factory Reset Protection bound to ${list.size} Google Account ID(s) (enabled=$enabled)."
                    }
                }
                "setPasswordPolicy" -> {
                    val quality = when (params.optString("quality", "alphanumeric").lowercase()) {
                        "numeric" -> DevicePolicyManager.PASSWORD_QUALITY_NUMERIC
                        "numeric_complex" -> DevicePolicyManager.PASSWORD_QUALITY_NUMERIC_COMPLEX
                        "alphabetic" -> DevicePolicyManager.PASSWORD_QUALITY_ALPHABETIC
                        "alphanumeric" -> DevicePolicyManager.PASSWORD_QUALITY_ALPHANUMERIC
                        "complex" -> DevicePolicyManager.PASSWORD_QUALITY_COMPLEX
                        else -> DevicePolicyManager.PASSWORD_QUALITY_UNSPECIFIED
                    }
                    dpm.setPasswordQuality(admin, quality)
                    val minLen = params.optInt("min_length", 0)
                    if (minLen > 0) dpm.setPasswordMinimumLength(admin, minLen)
                    val ml = params.optInt("min_letters", 0); if (ml > 0) dpm.setPasswordMinimumLetters(admin, ml)
                    val mu = params.optInt("min_upper", 0); if (mu > 0) dpm.setPasswordMinimumUpperCase(admin, mu)
                    val mlo = params.optInt("min_lower", 0); if (mlo > 0) dpm.setPasswordMinimumLowerCase(admin, mlo)
                    val mn = params.optInt("min_numeric", 0); if (mn > 0) dpm.setPasswordMinimumNumeric(admin, mn)
                    val ms = params.optInt("min_symbols", 0); if (ms > 0) dpm.setPasswordMinimumSymbols(admin, ms)
                    val mnl = params.optInt("min_non_letter", 0); if (mnl > 0) dpm.setPasswordMinimumNonLetter(admin, mnl)
                    val hist = params.optInt("history_length", 0); if (hist >= 0) dpm.setPasswordHistoryLength(admin, hist)
                    val expDays = params.optLong("expiration_days", 0L)
                    dpm.setPasswordExpirationTimeout(admin, if (expDays > 0) expDays * 86_400_000L else 0L)
                    val lockSec = params.optLong("max_time_to_lock_sec", 0L)
                    if (lockSec >= 0) dpm.setMaximumTimeToLock(admin, lockSec * 1000L)
                    val strongHrs = params.optLong("strong_auth_hours", 0L)
                    if (strongHrs > 0) dpm.setRequiredStrongAuthTimeout(admin, strongHrs * 3_600_000L)
                    val maxFail = params.optInt("max_failed_wipe", 0)
                    dpm.setMaximumFailedPasswordsForWipe(admin, maxFail)
                    true to "Password policy enforced (minLen=$minLen, maxFailWipe=$maxFail)."
                }
                "setRequiredPasswordComplexity" -> {
                    if (sdk < 31) return false to "Requires Android 12+ (API 31)"
                    val c = when (params.optString("complexity", "high").lowercase()) {
                        "low" -> DevicePolicyManager.PASSWORD_COMPLEXITY_LOW
                        "medium" -> DevicePolicyManager.PASSWORD_COMPLEXITY_MEDIUM
                        "high" -> DevicePolicyManager.PASSWORD_COMPLEXITY_HIGH
                        else -> DevicePolicyManager.PASSWORD_COMPLEXITY_NONE
                    }
                    dpm.requiredPasswordComplexity = c
                    true to "Required password complexity set to $c."
                }
                "setKeyguardDisabledFeatures" -> {
                    var flags = DevicePolicyManager.KEYGUARD_DISABLE_FEATURES_NONE
                    if (params.optBoolean("disable_camera", false)) flags = flags or DevicePolicyManager.KEYGUARD_DISABLE_SECURE_CAMERA
                    if (params.optBoolean("disable_notifications", false)) flags = flags or DevicePolicyManager.KEYGUARD_DISABLE_SECURE_NOTIFICATIONS
                    if (params.optBoolean("disable_unredacted", false)) flags = flags or DevicePolicyManager.KEYGUARD_DISABLE_UNREDACTED_NOTIFICATIONS
                    if (params.optBoolean("disable_trust_agents", false)) flags = flags or DevicePolicyManager.KEYGUARD_DISABLE_TRUST_AGENTS
                    if (params.optBoolean("disable_fingerprint", false)) flags = flags or DevicePolicyManager.KEYGUARD_DISABLE_FINGERPRINT
                    if (sdk >= 28 && params.optBoolean("disable_face", false)) flags = flags or DevicePolicyManager.KEYGUARD_DISABLE_FACE
                    dpm.setKeyguardDisabledFeatures(admin, flags)
                    true to "Keyguard disabled features mask applied ($flags)."
                }
                "provisionResetPasswordToken" -> {
                    val token = ByteArray(32).also { SecureRandom().nextBytes(it) }
                    val ok = dpm.setResetPasswordToken(admin, token)
                    if (ok) {
                        AegisPrefs(context).resetPasswordTokenB64 = Base64.encodeToString(token, Base64.NO_WRAP)
                        val active = dpm.isResetPasswordTokenActive(admin)
                        true to "Reset password token provisioned (active=$active). ${if (!active) "Unlock screen once to activate token." else "Ready for remote password reset."}"
                    } else {
                        false to "OS rejected setResetPasswordToken."
                    }
                }
                "resetPasswordWithToken" -> {
                    val newPass = params.optString("new_password", "")
                    if (newPass.length < 4) return false to "new_password must be at least 4 characters."
                    val b64 = AegisPrefs(context).resetPasswordTokenB64
                    if (b64.isEmpty()) return false to "No reset password token provisioned yet. Run 'Provision Recovery Password Reset Token' first."
                    val token = Base64.decode(b64, Base64.NO_WRAP)
                    val ok = dpm.resetPasswordWithToken(admin, newPass, token, 0)
                    ok to if (ok) "Device lockscreen password reset successfully!" else "resetPasswordWithToken returned false (ensure token is activated by unlocking once)."
                }
                "setApplicationHidden" -> {
                    val pkg = params.optString("package", "").trim()
                    val hidden = params.optBoolean("hidden", true)
                    if (pkg.isEmpty()) return false to "package required"
                    val ok = dpm.setApplicationHidden(admin, pkg, hidden)
                    ok to "Package $pkg hidden=$hidden (result=$ok)."
                }
                "setPackagesSuspended" -> {
                    val pkgs = params.optString("packages", "").split(",").map { it.trim() }.filter { it.isNotEmpty() }.toTypedArray()
                    val susp = params.optBoolean("suspended", true)
                    if (pkgs.isEmpty()) return false to "packages required"
                    val failed = dpm.setPackagesSuspended(admin, pkgs, susp)
                    true to "Suspended=$susp for ${pkgs.size} pkg(s). Failed: ${failed.joinToString().ifEmpty { "none" }}."
                }
                "setUninstallBlocked" -> {
                    val pkg = params.optString("package", "").trim()
                    val blocked = params.optBoolean("blocked", true)
                    if (pkg.isEmpty()) return false to "package required"
                    dpm.setUninstallBlocked(admin, pkg, blocked)
                    true to "Uninstall blocked=$blocked for $pkg."
                }
                "setUserControlDisabledPackages" -> {
                    if (sdk < 30) return false to "Requires Android 11+ (API 30)"
                    val pkgs = params.optString("packages", "").split(",").map { it.trim() }.filter { it.isNotEmpty() }
                    dpm.setUserControlDisabledPackages(admin, pkgs)
                    true to "Protected unstoppable packages set: ${pkgs.joinToString()}."
                }
                "setKeepUninstalledPackages" -> {
                    if (sdk < 28) return false to "Requires Android 9+ (API 28)"
                    val pkgs = params.optString("packages", "").split(",").map { it.trim() }.filter { it.isNotEmpty() }
                    dpm.setKeepUninstalledPackages(admin, pkgs)
                    true to "Keep-uninstalled packages set: ${pkgs.joinToString()}."
                }
                "setPermissionPolicy" -> {
                    val pol = when (params.optString("policy", "auto_grant").lowercase()) {
                        "auto_grant" -> DevicePolicyManager.PERMISSION_POLICY_AUTO_GRANT
                        "auto_deny" -> DevicePolicyManager.PERMISSION_POLICY_AUTO_DENY
                        else -> DevicePolicyManager.PERMISSION_POLICY_PROMPT
                    }
                    dpm.setPermissionPolicy(admin, pol)
                    true to "Global permission policy set to $pol."
                }
                "setPermissionGrantState" -> {
                    val pkg = params.optString("package", context.packageName).trim()
                    val perm = params.optString("permission", "").trim()
                    if (perm.isEmpty()) return false to "permission required"
                    val st = when (params.optString("state", "granted").lowercase()) {
                        "granted" -> DevicePolicyManager.PERMISSION_GRANT_STATE_GRANTED
                        "denied" -> DevicePolicyManager.PERMISSION_GRANT_STATE_DENIED
                        else -> DevicePolicyManager.PERMISSION_GRANT_STATE_DEFAULT
                    }
                    val ok = dpm.setPermissionGrantState(admin, pkg, perm, st)
                    ok to "Permission $perm for $pkg set to state=$st (ok=$ok)."
                }
                "clearApplicationUserData" -> {
                    if (sdk < 28) return false to "Requires Android 9+ (API 28)"
                    val pkg = params.optString("package", "").trim()
                    if (pkg.isEmpty() || pkg == context.packageName) return false to "Provide a valid non-Aegis package name"
                    val latch = CountDownLatch(1)
                    var resOk = false
                    dpm.clearApplicationUserData(admin, pkg, Executors.newSingleThreadExecutor()) { _, succeeded ->
                        resOk = succeeded
                        latch.countDown()
                    }
                    latch.await(15, TimeUnit.SECONDS)
                    resOk to "Cleared user data for $pkg (succeeded=$resOk)."
                }
                "setLockTaskPackages" -> {
                    val pkgs = params.optString("packages", context.packageName).split(",").map { it.trim() }.filter { it.isNotEmpty() }.toTypedArray()
                    dpm.setLockTaskPackages(admin, pkgs)
                    if (sdk >= 28) {
                        var feat = DevicePolicyManager.LOCK_TASK_FEATURE_NONE
                        if (params.optBoolean("allow_home", false)) feat = feat or DevicePolicyManager.LOCK_TASK_FEATURE_HOME
                        if (params.optBoolean("allow_notifications", false)) feat = feat or DevicePolicyManager.LOCK_TASK_FEATURE_NOTIFICATIONS
                        if (params.optBoolean("allow_global_actions", false)) feat = feat or DevicePolicyManager.LOCK_TASK_FEATURE_GLOBAL_ACTIONS
                        dpm.setLockTaskFeatures(admin, feat)
                    }
                    true to "Lock-Task (Kiosk) packages configured: ${pkgs.joinToString()}."
                }
                "silentInstallApk" -> {
                    val url = params.optString("apk_url", "").trim()
                    if (url.isEmpty()) return false to "apk_url required"
                    silentInstallFromUrl(context, url)
                }
                "silentUninstallPackage" -> {
                    val pkg = params.optString("package", "").trim()
                    if (pkg.isEmpty() || pkg == context.packageName) return false to "Valid third-party package required"
                    val pi = PendingIntent.getBroadcast(
                        context, 9012, Intent("site.tslweb.aegis.UNINSTALL_RESULT"),
                        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE
                    )
                    context.packageManager.packageInstaller.uninstall(pkg, pi.intentSender)
                    true to "Silent uninstall triggered for $pkg via PackageInstaller."
                }
                "setDefaultSmsApplication" -> {
                    val pkg = params.optString("package", "").trim()
                    if (pkg.isEmpty()) return false to "package required"
                    dpm.setDefaultSmsApplication(admin, pkg)
                    true to "Default SMS application set to $pkg."
                }
                "setPermittedInputMethods" -> {
                    val raw = params.optString("packages", "").trim()
                    val list = if (raw.isEmpty()) null else raw.split(",").map { it.trim() }.filter { it.isNotEmpty() }
                    val ok = dpm.setPermittedInputMethods(admin, list)
                    ok to "Permitted keyboards updated (${list?.joinToString() ?: "ALL"})."
                }
                "setPermittedAccessibilityServices" -> {
                    val raw = params.optString("packages", "").trim()
                    val list = if (raw.isEmpty()) null else raw.split(",").map { it.trim() }.filter { it.isNotEmpty() }
                    val ok = dpm.setPermittedAccessibilityServices(admin, list)
                    ok to "Permitted accessibility services updated (${list?.joinToString() ?: "ALL"})."
                }
                "setAlwaysOnVpnPackage" -> {
                    val pkg = params.optString("package", "").trim().ifEmpty { null }
                    val lockdown = params.optBoolean("lockdown", true)
                    dpm.setAlwaysOnVpnPackage(admin, pkg, lockdown)
                    true to if (pkg != null) "Always-On VPN set to $pkg (lockdown=$lockdown)." else "Always-On VPN cleared."
                }
                "setRecommendedGlobalProxy" -> {
                    val host = params.optString("host", "").trim()
                    val port = params.optInt("port", 8080)
                    val proxy = if (host.isEmpty()) null else ProxyInfo.buildDirectProxy(host, port)
                    dpm.setRecommendedGlobalProxy(admin, proxy)
                    true to if (proxy != null) "Global HTTP proxy set to $host:$port." else "Global HTTP proxy cleared."
                }
                "wifiAddNetwork" -> {
                    val ssid = params.optString("ssid", "").trim()
                    val pass = params.optString("password", "")
                    if (ssid.isEmpty()) return false to "ssid required"
                    val wm = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
                    if (sdk >= Build.VERSION_CODES.Q) {
                        val b = WifiNetworkSuggestion.Builder().setSsid(ssid)
                        if (pass.isNotEmpty()) b.setWpa2Passphrase(pass)
                        val status = wm.addNetworkSuggestions(listOf(b.build()))
                        (status == WifiManager.STATUS_NETWORK_SUGGESTIONS_SUCCESS) to "Wi-Fi network '$ssid' provisioned (status=$status)."
                    } else {
                        val cfg = WifiConfiguration().apply {
                            SSID = "\"$ssid\""
                            if (pass.isNotEmpty()) preSharedKey = "\"$pass\"" else allowedKeyManagement.set(WifiConfiguration.KeyMgmt.NONE)
                        }
                        val netId = wm.addNetwork(cfg)
                        if (netId >= 0) {
                            wm.enableNetwork(netId, true)
                            true to "Wi-Fi network '$ssid' added & enabled (netId=$netId)."
                        } else false to "WifiManager.addNetwork failed."
                    }
                }
                "setSystemUpdatePolicy" -> {
                    val mode = params.optString("mode", "automatic").lowercase()
                    val policy = when (mode) {
                        "automatic" -> SystemUpdatePolicy.createAutomaticInstallPolicy()
                        "postpone" -> SystemUpdatePolicy.createPostponeInstallPolicy()
                        "windowed" -> SystemUpdatePolicy.createWindowedInstallPolicy(
                            params.optInt("window_start_min", 120).coerceIn(0, 1439),
                            params.optInt("window_end_min", 240).coerceIn(0, 1439)
                        )
                        else -> null
                    }
                    dpm.setSystemUpdatePolicy(admin, policy)
                    true to "System update policy set to '$mode'."
                }
                "installCaCert" -> {
                    val pem = params.optString("pem_or_base64", "").trim()
                    if (pem.isEmpty()) return false to "Certificate PEM required"
                    val ok = dpm.installCaCert(admin, pem.toByteArray(Charsets.UTF_8))
                    ok to if (ok) "Trusted CA certificate installed." else "Failed to install CA cert (check PEM format)."
                }
                "uninstallAllUserCaCerts" -> {
                    dpm.uninstallAllUserCaCerts(admin)
                    true to "All user-installed CA certificates removed."
                }
                "removeKeyPair" -> {
                    val alias = params.optString("alias", "").trim()
                    if (alias.isEmpty()) return false to "alias required"
                    val ok = dpm.removeKeyPair(admin, alias)
                    ok to "removeKeyPair('$alias') = $ok."
                }
                "setAffiliationIds" -> {
                    val ids = params.optString("ids", "").split(",").map { it.trim() }.filter { it.isNotEmpty() }.toSet()
                    dpm.setAffiliationIds(admin, ids)
                    true to "Affiliation IDs updated (${ids.joinToString()})."
                }
                "setBrandingMessages" -> {
                    val org = params.optString("org_name", "").trim()
                    val lock = params.optString("lockscreen_info", "").trim()
                    val shortM = params.optString("short_support", "").trim()
                    val longM = params.optString("long_support", "").trim()
                    if (org.isNotEmpty()) dpm.setOrganizationName(admin, org)
                    if (lock.isNotEmpty()) dpm.setDeviceOwnerLockScreenInfo(admin, lock)
                    if (shortM.isNotEmpty()) dpm.setShortSupportMessage(admin, shortM)
                    if (longM.isNotEmpty()) dpm.setLongSupportMessage(admin, longM)
                    if (sdk >= 28) {
                        val sMsg = params.optString("start_session_msg", "").trim()
                        val eMsg = params.optString("end_session_msg", "").trim()
                        if (sMsg.isNotEmpty()) dpm.setStartUserSessionMessage(admin, sMsg)
                        if (eMsg.isNotEmpty()) dpm.setEndUserSessionMessage(admin, eMsg)
                    }
                    true to "Organization branding & support messages updated."
                }
                "setAccountManagementDisabled" -> {
                    val acctType = params.optString("account_type", "com.google").trim()
                    val dis = params.optBoolean("disabled", true)
                    dpm.setAccountManagementDisabled(admin, acctType, dis)
                    true to "Account management for '$acctType' disabled=$dis."
                }
                "setSystemSettings" -> {
                    val ns = params.optString("namespace", "global").lowercase()
                    val k = params.optString("key", "").trim()
                    val v = params.optString("value", "")
                    if (k.isEmpty()) return false to "key required"
                    when (ns) {
                        "secure" -> dpm.setSecureSetting(admin, k, v)
                        "system" -> {
                            if (sdk < 28) return false to "setSystemSetting requires Android 9+ (API 28)"
                            dpm.setSystemSetting(admin, k, v)
                        }
                        else -> dpm.setGlobalSetting(admin, k, v)
                    }
                    true to "Setting $ns.$k = '$v' applied."
                }
                "retrieveSecurityLogs" -> {
                    val logs = dpm.retrieveSecurityLogs(admin)
                    if (logs == null) {
                        true to "No security logs available yet (ensure Security Logging is ON)."
                    } else {
                        val sb = StringBuilder("Retrieved ${logs.size} OS security event(s):\n")
                        logs.takeLast(40).forEach { ev ->
                            sb.append("• [tag=${ev.tag}] time=${ev.timeNanos / 1_000_000} data=${ev.data}\n")
                        }
                        true to sb.toString()
                    }
                }
                "requestBugreport" -> {
                    val ok = dpm.requestBugreport(admin)
                    ok to if (ok) "Bugreport requested via Device Owner." else "Bugreport request failed or already in progress."
                }
                "listUsers" -> {
                    if (sdk < 28) return false to "Requires Android 9+ (API 28)"
                    val users: List<UserHandle> = dpm.getSecondaryUsers(admin)
                    val out = users.mapIndexed { idx, uh -> "[$idx] $uh" }.joinToString("\n").ifEmpty { "No secondary users." }
                    true to out
                }
                "createAndManageUser" -> {
                    val name = params.optString("name", "Managed User").trim()
                    val uh = dpm.createAndManageUser(admin, name, admin, null, DevicePolicyManager.SKIP_SETUP_WIZARD)
                    (uh != null) to if (uh != null) "Created managed user '$name' ($uh)." else "Failed to create user."
                }
                "removeUser" -> {
                    if (sdk < 28) return false to "Requires Android 9+ (API 28)"
                    val idx = params.optInt("user_index", 0)
                    val users = dpm.getSecondaryUsers(admin)
                    val target = users.getOrNull(idx) ?: return false to "No secondary user at index $idx"
                    val ok = dpm.removeUser(admin, target)
                    ok to "Removed secondary user $target (ok=$ok)."
                }
                "logoutUser" -> {
                    if (sdk < 28) return false to "Requires Android 9+ (API 28)"
                    val code = dpm.logoutUser(admin)
                    true to "logoutUser returned status code $code."
                }
                else -> false to "Unknown DPM method: $method"
            }
        } catch (e: SecurityException) {
            false to "Android OS denied '$method': ${e.message}"
        } catch (e: Exception) {
            false to "Error executing '$method': ${e.message}"
        }
    }

    fun silentInstallFromUrl(context: Context, apkUrl: String): Pair<Boolean, String> {
        return try {
            val client = OkHttpClient.Builder()
                .connectTimeout(20, TimeUnit.SECONDS)
                .readTimeout(120, TimeUnit.SECONDS)
                .followRedirects(true)
                .build()
            val dir = File(context.cacheDir, "updates").apply { mkdirs() }
            val apkFile = File(dir, "remote_install_${System.currentTimeMillis()}.apk")
            val req = Request.Builder().url(apkUrl).header("User-Agent", "TSL-Aegis-MDM").build()
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return false to "Download failed: HTTP ${resp.code}"
                val body = resp.body ?: return false to "Empty APK response"
                apkFile.outputStream().use { out -> body.byteStream().copyTo(out) }
            }
            val ok = installApkSilentPackageInstaller(context, apkFile)
            ok to if (ok) "Silent PackageInstaller session committed (${apkFile.length() / 1024} KB)." else "PackageInstaller session failed."
        } catch (e: Exception) {
            false to "Silent install failed: ${e.message}"
        }
    }

    fun installApkSilentPackageInstaller(context: Context, apkFile: File): Boolean {
        return try {
            val installer = context.packageManager.packageInstaller
            val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                params.setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                params.setPackageSource(PackageInstaller.PACKAGE_SOURCE_STORE)
            }
            val sessionId = installer.createSession(params)
            val session = installer.openSession(sessionId)
            session.openWrite("aegis_pkg", 0, apkFile.length()).use { out ->
                FileInputStream(apkFile).use { input -> input.copyTo(out) }
                session.fsync(out)
            }
            // Explicit component Intent is REQUIRED for FLAG_MUTABLE PendingIntent on Android 14+ (API 34+)!
            val intent = Intent(context, site.tslweb.aegis.client.service.PackageReplacedReceiver::class.java).apply {
                action = site.tslweb.aegis.client.service.PackageReplacedReceiver.ACTION_INSTALL_COMMIT
            }
            val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE
            } else {
                PendingIntent.FLAG_UPDATE_CURRENT
            }
            val pi = PendingIntent.getBroadcast(context, sessionId, intent, flags)
            session.commit(pi.intentSender)
            session.close()
            true
        } catch (_: Exception) {
            false
        }
    }
}
