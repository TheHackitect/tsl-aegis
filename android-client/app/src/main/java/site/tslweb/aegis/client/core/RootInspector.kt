package site.tslweb.aegis.client.core

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.UUID
import java.util.concurrent.TimeUnit

data class ShellResult(
    val stdout: String,
    val stderr: String,
    val exitCode: Int
)

object RootInspector {
    private val suPaths = listOf(
        "/sbin/su",
        "/system/bin/su",
        "/system/xbin/su",
        "/data/local/su",
        "/su/bin/su",
        "/magisk/.core/bin/su",
        "/debug_ramdisk/su"
    )

    private const val SYS_PATH =
        "/system/bin:/system/xbin:/vendor/bin:/product/bin:/apex/com.android.runtime/bin:/apex/com.android.art/bin"

    @Volatile
    private var cachedStatus: String? = null

    fun hasSuBinary(): Boolean = suPaths.any { File(it).exists() }

    fun getCachedRootStatus(): String? = cachedStatus

    fun clearCache() {
        cachedStatus = null
    }

    /**
     * Normalizes admin shell input so both direct commands (`pm list packages`) and ADB-style
     * commands (`adb shell dumpsys battery`) execute seamlessly on the Android device.
     */
    fun normalizeAdbCommand(raw: String): String {
        val trimmed = raw.trim()
        return when {
            trimmed.equals("adb devices", ignoreCase = true) ->
                "echo \"List of devices attached\nlocalhost\tdevice (on-device Aegis shell)\""
            trimmed.startsWith("adb shell ", ignoreCase = true) ->
                trimmed.substring("adb shell ".length).trim()
            trimmed.equals("adb reboot", ignoreCase = true) ->
                "reboot"
            trimmed.startsWith("adb ", ignoreCase = true) ->
                trimmed.substring("adb ".length).trim()
            else -> trimmed
        }
    }

    /**
     * Determines root status WITHOUT repeatedly invoking `su` on every telemetry tick.
     */
    fun detectRootStatus(allowSuProbe: Boolean = false, forceRefresh: Boolean = false): String {
        if (!hasSuBinary()) {
            cachedStatus = "unrooted"
            return "unrooted"
        }

        val existing = cachedStatus
        if (!forceRefresh && existing != null) {
            if (existing == "rooted" || !allowSuProbe) {
                return existing
            }
        }

        if (!allowSuProbe) {
            return existing ?: "su_available"
        }

        return try {
            val res = runCommand("id", asRoot = true, timeoutSec = 10)
            val status = if (res.exitCode == 0 && res.stdout.contains("uid=0")) {
                "rooted"
            } else {
                "su_available_not_granted"
            }
            cachedStatus = status
            status
        } catch (_: Exception) {
            cachedStatus = "su_available_not_granted"
            "su_available_not_granted"
        }
    }

