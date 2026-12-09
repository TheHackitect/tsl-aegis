package site.tslweb.aegis.client.core

import android.Manifest
import android.annotation.SuppressLint
import android.app.ActivityManager
import android.app.admin.DevicePolicyManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.wifi.WifiInfo
import android.net.wifi.WifiManager
import android.os.BatteryManager
import android.os.Build
import android.os.Environment
import android.os.StatFs
import android.provider.Settings
import androidx.core.content.ContextCompat
import org.json.JSONArray
import org.json.JSONObject
import site.tslweb.aegis.client.BuildConfig
import java.io.File
import java.security.MessageDigest

object TelemetryCollector {
    private var lastCpuTotal: Long = 0L
    private var lastCpuIdle: Long = 0L

    fun isDeviceOwner(context: Context): Boolean {
        val dpm = context.getSystemService(Context.DEVICE_POLICY_SERVICE) as? DevicePolicyManager
        return dpm?.isDeviceOwnerApp(context.packageName) == true
    }

    /**
     * Computes a deterministic non-PII device identity hash for tamper/re-enrollment verification.
     */
    @SuppressLint("HardwareIds")
    fun computeIdentityHash(context: Context): String {
        val androidId = try {
            Settings.Secure.getString(context.contentResolver, Settings.Secure.ANDROID_ID) ?: ""
        } catch (_: Exception) { "" }
        val material = listOf(
            Build.BRAND,
            Build.MANUFACTURER,
            Build.MODEL,
            Build.BOARD,
            Build.HARDWARE,
            Build.FINGERPRINT,
            androidId
        ).joinToString("|")
        return AegisCrypto.sha256Hex(material.toByteArray(Charsets.UTF_8))
    }

