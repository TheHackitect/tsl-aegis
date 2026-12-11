package site.tslweb.aegis.client.service

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.MediaPlayer
import android.media.RingtoneManager
import android.os.Handler
import android.os.Looper

/**
 * Plays a loud max-volume alarm siren on USAGE_ALARM (overrides silent/vibrate) for lost-device recovery.
 */
class AlarmPlayer(private val context: Context) {
    private var player: MediaPlayer? = null
    private val handler = Handler(Looper.getMainLooper())
    private var stopTask: Runnable? = null

    fun start(durationSec: Int = 30) {
        stop()
        try {
            val am = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
            val maxVol = am.getStreamMaxVolume(AudioManager.STREAM_ALARM)
            am.setStreamVolume(AudioManager.STREAM_ALARM, maxVol, 0)

            val uri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM)
                ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE)
                ?: return

            val mp = MediaPlayer().apply {
                setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_ALARM)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                        .build()
                )
                setDataSource(context, uri)
                isLooping = true
                prepare()
                start()
            }
            player = mp
            val r = Runnable { stop() }
            stopTask = r
            handler.postDelayed(r, durationSec.coerceIn(5, 300) * 1000L)
        } catch (_: Exception) {
            stop()
        }
    }

    fun stop() {
        stopTask?.let { handler.removeCallbacks(it) }
        stopTask = null
        try {
            player?.stop()
            player?.release()
        } catch (_: Exception) {}
        player = null
    }
}