    /**
     * Executes shell / ADB commands safely.
     * For root commands, wraps execution with clean Android PATH and `/data/local/tmp` file-backed
     * stdout/stderr redirection (`</dev/null`) so Binder commands (`pm`, `dpm`, `am`, `cmd`, `dumpsys`,
     * `settings`, `svc`, `input`) never fail with `Failed transaction (2147483646)`.
     */
    fun runCommand(command: String, asRoot: Boolean, timeoutSec: Long = 30): ShellResult {
        val effectiveCmd = normalizeAdbCommand(command)
        if (effectiveCmd.isEmpty()) return ShellResult("", "empty command", 1)

        var proc: Process? = null
        return try {
            val cmdArray = if (asRoot) {
                val id = UUID.randomUUID().toString().take(8)
                val outF = "/data/local/tmp/aegis_out_$id.txt"
                val errF = "/data/local/tmp/aegis_err_$id.txt"
                val wrapped = """
                    export PATH="$SYS_PATH"
                    sh -c ${shellQuote(effectiveCmd)} </dev/null >"$outF" 2>"$errF"
                    RC=${'$'}?
                    cat "$outF"
                    cat "$errF" >&2
                    rm -f "$outF" "$errF"
                    exit ${'$'}RC
                """.trimIndent()
                arrayOf("su", "-c", wrapped)
            } else {
                arrayOf("/system/bin/sh", "-c", "export PATH=\"$SYS_PATH\"; $effectiveCmd </dev/null")
            }

            proc = Runtime.getRuntime().exec(cmdArray)
            val stdoutBuf = StringBuilder()
            val stderrBuf = StringBuilder()

            val outThread = Thread {
                try {
                    proc.inputStream.bufferedReader().use { reader ->
                        val chunk = CharArray(4096)
                        var n: Int
                        while (reader.read(chunk).also { n = it } != -1 && stdoutBuf.length < 65536) {
                            stdoutBuf.append(chunk, 0, minOf(n, 65536 - stdoutBuf.length))
                        }
                    }
                } catch (_: Exception) {}
            }
            val errThread = Thread {
                try {
                    proc.errorStream.bufferedReader().use { reader ->
                        val chunk = CharArray(4096)
                        var n: Int
                        while (reader.read(chunk).also { n = it } != -1 && stderrBuf.length < 32768) {
                            stderrBuf.append(chunk, 0, minOf(n, 32768 - stderrBuf.length))
                        }
                    }
                } catch (_: Exception) {}
            }
            outThread.start()
            errThread.start()

            val finished = proc.waitFor(timeoutSec, TimeUnit.SECONDS)
            if (!finished) {
                proc.destroyForcibly()
                outThread.join(1000)
                errThread.join(1000)
                return ShellResult(
                    stdoutBuf.toString(),
                    (stderrBuf.toString() + "\nCommand timed out after ${timeoutSec}s").trim(),
                    124
                )
            }
            outThread.join(2000)
            errThread.join(2000)
            val code = proc.exitValue()
            if (asRoot && code == 0) {
                cachedStatus = "rooted"
            }
            ShellResult(stdoutBuf.toString(), stderrBuf.toString(), code)
        } catch (e: Exception) {
            ShellResult("", e.message ?: "command execution error", 1)
        } finally {
            try { proc?.destroy() } catch (_: Exception) {}
        }
    }

    /**
     * Captures a scaled JPEG screenshot via root `screencap -p` for owner-authorized unattended streaming.
     */
    fun captureRootScreenJpeg(targetShortEdge: Int = 720, jpegQuality: Int = 55): ByteArray? {
        var proc: Process? = null
        return try {
            val tmpFile = "/data/local/tmp/aegis_screen.png"
            proc = Runtime.getRuntime().exec(
                arrayOf("su", "-c", "export PATH=\"$SYS_PATH\"; /system/bin/screencap -p $tmpFile </dev/null >/dev/null 2>&1 && cat $tmpFile")
            )
            val pngBytes = proc.inputStream.readBytes()
            proc.waitFor(6, TimeUnit.SECONDS)
            if (pngBytes.size < 100) return null

            val opts = BitmapFactory.Options().apply { inPreferredConfig = Bitmap.Config.RGB_565 }
            val rawBmp = BitmapFactory.decodeByteArray(pngBytes, 0, pngBytes.size, opts) ?: return null
            val shortSide = minOf(rawBmp.width, rawBmp.height)
            val bmp = if (shortSide > targetShortEdge && shortSide > 0) {
                val scale = targetShortEdge.toFloat() / shortSide.toFloat()
                val nw = (rawBmp.width * scale).toInt().coerceAtLeast(160)
                val nh = (rawBmp.height * scale).toInt().coerceAtLeast(160)
                val scaled = Bitmap.createScaledBitmap(rawBmp, nw, nh, true)
                if (scaled !== rawBmp) rawBmp.recycle()
                scaled
            } else {
                rawBmp
            }
            val out = ByteArrayOutputStream()
            bmp.compress(Bitmap.CompressFormat.JPEG, jpegQuality.coerceIn(30, 85), out)
            bmp.recycle()
            out.toByteArray()
        } catch (_: Exception) {
            null
        } finally {
            try { proc?.destroy() } catch (_: Exception) {}
        }
    }

    fun shellQuote(s: String): String = "'" + s.replace("'", "'\"'\"'") + "'"
}
