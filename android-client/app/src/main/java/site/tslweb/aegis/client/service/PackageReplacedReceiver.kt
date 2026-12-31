package site.tslweb.aegis.client.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import androidx.core.content.ContextCompat

/**
 * Handles both:
 *  1. `ACTION_MY_PACKAGE_REPLACED` — automatically restarts `AegisAgentService` immediately after
 *     a silent Device Owner or Root self-update so the device reconnects with zero downtime.
 *  2. Explicit `ACTION_INSTALL_COMMIT` callbacks from `PackageInstaller.Session` (required on Android 14+
 *     where PendingIntent.FLAG_MUTABLE forbids implicit Intents).
 */
class PackageReplacedReceiver : BroadcastReceiver() {
    companion object {
        const val ACTION_INSTALL_COMMIT = "site.tslweb.aegis.INSTALL_COMMIT"
    }

    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            Intent.ACTION_MY_PACKAGE_REPLACED -> {
                try {
                    ContextCompat.startForegroundService(context, Intent(context, AegisAgentService::class.java))
                } catch (_: Exception) {}
            }
            ACTION_INSTALL_COMMIT -> {
                val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
                val msg = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE) ?: ""
                if (status == PackageInstaller.STATUS_SUCCESS) {
                    AegisAgentService.appendLog("Silent PackageInstaller commit SUCCEEDED.")
                } else if (status == PackageInstaller.STATUS_PENDING_USER_ACTION) {
                    val confirmIntent = if (android.os.Build.VERSION.SDK_INT >= 33) {
                        intent.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)
                    } else {
                        @Suppress("DEPRECATION")
                        intent.getParcelableExtra(Intent.EXTRA_INTENT)
                    }
                    if (confirmIntent != null) {
                        try {
                            confirmIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                            context.startActivity(confirmIntent)
                        } catch (_: Exception) {}
                    }
                } else {
                    AegisAgentService.appendLog("PackageInstaller commit status=$status ($msg)")
                }
            }
        }
    }
}
