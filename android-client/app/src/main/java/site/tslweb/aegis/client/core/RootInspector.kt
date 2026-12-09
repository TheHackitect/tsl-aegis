package site.tslweb.aegis.client.core

import java.io.File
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

    @Volatile
    private var cachedStatus: String? = null

    fun hasSuBinary(): Boolean = suPaths.any { File(it).exists() }

    fun getCachedRootStatus(): String? = cachedStatus

    fun clearCache() {
        cachedStatus = null
    }

    /**
     * Determines root status WITHOUT repeatedly invoking `su` on every telemetry tick.
     *
     * Spawning `su` on a periodic timer triggers Magisk/SuperSU "granted superuser rights" toasts
     * repeatedly and wastes battery. By default (allowSuProbe = false), this returns the cached
     * verified status if available or falls back to a passive binary presence check.
     *
     * Pass allowSuProbe = true only when root has been explicitly authorized by the device owner
     * and we need a one-time verification (e.g. startup or toggling the authorization switch).
     */
    fun detectRootStatus(allowSuProbe: Boolean = false, forceRefresh: Boolean = false): String {
        if (!hasSuBinary()) {
            cachedStatus = "unrooted"
            return "unrooted"
        }

        val existing = cachedStatus
        if (!forceRefresh && existing != null) {
            // If we already verified root (or know it was not granted), reuse cached value
            // instead of re-spawning `su` every telemetry cycle.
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

    fun runCommand(command: String, asRoot: Boolean, timeoutSec: Long = 30): ShellResult {
        var proc: Process? = null
        return try {
            val cmdArray = if (asRoot) arrayOf("su", "-c", command) else arrayOf("/system/bin/sh", "-c", command)
            proc = Runtime.getRuntime().exec(cmdArray)
            val stdoutBuf = StringBuilder()
            val stderrBuf = StringBuilder()

            val outThread = Thread {
                try {
                    proc.inputStream.bufferedReader().use { reader ->
                        val chunk = CharArray(2048)
                        var n: Int
                        while (reader.read(chunk).also { n = it } != -1 && stdoutBuf.length < 32768) {
                            stdoutBuf.append(chunk, 0, minOf(n, 32768 - stdoutBuf.length))
                        }
                    }
                } catch (_: Exception) {}
            }
            val errThread = Thread {
                try {
                    proc.errorStream.bufferedReader().use { reader ->
                        val chunk = CharArray(2048)
                        var n: Int
                        while (reader.read(chunk).also { n = it } != -1 && stderrBuf.length < 16384) {
                            stderrBuf.append(chunk, 0, minOf(n, 16384 - stderrBuf.length))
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
                return ShellResult(stdoutBuf.toString(), (stderrBuf.toString() + "\nCommand timed out after ${timeoutSec}s").trim(), 124)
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
}
