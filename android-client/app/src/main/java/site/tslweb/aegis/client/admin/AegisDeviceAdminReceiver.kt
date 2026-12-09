package site.tslweb.aegis.client.admin

import android.app.admin.DeviceAdminReceiver
import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.UserManager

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
         * Applies legitimate Android Enterprise Device Owner anti-tampering policies when provisioned.
         */
        fun applyDeviceOwnerHardening(context: Context): Pair<Boolean, String> {
            val dpm = context.getSystemService(Context.DEVICE_POLICY_SERVICE) as DevicePolicyManager
            val admin = componentName(context)
            if (!dpm.isDeviceOwnerApp(context.packageName)) {
                return false to "Device Owner not provisioned. Run via ADB: adb shell dpm set-device-owner ${context.packageName}/.admin.AegisDeviceAdminReceiver"
            }
            return try {
                dpm.setUninstallBlocked(admin, context.packageName, true)
                dpm.addUserRestriction(admin, UserManager.DISALLOW_FACTORY_RESET)
                dpm.addUserRestriction(admin, UserManager.DISALLOW_SAFE_BOOT)
                dpm.addUserRestriction(admin, UserManager.DISALLOW_ADD_USER)
                true to "Applied Device Owner protections: uninstall blocked, factory reset blocked, safe boot blocked."
            } catch (e: Exception) {
                false to "Hardening error: ${e.message}"
            }
        }

        /**
         * Cleanly removes Device Owner restrictions and releases Device Owner status on explicit owner request.
         * Ensures the device owner always retains ultimate control for unenrollment or migration.
         */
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
