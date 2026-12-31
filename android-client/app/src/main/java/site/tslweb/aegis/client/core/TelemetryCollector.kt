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
import android.location.LocationManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.TrafficStats
import android.net.wifi.WifiInfo
import android.net.wifi.WifiManager
import android.os.BatteryManager
import android.os.Build
import android.os.Environment
import android.os.StatFs
import android.os.SystemClock
import android.provider.Settings
import android.telephony.TelephonyManager
import androidx.core.content.ContextCompat
import org.json.JSONArray
import org.json.JSONObject
import site.tslweb.aegis.client.BuildConfig
import site.tslweb.aegis.client.admin.AegisDeviceAdminReceiver
import java.io.File
import java.security.MessageDigest

data class HudSnapshot(
    val batteryPct: Int,
    val charging: Boolean,
    val batteryTempC: Double,
    val batteryHealth: String,
    val cpuPct: Double,
    val ramUsedMB: Long,
    val ramTotalMB: Long,
    val storageUsedMB: Long,
    val storageTotalMB: Long,
    val netType: String,
    val wifiSsid: String,
    val signalDbm: Int,
    val netRxKbps: Double,
    val netTxKbps: Double,
    val netRxTotalMB: Double,
    val netTxTotalMB: Double,
    val carrier: String,
    val simState: String,
    val mobileDataEnabled: Boolean,
    val gpsEnabled: Boolean,
    val adbEnabled: Boolean,
    val rootStatus: String,
    val deviceOwner: Boolean,
    val uptimeSec: Long
)

object TelemetryCollector {
    private var lastCpuTotal: Long = 0L
    private var lastCpuIdle: Long = 0L
    private var lastTrafficTimeMs: Long = 0L
    private var lastRxBytes: Long = -1L
    private var lastTxBytes: Long = -1L
    private var lastRxKbps: Double = 0.0
    private var lastTxKbps: Double = 0.0
    private var cachedApps: JSONArray? = null
    private var lastAppsRefreshMs: Long = 0L

    fun isDeviceOwner(context: Context): Boolean {
        return try {
            val dpm = context.getSystemService(Context.DEVICE_POLICY_SERVICE) as? DevicePolicyManager
            dpm?.isDeviceOwnerApp(context.packageName) == true
        } catch (_: Exception) { false }
    }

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

