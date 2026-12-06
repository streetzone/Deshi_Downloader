package com.streetzone.deshidownloader

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Intent
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.util.TypedValue
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import java.net.URLEncoder

/**
 * Native In-App Mini Browser & Search Activity.
 * Loads YouTube, Instagram, Facebook, or any site without iframe restrictions,
 * and provides floating "Download This Video" and "Save Cookies" buttons.
 */
class BrowserActivity : Activity() {

    private lateinit var web: WebView
    private lateinit var urlInput: EditText
    private lateinit var progBar: ProgressBar
    private var currentUrl: String = ""

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val root = FrameLayout(this).apply { setBackgroundColor(0xFF0B0C10.toInt()) }
        val mainCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        }

        // Top Address / Search Bar
        val topBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(10), dp(10), dp(10), dp(10))
            setBackgroundColor(0xFF111319.toInt())
        }

        val closeBtn = makeTopBtn("←") { finish() }
        val backBtn = makeTopBtn("‹") { if (web.canGoBack()) web.goBack() }

        urlInput = EditText(this).apply {
            hint = "Search YouTube or enter URL..."
            setHintTextColor(0xFF6B7280.toInt())
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            setSingleLine(true)
            imeOptions = EditorInfo.IME_ACTION_GO
            setPadding(dp(12), dp(8), dp(12), dp(8))
            background = GradientDrawable().apply {
                setColor(0xFF1A1D26.toInt())
                cornerRadius = dp(99).toFloat()
                setStroke(dp(1), 0xFF2A2E3D.toInt())
            }
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                leftMargin = dp(6)
                rightMargin = dp(6)
            }
            setOnEditorActionListener { _, actionId, event ->
                if (actionId == EditorInfo.IME_ACTION_GO ||
                    (event?.keyCode == KeyEvent.KEYCODE_ENTER && event.action == KeyEvent.ACTION_DOWN)
                ) {
                    navigate(text.toString())
                    true
                } else false
            }
        }

        val refreshBtn = makeTopBtn("↻") { web.reload() }

        topBar.addView(closeBtn)
        topBar.addView(spacer(4))
        topBar.addView(backBtn)
        topBar.addView(urlInput)
        topBar.addView(refreshBtn)
        mainCol.addView(topBar)

        progBar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(3))
            visibility = View.GONE
        }
        mainCol.addView(progBar)

        web = WebView(this).apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
            setBackgroundColor(0xFF0B0C10.toInt())
            settings.apply {
                javaScriptEnabled = true
                domStorageEnabled = true
                mediaPlaybackRequiresUserGesture = true
                useWideViewPort = true
                loadWithOverviewMode = true
            }
        }
        CookieManager.getInstance().setAcceptCookie(true)
        CookieManager.getInstance().setAcceptThirdPartyCookies(web, true)

        web.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                val u = request.url.toString()
                if (u.startsWith("http://") || u.startsWith("https://")) return false
                return true
            }

            override fun onPageFinished(view: WebView?, url: String?) {
                if (!url.isNullOrBlank() && !url.startsWith("about:") && !url.startsWith("data:")) {
                    currentUrl = url
                    urlInput.setText(url)
                }
            }
        }
        web.webChromeClient = object : WebChromeClient() {
            override fun onProgressChanged(view: WebView?, newProgress: Int) {
                progBar.visibility = if (newProgress in 1..99) View.VISIBLE else View.GONE
                progBar.progress = newProgress
            }
        }

        mainCol.addView(web)
        root.addView(mainCol)

        // Bottom Floating Matte Action Bar
        val bottomBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(dp(10), dp(8), dp(10), dp(8))
            background = GradientDrawable().apply {
                setColor(0xEE111319.toInt())
                cornerRadius = dp(99).toFloat()
                setStroke(dp(1), 0xFF282C3A.toInt())
            }
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            ).apply {
                bottomMargin = dp(18)
            }
        }

        val dlBtn = TextView(this).apply {
            text = "Download This Video"
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
            setPadding(dp(16), dp(10), dp(16), dp(10))
            background = GradientDrawable().apply {
                setColor(0xFF0E7490.toInt())
                cornerRadius = dp(99).toFloat()
            }
            setOnClickListener {
                val u = currentUrl.ifBlank { web.url ?: "" }
                if (u.startsWith("http")) {
                    saveCookiesForUrl(u, silent = true)
                    setResult(RESULT_OK, Intent().putExtra(EXTRA_URL, u))
                    finish()
                } else {
                    Toast.makeText(this@BrowserActivity, "Open a video page first", Toast.LENGTH_SHORT).show()
                }
            }
        }

        val cookieBtn = TextView(this).apply {
            text = "Save Cookies"
            setTextColor(0xFFD4AF37.toInt())
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            setPadding(dp(12), dp(10), dp(12), dp(10))
            background = GradientDrawable().apply {
                setColor(0xFF1A1710.toInt())
                cornerRadius = dp(99).toFloat()
                setStroke(dp(1), 0x66D4AF37)
            }
            setOnClickListener {
                val u = currentUrl.ifBlank { web.url ?: "https://youtube.com" }
                saveCookiesForUrl(u, silent = false)
            }
        }

        bottomBar.addView(dlBtn)
        bottomBar.addView(spacer(8))
        bottomBar.addView(cookieBtn)
        root.addView(bottomBar)

        setContentView(root)

        val initial = intent.getStringExtra(EXTRA_START_URL) ?: ""
        if (initial.isNotBlank()) {
            navigate(initial)
        } else {
            loadStartPage()
        }
    }

    private fun navigate(raw: String) {
        val q = raw.trim()
        if (q.isEmpty()) return
        val url = when {
            q.startsWith("http://") || q.startsWith("https://") -> q
            q.contains(".") && !q.contains(" ") -> "https://$q"
            else -> "https://m.youtube.com/results?search_query=" + URLEncoder.encode(q, "UTF-8")
        }
        currentUrl = url
        urlInput.setText(url)
        web.loadUrl(url)
    }

    private fun loadStartPage() {
        val html = """
            <!doctype html><html><head><meta name="viewport" content="width=device-width,initial-scale=1">
            <style>
            body{margin:0;background:#0b0c10;color:#eef2ff;font-family:system-ui,sans-serif;padding:22px 16px 90px}
            h2{font-size:18px;margin:0 0 6px} p{color:#8f98b8;font-size:13px;margin:0 0 18px}
            .grid{display:grid;grid-template-columns:1fr 1fr;gap:10px}
            a{display:block;text-decoration:none;background:#141720;border:1px solid #242838;border-radius:14px;padding:16px;color:#fff;font-weight:700;font-size:14.5px}
            a span{display:block;font-size:11.5px;color:#8f98b8;font-weight:400;margin-top:4px}
            </style></head><body>
            <h2>Quick Browse</h2>
            <p>Open a site or search above, then tap Download This Video below.</p>
            <div class="grid">
              <a href="https://m.youtube.com">YouTube<span>Videos, Shorts &amp; Music</span></a>
              <a href="https://www.instagram.com">Instagram<span>Reels &amp; Stories</span></a>
              <a href="https://m.facebook.com">Facebook<span>Watch &amp; Reels</span></a>
              <a href="https://x.com">X / Twitter<span>Videos &amp; Clips</span></a>
            </div>
            </body></html>
        """.trimIndent()
        web.loadDataWithBaseURL("https://deshi.local/", html, "text/html", "utf-8", null)
    }

    private fun saveCookiesForUrl(url: String, silent: Boolean) {
        try {
            val cm = CookieManager.getInstance()
            val hosts = linkedSetOf<String>()
            Uri.parse(url).host?.let { hosts.add("https://$it") }
            hosts.add("https://www.youtube.com")
            hosts.add("https://m.youtube.com")
            hosts.add("https://www.instagram.com")
            hosts.add("https://www.facebook.com")

            val lines = mutableListOf("# Netscape HTTP Cookie File")
            var count = 0
            for (h in hosts) {
                val raw = cm.getCookie(h) ?: continue
                val domain = Uri.parse(h).host ?: continue
                val rootDom = if (domain.count { it == '.' } >= 2) "." + domain.substringAfter('.') else ".$domain"
                for (pair in raw.split(";")) {
                    val eq = pair.indexOf('=')
                    if (eq <= 0) continue
                    val k = pair.substring(0, eq).trim()
                    val v = pair.substring(eq + 1).trim()
                    if (k.isNotEmpty()) {
                        lines.add("$rootDom\tTRUE\t/\tTRUE\t0\t$k\t$v")
                        count++
                    }
                }
            }
            if (count > 0) {
                Engine.cookiesFile().writeText(lines.joinToString("\n") + "\n")
                if (!silent) Toast.makeText(this, "Saved $count cookies!", Toast.LENGTH_SHORT).show()
            } else if (!silent) {
                Toast.makeText(this, "No login cookies found yet", Toast.LENGTH_SHORT).show()
            }
        } catch (_: Throwable) {
            if (!silent) Toast.makeText(this, "Could not read cookies", Toast.LENGTH_SHORT).show()
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (web.canGoBack()) web.goBack() else super.onBackPressed()
    }

    private fun makeTopBtn(label: String, onClick: () -> Unit): TextView {
        return TextView(this).apply {
            text = label
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f)
            setPadding(dp(10), dp(6), dp(10), dp(6))
            setOnClickListener { onClick() }
        }
    }

    private fun spacer(dpVal: Int): View = View(this).apply {
        layoutParams = LinearLayout.LayoutParams(dp(dpVal), 1)
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    companion object {
        const val EXTRA_START_URL = "start_url"
        const val EXTRA_URL = "url"
    }
}
