package com.streetzone.deshidownloader

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.app.RecoverableSecurityException
import android.provider.MediaStore
import android.content.ClipboardManager
import android.content.Intent
import android.content.pm.PackageManager
import android.hardware.biometrics.BiometricManager
import android.hardware.biometrics.BiometricPrompt
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.CancellationSignal
import android.view.View
import android.view.ViewGroup
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import androidx.core.content.FileProvider
import java.io.File
import org.json.JSONObject

class MainActivity : Activity() {

    private lateinit var root: FrameLayout
    private lateinit var web: WebView
    private var customView: View? = null
    private var customCb: WebChromeClient.CustomViewCallback? = null
    @Volatile private var pendingUrl: String? = null
    @Volatile private var pendingBulk: String? = null
    private var pageLoaded = false

    @SuppressLint("SetJavaScriptEnabled", "JavascriptInterface")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Engine.init(this)

        root = FrameLayout(this)
        web = WebView(this)
        web.setBackgroundColor(0xFF0B0C10.toInt())
        root.addView(web, ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        setContentView(root)

        web.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            mediaPlaybackRequiresUserGesture = false
            allowFileAccess = false
            cacheMode = WebSettings.LOAD_NO_CACHE
        }
        web.clearCache(true)
        web.addJavascriptInterface(Bridge(), "AndroidApp")
        web.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                if (request.url.host == "127.0.0.1") return false
                try {
                    startActivity(Intent(Intent.ACTION_VIEW, request.url))
                } catch (_: Exception) {
                }
                return true
            }

            override fun onPageFinished(view: WebView?, url: String?) {
                pageLoaded = true
                val pb = pendingBulk
                if (!pb.isNullOrBlank()) {
                    pendingBulk = null
                    web.evaluateJavascript("window.__incomingBulk && window.__incomingBulk(${JSONObject.quote(pb)})", null)
                }
            }
        }
        web.webChromeClient = object : WebChromeClient() {
            override fun onShowCustomView(view: View, callback: CustomViewCallback) {
                if (customView != null) {
                    callback.onCustomViewHidden()
                    return
                }
                customView = view
                customCb = callback
                web.visibility = View.GONE
                root.addView(view, ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
                @Suppress("DEPRECATION")
                window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_FULLSCREEN or
                    View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
            }

            override fun onHideCustomView() {
                hideCustomView()
            }
        }

        handleIntent(intent)
        web.loadUrl("http://127.0.0.1:${Engine.PORT}/?v=66")

        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
        }
    }

    override fun onResume() {
        super.onResume()
        if (pageLoaded) {
            web.evaluateJavascript("window.__onResumeCheck && window.__onResumeCheck()", null)
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQ_BROWSER && resultCode == RESULT_OK) {
            val u = data?.getStringExtra(BrowserActivity.EXTRA_URL) ?: return
            if (u.isNotBlank() && pageLoaded) {
                web.evaluateJavascript("window.__incoming && window.__incoming(${JSONObject.quote(u)})", null)
            }
        }
        if (requestCode == 1099 && resultCode == RESULT_OK) {
            val bulk = data?.getStringExtra("extra_bulk_urls")
            if (!bulk.isNullOrBlank() && pageLoaded) {
                web.evaluateJavascript("window.__incomingBulk && window.__incomingBulk(${JSONObject.quote(bulk)})", null)
            } else {
                val u = data?.getStringExtra("extra_url") ?: return
                if (u.isNotBlank() && pageLoaded) {
                    web.evaluateJavascript("window.__incoming && window.__incoming(${JSONObject.quote(u)})", null)
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        val bulk = intent.getStringExtra("extra_bulk_urls")
        if (!bulk.isNullOrBlank()) {
            if (pageLoaded) {
                web.evaluateJavascript("window.__incomingBulk && window.__incomingBulk(${JSONObject.quote(bulk)})", null)
            } else {
                pendingBulk = bulk
            }
            return
        }
        val directUrl = intent.getStringExtra("extra_url")
        if (!directUrl.isNullOrBlank()) {
            if (pageLoaded) {
                web.evaluateJavascript("window.__incoming && window.__incoming(${JSONObject.quote(directUrl)})", null)
            } else {
                pendingUrl = directUrl
            }
            return
        }
        handleIntent(intent)
        val u = pendingUrl
        if (u != null && pageLoaded) {
            pendingUrl = null
            web.evaluateJavascript("window.__incoming && window.__incoming(${JSONObject.quote(u)})", null)
        }
    }

    private fun handleIntent(i: Intent?) {
        if (i?.getBooleanExtra(EXTRA_QUICK_PASTE, false) == true) {
            if (pageLoaded) {
                web.evaluateJavascript("window.__quickPaste && window.__quickPaste()", null)
            } else {
                pendingUrl = "__QUICK_PASTE__"
            }
            return
        }
        if (i?.action != Intent.ACTION_SEND) return
        val t = i.getStringExtra(Intent.EXTRA_TEXT) ?: return
        val m = Regex("""https?://\S+""").find(t)
        pendingUrl = m?.value ?: t.trim()
    }

    private fun hideCustomView() {
        val v = customView ?: return
        root.removeView(v)
        customView = null
        web.visibility = View.VISIBLE
        @Suppress("DEPRECATION")
        window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_VISIBLE
        customCb?.onCustomViewHidden()
        customCb = null
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (customView != null) hideCustomView() else super.onBackPressed()
    }

    override fun onDestroy() {
        web.destroy()
        super.onDestroy()
    }

    inner class Bridge {
        @JavascriptInterface
        fun getClipboard(): String {
            val cm = getSystemService(CLIPBOARD_SERVICE) as ClipboardManager
            val clip = cm.primaryClip
            if (clip == null || clip.itemCount == 0) return ""
            return clip.getItemAt(0).coerceToText(this@MainActivity)?.toString() ?: ""
        }

        @JavascriptInterface
        fun takePending(): String {
            val p = pendingUrl ?: ""
            pendingUrl = null
            return p
        }

        @JavascriptInterface
        fun isWifi(): Boolean {
            val cm = getSystemService(CONNECTIVITY_SERVICE) as ConnectivityManager
            val caps = cm.getNetworkCapabilities(cm.activeNetwork) ?: return false
            return caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
                caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)
        }

        @JavascriptInterface
        fun openBrowser(startUrl: String) {
            runOnUiThread {
                val i = Intent(this@MainActivity, BrowserActivity::class.java)
                    .putExtra(BrowserActivity.EXTRA_START_URL, startUrl)
                @Suppress("DEPRECATION")
                startActivityForResult(i, REQ_BROWSER)
            }
        }

        @JavascriptInterface
        fun openLinkExtractor(startUrl: String) {
            runOnUiThread {
                val i = Intent(this@MainActivity, LinkExtractorActivity::class.java)
                if (startUrl.isNotBlank()) i.putExtra("url", startUrl)
                @Suppress("DEPRECATION")
                startActivityForResult(i, 1099)
            }
        }

        @JavascriptInterface
        fun canBiometric(): Boolean {
            return try {
                val bm = getSystemService(BiometricManager::class.java) ?: return false
                @Suppress("DEPRECATION")
                bm.canAuthenticate() == BiometricManager.BIOMETRIC_SUCCESS
            } catch (_: Throwable) {
                false
            }
        }

        @JavascriptInterface
        fun biometricAuth() {
            runOnUiThread {
                try {
                    val prompt = BiometricPrompt.Builder(this@MainActivity)
                        .setTitle("Unlock Private Vault")
                        .setSubtitle("Use fingerprint or face to open Vault")
                        .setNegativeButton("Use PIN", mainExecutor) { _, _ ->
                            web.evaluateJavascript("window.__bioResult && window.__bioResult(false)", null)
                        }
                        .build()
                    prompt.authenticate(
                        CancellationSignal(),
                        mainExecutor,
                        object : BiometricPrompt.AuthenticationCallback() {
                            override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult?) {
                                web.evaluateJavascript("window.__bioResult && window.__bioResult(true)", null)
                            }

                            override fun onAuthenticationError(errorCode: Int, errString: CharSequence?) {
                                web.evaluateJavascript("window.__bioResult && window.__bioResult(false)", null)
                            }
                        }
                    )
                } catch (_: Throwable) {
                    web.evaluateJavascript("window.__bioResult && window.__bioResult(false)", null)
                }
            }
        }

        @JavascriptInterface
        fun saveCookies(text: String): Boolean = try {
            Engine.cookiesFile().writeText(text.trim() + "\n")
            true
        } catch (_: Exception) {
            false
        }

        @JavascriptInterface
        fun cookieStatus(): Int = try {
            Engine.cookiesFile().readLines().count { it.isNotBlank() && !it.startsWith("#") }
        } catch (_: Exception) {
            0
        }

        @JavascriptInterface
        fun clearCookies() {
            Engine.cookiesFile().delete()
        }

        @JavascriptInterface
        fun setPlayerSkin(skin: String) {
            getSharedPreferences("deshi_prefs", MODE_PRIVATE).edit().putString("player_skin", skin).apply()
        }

        @JavascriptInterface
        fun getPlayerSkin(): String {
            return getSharedPreferences("deshi_prefs", MODE_PRIVATE).getString("player_skin", "classic") ?: "classic"
        }

        @JavascriptInterface
        fun reopenPlayer() {
            if (PlayerService.currentUri.isBlank()) return
            runOnUiThread {
                val i = Intent(this@MainActivity, PlayerActivity::class.java)
                    .putExtra(PlayerActivity.EXTRA_URI, PlayerService.currentUri)
                    .putExtra(PlayerActivity.EXTRA_TITLE, PlayerService.currentTitle)
                    .putExtra(PlayerActivity.EXTRA_REOPEN, true)
                startActivity(i)
            }
        }

        @JavascriptInterface
        fun playNative(uriText: String, title: String) {
            if (uriText.isBlank()) return
            runOnUiThread {
                val i = Intent(this@MainActivity, PlayerActivity::class.java)
                    .putExtra(PlayerActivity.EXTRA_URI, uriText)
                    .putExtra(PlayerActivity.EXTRA_TITLE, title.ifBlank { "Deshi Player" })
                startActivity(i)
            }
        }

        @JavascriptInterface
        fun shareFile(uriText: String, name: String) {
            val uri: Uri = try {
                Uri.parse(uriText)
            } catch (_: Exception) {
                return
            }
            runOnUiThread {
                try {
                    val i = Intent(Intent.ACTION_SEND)
                        .setType(Engine.mime(name))
                        .putExtra(Intent.EXTRA_STREAM, uri)
                        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    startActivity(Intent.createChooser(i, "Share"))
                } catch (_: Exception) {
                }
            }
        }

        @JavascriptInterface
        fun requestDeleteUri(uriText: String) {
            val uri = try { Uri.parse(uriText) } catch (_: Exception) { return }
            runOnUiThread {
                try {
                    if (contentResolver.delete(uri, null, null) > 0) return@runOnUiThread
                } catch (rse: RecoverableSecurityException) {
                    try {
                        @Suppress("DEPRECATION")
                        startIntentSenderForResult(rse.userAction.actionIntent.intentSender, REQ_DELETE, null, 0, 0, 0)
                        return@runOnUiThread
                    } catch (_: Throwable) {}
                } catch (_: Throwable) {}
                if (Build.VERSION.SDK_INT >= 30) {
                    try {
                        val pi = MediaStore.createDeleteRequest(contentResolver, listOf(uri))
                        @Suppress("DEPRECATION")
                        startIntentSenderForResult(pi.intentSender, REQ_DELETE, null, 0, 0, 0)
                    } catch (_: Throwable) {}
                }
            }
        }

        @JavascriptInterface
        fun installUpdateApk() {
            runOnUiThread {
                try {
                    val f = File(cacheDir, "update.apk")
                    if (!f.isFile) return@runOnUiThread
                    val uri = FileProvider.getUriForFile(this@MainActivity, "$packageName.fileprovider", f)
                    val i = Intent(Intent.ACTION_VIEW)
                        .setDataAndType(uri, "application/vnd.android.package-archive")
                        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
                    startActivity(i)
                } catch (_: Throwable) {
                }
            }
        }

        @JavascriptInterface
        fun openFile(uriText: String, name: String) {
            val uri: Uri = try {
                Uri.parse(uriText)
            } catch (_: Exception) {
                return
            }
            runOnUiThread {
                try {
                    val i = Intent(Intent.ACTION_VIEW).setDataAndType(uri, Engine.mime(name))
                        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    startActivity(Intent.createChooser(i, "Open with"))
                } catch (_: Exception) {
                }
            }
        }
    }

    companion object {
        private const val REQ_BROWSER = 4041
        private const val REQ_DELETE = 4042
        const val EXTRA_QUICK_PASTE = "quick_paste"
    }
}