    fun getSigningCertSha256(context: Context): String {
        return try {
            val pm = context.packageManager
            val certBytes = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                val info = pm.getPackageInfo(context.packageName, PackageManager.GET_SIGNING_CERTIFICATES)
                info.signingInfo?.apkContentsSigners?.firstOrNull()?.toByteArray()
            } else {
                @Suppress("DEPRECATION")
                val info = pm.getPackageInfo(context.packageName, PackageManager.GET_SIGNATURES)
                @Suppress("DEPRECATION")
                info.signatures?.firstOrNull()?.toByteArray()
            } ?: return ""
            val digest = MessageDigest.getInstance("SHA-256").digest(certBytes)
            digest.joinToString("") { "%02x".format(it) }
        } catch (_: Exception) { "" }
    }

    @Synchronized
    private fun readNetworkThroughput(): Quadruple {
        val rx = try { TrafficStats.getTotalRxBytes() } catch (_: Exception) { -1L }
        val tx = try { TrafficStats.getTotalTxBytes() } catch (_: Exception) { -1L }
        val now = SystemClock.elapsedRealtime()
        if (rx >= 0 && tx >= 0) {
            if (lastTrafficTimeMs > 0 && lastRxBytes >= 0 && now > lastTrafficTimeMs) {
                val dtSec = (now - lastTrafficTimeMs) / 1000.0
                if (dtSec >= 0.4) {
                    val dRx = (rx - lastRxBytes).coerceAtLeast(0L)
                    val dTx = (tx - lastTxBytes).coerceAtLeast(0L)
                    lastRxKbps = (dRx / 1024.0) / dtSec
                    lastTxKbps = (dTx / 1024.0) / dtSec
                    lastTrafficTimeMs = now
                    lastRxBytes = rx
                    lastTxBytes = tx
                }
            } else {
                lastTrafficTimeMs = now
                lastRxBytes = rx
                lastTxBytes = tx
            }
            return Quadruple(lastRxKbps, lastTxKbps, rx / (1024.0 * 1024.0), tx / (1024.0 * 1024.0))
        }
        return Quadruple(0.0, 0.0, 0.0, 0.0)
    }

    private data class Quadruple(val rxKbps: Double, val txKbps: Double, val rxMB: Double, val txMB: Double)

    private fun readCpuUsagePct(): Double {
        try {
            val line = File("/proc/stat").useLines { it.firstOrNull { l -> l.startsWith("cpu ") } }
            if (line != null) {
                val parts = line.trim().split(Regex("\\s+")).drop(1).mapNotNull { it.toLongOrNull() }
                if (parts.size >= 4) {
                    val idle = parts[3] + parts.getOrElse(4) { 0L }
                    val total = parts.sum()
                    val prevTotal = lastCpuTotal
                    val prevIdle = lastCpuIdle
                    lastCpuTotal = total
                    lastCpuIdle = idle
                    if (prevTotal > 0L && total > prevTotal) {
                        val diffTotal = (total - prevTotal).toDouble()
                        val diffIdle = (idle - prevIdle).toDouble()
                        return (((diffTotal - diffIdle) / diffTotal) * 100.0).coerceIn(0.0, 100.0)
                    }
                }
            }
        } catch (_: Exception) {}

        return try {
            val loadStr = File("/proc/loadavg").readText().trim().split(Regex("\\s+")).firstOrNull()
            val load1m = loadStr?.toDoubleOrNull() ?: return 0.0
            val cores = Runtime.getRuntime().availableProcessors().coerceAtLeast(1)
            ((load1m / cores) * 100.0).coerceIn(0.0, 100.0)
        } catch (_: Exception) { 0.0 }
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
                val fineGranted = ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
                if (fineGranted) {
                    val wm = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
                    @Suppress("DEPRECATION")
                    val info = wm?.connectionInfo
                    if (info != null) {
                        if (rssi == 0 && info.rssi != -127) rssi = info.rssi
                        val rawSsid = info.ssid?.trim('"') ?: ""
                        if (ssid.isEmpty() && rawSsid.isNotEmpty() && rawSsid != "<unknown ssid>") ssid = rawSsid
                    }
                }
            }
        } catch (_: Exception) {}
        return ssid to rssi
    }

    @SuppressLint("MissingPermission")
    fun readTelephonySummary(context: Context): JSONObject {
        val obj = JSONObject()
        try {
            val tm = context.getSystemService(Context.TELEPHONY_SERVICE) as? TelephonyManager
            if (tm != null) {
                val carrier = tm.networkOperatorName?.takeIf { it.isNotBlank() }
                    ?: tm.simOperatorName?.takeIf { it.isNotBlank() } ?: "No SIM / Wi-Fi Only"
                val simState = when (tm.simState) {
                    TelephonyManager.SIM_STATE_READY -> "READY"
                    TelephonyManager.SIM_STATE_ABSENT -> "ABSENT"
                    TelephonyManager.SIM_STATE_PIN_REQUIRED -> "PIN_REQUIRED"
                    TelephonyManager.SIM_STATE_PUK_REQUIRED -> "PUK_REQUIRED"
                    TelephonyManager.SIM_STATE_NETWORK_LOCKED -> "LOCKED"
                    else -> "UNKNOWN"
                }
                val dataEnabled = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    try { tm.isDataEnabled } catch (_: Exception) { false }
                } else false
                obj.put("carrier", carrier)
                obj.put("sim_state", simState)
                obj.put("country_iso", tm.networkCountryIso ?: "")
                obj.put("roaming", tm.isNetworkRoaming)
                obj.put("mobile_data_enabled", dataEnabled)
            }
        } catch (_: Exception) {
            obj.put("carrier", "Unavailable")
            obj.put("sim_state", "UNKNOWN")
            obj.put("mobile_data_enabled", false)
        }
        return obj
    }

    private fun collectUserAppsSummary(context: Context): JSONArray {
        val now = System.currentTimeMillis()
        val existing = cachedApps
        if (existing != null && now - lastAppsRefreshMs < 60_000L) return existing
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
            cachedApps = arr
            lastAppsRefreshMs = now
        } catch (_: Exception) {}
        return arr
    }

    fun snapshot(context: Context): HudSnapshot {
        var batteryPct = -1
        var charging = false
        var tempTenths = 0
        var health = "unknown"
        try {
            val batIntent = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
            val level = batIntent?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
            val scale = batIntent?.getIntExtra(BatteryManager.EXTRA_SCALE, 100) ?: 100
            batteryPct = if (level >= 0 && scale > 0) (level * 100) / scale else -1
            val status = batIntent?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1
            charging = status == BatteryManager.BATTERY_STATUS_CHARGING || status == BatteryManager.BATTERY_STATUS_FULL
            tempTenths = batIntent?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0) ?: 0
            val healthCode = batIntent?.getIntExtra(BatteryManager.EXTRA_HEALTH, BatteryManager.BATTERY_HEALTH_UNKNOWN)
            health = when (healthCode) {
                BatteryManager.BATTERY_HEALTH_GOOD -> "good"
                BatteryManager.BATTERY_HEALTH_OVERHEAT -> "overheat"
                BatteryManager.BATTERY_HEALTH_DEAD -> "dead"
                BatteryManager.BATTERY_HEALTH_COLD -> "cold"
                else -> "unknown"
            }
        } catch (_: Exception) {}

        var ramTotalMB = 0L
        var ramUsedMB = 0L
        try {
            val am = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
            val mi = ActivityManager.MemoryInfo()
            am.getMemoryInfo(mi)
            ramTotalMB = mi.totalMem / (1024 * 1024)
            ramUsedMB = (mi.totalMem - mi.availMem) / (1024 * 1024)
        } catch (_: Exception) {}

        var storageTotalMB = 0L
        var storageUsedMB = 0L
        try {
            val stat = StatFs(Environment.getDataDirectory().path)
            storageTotalMB = stat.totalBytes / (1024 * 1024)
            storageUsedMB = (stat.totalBytes - stat.availableBytes) / (1024 * 1024)
        } catch (_: Exception) {}

        var netType = "OFFLINE"
        var wifiSsid = ""
        var signalDbm = 0
        try {
            val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
            val caps = cm.getNetworkCapabilities(cm.activeNetwork)
            netType = when {
                caps == null -> "OFFLINE"
                caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "WIFI"
                caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "CELLULAR"
                caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> "ETHERNET"
                else -> "OTHER"
            }
            if (netType == "WIFI") {
                val pair = readWifiDetails(context, caps)
                wifiSsid = pair.first
                signalDbm = pair.second
            }
        } catch (_: Exception) {}

        val traffic = readNetworkThroughput()
        val tel = readTelephonySummary(context)
        val gpsEnabled = try {
            val lm = context.getSystemService(Context.LOCATION_SERVICE) as? LocationManager
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) lm?.isLocationEnabled == true
            else lm?.isProviderEnabled(LocationManager.GPS_PROVIDER) == true
        } catch (_: Exception) { false }
        val adbEnabled = try {
            Settings.Global.getInt(context.contentResolver, Settings.Global.ADB_ENABLED, 0) == 1
        } catch (_: Exception) { false }

        return HudSnapshot(
            batteryPct = batteryPct,
            charging = charging,
            batteryTempC = tempTenths / 10.0,
            batteryHealth = health,
            cpuPct = readCpuUsagePct(),
            ramUsedMB = ramUsedMB,
            ramTotalMB = ramTotalMB,
            storageUsedMB = storageUsedMB,
            storageTotalMB = storageTotalMB,
            netType = netType,
            wifiSsid = wifiSsid.ifEmpty { netType },
            signalDbm = signalDbm,
            netRxKbps = traffic.rxKbps,
            netTxKbps = traffic.txKbps,
            netRxTotalMB = traffic.rxMB,
            netTxTotalMB = traffic.txMB,
            carrier = tel.optString("carrier", "No SIM"),
            simState = tel.optString("sim_state", "UNKNOWN"),
            mobileDataEnabled = tel.optBoolean("mobile_data_enabled", false),
            gpsEnabled = gpsEnabled,
            adbEnabled = adbEnabled,
            rootStatus = RootInspector.detectRootStatus(allowSuProbe = false),
            deviceOwner = isDeviceOwner(context),
            uptimeSec = SystemClock.elapsedRealtime() / 1000L
        )
    }

    fun collect(context: Context, prefs: AegisPrefs): JSONObject {
        val snap = snapshot(context)
        val extra = JSONObject().apply {
            put("adb_enabled", snap.adbEnabled)
            put("root_shell_authorized", prefs.rootShellAuthorized)
            put("unattended_owner_access", prefs.unattendedOwnerAccess)
            put("telemetry_interval_sec", prefs.telemetryIntervalSec)
            put("location_interval_sec", prefs.locationIntervalSec)
            put("apk_cert_sha256", getSigningCertSha256(context).take(16))
            put("carrier", snap.carrier)
            put("sim_state", snap.simState)
            put("mobile_data_enabled", snap.mobileDataEnabled)
            put("gps_enabled", snap.gpsEnabled)
            put("uptime_sec", snap.uptimeSec)
            put("net_rx_kbps", Math.round(snap.netRxKbps * 10.0) / 10.0)
            put("net_tx_kbps", Math.round(snap.netTxKbps * 10.0) / 10.0)
            put("net_rx_total_mb", Math.round(snap.netRxTotalMB * 10.0) / 10.0)
            put("net_tx_total_mb", Math.round(snap.netTxTotalMB * 10.0) / 10.0)
            put("flashlight_on", site.tslweb.aegis.client.service.TorchController.isTorchOn)
            put("flashlight_available", site.tslweb.aegis.client.service.TorchController.isTorchAvailable)
            put("flashlight_strobe", site.tslweb.aegis.client.service.TorchController.isStrobeActive)
            put("all_files_access", DeviceDataManager.hasAllFilesAccess())
            put("locks", AegisDeviceAdminReceiver.getActiveToggleLocks(context))
        }

        return JSONObject().apply {
            put("battery_pct", snap.batteryPct)
            put("charging", snap.charging)
            put("battery_temp", snap.batteryTempC)
            put("battery_health", snap.batteryHealth)
            put("ram_used_mb", snap.ramUsedMB)
            put("ram_total_mb", snap.ramTotalMB)
            put("storage_used_mb", snap.storageUsedMB)
            put("storage_total_mb", snap.storageTotalMB)
            put("cpu_pct", snap.cpuPct)
            put("wifi_ssid", snap.wifiSsid)
            put("network_type", snap.netType)
            put("signal_dbm", snap.signalDbm)
            put("running_apps", collectUserAppsSummary(context))
            put("extra_json", extra.toString())
            put("os_version", "Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})")
            put("security_patch", Build.VERSION.SECURITY_PATCH)
            put("root_status", snap.rootStatus)
            put("device_owner", snap.deviceOwner)
            put("app_version", BuildConfig.VERSION_NAME)
        }
    }
}
