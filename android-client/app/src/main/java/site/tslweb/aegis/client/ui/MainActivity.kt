package site.tslweb.aegis.client.ui

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.app.admin.DevicePolicyManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.text.InputType
import android.view.Gravity
import android.view.View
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
import site.tslweb.aegis.client.BuildConfig
import site.tslweb.aegis.client.admin.AegisDeviceAdminReceiver
import site.tslweb.aegis.client.admin.DpmPolicyEngine
import site.tslweb.aegis.client.core.AegisPrefs
import site.tslweb.aegis.client.core.AppLockManager
import site.tslweb.aegis.client.core.AppUpdater
import site.tslweb.aegis.client.core.RootInspector
import site.tslweb.aegis.client.core.TelemetryCollector
import site.tslweb.aegis.client.service.AegisAgentService
import site.tslweb.aegis.client.service.AegisRemoteControlService
import java.util.Locale

class MainActivity : AppCompatActivity() {
    private lateinit var prefs: AegisPrefs
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val http = OkHttpClient()

    private var currentTab = 0
    private var showEnrollEditor = false

    private lateinit var headerBadge: TextView
    private lateinit var feedbackBanner: TextView
    private lateinit var consentBox: LinearLayout
    private lateinit var consentText: TextView
    private lateinit var activeStreamBar: LinearLayout
    private lateinit var activeStreamText: TextView

    private val tabPages = mutableListOf<View>()
    private val navBtns = mutableListOf<TextView>()

    private lateinit var gaugeBattery: SciFiGaugeView
    private lateinit var gaugeCpu: SciFiGaugeView
    private lateinit var gaugeRam: SciFiGaugeView
    private lateinit var gaugeStorage: SciFiGaugeView
    private lateinit var pulseWave: SciFiPulseWaveView
    private lateinit var hudNetInfo: TextView
    private lateinit var hudSystemInfo: TextView

    private lateinit var controlStatusText: TextView
    private lateinit var swLocation: Switch
    private lateinit var swRoot: Switch
    private lateinit var swUnattended: Switch

    private lateinit var logsText: TextView

    private lateinit var enrolledSummaryCard: LinearLayout
    private lateinit var enrolledSummaryText: TextView
    private lateinit var enrollFormCard: LinearLayout
    private lateinit var serverInput: EditText
    private lateinit var tokenInput: EditText
    private lateinit var nameInput: EditText

    private var hudRefreshJob: Job? = null
    private var lastRefreshMs: Long = 0L
    private lateinit var lockOverlay: ScrollView
    private var lockGateMode: String = "unlock" // setup | verify_email | unlock | reset_req | reset_confirm

