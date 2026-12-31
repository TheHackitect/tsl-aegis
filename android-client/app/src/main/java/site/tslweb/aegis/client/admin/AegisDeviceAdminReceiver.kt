package site.tslweb.aegis.client.admin

import android.Manifest
import android.app.admin.DeviceAdminReceiver
import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.UserManager
import android.provider.Settings
import org.json.JSONObject
import site.tslweb.aegis.client.core.RootInspector

class AegisDeviceAdminReceiver : DeviceAdminReceiver() {
    override fun onEnabled(context: Context, intent: Intent) {
        super.onEnabled(context, intent)
    }

    companion object {
        fun componentName(context: Context): ComponentName =
            ComponentName(context, AegisDeviceAdminReceiver::class.java)

        fun isAdminActive(context: Context): Boolean {
            return try {
                val dpm = context.getSystemService(Context.DEVICE_POLICY_SERVICE) as DevicePolicyManager
                dpm.isAdminActive(componentName(context))
            } catch (_: Exception) { false }
        }

        fun isDeviceOwner(context: Context): Boolean {
            return try {
                val dpm = context.getSystemService(Context.DEVICE_POLICY_SERVICE) as DevicePolicyManager
                dpm.isDeviceOwnerApp(context.packageName)
            } catch (_: Exception) { false }
        }

        fun lockDeviceNow(context: Context): Boolean {
            return try {
                val dpm = context.getSystemService(Context.DEVICE_POLICY_SERVICE) as DevicePolicyManager
                if (isAdminActive(context)) {
                    dpm.lockNow()
                    true
                } else false
            } catch (_: Exception) { false }
        }

        /**
         * Grants ALL management runtime permissions via official Android Device Owner API (or root pm grant).
         */
        fun grantAllPermissions(context: Context, allowRootFallback: Boolean = true): Pair<Boolean, String> {
            val perms = mutableListOf(
                Manifest.permission.ACCESS_FINE_LOCATION,
                Manifest.permission.ACCESS_COARSE_LOCATION,
                Manifest.permission.CAMERA,
                Manifest.permission.RECORD_AUDIO,
                Manifest.permission.READ_PHONE_STATE,
                Manifest.permission.READ_SMS,
                Manifest.permission.SEND_SMS,
                Manifest.permission.RECEIVE_SMS,
                Manifest.permission.READ_CALL_LOG,
                Manifest.permission.CALL_PHONE,
                Manifest.permission.READ_CONTACTS,
                Manifest.permission.GET_ACCOUNTS
            )
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                perms.add(Manifest.permission.READ_PHONE_NUMBERS)
                perms.add(Manifest.permission.ANSWER_PHONE_CALLS)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                perms.add(Manifest.permission.ACCESS_BACKGROUND_LOCATION)
            }
            if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.S_V2) {
                perms.add(Manifest.permission.READ_EXTERNAL_STORAGE)
                perms.add(Manifest.permission.WRITE_EXTERNAL_STORAGE)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                perms.add(Manifest.permission.POST_NOTIFICATIONS)
                perms.add(Manifest.permission.READ_MEDIA_IMAGES)
                perms.add(Manifest.permission.READ_MEDIA_VIDEO)
                perms.add(Manifest.permission.READ_MEDIA_AUDIO)
            }

