package site.tslweb.aegis.client.core

import java.io.File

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
        "/magisk/.core/bin/su"
    )

    fun hasSuBinary(): Boolean = suPaths.any { File(it).exists() }

    /**
     * Checks whether root (su) is both installed and granted to TSL Aegis.
     */
    fun detectRootStatus(): String {
        if (!hasSuBinary()) return "unrooted"
        return try {
            val res = runCommand("id", asRoot = true)
            if (res.exitCode == 0 && res.stdout.contains("uid=0")) "rooted" else "su_available_not_granted"
        } catch (_: Exception) {
            "su_available_not_granted"
        }
    }

    fun runCommand(command: String, asRoot: Boolean): ShellResult {
        return try {
            val cmdArray = if (asRoot) arrayOf("su", "-c", command) else arrayOf("/system/bin/sh", "-c", command)
            val proc = Runtime.getRuntime().exec(cmdArray)
            val stdout = proc.inputStream.bufferedReader().readText()
            val stderr = proc.errorStream.bufferedReader().readText()
            val code = proc.waitFor()
            ShellResult(stdout.take(32768), stderr.take(16384), code)
        } catch (e: Exception) {
            ShellResult("", e.message ?: "command execution error", 1)
        }
    }
}