    private val permLauncher = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { results ->
        val granted = results.values.count { it }
        showBanner("Permissions updated: $granted/${results.size} granted.", true)
        refreshAll()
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
            safeStartService(i)
            showBanner("Authorized live screen stream started.", true)
        } else if (sid != null) {
            sendDecision(sid, false)
            showBanner("Screen assistance request denied.", false)
        }
        refreshAll()
    }

    private val statusReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            refreshAll()
        }
    }

    private fun safeStartService(intent: Intent) {
        try {
            ContextCompat.startForegroundService(this, intent)
        } catch (e: Exception) {
            showBanner("Service start notice: ${e.message}", false)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = AegisPrefs(this)
        showEnrollEditor = !prefs.isEnrolled
        buildRootUI()
        selectTab(if (prefs.isEnrolled) 0 else 3)
        refreshAll()
        if (prefs.isEnrolled) {
            safeStartService(Intent(this, AegisAgentService::class.java))
        }
    }

    override fun onResume() {
        super.onResume()
        val filter = IntentFilter(AegisAgentService.BROADCAST_STATUS)
        try {
            if (Build.VERSION.SDK_INT >= 33) {
                registerReceiver(statusReceiver, filter, RECEIVER_NOT_EXPORTED)
            } else {
                registerReceiver(statusReceiver, filter)
            }
        } catch (_: Exception) {}
        enforceAppLockGate()
        startLiveHudLoop()
        refreshAll()
    }

    override fun onPause() {
        super.onPause()
        hudRefreshJob?.cancel()
        try { unregisterReceiver(statusReceiver) } catch (_: Exception) {}
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    private fun startLiveHudLoop() {
        hudRefreshJob?.cancel()
        hudRefreshJob = scope.launch {
            while (isActive) {
                refreshAll()
                delay(1500L)
            }
        }
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    private fun cardBg(fillHex: String = "#0B1221", strokeHex: String = "#1E293B", radiusDp: Int = 14): GradientDrawable {
        return GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(radiusDp).toFloat()
            setColor(Color.parseColor(fillHex))
            setStroke(dp(1), Color.parseColor(strokeHex))
        }
    }

    private fun makeActionButton(label: String, bgHex: String, textHex: String = "#FFFFFF", onClick: () -> Unit): TextView {
        return TextView(this).apply {
            text = label
            textSize = 12.5f
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            setTextColor(Color.parseColor(textHex))
            gravity = Gravity.CENTER
            background = cardBg(bgHex, "#334155", 10)
            setPadding(dp(12), dp(12), dp(12), dp(12))
            isClickable = true
            isFocusable = true
            setOnClickListener {
                alpha = 0.65f
                animate().alpha(1f).setDuration(180).start()
                onClick()
            }
        }
    }

    private fun showBanner(msg: String, success: Boolean) {
        feedbackBanner.text = msg
        feedbackBanner.background = cardBg(
            if (success) "#052E16" else "#450A0A",
            if (success) "#10B981" else "#EF4444",
            10
        )
        feedbackBanner.setTextColor(Color.parseColor(if (success) "#A7F3D0" else "#FECACA"))
        feedbackBanner.visibility = View.VISIBLE
    }

    private fun buildRootUI() {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#020617"))
        }

        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(Color.parseColor("#070D1C"))
            setPadding(dp(16), dp(18), dp(16), dp(14))
        }
        val titleCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        titleCol.addView(TextView(this).apply {
            text = "TSL AEGIS // COMMAND NODE"
            textSize = 16f
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
            setTextColor(Color.parseColor("#38BDF8"))
        })
        titleCol.addView(TextView(this).apply {
            text = "v${BuildConfig.VERSION_NAME} • Thehackitect Solutions Limited"
            textSize = 11f
            setTextColor(Color.parseColor("#64748B"))
        })
        header.addView(titleCol)

        headerBadge = TextView(this).apply {
            text = "OFFLINE"
            textSize = 11f
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
            setPadding(dp(10), dp(5), dp(10), dp(5))
            background = cardBg("#1E293B", "#475569", 20)
            setTextColor(Color.parseColor("#CBD5E1"))
        }
        header.addView(headerBadge)
        header.addView(TextView(this).apply {
            text = "LOCK"
            textSize = 10.5f
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
            setPadding(dp(9), dp(5), dp(9), dp(5))
            background = cardBg("#0F172A", "#38BDF8", 20)
            setTextColor(Color.parseColor("#38BDF8"))
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                marginStart = dp(6)
            }
            setOnClickListener {
                AppLockManager.lockNow(this@MainActivity)
                lockGateMode = if (AppLockManager.isProfileConfigured(this@MainActivity)) "unlock" else "setup"
                renderLockOverlay()
                lockOverlay.visibility = View.VISIBLE
            }
        })
        root.addView(header)

        feedbackBanner = TextView(this).apply {
            textSize = 12f
            setPadding(dp(14), dp(10), dp(14), dp(10))
            visibility = View.GONE
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                setMargins(dp(14), dp(8), dp(14), 0)
            }
            setOnClickListener { visibility = View.GONE }
        }
        root.addView(feedbackBanner)

        activeStreamBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = cardBg("#450A0A", "#EF4444", 10)
            setPadding(dp(12), dp(10), dp(12), dp(10))
            visibility = View.GONE
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                setMargins(dp(14), dp(8), dp(14), 0)
            }
        }
        activeStreamText = TextView(this).apply {
            textSize = 12f
            setTextColor(Color.parseColor("#FCA5A5"))
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        activeStreamBar.addView(activeStreamText)
        activeStreamBar.addView(makeActionButton("STOP", "#DC2626") {
            safeStartService(Intent(this, AegisAgentService::class.java).setAction(AegisAgentService.ACTION_STOP_MEDIA))
            showBanner("Remote media stream stopped.", true)
            refreshAll()
        })
        root.addView(activeStreamBar)

        consentBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = cardBg("#1E293B", "#FACC15", 12)
            setPadding(dp(14), dp(12), dp(14), dp(12))
            visibility = View.GONE
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                setMargins(dp(14), dp(8), dp(14), 0)
            }
        }
        consentText = TextView(this).apply {
            textSize = 12.5f
            setTextColor(Color.parseColor("#FDE047"))
        }
        consentBox.addView(consentText)
        val cRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, dp(10), 0, 0) }
        cRow.addView(makeActionButton("Approve & Stream", "#0284C7") { approvePendingSession() }.apply {
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = dp(8) }
        })
        cRow.addView(makeActionButton("Deny", "#334155") {
            AegisAgentService.pendingSessionId?.let { sendDecision(it, false) }
            refreshAll()
        }.apply {
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        })
        consentBox.addView(cRow)
        root.addView(consentBox)

        val contentFrame = FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f)
        }
        tabPages.clear()
        tabPages.add(buildHudTab())
        tabPages.add(buildControlTab())
        tabPages.add(buildLogsTab())
        tabPages.add(buildServerTab())
        tabPages.forEach { contentFrame.addView(it) }
        root.addView(contentFrame)

        val bottomNav = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setBackgroundColor(Color.parseColor("#070D1C"))
            setPadding(dp(8), dp(8), dp(8), dp(12))
        }
        val tabNames = listOf("HUD", "CONTROL", "LOGS", "SERVER")
        navBtns.clear()
        tabNames.forEachIndexed { idx, title ->
            val btn = TextView(this).apply {
                text = title
                textSize = 12f
                typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
                gravity = Gravity.CENTER
                setPadding(dp(8), dp(10), dp(8), dp(10))
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                    setMargins(dp(4), 0, dp(4), 0)
                }
                setOnClickListener { selectTab(idx) }
            }
            navBtns.add(btn)
            bottomNav.addView(btn)
        }
        root.addView(bottomNav)

        lockOverlay = ScrollView(this).apply {
            setBackgroundColor(Color.parseColor("#020617"))
            isClickable = true
            isFocusable = true
            visibility = View.GONE
        }

        val outerRoot = FrameLayout(this).apply {
            addView(root, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
            addView(lockOverlay, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        }
        setContentView(outerRoot)
        enforceAppLockGate()
    }

    private fun makePasswordRow(hintText: String): Pair<LinearLayout, EditText> {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = cardBg("#020617", "#334155", 10)
            setPadding(dp(10), dp(2), dp(8), dp(2))
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(8)
            }
        }
        val input = EditText(this).apply {
            hint = hintText
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            setTextColor(Color.WHITE)
            setHintTextColor(Color.parseColor("#64748B"))
            background = null
            setPadding(dp(4), dp(10), dp(4), dp(10))
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        var shown = false
        val eyeBtn = TextView(this).apply {
            text = "SHOW"
            textSize = 10.5f
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
            setTextColor(Color.parseColor("#38BDF8"))
            setPadding(dp(8), dp(6), dp(8), dp(6))
            setOnClickListener {
                shown = !shown
                input.inputType = if (shown) {
                    InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
                } else {
                    InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
                }
                input.setSelection(input.text?.length ?: 0)
                text = if (shown) "HIDE" else "SHOW"
            }
        }
        row.addView(input)
        row.addView(eyeBtn)
        return row to input
    }

    private fun enforceAppLockGate() {
        if (!AppLockManager.isProfileConfigured(this)) {
            lockGateMode = "setup"
            renderLockOverlay()
            lockOverlay.visibility = View.VISIBLE
        } else if (!AppLockManager.isUnlockedRecently(this)) {
            lockGateMode = "unlock"
            renderLockOverlay()
            lockOverlay.visibility = View.VISIBLE
        } else {
            lockOverlay.visibility = View.GONE
        }
    }

    private fun renderLockOverlay(statusMsg: String = "", statusOk: Boolean = true) {
        lockOverlay.removeAllViews()
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(44), dp(20), dp(28))
        }
        col.addView(TextView(this).apply {
            text = "TSL AEGIS // OWNER SECURITY GATE"
            textSize = 18f
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
            setTextColor(Color.parseColor("#38BDF8"))
        })
        col.addView(TextView(this).apply {
            text = when (lockGateMode) {
                "setup" -> "Create your verified Owner Profile to password-lock TSL Aegis Client internally. Background protection continues running even when locked."
                "verify_email" -> "Enter the 6-digit verification code sent via your server's SMTP to confirm your email."
                "reset_req" -> "Forgot password? Enter your profile email to receive a 6-digit SMTP recovery OTP from your server."
                "reset_confirm" -> "Enter the 6-digit SMTP OTP code and choose a new app lock password."
                else -> "App locked. Enter your verified Owner Profile password to access device controls."
            }
            textSize = 12f
            setTextColor(Color.parseColor("#94A3B8"))
            setPadding(0, dp(6), 0, dp(16))
        })

        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = cardBg("#0B1221", "#1E293B", 14)
            setPadding(dp(16), dp(16), dp(16), dp(16))
        }

        val statusBanner = TextView(this).apply {
            textSize = 12f
            setPadding(dp(12), dp(8), dp(12), dp(8))
            visibility = if (statusMsg.isNotEmpty()) View.VISIBLE else View.GONE
            text = statusMsg
            background = cardBg(if (statusOk) "#052E16" else "#450A0A", if (statusOk) "#10B981" else "#EF4444", 8)
            setTextColor(Color.parseColor(if (statusOk) "#A7F3D0" else "#FECACA"))
        }
        card.addView(statusBanner)

        fun makeField(hintText: String, initial: String = "", inputTypeFlag: Int = InputType.TYPE_CLASS_TEXT): EditText {
            return EditText(this).apply {
                hint = hintText
                setText(initial)
                inputType = inputTypeFlag
                setTextColor(Color.WHITE)
                setHintTextColor(Color.parseColor("#64748B"))
                background = cardBg("#020617", "#334155", 10)
                setPadding(dp(12), dp(10), dp(12), dp(10))
                layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                    topMargin = dp(8)
                }
            }
        }

        val serverField = if (prefs.serverUrl.isBlank() && lockGateMode != "unlock") {
            makeField("Server URL (optional for SMTP OTP, e.g. https://aegis.tslweb.site)", "https://aegis.tslweb.site", InputType.TYPE_TEXT_VARIATION_URI).also {
                card.addView(it)
            }
        } else null

        when (lockGateMode) {
            "setup" -> {
                val nameIn = makeField("Owner Full Name", prefs.lockProfileName)
                val emailIn = makeField("Owner Email Address", prefs.lockProfileEmail, InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS)
                val (pwRow1, pwIn1) = makePasswordRow("Create Password (6+ chars)")
                val (pwRow2, pwIn2) = makePasswordRow("Confirm Password")
                card.addView(nameIn)
                card.addView(emailIn)
                card.addView(pwRow1)
                card.addView(pwRow2)
                card.addView(makeActionButton("CREATE PROFILE & LOCK APP", "#0284C7") {
                    val em = emailIn.text.toString().trim()
                    val nm = nameIn.text.toString().trim().ifEmpty { "Device Owner" }
                    val p1 = pwIn1.text.toString()
                    val p2 = pwIn2.text.toString()
                    if (!em.contains("@") || p1.length < 6) {
                        renderLockOverlay("Valid email and password (6+ characters) required.", false)
                        return@makeActionButton
                    }
                    if (p1 != p2) {
                        renderLockOverlay("Passwords do not match.", false)
                        return@makeActionButton
                    }
                    val srv = serverField?.text?.toString()?.trim() ?: prefs.serverUrl
                    scope.launch(Dispatchers.IO) {
                        val res = AppLockManager.registerProfile(this@MainActivity, srv, em, nm, p1)
                        withContext(Dispatchers.Main) {
                            if (!res.ok) {
                                renderLockOverlay(res.message, false)
                            } else if (res.emailVerificationRequired) {
                                lockGateMode = "verify_email"
                                renderLockOverlay(res.message, true)
                            } else {
                                lockOverlay.visibility = View.GONE
                                showBanner(res.message, true)
                            }
                        }
                    }
                }.apply {
                    layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(14) }
                })
            }
            "verify_email" -> {
                val otpIn = makeField("6-Digit Email Verification Code", "", InputType.TYPE_CLASS_NUMBER)
                card.addView(otpIn)
                card.addView(makeActionButton("VERIFY EMAIL & ENTER APP", "#059669") {
                    val code = otpIn.text.toString().trim()
                    scope.launch(Dispatchers.IO) {
                        val res = AppLockManager.verifyProfileEmail(this@MainActivity, prefs.serverUrl, prefs.lockProfileEmail, code)
                        withContext(Dispatchers.Main) {
                            if (res.ok) {
                                AppLockManager.markUnlocked(this@MainActivity)
                                lockOverlay.visibility = View.GONE
                                showBanner(res.message, true)
                            } else {
                                renderLockOverlay(res.message, false)
                            }
                        }
                    }
                }.apply {
                    layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(14) }
                })
                card.addView(makeActionButton("Verify Later (Continue)", "#1E293B") {
                    AppLockManager.markUnlocked(this@MainActivity)
                    lockOverlay.visibility = View.GONE
                }.apply {
                    layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(8) }
                })
            }
            "unlock" -> {
                card.addView(TextView(this).apply {
                    text = "Profile: ${prefs.lockProfileEmail} ${if (prefs.lockEmailVerified) "✓ Verified" else ""}"
                    textSize = 12f
                    setTextColor(Color.parseColor("#7DD3FC"))
                    setPadding(0, dp(8), 0, dp(4))
                })
                val (pwRow, pwIn) = makePasswordRow("Enter Owner Password")
                card.addView(pwRow)
                card.addView(makeActionButton("UNLOCK TSL AEGIS CLIENT", "#0284C7") {
                    val pw = pwIn.text.toString()
                    if (AppLockManager.verifyLocalPassword(this@MainActivity, prefs.lockProfileEmail, pw)) {
                        AppLockManager.markUnlocked(this@MainActivity)
                        lockOverlay.visibility = View.GONE
                        showBanner("Unlocked by ${prefs.lockProfileEmail}", true)
                    } else {
                        renderLockOverlay("Incorrect password. Try again or reset via SMTP OTP.", false)
                    }
                }.apply {
                    layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(14) }
                })
                card.addView(makeActionButton("Forgot Password? Reset via SMTP OTP", "#1E293B") {
                    lockGateMode = "reset_req"
                    renderLockOverlay()
                }.apply {
                    layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(8) }
                })
            }
            "reset_req" -> {
                val emailIn = makeField("Verified Profile Email", prefs.lockProfileEmail, InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS)
                card.addView(emailIn)
                card.addView(makeActionButton("SEND 6-DIGIT SMTP RECOVERY CODE", "#0284C7") {
                    val em = emailIn.text.toString().trim()
                    val srv = serverField?.text?.toString()?.trim() ?: prefs.serverUrl
                    scope.launch(Dispatchers.IO) {
                        val res = AppLockManager.requestPasswordResetOtp(this@MainActivity, srv, em)
                        withContext(Dispatchers.Main) {
                            if (res.ok) {
                                lockGateMode = "reset_confirm"
                                renderLockOverlay(res.message, true)
                            } else {
                                renderLockOverlay(res.message, false)
                            }
                        }
                    }
                }.apply {
                    layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(14) }
                })
                card.addView(makeActionButton("Back to Unlock", "#1E293B") {
                    lockGateMode = "unlock"
                    renderLockOverlay()
                }.apply {
                    layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(8) }
                })
            }
            "reset_confirm" -> {
                val otpIn = makeField("6-Digit SMTP OTP Code", "", InputType.TYPE_CLASS_NUMBER)
                val (pwRow1, pwIn1) = makePasswordRow("New Password (6+ chars)")
                val (pwRow2, pwIn2) = makePasswordRow("Confirm New Password")
                card.addView(otpIn)
                card.addView(pwRow1)
                card.addView(pwRow2)
                card.addView(makeActionButton("CONFIRM RESET & UNLOCK", "#059669") {
                    val code = otpIn.text.toString().trim()
                    val p1 = pwIn1.text.toString()
                    val p2 = pwIn2.text.toString()
                    if (code.length < 6 || p1.length < 6 || p1 != p2) {
                        renderLockOverlay("Enter 6-digit OTP and matching new password (6+ chars).", false)
                        return@makeActionButton
                    }
                    val srv = serverField?.text?.toString()?.trim() ?: prefs.serverUrl
                    scope.launch(Dispatchers.IO) {
                        val res = AppLockManager.confirmPasswordReset(this@MainActivity, srv, prefs.lockProfileEmail, code, p1)
                        withContext(Dispatchers.Main) {
                            if (res.ok) {
                                lockOverlay.visibility = View.GONE
                                showBanner(res.message, true)
                            } else {
                                renderLockOverlay(res.message, false)
                            }
                        }
                    }
                }.apply {
                    layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(14) }
                })
                card.addView(makeActionButton("Back", "#1E293B") {
                    lockGateMode = "unlock"
                    renderLockOverlay()
                }.apply {
                    layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(8) }
                })
            }
        }

        col.addView(card)
        lockOverlay.addView(col)
    }

    private fun selectTab(idx: Int) {
        currentTab = idx
        tabPages.forEachIndexed { i, v -> v.visibility = if (i == idx) View.VISIBLE else View.GONE }
        navBtns.forEachIndexed { i, b ->
            if (i == idx) {
                b.background = cardBg("#0284C7", "#38BDF8", 10)
                b.setTextColor(Color.WHITE)
            } else {
                b.background = cardBg("#0F172A", "#1E293B", 10)
                b.setTextColor(Color.parseColor("#94A3B8"))
            }
        }
        refreshAll()
    }

    private fun buildHudTab(): View {
        val scroll = ScrollView(this)
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(14), dp(14), dp(20))
        }
        scroll.addView(col)

        val pulseCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = cardBg("#0B1221", "#0EA5E9", 14)
            setPadding(dp(14), dp(12), dp(14), dp(12))
        }
        pulseCard.addView(TextView(this).apply {
            text = "REAL-TIME DATA THROUGHPUT & CPU TELEMETRY"
            textSize = 10.5f
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
            setTextColor(Color.parseColor("#38BDF8"))
        })
        pulseWave = SciFiPulseWaveView(this).apply {
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(106)).apply {
                topMargin = dp(6)
            }
        }
        pulseCard.addView(pulseWave)
        col.addView(pulseCard)

        val gaugeSize = dp(148)
        val row1 = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(12)
            }
        }
        gaugeBattery = SciFiGaugeView(this).apply { layoutParams = LinearLayout.LayoutParams(0, gaugeSize, 1f).apply { marginEnd = dp(6) }; background = cardBg() }
        gaugeCpu = SciFiGaugeView(this).apply { layoutParams = LinearLayout.LayoutParams(0, gaugeSize, 1f).apply { marginStart = dp(6) }; background = cardBg() }
        row1.addView(gaugeBattery)
        row1.addView(gaugeCpu)
        col.addView(row1)

        val row2 = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(10)
            }
        }
        gaugeRam = SciFiGaugeView(this).apply { layoutParams = LinearLayout.LayoutParams(0, gaugeSize, 1f).apply { marginEnd = dp(6) }; background = cardBg() }
        gaugeStorage = SciFiGaugeView(this).apply { layoutParams = LinearLayout.LayoutParams(0, gaugeSize, 1f).apply { marginStart = dp(6) }; background = cardBg() }
        row2.addView(gaugeRam)
        row2.addView(gaugeStorage)
        col.addView(row2)

        val netCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = cardBg()
            setPadding(dp(14), dp(12), dp(14), dp(12))
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(12) }
        }
        netCard.addView(TextView(this).apply {
            text = "RADIO // DATA TRAFFIC // GPS"
            textSize = 11f
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
            setTextColor(Color.parseColor("#22D3EE"))
        })
        hudNetInfo = TextView(this).apply {
            textSize = 11.5f
            typeface = Typeface.MONOSPACE
            setTextColor(Color.parseColor("#E2E8F0"))
            setPadding(0, dp(6), 0, 0)
        }
        netCard.addView(hudNetInfo)
        col.addView(netCard)

        val sysCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = cardBg()
            setPadding(dp(14), dp(12), dp(14), dp(12))
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(10) }
        }
        sysCard.addView(TextView(this).apply {
            text = "PRIVILEGE // SECURITY MATRIX"
            textSize = 11f
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
            setTextColor(Color.parseColor("#A78BFA"))
        })
        hudSystemInfo = TextView(this).apply {
            textSize = 11.5f
            typeface = Typeface.MONOSPACE
            setTextColor(Color.parseColor("#CBD5E1"))
            setPadding(0, dp(6), 0, 0)
        }
        sysCard.addView(hudSystemInfo)
        col.addView(sysCard)

        val actRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(12) }
        }
        actRow.addView(makeActionButton("SYNC TELEMETRY", "#0284C7") {
            safeStartService(Intent(this, AegisAgentService::class.java).setAction(AegisAgentService.ACTION_SYNC_NOW))
            showBanner("Instant telemetry & location sync triggered.", true)
        }.apply { layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = dp(6) } })
        actRow.addView(makeActionButton("FORCE GPS FIX", "#059669") {
            safeStartService(Intent(this, AegisAgentService::class.java).setAction(AegisAgentService.ACTION_FORCE_LOCATE))
            showBanner("Enabling location & acquiring fresh GPS fix...", true)
        }.apply { layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = dp(6) } })
        col.addView(actRow)

        return scroll
    }

    private fun buildControlTab(): View {
        val scroll = ScrollView(this)
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(14), dp(14), dp(24))
        }
        scroll.addView(col)

        val statusCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = cardBg("#0B1221", "#334155")
            setPadding(dp(14), dp(12), dp(14), dp(12))
        }
        controlStatusText = TextView(this).apply {
            textSize = 12f
            typeface = Typeface.MONOSPACE
            setTextColor(Color.parseColor("#E2E8F0"))
        }
        statusCard.addView(controlStatusText)
        col.addView(statusCard)

        val switchCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = cardBg("#0B1221", "#0EA5E9", 14)
            setPadding(dp(14), dp(12), dp(14), dp(12))
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(12) }
        }
        switchCard.addView(TextView(this).apply {
            text = "STANDARD CONTROLS (ALL PHONES — ROOTED & UNROOTED)"
            textSize = 11f
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
            setTextColor(Color.parseColor("#38BDF8"))
            setPadding(0, 0, 0, dp(8))
        })

        swUnattended = Switch(this).apply {
            text = "Unattended Owner Access (Instant Cam / Audio / Control)"
            setTextColor(Color.parseColor("#67E8F9"))
            isChecked = prefs.unattendedOwnerAccess
            setPadding(0, dp(6), 0, dp(6))
            setOnCheckedChangeListener { _, checked ->
                prefs.unattendedOwnerAccess = checked
                showBanner(
                    if (checked) "Unattended Owner Access ENABLED."
                    else "Unattended Owner Access disabled (requires on-device approval).",
                    true
                )
                refreshAll(force = true)
            }
        }
        swLocation = Switch(this).apply {
            text = "Enable Continuous Location & Geofencing"
            setTextColor(Color.parseColor("#E2E8F0"))
            isChecked = prefs.locationEnabled
            setPadding(0, dp(6), 0, dp(6))
            setOnCheckedChangeListener { _, checked ->
                prefs.locationEnabled = checked
                showBanner(if (checked) "Location tracking enabled." else "Location tracking paused.", true)
                refreshAll(force = true)
            }
        }
        switchCard.addView(swUnattended)
        switchCard.addView(swLocation)
        col.addView(switchCard)

        fun addControlBtn(parent: LinearLayout, label: String, bgHex: String, onClick: () -> Unit) {
            parent.addView(makeActionButton(label, bgHex, onClick = onClick).apply {
                layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                    topMargin = dp(8)
                }
            })
        }

        addControlBtn(switchCard, "Grant Standard Permissions (SMS/Calls/Contacts/GPS/Cam/Mic)", "#0284C7") {
            scope.launch(Dispatchers.IO) {
                val (ok, msg) = AegisDeviceAdminReceiver.grantAllPermissions(this@MainActivity, allowRootFallback = prefs.rootShellAuthorized)
                withContext(Dispatchers.Main) {
                    if (ok) {
                        showBanner(msg, true)
                    } else {
                        val perms = mutableListOf(
                            Manifest.permission.ACCESS_FINE_LOCATION,
                            Manifest.permission.ACCESS_COARSE_LOCATION,
                            Manifest.permission.CAMERA,
                            Manifest.permission.RECORD_AUDIO,
                            Manifest.permission.READ_PHONE_STATE,
                            Manifest.permission.READ_SMS,
                            Manifest.permission.SEND_SMS,
                            Manifest.permission.READ_CALL_LOG,
                            Manifest.permission.CALL_PHONE,
                            Manifest.permission.READ_CONTACTS
                        )
                        if (Build.VERSION.SDK_INT >= 33) perms.add(Manifest.permission.POST_NOTIFICATIONS)
                        permLauncher.launch(perms.toTypedArray())
                    }
                    refreshAll(force = true)
                }
            }
        }
        addControlBtn(switchCard, "Enable Unrooted Remote Tap/Nav (Accessibility Settings)", "#4F46E5") {
            try {
                startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
                showBanner("Enable 'TSL Aegis Remote Navigation' in Accessibility for unrooted remote tap/Back/Home.", true)
            } catch (e: Exception) {
                showBanner("Open Settings -> Accessibility manually: ${e.message}", false)
            }
        }
        addControlBtn(switchCard, "Grant App Usage Access (Screen Time Analytics)", "#1E293B") {
            try { startActivity(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS)) } catch (_: Exception) {}
        }
        addControlBtn(switchCard, "Check & Self-Update from GitHub Releases (v${BuildConfig.VERSION_NAME})", "#0EA5E9") {
            showBanner("Checking GitHub Releases for newer TSL Aegis Client...", true)
            scope.launch(Dispatchers.IO) {
                val res = AppUpdater.checkLatestUpdate(this@MainActivity)
                withContext(Dispatchers.Main) {
                    if (res.isFailure) {
                        showBanner("Update check failed: ${res.exceptionOrNull()?.message}", false)
                        return@withContext
                    }
                    val info = res.getOrThrow()
                    if (!info.updateAvailable) {
                        showBanner("You are up to date! Installed: v${info.currentVersion}, Latest: v${info.latestVersion}", true)
                    } else {
                        AlertDialog.Builder(this@MainActivity)
                            .setTitle("Update Available: v${info.latestVersion}")
                            .setMessage("Current: v${info.currentVersion}\nLatest: ${info.tagName} (${info.apkSizeBytes / 1024} KB)\n\nUpdate in-place now without removing Device Owner or accounts?")
                            .setPositiveButton("Self-Update Now") { _, _ ->
                                showBanner("Downloading & verifying ${info.tagName}...", true)
                                scope.launch(Dispatchers.IO) {
                                    val (ok, msg) = AppUpdater.downloadAndSelfUpdate(this@MainActivity, info.apkUrl)
                                    withContext(Dispatchers.Main) { showBanner(msg, ok) }
                                }
                            }
                            .setNegativeButton("Later", null)
                            .show()
                    }
                }
            }
        }
        addControlBtn(switchCard, "Update Owner App-Lock Profile / Change Password", "#334155") {
            lockGateMode = "setup"
            renderLockOverlay()
            lockOverlay.visibility = View.VISIBLE
        }
        addControlBtn(switchCard, "Enable Device Admin (Remote Lock)", "#1E293B") {
            val i = Intent(DevicePolicyManager.ACTION_ADD_DEVICE_ADMIN).apply {
                putExtra(DevicePolicyManager.EXTRA_DEVICE_ADMIN, AegisDeviceAdminReceiver.componentName(this@MainActivity))
                putExtra(DevicePolicyManager.EXTRA_ADD_EXPLANATION, "Enables owner-authorized remote lock and anti-tamper policies.")
            }
            startActivity(i)
        }

        // Enterprise Device Owner Card
        val doCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = cardBg("#0B1221", "#10B981", 14)
            setPadding(dp(14), dp(12), dp(14), dp(12))
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(12) }
        }
        doCard.addView(TextView(this).apply {
            text = "ENTERPRISE DEVICE OWNER MDM (ALL PHONES — NO ROOT NEEDED)"
            textSize = 11f
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
            setTextColor(Color.parseColor("#10B981"))
            setPadding(0, 0, 0, dp(4))
        })
        addControlBtn(doCard, "Activate Maximum Anti-Theft Fortress (All Locks + Logging)", "#047857") {
            val (ok, msg) = DpmPolicyEngine.executeMethod(this, "applyAntiTheftFortress", JSONObject())
            showBanner(msg, ok)
            refreshAll(force = true)
        }
        addControlBtn(doCard, "Apply Device Owner Hardening + Lock Location & Airplane", "#059669") {
            val (ok, msg) = AegisDeviceAdminReceiver.applyDeviceOwnerHardening(this)
            showBanner(msg, ok)
            refreshAll(force = true)
        }
        addControlBtn(doCard, "Release Device Owner (Safe Uninstall / Migration)", "#7F1D1D") {
            confirmReleaseDeviceOwner()
        }
        col.addView(doCard)

        // Root-Only Privileges Card (cleanly separated from standard unrooted features!)
        val hasRootBin = RootInspector.hasSuBinary()
        val rootCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = cardBg("#0B1221", if (hasRootBin) "#F59E0B" else "#334155", 14)
            setPadding(dp(14), dp(12), dp(14), dp(12))
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(12) }
        }
        rootCard.addView(TextView(this).apply {
            text = if (hasRootBin) "ROOT-ENHANCED PRIVILEGES (ROOTED DEVICE DETECTED)" else "ROOT-ENHANCED PRIVILEGES (UNROOTED DEVICE — INACTIVE)"
            textSize = 11f
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
            setTextColor(Color.parseColor(if (hasRootBin) "#F59E0B" else "#64748B"))
            setPadding(0, 0, 0, dp(6))
        })
        swRoot = Switch(this).apply {
            text = if (hasRootBin) "Persistent Root (su) Shell & Unattended Framebuffer Stream" else "Root binary not present (standard unrooted mode active)"
            setTextColor(Color.parseColor(if (hasRootBin) "#FCD34D" else "#64748B"))
            isEnabled = hasRootBin
            isChecked = hasRootBin && prefs.rootShellAuthorized
            setPadding(0, dp(4), 0, dp(6))
            setOnCheckedChangeListener { _, checked ->
                prefs.rootShellAuthorized = checked
                if (checked) {
                    requestMagiskRootProbe()
                } else {
                    RootInspector.clearCache()
                    showBanner("Persistent root shell closed and disabled.", true)
                    refreshAll(force = true)
                }
            }
        }
        rootCard.addView(swRoot)
        if (hasRootBin) {
            addControlBtn(rootCard, "Request / Verify Magisk Superuser Root Grant (Once)", "#B45309") {
                prefs.rootShellAuthorized = true
                swRoot.isChecked = true
                requestMagiskRootProbe()
            }
            addControlBtn(rootCard, "Exempt From Battery Optimization (24/7 Doze Whitelist)", "#1E293B") {
                scope.launch(Dispatchers.IO) {
                    val (ok, msg) = AegisDeviceAdminReceiver.whitelistBatteryOptimization(this@MainActivity)
                    withContext(Dispatchers.Main) {
                        showBanner(msg, ok)
                        refreshAll(force = true)
                    }
                }
            }
        }
        col.addView(rootCard)

        return scroll
    }

    private fun requestMagiskRootProbe() {
        showBanner("Requesting root verification via su (approve Magisk popup if shown)...", true)
        scope.launch(Dispatchers.IO) {
            val st = RootInspector.detectRootStatus(allowSuProbe = true, forceRefresh = true)
            withContext(Dispatchers.Main) {
                if (st == "rooted") {
                    showBanner("Root GRANTED (uid=0) and cached! Screen streaming & ADB root shell ready.", true)
                } else {
                    showBanner("Root status: $st — open Magisk Manager -> Superuser and enable TSL Aegis Client.", false)
                }
                refreshAll()
            }
        }
    }

    private fun buildLogsTab(): View {
        val wrap = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(14), dp(14), dp(14))
        }
        val bar = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        bar.addView(TextView(this).apply {
            text = "LIVE AGENT TELEMETRY & COMMAND LOG"
            textSize = 11f
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
            setTextColor(Color.parseColor("#38BDF8"))
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        })
        bar.addView(makeActionButton("CLEAR", "#1E293B") {
            AegisAgentService.clearLogs()
            refreshAll()
        })
        wrap.addView(bar)

        val scroll = ScrollView(this).apply {
            background = cardBg("#030712", "#1E293B", 12)
            setPadding(dp(12), dp(12), dp(12), dp(12))
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f).apply { topMargin = dp(10) }
        }
        logsText = TextView(this).apply {
            textSize = 11.5f
            typeface = Typeface.MONOSPACE
            setTextColor(Color.parseColor("#34D399"))
        }
        scroll.addView(logsText)
        wrap.addView(scroll)
        return wrap
    }

    private fun buildServerTab(): View {
        val scroll = ScrollView(this)
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(14), dp(14), dp(24))
        }
        scroll.addView(col)

        enrolledSummaryCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = cardBg("#0B1221", "#10B981", 14)
            setPadding(dp(16), dp(14), dp(16), dp(14))
        }
        enrolledSummaryCard.addView(TextView(this).apply {
            text = "ENROLLED FLEET SERVER"
            textSize = 11f
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
            setTextColor(Color.parseColor("#10B981"))
        })
        enrolledSummaryText = TextView(this).apply {
            textSize = 12.5f
            typeface = Typeface.MONOSPACE
            setTextColor(Color.parseColor("#E2E8F0"))
            setPadding(0, dp(8), 0, dp(12))
        }
        enrolledSummaryCard.addView(enrolledSummaryText)

        val btnRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        btnRow.addView(makeActionButton("RECONNECT WS", "#0284C7") {
            safeStartService(Intent(this, AegisAgentService::class.java).setAction(AegisAgentService.ACTION_RECONNECT_WS))
            showBanner("Reconnecting WebSocket uplink...", true)
        }.apply { layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = dp(6) } })
        btnRow.addView(makeActionButton("SWITCH SERVER", "#334155") {
            showEnrollEditor = !showEnrollEditor
            refreshAll()
        }.apply { layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = dp(6) } })
        enrolledSummaryCard.addView(btnRow)

        enrolledSummaryCard.addView(makeActionButton("UNENROLL THIS DEVICE", "#7F1D1D") {
            AlertDialog.Builder(this)
                .setTitle("Unenroll Device?")
                .setMessage("This removes local server credentials from this device. You can re-enroll anytime with a new token.")
                .setPositiveButton("Unenroll") { _, _ ->
                    prefs.clearEnrollment()
                    showEnrollEditor = true
                    showBanner("Device unenrolled locally.", true)
                    refreshAll()
                }
                .setNegativeButton("Cancel", null)
                .show()
        }.apply {
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(8) }
        })
        col.addView(enrolledSummaryCard)

        enrollFormCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = cardBg("#0B1221", "#38BDF8", 14)
            setPadding(dp(16), dp(14), dp(16), dp(14))
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(12) }
        }
        enrollFormCard.addView(TextView(this).apply {
            text = "SERVER ENROLLMENT"
            textSize = 12f
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
            setTextColor(Color.parseColor("#38BDF8"))
            setPadding(0, 0, 0, dp(8))
        })
        serverInput = EditText(this).apply {
            hint = "Server URL (e.g. https://aegis.tslweb.site)"
            setText(prefs.serverUrl)
            setTextColor(Color.WHITE)
            setHintTextColor(Color.parseColor("#64748B"))
        }
        tokenInput = EditText(this).apply {
            hint = "Enrollment Token (AEGIS-XXXX-XXXX-XXXX)"
            setTextColor(Color.WHITE)
            setHintTextColor(Color.parseColor("#64748B"))
        }
        nameInput = EditText(this).apply {
            hint = "Device Label"
            setText(prefs.deviceName)
            setTextColor(Color.WHITE)
            setHintTextColor(Color.parseColor("#64748B"))
        }
        enrollFormCard.addView(serverInput)
        enrollFormCard.addView(tokenInput)
        enrollFormCard.addView(nameInput)
        enrollFormCard.addView(makeActionButton("ENROLL & ACTIVATE PROTECTION", "#059669") {
            enrollDevice()
        }.apply {
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(12) }
        })
        col.addView(enrollFormCard)

        return scroll
    }

    private fun refreshAll(force: Boolean = false) {
        val now = System.currentTimeMillis()
        if (!force && now - lastRefreshMs < 800L) return
        lastRefreshMs = now
        val snap = TelemetryCollector.snapshot(this)
        val online = AegisAgentService.isConnected
        pulseWave.pushSample(online, snap.netRxKbps, snap.netTxKbps, snap.cpuPct)

        headerBadge.text = if (online) "● ONLINE" else if (prefs.isEnrolled) "◌ LINKING" else "○ STANDBY"
        headerBadge.background = cardBg(
            if (online) "#052E16" else "#1E293B",
            if (online) "#10B981" else "#64748B",
            20
        )
        headerBadge.setTextColor(Color.parseColor(if (online) "#34D399" else "#CBD5E1"))

        val activeType = AegisAgentService.activeSessionType
        if (AegisAgentService.activeSessionId != null && activeType != null) {
            activeStreamBar.visibility = View.VISIBLE
            activeStreamText.text = "LIVE STREAM ACTIVE: ${activeType.uppercase()}"
        } else {
            activeStreamBar.visibility = View.GONE
        }

        val pSid = AegisAgentService.pendingSessionId
        val pType = AegisAgentService.pendingSessionType
        if (pSid != null && pType != null) {
            consentBox.visibility = View.VISIBLE
            consentText.text = "Incoming ${pType.uppercase()} Remote Session Request — Approve?"
        } else {
            consentBox.visibility = View.GONE
        }

        val batColor = when {
            snap.charging -> Color.parseColor("#10B981")
            snap.batteryPct <= 20 -> Color.parseColor("#EF4444")
            else -> Color.parseColor("#34D399")
        }
        gaugeBattery.setMetric("BATTERY", snap.batteryPct.coerceAtLeast(0).toFloat(), String.format(Locale.US, "%.1f°C %s", snap.batteryTempC, if (snap.charging) "CHG" else "BAT"), batColor)
        gaugeCpu.setMetric("CPU LOAD", snap.cpuPct.toFloat(), "${Runtime.getRuntime().availableProcessors()} CORES", Color.parseColor("#38BDF8"))
        val ramPct = if (snap.ramTotalMB > 0) (snap.ramUsedMB * 100f) / snap.ramTotalMB else 0f
        gaugeRam.setMetric("MEMORY", ramPct, "${snap.ramUsedMB}/${snap.ramTotalMB}MB", Color.parseColor("#818CF8"))
        val stPct = if (snap.storageTotalMB > 0) (snap.storageUsedMB * 100f) / snap.storageTotalMB else 0f
        gaugeStorage.setMetric("STORAGE", stPct, String.format(Locale.US, "%.1f/%.1fGB", snap.storageUsedMB / 1024f, snap.storageTotalMB / 1024f), Color.parseColor("#F59E0B"))

        hudNetInfo.text = buildString {
            appendLine("LINK   : ${snap.netType} (${snap.wifiSsid}) ${if (snap.signalDbm != 0) "${snap.signalDbm} dBm" else ""}")
            appendLine(String.format(Locale.US, "TRAFFIC: ↓ %.1f KB/s (%.1f MB) | ↑ %.1f KB/s (%.1f MB)", snap.netRxKbps, snap.netRxTotalMB, snap.netTxKbps, snap.netTxTotalMB))
            appendLine("CARRIER: ${snap.carrier} [SIM: ${snap.simState}] • DATA: ${if (snap.mobileDataEnabled) "ON" else "OFF"}")
            appendLine("GPS    : ${if (snap.gpsEnabled) "ENABLED" else "OFF"} • LAST: ${AegisAgentService.lastLocationStr}")
            append("SYNC   : Telemetry ${prefs.telemetryIntervalSec}s | Location ${prefs.locationIntervalSec}s")
        }

        hudSystemInfo.text = buildString {
            appendLine("OWNER  : ${if (snap.deviceOwner) "DEVICE OWNER ACTIVE" else if (AegisDeviceAdminReceiver.isAdminActive(this@MainActivity)) "Device Admin Only" else "Not Provisioned"}")
            appendLine("ROOT   : ${snap.rootStatus.uppercase()} (Shell: ${if (prefs.rootShellAuthorized) "AUTH" else "OFF"})")
            appendLine("CONTROL: ${if (prefs.unattendedOwnerAccess) "UNATTENDED" else "Consent"} • Accessibility: ${if (AegisRemoteControlService.instance != null) "ON" else "OFF"}")
            append("UPTIME : ${snap.uptimeSec / 3600}h ${(snap.uptimeSec % 3600) / 60}m • ADB: ${if (snap.adbEnabled) "ON" else "OFF"}")
        }

        controlStatusText.text = buildString {
            appendLine("Device Admin : ${if (AegisDeviceAdminReceiver.isAdminActive(this@MainActivity)) "ACTIVE" else "INACTIVE"}")
            appendLine("Device Owner : ${if (snap.deviceOwner) "PROTECTED (Full MDM)" else "Not Provisioned"}")
            appendLine("Root Access  : ${snap.rootStatus} (${if (prefs.rootShellAuthorized) "Authorized" else "Disabled"})")
            append("Accessibility: ${if (AegisRemoteControlService.instance != null) "ACTIVE (Unrooted Tap/Nav Ready)" else "Disabled"}")
        }

        val logs = AegisAgentService.getRecentLogs()
        logsText.text = if (logs.isEmpty()) "No activity logged yet." else logs.joinToString("\n")

        if (prefs.isEnrolled) {
            enrolledSummaryCard.visibility = View.VISIBLE
            enrollFormCard.visibility = if (showEnrollEditor) View.VISIBLE else View.GONE
            val certShort = TelemetryCollector.getSigningCertSha256(this).take(16).ifEmpty { "unknown" }
            enrolledSummaryText.text = buildString {
                appendLine("Server : ${prefs.serverUrl}")
                appendLine("Label  : ${prefs.deviceName}")
                appendLine("ID     : ${prefs.deviceId}")
                appendLine("Cert   : $certShort…")
                appendLine("Secret : Android Keystore AES-256-GCM")
                append("Link   : ${if (online) "CONNECTED (WebSocket)" else "RECONNECTING"}")
            }
        } else {
            enrolledSummaryCard.visibility = View.GONE
            enrollFormCard.visibility = View.VISIBLE
        }
    }

    private fun confirmReleaseDeviceOwner() {
        if (!AegisDeviceAdminReceiver.isDeviceOwner(this)) {
            showBanner("App is not currently provisioned as Device Owner.", false)
            return
        }
        AlertDialog.Builder(this)
            .setTitle("Release Device Owner?")
            .setMessage("Clears all toggle locks and releases Device Owner status so you can uninstall or migrate. Continue?")
            .setPositiveButton("Release") { _, _ ->
                val (ok, msg) = AegisDeviceAdminReceiver.releaseDeviceOwner(this)
                showBanner(msg, ok)
                refreshAll()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun approvePendingSession() {
        val sid = AegisAgentService.pendingSessionId ?: return
        val type = AegisAgentService.pendingSessionType ?: return
        if (type == "screen" && RootInspector.detectRootStatus(allowSuProbe = false) != "rooted") {
            val mpm = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
            screenConsentLauncher.launch(mpm.createScreenCaptureIntent())
        } else {
            sendDecision(sid, true)
            refreshAll()
        }
    }

    private fun sendDecision(sessionId: String, accepted: Boolean) {
        val i = Intent(this, AegisAgentService::class.java).apply {
            action = AegisAgentService.ACTION_SESSION_DECISION
            putExtra("session_id", sessionId)
            putExtra("accepted", accepted)
        }
        safeStartService(i)
    }

    private fun enrollDevice() {
        val url = serverInput.text.toString().trim().trimEnd('/')
        val token = tokenInput.text.toString().trim()
        val label = nameInput.text.toString().trim().ifEmpty { Build.MODEL }
        if (url.isEmpty() || token.isEmpty()) {
            showBanner("Enter both Server URL and Enrollment Token.", false)
            return
        }
        showBanner("Enrolling with $url ...", true)
        scope.launch(Dispatchers.IO) {
            try {
                val rootStatus = RootInspector.detectRootStatus(allowSuProbe = prefs.rootShellAuthorized)
                val payload = JSONObject().apply {
                    put("enrollment_token", token)
                    put("name", label)
                    put("platform", "android")
                    put("manufacturer", Build.MANUFACTURER)
                    put("model", Build.MODEL)
                    put("os_version", "Android ${Build.VERSION.RELEASE}")
                    put("security_patch", Build.VERSION.SECURITY_PATCH)
                    put("arch", Build.SUPPORTED_ABIS.firstOrNull() ?: "arm64-v8a")
                    put("root_status", rootStatus)
                    put("device_owner", AegisDeviceAdminReceiver.isDeviceOwner(this@MainActivity))
                    put("app_version", BuildConfig.VERSION_NAME)
                    put("identity_hash", TelemetryCollector.computeIdentityHash(this@MainActivity))
                }
                val req = Request.Builder()
                    .url("$url/api/v1/device/enroll")
                    .post(payload.toString().toRequestBody("application/json; charset=utf-8".toMediaType()))
                    .build()
                http.newCall(req).execute().use { resp ->
                    val raw = resp.body?.string() ?: ""
                    if (!resp.isSuccessful) {
                        withContext(Dispatchers.Main) { showBanner("Enroll failed (${resp.code}): $raw", false) }
                        return@launch
                    }
                    val res = JSONObject(raw)
                    prefs.serverUrl = url
                    prefs.deviceId = res.getString("device_id")
                    prefs.deviceSecret = res.getString("device_secret")
                    prefs.deviceName = label
                    withContext(Dispatchers.Main) {
                        showEnrollEditor = false
                        safeStartService(Intent(this@MainActivity, AegisAgentService::class.java))
                        showBanner("Enrolled successfully! Protection service active.", true)
                        selectTab(0)
                    }
                }
            } catch (e: Exception) {
                withContext(Dispatchers.Main) { showBanner("Connection error: ${e.message}", false) }
            }
        }
    }
}