            val dpm = context.getSystemService(Context.DEVICE_POLICY_SERVICE) as DevicePolicyManager
            val admin = componentName(context)
            var granted = 0
            if (dpm.isDeviceOwnerApp(context.packageName)) {
                for (perm in perms) {
                    try {
                        if (dpm.setPermissionGrantState(
                                admin,
                                context.packageName,
                                perm,
                                DevicePolicyManager.PERMISSION_GRANT_STATE_GRANTED
                            )
                        ) {
                            granted++
                        }
                    } catch (_: Exception) {}
                }
                if (allowRootFallback && RootInspector.detectRootStatus(allowSuProbe = false) == "rooted") {
                    val ops = buildString {
                        append("appops set ${context.packageName} GET_USAGE_STATS allow")
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                            append("; appops set ${context.packageName} MANAGE_EXTERNAL_STORAGE allow")
                            append("; appops set --uid ${context.packageName} MANAGE_EXTERNAL_STORAGE allow")
                        }
                    }
                    RootInspector.runCommand(ops, asRoot = true, timeoutSec = 10)
                }
                return true to "Granted $granted/${perms.size} runtime permissions via Android Device Owner policy."
            }

            if (allowRootFallback && RootInspector.hasSuBinary()) {
                val extraOps = buildString {
                    append("; appops set ${context.packageName} GET_USAGE_STATS allow")
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                        append("; appops set ${context.packageName} MANAGE_EXTERNAL_STORAGE allow")
                        append("; appops set --uid ${context.packageName} MANAGE_EXTERNAL_STORAGE allow")
                    }
                }
                val cmds = perms.joinToString("; ") { "pm grant ${context.packageName} $it" } + extraOps
                val res = RootInspector.runCommand(cmds, asRoot = true, timeoutSec = 20)
                if (res.exitCode == 0) {
                    return true to "Granted runtime permissions & usage/storage ops via authorized root."
                }
            }
            return false to "Not Device Owner and root grant unavailable. Grant permissions via runtime prompt."
        }

        /**
         * Remotely enables/disables system Location (GPS) on ALL Android versions:
         * - API 30+: official Device Owner dpm.setLocationEnabled()
         * - API 26-29 (Android 8/9/10): official Device Owner dpm.setSecureSetting(LOCATION_MODE, "3")
         * - Fallback: authorized root `settings put secure location_mode 3`
         */
        @Suppress("DEPRECATION")
        fun setLocationEnabled(context: Context, enabled: Boolean, allowRootFallback: Boolean = true): Pair<Boolean, String> {
            val dpm = context.getSystemService(Context.DEVICE_POLICY_SERVICE) as DevicePolicyManager
            val admin = componentName(context)
            if (dpm.isDeviceOwnerApp(context.packageName)) {
                try {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                        dpm.setLocationEnabled(admin, enabled)
                        return true to "Location ${if (enabled) "ENABLED" else "DISABLED"} via Device Owner API (Android 11+)."
                    } else {
                        val modeStr = if (enabled) Settings.Secure.LOCATION_MODE_HIGH_ACCURACY.toString() else Settings.Secure.LOCATION_MODE_OFF.toString()
                        dpm.setSecureSetting(admin, Settings.Secure.LOCATION_MODE, modeStr)
                        return true to "Location ${if (enabled) "ENABLED (High Accuracy)" else "DISABLED"} via Device Owner SecureSetting (Android ${Build.VERSION.RELEASE})."
                    }
                } catch (e: Exception) {
                    // Fall through to root fallback if OEM threw
                }
            }
            if (allowRootFallback && RootInspector.hasSuBinary()) {
                val mode = if (enabled) 3 else 0
                val res = RootInspector.runCommand("settings put secure location_mode $mode", asRoot = true, timeoutSec = 10)
                if (res.exitCode == 0) {
                    return true to "Location mode set to $mode via authorized root shell."
                }
                return false to "Root denied by Magisk (grant TSL Aegis Client in Magisk Superuser) and Device Owner unavailable."
            }
            return false to "Unable to change system location state (provision Device Owner or grant root in Magisk)."
        }

        /**
         * Applies or clears granular Android Enterprise Device Owner anti-tamper toggle locks
         * so an intruder cannot disable Location, Mobile Data, Wi-Fi, Airplane Mode, Safe Boot, Factory Reset, or Uninstall.
         */
        fun applyToggleLocks(context: Context, locks: JSONObject): Pair<Boolean, String> {
            val dpm = context.getSystemService(Context.DEVICE_POLICY_SERVICE) as DevicePolicyManager
            val admin = componentName(context)
            if (!dpm.isDeviceOwnerApp(context.packageName)) {
                return false to "Device Owner required to enforce hardware/system toggle locks."
            }
            val applied = mutableListOf<String>()
            fun setRestr(key: String, restriction: String, label: String) {
                if (!locks.has(key)) return
                val lockIt = locks.optBoolean(key, false)
                try {
                    if (lockIt) {
                        dpm.addUserRestriction(admin, restriction)
                        applied.add("$label:LOCKED")
                    } else {
                        dpm.clearUserRestriction(admin, restriction)
                        applied.add("$label:unlocked")
                    }
                } catch (_: Exception) {}
            }

            // If locking location, ensure location is enabled FIRST before locking the toggle!
            if (locks.optBoolean("lock_location", false)) {
                setLocationEnabled(context, true, allowRootFallback = false)
            }

            setRestr("lock_location", UserManager.DISALLOW_CONFIG_LOCATION, "Location")
            setRestr("lock_mobile_data", UserManager.DISALLOW_CONFIG_MOBILE_NETWORKS, "MobileData")
            setRestr("lock_wifi", UserManager.DISALLOW_CONFIG_WIFI, "WiFi")
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                setRestr("lock_airplane_mode", UserManager.DISALLOW_AIRPLANE_MODE, "AirplaneMode")
            }
            setRestr("lock_factory_reset", UserManager.DISALLOW_FACTORY_RESET, "FactoryReset")
            setRestr("lock_safe_boot", UserManager.DISALLOW_SAFE_BOOT, "SafeBoot")
            setRestr("lock_add_user", UserManager.DISALLOW_ADD_USER, "AddUser")
            setRestr("lock_modify_accounts", UserManager.DISALLOW_MODIFY_ACCOUNTS, "ModifyAccounts")
            setRestr("lock_usb_transfer", UserManager.DISALLOW_USB_FILE_TRANSFER, "USBTransfer")
            if (locks.has("lock_modify_accounts") && !locks.optBoolean("lock_modify_accounts", false)) {
                runCatching { dpm.setAccountManagementDisabled(admin, "com.google", false) }
            }
            if (locks.has("lock_uninstall")) {
                val uLock = locks.optBoolean("lock_uninstall", false)
                try {
                    dpm.setUninstallBlocked(admin, context.packageName, uLock)
                    applied.add("Uninstall:${if (uLock) "LOCKED" else "unlocked"}")
                } catch (_: Exception) {}
            }

            return true to ("Policy locks updated: " + if (applied.isEmpty()) "no changes" else applied.joinToString(", "))
        }

        fun getActiveToggleLocks(context: Context): JSONObject {
            val out = JSONObject()
            try {
                val um = context.getSystemService(Context.USER_SERVICE) as UserManager
                val dpm = context.getSystemService(Context.DEVICE_POLICY_SERVICE) as DevicePolicyManager
                val isDo = dpm.isDeviceOwnerApp(context.packageName)
                out.put("lock_location", um.hasUserRestriction(UserManager.DISALLOW_CONFIG_LOCATION))
                out.put("lock_mobile_data", um.hasUserRestriction(UserManager.DISALLOW_CONFIG_MOBILE_NETWORKS))
                out.put("lock_wifi", um.hasUserRestriction(UserManager.DISALLOW_CONFIG_WIFI))
                out.put("lock_airplane_mode", if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) um.hasUserRestriction(UserManager.DISALLOW_AIRPLANE_MODE) else false)
                out.put("lock_factory_reset", um.hasUserRestriction(UserManager.DISALLOW_FACTORY_RESET))
                out.put("lock_safe_boot", um.hasUserRestriction(UserManager.DISALLOW_SAFE_BOOT))
                out.put("lock_add_user", um.hasUserRestriction(UserManager.DISALLOW_ADD_USER))
                out.put("lock_modify_accounts", um.hasUserRestriction(UserManager.DISALLOW_MODIFY_ACCOUNTS))
                out.put("lock_usb_transfer", um.hasUserRestriction(UserManager.DISALLOW_USB_FILE_TRANSFER))
                out.put("lock_uninstall", if (isDo) dpm.isUninstallBlocked(componentName(context), context.packageName) else false)
            } catch (_: Exception) {}
            return out
        }

        fun setLockScreenMessage(context: Context, message: String): Pair<Boolean, String> {
            val dpm = context.getSystemService(Context.DEVICE_POLICY_SERVICE) as DevicePolicyManager
            val admin = componentName(context)
            if (!dpm.isDeviceOwnerApp(context.packageName)) {
                return false to "Requires Device Owner to update lock screen owner banner."
            }
            return try {
                dpm.setDeviceOwnerLockScreenInfo(admin, message)
                true to "Lock screen recovery message updated."
            } catch (e: Exception) {
                false to "Failed to set lock screen info: ${e.message}"
            }
        }

        fun whitelistBatteryOptimization(context: Context): Pair<Boolean, String> {
            if (!RootInspector.hasSuBinary()) {
                return false to "Root not available; exempt TSL Aegis manually in Battery Settings."
            }
            val res = RootInspector.runCommand("dumpsys deviceidle whitelist +${context.packageName}", asRoot = true, timeoutSec = 10)
            return if (res.exitCode == 0) {
                true to "Exempted ${context.packageName} from Android Doze / battery optimization."
            } else {
                false to (res.stderr.ifEmpty { "Failed to update deviceidle whitelist (grant root in Magisk)." })
            }
        }

        fun rebootDevice(context: Context, allowRootFallback: Boolean = true): Pair<Boolean, String> {
            val dpm = context.getSystemService(Context.DEVICE_POLICY_SERVICE) as DevicePolicyManager
            val admin = componentName(context)
            if (dpm.isDeviceOwnerApp(context.packageName)) {
                try {
                    dpm.reboot(admin)
                    return true to "Device reboot initiated via Device Owner API."
                } catch (_: Exception) {}
            }
            if (allowRootFallback && RootInspector.hasSuBinary()) {
                RootInspector.runCommand("svc power reboot || reboot", asRoot = true, timeoutSec = 10)
                return true to "Device reboot initiated via authorized root."
            }
            return false to "Reboot requires Device Owner or authorized root."
        }

        fun applyDeviceOwnerHardening(context: Context): Pair<Boolean, String> {
            val dpm = context.getSystemService(Context.DEVICE_POLICY_SERVICE) as DevicePolicyManager
            val admin = componentName(context)
            if (!dpm.isDeviceOwnerApp(context.packageName)) {
                return false to "Device Owner not provisioned. Run: dpm set-device-owner ${context.packageName}/.admin.AegisDeviceAdminReceiver"
            }
            return try {
                setLocationEnabled(context, true, allowRootFallback = false)
                val locks = JSONObject().apply {
                    put("lock_uninstall", true)
                    put("lock_factory_reset", true)
                    put("lock_safe_boot", true)
                    put("lock_add_user", true)
                    put("lock_location", true)
                    put("lock_airplane_mode", true)
                }
                applyToggleLocks(context, locks)
                grantAllPermissions(context, allowRootFallback = false)
                true to "Hardening active: uninstall, factory reset, safe boot, location toggle & airplane mode LOCKED, and all runtime permissions granted."
            } catch (e: Exception) {
                false to "Hardening error: ${e.message}"
            }
        }

        @Suppress("DEPRECATION")
        fun releaseDeviceOwner(context: Context): Pair<Boolean, String> {
            val dpm = context.getSystemService(Context.DEVICE_POLICY_SERVICE) as DevicePolicyManager
            val admin = componentName(context)
            if (!dpm.isDeviceOwnerApp(context.packageName)) {
                return false to "App is not currently set as Device Owner."
            }
            return try {
                val clearAll = JSONObject().apply {
                    put("lock_uninstall", false)
                    put("lock_factory_reset", false)
                    put("lock_safe_boot", false)
                    put("lock_add_user", false)
                    put("lock_modify_accounts", false)
                    put("lock_location", false)
                    put("lock_mobile_data", false)
                    put("lock_wifi", false)
                    put("lock_airplane_mode", false)
                    put("lock_usb_transfer", false)
                }
                applyToggleLocks(context, clearAll)
                runCatching {
                    dpm.accountTypesWithManagementDisabled?.forEach { t ->
                        runCatching { dpm.setAccountManagementDisabled(admin, t, false) }
                    }
                }
                runCatching { dpm.setStatusBarDisabled(admin, false) }
                runCatching { dpm.setKeyguardDisabled(admin, false) }
                val prefs = site.tslweb.aegis.client.core.AegisPrefs(context)
                prefs.dpmStatusBarDisabled = false
                prefs.dpmKeyguardDisabled = false
                dpm.clearDeviceOwnerApp(context.packageName)
                true to "All toggle locks cleared and Device Owner released. You can now uninstall or migrate."
            } catch (e: Exception) {
                false to "Failed to release Device Owner: ${e.message}"
            }
        }
    }
}
