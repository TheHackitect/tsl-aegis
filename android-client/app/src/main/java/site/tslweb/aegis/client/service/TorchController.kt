package site.tslweb.aegis.client.service

import android.content.Context
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.os.Handler
import android.os.Looper
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Controls the device rear LED flashlight / torch with live state tracking via CameraManager.TorchCallback.
 * Works on Android 6.0+ in background and screen-off without requiring CAMERA runtime permission.
 */
class TorchController(context: Context, private val onStateChanged: ((Boolean) -> Unit)? = null) {
    companion object {
        @Volatile var isTorchOn: Boolean = false
            private set
        @Volatile var isTorchAvailable: Boolean = false
            private set
        @Volatile var isStrobeActive: Boolean = false
            private set
    }

    private val cameraManager = context.getSystemService(Context.CAMERA_SERVICE) as? CameraManager
    private val handler = Handler(Looper.getMainLooper())
    private var torchCameraId: String? = null
    private val strobing = AtomicBoolean(false)
    private var strobeRunnable: Runnable? = null
    private var strobeStopRunnable: Runnable? = null

    private val torchCallback = object : CameraManager.TorchCallback() {
        override fun onTorchModeChanged(cameraId: String, enabled: Boolean) {
            if (torchCameraId == null || cameraId == torchCameraId) {
                isTorchOn = enabled
                if (!strobing.get()) {
                    onStateChanged?.invoke(enabled)
                }
            }
        }

        override fun onTorchModeUnavailable(cameraId: String) {
            if (cameraId == torchCameraId) {
                isTorchOn = false
                if (!strobing.get()) {
                    onStateChanged?.invoke(false)
                }
            }
        }
    }

    init {
        torchCameraId = findFlashCameraId()
        isTorchAvailable = torchCameraId != null
        try {
            cameraManager?.registerTorchCallback(torchCallback, handler)
        } catch (_: Exception) {}
    }

    private fun findFlashCameraId(): String? {
        val cm = cameraManager ?: return null
        return try {
            var fallbackId: String? = null
            for (id in cm.cameraIdList) {
                val chars = cm.getCameraCharacteristics(id)
                val hasFlash = chars.get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
                if (!hasFlash) continue
                val facing = chars.get(CameraCharacteristics.LENS_FACING)
                if (facing == CameraCharacteristics.LENS_FACING_BACK) return id
                if (fallbackId == null) fallbackId = id
            }
            fallbackId
        } catch (_: Exception) {
            null
        }
    }

    fun setTorch(enabled: Boolean): Pair<Boolean, String> {
        stopStrobe(restoreOff = false)
        val cm = cameraManager ?: return false to "CameraManager unavailable on this device."
        val camId = torchCameraId ?: findFlashCameraId().also {
            torchCameraId = it
            isTorchAvailable = it != null
        } ?: return false to "No flashlight hardware detected on this device."

        return try {
            cm.setTorchMode(camId, enabled)
            isTorchOn = enabled
            true to if (enabled) "Flashlight turned ON." else "Flashlight turned OFF."
        } catch (e: Exception) {
            false to "Failed to set flashlight: ${e.message}"
        }
    }

    fun toggle(): Pair<Boolean, String> = setTorch(!isTorchOn)

    fun startStrobe(durationSec: Int = 20): Pair<Boolean, String> {
        val cm = cameraManager ?: return false to "CameraManager unavailable on this device."
        val camId = torchCameraId ?: findFlashCameraId().also {
            torchCameraId = it
            isTorchAvailable = it != null
        } ?: return false to "No flashlight hardware detected on this device."

        stopStrobe(restoreOff = false)
        strobing.set(true)
        isStrobeActive = true
        var phase = true
        val blink = object : Runnable {
            override fun run() {
                if (!strobing.get()) return
                try {
                    cm.setTorchMode(camId, phase)
                    isTorchOn = phase
                } catch (_: Exception) {
                    stopStrobe(restoreOff = true)
                    return
                }
                phase = !phase
                handler.postDelayed(this, 240L)
            }
        }
        strobeRunnable = blink
        val stopTask = Runnable { stopStrobe(restoreOff = true) }
        strobeStopRunnable = stopTask
        handler.post(blink)
        val dur = durationSec.coerceIn(5, 180)
        handler.postDelayed(stopTask, dur * 1000L)
        return true to "Flashlight SOS strobe started for ${dur}s."
    }

    fun stopStrobe(restoreOff: Boolean = true) {
        strobing.set(false)
        isStrobeActive = false
        strobeRunnable?.let { handler.removeCallbacks(it) }
        strobeStopRunnable?.let { handler.removeCallbacks(it) }
        strobeRunnable = null
        strobeStopRunnable = null
        if (restoreOff) {
            val camId = torchCameraId
            if (camId != null) {
                try {
                    cameraManager?.setTorchMode(camId, false)
                    isTorchOn = false
                } catch (_: Exception) {}
            }
        }
    }

    fun release() {
        stopStrobe(restoreOff = false)
        try {
            cameraManager?.unregisterTorchCallback(torchCallback)
        } catch (_: Exception) {}
    }
}
