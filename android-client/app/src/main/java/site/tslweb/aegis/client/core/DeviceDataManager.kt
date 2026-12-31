package site.tslweb.aegis.client.core

import android.Manifest
import android.accounts.AccountManager
import android.annotation.SuppressLint
import android.app.usage.UsageStatsManager
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.StatFs
import android.provider.CallLog
import android.provider.ContactsContract
import android.provider.MediaStore
import android.provider.Settings
import android.telephony.SubscriptionManager
import android.telephony.TelephonyManager
import android.util.Base64
import android.webkit.MimeTypeMap
import androidx.core.content.ContextCompat
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.security.MessageDigest
import java.util.Locale
import java.util.zip.ZipFile

/**
 * Granular device management provider for Telephony, SMS, Calls, Contacts, Storage (Full CRUD + Smart Preview + Lazy Pagination), Accounts & App Usage.
 * All operations require explicit owner-granted Android permissions (or Device Owner / authorized root policies)
 * and every call is audit-logged on the self-hosted TSL Aegis server.
 */
object DeviceDataManager {

    private data class FileItem(
        val name: String,
        val path: String,
        val isDir: Boolean,
        val sizeBytes: Long,
        val modifiedMs: Long,
        val ext: String,
        val category: String,
        val mime: String,
        val hidden: Boolean,
        val readable: Boolean,
        val writable: Boolean,
        val perms: String = ""
    )

    private val IMAGE_EXTS = setOf("jpg", "jpeg", "png", "webp", "gif", "bmp", "heic", "heif", "ico", "svg")
    private val VIDEO_EXTS = setOf("mp4", "mkv", "webm", "mov", "3gp", "avi", "m4v", "ts", "flv", "wmv")
    private val AUDIO_EXTS = setOf("mp3", "wav", "m4a", "ogg", "aac", "flac", "opus", "amr", "wma", "mid")
    private val DOC_EXTS = setOf("pdf", "doc", "docx", "rtf", "odt", "ppt", "pptx", "odp", "epub", "txt", "md")
    private val SHEET_EXTS = setOf("xls", "xlsx", "ods", "csv", "tsv")
    private val ARCHIVE_EXTS = setOf("zip", "rar", "7z", "tar", "gz", "tgz", "bz2", "xz", "jar")
    private val CODE_EXTS = setOf(
        "json", "xml", "yml", "yaml", "toml", "ini", "conf", "cfg", "prop", "properties", "env",
        "sh", "bash", "zsh", "py", "js", "jsx", "ts", "tsx", "kt", "kts", "java", "go", "rs",
        "c", "h", "cpp", "hpp", "cs", "php", "rb", "html", "htm", "css", "scss", "sql", "log",
        "gradle", "dockerfile", "makefile", "bat", "ps1"
    )
    private val TEXT_EDITABLE_EXTS = CODE_EXTS + setOf("txt", "md", "csv", "tsv", "rtf", "svg")
    private val DB_EXTS = setOf("db", "sqlite", "sqlite3", "realm", "mdb")

    private val PROTECTED_DELETE_PATHS = setOf(
        "/", "/sdcard", "/storage", "/storage/emulated", "/storage/emulated/0",
        "/system", "/data", "/vendor", "/product", "/proc", "/sys", "/dev", "/etc", "/mnt"
    )

    private fun hasPerm(context: Context, perm: String): Boolean =
        ContextCompat.checkSelfPermission(context, perm) == PackageManager.PERMISSION_GRANTED

