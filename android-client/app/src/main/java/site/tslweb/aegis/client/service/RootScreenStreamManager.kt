package site.tslweb.aegis.client.service

import android.util.Base64
import site.tslweb.aegis.client.core.RootInspector
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Streams live screen frames via root `screencap -p` for owner-authorized unattended remote control
 * (works even when the device is lost/unattended without requiring an interactive MediaProjection tap).
 */
class RootScreenStreamManager(
    private val onFrameBase64: (String) -> Unit
) {
    private val running = AtomicBoolean(false)
    private var worker: Thread? = null

    fun start(resolution: String = "720p", fps: Int = 5) {
        stop()
        val shortEdge = when (resolution.lowercase()) {
            "480p" -> 480
            "1080p" -> 1080
            else -> 720
        }
        val quality = when (resolution.lowercase()) {
            "1080p" -> 60
            "480p" -> 48
            else -> 55
        }
        val intervalMs = (1000L / fps.coerceIn(1, 10))
        running.set(true)
        worker = Thread({
            while (running.get()) {
                val t0 = System.currentTimeMillis()
                val jpeg = RootInspector.captureRootScreenJpeg(shortEdge, quality)
                if (jpeg != null && running.get()) {
                    onFrameBase64(Base64.encodeToString(jpeg, Base64.NO_WRAP))
                }
                val elapsed = System.currentTimeMillis() - t0
                val sleepMs = (intervalMs - elapsed).coerceAtLeast(40L)
                try {
                    Thread.sleep(sleepMs)
                } catch (_: InterruptedException) {
                    break
                }
            }
        }, "AegisRootScreenStream").apply { start() }
    }

    fun stop() {
        running.set(false)
        worker?.interrupt()
        worker = null
    }
}
