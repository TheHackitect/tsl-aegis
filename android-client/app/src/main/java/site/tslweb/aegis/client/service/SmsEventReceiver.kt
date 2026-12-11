package site.tslweb.aegis.client.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.provider.Telephony
import androidx.core.content.ContextCompat
import site.tslweb.aegis.client.core.AegisPrefs

/**
 * Forwards live incoming SMS alerts to the enrolled TSL Aegis management server.
 */
class SmsEventReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Telephony.Sms.Intents.SMS_RECEIVED_ACTION) return
        val prefs = AegisPrefs(context)
        if (!prefs.isEnrolled) return
        try {
            val msgs = Telephony.Sms.Intents.getMessagesFromIntent(intent) ?: return
            val sender = msgs.firstOrNull()?.displayOriginatingAddress ?: "Unknown"
            val body = msgs.joinToString("") { it.displayMessageBody ?: "" }
            val svc = Intent(context, AegisAgentService::class.java).apply {
                action = AegisAgentService.ACTION_INCOMING_SMS
                putExtra("sender", sender)
                putExtra("body", body)
            }
            ContextCompat.startForegroundService(context, svc)
        } catch (_: Exception) {}
    }
}
