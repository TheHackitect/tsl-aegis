package site.tslweb.aegis.client.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.core.content.ContextCompat

/**
 * Automatically restarts `AegisAgentService` immediately after a silent Device Owner or Root self-update
 * (`ACTION_MY_PACKAGE_REPLACED`), ensuring zero downtime after OTA upgrades.
 */
class PackageReplacedReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == Intent.ACTION_MY_PACKAGE_REPLACED) {
            try {
                ContextCompat.startForegroundService(context, Intent(context, AegisAgentService::class.java))
            } catch (_: Exception) {}
        }
    }
}
