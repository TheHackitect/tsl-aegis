package site.tslweb.aegis.admin

import android.Manifest
import android.annotation.SuppressLint
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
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
import kotlinx.coroutines.*
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.util.concurrent.TimeUnit

/**
 * TSL Aegis Mobile Administration App (separate product from the embedded Device Client).
 * Provides live fleet command, Google Satellite/Hybrid maps with admin-to-device proximity GPS,
 * live screen/camera/audio streaming playback, and full remote device control.
 */
class AdminMainActivity : AppCompatActivity() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val http = OkHttpClient.Builder().connectTimeout(10, TimeUnit.SECONDS).build()

    private lateinit var prefs: android.content.SharedPreferences
    private lateinit var setupContainer: LinearLayout
    private lateinit var portalContainer: LinearLayout
    private lateinit var serverUrlInput: EditText
    private lateinit var statusText: TextView
    private lateinit var progressBar: ProgressBar
    private lateinit var webView: WebView
    private var pendingGeoCallback: GeolocationPermissions.Callback? = null
    private var pendingGeoOrigin: String? = null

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

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = getSharedPreferences("tsl_aegis_admin_prefs", Context.MODE_PRIVATE)

        val root = FrameLayout(this).apply { setBackgroundColor(Color.parseColor("#020617")) }

        // 1. Server Selector & Health Probe View
        setupContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(42), dp(20), dp(24))
        }
        setupContainer.addView(TextView(this).apply {
            text = "TSL AEGIS // MOBILE COMMAND"
            textSize = 20f
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
            setTextColor(Color.parseColor("#38BDF8"))
        })
        setupContainer.addView(TextView(this).apply {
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
        card.addView(makeBtn("MOBILE ADMIN GUIDE", "#1E293B") {
            AlertDialog.Builder(this@AdminMainActivity)
                .setTitle("TSL Aegis Mobile Command v${BuildConfig.VERSION_NAME}")
                .setMessage(
                    "1. Connect to your self-hosted TSL Aegis Server URL (HTTPS or IP:Port).\n" +
                    "2. Switch between Google Hybrid, Google Satellite, Google Roads, and OpenStreetMap.\n" +
                    "3. Enable 'My Proximity' on the map to track real-time distance & bearing from your phone to any lost device.\n" +
                    "4. Stream live screen, rear/front camera, and live audio, or run full ADB & root commands."
                )
                .setPositiveButton("OK", null)
                .show()
        }.apply {
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(10)
            }
        })
        setupContainer.addView(card)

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
            textSize = 13f
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
            setTextColor(Color.parseColor("#38BDF8"))
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        })
        topBar.addView(makeBtn("Reload", "#0F172A") { webView.reload() }.apply {
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                marginEnd = dp(6)
            }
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

                override fun onGeolocationPermissionsShowPrompt(
                    origin: String?,
                    callback: GeolocationPermissions.Callback?
                ) {
                    val fine = ContextCompat.checkSelfPermission(
                        this@AdminMainActivity,
                        Manifest.permission.ACCESS_FINE_LOCATION
                    ) == PackageManager.PERMISSION_GRANTED
                    if (fine) {
                        callback?.invoke(origin, true, false)
                    } else {
                        pendingGeoOrigin = origin
                        pendingGeoCallback = callback
                        locationPermLauncher.launch(
                            arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)
                        )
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
                    // Open external Google Maps navigation or external links in native Android app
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

        root.addView(setupContainer)
        root.addView(portalContainer)
        setContentView(root)

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (portalContainer.visibility == View.VISIBLE && webView.canGoBack()) {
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