    /**
     * Returns the SHA-256 fingerprint of this APK's signing certificate for integrity verification.
     */
    fun getSigningCertSha256(context: Context): String {
        return try {
            val pm = context.packageManager
            val certBytes = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                val info = pm.getPackageInfo(context.packageName, PackageManager.GET_SIGNING_CERTIFICATES)
                val signers = info.signingInfo?.apkContentsSigners
                signers?.firstOrNull()?.toByteArray()
            } else {
                @Suppress("DEPRECATION")
                val info = pm.getPackageInfo(context.packageName, PackageManager.GET_SIGNATURES)
                @Suppress("DEPRECATION")
                info.signatures?.firstOrNull()?.toByteArray()
            } ?: return ""
            val digest = MessageDigest.getInstance("SHA-256").digest(certBytes)
            digest.joinToString("") { "%02x".format(it) }
        } catch (_: Exception) {
            ""
        }
    }

    private fun readCpuUsagePct(): Double {
        return try {
            val line = File("/proc/stat").useLines { it.firstOrNull { l -> l.startsWith("cpu ") } } ?: return 0.0
            val parts = line.trim().split(Regex("\\s+")).drop(1).mapNotNull { it.toLongOrNull() }
            if (parts.size < 4) return 0.0
            val idle = parts[3] + parts.getOrElse(4) { 0L }
            val total = parts.sum()
            val prevTotal = lastCpuTotal
            val prevIdle = lastCpuIdle
            lastCpuTotal = total
            lastCpuIdle = idle
            if (prevTotal == 0L || total <= prevTotal) return 0.0
            val diffTotal = (total - prevTotal).toDouble()
            val diffIdle = (idle - prevIdle).toDouble()
            (((diffTotal - diffIdle) / diffTotal) * 100.0).coerceIn(0.0, 100.0)
        } catch (_: Exception) {
            0.0
        }
    }

    @SuppressLint("MissingPermission")
    private fun readWifiDetails(context: Context, caps: NetworkCapabilities?): Pair<String, Int> {
        var ssid = ""
        var rssi = 0
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val info = caps?.transportInfo as? WifiInfo
                if (info != null) {
                    rssi = info.rssi
                    val rawSsid = info.ssid?.trim('"') ?: ""
                    if (rawSsid.isNotEmpty() && rawSsid != "<unknown ssid>") ssid = rawSsid
                }
            }
            if (ssid.isEmpty() || rssi == 0) {
                val fineGranted = ContextCompat.checkSelfPermission(
                    context,
                    Manifest.permission.ACCESS_FINE_LOCATION
                ) == PackageManager.PERMISSION_GRANTED
                if (fineGranted) {
                    val wm = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
                    @Suppress("DEPRECATION")
                    val info = wm?.connectionInfo
                    if (info != null) {
                        if (rssi == 0 && info.rssi != -127) rssi = info.rssi
                        val rawSsid = info.ssid?.trim('"') ?: ""
                        if (ssid.isEmpty() && rawSsid.isNotEmpty() && rawSsid != "<unknown ssid>") {
                            ssid = rawSsid
                        }
                    }
                }
            }
        } catch (_: Exception) {}
        return ssid to rssi
    }

    private fun collectUserAppsSummary(context: Context): JSONArray {
        val arr = JSONArray()
        try {
            val pm = context.packageManager
            val packages = pm.getInstalledApplications(PackageManager.GET_META_DATA)
            packages.asSequence()
                .filter { (it.flags and ApplicationInfo.FLAG_SYSTEM) == 0 }
                .map { it.packageName }
                .sorted()
                .take(40)
                .forEach { arr.put(it) }
        } catch (_: Exception) {}
        return arr
    }

    fun collect(context: Context, prefs: AegisPrefs): JSONObject {
        val batIntent = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val level = batIntent?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val scale = batIntent?.getIntExtra(BatteryManager.EXTRA_SCALE, 100) ?: 100
        val batteryPct = if (level >= 0 && scale > 0) (level * 100) / scale else -1
        val status = batIntent?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1
        val charging = status == BatteryManager.BATTERY_STATUS_CHARGING || status == BatteryManager.BATTERY_STATUS_FULL
        val tempTenths = batIntent?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0) ?: 0
        val healthCode = batIntent?.getIntExtra(BatteryManager.EXTRA_HEALTH, BatteryManager.BATTERY_HEALTH_UNKNOWN)
        val health = when (healthCode) {
            BatteryManager.BATTERY_HEALTH_GOOD -> "good"
            BatteryManager.BATTERY_HEALTH_OVERHEAT -> "overheat"
            BatteryManager.BATTERY_HEALTH_DEAD -> "dead"
            BatteryManager.BATTERY_HEALTH_COLD -> "cold"
            else -> "unknown"
        }

        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val mi = ActivityManager.MemoryInfo()
        am.getMemoryInfo(mi)
        val ramTotalMB = mi.totalMem / (1024 * 1024)
        val ramUsedMB = (mi.totalMem - mi.availMem) / (1024 * 1024)

        val stat = StatFs(Environment.getDataDirectory().path)
        val storageTotalMB = stat.totalBytes / (1024 * 1024)
        val storageUsedMB = (stat.totalBytes - stat.availableBytes) / (1024 * 1024)

        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val caps = cm.getNetworkCapabilities(cm.activeNetwork)
        val netType = when {
            caps == null -> "OFFLINE"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "WIFI"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "CELLULAR"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> "ETHERNET"
            else -> "OTHER"
        }

        val (wifiSsid, signalDbm) = if (netType == "WIFI") {
            readWifiDetails(context, caps)
        } else {
            "" to 0
        }

        // Never spawn `su` on every telemetry tick! Reuse cached status or passive check.
        val rootStatus = RootInspector.detectRootStatus(allowSuProbe = false)
        val adbEnabled = try {
            Settings.Global.getInt(context.contentResolver, Settings.Global.ADB_ENABLED, 0) == 1
        } catch (_: Exception) { false }

        val extra = JSONObject().apply {
            put("adb_enabled", adbEnabled)
            put("root_shell_authorized", prefs.rootShellAuthorized)
            put("telemetry_interval_sec", prefs.telemetryIntervalSec)
            put("location_interval_sec", prefs.locationIntervalSec)
            put("apk_cert_sha256", getSigningCertSha256(context).take(16))
        }

        return JSONObject().apply {
            put("battery_pct", batteryPct)
            put("charging", charging)
            put("battery_temp", tempTenths / 10.0)
            put("battery_health", health)
            put("ram_used_mb", ramUsedMB)
            put("ram_total_mb", ramTotalMB)
            put("storage_used_mb", storageUsedMB)
            put("storage_total_mb", storageTotalMB)
            put("cpu_pct", readCpuUsagePct())
            put("wifi_ssid", wifiSsid.ifEmpty { netType })
            put("network_type", netType)
            put("signal_dbm", signalDbm)
            put("running_apps", collectUserAppsSummary(context))
            put("extra_json", extra.toString())
            put("os_version", "Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})")
            put("security_patch", Build.VERSION.SECURITY_PATCH)
            put("root_status", rootStatus)
            put("device_owner", isDeviceOwner(context))
            put("app_version", BuildConfig.VERSION_NAME)
        }
    }
}
