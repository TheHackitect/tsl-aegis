package site.tslweb.aegis.client.ui

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.app.admin.DevicePolicyManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Bundle
import android.view.Gravity
import android.widget.*
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import kotlinx.coroutines.*
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import site.tslweb.aegis.client.admin.AegisDeviceAdminReceiver
import site.tslweb.aegis.client.core.AegisPrefs
import site.tslweb.aegis.client.core.RootInspector
import site.tslweb.aegis.client.service.AegisAgentService

class MainActivity : AppCompatActivity() {
    private lateinit var prefs: AegisPrefs
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val http = OkHttpClient()

    private lateinit var statusView: TextView
    private lateinit var serverInput: EditText
    private lateinit var tokenInput: EditText
    private lateinit var nameInput: EditText
    private lateinit var consentBox: LinearLayout
    private lateinit var consentText: TextView

    private val permLauncher = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        refreshStatus()
    }

    private val screenConsentLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { res ->
        val sid = AegisAgentService.pendingSessionId
        if (res.resultCode == Activity.RESULT_OK && res.data != null && sid != null) {
            val i = Intent(this, AegisAgentService::class.java).apply {
                action = AegisAgentService.ACTION_START_SCREEN
                putExtra("session_id", sid)
                putExtra("result_code", res.resultCode)
                putExtra("data", res.data)
            }
            ContextCompat.startForegroundService(this, i)
            Toast.makeText(this, "Authorized live screen assistance started.", Toast.LENGTH_SHORT).show()
        } else if (sid != null) {
            sendDecision(sid, false)
        }
        refreshStatus()
    }

    private val statusReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            refreshStatus()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = AegisPrefs(this)
        buildUI()
        refreshStatus()
        if (prefs.isEnrolled) {
            ContextCompat.startForegroundService(this, Intent(this, AegisAgentService::class.java))
        }
    }

    override fun onResume() {
        super.onResume()
        val filter = IntentFilter(AegisAgentService.BROADCAST_STATUS)
        if (Build.VERSION.SDK_INT >= 33) {
            registerReceiver(statusReceiver, filter, RECEIVER_NOT_EXPORTED)
        } else {
            registerReceiver(statusReceiver, filter)
        }
        refreshStatus()
    }

    override fun onPause() {
        super.onPause()
        try { unregisterReceiver(statusReceiver) } catch (_: Exception) {}
    }

    private fun buildUI() {
        val scroll = ScrollView(this).apply { setBackgroundColor(0xFF020617.toInt()) }
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(44, 56, 44, 56)
        }
        scroll.addView(root)

        root.addView(TextView(this).apply {
            text = "TSL Aegis — Device Security Client"
            textSize = 22f
            setTextColor(0xFF38BDF8.toInt())
        })
        root.addView(TextView(this).apply {
            text = "Thehackitect Solutions Limited • https://tslweb.site"
            textSize = 12f
            setTextColor(0xFF94A3B8.toInt())
            setPadding(0, 4, 0, 28)
        })

        // Status Card
        statusView = TextView(this).apply {
            textSize = 13f
            setTextColor(0xFFE2E8F0.toInt())
            setBackgroundColor(0xFF0F172A.toInt())
            setPadding(32, 28, 32, 28)
        }
        root.addView(statusView)

        // Incoming Remote Assistance Consent Banner (visible only when requested)
        consentBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(0xFF1E293B.toInt())
            setPadding(32, 24, 32, 24)
            visibility = LinearLayout.GONE
        }
        consentText = TextView(this).apply {
            textSize = 13f
            setTextColor(0xFFFDE047.toInt())
        }
        consentBox.addView(consentText)
        val consentBtns = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, 16, 0, 0) }
        consentBtns.addView(Button(this).apply {
            text = "Approve & Share"
            setOnClickListener { approvePendingSession() }
        })
        consentBtns.addView(Button(this).apply {
            text = "Deny"
            setOnClickListener {
                AegisAgentService.pendingSessionId?.let { sendDecision(it, false) }
                refreshStatus()
            }
        })
        consentBox.addView(consentBtns)
        root.addView(consentBox)

        // Enrollment Form
        root.addView(sectionHeader("Server Enrollment"))
        serverInput = EditText(this).apply {
            hint = "Server URL (e.g. https://aegis.yourdomain.com)"
            setText(prefs.serverUrl)
            setTextColor(0xFFFFFFFF.toInt())
            setHintTextColor(0xFF64748B.toInt())
        }
        tokenInput = EditText(this).apply {
            hint = "Enrollment Token (AEGIS-XXXX-XXXX-XXXX)"
            setTextColor(0xFFFFFFFF.toInt())
            setHintTextColor(0xFF64748B.toInt())
        }
        nameInput = EditText(this).apply {
            hint = "Device Label"
            setText(prefs.deviceName)
            setTextColor(0xFFFFFFFF.toInt())
            setHintTextColor(0xFF64748B.toInt())
        }
        root.addView(serverInput)
        root.addView(tokenInput)
        root.addView(nameInput)

        root.addView(Button(this).apply {
            text = "Enroll Device & Start Protection"
            setOnClickListener { enrollDevice() }
        })

        // Transparency & Consent Toggles
        root.addView(sectionHeader("Permissions & Transparent Controls"))
        root.addView(Switch(this).apply {
            text = "Allow Authorized Location & Geofencing"
            setTextColor(0xFFE2E8F0.toInt())
            isChecked = prefs.locationEnabled
            setOnCheckedChangeListener { _, checked -> prefs.locationEnabled = checked }
        })
        root.addView(Switch(this).apply {
            text = "Authorize Audited Root (su) Diagnostics"
            setTextColor(0xFFFCD34D.toInt())
            isChecked = prefs.rootShellAuthorized
            setOnCheckedChangeListener { _, checked ->
                prefs.rootShellAuthorized = checked
                if (checked) {
                    scope.launch(Dispatchers.IO) {
                        val st = RootInspector.detectRootStatus()
                        withContext(Dispatchers.Main) {
                            Toast.makeText(this@MainActivity, "Root status: $st", Toast.LENGTH_SHORT).show()
                            refreshStatus()
                        }
                    }
                }
            }
        })

        root.addView(Button(this).apply {
            text = "Request Runtime Permissions (Location / Notifications)"
            setOnClickListener {
                val perms = mutableListOf(
                    Manifest.permission.ACCESS_FINE_LOCATION,
                    Manifest.permission.ACCESS_COARSE_LOCATION,
                    Manifest.permission.CAMERA,
                    Manifest.permission.RECORD_AUDIO
                )
                if (Build.VERSION.SDK_INT >= 33) perms.add(Manifest.permission.POST_NOTIFICATIONS)
                permLauncher.launch(perms.toTypedArray())
            }
        })

        root.addView(Button(this).apply {
            text = "Enable Device Admin (Remote Lock)"
            setOnClickListener {
                val i = Intent(DevicePolicyManager.ACTION_ADD_DEVICE_ADMIN).apply {
                    putExtra(DevicePolicyManager.EXTRA_DEVICE_ADMIN, AegisDeviceAdminReceiver.componentName(this@MainActivity))
                    putExtra(DevicePolicyManager.EXTRA_ADD_EXPLANATION, "Enables owner-authorized remote lock and anti-tamper policies.")
                }
                startActivity(i)
            }
        })

        root.addView(Button(this).apply {
            text = "Apply Device Owner Anti-Tamper Hardening"
            setOnClickListener {
                val (_, msg) = AegisDeviceAdminReceiver.applyDeviceOwnerHardening(this@MainActivity)
                AlertDialog.Builder(this@MainActivity).setTitle("Device Owner Protection").setMessage(msg).setPositiveButton("OK", null).show()
                refreshStatus()
            }
        })

        root.addView(Button(this).apply {
            text = "Stop Active Screen/Media Session"
            setOnClickListener {
                startService(Intent(this@MainActivity, AegisAgentService::class.java).setAction(AegisAgentService.ACTION_STOP_SCREEN))
                refreshStatus()
            }
        })

        root.addView(Button(this).apply {
            text = "Built-in Setup & Security Guide"
            setOnClickListener { showGuideDialog() }
        })

        root.addView(TextView(this).apply {
            text = "v1.0.0 • Apache-2.0 • Thehackitect Solutions Limited"
            textSize = 11f
            gravity = Gravity.CENTER
            setTextColor(0xFF64748B.toInt())
            setPadding(0, 32, 0, 16)
        })

        setContentView(scroll)
    }

    private fun sectionHeader(title: String): TextView = TextView(this).apply {
        text = title
        textSize = 15f
        setTextColor(0xFF7DD3FC.toInt())
        setPadding(0, 32, 0, 8)
    }

    private fun refreshStatus() {
        val rootStatus = if (RootInspector.hasSuBinary()) "su binary present" else "Standard (non-root)"
        val adminActive = AegisDeviceAdminReceiver.isAdminActive(this)
        val devOwner = AegisDeviceAdminReceiver.isDeviceOwner(this)
        val conn = if (AegisAgentService.isConnected) "ONLINE (Connected)" else if (prefs.isEnrolled) "Enrolled (Reconnecting)" else "Not Enrolled"

        statusView.text = buildString {
            appendLine("Status: $conn")
            appendLine("Device ID: ${prefs.deviceId.ifEmpty { "—" }}")
            appendLine("Model: ${Build.MANUFACTURER} ${Build.MODEL} (Android ${Build.VERSION.RELEASE})")
            appendLine("Privilege Mode: $rootStatus (Root Shell: ${if (prefs.rootShellAuthorized) "Authorized" else "Disabled"})")
            appendLine("Device Admin: ${if (adminActive) "Active" else "Not Enabled"} | Device Owner: ${if (devOwner) "PROTECTED" else "Not Provisioned"}")
            if (prefs.lostMode) appendLine("LOST MODE: ${prefs.lostMessage}")
        }.trim()

        val pSid = AegisAgentService.pendingSessionId
        val pType = AegisAgentService.pendingSessionType
        if (pSid != null && pType != null) {
            consentBox.visibility = LinearLayout.VISIBLE
            consentText.text = "Remote Assistance Request: Administrator requested an authorized ${pType.uppercase()} session. Do you consent?"
        } else {
            consentBox.visibility = LinearLayout.GONE
        }
    }

    private fun approvePendingSession() {
        val sid = AegisAgentService.pendingSessionId ?: return
        val type = AegisAgentService.pendingSessionType ?: return
        if (type == "screen") {
            val mpm = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
            screenConsentLauncher.launch(mpm.createScreenCaptureIntent())
        } else {
            sendDecision(sid, true)
            refreshStatus()
        }
    }

    private fun sendDecision(sessionId: String, accepted: Boolean) {
        val i = Intent(this, AegisAgentService::class.java).apply {
            action = AegisAgentService.ACTION_SESSION_DECISION
            putExtra("session_id", sessionId)
            putExtra("accepted", accepted)
        }
        startService(i)
    }

    private fun enrollDevice() {
        val url = serverInput.text.toString().trim().trimEnd('/')
        val token = tokenInput.text.toString().trim()
        val label = nameInput.text.toString().trim().ifEmpty { Build.MODEL }
        if (url.isEmpty() || token.isEmpty()) {
            Toast.makeText(this, "Enter both Server URL and Enrollment Token.", Toast.LENGTH_SHORT).show()
            return
        }
        scope.launch(Dispatchers.IO) {
            try {
                val payload = JSONObject().apply {
                    put("enrollment_token", token)
                    put("name", label)
                    put("platform", "android")
                    put("manufacturer", Build.MANUFACTURER)
                    put("model", Build.MODEL)
                    put("os_version", "Android ${Build.VERSION.RELEASE}")
                    put("security_patch", Build.VERSION.SECURITY_PATCH)
                    put("arch", Build.SUPPORTED_ABIS.firstOrNull() ?: "arm64-v8a")
                    put("root_status", RootInspector.detectRootStatus())
                    put("device_owner", AegisDeviceAdminReceiver.isDeviceOwner(this@MainActivity))
                    put("app_version", "1.0.0")
                }
                val req = Request.Builder()
                    .url("$url/api/v1/device/enroll")
                    .post(payload.toString().toRequestBody("application/json; charset=utf-8".toMediaType()))
                    .build()
                http.newCall(req).execute().use { resp ->
                    val raw = resp.body?.string() ?: ""
                    if (!resp.isSuccessful) {
                        withContext(Dispatchers.Main) {
                            Toast.makeText(this@MainActivity, "Enroll failed (${resp.code}): $raw", Toast.LENGTH_LONG).show()
                        }
                        return@launch
                    }
                    val res = JSONObject(raw)
                    prefs.serverUrl = url
                    prefs.deviceId = res.getString("device_id")
                    prefs.deviceSecret = res.getString("device_secret")
                    prefs.deviceName = label
                    withContext(Dispatchers.Main) {
                        ContextCompat.startForegroundService(this@MainActivity, Intent(this@MainActivity, AegisAgentService::class.java))
                        Toast.makeText(this@MainActivity, "Enrolled! Protection service active.", Toast.LENGTH_SHORT).show()
                        refreshStatus()
                    }
                }
            } catch (e: Exception) {
                withContext(Dispatchers.Main) {
                    Toast.makeText(this@MainActivity, "Connection error: ${e.message}", Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    private fun showGuideDialog() {
        val text = """
            TSL Aegis Client — Operator Guide
            Thehackitect Solutions Limited (https://tslweb.site)

            1. Enrollment:
               Generate an enrollment token in the TSL Aegis Desktop Controller or Web Portal, enter your server URL + token above, and tap Enroll.

            2. Transparent Privacy & Consent:
               - A persistent notification always displays your connection and active session status.
               - Screen streaming, camera, and audio sessions require your explicit approval on-device.

            3. Anti-Tamper Device Owner Setup:
               To block software factory resets, safe-boot bypass, and unauthorized app uninstalls, provision Device Owner via ADB (on a fresh/account-free device):
                 adb shell dpm set-device-owner site.tslweb.aegis.client/.admin.AegisDeviceAdminReceiver
               Then tap "Apply Device Owner Anti-Tamper Hardening".

            4. Realistic Security Limits:
               No Android app can permanently block physical bootloader flashing or hardware EDL/BROM intervention. Keep your device ID and recovery backups safe.
        """.trimIndent()
        AlertDialog.Builder(this).setTitle("TSL Aegis Guide").setMessage(text).setPositiveButton("Got It", null).show()
    }
}
