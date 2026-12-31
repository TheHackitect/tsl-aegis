package site.tslweb.aegis.client.core

import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.FileProvider
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import site.tslweb.aegis.client.BuildConfig
import site.tslweb.aegis.client.admin.DpmPolicyEngine
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

data class UpdateInfo(
    val currentVersion: String,
    val latestVersion: String,
    val tagName: String,
    val updateAvailable: Boolean,
    val apkUrl: String,
    val apkSizeBytes: Long,
    val releaseNotes: String,
    val htmlUrl: String
)

/**
 * GitHub Releases + Self-Hosted Server Proxy Auto-Updater for TSL Aegis Client.
 * Supports 3 installation tiers (NEVER requires removing accounts or wiping):
 *  1. Android Enterprise Device Owner Silent Self-Update (`PackageInstaller.Session`)
 *  2. Root Silent Self-Update (`pm install -r` via persistent `su` shell)
 *  3. Standard Unrooted 1-tap `FileProvider` package installer intent
 */
object AppUpdater {
    private const val GITHUB_LATEST_URL = "https://api.github.com/repos/TheHackitect/tsl-aegis/releases/latest"

    private val http = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(120, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()

    fun isNewerVersion(remote: String, local: String): Boolean {
        val r = remote.trim().removePrefix("v").split(".").map { it.takeWhile { c -> c.isDigit() }.toIntOrNull() ?: 0 }
        val l = local.trim().removePrefix("v").split(".").map { it.takeWhile { c -> c.isDigit() }.toIntOrNull() ?: 0 }
        val maxLen = maxOf(r.size, l.size)
        for (i in 0 until maxLen) {
            val rv = r.getOrElse(i) { 0 }
            val lv = l.getOrElse(i) { 0 }
            if (rv != lv) return rv > lv
        }
        return false
    }

    fun checkLatestUpdate(context: Context): Result<UpdateInfo> {
        val current = BuildConfig.VERSION_NAME
        val prefs = AegisPrefs(context)

        // 1. Prefer self-hosted Aegis server proxy first (faster & avoids GitHub rate limits)
        if (prefs.serverUrl.isNotBlank()) {
            try {
                val req = Request.Builder()
                    .url("${prefs.serverUrl}/api/v1/updates/latest")
                    .header("User-Agent", "TSL-Aegis-Client/$current")
                    .build()
                http.newCall(req).execute().use { resp ->
                    if (resp.isSuccessful) {
                        val j = JSONObject(resp.body?.string() ?: "{}")
                        val apkUrl = j.optString("client_apk_url", "")
                        val ver = j.optString("version", current)
                        if (apkUrl.isNotBlank()) {
                            return Result.success(
                                UpdateInfo(
                                    currentVersion = current,
                                    latestVersion = ver,
                                    tagName = j.optString("tag_name", "v$ver"),
                                    updateAvailable = isNewerVersion(ver, current),
                                    apkUrl = apkUrl,
                                    apkSizeBytes = j.optLong("client_apk_size", 0L),
                                    releaseNotes = j.optString("release_notes", ""),
                                    htmlUrl = j.optString("html_url", "https://github.com/TheHackitect/tsl-aegis/releases")
                                )
                            )
                        }
                    }
                }
            } catch (_: Exception) {}
        }

        // 2. Direct GitHub Releases API fallback
        return try {
            val req = Request.Builder()
                .url(GITHUB_LATEST_URL)
                .header("Accept", "application/vnd.github+json")
                .header("User-Agent", "TSL-Aegis-Client/$current")
                .build()
            http.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return Result.failure(Exception("GitHub API returned HTTP ${resp.code}"))
                val j = JSONObject(resp.body?.string() ?: "{}")
                val tag = j.optString("tag_name", "v$current")
                val ver = tag.removePrefix("v")
                var apkUrl = ""
                var apkSize = 0L
                val assets = j.optJSONArray("assets")
                if (assets != null) {
                    for (i in 0 until assets.length()) {
                        val a = assets.getJSONObject(i)
                        val name = a.optString("name", "").lowercase()
                        if (name.endsWith(".apk") && name.contains("client")) {
                            apkUrl = a.optString("browser_download_url", "")
                            apkSize = a.optLong("size", 0L)
                            break
                        }
                    }
                }
                Result.success(
                    UpdateInfo(
                        currentVersion = current,
                        latestVersion = ver,
                        tagName = tag,
                        updateAvailable = isNewerVersion(ver, current) && apkUrl.isNotBlank(),
                        apkUrl = apkUrl,
                        apkSizeBytes = apkSize,
                        releaseNotes = j.optString("body", ""),
                        htmlUrl = j.optString("html_url", "https://github.com/TheHackitect/tsl-aegis/releases")
                    )
                )
            }
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    fun downloadAndSelfUpdate(
        context: Context,
        customUrl: String = "",
        force: Boolean = false,
        onBeforeCommit: ((String) -> Unit)? = null
    ): Pair<Boolean, String> {
        val targetUrl = if (customUrl.isNotBlank()) customUrl else {
            val info = checkLatestUpdate(context).getOrElse { return false to "Update check failed: ${it.message}" }
            if (!force && !info.updateAvailable) {
                return true to "Already up to date (installed v${info.currentVersion}, latest v${info.latestVersion})."
            }
            if (info.apkUrl.isBlank()) return false to "No client APK asset found on latest release (${info.tagName})."
            info.apkUrl
        }

        val dir = File(context.cacheDir, "updates").apply { mkdirs() }
        val apkFile = File(dir, "tsl-aegis-client-update.apk")
        try {
            val req = Request.Builder().url(targetUrl).header("User-Agent", "TSL-Aegis-Client/${BuildConfig.VERSION_NAME}").build()
            http.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return false to "APK download failed: HTTP ${resp.code}"
                val body = resp.body ?: return false to "Empty APK response"
                apkFile.outputStream().use { out -> body.byteStream().copyTo(out) }
            }
            if (apkFile.length() < 100_000) return false to "Downloaded APK appears truncated (${apkFile.length()} bytes)."
        } catch (e: Exception) {
            return false to "Download error: ${e.message}"
        }

        // Verify downloaded APK matches our package ID & release signing certificate before installing!
        val (sigOk, sigMsg, archiveVersion) = verifyApkMatchesCurrentApp(context, apkFile)
        if (!sigOk) {
            apkFile.delete()
            return false to "Update aborted for security: $sigMsg"
        }

        if (!force && archiveVersion.isNotBlank() && !isNewerVersion(archiveVersion, BuildConfig.VERSION_NAME)) {
            apkFile.delete()
            return true to "Already up to date (installed v${BuildConfig.VERSION_NAME}, release v$archiveVersion)."
        }

        // Tier 1: Silent Device Owner PackageInstaller.Session (zero prompt, preserves Device Owner & accounts!)
        if (site.tslweb.aegis.client.admin.AegisDeviceAdminReceiver.isDeviceOwner(context)) {
            val commitMsg = "Silent Device Owner self-update committed ($sigMsg). App restarting automatically..."
            onBeforeCommit?.invoke(commitMsg)
            if (DpmPolicyEngine.installApkSilentPackageInstaller(context, apkFile)) {
                return true to commitMsg
            }
        }

        // Tier 2: Root silent `pm install -r`
        if (RootInspector.detectRootStatus(allowSuProbe = false) == "rooted" || RootInspector.hasSuBinary()) {
            val commitMsg = "Root silent in-place self-update executing ($sigMsg). App restarting automatically..."
            onBeforeCommit?.invoke(commitMsg)
            val tmpTarget = "/data/local/tmp/aegis_self_update.apk"
            val copyRes = RootInspector.runCommand(
                "cp ${RootInspector.shellQuote(apkFile.absolutePath)} $tmpTarget && chmod 644 $tmpTarget && pm install -r $tmpTarget; RC=\$?; rm -f $tmpTarget; exit \$RC",
                asRoot = true,
                timeoutSec = 90
            )
            if (copyRes.exitCode == 0) {
                return true to "Root silent in-place self-update succeeded ($sigMsg)."
            }
        }

        // Tier 3: Standard unrooted 1-tap FileProvider install prompt
        return try {
            val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", apkFile)
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, "application/vnd.android.package-archive")
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            context.startActivity(intent)
            true to "Update downloaded ($sigMsg). Opened Android installer prompt for 1-tap upgrade."
        } catch (e: Exception) {
            false to "Unable to launch package installer: ${e.message}"
        }
    }

