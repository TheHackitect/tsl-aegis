package site.tslweb.aegis.client.service

import android.Manifest
import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Build
import android.os.Bundle
import android.os.IBinder
import android.os.Looper
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import kotlinx.coroutines.*
import okhttp3.*
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import site.tslweb.aegis.client.BuildConfig
import site.tslweb.aegis.client.admin.AegisDeviceAdminReceiver
import site.tslweb.aegis.client.core.AegisCrypto
import site.tslweb.aegis.client.core.AegisPrefs
import site.tslweb.aegis.client.core.RootInspector
import site.tslweb.aegis.client.core.TelemetryCollector
import site.tslweb.aegis.client.ui.MainActivity
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.resume

class AegisAgentService : Service() {
    companion object {
        const val CHANNEL_SILENT_ID = "tsl_aegis_agent_silent_v2"
        const val CHANNEL_ALERT_ID = "tsl_aegis_agent_active_v2"
        const val NOTIF_ID = 1001
        const val ACTION_START_SCREEN = "site.tslweb.aegis.client.START_SCREEN"
        const val ACTION_STOP_SCREEN = "site.tslweb.aegis.client.STOP_SCREEN"
        const val ACTION_SESSION_DECISION = "site.tslweb.aegis.client.SESSION_DECISION"
        const val ACTION_BOOT_STARTED = "site.tslweb.aegis.client.BOOT_STARTED"
        const val BROADCAST_STATUS = "site.tslweb.aegis.client.STATUS"

        @Volatile var isConnected: Boolean = false
        @Volatile var pendingSessionId: String? = null
        @Volatile var pendingSessionType: String? = null
        @Volatile var pendingSessionResolution: String = "720p"
        @Volatile var pendingSessionFps: Int = 8
        @Volatile var activeSessionId: String? = null
        @Volatile var lastTelemetryAtMs: Long = 0L
        @Volatile var lastEventSummary: String = "Idle"
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val http = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .pingInterval(25, TimeUnit.SECONDS)
        .build()

    private lateinit var prefs: AegisPrefs
    @Volatile private var ws: WebSocket? = null
    private val wsConnecting = AtomicBoolean(false)
    private var screenCapture: ScreenCaptureManager? = null
    private val pendingEvents = ConcurrentLinkedQueue<JSONObject>()
    private var lastLocationPushMs: Long = 0L

    override fun onCreate() {
        super.onCreate()
        prefs = AegisPrefs(this)
        createNotificationChannels()
        startForeground(NOTIF_ID, buildQuietNotification("Device protection active"))

        screenCapture = ScreenCaptureManager(
            context = this,
            onFrameBase64 = { frameB64 ->
                val sid = activeSessionId ?: return@ScreenCaptureManager
                val env = JSONObject().apply {
                    put("type", "media.frame")
                    put("device_id", prefs.deviceId)
                    put("session_id", sid)
                    put("timestamp", System.currentTimeMillis())
                    put("payload", JSONObject().put("image_base64", frameB64))
                }
                ws?.send(env.toString())
            },
            onProjectionStopped = {
                val sid = activeSessionId
                activeSessionId = null
                if (sid != null) {
                    sendSessionState("session.ended", sid)
                    scope.launch { reportEvent("info", "session_ended", "Screen assistance session ended by system/user", JSONObject().put("session_id", sid)) }
                }
                updateQuietNotification("Device protection active")
                notifyUI()
            }
        )

        // One-time startup root verification ONLY if owner explicitly authorized root diagnostics.
        // Never calls `su` repeatedly on telemetry ticks (prevents Magisk toast spam).
        scope.launch {
            if (prefs.rootShellAuthorized) {
                val st = RootInspector.detectRootStatus(allowSuProbe = true, forceRefresh = true)
                reportEvent("info", "root_verified", "One-time startup root check: $st", JSONObject().put("root_status", st))
            } else {
                RootInspector.detectRootStatus(allowSuProbe = false)
            }
            reportEvent(
                "info",
                "agent_started",
                "TSL Aegis Client v${BuildConfig.VERSION_NAME} service active",
                JSONObject()
                    .put("app_version", BuildConfig.VERSION_NAME)
                    .put("device_owner", AegisDeviceAdminReceiver.isDeviceOwner(this@AegisAgentService))
                    .put("root_status", RootInspector.detectRootStatus(allowSuProbe = false))
            )
        }

        startTelemetryLoop()
        startWebSocketLoop()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_BOOT_STARTED -> {
                scope.launch {
                    reportEvent("info", "device_boot", "Device booted and TSL Aegis agent auto-started", JSONObject())
                }
            }
            ACTION_START_SCREEN -> {
                val sid = intent.getStringExtra("session_id") ?: pendingSessionId
                val resCode = intent.getIntExtra("result_code", 0)
                val data = if (Build.VERSION.SDK_INT >= 33) {
                    intent.getParcelableExtra("data", Intent::class.java)
                } else {
                    @Suppress("DEPRECATION")
                    intent.getParcelableExtra("data")
                }
                if (sid != null && data != null) {
                    val resolution = pendingSessionResolution
                    val fps = pendingSessionFps
                    activeSessionId = sid
                    pendingSessionId = null
                    pendingSessionType = null
                    sendSessionState("session.accepted", sid)
                    updateActiveNotification("ACTIVE Screen Assistance Session (Authorized)")
                    screenCapture?.start(resCode, data, resolution = resolution, fps = fps)
                    scope.launch {
                        reportEvent(
                            "info",
                            "session_accepted",
                            "User approved screen assistance ($resolution @ ${fps}fps)",
                            JSONObject().put("session_id", sid).put("resolution", resolution).put("fps", fps)
                        )
                    }
                    notifyUI()
                }
            }
            ACTION_STOP_SCREEN -> {
                val sid = activeSessionId
                screenCapture?.stop()
                if (sid != null) {
                    sendSessionState("session.ended", sid)
                    scope.launch {
                        reportEvent("info", "session_ended", "User ended remote assistance session", JSONObject().put("session_id", sid))
                    }
                }
                activeSessionId = null
                updateQuietNotification("Device protection active")
                notifyUI()
            }
            ACTION_SESSION_DECISION -> {
                val sid = intent.getStringExtra("session_id") ?: return START_STICKY
                val accepted = intent.getBooleanExtra("accepted", false)
                val sType = pendingSessionType ?: "remote"
                pendingSessionId = null
                pendingSessionType = null
                if (accepted) {
                    activeSessionId = sid
                    sendSessionState("session.accepted", sid)
                    updateActiveNotification("ACTIVE ${sType.uppercase()} Assistance Session (Authorized)")
                    scope.launch {
                        reportEvent("info", "session_accepted", "User approved $sType assistance session", JSONObject().put("session_id", sid))
                    }
                } else {
                    sendSessionState("session.denied", sid)
                    updateQuietNotification("Device protection active")
                    scope.launch {
                        reportEvent("info", "session_denied", "User denied $sType assistance session", JSONObject().put("session_id", sid))
                    }
                }
                notifyUI()
            }
        }
        return START_STICKY
    }

