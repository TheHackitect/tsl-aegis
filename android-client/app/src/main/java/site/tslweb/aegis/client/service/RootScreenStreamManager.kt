package site.tslweb.aegis.client.service

import android.util.Base64
import site.tslweb.aegis.client.core.RootInspector
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Streams live screen frames via root `screencap -p` for owner-authorized unattended remote control.
 * Fails fast with an explicit diagnostic callback if root/su is denied by Magisk instead of sitting blank.
 */
class RootScreenStreamManager(
    private val onFrameBase64: (String) -> Unit,
    private val onError: (String) -> Unit = {}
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
        val intervalMs = (1000L / fps.coerceIn(1, 15))
        running.set(true)
        worker = Thread({
            var consecutiveFailures = 0
            while (running.get()) {
                val t0 = System.currentTimeMillis()
                val jpeg = RootInspector.captureRootScreenJpeg(shortEdge, quality)
                if (jpeg != null && running.get()) {
                    consecutiveFailures = 0
                    onFrameBase64(Base64.encodeToString(jpeg, Base64.NO_WRAP))
                } else {
                    consecutiveFailures++
                    if (consecutiveFailures >= 3) {
                        running.set(false)
                        onError("Root screencap failed (Magisk Superuser may not be granted to TSL Aegis Client yet).")
                        break
                    }
                }
                val elapsed = System.currentTimeMillis() - t0
                val sleepMs = (intervalMs - elapsed).coerceAtLeast(16L)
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
