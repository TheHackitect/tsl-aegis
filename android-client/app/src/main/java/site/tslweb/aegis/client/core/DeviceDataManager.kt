package site.tslweb.aegis.client.core

import android.Manifest
import android.accounts.AccountManager
import android.annotation.SuppressLint
import android.app.usage.UsageStatsManager
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.CallLog
import android.provider.ContactsContract
import android.provider.Settings
import android.telephony.SubscriptionManager
import android.telephony.TelephonyManager
import android.util.Base64
import androidx.core.content.ContextCompat
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * Granular device management provider for Telephony, SMS, Calls, Contacts, Storage, Accounts & App Usage.
 * All operations require explicit owner-granted Android permissions (or Device Owner policy grants)
 * and every call is audit-logged on the self-hosted TSL Aegis server.
 */
object DeviceDataManager {

    private fun hasPerm(context: Context, perm: String): Boolean =
        ContextCompat.checkSelfPermission(context, perm) == PackageManager.PERMISSION_GRANTED

    @SuppressLint("MissingPermission", "HardwareIds")
    fun getFullTelephony(context: Context): JSONObject {
        val out = JSONObject()
        try {
            val tm = context.getSystemService(Context.TELEPHONY_SERVICE) as? TelephonyManager
            if (tm != null) {
                out.put("carrier", tm.networkOperatorName?.ifBlank { tm.simOperatorName } ?: "No SIM")
                out.put("sim_operator", tm.simOperatorName ?: "")
                out.put("country_iso", tm.networkCountryIso ?: "")
                out.put("roaming", tm.isNetworkRoaming)
                out.put("sim_state", when (tm.simState) {
                    TelephonyManager.SIM_STATE_READY -> "READY"
                    TelephonyManager.SIM_STATE_ABSENT -> "ABSENT"
                    TelephonyManager.SIM_STATE_PIN_REQUIRED -> "PIN_REQUIRED"
                    TelephonyManager.SIM_STATE_PUK_REQUIRED -> "PUK_REQUIRED"
                    TelephonyManager.SIM_STATE_NETWORK_LOCKED -> "LOCKED"
                    else -> "UNKNOWN"
                })
                out.put("call_state", when (tm.callState) {
                    TelephonyManager.CALL_STATE_IDLE -> "IDLE"
                    TelephonyManager.CALL_STATE_RINGING -> "RINGING"
                    TelephonyManager.CALL_STATE_OFFHOOK -> "IN_CALL"
                    else -> "UNKNOWN"
                })
                out.put("data_enabled", if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    try { tm.isDataEnabled } catch (_: Exception) { false }
                } else false)
                out.put("airplane_mode", try {
                    Settings.Global.getInt(context.contentResolver, Settings.Global.AIRPLANE_MODE_ON, 0) == 1
                } catch (_: Exception) { false })

                if (hasPerm(context, Manifest.permission.READ_PHONE_STATE)) {
                    val netTypeInt = try {
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) tm.dataNetworkType else @Suppress("DEPRECATION") tm.networkType
                    } catch (_: Exception) { 0 }
                    out.put("radio_generation", when (netTypeInt) {
                        TelephonyManager.NETWORK_TYPE_LTE -> "4G LTE"
                        TelephonyManager.NETWORK_TYPE_NR -> "5G NR"
                        TelephonyManager.NETWORK_TYPE_HSPAP, TelephonyManager.NETWORK_TYPE_HSPA,
                        TelephonyManager.NETWORK_TYPE_UMTS, TelephonyManager.NETWORK_TYPE_HSDPA -> "3G HSPA"
                        TelephonyManager.NETWORK_TYPE_EDGE, TelephonyManager.NETWORK_TYPE_GPRS -> "2G EDGE/GPRS"
                        else -> "UNKNOWN ($netTypeInt)"
                    })
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                        val dbm = try { tm.signalStrength?.cellSignalStrengths?.firstOrNull()?.dbm } catch (_: Exception) { null }
                        if (dbm != null) out.put("cell_signal_dbm", dbm)
                    }
                    try {
                        @Suppress("DEPRECATION")
                        val line1 = tm.line1Number
                        if (!line1.isNullOrBlank()) out.put("phone_number", line1)
                    } catch (_: Exception) {}
                }
            }

            // Dual-SIM / Subscription details
            val sims = JSONArray()
            if (hasPerm(context, Manifest.permission.READ_PHONE_STATE)) {
                val sm = context.getSystemService(Context.TELEPHONY_SUBSCRIPTION_SERVICE) as? SubscriptionManager
                val activeList = try { sm?.activeSubscriptionInfoList } catch (_: Exception) { null }
                activeList?.forEach { info ->
                    sims.put(JSONObject().apply {
                        put("slot", info.simSlotIndex)
                        put("carrier", info.carrierName?.toString() ?: "")
                        put("display_name", info.displayName?.toString() ?: "")
                        put("country_iso", info.countryIso ?: "")
                        @Suppress("DEPRECATION")
                        put("number", info.number ?: "")
                        put("mcc_mnc", "${info.mccString ?: ""}/${info.mncString ?: ""}")
                    })
                }
            }
            out.put("sims", sims)
        } catch (e: Exception) {
            out.put("error", e.message ?: "telephony read error")
        }
        return out
    }

    fun listSms(context: Context, box: String = "all", limit: Int = 50): JSONObject {
        if (!hasPerm(context, Manifest.permission.READ_SMS)) {
            return JSONObject().put("error", "READ_SMS permission not granted. Tap Grant All Permissions.")
        }
        val uriStr = when (box.lowercase()) {
            "inbox" -> "content://sms/inbox"
            "sent" -> "content://sms/sent"
            else -> "content://sms"
        }
        val arr = JSONArray()
        try {
            val cursor = context.contentResolver.query(
                Uri.parse(uriStr),
                arrayOf("_id", "address", "body", "date", "type", "read"),
                null,
                null,
                "date DESC"
            )
            cursor?.use { c ->
                var count = 0
                val max = limit.coerceIn(1, 200)
                while (c.moveToNext() && count < max) {
                    val typeCode = c.getInt(4)
                    arr.put(JSONObject().apply {
                        put("id", c.getString(0) ?: "")
                        put("address", c.getString(1) ?: "")
                        put("body", c.getString(2) ?: "")
                        put("date_ms", c.getLong(3))
                        put("type", when (typeCode) {
                            1 -> "inbox"
                            2 -> "sent"
                            3 -> "draft"
                            else -> "other"
                        })
                        put("read", c.getInt(5) == 1)
                    })
                    count++
                }
            }
        } catch (e: Exception) {
            return JSONObject().put("error", e.message ?: "failed to read SMS")
        }
        return JSONObject().put("messages", arr).put("count", arr.length())
    }

    @Suppress("DEPRECATION")
    fun sendSms(context: Context, number: String, message: String): Pair<Boolean, String> {
        val cleanNum = number.trim()
        if (cleanNum.isEmpty() || message.isBlank()) return false to "Phone number and message are required."
        if (!hasPerm(context, Manifest.permission.SEND_SMS)) {
            return false to "SEND_SMS permission not granted. Tap Grant All Permissions."
        }
        return try {
            val smsMgr = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                context.getSystemService(android.telephony.SmsManager::class.java)
            } else {
                android.telephony.SmsManager.getDefault()
            } ?: return false to "SmsManager unavailable on this device."
            val parts = smsMgr.divideMessage(message)
            if (parts.size > 1) {
                smsMgr.sendMultipartTextMessage(cleanNum, null, parts, null, null)
            } else {
                smsMgr.sendTextMessage(cleanNum, null, message, null, null)
            }
            true to "SMS queued/sent to $cleanNum (${parts.size} part${if (parts.size > 1) "s" else ""})."
        } catch (e: Exception) {
            false to "Failed to send SMS: ${e.message}"
        }
    }

    @SuppressLint("MissingPermission")
    fun listCallLogs(context: Context, limit: Int = 60): JSONObject {
        if (!hasPerm(context, Manifest.permission.READ_CALL_LOG)) {
            return JSONObject().put("error", "READ_CALL_LOG permission not granted. Tap Grant All Permissions.")
        }
        val arr = JSONArray()
        try {
            val cursor = context.contentResolver.query(
                CallLog.Calls.CONTENT_URI,
                arrayOf(CallLog.Calls._ID, CallLog.Calls.NUMBER, CallLog.Calls.CACHED_NAME, CallLog.Calls.TYPE, CallLog.Calls.DURATION, CallLog.Calls.DATE),
                null,
                null,
                "${CallLog.Calls.DATE} DESC"
            )
            cursor?.use { c ->
                var count = 0
                val max = limit.coerceIn(1, 200)
                while (c.moveToNext() && count < max) {
                    arr.put(JSONObject().apply {
                        put("id", c.getString(0) ?: "")
                        put("number", c.getString(1) ?: "")
                        put("name", c.getString(2) ?: "")
                        put("type", when (c.getInt(3)) {
                            CallLog.Calls.INCOMING_TYPE -> "incoming"
                            CallLog.Calls.OUTGOING_TYPE -> "outgoing"
                            CallLog.Calls.MISSED_TYPE -> "missed"
                            CallLog.Calls.REJECTED_TYPE -> "rejected"
                            else -> "other"
                        })
                        put("duration_sec", c.getLong(4))
                        put("date_ms", c.getLong(5))
                    })
                    count++
                }
            }
        } catch (e: Exception) {
            return JSONObject().put("error", e.message ?: "failed to read call logs")
        }
        return JSONObject().put("calls", arr).put("count", arr.length())
    }

    @SuppressLint("MissingPermission")
    fun placeCall(context: Context, number: String): Pair<Boolean, String> {
        val cleanNum = number.trim()
        if (cleanNum.isEmpty()) return false to "Phone number is required."
        if (!hasPerm(context, Manifest.permission.CALL_PHONE)) {
            return false to "CALL_PHONE permission not granted. Tap Grant All Permissions."
        }
        return try {
            val intent = Intent(Intent.ACTION_CALL, Uri.parse("tel:${Uri.encode(cleanNum)}")).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
            true to "Initiated call to $cleanNum"
        } catch (e: Exception) {
            false to "Failed to initiate call: ${e.message}"
        }
    }

    fun listContacts(context: Context, query: String = "", limit: Int = 150): JSONObject {
        if (!hasPerm(context, Manifest.permission.READ_CONTACTS)) {
            return JSONObject().put("error", "READ_CONTACTS permission not granted. Tap Grant All Permissions.")
        }
        val arr = JSONArray()
        val seen = HashSet<String>()
        val q = query.trim().lowercase()
        try {
            val cursor = context.contentResolver.query(
                ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
                arrayOf(
                    ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
                    ContactsContract.CommonDataKinds.Phone.NUMBER
                ),
                null,
                null,
                "${ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME} ASC"
            )
            cursor?.use { c ->
                val max = limit.coerceIn(1, 500)
                while (c.moveToNext() && arr.length() < max) {
                    val name = c.getString(0) ?: ""
                    val num = c.getString(1) ?: ""
                    val key = "$name|$num"
                    if (!seen.add(key)) continue
                    if (q.isNotEmpty() && !name.lowercase().contains(q) && !num.lowercase().contains(q)) continue
                    arr.put(JSONObject().apply {
                        put("name", name)
                        put("number", num)
                    })
                }
            }
        } catch (e: Exception) {
            return JSONObject().put("error", e.message ?: "failed to read contacts")
        }
        return JSONObject().put("contacts", arr).put("count", arr.length())
    }

    fun listStorage(requestedPath: String): JSONObject {
        val defaultRoot = Environment.getExternalStorageDirectory().absolutePath
        val targetPath = if (requestedPath.isBlank()) defaultRoot else requestedPath
        val dir = File(targetPath)
        if (!dir.exists() || !dir.isDirectory) {
            return JSONObject().put("error", "Directory does not exist or is unreadable: $targetPath").put("path", targetPath)
        }
        val children = dir.listFiles()?.sortedWith(compareBy<File>({ !it.isDirectory }, { it.name.lowercase() })) ?: emptyList()
        val arr = JSONArray()
        for (f in children.take(250)) {
            arr.put(JSONObject().apply {
                put("name", f.name)
                put("path", f.absolutePath)
                put("is_dir", f.isDirectory)
                put("size_bytes", if (f.isDirectory) 0L else f.length())
                put("modified_ms", f.lastModified())
            })
        }
        return JSONObject().apply {
            put("path", dir.absolutePath)
            put("parent", dir.parent ?: defaultRoot)
            put("entries", arr)
            put("count", arr.length())
        }
    }

    fun readFileBase64(path: String, maxBytes: Int = 3 * 1024 * 1024): JSONObject {
        val f = File(path)
        if (!f.exists() || !f.isFile) return JSONObject().put("error", "File not found: $path")
        if (f.length() > maxBytes) return JSONObject().put("error", "File exceeds ${maxBytes / (1024 * 1024)} MB inline download limit (${f.length()} bytes).")
        return try {
            val bytes = f.readBytes()
            JSONObject().apply {
                put("name", f.name)
                put("path", f.absolutePath)
                put("size_bytes", bytes.size)
                put("content_base64", Base64.encodeToString(bytes, Base64.NO_WRAP))
            }
        } catch (e: Exception) {
            JSONObject().put("error", "Read failed: ${e.message}")
        }
    }

    fun deleteStoragePath(path: String): Pair<Boolean, String> {
        val f = File(path)
        if (!f.exists()) return false to "Path does not exist: $path"
        // Safety guard against deleting root storage directory
        val root = Environment.getExternalStorageDirectory().absolutePath
        if (f.absolutePath == "/" || f.absolutePath == root || f.absolutePath == "/sdcard") {
            return false to "Refusing to delete root storage directory."
        }
        val ok = if (f.isDirectory) f.deleteRecursively() else f.delete()
        return if (ok) true to "Deleted: $path" else false to "Failed to delete (permission denied or in use): $path"
    }

    @SuppressLint("MissingPermission")
    fun listAccounts(context: Context): JSONObject {
        val arr = JSONArray()
        try {
            val am = AccountManager.get(context)
            val accounts = am.accounts
            for (acc in accounts) {
                arr.put(JSONObject().apply {
                    put("name", acc.name)
                    put("type", acc.type)
                })
            }
        } catch (e: Exception) {
            return JSONObject().put("error", e.message ?: "unable to read accounts")
        }
        return JSONObject().put("accounts", arr).put("count", arr.length())
    }

    fun getAppUsageAndInventory(context: Context, hours: Int = 24): JSONObject {
        val pm = context.packageManager
        val usageMap = HashMap<String, Pair<Long, Long>>() // pkg -> (fgMs, lastUsedMs)
        var usageGranted = false
        try {
            val usm = context.getSystemService(Context.USAGE_STATS_SERVICE) as? UsageStatsManager
            val now = System.currentTimeMillis()
            val start = now - hours.coerceIn(1, 168) * 3600_000L
            val stats = usm?.queryUsageStats(UsageStatsManager.INTERVAL_DAILY, start, now)
            if (!stats.isNullOrEmpty()) {
                usageGranted = true
                for (st in stats) {
                    val prev = usageMap[st.packageName]
                    val fg = (prev?.first ?: 0L) + st.totalTimeInForeground
                    val last = maxOf(prev?.second ?: 0L, st.lastTimeUsed)
                    usageMap[st.packageName] = fg to last
                }
            }
        } catch (_: Exception) {}

        val arr = JSONArray()
        try {
            val pkgs = pm.getInstalledApplications(PackageManager.GET_META_DATA)
            val enriched = pkgs.map { ai ->
                val isSys = (ai.flags and ApplicationInfo.FLAG_SYSTEM) != 0
                val label = try { pm.getApplicationLabel(ai).toString() } catch (_: Exception) { ai.packageName }
                val ver = try { pm.getPackageInfo(ai.packageName, 0).versionName ?: "" } catch (_: Exception) { "" }
                val usage = usageMap[ai.packageName]
                Triple(ai, label, Triple(ver, isSys, usage))
            }.sortedWith(
                compareByDescending<Triple<ApplicationInfo, String, Triple<String, Boolean, Pair<Long, Long>?>>> { it.third.third?.first ?: 0L }
                    .thenBy { it.third.second }
                    .thenBy { it.second.lowercase() }
            )

            for ((ai, label, meta) in enriched.take(120)) {
                val (ver, isSys, usage) = meta
                arr.put(JSONObject().apply {
                    put("package", ai.packageName)
                    put("label", label)
                    put("version", ver)
                    put("is_system", isSys)
                    put("enabled", ai.enabled)
                    put("foreground_sec", (usage?.first ?: 0L) / 1000L)
                    put("last_used_ms", usage?.second ?: 0L)
                })
            }
        } catch (e: Exception) {
            return JSONObject().put("error", e.message ?: "failed to query installed apps")
        }
        return JSONObject().apply {
            put("usage_stats_granted", usageGranted)
            put("window_hours", hours)
            put("apps", arr)
            put("count", arr.length())
        }
    }
}
