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
    }
}