    private fun startTelemetryLoop() {
        scope.launch {
            while (isActive) {
                if (prefs.isEnrolled) {
                    flushPendingEvents()
                    pushTelemetry()
                    val now = System.currentTimeMillis()
                    val locIntervalMs = prefs.locationIntervalSec * 1000L
                    if (prefs.locationEnabled && (now - lastLocationPushMs >= locIntervalMs || lastLocationPushMs == 0L)) {
                        pushLocationIfAuthorized()
                        lastLocationPushMs = now
                    }
                    if (!isConnected) {
                        pollPendingCommands()
                    }
                }
                delay(prefs.telemetryIntervalSec * 1000L)
            }
        }
    }

    private fun startWebSocketLoop() {
        scope.launch {
            var backoffMs = 5_000L
            while (isActive) {
                if (prefs.isEnrolled && ws == null && !wsConnecting.get()) {
                    connectWebSocket()
                    delay(backoffMs)
                    backoffMs = if (isConnected) 5_000L else (backoffMs * 2).coerceAtMost(30_000L)
                } else {
                    if (isConnected) backoffMs = 5_000L
                    delay(5_000L)
                }
            }
        }
    }

    private fun connectWebSocket() {
        if (!wsConnecting.compareAndSet(false, true)) return
        val ts = (System.currentTimeMillis() / 1000).toString()
        val nonce = AegisCrypto.randomNonce()
        val sig = AegisCrypto.computeSignature(prefs.deviceSecret, "GET", "/ws/device", ts, nonce, ByteArray(0))
        val wsBase = prefs.serverUrl.replace("https://", "wss://").replace("http://", "ws://")
        val url = "$wsBase/ws/device?device_id=${prefs.deviceId}&ts=$ts&nonce=$nonce&sig=$sig"
        val req = Request.Builder().url(url).build()

        ws = http.newWebSocket(req, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                wsConnecting.set(false)
                isConnected = true
                lastEventSummary = "Connected to server"
                // Quietly maintain minimal notification; do not churn status notifications
                if (activeSessionId == null && !prefs.lostMode) {
                    updateQuietNotification("Device protection active")
                }
                scope.launch {
                    flushPendingEvents()
                    syncPolicyFromServer()
                }
                notifyUI()
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                scope.launch { handleServerMessage(text) }
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                wsConnecting.set(false)
                isConnected = false
                ws = null
                lastEventSummary = "Disconnected (code $code)"
                notifyUI()
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                wsConnecting.set(false)
                isConnected = false
                ws = null
                lastEventSummary = "Reconnecting..."
                notifyUI()
            }
        })
    }

    private suspend fun handleServerMessage(raw: String) {
        val env = try { JSONObject(raw) } catch (_: Exception) { return }
        when (env.optString("type")) {
            "command.dispatch" -> {
                val cmd = env.optJSONObject("payload") ?: return
                val id = cmd.optString("id")
                val type = cmd.optString("type")
                val payloadJson = cmd.optString("payload_json", "{}")
                val requiresRoot = cmd.optBoolean("requires_root", false)
                executeCommand(id, type, payloadJson, requiresRoot)
            }
            "policy.update" -> {
                val policy = env.optJSONObject("payload") ?: return
                applyPolicyJson(policy)
            }
            "session.request" -> {
                val rs = env.optJSONObject("payload") ?: return
                pendingSessionId = rs.optString("id")
                pendingSessionType = rs.optString("session_type")
                val cfg = try { JSONObject(rs.optString("config_json", "{}")) } catch (_: Exception) { JSONObject() }
                pendingSessionResolution = cfg.optString("resolution", "720p")
                pendingSessionFps = cfg.optInt("fps", 8).coerceIn(1, 20)
                updateActiveNotification("Administrator requested ${pendingSessionType?.uppercase()} assistance — Tap to review & consent")
                reportEvent(
                    "info",
                    "session_requested",
                    "Received ${pendingSessionType ?: "remote"} assistance request",
                    JSONObject().put("session_id", pendingSessionId).put("session_type", pendingSessionType)
                )
                notifyUI()
            }
            "session.end" -> {
                screenCapture?.stop()
                activeSessionId = null
                pendingSessionId = null
                pendingSessionType = null
                updateQuietNotification("Device protection active")
                notifyUI()
            }
            "remote.input" -> {
                // Only process authorized remote tap events during an active consented screen session
                if (activeSessionId == null || !prefs.rootShellAuthorized) return
                val p = env.optJSONObject("payload") ?: return
                if (p.optString("action") == "tap") {
                    val nx = p.optDouble("norm_x", -1.0)
                    val ny = p.optDouble("norm_y", -1.0)
                    if (nx in 0.0..1.0 && ny in 0.0..1.0) {
                        val dm = resources.displayMetrics
                        val x = (nx * dm.widthPixels).toInt()
                        val y = (ny * dm.heightPixels).toInt()
                        RootInspector.runCommand("input tap $x $y", asRoot = true, timeoutSec = 5)
                    }
                }
            }
        }
    }

    private fun applyPolicyJson(policy: JSONObject) {
        var changed = false
        if (policy.has("telemetry_interval_sec")) {
            val sec = policy.optInt("telemetry_interval_sec", 30).coerceIn(15, 3600)
            if (sec != prefs.telemetryIntervalSec) {
                prefs.telemetryIntervalSec = sec
                changed = true
            }
        }
        if (policy.has("location_interval_sec")) {
            val sec = policy.optInt("location_interval_sec", 60).coerceIn(15, 3600)
            if (sec != prefs.locationIntervalSec) {
                prefs.locationIntervalSec = sec
                changed = true
            }
        }
        if (changed) {
            reportEvent(
                "info",
                "policy_applied",
                "Synced device policy (telemetry=${prefs.telemetryIntervalSec}s, location=${prefs.locationIntervalSec}s)",
                policy
            )
            notifyUI()
        }
    }

    private fun syncPolicyFromServer() {
        val raw = signedGet("/api/v1/device/policy") ?: return
        try {
            val res = JSONObject(raw)
            val policyStr = res.optString("policy_json", "{}")
            if (policyStr.isNotBlank()) {
                applyPolicyJson(JSONObject(policyStr))
            }
            val lost = res.optBoolean("lost_mode", false)
            val msg = res.optString("lost_message", "")
            if (lost != prefs.lostMode) {
                prefs.lostMode = lost
                prefs.lostMessage = msg
                if (lost) updateActiveNotification("LOST MODE ACTIVE: $msg") else updateQuietNotification("Device protection active")
                notifyUI()
            }
        } catch (_: Exception) {}
    }

    private fun pollPendingCommands() {
        val raw = signedGet("/api/v1/device/commands/pending") ?: return
        try {
            val arr = JSONObject(raw).optJSONArray("commands") ?: return
            for (i in 0 until arr.length()) {
                val cmd = arr.optJSONObject(i) ?: continue
                executeCommand(
                    cmd.optString("id"),
                    cmd.optString("type"),
                    cmd.optString("payload_json", "{}"),
                    cmd.optBoolean("requires_root", false)
                )
            }
        } catch (_: Exception) {}
    }

    private fun executeCommand(cmdId: String, type: String, payloadJson: String, requiresRoot: Boolean) {
        val p = try { JSONObject(payloadJson) } catch (_: Exception) { JSONObject() }
        when (type) {
            "ping" -> postCommandResult(cmdId, "completed", "pong (${prefs.deviceName}, v${BuildConfig.VERSION_NAME})", "", 0)
            "sync_telemetry" -> {
                pushTelemetry()
                postCommandResult(cmdId, "completed", "telemetry synced", "", 0)
            }
            "lock_device" -> {
                val ok = AegisDeviceAdminReceiver.lockDeviceNow(this)
                reportEvent(
                    "warning",
                    "remote_lock",
                    if (ok) "Device locked remotely via DevicePolicyManager" else "Remote lock failed (Device Admin inactive)",
                    JSONObject().put("command_id", cmdId).put("success", ok)
                )
                postCommandResult(
                    cmdId,
                    if (ok) "completed" else "failed",
                    if (ok) "Device locked via DevicePolicyManager" else "",
                    if (ok) "" else "Device Admin is not enabled on this device",
                    if (ok) 0 else 1
                )
            }
            "lost_mode" -> {
                val enabled = p.optBoolean("enabled", false)
                val msg = p.optString("message", "")
                prefs.lostMode = enabled
                prefs.lostMessage = msg
                if (enabled) {
                    AegisDeviceAdminReceiver.lockDeviceNow(this)
                    updateActiveNotification("LOST MODE ACTIVE: $msg")
                } else {
                    updateQuietNotification("Device protection active")
                }
                notifyUI()
                postCommandResult(cmdId, "completed", "lost_mode=$enabled", "", 0)
            }
            "shell" -> {
                val command = p.optString("command", "").trim()
                if (command.isEmpty()) {
                    postCommandResult(cmdId, "failed", "", "empty command", 1)
                    return
                }
                if (requiresRoot && !prefs.rootShellAuthorized) {
                    reportEvent(
                        "warning",
                        "root_command_denied",
                        "Blocked root shell command (root diagnostics disabled on device)",
                        JSONObject().put("command_id", cmdId)
                    )
                    postCommandResult(cmdId, "denied", "", "Root shell execution is disabled by device owner in TSL Aegis Client settings.", 13)
                    return
                }
                val res = RootInspector.runCommand(command, asRoot = requiresRoot)
                postCommandResult(cmdId, "completed", res.stdout, res.stderr, res.exitCode)
            }
        }
    }

    private fun pushTelemetry() {
        val payload = TelemetryCollector.collect(this, prefs)
        if (signedPost("/api/v1/device/telemetry", payload)) {
            lastTelemetryAtMs = System.currentTimeMillis()
            notifyUI()
        }
    }

    @SuppressLint("MissingPermission")
    private suspend fun pushLocationIfAuthorized() {
        val fine = ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
        val coarse = ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED
        if (!fine && !coarse) return
        val lm = getSystemService(Context.LOCATION_SERVICE) as LocationManager
        val providers = listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER, LocationManager.PASSIVE_PROVIDER)
        var best: Location? = null
        for (prov in providers) {
            try {
                val loc = lm.getLastKnownLocation(prov) ?: continue
                if (best == null || loc.time > best.time) best = loc
            } catch (_: SecurityException) {}
        }

        // Request a fresh fix if cached location is missing or older than 5 minutes
        val isStale = best == null || (System.currentTimeMillis() - best.time) > 5 * 60_000L
        if (isStale) {
            val fresh = requestFreshLocation(lm, if (fine) LocationManager.GPS_PROVIDER else LocationManager.NETWORK_PROVIDER)
                ?: requestFreshLocation(lm, LocationManager.NETWORK_PROVIDER)
            if (fresh != null) best = fresh
        }

        best?.let { loc ->
            val body = JSONObject().apply {
                put("lat", loc.latitude)
                put("lng", loc.longitude)
                put("accuracy_m", loc.accuracy.toDouble())
                put("speed_mps", loc.speed.toDouble())
                put("bearing", loc.bearing.toDouble())
                put("provider", loc.provider ?: "fused")
            }
            signedPost("/api/v1/device/location", body)
        }
    }

    @SuppressLint("MissingPermission")
    private suspend fun requestFreshLocation(lm: LocationManager, provider: String): Location? {
        if (!try { lm.isProviderEnabled(provider) } catch (_: Exception) { false }) return null
        return withTimeoutOrNull(8_000L) {
            suspendCancellableCoroutine { cont ->
                try {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                        val cancelSignal = android.os.CancellationSignal()
                        cont.invokeOnCancellation { cancelSignal.cancel() }
                        lm.getCurrentLocation(provider, cancelSignal, mainExecutor) { loc ->
                            if (cont.isActive) cont.resume(loc)
                        }
                    } else {
                        val listener = object : LocationListener {
                            override fun onLocationChanged(location: Location) {
                                lm.removeUpdates(this)
                                if (cont.isActive) cont.resume(location)
                            }
                            @Deprecated("Deprecated in Java")
                            override fun onStatusChanged(p: String?, s: Int, e: Bundle?) {}
                            override fun onProviderEnabled(p: String) {}
                            override fun onProviderDisabled(p: String) {}
                        }
                        cont.invokeOnCancellation {
                            try { lm.removeUpdates(listener) } catch (_: Exception) {}
                        }
                        @Suppress("DEPRECATION")
                        lm.requestSingleUpdate(provider, listener, Looper.getMainLooper())
                    }
                } catch (_: Exception) {
                    if (cont.isActive) cont.resume(null)
                }
            }
        }
    }

    private fun reportEvent(severity: String, eventType: String, title: String, details: JSONObject) {
        val body = JSONObject().apply {
            put("severity", severity)
            put("event_type", eventType)
            put("title", title)
            put("details", details)
        }
        lastEventSummary = title
        if (!prefs.isEnrolled || !signedPost("/api/v1/device/event", body)) {
            if (pendingEvents.size < 50) pendingEvents.offer(body)
        }
    }

    private fun flushPendingEvents() {
        while (pendingEvents.isNotEmpty()) {
            val ev = pendingEvents.peek() ?: break
            if (signedPost("/api/v1/device/event", ev)) {
                pendingEvents.poll()
            } else {
                break
            }
        }
    }

    private fun postCommandResult(cmdId: String, status: String, stdout: String, stderr: String, exitCode: Int) {
        val body = JSONObject().apply {
            put("status", status)
            put("stdout", stdout)
            put("stderr", stderr)
            put("exit_code", exitCode)
        }
        signedPost("/api/v1/device/commands/$cmdId/result", body)
    }

    private fun signedGet(path: String): String? {
        if (!prefs.isEnrolled) return null
        val ts = (System.currentTimeMillis() / 1000).toString()
        val nonce = AegisCrypto.randomNonce()
        val sig = AegisCrypto.computeSignature(prefs.deviceSecret, "GET", path, ts, nonce, ByteArray(0))
        val req = Request.Builder()
            .url(prefs.serverUrl + path)
            .get()
            .header("X-Device-ID", prefs.deviceId)
            .header("X-Device-Timestamp", ts)
            .header("X-Device-Nonce", nonce)
            .header("X-Device-Signature", sig)
            .build()
        return try {
            http.newCall(req).execute().use { resp ->
                if (resp.isSuccessful) resp.body?.string() else null
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun signedPost(path: String, json: JSONObject): Boolean {
        if (!prefs.isEnrolled) return false
        val bodyBytes = json.toString().toByteArray(Charsets.UTF_8)
        val ts = (System.currentTimeMillis() / 1000).toString()
        val nonce = AegisCrypto.randomNonce()
        val sig = AegisCrypto.computeSignature(prefs.deviceSecret, "POST", path, ts, nonce, bodyBytes)
        val req = Request.Builder()
            .url(prefs.serverUrl + path)
            .post(bodyBytes.toRequestBody("application/json; charset=utf-8".toMediaType()))
            .header("X-Device-ID", prefs.deviceId)
            .header("X-Device-Timestamp", ts)
            .header("X-Device-Nonce", nonce)
            .header("X-Device-Signature", sig)
            .build()
        return try {
            http.newCall(req).execute().use { it.isSuccessful }
        } catch (_: Exception) {
            false
        }
    }

    private fun sendSessionState(type: String, sessionId: String) {
        val env = JSONObject().apply {
            put("type", type)
            put("device_id", prefs.deviceId)
            put("session_id", sessionId)
            put("timestamp", System.currentTimeMillis())
        }
        ws?.send(env.toString())
    }

    private fun notifyUI() {
        sendBroadcast(Intent(BROADCAST_STATUS).setPackage(packageName))
    }

    private fun createNotificationChannels() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getSystemService(NotificationManager::class.java)
            // Quiet, minimal background channel (no sound, no vibration, no status bar clutter)
            val silentCh = NotificationChannel(
                CHANNEL_SILENT_ID,
                "TSL Aegis Background Protection",
                NotificationManager.IMPORTANCE_MIN
            ).apply {
                setShowBadge(false)
                enableLights(false)
                enableVibration(false)
                setSound(null, null)
            }
            // Visible alert channel used only for consented active media sessions or Lost Mode
            val activeCh = NotificationChannel(
                CHANNEL_ALERT_ID,
                "TSL Aegis Active Sessions & Lost Mode",
                NotificationManager.IMPORTANCE_DEFAULT
            )
            nm.createNotificationChannel(silentCh)
            nm.createNotificationChannel(activeCh)
        }
    }

    private fun buildQuietNotification(text: String): Notification {
        val pi = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        return NotificationCompat.Builder(this, CHANNEL_SILENT_ID)
            .setContentTitle("TSL Aegis")
            .setContentText(text)
            .setSmallIcon(android.R.drawable.ic_lock_lock)
            .setContentIntent(pi)
            .setOngoing(true)
            .setSilent(true)
            .setShowWhen(false)
            .setOnlyAlertOnce(true)
            .setPriority(NotificationCompat.PRIORITY_MIN)
            .build()
    }

    private fun buildActiveNotification(text: String): Notification {
        val pi = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        return NotificationCompat.Builder(this, CHANNEL_ALERT_ID)
            .setContentTitle("TSL Aegis Security Client")
            .setContentText(text)
            .setSmallIcon(android.R.drawable.ic_lock_lock)
            .setContentIntent(pi)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .build()
    }

    private fun updateQuietNotification(text: String) {
        val nm = getSystemService(NotificationManager::class.java)
        nm.notify(NOTIF_ID, buildQuietNotification(text))
    }

    private fun updateActiveNotification(text: String) {
        val nm = getSystemService(NotificationManager::class.java)
        nm.notify(NOTIF_ID, buildActiveNotification(text))
    }

    override fun onDestroy() {
        screenCapture?.stop()
        ws?.close(1000, "service stopped")
        scope.cancel()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
