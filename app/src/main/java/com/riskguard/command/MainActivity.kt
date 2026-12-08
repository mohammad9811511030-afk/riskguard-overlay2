package com.riskguard.command

import android.annotation.SuppressLint
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.appcompat.app.AppCompatActivity

class MainActivity : AppCompatActivity() {

    private lateinit var webView: WebView

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        webView = WebView(this).apply {
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.allowFileAccess = true
            settings.cacheMode = WebSettings.LOAD_DEFAULT
            webViewClient = WebViewClient()
            webChromeClient = WebChromeClient()
            addJavascriptInterface(RiskGuardBridge(), "RiskGuardNative")
        }
        setContentView(webView)

        // قرار دادن فایل HTML اصلی در پوشه app/src/main/assets/index.html
        webView.loadUrl("file:///android_asset/index.html")
        handleIntentSection(intent)
    }

    override fun onNewIntent(intent: Intent?) {
        super.onNewIntent(intent)
        handleIntentSection(intent)
    }

    private fun handleIntentSection(intent: Intent?) {
        val sec = intent?.getStringExtra("open_section") ?: return
        if (sec == "pending") {
            webView.postDelayed({
                webView.evaluateJavascript("openAppToPending();", null)
            }, 400)
        }
    }

    inner class RiskGuardBridge {
        @JavascriptInterface
        fun startOverlay() {
            runOnUiThread {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M && !Settings.canDrawOverlays(this@MainActivity)) {
                    val permIntent = Intent(
                        Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                        Uri.parse("package:$packageName")
                    )
                    startActivity(permIntent)
                    return@runOnUiThread
                }
                val svc = Intent(this@MainActivity, FloatingOverlayService::class.java)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    startForegroundService(svc)
                } else {
                    startService(svc)
                }
            }
        }

        @JavascriptInterface
        fun stopOverlay() {
            runOnUiThread {
                stopService(Intent(this@MainActivity, FloatingOverlayService::class.java))
            }
        }

        @JavascriptInterface
        fun updateOverlayState(stateJson: String) {
            getSharedPreferences("rg_overlay_prefs", MODE_PRIVATE)
                .edit()
                .putString("last_state_json", stateJson)
                .apply()

            val svc = Intent(this@MainActivity, FloatingOverlayService::class.java).apply {
                putExtra("state_json", stateJson)
            }
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    startForegroundService(svc)
                } else {
                    startService(svc)
                }
            } catch (_: Exception) {
            }
        }

        @JavascriptInterface
        fun openMainApp() {
            runOnUiThread {
                val i = Intent(this@MainActivity, MainActivity::class.java).apply {
                    addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                }
                startActivity(i)
            }
        }
    }
}
