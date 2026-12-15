package site.tslweb.aegis.admin

import android.Manifest
import android.annotation.SuppressLint
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.text.InputType
import android.util.Base64
import android.view.Gravity
import android.view.View
import android.webkit.GeolocationPermissions
import android.webkit.PermissionRequest
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.*
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import kotlinx.coroutines.*
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.concurrent.TimeUnit
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec

/**
 * TSL Aegis Mobile Administration App v1.5.0 (Thehackitect Solutions Limited — https://tslweb.site).
 * Includes:
 *  - Internal Owner Password Lock & Verified Profile with SMTP OTP password reset & View-Password toggles
 *  - Internal GitHub Releases / Server Proxy Update Checker & Signed In-Place Self-Updater
 *  - Full Fleet Console WebView (Dynamic DPM, Root Hardening, Google Satellite + Proximity GPS, Live Multimedia)
 */
class AdminMainActivity : AppCompatActivity() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val http = OkHttpClient.Builder()
        .connectTimeout(12, TimeUnit.SECONDS)
        .readTimeout(120, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()
    private val jsonMedia = "application/json; charset=utf-8".toMediaType()

    private lateinit var prefs: android.content.SharedPreferences
    private lateinit var setupContainer: ScrollView
    private lateinit var portalContainer: LinearLayout
    private lateinit var lockOverlay: ScrollView
    private lateinit var serverUrlInput: EditText
    private lateinit var statusText: TextView
    private lateinit var progressBar: ProgressBar
    private lateinit var webView: WebView
    private var pendingGeoCallback: GeolocationPermissions.Callback? = null
    private var pendingGeoOrigin: String? = null
    private var lockGateMode = "unlock" // setup | verify_email | unlock | reset_req | reset_confirm

    private val locationPermLauncher = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { res ->
        val granted = res.values.any { it }
        pendingGeoCallback?.invoke(pendingGeoOrigin, granted, false)
        pendingGeoCallback = null
        pendingGeoOrigin = null
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    private fun pillBg(fillHex: String, strokeHex: String = "#334155", radiusDp: Int = 10): GradientDrawable {
        return GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(radiusDp).toFloat()
            setColor(Color.parseColor(fillHex))
            setStroke(dp(1), Color.parseColor(strokeHex))
        }
    }

    private fun makeBtn(label: String, bgHex: String, onClick: () -> Unit): TextView {
        return TextView(this).apply {
            text = label
            textSize = 12f
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            background = pillBg(bgHex, "#38BDF8", 10)
            setPadding(dp(12), dp(9), dp(12), dp(9))
            setOnClickListener {
                alpha = 0.65f
                animate().alpha(1f).setDuration(150).start()
                onClick()
            }
        }
    }

    private fun makePasswordRow(hintText: String): Pair<LinearLayout, EditText> {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = pillBg("#020617", "#334155", 10)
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

    private fun pbkdf2(password: String, saltB64: String): String {
        val salt = Base64.decode(saltB64, Base64.NO_WRAP)
        val spec = PBEKeySpec(password.toCharArray(), salt, 80_000, 256)
        return Base64.encodeToString(SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded, Base64.NO_WRAP)
    }

    private fun isProfileConfigured(): Boolean =
        !prefs.getString("lock_email", "").isNullOrBlank() && !prefs.getString("lock_hash", "").isNullOrBlank()

    private fun isUnlockedRecently(): Boolean {
        if (!isProfileConfigured()) return false
        return (System.currentTimeMillis() - prefs.getLong("lock_unlock_ms", 0L)) < 90_000L
    }

    private fun saveLocalLock(email: String, name: String, password: String, verified: Boolean) {
        val salt = ByteArray(16).also { SecureRandom().nextBytes(it) }
        val saltB64 = Base64.encodeToString(salt, Base64.NO_WRAP)
        val hashB64 = pbkdf2(password, saltB64)
        prefs.edit()
            .putString("lock_email", email.trim().lowercase())
            .putString("lock_name", name.trim())
            .putString("lock_salt", saltB64)
            .putString("lock_hash", hashB64)
            .putBoolean("lock_verified", verified)
            .putLong("lock_unlock_ms", System.currentTimeMillis())
            .apply()
    }

    private fun verifyLocalLock(password: String): Boolean {
        val salt = prefs.getString("lock_salt", "") ?: ""
        val hash = prefs.getString("lock_hash", "") ?: ""
        if (salt.isEmpty() || hash.isEmpty()) return false
        return pbkdf2(password, salt) == hash
    }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = getSharedPreferences("tsl_aegis_admin_prefs", Context.MODE_PRIVATE)

        val root = FrameLayout(this).apply { setBackgroundColor(Color.parseColor("#020617")) }

        // 1. Server Selector & Self-Updater View
        setupContainer = ScrollView(this)
        val setupCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(42), dp(20), dp(24))
        }
        setupCol.addView(TextView(this).apply {
            text = "TSL AEGIS // MOBILE COMMAND"
            textSize = 20f
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
            setTextColor(Color.parseColor("#38BDF8"))
        })
        setupCol.addView(TextView(this).apply {
            text = "v${BuildConfig.VERSION_NAME} • Thehackitect Solutions Limited • https://tslweb.site"
            textSize = 11.5f
            setTextColor(Color.parseColor("#94A3B8"))
            setPadding(0, dp(4), 0, dp(20))
        })

        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = pillBg("#0B1221", "#1E293B", 14)
            setPadding(dp(16), dp(16), dp(16), dp(16))
        }
        serverUrlInput = EditText(this).apply {
            hint = "Self-Hosted Server URL (https://aegis.tslweb.site)"
            setText(prefs.getString("server_url", "https://aegis.tslweb.site"))
            setTextColor(Color.WHITE)
            setHintTextColor(Color.parseColor("#64748B"))
        }
        card.addView(serverUrlInput)

        statusText = TextView(this).apply {
            textSize = 12.5f
            setTextColor(Color.parseColor("#CBD5E1"))
            setPadding(0, dp(10), 0, dp(14))
            text = "Enter your deployed TSL Aegis Server URL to connect and command your fleet."
        }
        card.addView(statusText)

        card.addView(makeBtn("VERIFY HEALTH & LAUNCH FLEET CONSOLE", "#0284C7") { probeAndOpen() }.apply {
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        })
        card.addView(makeBtn("CHECK & SELF-UPDATE FROM GITHUB (v${BuildConfig.VERSION_NAME})", "#059669") { checkAndUpdateAdminApp() }.apply {
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(10) }
        })
        card.addView(makeBtn("MANAGE OWNER APP-LOCK PROFILE", "#334155") {
            lockGateMode = "setup"
            renderLockOverlay()
            lockOverlay.visibility = View.VISIBLE
        }.apply {
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(10) }
        })
        card.addView(makeBtn("MOBILE ADMIN GUIDE", "#1E293B") {
            AlertDialog.Builder(this@AdminMainActivity)
                .setTitle("TSL Aegis Mobile Command v${BuildConfig.VERSION_NAME}")
                .setMessage(
                    "1. Protected internally with your verified Owner Profile password (recoverable via server SMTP OTP).\n" +
                    "2. Full Dynamic Device Owner DPM Engine (80+ policies + OTP-protected destructive safeguards).\n" +
                    "3. Rooted Device Power & Hardening Suite, Google Satellite/Hybrid Maps + Admin Proximity, and Live Multimedia Streaming.\n" +
                    "4. Self-updates directly from GitHub Releases without reinstalling."
                )
                .setPositiveButton("OK", null)
                .show()
        }.apply {
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(10) }
        })
        setupCol.addView(card)
        setupContainer.addView(setupCol)

        // 2. Full Management Console WebView Container
        portalContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
        }
        val topBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(Color.parseColor("#070D1C"))
            setPadding(dp(12), dp(14), dp(12), dp(10))
        }
        topBar.addView(TextView(this).apply {
            text = "AEGIS COMMAND v${BuildConfig.VERSION_NAME}"
            textSize = 12.5f
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
            setTextColor(Color.parseColor("#38BDF8"))
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        })
        topBar.addView(makeBtn("Update", "#065F46") { checkAndUpdateAdminApp() }.apply {
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { marginEnd = dp(5) }
        })
        topBar.addView(makeBtn("Lock", "#0F172A") {
            prefs.edit().putLong("lock_unlock_ms", 0L).apply()
            lockGateMode = if (isProfileConfigured()) "unlock" else "setup"
            renderLockOverlay()
            lockOverlay.visibility = View.VISIBLE
        }.apply {
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { marginEnd = dp(5) }
        })
        topBar.addView(makeBtn("Server", "#1E293B") {
            portalContainer.visibility = View.GONE
            setupContainer.visibility = View.VISIBLE
        })
        portalContainer.addView(topBar)

        progressBar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            visibility = View.GONE
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(3))
        }
        portalContainer.addView(progressBar)

        webView = WebView(this).apply {
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f)
            setBackgroundColor(Color.parseColor("#020617"))
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.setGeolocationEnabled(true)
            settings.mediaPlaybackRequiresUserGesture = false
            settings.mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
            settings.cacheMode = WebSettings.LOAD_DEFAULT
            webChromeClient = object : WebChromeClient() {
                override fun onProgressChanged(view: WebView?, newProgress: Int) {
                    progressBar.progress = newProgress
                    progressBar.visibility = if (newProgress in 1..99) View.VISIBLE else View.GONE
                }
                override fun onGeolocationPermissionsShowPrompt(origin: String?, callback: GeolocationPermissions.Callback?) {
                    val fine = ContextCompat.checkSelfPermission(this@AdminMainActivity, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
                    if (fine) {
                        callback?.invoke(origin, true, false)
                    } else {
                        pendingGeoOrigin = origin
                        pendingGeoCallback = callback
                        locationPermLauncher.launch(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION))
                    }
                }
                override fun onPermissionRequest(request: PermissionRequest?) {
                    request?.grant(request.resources)
                }
            }
            webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                    val uri = request?.url ?: return false
                    val urlStr = uri.toString()
                    if (urlStr.startsWith("https://www.google.com/maps") || urlStr.startsWith("geo:")) {
                        try {
                            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(urlStr)))
                            return true
                        } catch (_: Exception) {}
                    }
                    return false
                }
                override fun onReceivedError(view: WebView?, request: WebResourceRequest?, error: WebResourceError?) {
                    if (request?.isForMainFrame == true) {
                        statusText.text = "Unable to load console (${error?.description}). Check connection or switch server."
                    }
                }
            }
        }
        portalContainer.addView(webView)

        // 3. Full-Screen Internal App Lock Overlay
        lockOverlay = ScrollView(this).apply {
            setBackgroundColor(Color.parseColor("#020617"))
            isClickable = true
            isFocusable = true
            visibility = View.GONE
        }

        root.addView(setupContainer)
        root.addView(portalContainer)
        root.addView(lockOverlay)
        setContentView(root)

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (lockOverlay.visibility == View.VISIBLE) {
                    finish()
                } else if (portalContainer.visibility == View.VISIBLE && webView.canGoBack()) {
                    webView.goBack()
                } else {
                    finish()
                }
            }
        })

        val saved = prefs.getString("server_url", "") ?: ""
        if (saved.isNotEmpty()) {
            openPortal(saved)
        }
        enforceAppLockGate()
    }

    override fun onResume() {
        super.onResume()
        enforceAppLockGate()
    }

    private fun enforceAppLockGate() {
        if (!isProfileConfigured()) {
            lockGateMode = "setup"
            renderLockOverlay()
            lockOverlay.visibility = View.VISIBLE
        } else if (!isUnlockedRecently()) {
            lockGateMode = "unlock"
            renderLockOverlay()
            lockOverlay.visibility = View.VISIBLE
        } else {
            lockOverlay.visibility = View.GONE
        }
    }

    private fun currentServerUrl(): String =
        (prefs.getString("server_url", "") ?: "").ifBlank { serverUrlInput.text.toString() }.trim().trimEnd('/')

    private fun renderLockOverlay(statusMsg: String = "", statusOk: Boolean = true) {
        lockOverlay.removeAllViews()
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(44), dp(20), dp(28))
        }
        col.addView(TextView(this).apply {
            text = "TSL AEGIS ADMIN // SECURITY LOCK"
            textSize = 18f
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
            setTextColor(Color.parseColor("#38BDF8"))
        })
        col.addView(TextView(this).apply {
            text = when (lockGateMode) {
                "setup" -> "Create your verified Admin Owner Profile to password-lock the Mobile Admin app internally (recoverable via server SMTP OTP)."
                "verify_email" -> "Enter the 6-digit SMTP verification code sent to your email."
                "reset_req" -> "Forgot your Admin app lock password? Send a 6-digit SMTP recovery code to your verified email."
                "reset_confirm" -> "Enter the 6-digit SMTP OTP code and set a new app lock password."
                else -> "Mobile Admin console is locked. Enter your profile password to unlock."
            }
            textSize = 12f
            setTextColor(Color.parseColor("#94A3B8"))
            setPadding(0, dp(6), 0, dp(16))
        })

        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = pillBg("#0B1221", "#1E293B", 14)
            setPadding(dp(16), dp(16), dp(16), dp(16))
        }
        if (statusMsg.isNotEmpty()) {
            card.addView(TextView(this).apply {
                text = statusMsg
                textSize = 12f
                setPadding(dp(12), dp(8), dp(12), dp(8))
                background = pillBg(if (statusOk) "#052E16" else "#450A0A", if (statusOk) "#10B981" else "#EF4444", 8)
                setTextColor(Color.parseColor(if (statusOk) "#A7F3D0" else "#FECACA"))
            })
        }

        fun makeField(hintText: String, initial: String = "", inputTypeFlag: Int = InputType.TYPE_CLASS_TEXT): EditText {
            return EditText(this).apply {
                hint = hintText
                setText(initial)
                inputType = inputTypeFlag
                setTextColor(Color.WHITE)
                setHintTextColor(Color.parseColor("#64748B"))
                background = pillBg("#020617", "#334155", 10)
                setPadding(dp(12), dp(10), dp(12), dp(10))
                layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(8) }
            }
        }

        val savedEmail = prefs.getString("lock_email", "") ?: ""
        val savedName = prefs.getString("lock_name", "") ?: ""

        when (lockGateMode) {
            "setup" -> {
                val srvIn = makeField("TSL Aegis Server URL (for SMTP OTP)", currentServerUrl().ifBlank { "https://aegis.tslweb.site" }, InputType.TYPE_TEXT_VARIATION_URI)
                val nameIn = makeField("Admin Full Name", savedName)
                val emailIn = makeField("Admin Email Address", savedEmail, InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS)
                val (pwRow1, pwIn1) = makePasswordRow("Create App Lock Password (6+ chars)")
                val (pwRow2, pwIn2) = makePasswordRow("Confirm Password")
                card.addView(srvIn); card.addView(nameIn); card.addView(emailIn); card.addView(pwRow1); card.addView(pwRow2)
                card.addView(makeBtn("CREATE PROFILE & LOCK ADMIN APP", "#0284C7") {
                    val em = emailIn.text.toString().trim()
                    val nm = nameIn.text.toString().trim().ifEmpty { "TSL Admin" }
                    val p1 = pwIn1.text.toString()
                    val p2 = pwIn2.text.toString()
                    val srv = srvIn.text.toString().trim().trimEnd('/')
                    if (!em.contains("@") || p1.length < 6 || p1 != p2) {
                        renderLockOverlay("Valid email and matching password (6+ chars) required.", false)
                        return@makeBtn
                    }
                    if (srv.isNotEmpty()) prefs.edit().putString("server_url", srv).apply()
                    scope.launch(Dispatchers.IO) {
                        var needVerify = false
                        var msg = "Admin lock profile active."
                        if (srv.isNotEmpty()) {
                            try {
                                val body = JSONObject().put("email", em).put("display_name", nm).put("password", p1).put("app_type", "admin")
                                val req = Request.Builder().url("$srv/api/v1/app-lock/register").post(body.toString().toRequestBody(jsonMedia)).build()
                                http.newCall(req).execute().use { resp ->
                                    val j = runCatching { JSONObject(resp.body?.string() ?: "{}") }.getOrDefault(JSONObject())
                                    if (resp.isSuccessful) {
                                        needVerify = j.optBoolean("email_verification_required", false)
                                        msg = j.optString("message", msg)
                                    }
                                }
                            } catch (_: Exception) {}
                        }
                        saveLocalLock(em, nm, p1, !needVerify)
                        withContext(Dispatchers.Main) {
                            if (needVerify) {
                                lockGateMode = "verify_email"
                                renderLockOverlay(msg, true)
                            } else {
                                lockOverlay.visibility = View.GONE
                            }
                        }
                    }
                }.apply { layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(14) } })
            }
            "verify_email" -> {
                val otpIn = makeField("6-Digit Verification OTP", "", InputType.TYPE_CLASS_NUMBER)
                card.addView(otpIn)
                card.addView(makeBtn("VERIFY EMAIL & ENTER", "#059669") {
                    val code = otpIn.text.toString().trim()
                    val srv = currentServerUrl()
                    scope.launch(Dispatchers.IO) {
                        try {
                            val body = JSONObject().put("email", savedEmail).put("app_type", "admin").put("code", code)
                            val req = Request.Builder().url("$srv/api/v1/app-lock/verify-email").post(body.toString().toRequestBody(jsonMedia)).build()
                            http.newCall(req).execute().use { resp ->
                                val j = runCatching { JSONObject(resp.body?.string() ?: "{}") }.getOrDefault(JSONObject())
                                withContext(Dispatchers.Main) {
                                    if (resp.isSuccessful) {
                                        prefs.edit().putBoolean("lock_verified", true).putLong("lock_unlock_ms", System.currentTimeMillis()).apply()
                                        lockOverlay.visibility = View.GONE
                                    } else {
                                        renderLockOverlay(j.optString("error", "Verification failed"), false)
                                    }
                                }
                            }
                        } catch (e: Exception) {
                            withContext(Dispatchers.Main) { renderLockOverlay("Error: ${e.message}", false) }
                        }
                    }
                }.apply { layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(14) } })
                card.addView(makeBtn("Verify Later (Continue)", "#1E293B") {
                    prefs.edit().putLong("lock_unlock_ms", System.currentTimeMillis()).apply()
                    lockOverlay.visibility = View.GONE
                }.apply { layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(8) } })
            }
            "unlock" -> {
                card.addView(TextView(this).apply {
                    text = "Admin Profile: $savedEmail ${if (prefs.getBoolean("lock_verified", false)) "✓ Verified" else ""}"
                    textSize = 12f
                    setTextColor(Color.parseColor("#7DD3FC"))
                    setPadding(0, dp(8), 0, dp(4))
                })
                val (pwRow, pwIn) = makePasswordRow("Enter App Lock Password")
                card.addView(pwRow)
                card.addView(makeBtn("UNLOCK MOBILE COMMAND", "#0284C7") {
                    if (verifyLocalLock(pwIn.text.toString())) {
                        prefs.edit().putLong("lock_unlock_ms", System.currentTimeMillis()).apply()
                        lockOverlay.visibility = View.GONE
                    } else {
                        renderLockOverlay("Incorrect password. Try again or reset via SMTP OTP.", false)
                    }
                }.apply { layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(14) } })
                card.addView(makeBtn("Forgot Password? Reset via SMTP OTP", "#1E293B") {
                    lockGateMode = "reset_req"
                    renderLockOverlay()
                }.apply { layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(8) } })
            }
            "reset_req" -> {
                val emailIn = makeField("Verified Admin Profile Email", savedEmail, InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS)
                card.addView(emailIn)
                card.addView(makeBtn("SEND 6-DIGIT SMTP RECOVERY CODE", "#0284C7") {
                    val em = emailIn.text.toString().trim()
                    val srv = currentServerUrl()
                    scope.launch(Dispatchers.IO) {
                        try {
                            val body = JSONObject().put("email", em).put("app_type", "admin")
                            val req = Request.Builder().url("$srv/api/v1/app-lock/reset/request").post(body.toString().toRequestBody(jsonMedia)).build()
                            http.newCall(req).execute().use { resp ->
                                val j = runCatching { JSONObject(resp.body?.string() ?: "{}") }.getOrDefault(JSONObject())
                                withContext(Dispatchers.Main) {
                                    if (resp.isSuccessful) {
                                        lockGateMode = "reset_confirm"
                                        renderLockOverlay(j.optString("message", "6-digit code sent via SMTP."), true)
                                    } else {
                                        renderLockOverlay(j.optString("error", "SMTP reset failed"), false)
                                    }
                                }
                            }
                        } catch (e: Exception) {
                            withContext(Dispatchers.Main) { renderLockOverlay("Network error: ${e.message}", false) }
                        }
                    }
                }.apply { layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(14) } })
                card.addView(makeBtn("Back to Unlock", "#1E293B") {
                    lockGateMode = "unlock"
                    renderLockOverlay()
                }.apply { layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(8) } })
            }
            "reset_confirm" -> {
                val otpIn = makeField("6-Digit SMTP OTP Code", "", InputType.TYPE_CLASS_NUMBER)
                val (pwRow1, pwIn1) = makePasswordRow("New Password (6+ chars)")
                val (pwRow2, pwIn2) = makePasswordRow("Confirm New Password")
                card.addView(otpIn); card.addView(pwRow1); card.addView(pwRow2)
                card.addView(makeBtn("CONFIRM RESET & UNLOCK", "#059669") {
                    val code = otpIn.text.toString().trim()
                    val p1 = pwIn1.text.toString()
                    val p2 = pwIn2.text.toString()
                    if (code.length < 6 || p1.length < 6 || p1 != p2) {
                        renderLockOverlay("Enter 6-digit OTP and matching new password (6+ chars).", false)
                        return@makeBtn
                    }
                    val srv = currentServerUrl()
                    scope.launch(Dispatchers.IO) {
                        try {
                            val body = JSONObject().put("email", savedEmail).put("app_type", "admin").put("code", code).put("new_password", p1)
                            val req = Request.Builder().url("$srv/api/v1/app-lock/reset/confirm").post(body.toString().toRequestBody(jsonMedia)).build()
                            http.newCall(req).execute().use { resp ->
                                val j = runCatching { JSONObject(resp.body?.string() ?: "{}") }.getOrDefault(JSONObject())
                                withContext(Dispatchers.Main) {
                                    if (resp.isSuccessful) {
                                        saveLocalLock(savedEmail, savedName, p1, true)
                                        lockOverlay.visibility = View.GONE
                                    } else {
                                        renderLockOverlay(j.optString("error", "OTP verification failed"), false)
                                    }
                                }
                            }
                        } catch (e: Exception) {
                            withContext(Dispatchers.Main) { renderLockOverlay("Network error: ${e.message}", false) }
                        }
                    }
                }.apply { layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(14) } })
            }
        }
        col.addView(card)
        lockOverlay.addView(col)
    }

    private fun isNewerVersion(remote: String, local: String): Boolean {
        val r = remote.trim().removePrefix("v").split(".").map { it.takeWhile { c -> c.isDigit() }.toIntOrNull() ?: 0 }
        val l = local.trim().removePrefix("v").split(".").map { it.takeWhile { c -> c.isDigit() }.toIntOrNull() ?: 0 }
        for (i in 0 until maxOf(r.size, l.size)) {
            val rv = r.getOrElse(i) { 0 }; val lv = l.getOrElse(i) { 0 }
            if (rv != lv) return rv > lv
        }
        return false
    }

    private fun checkAndUpdateAdminApp() {
        Toast.makeText(this, "Checking GitHub Releases for TSL Aegis Admin...", Toast.LENGTH_SHORT).show()
        val srv = currentServerUrl()
        scope.launch(Dispatchers.IO) {
            try {
                var latestVer = BuildConfig.VERSION_NAME
                var apkUrl = ""
                var notes = ""
                // Prefer server proxy, fallback to GitHub directly
                if (srv.isNotEmpty()) {
                    try {
                        http.newCall(Request.Builder().url("$srv/api/v1/updates/latest?force=true").build()).execute().use { resp ->
                            if (resp.isSuccessful) {
                                val j = JSONObject(resp.body?.string() ?: "{}")
                                latestVer = j.optString("version", latestVer)
                                apkUrl = j.optString("admin_apk_url", "")
                                notes = j.optString("release_notes", "")
                            }
                        }
                    } catch (_: Exception) {}
                }
                if (apkUrl.isEmpty()) {
                    val req = Request.Builder().url("https://api.github.com/repos/TheHackitect/tsl-aegis/releases/latest")
                        .header("Accept", "application/vnd.github+json").header("User-Agent", "TSL-Aegis-Admin/${BuildConfig.VERSION_NAME}").build()
                    http.newCall(req).execute().use { resp ->
                        if (resp.isSuccessful) {
                            val j = JSONObject(resp.body?.string() ?: "{}")
                            latestVer = j.optString("tag_name", latestVer).removePrefix("v")
                            notes = j.optString("body", "")
                            val assets = j.optJSONArray("assets")
                            if (assets != null) {
                                for (i in 0 until assets.length()) {
                                    val a = assets.getJSONObject(i)
                                    val n = a.optString("name", "").lowercase()
                                    if (n.endsWith(".apk") && n.contains("admin")) {
                                        apkUrl = a.optString("browser_download_url", "")
                                        break
                                    }
                                }
                            }
                        }
                    }
                }
                withContext(Dispatchers.Main) {
                    if (!isNewerVersion(latestVer, BuildConfig.VERSION_NAME) || apkUrl.isEmpty()) {
                        Toast.makeText(this@AdminMainActivity, "TSL Aegis Admin is up to date (v${BuildConfig.VERSION_NAME}, latest v$latestVer).", Toast.LENGTH_LONG).show()
                    } else {
                        AlertDialog.Builder(this@AdminMainActivity)
                            .setTitle("Admin Update Available: v$latestVer")
                            .setMessage("Current: v${BuildConfig.VERSION_NAME}\nLatest: v$latestVer\n\n${notes.take(400)}")
                            .setPositiveButton("Download & Self-Update") { _, _ -> downloadAndInstallAdminApk(apkUrl) }
                            .setNegativeButton("Later", null)
                            .show()
                    }
                }
            } catch (e: Exception) {
                withContext(Dispatchers.Main) { Toast.makeText(this@AdminMainActivity, "Update check failed: ${e.message}", Toast.LENGTH_LONG).show() }
            }
        }
    }

    @Suppress("DEPRECATION")
    private fun downloadAndInstallAdminApk(url: String) {
        Toast.makeText(this, "Downloading signed TSL Aegis Admin APK...", Toast.LENGTH_SHORT).show()
        scope.launch(Dispatchers.IO) {
            try {
                val dir = File(cacheDir, "updates").apply { mkdirs() }
                val apk = File(dir, "tsl-aegis-admin-update.apk")
                http.newCall(Request.Builder().url(url).build()).execute().use { resp ->
                    if (!resp.isSuccessful) throw Exception("HTTP ${resp.code}")
                    apk.outputStream().use { out -> resp.body?.byteStream()?.copyTo(out) }
                }
                val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) PackageManager.GET_SIGNING_CERTIFICATES else PackageManager.GET_SIGNATURES
                val arc = packageManager.getPackageArchiveInfo(apk.absolutePath, flags) ?: throw Exception("Invalid APK")
                if (arc.packageName != packageName) throw Exception("Package ID mismatch")
                val cur = packageManager.getPackageInfo(packageName, flags)
                fun sigHash(pi: PackageInfo): String {
                    val b = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) pi.signingInfo?.apkContentsSigners?.firstOrNull()?.toByteArray() else pi.signatures?.firstOrNull()?.toByteArray()
                    return b?.let { MessageDigest.getInstance("SHA-256").digest(it).joinToString("") { x -> "%02x".format(x) } } ?: ""
                }
                if (sigHash(cur).isNotEmpty() && sigHash(arc).isNotEmpty() && sigHash(cur) != sigHash(arc)) {
                    apk.delete()
                    throw Exception("Signing certificate mismatch!")
                }
                val uri = FileProvider.getUriForFile(this@AdminMainActivity, "$packageName.fileprovider", apk)
                val intent = Intent(Intent.ACTION_VIEW).apply {
                    setDataAndType(uri, "application/vnd.android.package-archive")
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
                withContext(Dispatchers.Main) { startActivity(intent) }
            } catch (e: Exception) {
                withContext(Dispatchers.Main) { Toast.makeText(this@AdminMainActivity, "Self-update error: ${e.message}", Toast.LENGTH_LONG).show() }
            }
        }
    }

    private fun probeAndOpen() {
        val url = serverUrlInput.text.toString().trim().trimEnd('/')
        if (url.isEmpty()) {
            statusText.text = "Please enter a valid http:// or https:// server URL."
            return
        }
        statusText.text = "Checking $url/api/v1/health ..."
        scope.launch(Dispatchers.IO) {
            try {
                val req = Request.Builder().url("$url/api/v1/health").get().build()
                http.newCall(req).execute().use { resp ->
                    val raw = resp.body?.string() ?: ""
                    if (!resp.isSuccessful) {
                        withContext(Dispatchers.Main) { statusText.text = "Server returned HTTP ${resp.code}" }
                        return@launch
                    }
                    val j = JSONObject(raw)
                    val ver = j.optString("version", BuildConfig.VERSION_NAME)
                    val total = j.optInt("devices_total", 0)
                    val online = j.optInt("devices_online", 0)
                    prefs.edit().putString("server_url", url).apply()
                    withContext(Dispatchers.Main) {
                        statusText.text = "Connected! TSL Aegis Server v$ver ($online/$total devices online)"
                        openPortal(url)
                    }
                }
            } catch (e: Exception) {
                withContext(Dispatchers.Main) { statusText.text = "Connection failed: ${e.message}" }
            }
        }
    }

    private fun openPortal(url: String) {
        setupContainer.visibility = View.GONE
        portalContainer.visibility = View.VISIBLE
        webView.loadUrl(url)
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }
}