    fun hasAllFilesAccess(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            try { Environment.isExternalStorageManager() } catch (_: Exception) { false }
        } else {
            true
        }
    }

    private fun isRootUsable(allowRoot: Boolean): Boolean {
        if (!allowRoot) return false
        return RootInspector.detectRootStatus(allowSuProbe = false) == "rooted"
    }

    /**
     * Automatically heals MANAGE_EXTERNAL_STORAGE via authorized root on Android 11+ if not yet granted.
     */
    private fun ensureRootStorageOp(context: Context, allowRoot: Boolean): Boolean {
        if (hasAllFilesAccess()) return true
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && isRootUsable(allowRoot)) {
            RootInspector.runCommand(
                "appops set ${context.packageName} MANAGE_EXTERNAL_STORAGE allow; appops set --uid ${context.packageName} MANAGE_EXTERNAL_STORAGE allow",
                asRoot = true,
                timeoutSec = 8
            )
            return hasAllFilesAccess()
        }
        return false
    }

    /**
     * Grants All Files Access via root appops when rooted, or opens Android's All Files Access screen directly on Android 11+.
     */
    fun requestAllFilesAccess(context: Context, allowRoot: Boolean): Pair<Boolean, String> {
        if (hasAllFilesAccess()) {
            return true to "Full All-Files storage access is already active."
        }
        if (ensureRootStorageOp(context, allowRoot)) {
            return true to "Granted MANAGE_EXTERNAL_STORAGE automatically via authorized root."
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            return try {
                val intent = Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION).apply {
                    data = Uri.parse("package:${context.packageName}")
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                context.startActivity(intent)
                true to "Opened 'All Files Access' permission screen on device — toggle ON for TSL Aegis Client."
            } catch (_: Exception) {
                try {
                    val fallback = Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION).apply {
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                    context.startActivity(fallback)
                    true to "Opened All Files Access settings — enable TSL Aegis Client."
                } catch (e: Exception) {
                    false to "Unable to open All Files Access settings: ${e.message}"
                }
            }
        }
        return true to "Legacy storage model active on Android ${Build.VERSION.RELEASE}."
    }

    private fun classifyFile(name: String, isDir: Boolean): Triple<String, String, String> {
        if (isDir) return Triple("", "folder", "inode/directory")
        val ext = name.substringAfterLast('.', "").lowercase(Locale.US).takeIf { name.contains('.') && !name.startsWith('.') || name.indexOf('.', 1) > 0 } ?: ""
        val category = when {
            ext in IMAGE_EXTS -> "image"
            ext in VIDEO_EXTS -> "video"
            ext in AUDIO_EXTS -> "audio"
            ext == "apk" || ext == "apks" || ext == "xapk" -> "apk"
            ext in SHEET_EXTS -> "spreadsheet"
            ext in ARCHIVE_EXTS -> "archive"
            ext in CODE_EXTS -> "code"
            ext in DOC_EXTS -> "document"
            ext in DB_EXTS -> "database"
            else -> "file"
        }
        val mime = when {
            ext.isEmpty() -> "application/octet-stream"
            ext == "apk" -> "application/vnd.android.package-archive"
            ext == "json" -> "application/json"
            ext == "md" -> "text/markdown"
            ext == "log" || ext == "sh" || ext == "kt" || ext == "py" || ext == "yml" || ext == "yaml" || ext == "conf" || ext == "ini" -> "text/plain"
            else -> MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext) ?: "application/octet-stream"
        }
        return Triple(ext, category, mime)
    }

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

    // =========================================================================
    // FULL REMOTE STORAGE & FILE MANAGER (Lazy Pagination, Preview & Full CRUD)
    // =========================================================================

    private fun scanDirectoryWithRoot(targetPath: String): List<FileItem>? {
        val qPath = RootInspector.shellQuote(targetPath)
        val cmd = "if [ -d $qPath ]; then find $qPath -mindepth 1 -maxdepth 1 -exec stat -c '%F|%s|%Y|%a|%n' {} + 2>/dev/null; else echo '__NOT_DIR__'; fi"
        val res = RootInspector.runCommand(cmd, asRoot = true, timeoutSec = 20)
        if (res.stdout.trim() == "__NOT_DIR__") return null
        val items = mutableListOf<FileItem>()
        for (line in res.stdout.lineSequence()) {
            if (line.isBlank()) continue
            val p1 = line.indexOf('|')
            val p2 = if (p1 >= 0) line.indexOf('|', p1 + 1) else -1
            val p3 = if (p2 >= 0) line.indexOf('|', p2 + 1) else -1
            val p4 = if (p3 >= 0) line.indexOf('|', p3 + 1) else -1
            if (p1 < 0 || p2 < 0 || p3 < 0 || p4 < 0) continue
            val fType = line.substring(0, p1)
            val size = line.substring(p1 + 1, p2).toLongOrNull() ?: 0L
            val mtimeSec = line.substring(p2 + 1, p3).toLongOrNull() ?: 0L
            val perms = line.substring(p3 + 1, p4)
            val fullPath = line.substring(p4 + 1)
            val name = fullPath.substringAfterLast('/')
            if (name.isEmpty()) continue
            val isDir = fType.contains("directory", ignoreCase = true)
            val (ext, cat, mime) = classifyFile(name, isDir)
            items.add(
                FileItem(
                    name = name,
                    path = fullPath,
                    isDir = isDir,
                    sizeBytes = if (isDir) 0L else size,
                    modifiedMs = mtimeSec * 1000L,
                    ext = ext,
                    category = cat,
                    mime = mime,
                    hidden = name.startsWith("."),
                    readable = true,
                    writable = true,
                    perms = perms
                )
            )
        }
        return items
    }

    /**
     * Merges direct child files visible via MediaStore on Android 11-15 devices where
     * MANAGE_EXTERNAL_STORAGE has not yet been toggled on in Android Settings, preventing
     * the "only directories loaded" issue on scoped storage!
     */
    @Suppress("DEPRECATION")
    private fun queryMediaStoreChildren(context: Context, dirPath: String, existingPaths: Set<String>): List<FileItem> {
        val out = mutableListOf<FileItem>()
        val cleanDir = dirPath.trimEnd('/')
        val prefix = "$cleanDir/"
        try {
            val uri = MediaStore.Files.getContentUri("external")
            val projection = arrayOf(
                MediaStore.MediaColumns.DATA,
                MediaStore.MediaColumns.DISPLAY_NAME,
                MediaStore.MediaColumns.SIZE,
                MediaStore.MediaColumns.DATE_MODIFIED,
                MediaStore.MediaColumns.MIME_TYPE
            )
            val selection = "${MediaStore.MediaColumns.DATA} LIKE ? AND ${MediaStore.MediaColumns.DATA} NOT LIKE ?"
            val args = arrayOf("$prefix%", "$prefix%/%")
            context.contentResolver.query(uri, projection, selection, args, null)?.use { c ->
                val idxData = c.getColumnIndex(MediaStore.MediaColumns.DATA)
                val idxName = c.getColumnIndex(MediaStore.MediaColumns.DISPLAY_NAME)
                val idxSize = c.getColumnIndex(MediaStore.MediaColumns.SIZE)
                val idxMod = c.getColumnIndex(MediaStore.MediaColumns.DATE_MODIFIED)
                val idxMime = c.getColumnIndex(MediaStore.MediaColumns.MIME_TYPE)
                while (c.moveToNext()) {
                    val filePath = if (idxData >= 0) c.getString(idxData) else continue
                    if (filePath.isNullOrBlank() || filePath in existingPaths) continue
                    val rel = filePath.removePrefix(prefix)
                    if (rel.isEmpty() || rel.contains('/')) continue
                    val name = (if (idxName >= 0) c.getString(idxName) else null)?.takeIf { it.isNotBlank() } ?: rel
                    val size = if (idxSize >= 0) c.getLong(idxSize) else 0L
                    val modMs = (if (idxMod >= 0) c.getLong(idxMod) else 0L) * 1000L
                    val (ext, cat, fallbackMime) = classifyFile(name, false)
                    val mime = (if (idxMime >= 0) c.getString(idxMime) else null)?.takeIf { it.isNotBlank() } ?: fallbackMime
                    out.add(
                        FileItem(
                            name = name,
                            path = filePath,
                            isDir = false,
                            sizeBytes = size,
                            modifiedMs = modMs,
                            ext = ext,
                            category = cat,
                            mime = mime,
                            hidden = name.startsWith("."),
                            readable = true,
                            writable = File(filePath).canWrite()
                        )
                    )
                }
            }
        } catch (_: Exception) {}
        return out
    }

    fun listStorage(
        context: Context,
        requestedPath: String,
        offset: Int = 0,
        limit: Int = 50,
        search: String = "",
        sortBy: String = "name",
        sortDir: String = "asc",
        showHidden: Boolean = false,
        filterType: String = "all",
        useRoot: Boolean = false,
        allowRoot: Boolean = false
    ): JSONObject {
        val defaultRoot = Environment.getExternalStorageDirectory().absolutePath
        val rawPath = if (requestedPath.isBlank()) defaultRoot else requestedPath.trim()
        val normalizedPath = if (rawPath == "/") "/" else rawPath.trimEnd('/')

        val canUseRoot = isRootUsable(allowRoot)
        // Auto-grant MANAGE_EXTERNAL_STORAGE via root on Android 11+ if possible
        val allFilesAccess = ensureRootStorageOp(context, allowRoot)

        val dir = File(normalizedPath)
        var rootFsUsed = false
        val allItems = mutableListOf<FileItem>()

        val shouldUseRootScan = canUseRoot && (
            useRoot ||
            !dir.canRead() ||
            (!allFilesAccess && normalizedPath.startsWith("/storage")) ||
            (!normalizedPath.startsWith(defaultRoot) && !normalizedPath.startsWith("/sdcard"))
        )

        if (shouldUseRootScan) {
            val scanned = scanDirectoryWithRoot(normalizedPath)
            if (scanned != null) {
                allItems.addAll(scanned)
                rootFsUsed = true
            }
        }

        if (!rootFsUsed) {
            if (!dir.exists() || !dir.isDirectory) {
                return JSONObject()
                    .put("error", "Directory does not exist or is unreadable: $normalizedPath")
                    .put("path", normalizedPath)
                    .put("all_files_access", allFilesAccess)
                    .put("can_use_root", canUseRoot)
            }
            val javaFiles = dir.listFiles() ?: emptyArray()
            val seenPaths = HashSet<String>(javaFiles.size + 32)
            for (f in javaFiles) {
                val isDir = f.isDirectory
                val (ext, cat, mime) = classifyFile(f.name, isDir)
                seenPaths.add(f.absolutePath)
                allItems.add(
                    FileItem(
                        name = f.name,
                        path = f.absolutePath,
                        isDir = isDir,
                        sizeBytes = if (isDir) 0L else f.length(),
                        modifiedMs = f.lastModified(),
                        ext = ext,
                        category = cat,
                        mime = mime,
                        hidden = f.name.startsWith("."),
                        readable = f.canRead(),
                        writable = f.canWrite()
                    )
                )
            }
            // On Android 11+ without MANAGE_EXTERNAL_STORAGE, merge MediaStore direct children so media files still show up!
            if (!allFilesAccess && (normalizedPath.startsWith(defaultRoot) || normalizedPath.startsWith("/sdcard"))) {
                val merged = queryMediaStoreChildren(context, dir.absolutePath, seenPaths)
                allItems.addAll(merged)
            }
        }

        val q = search.trim().lowercase(Locale.US)
        val filterCat = filterType.trim().lowercase(Locale.US)

        val filtered = allItems.filter { item ->
            if (!showHidden && item.hidden) return@filter false
            if (q.isNotEmpty() && !item.name.lowercase(Locale.US).contains(q)) return@filter false
            if (filterCat.isNotEmpty() && filterCat != "all") {
                if (filterCat == "folder" && !item.isDir) return@filter false
                if (filterCat != "folder" && item.category != filterCat) return@filter false
            }
            true
        }

        val desc = sortDir.equals("desc", ignoreCase = true)
        val sorted = filtered.sortedWith { a, b ->
            // Always keep folders grouped before files for intuitive file manager UX
            if (a.isDir != b.isDir) return@sortedWith if (a.isDir) -1 else 1
            val cmp = when (sortBy.lowercase(Locale.US)) {
                "size" -> a.sizeBytes.compareTo(b.sizeBytes)
                "modified" -> a.modifiedMs.compareTo(b.modifiedMs)
                "type" -> a.category.compareTo(b.category).let { if (it == 0) a.ext.compareTo(b.ext) else it }
                else -> a.name.lowercase(Locale.US).compareTo(b.name.lowercase(Locale.US))
            }
            val finalCmp = if (desc) -cmp else cmp
            if (finalCmp != 0) finalCmp else a.name.lowercase(Locale.US).compareTo(b.name.lowercase(Locale.US))
        }

        val safeLimit = limit.coerceIn(1, 150)
        val safeOffset = offset.coerceAtLeast(0)
        val page = if (safeOffset < sorted.size) {
            sorted.subList(safeOffset, minOf(safeOffset + safeLimit, sorted.size))
        } else {
            emptyList()
        }

        var dirCount = 0
        var fileCount = 0
        var totalDirBytes = 0L
        for (it in sorted) {
            if (it.isDir) dirCount++ else {
                fileCount++
                totalDirBytes += it.sizeBytes
            }
        }

        val arr = JSONArray()
        for (item in page) {
            arr.put(JSONObject().apply {
                put("name", item.name)
                put("path", item.path)
                put("is_dir", item.isDir)
                put("size_bytes", item.sizeBytes)
                put("modified_ms", item.modifiedMs)
                put("ext", item.ext)
                put("category", item.category)
                put("mime", item.mime)
                put("hidden", item.hidden)
                put("readable", item.readable)
                put("writable", item.writable)
                if (item.perms.isNotEmpty()) put("perms", item.perms)
            })
        }

        var storageFree = 0L
        var storageTotal = 0L
        try {
            val statTarget = if (dir.exists()) dir.absolutePath else defaultRoot
            val sf = StatFs(statTarget)
            storageFree = sf.availableBytes
            storageTotal = sf.totalBytes
        } catch (_: Exception) {}

        val parentPath = when {
            normalizedPath == "/" -> "/"
            !useRoot && !canUseRoot && normalizedPath == defaultRoot -> defaultRoot
            else -> File(normalizedPath).parent ?: "/"
        }

        val accessHint = when {
            rootFsUsed -> "Full Root Filesystem Access Active"
            allFilesAccess -> "Full All-Files Storage Access Active"
            else -> "Limited Scoped Access (Android ${Build.VERSION.RELEASE}): Non-media files (PDF, APK, ZIP, Docs) require 'All Files Access' on device."
        }

        return JSONObject().apply {
            put("path", normalizedPath)
            put("parent", parentPath)
            put("default_root", defaultRoot)
            put("entries", arr)
            put("count", arr.length())
            put("total_count", sorted.size)
            put("offset", safeOffset)
            put("limit", safeLimit)
            put("has_more", safeOffset + arr.length() < sorted.size)
            put("dir_count", dirCount)
            put("file_count", fileCount)
            put("total_dir_bytes", totalDirBytes)
            put("all_files_access", allFilesAccess)
            put("root_fs_used", rootFsUsed)
            put("can_use_root", canUseRoot)
            put("storage_free_bytes", storageFree)
            put("storage_total_bytes", storageTotal)
            put("access_hint", accessHint)
        }
    }

    /**
     * Copies a root-only file temporarily into app cache so Java APIs (BitmapFactory, MediaMetadataRetriever, ZipFile) can inspect it safely.
     */
    private fun resolveReadableFile(context: Context, path: String, maxRootCopyBytes: Long, useRoot: Boolean, allowRoot: Boolean): Pair<File?, Boolean> {
        val direct = File(path)
        if (!useRoot && direct.exists() && direct.isFile && direct.canRead()) {
            return direct to false
        }
        if (direct.exists() && direct.isFile && direct.canRead()) {
            return direct to false
        }
        if (!isRootUsable(allowRoot)) return null to false
        val qPath = RootInspector.shellQuote(path)
        val sizeRes = RootInspector.runCommand("stat -c '%s' $qPath 2>/dev/null", asRoot = true, timeoutSec = 8)
        val sz = sizeRes.stdout.trim().toLongOrNull() ?: return null to false
        if (sz > maxRootCopyBytes) return null to false
        val tmpDir = File(context.cacheDir, "fs_preview").apply { mkdirs() }
        val safeName = path.substringAfterLast('/').replace(Regex("[^a-zA-Z0-9._-]"), "_")
        val tmpFile = File(tmpDir, "tmp_${System.currentTimeMillis()}_$safeName")
        val cpRes = RootInspector.runCommand(
            "cp $qPath ${RootInspector.shellQuote(tmpFile.absolutePath)} && chmod 600 ${RootInspector.shellQuote(tmpFile.absolutePath)}",
            asRoot = true,
            timeoutSec = 20
        )
        return if (cpRes.exitCode == 0 && tmpFile.exists()) tmpFile to true else {
            tmpFile.delete()
            null to false
        }
    }

    /**
     * Smart low-bandwidth on-demand file preview:
     * - Images: downscaled compressed JPEG (typically 15-60 KB instead of 5 MB!)
     * - Videos: single JPEG frame thumbnail + duration/resolution
     * - Text/Code/JSON/Logs: bounded UTF-8 text (default 64 KB) with inline edit support
     * - ZIP/JAR: lists internal archive entries without downloading
     * - APK: extracts app label, package name & version info
     * - Audio: extracts metadata (+ inline audio only if <= 2 MB)
     */
    @Suppress("DEPRECATION")
    fun previewFile(
        context: Context,
        path: String,
        maxWidth: Int = 720,
        quality: Int = 65,
        maxTextBytes: Int = 65536,
        useRoot: Boolean = false,
        allowRoot: Boolean = false
    ): JSONObject {
        val cleanPath = path.trim()
        if (cleanPath.isEmpty()) return JSONObject().put("error", "Path is required")
        val name = cleanPath.substringAfterLast('/')
        val (ext, category, mime) = classifyFile(name, false)

        val (file, isTemp) = resolveReadableFile(context, cleanPath, 30L * 1024 * 1024, useRoot, allowRoot)
        if (file == null || !file.exists() || !file.isFile) {
            return JSONObject().put("error", "File not accessible or exceeds preview inspection limit: $cleanPath")
        }

        try {
            val origSize = file.length()
            val base = JSONObject().apply {
                put("name", name)
                put("path", cleanPath)
                put("ext", ext)
                put("category", category)
                put("mime", mime)
                put("original_size_bytes", origSize)
                put("modified_ms", file.lastModified())
                put("writable", file.canWrite() || (useRoot && isRootUsable(allowRoot)))
            }

            // 1. IMAGE PREVIEW (Compressed downscaled JPEG for data savings!)
            if (category == "image" && ext != "svg") {
                val safeW = maxWidth.coerceIn(240, 1920)
                val safeQ = quality.coerceIn(30, 92)
                val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeFile(file.absolutePath, opts)
                val srcW = opts.outWidth
                val srcH = opts.outHeight
                if (srcW > 0 && srcH > 0) {
                    var sample = 1
                    while ((srcW / sample) > safeW * 2 && (srcH / sample) > safeW * 2) {
                        sample *= 2
                    }
                    val decOpts = BitmapFactory.Options().apply { inSampleSize = sample }
                    var bmp = BitmapFactory.decodeFile(file.absolutePath, decOpts)
                    if (bmp != null) {
                        try {
                            val maxDim = maxOf(bmp.width, bmp.height)
                            if (maxDim > safeW) {
                                val scale = safeW.toFloat() / maxDim.toFloat()
                                val scaled = Bitmap.createScaledBitmap(
                                    bmp,
                                    (bmp.width * scale).toInt().coerceAtLeast(1),
                                    (bmp.height * scale).toInt().coerceAtLeast(1),
                                    true
                                )
                                if (scaled != bmp) {
                                    bmp.recycle()
                                    bmp = scaled
                                }
                            }
                            val baos = ByteArrayOutputStream()
                            bmp.compress(Bitmap.CompressFormat.JPEG, safeQ, baos)
                            val bytes = baos.toByteArray()
                            return base.apply {
                                put("preview_type", "image")
                                put("width", srcW)
                                put("height", srcH)
                                put("preview_width", bmp.width)
                                put("preview_height", bmp.height)
                                put("preview_bytes", bytes.size)
                                put("content_base64", Base64.encodeToString(bytes, Base64.NO_WRAP))
                            }
                        } finally {
                            bmp.recycle()
                        }
                    }
                }
            }

            // 2. VIDEO FRAME THUMBNAIL + METADATA (No full video download!)
            if (category == "video") {
                val mmr = MediaMetadataRetriever()
                try {
                    mmr.setDataSource(file.absolutePath)
                    val durMs = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
                    val vw = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: 0
                    val vh = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: 0
                    val frame = mmr.getFrameAtTime(minOf(durMs * 1000L / 4L, 2_000_000L), MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                        ?: mmr.getFrameAtTime(0)
                    var thumbB64 = ""
                    var thumbBytes = 0
                    if (frame != null) {
                        try {
                            val safeW = maxWidth.coerceIn(240, 960)
                            val maxDim = maxOf(frame.width, frame.height)
                            val outBmp = if (maxDim > safeW) {
                                val scale = safeW.toFloat() / maxDim.toFloat()
                                Bitmap.createScaledBitmap(frame, (frame.width * scale).toInt().coerceAtLeast(1), (frame.height * scale).toInt().coerceAtLeast(1), true)
                            } else frame
                            val baos = ByteArrayOutputStream()
                            outBmp.compress(Bitmap.CompressFormat.JPEG, quality.coerceIn(40, 85), baos)
                            val b = baos.toByteArray()
                            thumbBytes = b.size
                            thumbB64 = Base64.encodeToString(b, Base64.NO_WRAP)
                            if (outBmp != frame) outBmp.recycle()
                        } finally {
                            frame.recycle()
                        }
                    }
                    return base.apply {
                        put("preview_type", "video")
                        put("duration_ms", durMs)
                        put("width", vw)
                        put("height", vh)
                        put("preview_bytes", thumbBytes)
                        put("thumb_base64", thumbB64)
                    }
                } catch (_: Exception) {
                } finally {
                    try { mmr.release() } catch (_: Exception) {}
                }
            }

            // 3. AUDIO METADATA (+ inline playback only if <= 2 MB to save mobile data)
            if (category == "audio") {
                val mmr = MediaMetadataRetriever()
                var durMs = 0L
                var title = ""
                var artist = ""
                var bitrate = 0
                try {
                    mmr.setDataSource(file.absolutePath)
                    durMs = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
                    title = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_TITLE) ?: ""
                    artist = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ARTIST) ?: ""
                    bitrate = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_BITRATE)?.toIntOrNull() ?: 0
                } catch (_: Exception) {
                } finally {
                    try { mmr.release() } catch (_: Exception) {}
                }
                base.apply {
                    put("preview_type", "audio")
                    put("duration_ms", durMs)
                    put("title", title)
                    put("artist", artist)
                    put("bitrate", bitrate)
                    if (origSize <= 2L * 1024 * 1024) {
                        val b = file.readBytes()
                        put("preview_bytes", b.size)
                        put("audio_base64", Base64.encodeToString(b, Base64.NO_WRAP))
                    } else {
                        put("preview_bytes", 0)
                    }
                }
                return base
            }

            // 4. APK PACKAGE INSPECTOR
            if (category == "apk" && ext == "apk") {
                val pm = context.packageManager
                val pkgInfo = pm.getPackageArchiveInfo(file.absolutePath, 0)
                if (pkgInfo != null) {
                    pkgInfo.applicationInfo?.sourceDir = file.absolutePath
                    pkgInfo.applicationInfo?.publicSourceDir = file.absolutePath
                    val appLabel = try {
                        pkgInfo.applicationInfo?.let { pm.getApplicationLabel(it).toString() } ?: name
                    } catch (_: Exception) { name }
                    val vCode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) pkgInfo.longVersionCode else pkgInfo.versionCode.toLong()
                    return base.apply {
                        put("preview_type", "apk")
                        put("app_label", appLabel)
                        put("package_name", pkgInfo.packageName ?: "")
                        put("version_name", pkgInfo.versionName ?: "")
                        put("version_code", vCode)
                        put("preview_bytes", 0)
                    }
                }
            }

            // 5. ZIP / JAR ARCHIVE CONTENTS INSPECTOR (Zero archive download!)
            if (ext == "zip" || ext == "jar") {
                try {
                    val entriesArr = JSONArray()
                    var totalEntries = 0
                    ZipFile(file).use { zf ->
                        val en = zf.entries()
                        while (en.hasMoreElements()) {
                            val ze = en.nextElement()
                            totalEntries++
                            if (entriesArr.length() < 100) {
                                entriesArr.put(JSONObject().apply {
                                    put("name", ze.name)
                                    put("size_bytes", ze.size)
                                    put("compressed_bytes", ze.compressedSize)
                                    put("is_dir", ze.isDirectory)
                                })
                            }
                        }
                    }
                    return base.apply {
                        put("preview_type", "archive")
                        put("archive_entries", entriesArr)
                        put("archive_total_count", totalEntries)
                        put("preview_bytes", 0)
                    }
                } catch (_: Exception) {}
            }

            // 6. TEXT / CODE / JSON / LOG VIEWER & INLINE EDITOR
            val cap = maxTextBytes.coerceIn(4096, 512 * 1024)
            val isKnownText = ext in TEXT_EDITABLE_EXTS || mime.startsWith("text/")
            val shouldProbeText = isKnownText || (origSize <= 128 * 1024 && category == "file")
            if (shouldProbeText) {
                val toRead = minOf(origSize, cap.toLong()).toInt()
                val buf = ByteArray(toRead)
                var readTotal = 0
                FileInputStream(file).use { fis ->
                    while (readTotal < toRead) {
                        val n = fis.read(buf, readTotal, toRead - readTotal)
                        if (n <= 0) break
                        readTotal += n
                    }
                }
                val slice = if (readTotal == buf.size) buf else buf.copyOf(readTotal)
                val hasBinaryNulls = slice.any { it == 0.toByte() }
                if (isKnownText || !hasBinaryNulls) {
                    val textStr = String(slice, Charsets.UTF_8)
                    return base.apply {
                        put("preview_type", "text")
                        put("text_content", textStr)
                        put("truncated", origSize > readTotal)
                        put("preview_bytes", readTotal)
                        put("editable", origSize <= 512 * 1024)
                    }
                }
            }

            // 7. BINARY / PDF / OFFICE METADATA FALLBACK
            return base.apply {
                put("preview_type", "binary")
                put("preview_bytes", 0)
            }
        } catch (e: Exception) {
            return JSONObject().put("error", "Preview failed: ${e.message}")
        } finally {
            if (isTemp) file.delete()
        }
    }

    fun readFileBase64(
        context: Context,
        path: String,
        maxBytes: Int = 10 * 1024 * 1024,
        useRoot: Boolean = false,
        allowRoot: Boolean = false
    ): JSONObject {
        val cleanPath = path.trim()
        val (f, isTemp) = resolveReadableFile(context, cleanPath, maxBytes.toLong(), useRoot, allowRoot)
        if (f == null || !f.exists() || !f.isFile) {
            return JSONObject().put("error", "File not found, unreadable, or exceeds ${maxBytes / (1024 * 1024)} MB download limit: $cleanPath")
        }
        return try {
            if (f.length() > maxBytes) {
                return JSONObject().put("error", "File exceeds ${maxBytes / (1024 * 1024)} MB inline download limit (${f.length()} bytes).")
            }
            val bytes = f.readBytes()
            val name = cleanPath.substringAfterLast('/')
            val (_, _, mime) = classifyFile(name, false)
            JSONObject().apply {
                put("name", name)
                put("path", cleanPath)
                put("mime", mime)
                put("size_bytes", bytes.size)
                put("content_base64", Base64.encodeToString(bytes, Base64.NO_WRAP))
            }
        } catch (e: Exception) {
            JSONObject().put("error", "Read failed: ${e.message}")
        } finally {
            if (isTemp) f.delete()
        }
    }

    fun uploadFileBase64(
        context: Context,
        dirPath: String,
        filename: String,
        contentBase64: String,
        overwrite: Boolean = true,
        useRoot: Boolean = false,
        allowRoot: Boolean = false
    ): Pair<Boolean, String> {
        val cleanName = filename.trim().replace('/', '_').replace('\\', '_')
        if (cleanName.isEmpty() || cleanName == "." || cleanName == "..") {
            return false to "Invalid filename."
        }
        val bytes = try {
            Base64.decode(contentBase64, Base64.DEFAULT)
        } catch (e: Exception) {
            return false to "Invalid base64 payload: ${e.message}"
        }
        val destDir = dirPath.trim().ifEmpty { Environment.getExternalStorageDirectory().absolutePath }.trimEnd('/')
        val targetPath = "$destDir/$cleanName"
        val target = File(targetPath)
        if (!overwrite && target.exists()) {
            return false to "File already exists: $cleanName"
        }
        // Try direct Java write first
        if (!useRoot) {
            try {
                target.parentFile?.mkdirs()
                target.writeBytes(bytes)
                return true to "Uploaded $cleanName (${bytes.size} bytes) to $destDir"
            } catch (_: Exception) {
                if (!isRootUsable(allowRoot)) {
                    return false to "Write permission denied for $targetPath. Grant All Files Access on device."
                }
            }
        }
        // Root fallback write
        if (isRootUsable(allowRoot)) {
            val tmp = File(context.cacheDir, "upload_${System.currentTimeMillis()}_$cleanName")
            return try {
                tmp.writeBytes(bytes)
                val qTmp = RootInspector.shellQuote(tmp.absolutePath)
                val qDst = RootInspector.shellQuote(targetPath)
                val qDir = RootInspector.shellQuote(destDir)
                val res = RootInspector.runCommand("mkdir -p $qDir && cp $qTmp $qDst && chmod 644 $qDst", asRoot = true, timeoutSec = 20)
                if (res.exitCode == 0) true to "Uploaded $cleanName (${bytes.size} bytes) via root to $destDir"
                else false to "Root upload failed: ${res.stderr.ifEmpty { "exit ${res.exitCode}" }}"
            } catch (e: Exception) {
                false to "Upload failed: ${e.message}"
            } finally {
                tmp.delete()
            }
        }
        return false to "Unable to write to $targetPath"
    }

    fun writeTextFile(
        context: Context,
        path: String,
        content: String,
        useRoot: Boolean = false,
        allowRoot: Boolean = false
    ): Pair<Boolean, String> {
        val cleanPath = path.trim()
        if (cleanPath.isEmpty() || cleanPath.endsWith('/')) return false to "Valid file path is required."
        val bytes = content.toByteArray(Charsets.UTF_8)
        val f = File(cleanPath)
        if (!useRoot) {
            try {
                f.parentFile?.mkdirs()
                f.writeBytes(bytes)
                return true to "Saved ${f.name} (${bytes.size} bytes)."
            } catch (_: Exception) {
                if (!isRootUsable(allowRoot)) {
                    return false to "Write denied for $cleanPath. Grant All Files Access on device."
                }
            }
        }
        if (isRootUsable(allowRoot)) {
            val tmp = File(context.cacheDir, "edit_${System.currentTimeMillis()}.tmp")
            return try {
                tmp.writeBytes(bytes)
                val res = RootInspector.runCommand(
                    "cp ${RootInspector.shellQuote(tmp.absolutePath)} ${RootInspector.shellQuote(cleanPath)}",
                    asRoot = true,
                    timeoutSec = 15
                )
                if (res.exitCode == 0) true to "Saved ${f.name} (${bytes.size} bytes) via root."
                else false to "Root save failed: ${res.stderr}"
            } finally {
                tmp.delete()
            }
        }
        return false to "Failed to save $cleanPath"
    }

    fun createDirectory(
        parentPath: String,
        name: String,
        useRoot: Boolean = false,
        allowRoot: Boolean = false
    ): Pair<Boolean, String> {
        val cleanName = name.trim().replace('/', '_').replace('\\', '_')
        if (cleanName.isEmpty() || cleanName == "." || cleanName == "..") return false to "Invalid folder name."
        val base = parentPath.trim().ifEmpty { Environment.getExternalStorageDirectory().absolutePath }.trimEnd('/')
        val targetPath = "$base/$cleanName"
        val dir = File(targetPath)
        if (dir.exists()) return false to "Folder already exists: $cleanName"
        if (!useRoot && dir.mkdirs()) {
            return true to "Created folder: $targetPath"
        }
        if (isRootUsable(allowRoot)) {
            val res = RootInspector.runCommand("mkdir -p ${RootInspector.shellQuote(targetPath)}", asRoot = true, timeoutSec = 10)
            if (res.exitCode == 0) return true to "Created folder: $targetPath"
            return false to "Failed to create folder: ${res.stderr}"
        }
        return false to "Permission denied creating folder: $targetPath"
    }

    fun renamePath(
        path: String,
        newName: String,
        useRoot: Boolean = false,
        allowRoot: Boolean = false
    ): Pair<Boolean, String> {
        val cleanPath = path.trim().trimEnd('/')
        val cleanNew = newName.trim().replace('/', '_').replace('\\', '_')
        if (cleanPath.isEmpty() || cleanNew.isEmpty() || cleanNew == "." || cleanNew == "..") {
            return false to "Valid source path and new name are required."
        }
        if (cleanPath in PROTECTED_DELETE_PATHS) return false to "Refusing to rename protected system directory."
        val src = File(cleanPath)
        val parent = src.parent ?: return false to "Invalid parent directory."
        val dst = File(parent, cleanNew)
        if (dst.exists()) return false to "A file or folder named '$cleanNew' already exists."
        if (!useRoot && src.exists() && src.renameTo(dst)) {
            return true to "Renamed to ${dst.name}"
        }
        if (isRootUsable(allowRoot)) {
            val res = RootInspector.runCommand(
                "mv ${RootInspector.shellQuote(cleanPath)} ${RootInspector.shellQuote(dst.absolutePath)}",
                asRoot = true,
                timeoutSec = 15
            )
            if (res.exitCode == 0) return true to "Renamed to ${dst.name}"
            return false to "Rename failed: ${res.stderr}"
        }
        return false to "Failed to rename (permission denied): $cleanPath"
    }

    fun moveOrCopyPaths(
        paths: List<String>,
        destDir: String,
        isCopy: Boolean,
        useRoot: Boolean = false,
        allowRoot: Boolean = false
    ): Pair<Boolean, String> {
        val cleanDest = destDir.trim().trimEnd('/')
        if (paths.isEmpty() || cleanDest.isEmpty()) return false to "Source paths and destination folder are required."
        val destFolder = File(cleanDest)
        var succeeded = 0
        val errors = mutableListOf<String>()

        for (rawSrc in paths) {
            val cleanSrc = rawSrc.trim().trimEnd('/')
            if (cleanSrc.isEmpty()) continue
            if (!isCopy && cleanSrc in PROTECTED_DELETE_PATHS) {
                errors.add("Protected: $cleanSrc")
                continue
            }
            if (cleanDest == cleanSrc || cleanDest.startsWith("$cleanSrc/")) {
                errors.add("Cannot ${if (isCopy) "copy" else "move"} folder into itself: $cleanSrc")
                continue
            }
            val src = File(cleanSrc)
            val dst = File(destFolder, src.name)
            var done = false
            if (!useRoot && src.exists() && destFolder.isDirectory && destFolder.canWrite()) {
                try {
                    if (isCopy) {
                        if (src.isDirectory) src.copyRecursively(dst, overwrite = true)
                        else src.copyTo(dst, overwrite = true)
                        done = true
                    } else {
                        done = src.renameTo(dst)
                        if (!done) {
                            if (src.isDirectory) src.copyRecursively(dst, overwrite = true)
                            else src.copyTo(dst, overwrite = true)
                            done = src.deleteRecursively()
                        }
                    }
                } catch (_: Exception) { done = false }
            }
            if (!done && isRootUsable(allowRoot)) {
                val op = if (isCopy) "cp -r" else "mv"
                val res = RootInspector.runCommand(
                    "$op ${RootInspector.shellQuote(cleanSrc)} ${RootInspector.shellQuote(cleanDest)}/",
                    asRoot = true,
                    timeoutSec = 60
                )
                done = res.exitCode == 0
                if (!done) errors.add("${src.name}: ${res.stderr.ifEmpty { "exit ${res.exitCode}" }}")
            } else if (!done) {
                errors.add("${src.name}: permission denied")
            }
            if (done) succeeded++
        }
        val verb = if (isCopy) "Copied" else "Moved"
        return if (errors.isEmpty()) {
            true to "$verb $succeeded item(s) to $cleanDest"
        } else {
            (succeeded > 0) to "$verb $succeeded/${paths.size} item(s). Errors: ${errors.joinToString("; ")}"
        }
    }

    fun deleteStoragePath(path: String): Pair<Boolean, String> =
        deleteStoragePaths(listOf(path), useRoot = false, allowRoot = false)

    fun deleteStoragePaths(
        paths: List<String>,
        useRoot: Boolean = false,
        allowRoot: Boolean = false
    ): Pair<Boolean, String> {
        if (paths.isEmpty()) return false to "No paths provided."
        val rootExt = Environment.getExternalStorageDirectory().absolutePath.trimEnd('/')
        var deleted = 0
        val errors = mutableListOf<String>()

        for (raw in paths) {
            val clean = raw.trim().trimEnd('/').ifEmpty { "/" }
            if (clean in PROTECTED_DELETE_PATHS || clean == rootExt) {
                errors.add("Refusing to delete protected directory: $clean")
                continue
            }
            val f = File(clean)
            var ok = false
            if (!useRoot && f.exists()) {
                ok = try { if (f.isDirectory) f.deleteRecursively() else f.delete() } catch (_: Exception) { false }
            }
            if (!ok && isRootUsable(allowRoot)) {
                val res = RootInspector.runCommand("rm -rf ${RootInspector.shellQuote(clean)}", asRoot = true, timeoutSec = 30)
                ok = res.exitCode == 0
                if (!ok) errors.add("$clean: ${res.stderr.ifEmpty { "exit ${res.exitCode}" }}")
            } else if (!ok) {
                errors.add("$clean: permission denied or not found")
            }
            if (ok) deleted++
        }
        return if (errors.isEmpty()) {
            true to "Deleted $deleted item(s)."
        } else {
            (deleted > 0) to "Deleted $deleted/${paths.size} item(s). ${errors.joinToString("; ")}"
        }
    }

    fun getPathInfo(
        context: Context,
        path: String,
        useRoot: Boolean = false,
        allowRoot: Boolean = false
    ): JSONObject {
        val clean = path.trim()
        if (clean.isEmpty()) return JSONObject().put("error", "Path required")
        val f = File(clean)
        val isDir = if (f.exists()) f.isDirectory else {
            if (isRootUsable(allowRoot)) {
                RootInspector.runCommand("[ -d ${RootInspector.shellQuote(clean)} ] && echo 1 || echo 0", asRoot = true, timeoutSec = 5).stdout.trim() == "1"
            } else return JSONObject().put("error", "Path not found: $clean")
        }
        val name = clean.substringAfterLast('/').ifEmpty { "/" }
        val (ext, cat, mime) = classifyFile(name, isDir)
        val out = JSONObject().apply {
            put("name", name)
            put("path", clean)
            put("is_dir", isDir)
            put("ext", ext)
            put("category", cat)
            put("mime", mime)
            put("modified_ms", f.lastModified())
            put("readable", f.canRead())
            put("writable", f.canWrite())
        }
        if (isDir) {
            var count = 0
            var totalBytes = 0L
            var truncated = false
            fun walk(d: File, depth: Int) {
                if (depth > 8 || count >= 5000) { truncated = true; return }
                val kids = d.listFiles() ?: return
                for (k in kids) {
                    if (count >= 5000) { truncated = true; return }
                    count++
                    if (k.isDirectory) walk(k, depth + 1) else totalBytes += k.length()
                }
            }
            if (f.canRead()) walk(f, 0)
            out.put("recursive_items", count)
            out.put("size_bytes", totalBytes)
            out.put("recursive_truncated", truncated)
        } else {
            val (rf, isTemp) = resolveReadableFile(context, clean, 25L * 1024 * 1024, useRoot, allowRoot)
            try {
                val sz = rf?.length() ?: f.length()
                out.put("size_bytes", sz)
                if (rf != null && sz <= 25L * 1024 * 1024) {
                    val md = MessageDigest.getInstance("SHA-256")
                    val buf = ByteArray(8192)
                    FileInputStream(rf).use { fis ->
                        var n: Int
                        while (fis.read(buf).also { n = it } > 0) md.update(buf, 0, n)
                    }
                    out.put("sha256", md.digest().joinToString("") { "%02x".format(it) })
                }
            } catch (_: Exception) {
            } finally {
                if (isTemp) rf?.delete()
            }
        }
        return out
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