    @Suppress("DEPRECATION")
    private fun verifyApkMatchesCurrentApp(context: Context, apkFile: File): Triple<Boolean, String, String> {
        return try {
            val pm = context.packageManager
            val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) PackageManager.GET_SIGNING_CERTIFICATES else PackageManager.GET_SIGNATURES
            val archiveInfo: PackageInfo = pm.getPackageArchiveInfo(apkFile.absolutePath, flags)
                ?: return Triple(false, "Invalid APK archive", "")
            if (archiveInfo.packageName != context.packageName) {
                return Triple(false, "Package mismatch (${archiveInfo.packageName} != ${context.packageName})", "")
            }
            val currentInfo = pm.getPackageInfo(context.packageName, flags)
            val curSha = firstSignerSha256(currentInfo)
            val newSha = firstSignerSha256(archiveInfo)
            if (curSha.isNotEmpty() && newSha.isNotEmpty() && curSha != newSha) {
                return Triple(false, "Signing certificate mismatch! Refusing untrusted APK.", "")
            }
            val ver = archiveInfo.versionName ?: ""
            Triple(true, "v$ver (verified signature)", ver)
        } catch (e: Exception) {
            Triple(false, "APK verification error: ${e.message}", "")
        }
    }

    @Suppress("DEPRECATION")
    private fun firstSignerSha256(info: PackageInfo): String {
        val sigBytes = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            info.signingInfo?.apkContentsSigners?.firstOrNull()?.toByteArray()
        } else {
            info.signatures?.firstOrNull()?.toByteArray()
        } ?: return ""
        val digest = MessageDigest.getInstance("SHA-256").digest(sigBytes)
        return digest.joinToString("") { "%02x".format(it) }
    }
}
