package site.tslweb.aegis.client.service

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Handler
import android.os.HandlerThread
import android.util.Base64
import java.io.ByteArrayOutputStream

/**
 * Streams JPEG frames from an explicitly user-consented MediaProjection session.
 * Registers a MediaProjection.Callback prior to createVirtualDisplay as required on Android 14+ (API 34+).
 */
class ScreenCaptureManager(
    private val context: Context,
    private val onFrameBase64: (String) -> Unit,
    private val onProjectionStopped: () -> Unit = {}
) {
    private var projection: MediaProjection? = null
    private var projectionCallback: MediaProjection.Callback? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var imageReader: ImageReader? = null
    private var thread: HandlerThread? = null
    private var lastFrameMs: Long = 0

    fun start(
        resultCode: Int,
        data: Intent,
        resolution: String = "720p",
        fps: Int = 8
    ) {
        stop()
        val mpm = context.getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        val mp = mpm.getMediaProjection(resultCode, data) ?: return
        projection = mp

        val dm = context.resources.displayMetrics
        val isLandscape = dm.widthPixels > dm.heightPixels
        val targetShort = when (resolution.lowercase()) {
            "480p" -> 480
            "1080p" -> 1080
            else -> 720
        }
        val aspect = if (dm.widthPixels > 0 && dm.heightPixels > 0) {
            maxOf(dm.widthPixels, dm.heightPixels).toFloat() / minOf(dm.widthPixels, dm.heightPixels).toFloat()
        } else {
            16f / 9f
        }
        val targetLong = (targetShort * aspect).toInt().coerceIn(targetShort, 1920)
        val width = (if (isLandscape) targetLong else targetShort) and 0xFFFE
        val height = (if (isLandscape) targetShort else targetLong) and 0xFFFE

        val ht = HandlerThread("AegisScreenCapture").apply { start() }
        thread = ht
        val handler = Handler(ht.looper)

        val cb = object : MediaProjection.Callback() {
            override fun onStop() {
                stop()
                onProjectionStopped()
            }
        }
        projectionCallback = cb
        mp.registerCallback(cb, handler)

        val minIntervalMs = (1000L / fps.coerceIn(1, 20))
        val jpegQuality = when (resolution.lowercase()) {
            "1080p" -> 60
            "480p" -> 50
            else -> 55
        }
        val reader = ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, 2)
        imageReader = reader
        reader.setOnImageAvailableListener({ r ->
            val img = r.acquireLatestImage() ?: return@setOnImageAvailableListener
            try {
                val now = System.currentTimeMillis()
                if (now - lastFrameMs < minIntervalMs) return@setOnImageAvailableListener
                lastFrameMs = now

                val plane = img.planes[0]
                val buffer = plane.buffer
                val pixelStride = plane.pixelStride
                val rowStride = plane.rowStride
                val rowPadding = rowStride - pixelStride * width

                val bmp = Bitmap.createBitmap(
                    width + rowPadding / pixelStride,
                    height,
                    Bitmap.Config.ARGB_8888
                )
                bmp.copyPixelsFromBuffer(buffer)
                val cropped = Bitmap.createBitmap(bmp, 0, 0, width, height)
                bmp.recycle()

                val out = ByteArrayOutputStream()
                cropped.compress(Bitmap.CompressFormat.JPEG, jpegQuality, out)
                cropped.recycle()

                val b64 = Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
                onFrameBase64(b64)
            } catch (_: Exception) {
                // Skip transient frame errors
            } finally {
                img.close()
            }
        }, handler)

        val density = dm.densityDpi
        virtualDisplay = mp.createVirtualDisplay(
            "TSLAegisAssist",
            width,
            height,
            density,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
            reader.surface,
            null,
            handler
        )
    }

    fun stop() {
        val cb = projectionCallback
        projectionCallback = null
        try {
            if (cb != null) projection?.unregisterCallback(cb)
        } catch (_: Exception) {}
        try { virtualDisplay?.release() } catch (_: Exception) {}
        try { imageReader?.close() } catch (_: Exception) {}
        try { projection?.stop() } catch (_: Exception) {}
        try { thread?.quitSafely() } catch (_: Exception) {}
        virtualDisplay = null
        imageReader = null
        projection = null
        thread = null
    }
}
