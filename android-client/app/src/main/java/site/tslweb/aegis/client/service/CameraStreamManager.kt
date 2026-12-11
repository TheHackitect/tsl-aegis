package site.tslweb.aegis.client.service

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageFormat
import android.graphics.Matrix
import android.graphics.Rect
import android.graphics.YuvImage
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureRequest
import android.media.Image
import android.media.ImageReader
import android.os.Handler
import android.os.HandlerThread
import android.util.Base64
import androidx.core.content.ContextCompat
import java.io.ByteArrayOutputStream

/**
 * Streams live JPEG frames from the rear or front Android camera via Camera2 + ImageReader.
 * Supports live camera switching (back <-> front) and configurable resolution/FPS.
 */
class CameraStreamManager(
    private val context: Context,
    private val onFrameBase64: (String) -> Unit,
    private val onError: (String) -> Unit = {}
) {
    private var cameraDevice: CameraDevice? = null
    private var captureSession: CameraCaptureSession? = null
    private var imageReader: ImageReader? = null
    private var thread: HandlerThread? = null
    private var handler: Handler? = null
    private var lastFrameMs: Long = 0L
    private var currentResolution = "720p"
    private var currentFps = 8
    private var currentLens = "back"
    private var sensorOrientation = 90
    private var isFront = false

    @SuppressLint("MissingPermission")
    fun start(lens: String = "back", resolution: String = "720p", fps: Int = 8) {
        stop()
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            onError("CAMERA permission not granted")
            return
        }
        currentLens = lens.lowercase()
        currentResolution = resolution
        currentFps = fps.coerceIn(1, 15)

        val cm = context.getSystemService(Context.CAMERA_SERVICE) as CameraManager
        val targetFacing = if (currentLens == "front") {
            CameraCharacteristics.LENS_FACING_FRONT
        } else {
            CameraCharacteristics.LENS_FACING_BACK
        }
        var chosenId: String? = null
        try {
            for (id in cm.cameraIdList) {
                val chars = cm.getCameraCharacteristics(id)
                val facing = chars.get(CameraCharacteristics.LENS_FACING)
                if (facing == targetFacing) {
                    chosenId = id
                    sensorOrientation = chars.get(CameraCharacteristics.SENSOR_ORIENTATION) ?: 90
                    isFront = (facing == CameraCharacteristics.LENS_FACING_FRONT)
                    break
                }
            }
            if (chosenId == null && cm.cameraIdList.isNotEmpty()) {
                chosenId = cm.cameraIdList[0]
                val chars = cm.getCameraCharacteristics(chosenId)
                sensorOrientation = chars.get(CameraCharacteristics.SENSOR_ORIENTATION) ?: 90
                isFront = chars.get(CameraCharacteristics.LENS_FACING) == CameraCharacteristics.LENS_FACING_FRONT
            }
        } catch (e: Exception) {
            onError("Camera enumeration failed: ${e.message}")
            return
        }

        val cameraId = chosenId ?: run {
            onError("No camera available on device")
            return
        }

        val (w, h) = when (resolution.lowercase()) {
            "480p" -> 640 to 480
            "1080p" -> 1280 to 720
            else -> 800 to 600
        }

        val ht = HandlerThread("AegisCameraStream").apply { start() }
        thread = ht
        val hdl = Handler(ht.looper)
        handler = hdl

        val minIntervalMs = 1000L / currentFps
        val reader = ImageReader.newInstance(w, h, ImageFormat.YUV_420_888, 2)
        imageReader = reader
        reader.setOnImageAvailableListener({ r ->
            val img = r.acquireLatestImage() ?: return@setOnImageAvailableListener
            try {
                val now = System.currentTimeMillis()
                if (now - lastFrameMs < minIntervalMs) return@setOnImageAvailableListener
                lastFrameMs = now
                val jpeg = yuvToRotatedJpeg(img, sensorOrientation, isFront) ?: return@setOnImageAvailableListener
                onFrameBase64(Base64.encodeToString(jpeg, Base64.NO_WRAP))
            } catch (_: Exception) {
                // Skip transient frame errors
            } finally {
                img.close()
            }
        }, hdl)

        try {
            cm.openCamera(cameraId, object : CameraDevice.StateCallback() {
                override fun onOpened(camera: CameraDevice) {
                    cameraDevice = camera
                    try {
                        val req = camera.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW).apply {
                            addTarget(reader.surface)
                            set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_VIDEO)
                            set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_ON)
                        }
                        @Suppress("DEPRECATION")
                        camera.createCaptureSession(listOf(reader.surface), object : CameraCaptureSession.StateCallback() {
                            override fun onConfigured(session: CameraCaptureSession) {
                                captureSession = session
                                try {
                                    session.setRepeatingRequest(req.build(), null, hdl)
                                } catch (e: Exception) {
                                    onError("Camera capture request error: ${e.message}")
                                }
                            }

                            override fun onConfigureFailed(session: CameraCaptureSession) {
                                onError("Camera session configuration failed")
                            }
                        }, hdl)
                    } catch (e: Exception) {
                        onError("Camera session setup failed: ${e.message}")
                    }
                }

                override fun onDisconnected(camera: CameraDevice) {
                    stop()
                }

                override fun onError(camera: CameraDevice, error: Int) {
                    onError("Camera hardware error ($error)")
                    stop()
                }
            }, hdl)
        } catch (e: Exception) {
            onError("Failed to open camera: ${e.message}")
            stop()
        }
    }

    fun switchLens(newLens: String) {
        start(lens = newLens, resolution = currentResolution, fps = currentFps)
    }

    fun stop() {
        try { captureSession?.close() } catch (_: Exception) {}
        try { cameraDevice?.close() } catch (_: Exception) {}
        try { imageReader?.close() } catch (_: Exception) {}
        try { thread?.quitSafely() } catch (_: Exception) {}
        captureSession = null
        cameraDevice = null
        imageReader = null
        thread = null
        handler = null
    }

    private fun yuvToRotatedJpeg(image: Image, rotationDeg: Int, mirror: Boolean): ByteArray? {
        val w = image.width
        val h = image.height
        val yPlane = image.planes[0]
        val uPlane = image.planes[1]
        val vPlane = image.planes[2]

        val nv21 = ByteArray(w * h * 3 / 2)
        val yBuf = yPlane.buffer
        val yRowStride = yPlane.rowStride
        var pos = 0
        for (row in 0 until h) {
            yBuf.position(row * yRowStride)
            yBuf.get(nv21, pos, w)
            pos += w
        }

        val uBuf = uPlane.buffer
        val vBuf = vPlane.buffer
        val uvRowStride = uPlane.rowStride
        val uvPixelStride = uPlane.pixelStride
        val chromaH = h / 2
        val chromaW = w / 2
        for (row in 0 until chromaH) {
            val rowOff = row * uvRowStride
            for (col in 0 until chromaW) {
                val idx = rowOff + col * uvPixelStride
                nv21[pos++] = vBuf.get(idx)
                nv21[pos++] = uBuf.get(idx)
            }
        }

        val yuv = YuvImage(nv21, ImageFormat.NV21, w, h, null)
        val rawOut = ByteArrayOutputStream()
        yuv.compressToJpeg(Rect(0, 0, w, h), 62, rawOut)
        val rawBytes = rawOut.toByteArray()
        if (rotationDeg == 0 && !mirror) return rawBytes

        val bmp = BitmapFactory.decodeByteArray(rawBytes, 0, rawBytes.size) ?: return rawBytes
        val matrix = Matrix().apply {
            postRotate(rotationDeg.toFloat())
            if (mirror) postScale(-1f, 1f)
        }
        val rotated = Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, matrix, true)
        if (rotated !== bmp) bmp.recycle()
        val finalOut = ByteArrayOutputStream()
        rotated.compress(Bitmap.CompressFormat.JPEG, 58, finalOut)
        rotated.recycle()
        return finalOut.toByteArray()
    }
}
