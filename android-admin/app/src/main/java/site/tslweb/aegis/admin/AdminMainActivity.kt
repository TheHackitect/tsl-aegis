package site.tslweb.aegis.admin

import android.annotation.SuppressLint
import android.app.AlertDialog
import android.content.Context
import android.os.Bundle
import android.view.View
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.*
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import kotlinx.coroutines.*
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import site.tslweb.aegis.admin.BuildConfig
import java.util.concurrent.TimeUnit

/**
 * TSL Aegis Mobile Administration App (separate product from the embedded Device Client).
 * Connects to any self-hosted TSL Aegis server and renders the full responsive management console.
 */
class AdminMainActivity : AppCompatActivity() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val http = OkHttpClient.Builder().connectTimeout(10, TimeUnit.SECONDS).build()

    private lateinit var prefs: android.content.SharedPreferences
    private lateinit var setupContainer: LinearLayout
    private lateinit var portalContainer: LinearLayout
    private lateinit var serverUrlInput: EditText
    private lateinit var statusText: TextView
    private lateinit var webView: WebView

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = getSharedPreferences("tsl_aegis_admin_prefs", Context.MODE_PRIVATE)

        val root = FrameLayout(this).apply { setBackgroundColor(0xFF020617.toInt()) }

        // 1. Server Selector & Health Probe View
        setupContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 84, 48, 48)
        }
        setupContainer.addView(TextView(this).apply {
            text = "TSL Aegis — Mobile Admin"
            textSize = 24f
            setTextColor(0xFF38BDF8.toInt())
        })
        setupContainer.addView(TextView(this).apply {
            text = "Thehackitect Solutions Limited • https://tslweb.site"
            textSize = 12f
            setTextColor(0xFF94A3B8.toInt())
            setPadding(0, 6, 0, 32)
        })
        serverUrlInput = EditText(this).apply {
            hint = "Self-Hosted Server URL (https://aegis.yourdomain.com)"
            setText(prefs.getString("server_url", ""))
            setTextColor(0xFFFFFFFF.toInt())
            setHintTextColor(0xFF64748B.toInt())
        }
        setupContainer.addView(serverUrlInput)

        statusText = TextView(this).apply {
            textSize = 13f
            setTextColor(0xFFCBD5E1.toInt())
            setPadding(0, 16, 0, 20)
            text = "Enter your deployed TSL Aegis Server URL to connect and manage your fleet."
        }
        setupContainer.addView(statusText)

        setupContainer.addView(Button(this).apply {
            text = "Verify Health & Open Fleet Console"
            setOnClickListener { probeAndOpen() }
        })
        setupContainer.addView(Button(this).apply {
            text = "Mobile Admin Guide"
            setOnClickListener {
                AlertDialog.Builder(this@AdminMainActivity)
                    .setTitle("TSL Aegis Mobile Admin Guide")
                    .setMessage(
                        "1. Deploy your self-hosted TSL Aegis Server using the Desktop Controller.\n" +
                        "2. Enter your server URL (HTTPS domain or IP:Port) above.\n" +
                        "3. Sign in with your administrator email, password, and OTP (if MFA is enabled).\n" +
                        "4. Monitor live telemetry, maps, geofences, remote assistance, audited shell, and security alerts on the go."
                    )
                    .setPositiveButton("OK", null)
                    .show()
            }
        })

        // 2. Full Management Console WebView Container
        portalContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
        }
        val topBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setBackgroundColor(0xFF0F172A.toInt())
            setPadding(24, 24, 24, 16)
        }
        topBar.addView(TextView(this).apply {
            text = "TSL Aegis Admin v${BuildConfig.VERSION_NAME}"
            textSize = 15f
            setTextColor(0xFF38BDF8.toInt())
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        })
        topBar.addView(Button(this).apply {
            text = "Reload"
            setOnClickListener { webView.reload() }
        })
        topBar.addView(Button(this).apply {
            text = "Switch Server"
            setOnClickListener {
                portalContainer.visibility = View.GONE
                setupContainer.visibility = View.VISIBLE
            }
        })
        portalContainer.addView(topBar)

        webView = WebView(this).apply {
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f)
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.databaseEnabled = true
            webChromeClient = WebChromeClient()
            webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean = false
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
                    val ver = j.optString("version", "1.0.0")
                    val total = j.optInt("devices_total", 0)
                    prefs.edit().putString("server_url", url).apply()
                    withContext(Dispatchers.Main) {
                        statusText.text = "Connected! TSL Aegis Server v$ver ($total devices)"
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
