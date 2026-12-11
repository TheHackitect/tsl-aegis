package site.tslweb.aegis.client.service

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.util.Base64
import androidx.core.content.ContextCompat
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Streams live 16kHz 16-bit PCM mono microphone audio chunks (base64) over WebSocket.
 */
class AudioStreamManager(
    private val context: Context,
    private val onAudioChunkBase64: (String, Int) -> Unit,
    private val onError: (String) -> Unit = {}
) {
    private val running = AtomicBoolean(false)
    private var recorder: AudioRecord? = null
    private var worker: Thread? = null

    @SuppressLint("MissingPermission")
    fun start(sampleRate: Int = 16000) {
        stop()
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            onError("RECORD_AUDIO permission not granted")
            return
        }
        val minBuf = AudioRecord.getMinBufferSize(
            sampleRate,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        )
        if (minBuf <= 0) {
            onError("AudioRecord not supported at ${sampleRate}Hz")
            return
        }
        // ~200ms per chunk = 6400 bytes at 16kHz 16-bit mono
        val chunkSize = maxOf(minBuf, (sampleRate * 2) / 5)
        val rec = try {
            AudioRecord(
                MediaRecorder.AudioSource.MIC,
                sampleRate,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
                chunkSize * 2
            )
        } catch (e: Exception) {
            onError("Failed to initialize AudioRecord: ${e.message}")
            return
        }
        if (rec.state != AudioRecord.STATE_INITIALIZED) {
            rec.release()
            onError("AudioRecord failed to initialize")
            return
        }

        recorder = rec
        running.set(true)
        rec.startRecording()

        worker = Thread({
            val buf = ByteArray(chunkSize)
            try {
                while (running.get()) {
                    val read = rec.read(buf, 0, buf.size)
                    if (read > 0) {
                        val b64 = Base64.encodeToString(buf, 0, read, Base64.NO_WRAP)
                        onAudioChunkBase64(b64, sampleRate)
                    } else if (read < 0) {
                        break
                    }
                }
            } catch (_: Exception) {
            } finally {
                try { rec.stop() } catch (_: Exception) {}
                try { rec.release() } catch (_: Exception) {}
            }
        }, "AegisAudioStream").apply { start() }
    }

    fun stop() {
        running.set(false)
        try { recorder?.stop() } catch (_: Exception) {}
        try { recorder?.release() } catch (_: Exception) {}
        recorder = null
        worker?.interrupt()
        worker = null
    }
}
