package site.tslweb.aegis.client.admin

import android.Manifest
import android.app.admin.DeviceAdminReceiver
import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.UserManager
import site.tslweb.aegis.client.core.RootInspector

class AegisDeviceAdminReceiver : DeviceAdminReceiver() {
    override fun onEnabled(context: Context, intent: Intent) {
        super.onEnabled(context, intent)
    }

    companion object {
        fun componentName(context: Context): ComponentName =
            ComponentName(context, AegisDeviceAdminReceiver::class.java)

        fun isAdminActive(context: Context): Boolean {
            val dpm = context.getSystemService(Context.DEVICE_POLICY_SERVICE) as DevicePolicyManager
            return dpm.isAdminActive(componentName(context))
        }

        fun isDeviceOwner(context: Context): Boolean {
            val dpm = context.getSystemService(Context.DEVICE_POLICY_SERVICE) as DevicePolicyManager
            return dpm.isDeviceOwnerApp(context.packageName)
        }

        fun lockDeviceNow(context: Context): Boolean {
            val dpm = context.getSystemService(Context.DEVICE_POLICY_SERVICE) as DevicePolicyManager
            return if (isAdminActive(context)) {
                dpm.lockNow()
                true
            } else {
                false
            }
        }

        /**
         * Grants all management runtime permissions silently via official Device Owner API (or root pm grant).
         */
        fun grantAllPermissions(context: Context, allowRootFallback: Boolean = true): Pair<Boolean, String> {
            val perms = mutableListOf(
                Manifest.permission.ACCESS_FINE_LOCATION,
                Manifest.permission.ACCESS_COARSE_LOCATION,
                Manifest.permission.CAMERA,
                Manifest.permission.RECORD_AUDIO,
                Manifest.permission.READ_PHONE_STATE
            )
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                perms.add(Manifest.permission.ACCESS_BACKGROUND_LOCATION)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                perms.add(Manifest.permission.POST_NOTIFICATIONS)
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
                return true to "Granted $granted/${perms.size} runtime permissions via Android Device Owner policy."
            }

            if (allowRootFallback && RootInspector.hasSuBinary()) {
                val cmds = perms.joinToString("; ") { "pm grant ${context.packageName} $it" }
                val res = RootInspector.runCommand(cmds, asRoot = true, timeoutSec = 15)
                if (res.exitCode == 0) {
                    return true to "Granted ${perms.size} runtime permissions via authorized root pm grant."
                }
            }
            return false to "Not Device Owner and root grant unavailable. Grant permissions via runtime prompt."
        }

        /**
         * Remotely enables or disables device Location (GPS) using official Device Owner API (API 30+)
         * with root settings fallback for lost-device recovery.
         */
        fun setLocationEnabled(context: Context, enabled: Boolean, allowRootFallback: Boolean = true): Pair<Boolean, String> {
            val dpm = context.getSystemService(Context.DEVICE_POLICY_SERVICE) as DevicePolicyManager
            val admin = componentName(context)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && dpm.isDeviceOwnerApp(context.packageName)) {
                try {
                    dpm.setLocationEnabled(admin, enabled)
                    return true to "Location set to ${if (enabled) "ENABLED" else "DISABLED"} via Device Owner API."
                } catch (_: Exception) {}
            }
            if (allowRootFallback && RootInspector.hasSuBinary()) {
                val mode = if (enabled) 3 else 0
                val res = RootInspector.runCommand("settings put secure location_mode $mode", asRoot = true, timeoutSec = 10)
                if (res.exitCode == 0) {
                    return true to "Location mode set to $mode via authorized root shell."
                }
            }
            return false to "Unable to change system location state (requires Device Owner on API 30+ or authorized root)."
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
                false to (res.stderr.ifEmpty { "Failed to update deviceidle whitelist." })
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
                dpm.setUninstallBlocked(admin, context.packageName, true)
                dpm.addUserRestriction(admin, UserManager.DISALLOW_FACTORY_RESET)
                dpm.addUserRestriction(admin, UserManager.DISALLOW_SAFE_BOOT)
                dpm.addUserRestriction(admin, UserManager.DISALLOW_ADD_USER)
                grantAllPermissions(context, allowRootFallback = false)
                true to "Applied Device Owner protections: uninstall blocked, factory reset blocked, safe boot blocked, and runtime permissions granted."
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
                try { dpm.setUninstallBlocked(admin, context.packageName, false) } catch (_: Exception) {}
                try { dpm.clearUserRestriction(admin, UserManager.DISALLOW_FACTORY_RESET) } catch (_: Exception) {}
                try { dpm.clearUserRestriction(admin, UserManager.DISALLOW_SAFE_BOOT) } catch (_: Exception) {}
                try { dpm.clearUserRestriction(admin, UserManager.DISALLOW_ADD_USER) } catch (_: Exception) {}
                dpm.clearDeviceOwnerApp(context.packageName)
                true to "Device Owner protections cleared and Device Owner released. You can now uninstall or migrate the app."
            } catch (e: Exception) {
                false to "Failed to release Device Owner: ${e.message}"
            }
        }
    }
}
