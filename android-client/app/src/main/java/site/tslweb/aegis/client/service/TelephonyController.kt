package site.tslweb.aegis.client.service

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioManager
import android.net.Uri
import android.os.Build
import android.telecom.TelecomManager
import android.telephony.PhoneStateListener
import android.telephony.TelephonyManager
import androidx.core.content.ContextCompat
import org.json.JSONObject
import site.tslweb.aegis.client.core.RootInspector

/**
 * Full telephony call lifecycle controller: initiate, answer, terminate, speakerphone, uplink mute,
 * downlink volume, DTMF keypad tones, and live call state monitoring.
 */
class TelephonyController(
    private val context: Context,
    private val onCallStateChanged: (state: String, number: String) -> Unit
) {
    @Volatile var currentCallState: String = "IDLE"
    @Volatile var currentCallNumber: String = ""

    private var listenerRegistered = false
    @Suppress("DEPRECATION")
    private var phoneListener: PhoneStateListener? = null

    private fun hasPerm(perm: String): Boolean =
        ContextCompat.checkSelfPermission(context, perm) == PackageManager.PERMISSION_GRANTED

    @SuppressLint("MissingPermission")
    @Suppress("DEPRECATION")
    fun startMonitoring() {
        if (listenerRegistered || !hasPerm(Manifest.permission.READ_PHONE_STATE)) return
        try {
            val tm = context.getSystemService(Context.TELEPHONY_SERVICE) as? TelephonyManager ?: return
            val l = object : PhoneStateListener() {
                @Deprecated("Deprecated in Java")
                override fun onCallStateChanged(state: Int, phoneNumber: String?) {
                    val label = when (state) {
                        TelephonyManager.CALL_STATE_RINGING -> "RINGING"
                        TelephonyManager.CALL_STATE_OFFHOOK -> "IN_CALL"
                        else -> "IDLE"
                    }
                    val num = phoneNumber ?: ""
                    if (label != currentCallState || (num.isNotEmpty() && num != currentCallNumber)) {
                        currentCallState = label
                        if (num.isNotEmpty()) currentCallNumber = num
                        if (label == "IDLE") currentCallNumber = ""
                        onCallStateChanged(label, currentCallNumber)
                    }
                }
            }
            phoneListener = l
            tm.listen(l, PhoneStateListener.LISTEN_CALL_STATE)
            listenerRegistered = true
        } catch (_: Exception) {}
    }

    @Suppress("DEPRECATION")
    fun stopMonitoring() {
        if (!listenerRegistered) return
        try {
            val tm = context.getSystemService(Context.TELEPHONY_SERVICE) as? TelephonyManager
            phoneListener?.let { tm?.listen(it, PhoneStateListener.LISTEN_NONE) }
        } catch (_: Exception) {}
        listenerRegistered = false
    }

    @SuppressLint("MissingPermission")
    fun placeCall(number: String, speakerphone: Boolean = false): Pair<Boolean, String> {
        val clean = number.trim()
        if (clean.isEmpty()) return false to "Phone number is required."
        if (!hasPerm(Manifest.permission.CALL_PHONE)) {
            return false to "CALL_PHONE permission not granted."
        }
        return try {
            val intent = Intent(Intent.ACTION_CALL, Uri.parse("tel:${Uri.encode(clean)}")).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
            if (speakerphone) {
                setCallAudio(speakerphone = true, micMuted = null, volumePct = null)
            }
            true to "Call initiated to $clean${if (speakerphone) " (Speakerphone ON)" else ""}"
        } catch (e: Exception) {
            false to "Failed to place call: ${e.message}"
        }
    }

    @SuppressLint("MissingPermission")
    @Suppress("DEPRECATION")
    fun answerCall(allowRoot: Boolean): Pair<Boolean, String> {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && hasPerm(Manifest.permission.ANSWER_PHONE_CALLS)) {
                val tm = context.getSystemService(Context.TELECOM_SERVICE) as? TelecomManager
                tm?.acceptRingingCall()
                return true to "Incoming call answered via TelecomManager."
            }
        } catch (_: Exception) {}
        if (allowRoot && RootInspector.runFastRootInput("input keyevent 5")) {
            return true to "Sent KEYCODE_CALL via authorized root."
        }
        return false to "Unable to answer call (requires ANSWER_PHONE_CALLS permission or authorized root)."
    }

    @SuppressLint("MissingPermission")
    @Suppress("DEPRECATION")
    fun endCall(allowRoot: Boolean): Pair<Boolean, String> {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P && hasPerm(Manifest.permission.ANSWER_PHONE_CALLS)) {
                val tm = context.getSystemService(Context.TELECOM_SERVICE) as? TelecomManager
                if (tm?.endCall() == true) {
                    return true to "Active/ringing call terminated via TelecomManager."
                }
            }
        } catch (_: Exception) {}
        if (allowRoot && RootInspector.runFastRootInput("input keyevent 6")) {
            return true to "Sent KEYCODE_ENDCALL via authorized root."
        }
        return false to "Unable to terminate call (requires Android 9+ ANSWER_PHONE_CALLS or authorized root)."
    }

    fun setCallAudio(speakerphone: Boolean?, micMuted: Boolean?, volumePct: Int?): Pair<Boolean, String> {
        return try {
            val am = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
            val changes = mutableListOf<String>()
            if (speakerphone != null) {
                @Suppress("DEPRECATION")
                am.isSpeakerphoneOn = speakerphone
                changes.add("speaker=${if (speakerphone) "ON" else "OFF"}")
            }
            if (micMuted != null) {
                am.isMicrophoneMute = micMuted
                changes.add("uplink_mic=${if (micMuted) "MUTED" else "LIVE"}")
            }
            if (volumePct != null) {
                val max = am.getStreamMaxVolume(AudioManager.STREAM_VOICE_CALL)
                val target = ((volumePct.coerceIn(0, 100) / 100.0) * max).toInt().coerceIn(0, max)
                am.setStreamVolume(AudioManager.STREAM_VOICE_CALL, target, 0)
                changes.add("downlink_vol=${volumePct.coerceIn(0, 100)}%")
            }
            true to "Call audio updated: ${changes.joinToString(", ")}"
        } catch (e: Exception) {
            false to "Audio control error: ${e.message}"
        }
    }

    fun sendDtmf(digits: String, allowRoot: Boolean): Pair<Boolean, String> {
        val clean = digits.filter { it in '0'..'9' || it == '*' || it == '#' }
        if (clean.isEmpty()) return false to "No valid DTMF digits (0-9, *, #)."
        if (!allowRoot) return false to "DTMF injection requires authorized root."
        val cmds = clean.mapNotNull { ch ->
            val kc = when (ch) {
                in '0'..'9' -> 7 + (ch - '0')
                '*' -> 17
                '#' -> 18
                else -> null
            }
            kc?.let { "input keyevent $it" }
        }.joinToString(" && sleep 0.15 && ")
        return if (RootInspector.runFastRootInput(cmds)) {
            true to "Sent DTMF tones: $clean"
        } else {
            false to "Failed to inject DTMF tones via root."
        }
    }

    fun getAudioState(): JSONObject {
        val am = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val cur = am.getStreamVolume(AudioManager.STREAM_VOICE_CALL)
        val max = am.getStreamMaxVolume(AudioManager.STREAM_VOICE_CALL).coerceAtLeast(1)
        return JSONObject().apply {
            put("call_state", currentCallState)
            put("call_number", currentCallNumber)
            @Suppress("DEPRECATION")
            put("speakerphone", am.isSpeakerphoneOn)
            put("mic_muted", am.isMicrophoneMute)
            put("voice_volume_pct", (cur * 100) / max)
        }
    }
}
