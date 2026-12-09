package site.tslweb.aegis.client.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.core.content.ContextCompat
import site.tslweb.aegis.client.core.AegisPrefs

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == Intent.ACTION_BOOT_COMPLETED) {
            val prefs = AegisPrefs(context)
            if (prefs.isEnrolled) {
                val svcIntent = Intent(context, AegisAgentService::class.java).apply {
                    action = AegisAgentService.ACTION_BOOT_STARTED
                }
                ContextCompat.startForegroundService(context, svcIntent)
            }
        }
    }
}
