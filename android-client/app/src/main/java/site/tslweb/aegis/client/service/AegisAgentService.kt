package site.tslweb.aegis.client.service

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationManager
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import kotlinx.coroutines.*
import okhttp3.*
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import site.tslweb.aegis.client.admin.AegisDeviceAdminReceiver
import site.tslweb.aegis.client.core.AegisCrypto
import site.tslweb.aegis.client.core.AegisPrefs
import site.tslweb.aegis.client.core.RootInspector
import site.tslweb.aegis.client.core.TelemetryCollector
import site.tslweb.aegis.client.ui.MainActivity
import java.util.concurrent.TimeUnit

class AegisAgentService : Service() {
    companion object {
        const val CHANNEL_ID = "tsl_aegis_agent_channel"
        const val NOTIF_ID = 1001
        const val ACTION_START_SCREEN = "site.tslweb.aegis.client.START_SCREEN"
        const val ACTION_STOP_SCREEN = "site.tslweb.aegis.client.STOP_SCREEN"
        const val ACTION_SESSION_DECISION = "site.tslweb.aegis.client.SESSION_DECISION"
        const val BROADCAST_STATUS = "site.tslweb.aegis.client.STATUS"

        @Volatile var isConnected: Boolean = false
        @Volatile var pendingSessionId: String? = null
        @Volatile var pendingSessionType: String? = null
        @Volatile var activeSessionId: String? = null
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val http = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .pingInterval(25, TimeUnit.SECONDS)
        .build()

    private lateinit var prefs: AegisPrefs
    private var ws: WebSocket? = null
    private var screenCapture: ScreenCaptureManager? = null

    override fun onCreate() {
        super.onCreate()
        prefs = AegisPrefs(this)
        createNotificationChannel()
        startForeground(NOTIF_ID, buildNotification("TSL Aegis Agent initializing..."))
        screenCapture = ScreenCaptureManager(this) { frameB64 ->
            val sid = activeSessionId ?: return@ScreenCaptureManager
            val env = JSONObject().apply {
                put("type", "media.frame")
                put("device_id", prefs.deviceId)
                put("session_id", sid)
                put("timestamp", System.currentTimeMillis())
                put("payload", JSONObject().put("image_base64", frameB64))
            }
            ws?.send(env.toString())
        }
        startLoops()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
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
                    activeSessionId = sid
                    pendingSessionId = null
                    pendingSessionType = null
                    sendSessionState("session.accepted", sid)
                    updateNotification("ACTIVE Screen Assistance Session (Authorized)")
                    screenCapture?.start(resCode, data)
                }
            }
            ACTION_STOP_SCREEN -> {
                val sid = activeSessionId
                screenCapture?.stop()
                if (sid != null) sendSessionState("session.ended", sid)
                activeSessionId = null
                updateNotification(if (isConnected) "Protected & Connected to TSL Aegis" else "Reconnecting...")
            }
            ACTION_SESSION_DECISION -> {
                val sid = intent.getStringExtra("session_id") ?: return START_STICKY
                val accepted = intent.getBooleanExtra("accepted", false)
                pendingSessionId = null
                pendingSessionType = null
                if (accepted) {
                    activeSessionId = sid
                    sendSessionState("session.accepted", sid)
                    updateNotification("ACTIVE Remote Assistance Session (Authorized)")
                } else {
                    sendSessionState("session.denied", sid)
                }
            }
        }
        return START_STICKY
    }

    private fun startLoops() {
        scope.launch {
            while (isActive) {
                if (prefs.isEnrolled) {
                    pushTelemetry()
                    if (prefs.locationEnabled) pushLocationIfAuthorized()
                    if (ws == null) connectWebSocket()
                }
                delay(30_000)
            }
        }
    }

    private fun connectWebSocket() {
        val ts = (System.currentTimeMillis() / 1000).toString()
        val nonce = AegisCrypto.randomNonce()
        val sig = AegisCrypto.computeSignature(prefs.deviceSecret, "GET", "/ws/device", ts, nonce, ByteArray(0))
        val wsBase = prefs.serverUrl.replace("https://", "wss://").replace("http://", "ws://")
        val url = "$wsBase/ws/device?device_id=${prefs.deviceId}&ts=$ts&nonce=$nonce&sig=$sig"
        val req = Request.Builder().url(url).build()

        ws = http.newWebSocket(req, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                isConnected = true
                updateNotification("Protected & Connected to TSL Aegis")
                notifyUI()
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                scope.launch { handleServerMessage(text) }
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                isConnected = false
                ws = null
                updateNotification("Offline — Waiting to reconnect...")
                notifyUI()
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                isConnected = false
                ws = null
                updateNotification("Reconnecting to TSL Aegis...")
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
            "session.request" -> {
                val rs = env.optJSONObject("payload") ?: return
                pendingSessionId = rs.optString("id")
                pendingSessionType = rs.optString("session_type")
                updateNotification("Administrator requested ${pendingSessionType?.uppercase()} assistance — Tap to review & consent")
                notifyUI()
            }
            "session.end" -> {
                screenCapture?.stop()
                activeSessionId = null
                pendingSessionId = null
                pendingSessionType = null
                updateNotification("Protected & Connected to TSL Aegis")
                notifyUI()
            }
        }
    }

    private fun executeCommand(cmdId: String, type: String, payloadJson: String, requiresRoot: Boolean) {
        val p = try { JSONObject(payloadJson) } catch (_: Exception) { JSONObject() }
        when (type) {
            "ping" -> postCommandResult(cmdId, "completed", "pong (${prefs.deviceName})", "", 0)
            "sync_telemetry" -> {
                pushTelemetry()
                postCommandResult(cmdId, "completed", "telemetry synced", "", 0)
            }
            "lock_device" -> {
                val ok = AegisDeviceAdminReceiver.lockDeviceNow(this)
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
                    updateNotification("LOST MODE ACTIVE: $msg")
                } else {
                    updateNotification("Protected & Connected to TSL Aegis")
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
                    postCommandResult(cmdId, "denied", "", "Root shell execution is disabled by device owner in TSL Aegis Client settings.", 13)
                    return
                }
                val res = RootInspector.runCommand(command, asRoot = requiresRoot)
                postCommandResult(cmdId, "completed", res.stdout, res.stderr, res.exitCode)
            }
        }
    }

    private fun pushTelemetry() {
        val payload = TelemetryCollector.collect(this)
        signedPost("/api/v1/device/telemetry", payload)
    }

    private fun pushLocationIfAuthorized() {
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

    private fun postCommandResult(cmdId: String, status: String, stdout: String, stderr: String, exitCode: Int) {
        val body = JSONObject().apply {
            put("status", status)
            put("stdout", stdout)
            put("stderr", stderr)
            put("exit_code", exitCode)
        }
        signedPost("/api/v1/device/commands/$cmdId/result", body)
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

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val ch = NotificationChannel(CHANNEL_ID, "TSL Aegis Device Protection", NotificationManager.IMPORTANCE_LOW)
            val nm = getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(ch)
        }
    }

    private fun buildNotification(text: String): Notification {
        val pi = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("TSL Aegis Security Client")
            .setContentText(text)
            .setSmallIcon(android.R.drawable.ic_lock_lock)
            .setContentIntent(pi)
            .setOngoing(true)
            .build()
    }

    private fun updateNotification(text: String) {
        val nm = getSystemService(NotificationManager::class.java)
        nm.notify(NOTIF_ID, buildNotification(text))
    }

    override fun onDestroy() {
        screenCapture?.stop()
        ws?.close(1000, "service stopped")
        scope.cancel()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
