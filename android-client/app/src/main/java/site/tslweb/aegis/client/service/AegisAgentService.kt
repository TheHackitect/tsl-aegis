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
import android.content.pm.ServiceInfo
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkRequest
import android.os.Build
import android.os.Bundle
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import kotlinx.coroutines.*
import okhttp3.*
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import site.tslweb.aegis.client.BuildConfig
import site.tslweb.aegis.client.admin.AegisDeviceAdminReceiver
import site.tslweb.aegis.client.admin.DpmPolicyEngine
import site.tslweb.aegis.client.core.AegisCrypto
import site.tslweb.aegis.client.core.AegisPrefs
import site.tslweb.aegis.client.core.AppUpdater
import site.tslweb.aegis.client.core.DeviceDataManager
import site.tslweb.aegis.client.core.RootHardeningManager
import site.tslweb.aegis.client.core.RootInspector
import site.tslweb.aegis.client.core.TelemetryCollector
import site.tslweb.aegis.client.ui.MainActivity
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.ConcurrentLinkedDeque
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.resume

class AegisAgentService : Service() {
    companion object {
        const val CHANNEL_SILENT_ID = "tsl_aegis_agent_silent_v2"
        const val NOTIF_ID = 1001
        const val ACTION_START_SCREEN = "site.tslweb.aegis.client.START_SCREEN"
        const val ACTION_STOP_MEDIA = "site.tslweb.aegis.client.STOP_MEDIA"
        const val ACTION_SESSION_DECISION = "site.tslweb.aegis.client.SESSION_DECISION"
        const val ACTION_BOOT_STARTED = "site.tslweb.aegis.client.BOOT_STARTED"
        const val ACTION_SYNC_NOW = "site.tslweb.aegis.client.SYNC_NOW"
        const val ACTION_RECONNECT_WS = "site.tslweb.aegis.client.RECONNECT_WS"
        const val ACTION_FORCE_LOCATE = "site.tslweb.aegis.client.FORCE_LOCATE"
        const val ACTION_INCOMING_SMS = "site.tslweb.aegis.client.INCOMING_SMS"
        const val BROADCAST_STATUS = "site.tslweb.aegis.client.STATUS"

        @Volatile var isConnected: Boolean = false
        @Volatile var pendingSessionId: String? = null
        @Volatile var pendingSessionType: String? = null
        @Volatile var pendingSessionResolution: String = "720p"
        @Volatile var pendingSessionFps: Int = 8
        @Volatile var pendingSessionLens: String = "back"
        @Volatile var pendingSessionWithAudio: Boolean = false
        @Volatile var activeSessionId: String? = null
        @Volatile var activeSessionType: String? = null
        @Volatile var activeSessionWithAudio: Boolean = false
        @Volatile var lastTelemetryAtMs: Long = 0L
        @Volatile var lastLocationStr: String = "—"
        @Volatile var lastEventSummary: String = "Standby"

        private val logRing = ConcurrentLinkedDeque<String>()
        private val timeFmt = SimpleDateFormat("HH:mm:ss", Locale.US)

        fun appendLog(msg: String) {
            val line = "[${timeFmt.format(Date())}] $msg"
            logRing.addFirst(line)
            while (logRing.size > 150) logRing.pollLast()
            lastEventSummary = msg
        }

        fun getRecentLogs(): List<String> = logRing.toList()
        fun clearLogs() = logRing.clear()
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val http = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .writeTimeout(60, TimeUnit.SECONDS)
        .pingInterval(20, TimeUnit.SECONDS)
        .build()

    private lateinit var prefs: AegisPrefs
    @Volatile private var ws: WebSocket? = null
    private val wsConnecting = AtomicBoolean(false)
    private var screenCapture: ScreenCaptureManager? = null
    private var rootScreenStream: RootScreenStreamManager? = null
    private var cameraStream: CameraStreamManager? = null
    private var audioStream: AudioStreamManager? = null
    private var alarmPlayer: AlarmPlayer? = null
    private var torchController: TorchController? = null
    private var telephonyCtrl: TelephonyController? = null
    private var sipManager: VoipSipManager? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var netCallback: ConnectivityManager.NetworkCallback? = null

    private val pendingEvents = ConcurrentLinkedQueue<JSONObject>()
    private var lastLocationPushMs: Long = 0L

    override fun onCreate() {
        super.onCreate()
        prefs = AegisPrefs(this)
        createNotificationChannels()
        startQuietForeground(ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)

        alarmPlayer = AlarmPlayer(this)
        torchController = TorchController(this) {
            if (prefs.isEnrolled) {
                scope.launch { pushTelemetry() }
            }
        }
        sipManager = VoipSipManager(prefs)
        telephonyCtrl = TelephonyController(this) { state, num ->
            appendLog("Call state: $state${if (num.isNotEmpty()) " ($num)" else ""}")
            scope.launch {
                reportEvent(
                    "info",
                    "call_state",
                    "Phone call $state${if (num.isNotEmpty()) ": $num" else ""}",
                    JSONObject().put("state", state).put("number", num)
                )
            }
        }.also { it.startMonitoring() }

        screenCapture = ScreenCaptureManager(
            context = this,
            onFrameBase64 = { sendMediaFrame(it) },
            onProjectionStopped = { stopAllMedia(notifyServer = true, reason = "Screen projection stopped") }
        )
        rootScreenStream = RootScreenStreamManager(
            onFrameBase64 = { sendMediaFrame(it) },
            onError = { err ->
                appendLog("Screen stream error: $err")
                scope.launch {
                    reportEvent("warning", "screen_stream_error", err, JSONObject().put("session_id", activeSessionId ?: ""))
                }
                val sid = activeSessionId
                stopAllMedia(notifyServer = true, reason = err)
                if (sid != null) {
                    pendingSessionId = sid
                    pendingSessionType = "screen"
                    notifyUI()
                }
            }
        )
        cameraStream = CameraStreamManager(
            context = this,
            onFrameBase64 = { sendMediaFrame(it) },
            onError = { err ->
                appendLog("Camera stream error: $err")
                scope.launch { reportEvent("warning", "camera_error", err, JSONObject()) }
            }
        )
        audioStream = AudioStreamManager(
            context = this,
            onAudioChunkBase64 = { b64, rate -> sendAudioChunk(b64, rate) },
            onError = { err ->
                appendLog("Audio stream error: $err")
                scope.launch { reportEvent("warning", "audio_error", err, JSONObject()) }
            }
        )

        registerNetworkWatcher()

        scope.launch {
            if (prefs.rootShellAuthorized) {
                val st = RootInspector.detectRootStatus(allowSuProbe = true, forceRefresh = true)
                appendLog("Persistent root shell check: $st")
                if (st == "rooted") {
                    AegisDeviceAdminReceiver.whitelistBatteryOptimization(this@AegisAgentService)
                }
            } else {
                RootInspector.detectRootStatus(allowSuProbe = false)
            }
            reportEvent(
                "info",
                "agent_started",
                "TSL Aegis Client v${BuildConfig.VERSION_NAME} online",
                JSONObject()
                    .put("app_version", BuildConfig.VERSION_NAME)
                    .put("device_owner", AegisDeviceAdminReceiver.isDeviceOwner(this@AegisAgentService))
                    .put("unattended_owner_access", prefs.unattendedOwnerAccess)
                    .put("root_status", RootInspector.detectRootStatus(allowSuProbe = false))
            )
        }

        startTelemetryLoop()
        startWebSocketLoop()
        startHeartbeatLoop()
    }

    private fun startQuietForeground(serviceTypes: Int) {
        try {
            val notif = buildQuietNotification()
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                ServiceCompat.startForeground(this, NOTIF_ID, notif, serviceTypes)
            } else {
                startForeground(NOTIF_ID, notif)
            }
        } catch (_: Exception) {
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    ServiceCompat.startForeground(this, NOTIF_ID, buildQuietNotification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
                } else {
                    startForeground(NOTIF_ID, buildQuietNotification())
                }
            } catch (_: Exception) {}
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_BOOT_STARTED -> {
                appendLog("Boot auto-start triggered")
                scope.launch { reportEvent("info", "device_boot", "Device booted and TSL Aegis agent auto-started", JSONObject()) }
            }
            ACTION_INCOMING_SMS -> {
                val sender = intent.getStringExtra("sender") ?: "Unknown"
                val body = intent.getStringExtra("body") ?: ""
                appendLog("Incoming SMS from $sender")
                scope.launch {
                    reportEvent(
                        "info",
                        "sms_received",
                        "SMS from $sender: ${body.take(80)}",
                        JSONObject().put("sender", sender).put("body", body)
                    )
                }
            }
            ACTION_SYNC_NOW -> {
                scope.launch {
                    pushTelemetry()
                    if (prefs.locationEnabled) pushLocationIfAuthorized(forceFresh = true)
                }
            }
            ACTION_FORCE_LOCATE -> {
                scope.launch {
                    AegisDeviceAdminReceiver.setLocationEnabled(this@AegisAgentService, true, allowRootFallback = prefs.rootShellAuthorized)
                    pushLocationIfAuthorized(forceFresh = true)
                }
            }
            ACTION_RECONNECT_WS -> {
                scope.launch { forceReconnectWebSocket() }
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
                    val withAudio = pendingSessionWithAudio
                    stopAllMedia(notifyServer = true, reason = "replaced by screen session")
                    activeSessionId = sid
                    activeSessionType = "screen"
                    activeSessionWithAudio = withAudio
                    pendingSessionId = null
                    pendingSessionType = null
                    acquireMediaWakeLock()
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        var fgsTypes = ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC or ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
                        if (withAudio && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R &&
                            ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
                        ) {
                            fgsTypes = fgsTypes or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
                        }
                        startQuietForeground(fgsTypes)
                    }
                    sendSessionState("session.accepted", sid)
                    screenCapture?.start(resCode, data, resolution = pendingSessionResolution, fps = pendingSessionFps)
                    if (withAudio) audioStream?.start(sampleRate = 16000)
                    appendLog("Started MediaProjection screen stream ($pendingSessionResolution @ ${pendingSessionFps}fps${if (withAudio) " + AUDIO" else ""})")
                    notifyUI()
                }
            }
            ACTION_STOP_MEDIA -> {
                stopAllMedia(notifyServer = true, reason = "Stopped by owner")
            }
            ACTION_SESSION_DECISION -> {
                val sid = intent.getStringExtra("session_id") ?: return START_STICKY
                val accepted = intent.getBooleanExtra("accepted", false)
                val sType = pendingSessionType ?: "remote"
                val res = pendingSessionResolution
                val fps = pendingSessionFps
                val lens = pendingSessionLens
                val withAudio = pendingSessionWithAudio
                pendingSessionId = null
                pendingSessionType = null
                if (accepted) {
                    startApprovedMediaSession(sid, sType, res, fps, lens, withAudio)
                } else {
                    sendSessionState("session.denied", sid)
                    appendLog("Denied $sType session")
                    scope.launch { reportEvent("info", "session_denied", "Owner denied $sType session", JSONObject().put("session_id", sid)) }
                }
                notifyUI()
            }
        }
        return START_STICKY
    }

    @Synchronized
    private fun startApprovedMediaSession(
        sid: String,
        sType: String,
        resolution: String,
        fps: Int,
        lens: String,
        withAudio: Boolean
    ) {
        // Always cleanly terminate any previous active session first to prevent ghost/duplicate streams
        if (activeSessionId != null && activeSessionId != sid) {
            stopAllMedia(notifyServer = true, reason = "replaced by $sType")
        } else {
            stopAllMedia(notifyServer = false)
        }
        activeSessionId = sid
        activeSessionType = sType
        activeSessionWithAudio = withAudio || sType == "audio"
        acquireMediaWakeLock()
        sendSessionState("session.accepted", sid)

        var fgsTypes = ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
        val hasMicPerm = ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        val hasCamPerm = ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            if (sType == "camera" && hasCamPerm) fgsTypes = fgsTypes or ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA
            if ((sType == "audio" || withAudio) && hasMicPerm) fgsTypes = fgsTypes or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
            startQuietForeground(fgsTypes)
        }

        when (sType) {
            "screen" -> {
                rootScreenStream?.start(resolution = resolution, fps = fps)
                if (withAudio && hasMicPerm) audioStream?.start(sampleRate = 16000)
                appendLog("Started root screen stream ($resolution @ ${fps}fps${if (withAudio) " + AUDIO" else ""})")
            }
            "camera" -> {
                cameraStream?.start(lens = lens, resolution = resolution, fps = fps)
                if (withAudio && hasMicPerm) audioStream?.start(sampleRate = 16000)
                appendLog("Started camera stream ($lens, $resolution @ ${fps}fps${if (withAudio) " + AUDIO" else ""})")
            }
            "audio" -> {
                audioStream?.start(sampleRate = 16000)
                appendLog("Started live audio stream (16kHz PCM)")
            }
        }
        scope.launch {
            reportEvent(
                "info",
                "session_accepted",
                "Active $sType stream started${if (withAudio && sType != "audio") " (with audio)" else ""}",
                JSONObject().put("session_id", sid).put("type", sType).put("with_audio", activeSessionWithAudio)
            )
        }
        notifyUI()
    }

    @Synchronized
    private fun stopAllMedia(notifyServer: Boolean, reason: String = "ended") {
        val sid = activeSessionId
        screenCapture?.stop()
        rootScreenStream?.stop()
        cameraStream?.stop()
        audioStream?.stop()
        releaseMediaWakeLock()
        activeSessionId = null
        activeSessionType = null
        activeSessionWithAudio = false
        pendingSessionId = null
        pendingSessionType = null
        startQuietForeground(ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        if (notifyServer && sid != null) {
            sendSessionState("session.ended", sid)
            appendLog("Ended remote session ($reason)")
        }
        notifyUI()
    }

    private fun registerNetworkWatcher() {
        try {
            val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
            val cb = object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) {
                    if (prefs.isEnrolled && !isConnected) {
                        appendLog("Network available — reconnecting WebSocket")
                        scope.launch { connectWebSocket() }
                    }
                }
            }
            netCallback = cb
            cm.registerNetworkCallback(NetworkRequest.Builder().build(), cb)
        } catch (_: Exception) {}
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
                        pushLocationIfAuthorized(forceFresh = false)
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
            var backoffMs = 3_000L
            while (isActive) {
                if (prefs.isEnrolled && ws == null && !wsConnecting.get()) {
                    connectWebSocket()
                    delay(backoffMs)
                    backoffMs = if (isConnected) 3_000L else (backoffMs * 2).coerceAtMost(20_000L)
                } else {
                    if (isConnected) backoffMs = 3_000L
                    delay(3_000L)
                }
            }
        }
    }

    private fun startHeartbeatLoop() {
        scope.launch {
            while (isActive) {
                delay(20_000L)
                val socket = ws
                if (isConnected && socket != null) {
                    val hb = JSONObject().apply {
                        put("type", "heartbeat")
                        put("device_id", prefs.deviceId)
                        put("timestamp", System.currentTimeMillis())
                    }
                    if (!socket.send(hb.toString())) {
                        forceReconnectWebSocket()
                    }
                }
            }
        }
    }

    private fun forceReconnectWebSocket() {
        try { ws?.close(1000, "reconnect") } catch (_: Exception) {}
        ws = null
        isConnected = false
        wsConnecting.set(false)
        connectWebSocket()
    }

    private fun connectWebSocket() {
        if (!prefs.isEnrolled) return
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
                appendLog("WebSocket link established (${prefs.serverUrl})")
                scope.launch {
                    flushPendingEvents()
                    syncPolicyFromServer()
                    pollPendingCommands()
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
                // Stop active streams on disconnect so no ghost capture lingers unattended
                if (activeSessionId != null) stopAllMedia(notifyServer = false, reason = "ws closed")
                appendLog("WebSocket closed (code $code)")
                notifyUI()
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                wsConnecting.set(false)
                isConnected = false
                ws = null
                if (activeSessionId != null) stopAllMedia(notifyServer = false, reason = "ws failure")
                appendLog("WebSocket link lost: ${t.message ?: "reconnecting"}")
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
                val sid = rs.optString("id")
                val sType = rs.optString("session_type")
                val cfg = try { JSONObject(rs.optString("config_json", "{}")) } catch (_: Exception) { JSONObject() }
                val res = cfg.optString("resolution", "720p")
                val fps = cfg.optInt("fps", 8).coerceIn(1, 20)
                val lens = cfg.optString("lens", "back")
                val withAudio = cfg.optBoolean("with_audio", false)

                pendingSessionResolution = res
                pendingSessionFps = fps
                pendingSessionLens = lens
                pendingSessionWithAudio = withAudio

                if (prefs.unattendedOwnerAccess && canRunUnattended(sType)) {
                    if (sType == "camera" || sType == "audio" || withAudio) {
                        AegisDeviceAdminReceiver.grantAllPermissions(this, allowRootFallback = prefs.rootShellAuthorized)
                    }
                    startApprovedMediaSession(sid, sType, res, fps, lens, withAudio)
                } else {
                    pendingSessionId = sid
                    pendingSessionType = sType
                    if (sType == "screen" && prefs.unattendedOwnerAccess && prefs.rootShellAuthorized) {
                        reportEvent(
                            "warning",
                            "root_not_granted",
                            "Unattended screen stream requires Magisk Superuser grant for TSL Aegis Client (or tap Approve on device).",
                            JSONObject().put("session_id", sid)
                        )
                    }
                    appendLog("Incoming $sType request awaiting on-device approval")
                    notifyUI()
                }
            }
            "session.control" -> {
                val p = env.optJSONObject("payload") ?: return
                when (p.optString("action")) {
                    "switch_camera" -> {
                        if (activeSessionType == "camera") {
                            val lens = p.optString("lens", "back")
                            cameraStream?.switchLens(lens)
                            appendLog("Switched live camera lens to $lens")
                        }
                    }
                    "toggle_audio" -> {
                        val enable = p.optBoolean("enabled", false)
                        if (activeSessionId != null) {
                            if (enable) {
                                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R &&
                                    ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
                                ) {
                                    var types = ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
                                    if (activeSessionType == "camera") types = types or ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA
                                    startQuietForeground(types)
                                }
                                audioStream?.start(sampleRate = 16000)
                                activeSessionWithAudio = true
                                appendLog("Enabled live multimedia audio overlay")
                            } else {
                                audioStream?.stop()
                                activeSessionWithAudio = false
                                appendLog("Disabled live multimedia audio overlay")
                            }
                            notifyUI()
                        }
                    }
                }
            }
            "session.end" -> {
                val targetSid = env.optString("session_id", "")
                if (targetSid.isEmpty() || targetSid == activeSessionId || targetSid == pendingSessionId) {
                    stopAllMedia(notifyServer = false, reason = "Ended by admin")
                }
            }
            "remote.input" -> {
                if (activeSessionId == null) return
                val p = env.optJSONObject("payload") ?: return
                handleRemoteInput(p)
            }
        }
    }

    private fun canRunUnattended(sessionType: String): Boolean {
        return when (sessionType) {
            "screen" -> {
                if (!prefs.rootShellAuthorized || !RootInspector.hasSuBinary()) return false
                RootInspector.detectRootStatus(allowSuProbe = true) == "rooted"
            }
            "camera" -> ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED ||
                AegisDeviceAdminReceiver.isDeviceOwner(this)
            "audio" -> ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED ||
                AegisDeviceAdminReceiver.isDeviceOwner(this)
            else -> false
        }
    }

    /**
     * Real-time ultra-low-latency gesture & full keyboard handler (uses persistent root shell or AccessibilityService).
     */
    private fun handleRemoteInput(p: JSONObject) {
        val dm = resources.displayMetrics
        val rooted = prefs.rootShellAuthorized && RootInspector.detectRootStatus(allowSuProbe = false) == "rooted"
        val acc = AegisRemoteControlService.instance

        when (p.optString("action")) {
            "tap", "click" -> {
                val nx = p.optDouble("norm_x", -1.0)
                val ny = p.optDouble("norm_y", -1.0)
                if (nx in 0.0..1.0 && ny in 0.0..1.0) {
                    val x = (nx * dm.widthPixels).toInt()
                    val y = (ny * dm.heightPixels).toInt()
                    if (rooted) RootInspector.runFastRootInput("input tap $x $y")
                    else acc?.performTap(x.toFloat(), y.toFloat())
                }
            }
            "longpress" -> {
                val nx = p.optDouble("norm_x", -1.0)
                val ny = p.optDouble("norm_y", -1.0)
                if (nx in 0.0..1.0 && ny in 0.0..1.0) {
                    val x = (nx * dm.widthPixels).toInt()
                    val y = (ny * dm.heightPixels).toInt()
                    if (rooted) RootInspector.runFastRootInput("input swipe $x $y $x $y 750")
                    else acc?.performSwipe(x.toFloat(), y.toFloat(), x.toFloat(), y.toFloat(), 750L)
                }
            }
            "swipe" -> {
                val x1 = (p.optDouble("x1", 0.5).coerceIn(0.0, 1.0) * dm.widthPixels).toInt()
                val y1 = (p.optDouble("y1", 0.5).coerceIn(0.0, 1.0) * dm.heightPixels).toInt()
                val x2 = (p.optDouble("x2", 0.5).coerceIn(0.0, 1.0) * dm.widthPixels).toInt()
                val y2 = (p.optDouble("y2", 0.5).coerceIn(0.0, 1.0) * dm.heightPixels).toInt()
                val dur = p.optInt("duration_ms", 200).coerceIn(60, 1200)
                if (rooted) RootInspector.runFastRootInput("input swipe $x1 $y1 $x2 $y2 $dur")
                else acc?.performSwipe(x1.toFloat(), y1.toFloat(), x2.toFloat(), y2.toFloat(), dur.toLong())
            }
            "scroll" -> {
                val dy = p.optInt("delta_y", 0)
                val cx = dm.widthPixels / 2
                val yStart = dm.heightPixels / 2
                val yEnd = if (dy > 0) (yStart + dm.heightPixels / 4).coerceAtMost(dm.heightPixels - 20) else (yStart - dm.heightPixels / 4).coerceAtLeast(20)
                if (rooted) RootInspector.runFastRootInput("input swipe $cx $yStart $cx $yEnd 180")
                else acc?.performSwipe(cx.toFloat(), yStart.toFloat(), cx.toFloat(), yEnd.toFloat(), 180L)
            }
            "keyevent" -> {
                val code = p.optInt("keycode", -1)
                if (code > 0) {
                    if (rooted) RootInspector.runFastRootInput("input keyevent $code")
                    else acc?.performKeyCode(code)
                }
            }
            "key" -> {
                val key = p.optString("key", "")
                val ctrl = p.optBoolean("ctrl", false)
                if (key.isNotEmpty()) {
                    val mapped = RootInspector.mapKeyNameToAndroidKeyCode(key, ctrl)
                    if (mapped > 0) {
                        if (rooted) RootInspector.runFastRootInput("input keyevent $mapped")
                        else acc?.performKeyCode(mapped)
                    } else if (key.length == 1 && !ctrl && rooted) {
                        val safe = if (key == " ") "%s" else key
                        RootInspector.runFastRootInput("input text ${RootInspector.shellQuote(safe)}")
                    }
                }
            }
            "text" -> {
                val txt = p.optString("text", "")
                if (txt.isNotEmpty() && rooted) {
                    val escaped = txt.replace(" ", "%s")
                    RootInspector.runFastRootInput("input text ${RootInspector.shellQuote(escaped)}")
                }
            }
        }
    }

    private fun applyPolicyJson(policy: JSONObject) {
        var changed = false
        if (policy.has("telemetry_interval_sec")) {
            val sec = policy.optInt("telemetry_interval_sec", 5).coerceIn(1, 3600)
            if (sec != prefs.telemetryIntervalSec) {
                prefs.telemetryIntervalSec = sec
                changed = true
            }
        }
        if (policy.has("location_interval_sec")) {
            val sec = policy.optInt("location_interval_sec", 15).coerceIn(1, 3600)
            if (sec != prefs.locationIntervalSec) {
                prefs.locationIntervalSec = sec
                changed = true
            }
        }
        if (policy.has("locks")) {
            policy.optJSONObject("locks")?.let {
                AegisDeviceAdminReceiver.applyToggleLocks(this, it)
                changed = true
            }
        }
        if (changed) {
            appendLog("Policy updated: telemetry=${prefs.telemetryIntervalSec}s, location=${prefs.locationIntervalSec}s")
            reportEvent("info", "policy_applied", "Synced policy (${prefs.telemetryIntervalSec}s/${prefs.locationIntervalSec}s)", policy)
            notifyUI()
        }
    }

    private fun syncPolicyFromServer() {
        val raw = signedGet("/api/v1/device/policy") ?: return
        try {
            val res = JSONObject(raw)
            val policyStr = res.optString("policy_json", "{}")
            if (policyStr.isNotBlank()) applyPolicyJson(JSONObject(policyStr))
            val lost = res.optBoolean("lost_mode", false)
            val msg = res.optString("lost_message", "")
            if (lost != prefs.lostMode) {
                prefs.lostMode = lost
                prefs.lostMessage = msg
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
                scope.launch {
                    executeCommand(
                        cmd.optString("id"),
                        cmd.optString("type"),
                        cmd.optString("payload_json", "{}"),
                        cmd.optBoolean("requires_root", false)
                    )
                }
            }
        } catch (_: Exception) {}
    }

    private suspend fun executeCommand(cmdId: String, type: String, payloadJson: String, requiresRoot: Boolean) {
        val p = try { JSONObject(payloadJson) } catch (_: Exception) { JSONObject() }
        appendLog("CMD: $type${if (requiresRoot) " [ROOT]" else ""}")
        when (type) {
            "ping" -> postCommandResult(cmdId, "completed", "pong (${prefs.deviceName}, v${BuildConfig.VERSION_NAME})", "", 0)
            "sync_telemetry" -> {
                pushTelemetry()
                postCommandResult(cmdId, "completed", "telemetry synced", "", 0)
            }
            "lock_device" -> {
                val ok = AegisDeviceAdminReceiver.lockDeviceNow(this)
                reportEvent("warning", "remote_lock", if (ok) "Device locked remotely" else "Remote lock failed", JSONObject().put("command_id", cmdId))
                postCommandResult(cmdId, if (ok) "completed" else "failed", if (ok) "Device locked" else "", if (ok) "" else "Device Admin inactive", if (ok) 0 else 1)
            }
            "lost_mode" -> {
                val enabled = p.optBoolean("enabled", false)
                val msg = p.optString("message", "")
                val ring = p.optBoolean("alarm", false)
                prefs.lostMode = enabled
                prefs.lostMessage = msg
                if (enabled) {
                    AegisDeviceAdminReceiver.setLocationEnabled(this, true, allowRootFallback = prefs.rootShellAuthorized)
                    AegisDeviceAdminReceiver.setLockScreenMessage(this, msg)
                    AegisDeviceAdminReceiver.lockDeviceNow(this)
                    if (ring) alarmPlayer?.start(30)
                    pushLocationIfAuthorized(forceFresh = true)
                } else {
                    alarmPlayer?.stop()
                }
                notifyUI()
                postCommandResult(cmdId, "completed", "lost_mode=$enabled", "", 0)
            }
            "force_locate", "enable_location" -> {
                val (okLoc, locMsg) = AegisDeviceAdminReceiver.setLocationEnabled(this, true, allowRootFallback = prefs.rootShellAuthorized)
                AegisDeviceAdminReceiver.grantAllPermissions(this, allowRootFallback = prefs.rootShellAuthorized)
                prefs.locationEnabled = true
                val pushed = pushLocationIfAuthorized(forceFresh = true)
                postCommandResult(
                    cmdId,
                    if (okLoc || pushed) "completed" else "failed",
                    "$locMsg | Fresh GPS fix: ${if (pushed) lastLocationStr else "acquiring (check map shortly)"}",
                    if (okLoc) "" else locMsg,
                    if (okLoc || pushed) 0 else 1
                )
            }
            "apply_toggle_locks" -> {
                val (ok, msg) = AegisDeviceAdminReceiver.applyToggleLocks(this, p)
                pushTelemetry()
                postCommandResult(cmdId, if (ok) "completed" else "failed", if (ok) msg else "", if (ok) "" else msg, if (ok) 0 else 1)
            }
            "ring_alarm" -> {
                val dur = p.optInt("duration_sec", 30)
                alarmPlayer?.start(dur)
                postCommandResult(cmdId, "completed", "Recovery alarm sounding at max volume for ${dur}s", "", 0)
            }
            "stop_alarm" -> {
                alarmPlayer?.stop()
                torchController?.stopStrobe(restoreOff = true)
                postCommandResult(cmdId, "completed", "Recovery alarm stopped", "", 0)
            }
            "toggle_flashlight", "flashlight", "torch" -> {
                val mode = p.optString("mode", "").lowercase()
                val (ok, msg) = when {
                    mode == "strobe" -> torchController?.startStrobe(p.optInt("duration_sec", 20))
                        ?: (false to "Flashlight controller unavailable")
                    mode == "on" -> torchController?.setTorch(true)
                        ?: (false to "Flashlight controller unavailable")
                    mode == "off" -> torchController?.setTorch(false)
                        ?: (false to "Flashlight controller unavailable")
                    p.has("enabled") -> torchController?.setTorch(p.optBoolean("enabled", false))
                        ?: (false to "Flashlight controller unavailable")
                    else -> torchController?.toggle()
                        ?: (false to "Flashlight controller unavailable")
                }
                pushTelemetry()
                val outJson = JSONObject().apply {
                    put("flashlight_on", TorchController.isTorchOn)
                    put("flashlight_available", TorchController.isTorchAvailable)
                    put("flashlight_strobe", TorchController.isStrobeActive)
                    put("message", msg)
                }
                postCommandResult(cmdId, if (ok) "completed" else "failed", if (ok) outJson.toString() else "", if (ok) "" else msg, if (ok) 0 else 1)
            }
            "set_lockscreen_msg" -> {
                val msg = p.optString("message", prefs.lostMessage)
                val (ok, out) = AegisDeviceAdminReceiver.setLockScreenMessage(this, msg)
                postCommandResult(cmdId, if (ok) "completed" else "failed", if (ok) out else "", if (ok) "" else out, if (ok) 0 else 1)
            }
            "grant_all_permissions" -> {
                val (ok, out) = AegisDeviceAdminReceiver.grantAllPermissions(this, allowRootFallback = prefs.rootShellAuthorized)
                telephonyCtrl?.startMonitoring()
                postCommandResult(cmdId, if (ok) "completed" else "failed", if (ok) out else "", if (ok) "" else out, if (ok) 0 else 1)
            }
            "toggle_wifi" -> {
                val en = p.optBoolean("enabled", true)
                val res = RootInspector.runCommand("svc wifi ${if (en) "enable" else "disable"}", asRoot = prefs.rootShellAuthorized)
                postCommandResult(cmdId, if (res.exitCode == 0) "completed" else "failed", "Wi-Fi ${if (en) "enabled" else "disabled"}", res.stderr, res.exitCode)
            }
            "toggle_mobile_data" -> {
                val en = p.optBoolean("enabled", true)
                val res = RootInspector.runCommand("svc data ${if (en) "enable" else "disable"}", asRoot = prefs.rootShellAuthorized)
                postCommandResult(cmdId, if (res.exitCode == 0) "completed" else "failed", "Mobile data ${if (en) "enabled" else "disabled"}", res.stderr, res.exitCode)
            }
            "toggle_adb_wifi" -> {
                if (!prefs.rootShellAuthorized) {
                    postCommandResult(cmdId, "denied", "", "Root shell authorization disabled on device", 13)
                    return
                }
                val en = p.optBoolean("enabled", true)
                val cmd = if (en) "setprop service.adb.tcp.port 5555 && stop adbd && start adbd" else "setprop service.adb.tcp.port -1 && stop adbd && start adbd"
                val res = RootInspector.runCommand(cmd, asRoot = true)
                postCommandResult(cmdId, if (res.exitCode == 0) "completed" else "failed", "ADB over TCP ${if (en) "enabled on :5555" else "disabled"}", res.stderr, res.exitCode)
            }
            "telephony_info" -> {
                val tel = DeviceDataManager.getFullTelephony(this)
                telephonyCtrl?.getAudioState()?.let { tel.put("audio_control", it) }
                sipManager?.status()?.let { tel.put("sip", it) }
                postCommandResult(cmdId, "completed", tel.toString(2), "", 0)
            }
            "sms_list" -> {
                val res = DeviceDataManager.listSms(this, p.optString("box", "all"), p.optInt("limit", 50))
                val err = res.optString("error", "")
                postCommandResult(cmdId, if (err.isEmpty()) "completed" else "failed", res.toString(), err, if (err.isEmpty()) 0 else 1)
            }
            "sms_send" -> {
                val (ok, msg) = DeviceDataManager.sendSms(this, p.optString("number", ""), p.optString("message", ""))
                postCommandResult(cmdId, if (ok) "completed" else "failed", if (ok) msg else "", if (ok) "" else msg, if (ok) 0 else 1)
            }
            "call_logs" -> {
                val res = DeviceDataManager.listCallLogs(this, p.optInt("limit", 60))
                val err = res.optString("error", "")
                postCommandResult(cmdId, if (err.isEmpty()) "completed" else "failed", res.toString(), err, if (err.isEmpty()) 0 else 1)
            }
            "call_place" -> {
                val (ok, msg) = telephonyCtrl?.placeCall(p.optString("number", ""), p.optBoolean("speakerphone", false))
                    ?: (false to "Telephony unavailable")
                postCommandResult(cmdId, if (ok) "completed" else "failed", if (ok) msg else "", if (ok) "" else msg, if (ok) 0 else 1)
            }
            "call_answer" -> {
                val (ok, msg) = telephonyCtrl?.answerCall(prefs.rootShellAuthorized) ?: (false to "Telephony unavailable")
                postCommandResult(cmdId, if (ok) "completed" else "failed", if (ok) msg else "", if (ok) "" else msg, if (ok) 0 else 1)
            }
            "call_end" -> {
                val (ok, msg) = telephonyCtrl?.endCall(prefs.rootShellAuthorized) ?: (false to "Telephony unavailable")
                postCommandResult(cmdId, if (ok) "completed" else "failed", if (ok) msg else "", if (ok) "" else msg, if (ok) 0 else 1)
            }
            "call_audio_control" -> {
                val spk = if (p.has("speakerphone")) p.optBoolean("speakerphone") else null
                val mute = if (p.has("mic_muted")) p.optBoolean("mic_muted") else null
                val vol = if (p.has("volume_pct")) p.optInt("volume_pct") else null
                val (ok, msg) = telephonyCtrl?.setCallAudio(spk, mute, vol) ?: (false to "Audio unavailable")
                postCommandResult(cmdId, if (ok) "completed" else "failed", if (ok) msg else "", if (ok) "" else msg, if (ok) 0 else 1)
            }
            "call_dtmf" -> {
                val (ok, msg) = telephonyCtrl?.sendDtmf(p.optString("digits", ""), prefs.rootShellAuthorized) ?: (false to "Unavailable")
                postCommandResult(cmdId, if (ok) "completed" else "failed", if (ok) msg else "", if (ok) "" else msg, if (ok) 0 else 1)
            }
            "sip_configure" -> {
                val res = sipManager?.configure(
                    p.optString("server", ""),
                    p.optInt("port", 5060),
                    p.optString("username", ""),
                    p.optString("password", ""),
                    p.optString("display_name", "")
                ) ?: JSONObject().put("error", "SIP unavailable")
                postCommandResult(cmdId, "completed", res.toString(), "", 0)
            }
            "sip_register" -> {
                val (ok, res) = sipManager?.register() ?: (false to JSONObject().put("error", "SIP unavailable"))
                postCommandResult(cmdId, if (ok) "completed" else "failed", res.toString(), if (ok) "" else res.optString("last_response", ""), if (ok) 0 else 1)
            }
            "sip_dial" -> {
                val (ok, res) = sipManager?.dial(p.optString("target", "")) ?: (false to JSONObject().put("error", "SIP unavailable"))
                postCommandResult(cmdId, if (ok) "completed" else "failed", res.toString(), if (ok) "" else res.optString("last_response", ""), if (ok) 0 else 1)
            }
            "sip_hangup" -> {
                val (ok, res) = sipManager?.hangup() ?: (false to JSONObject())
                postCommandResult(cmdId, if (ok) "completed" else "failed", res.toString(), "", if (ok) 0 else 1)
            }
            "sip_status" -> {
                val res = sipManager?.status() ?: JSONObject()
                postCommandResult(cmdId, "completed", res.toString(), "", 0)
            }
            "contacts_list" -> {
                val res = DeviceDataManager.listContacts(this, p.optString("query", ""), p.optInt("limit", 150))
                val err = res.optString("error", "")
                postCommandResult(cmdId, if (err.isEmpty()) "completed" else "failed", res.toString(), err, if (err.isEmpty()) 0 else 1)
            }
            "storage_list" -> {
                val res = DeviceDataManager.listStorage(
                    context = this,
                    requestedPath = p.optString("path", ""),
                    offset = p.optInt("offset", 0),
                    limit = p.optInt("limit", 50),
                    search = p.optString("search", ""),
                    sortBy = p.optString("sort_by", "name"),
                    sortDir = p.optString("sort_dir", "asc"),
                    showHidden = p.optBoolean("show_hidden", false),
                    filterType = p.optString("filter_type", "all"),
                    useRoot = p.optBoolean("use_root", false) && prefs.rootShellAuthorized,
                    allowRoot = prefs.rootShellAuthorized
                )
                val err = res.optString("error", "")
                postCommandResult(cmdId, if (err.isEmpty()) "completed" else "failed", res.toString(), err, if (err.isEmpty()) 0 else 1)
            }
            "storage_preview" -> {
                val res = DeviceDataManager.previewFile(
                    context = this,
                    path = p.optString("path", ""),
                    maxWidth = p.optInt("max_width", 720),
                    quality = p.optInt("quality", 65),
                    maxTextBytes = p.optInt("max_text_bytes", 65536),
                    useRoot = p.optBoolean("use_root", false) && prefs.rootShellAuthorized,
                    allowRoot = prefs.rootShellAuthorized
                )
                val err = res.optString("error", "")
                postCommandResult(cmdId, if (err.isEmpty()) "completed" else "failed", res.toString(), err, if (err.isEmpty()) 0 else 1)
            }
            "storage_download" -> {
                val res = DeviceDataManager.readFileBase64(
                    context = this,
                    path = p.optString("path", ""),
                    maxBytes = p.optInt("max_bytes", 10 * 1024 * 1024),
                    useRoot = p.optBoolean("use_root", false) && prefs.rootShellAuthorized,
                    allowRoot = prefs.rootShellAuthorized
                )
                val err = res.optString("error", "")
                postCommandResult(cmdId, if (err.isEmpty()) "completed" else "failed", res.toString(), err, if (err.isEmpty()) 0 else 1)
            }
            "storage_upload" -> {
                val (ok, msg) = DeviceDataManager.uploadFileBase64(
                    context = this,
                    dirPath = p.optString("path", ""),
                    filename = p.optString("filename", ""),
                    contentBase64 = p.optString("content_base64", ""),
                    overwrite = p.optBoolean("overwrite", true),
                    useRoot = p.optBoolean("use_root", false) && prefs.rootShellAuthorized,
                    allowRoot = prefs.rootShellAuthorized
                )
                postCommandResult(cmdId, if (ok) "completed" else "failed", if (ok) msg else "", if (ok) "" else msg, if (ok) 0 else 1)
            }
            "storage_write_text" -> {
                val (ok, msg) = DeviceDataManager.writeTextFile(
                    context = this,
                    path = p.optString("path", ""),
                    content = p.optString("content", ""),
                    useRoot = p.optBoolean("use_root", false) && prefs.rootShellAuthorized,
                    allowRoot = prefs.rootShellAuthorized
                )
                postCommandResult(cmdId, if (ok) "completed" else "failed", if (ok) msg else "", if (ok) "" else msg, if (ok) 0 else 1)
            }
            "storage_mkdir" -> {
                val (ok, msg) = DeviceDataManager.createDirectory(
                    parentPath = p.optString("path", ""),
                    name = p.optString("name", ""),
                    useRoot = p.optBoolean("use_root", false) && prefs.rootShellAuthorized,
                    allowRoot = prefs.rootShellAuthorized
                )
                postCommandResult(cmdId, if (ok) "completed" else "failed", if (ok) msg else "", if (ok) "" else msg, if (ok) 0 else 1)
            }
            "storage_rename" -> {
                val (ok, msg) = DeviceDataManager.renamePath(
                    path = p.optString("path", ""),
                    newName = p.optString("new_name", ""),
                    useRoot = p.optBoolean("use_root", false) && prefs.rootShellAuthorized,
                    allowRoot = prefs.rootShellAuthorized
                )
                postCommandResult(cmdId, if (ok) "completed" else "failed", if (ok) msg else "", if (ok) "" else msg, if (ok) 0 else 1)
            }
            "storage_move", "storage_copy" -> {
                val pathsList = mutableListOf<String>()
                val arr = p.optJSONArray("paths")
                if (arr != null) {
                    for (i in 0 until arr.length()) {
                        val s = arr.optString(i, "").trim()
                        if (s.isNotEmpty()) pathsList.add(s)
                    }
                }
                val single = p.optString("path", p.optString("src", "")).trim()
                if (single.isNotEmpty() && pathsList.isEmpty()) pathsList.add(single)
                val (ok, msg) = DeviceDataManager.moveOrCopyPaths(
                    paths = pathsList,
                    destDir = p.optString("dest_dir", ""),
                    isCopy = (type == "storage_copy"),
                    useRoot = p.optBoolean("use_root", false) && prefs.rootShellAuthorized,
                    allowRoot = prefs.rootShellAuthorized
                )
                postCommandResult(cmdId, if (ok) "completed" else "failed", if (ok) msg else "", if (ok) "" else msg, if (ok) 0 else 1)
            }
            "storage_delete" -> {
                val pathsList = mutableListOf<String>()
                val arr = p.optJSONArray("paths")
                if (arr != null) {
                    for (i in 0 until arr.length()) {
                        val s = arr.optString(i, "").trim()
                        if (s.isNotEmpty()) pathsList.add(s)
                    }
                }
                val single = p.optString("path", "").trim()
                if (single.isNotEmpty() && pathsList.isEmpty()) pathsList.add(single)
                val (ok, msg) = DeviceDataManager.deleteStoragePaths(
                    paths = pathsList,
                    useRoot = p.optBoolean("use_root", false) && prefs.rootShellAuthorized,
                    allowRoot = prefs.rootShellAuthorized
                )
                postCommandResult(cmdId, if (ok) "completed" else "failed", if (ok) msg else "", if (ok) "" else msg, if (ok) 0 else 1)
            }
            "storage_info" -> {
                val res = DeviceDataManager.getPathInfo(
                    context = this,
                    path = p.optString("path", ""),
                    useRoot = p.optBoolean("use_root", false) && prefs.rootShellAuthorized,
                    allowRoot = prefs.rootShellAuthorized
                )
                val err = res.optString("error", "")
                postCommandResult(cmdId, if (err.isEmpty()) "completed" else "failed", res.toString(), err, if (err.isEmpty()) 0 else 1)
            }
            "storage_request_access" -> {
                val (ok, msg) = DeviceDataManager.requestAllFilesAccess(this, prefs.rootShellAuthorized)
                pushTelemetry()
                postCommandResult(cmdId, if (ok) "completed" else "failed", if (ok) msg else "", if (ok) "" else msg, if (ok) 0 else 1)
            }
            "accounts_list" -> {
                val res = DeviceDataManager.listAccounts(this)
                val err = res.optString("error", "")
                postCommandResult(cmdId, if (err.isEmpty()) "completed" else "failed", res.toString(), err, if (err.isEmpty()) 0 else 1)
            }
            "app_usage" -> {
                val res = DeviceDataManager.getAppUsageAndInventory(this, p.optInt("hours", 24))
                val err = res.optString("error", "")
                postCommandResult(cmdId, if (err.isEmpty()) "completed" else "failed", res.toString(), err, if (err.isEmpty()) 0 else 1)
            }
            "dpm_catalog" -> {
                val cat = DpmPolicyEngine.buildDynamicCatalog(this)
                postCommandResult(cmdId, "completed", cat.toString(), "", 0)
            }
            "dpm_execute" -> {
                val method = p.optString("method", "").trim()
                val params = p.optJSONObject("params") ?: p
                if (method.isEmpty()) {
                    postCommandResult(cmdId, "failed", "", "DPM method required", 1)
                    return
                }
                appendLog("Executing DPM policy: $method")
                val (ok, msg) = DpmPolicyEngine.executeMethod(this, method, params)
                postCommandResult(cmdId, if (ok) "completed" else "failed", if (ok) msg else "", if (ok) "" else msg, if (ok) 0 else 1)
                pushTelemetry()
            }
            "root_catalog" -> {
                val cat = RootHardeningManager.buildRootCatalog(this)
                postCommandResult(cmdId, "completed", cat.toString(), "", 0)
            }
            "root_execute" -> {
                if (!prefs.rootShellAuthorized) {
                    postCommandResult(cmdId, "denied", "", "Root shell authorization is disabled on this device", 13)
                    return
                }
                val action = p.optString("action", "").trim()
                val params = p.optJSONObject("params") ?: p
                if (action.isEmpty()) {
                    postCommandResult(cmdId, "failed", "", "root action required", 1)
                    return
                }
                appendLog("Executing root hardening action: $action")
                val (ok, msg) = RootHardeningManager.executeAction(this, action, params)
                postCommandResult(cmdId, if (ok) "completed" else "failed", if (ok) msg else "", if (ok) "" else msg, if (ok) 0 else 1)
                pushTelemetry()
            }
            "check_update" -> {
                val res = AppUpdater.checkLatestUpdate(this)
                if (res.isSuccess) {
                    val info = res.getOrThrow()
                    val j = JSONObject().apply {
                        put("current_version", info.currentVersion)
                        put("latest_version", info.latestVersion)
                        put("tag_name", info.tagName)
                        put("update_available", info.updateAvailable)
                        put("apk_url", info.apkUrl)
                        put("apk_size_bytes", info.apkSizeBytes)
                        put("release_notes", info.releaseNotes)
                        put("html_url", info.htmlUrl)
                    }
                    postCommandResult(cmdId, "completed", j.toString(), "", 0)
                } else {
                    postCommandResult(cmdId, "failed", "", res.exceptionOrNull()?.message ?: "Update check failed", 1)
                }
            }
            "self_update" -> {
                appendLog("Starting remote self-update from GitHub release...")
                val forceUpdate = p.optBoolean("force", false)
                val reported = AtomicBoolean(false)
                val (ok, msg) = AppUpdater.downloadAndSelfUpdate(
                    context = this,
                    customUrl = p.optString("apk_url", ""),
                    force = forceUpdate,
                    onBeforeCommit = { preMsg ->
                        if (reported.compareAndSet(false, true)) {
                            // Report completion BEFORE Android terminates process to replace APK (prevents command re-loop)
                            postCommandResult(cmdId, "completed", preMsg, "", 0)
                        }
                    }
                )
                if (reported.compareAndSet(false, true)) {
                    postCommandResult(cmdId, if (ok) "completed" else "failed", if (ok) msg else "", if (ok) "" else msg, if (ok) 0 else 1)
                }
            }
            "reboot_device" -> {
                postCommandResult(cmdId, "completed", "Rebooting device now...", "", 0)
                delay(400)
                AegisDeviceAdminReceiver.rebootDevice(this, allowRootFallback = prefs.rootShellAuthorized)
            }
            "shell" -> {
                val command = p.optString("command", "").trim()
                if (command.isEmpty()) {
                    postCommandResult(cmdId, "failed", "", "empty command", 1)
                    return
                }
                if (requiresRoot && !prefs.rootShellAuthorized) {
                    reportEvent("warning", "root_command_denied", "Blocked root shell command (disabled on device)", JSONObject().put("command_id", cmdId))
                    postCommandResult(cmdId, "denied", "", "Root shell execution is disabled in TSL Aegis Client Control tab.", 13)
                    return
                }
                val res = RootInspector.runCommand(command, asRoot = requiresRoot)
                postCommandResult(cmdId, "completed", res.stdout, res.stderr, res.exitCode)
            }
            else -> {
                postCommandResult(cmdId, "failed", "", "Unsupported command type: $type", 1)
            }
        }
    }

    private fun pushTelemetry() {
        val payload = TelemetryCollector.collect(this, prefs)
        val socket = ws
        val sent = if (isConnected && socket != null) {
            val env = JSONObject().apply {
                put("type", "telemetry.push")
                put("device_id", prefs.deviceId)
                put("timestamp", System.currentTimeMillis())
                put("payload", payload)
            }
            socket.send(env.toString())
        } else {
            signedPost("/api/v1/device/telemetry", payload)
        }
        if (sent) {
            lastTelemetryAtMs = System.currentTimeMillis()
        }
    }

    @SuppressLint("MissingPermission")
    private suspend fun pushLocationIfAuthorized(forceFresh: Boolean): Boolean {
        val fine = ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
        val coarse = ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED
        if (!fine && !coarse) return false
        val lm = getSystemService(Context.LOCATION_SERVICE) as LocationManager
        val providers = listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER, LocationManager.PASSIVE_PROVIDER)
        var best: Location? = null
        for (prov in providers) {
            try {
                val loc = lm.getLastKnownLocation(prov) ?: continue
                if (best == null || loc.time > best.time) best = loc
            } catch (_: SecurityException) {}
        }

        val staleMs = if (prefs.locationIntervalSec <= 10) 15_000L else 120_000L
        val isStale = forceFresh || best == null || (System.currentTimeMillis() - best.time) > staleMs
        if (isStale) {
            val fresh = requestFreshLocation(lm, if (fine) LocationManager.GPS_PROVIDER else LocationManager.NETWORK_PROVIDER)
                ?: requestFreshLocation(lm, LocationManager.NETWORK_PROVIDER)
            if (fresh != null) best = fresh
        }

        val loc = best ?: return false
        lastLocationStr = String.format(Locale.US, "%.5f, %.5f (±%dm)", loc.latitude, loc.longitude, loc.accuracy.toInt())
        val body = JSONObject().apply {
            put("lat", loc.latitude)
            put("lng", loc.longitude)
            put("accuracy_m", loc.accuracy.toDouble())
            put("speed_mps", loc.speed.toDouble())
            put("bearing", loc.bearing.toDouble())
            put("provider", loc.provider ?: "fused")
        }
        val socket = ws
        return if (isConnected && socket != null) {
            val env = JSONObject().apply {
                put("type", "location.push")
                put("device_id", prefs.deviceId)
                put("timestamp", System.currentTimeMillis())
                put("payload", body)
            }
            socket.send(env.toString())
        } else {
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
                        cont.invokeOnCancellation { try { lm.removeUpdates(listener) } catch (_: Exception) {} }
                        @Suppress("DEPRECATION")
                        lm.requestSingleUpdate(provider, listener, Looper.getMainLooper())
                    }
                } catch (_: Exception) {
                    if (cont.isActive) cont.resume(null)
                }
            }
        }
    }

    private fun sendMediaFrame(frameB64: String) {
        val sid = activeSessionId ?: return
        val env = JSONObject().apply {
            put("type", "media.frame")
            put("device_id", prefs.deviceId)
            put("session_id", sid)
            put("timestamp", System.currentTimeMillis())
            put("payload", JSONObject().put("image_base64", frameB64))
        }
        ws?.send(env.toString())
    }

    private fun sendAudioChunk(audioB64: String, sampleRate: Int) {
        val sid = activeSessionId ?: return
        val env = JSONObject().apply {
            put("type", "media.audio")
            put("device_id", prefs.deviceId)
            put("session_id", sid)
            put("timestamp", System.currentTimeMillis())
            put("payload", JSONObject().put("audio_base64", audioB64).put("sample_rate", sampleRate).put("channels", 1).put("format", "pcm16le"))
        }
        ws?.send(env.toString())
    }

    private fun reportEvent(severity: String, eventType: String, title: String, details: JSONObject) {
        val body = JSONObject().apply {
            put("severity", severity)
            put("event_type", eventType)
            put("title", title)
            put("details", details)
        }
        appendLog(title)
        if (!prefs.isEnrolled || !signedPost("/api/v1/device/event", body)) {
            if (pendingEvents.size < 50) pendingEvents.offer(body)
        }
    }

    private fun flushPendingEvents() {
        while (pendingEvents.isNotEmpty()) {
            val ev = pendingEvents.peek() ?: break
            if (signedPost("/api/v1/device/event", ev)) pendingEvents.poll() else break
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
            http.newCall(req).execute().use { resp -> if (resp.isSuccessful) resp.body?.string() else null }
        } catch (_: Exception) { null }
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
        } catch (_: Exception) { false }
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

    private fun acquireMediaWakeLock() {
        try {
            if (wakeLock?.isHeld == true) return
            val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
            wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "TSLAegis::RemoteMedia").apply {
                acquire(30 * 60 * 1000L)
            }
        } catch (_: Exception) {}
    }

    private fun releaseMediaWakeLock() {
        try { if (wakeLock?.isHeld == true) wakeLock?.release() } catch (_: Exception) {}
        wakeLock = null
    }

    private fun createNotificationChannels() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getSystemService(NotificationManager::class.java)
            val silentCh = NotificationChannel(CHANNEL_SILENT_ID, "TSL Aegis Background Service", NotificationManager.IMPORTANCE_MIN).apply {
                setShowBadge(false)
                enableLights(false)
                enableVibration(false)
                setSound(null, null)
            }
            nm.createNotificationChannel(silentCh)
        }
    }

    private fun buildQuietNotification(): Notification {
        val pi = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        return NotificationCompat.Builder(this, CHANNEL_SILENT_ID)
            .setContentTitle("TSL Aegis")
            .setContentText("Active")
            .setSmallIcon(android.R.drawable.ic_lock_lock)
            .setContentIntent(pi)
            .setOngoing(true)
            .setSilent(true)
            .setShowWhen(false)
            .setOnlyAlertOnce(true)
            .setPriority(NotificationCompat.PRIORITY_MIN)
            .build()
    }

    override fun onDestroy() {
        telephonyCtrl?.stopMonitoring()
        netCallback?.let {
            try { (getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager).unregisterNetworkCallback(it) } catch (_: Exception) {}
        }
        alarmPlayer?.stop()
        torchController?.release()
        stopAllMedia(notifyServer = false)
        RootInspector.closeCaptureShell()
        ws?.close(1000, "service stopped")
        scope.cancel()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
