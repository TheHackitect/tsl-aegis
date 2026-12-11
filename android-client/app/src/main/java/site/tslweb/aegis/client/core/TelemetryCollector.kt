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
    private var cachedApps: JSONArray? = null
    private var lastAppsRefreshMs: Long = 0L

    fun isDeviceOwner(context: Context): Boolean {
        val dpm = context.getSystemService(Context.DEVICE_POLICY_SERVICE) as? DevicePolicyManager
        return dpm?.isDeviceOwnerApp(context.packageName) == true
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
        } catch (_: Exception) {
            ""
        }
    }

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

        // Fallback when SELinux restricts /proc/stat: read /proc/loadavg normalized by core count
        return try {
            val loadStr = File("/proc/loadavg").readText().trim().split(Regex("\\s+")).firstOrNull()
            val load1m = loadStr?.toDoubleOrNull() ?: return 0.0
            val cores = Runtime.getRuntime().availableProcessors().coerceAtLeast(1)
            ((load1m / cores) * 100.0).coerceIn(0.0, 100.0)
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
                } else {
                    false
                }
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
        // Cache user app inventory for 60s so 1-second telemetry ticks stay blazing fast
        if (existing != null && now - lastAppsRefreshMs < 60_000L) {
            return existing
        }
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

        val (wifiSsid, signalDbm) = if (netType == "WIFI") readWifiDetails(context, caps) else "" to 0
        val tel = readTelephonySummary(context)
        val lm = context.getSystemService(Context.LOCATION_SERVICE) as? LocationManager
        val gpsEnabled = try {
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
