package com.streetzone.deshidownloader

import android.annotation.SuppressLint
import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.RenderEffect
import android.graphics.Shader
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.TextUtils
import android.text.TextWatcher
import android.util.TypedValue
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebStorage
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.ArrayAdapter
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.net.URLEncoder
import java.util.Collections
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

/**
 * Deshi Browser v6.7 (Flagship Upgrade):
 * - Unified Lucide-style rounded-line vector icon family across every bar, menu, and sheet
 * - Desktop Mode + full pinch-to-zoom fix (useWideViewPort, builtInZoomControls, viewport override)
 * - 2-Column Visual Tab Switcher with live page preview thumbnails, Blur Previews toggle & Incognito
 * - Custom Matte-Dark Browser Menu Bottom Sheet with 5-icon Quick Bar & live feature toggles
 * - Built-in Ad & Popup Blocker, Force Dark Web, Inline Find-in-Page, Bookmarks & History Sheet
 * - Bottom Floating Pill: Download (auto-hidden on Start Page, live stream badge) + Explore Web Hub
 * - Full-screen Explore Web Hub (38 A-Z Categories, 446+ Ranked Websites, Top Ranked, Favorites, AI & Tools, Quick Hub)
 * - Live DOM + network-sniffed stream extraction passed directly to LinkExtractorActivity
 */
class BrowserActivity : Activity() {

    data class TabEntry(
        var url: String,
        var title: String,
        var incognito: Boolean = false,
        var preview: Bitmap? = null
    )

    private lateinit var web: WebView
    private lateinit var urlInput: EditText
    private lateinit var lockIcon: ImageView
    private lateinit var tabCountBtn: TextView
    private lateinit var progBar: ProgressBar
    private lateinit var bottomBar: LinearLayout
    private lateinit var dlPill: LinearLayout
    private lateinit var dlFabText: TextView
    private lateinit var dlPillSpacer: View
    private lateinit var extractTopBadge: TextView

    // Inline Find in Page Bar
    private lateinit var findBar: LinearLayout
    private lateinit var findInput: EditText
    private lateinit var findCountText: TextView

    // Overlays
    private lateinit var sheetScrim: FrameLayout
    private lateinit var menuOverlay: FrameLayout
    private lateinit var tabOverlay: FrameLayout
    private lateinit var listOverlay: FrameLayout
    private lateinit var exploreOverlay: FrameLayout
    private lateinit var exploreWeb: WebView
    private var exploreLoaded = false
    private var pendingExploreCategory: String? = null

    // Download Sheet Views
    private lateinit var sheetTitle: TextView
    private lateinit var sheetMeta: TextView
    private lateinit var sheetChipsWrap: LinearLayout
    private lateinit var sheetFolderSpinner: Spinner
    private lateinit var sheetStartBtn: TextView
    private lateinit var sheetDirectBtn: TextView
    private lateinit var sheetProgress: ProgressBar

    private val mainHandler = Handler(Looper.getMainLooper())
    private var currentUrl: String = ""
    @Volatile private var detectedStreamUrl: String = ""
    private val sniffedStreams = Collections.synchronizedSet(LinkedHashSet<String>())

    private val tabs = mutableListOf<TabEntry>()
    private var activeTabIndex = 0
    private var isDesktopMode = false
    private var isIncognito = false
    private var isAdBlockEnabled = true
    private var isForceDarkWeb = false
    private var isBlurPreviews = false
    private var hideRecentOnStart = false
    private val adBlockedCount = AtomicInteger(0)

    private val mobileUa =
        "Mozilla/5.0 (Linux; Android 14; Mobile) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/128.0.0.0 Mobile Safari/537.36"
    private val desktopUa =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/128.0.0.0 Safari/537.36"

    private val adBlockHosts = setOf(
        "doubleclick.net", "googlesyndication.com", "googleadservices.com", "adservice.google.com",
        "adnxs.com", "adsrvr.org", "taboola.com", "outbrain.com", "popads.net", "popcash.net",
        "propellerads.com", "exoclick.com", "juicyads.com", "trafficjunky.net", "trafficfactory.biz",
        "tsyndicate.com", "realsrv.com", "adsterra.com", "hilltopads.net", "clickadu.com",
        "mgid.com", "revcontent.com", "zedo.com", "rubiconproject.com", "pubmatic.com",
        "openx.net", "criteo.com", "amazon-adsystem.com", "moatads.com", "scorecardresearch.com"
    )

    private var selectedMode = "video"
    private var selectedHeight = ""
    private var selectedAbr = "192"
    private var activeAnalyzeUrl = ""
    private var activeTitleHint = ""
    private var cachedDirectoryJson: String? = null

    private val queuePoll = object : Runnable {
        override fun run() {
            val active = Engine.jobs.values.count { it.status == "running" || it.status == "queued" }
            val streams = sniffedStreams.size
            dlFabText.text = when {
                active > 0 -> "Download ($active)"
                streams > 0 -> "Download · $streams"
                else -> "Download"
            }
            if (streams > 0 && currentUrl.isNotBlank()) {
                extractTopBadge.text = if (streams > 9) "9+" else streams.toString()
                extractTopBadge.visibility = View.VISIBLE
            } else {
                extractTopBadge.visibility = View.GONE
            }
            mainHandler.postDelayed(this, 1200)
        }
    }

    private fun prefs() = getSharedPreferences("deshi_browser", MODE_PRIVATE)

    @SuppressLint("SetJavaScriptEnabled", "JavascriptInterface")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = 0xFF11141E.toInt()
        window.navigationBarColor = 0xFF0B0C10.toInt()

        isDesktopMode = prefs().getBoolean("desktop_mode", false)
        isAdBlockEnabled = prefs().getBoolean("ad_block", true)
        isForceDarkWeb = prefs().getBoolean("force_dark_web", false)
        isBlurPreviews = prefs().getBoolean("blur_previews", false)
        hideRecentOnStart = prefs().getBoolean("hide_recent_start", false)

        val root = FrameLayout(this).apply { setBackgroundColor(0xFF0B0C10.toInt()) }
        val mainCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        }

        // 1. Unified Flagship Top Bar
        val topBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(8), dp(8), dp(8), dp(8))
            setBackgroundColor(0xFF11141E.toInt())
        }

        val homeBtn = makeIconBtn(R.drawable.ic_b_home, 20, 0xFFE2E8F0.toInt()) {
            captureCurrentTabPreview()
            updateActiveTab("", "New Tab")
            loadStartPage()
        }

        // Pill Omnibox
        val omnibox = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(11), dp(4), dp(6), dp(4))
            background = GradientDrawable().apply {
                setColor(0xFF1C202E.toInt())
                cornerRadius = dp(99).toFloat()
                setStroke(dp(1), 0xFF2B3246.toInt())
            }
            layoutParams = LinearLayout.LayoutParams(0, dp(38), 1f).apply {
                leftMargin = dp(4)
                rightMargin = dp(6)
            }
        }

        lockIcon = ImageView(this).apply {
            setImageResource(R.drawable.ic_b_globe)
            setColorFilter(0xFF38BDF8.toInt())
            layoutParams = LinearLayout.LayoutParams(dp(16), dp(16)).apply {
                rightMargin = dp(8)
            }
        }

        urlInput = EditText(this).apply {
            hint = "Search Google or type URL"
            setHintTextColor(0xFF7D869E.toInt())
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
            setSingleLine(true)
            setSelectAllOnFocus(true)
            background = null
            imeOptions = EditorInfo.IME_ACTION_GO
            setPadding(0, dp(2), dp(4), dp(2))
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            setOnEditorActionListener { _, actionId, event ->
                if (actionId == EditorInfo.IME_ACTION_GO ||
                    (event?.keyCode == KeyEvent.KEYCODE_ENTER && event.action == KeyEvent.ACTION_DOWN)
                ) {
                    navigate(text.toString())
                    true
                } else false
            }
        }

        val refreshBtn = makeIconBtn(R.drawable.ic_b_refresh, 17, 0xFF94A3B8.toInt(), boxDp = 30) {
            if (currentUrl.isBlank()) loadStartPage() else web.reload()
        }

        omnibox.addView(lockIcon)
        omnibox.addView(urlInput)
        omnibox.addView(refreshBtn)

        // Live Extract Links Icon Button with Live Badge
        val extractWrap = FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(dp(34), dp(34)).apply {
                rightMargin = dp(4)
            }
            background = GradientDrawable().apply {
                setColor(0xFF172234.toInt())
                cornerRadius = dp(10).toFloat()
                setStroke(dp(1), 0x4438BDF8)
            }
            setOnClickListener { launchLiveLinkExtractor() }
        }
        val extractIv = ImageView(this).apply {
            setImageResource(R.drawable.ic_b_link)
            setColorFilter(0xFF38BDF8.toInt())
            layoutParams = FrameLayout.LayoutParams(dp(17), dp(17), Gravity.CENTER)
        }
        extractTopBadge = TextView(this).apply {
            text = ""
            setTextColor(0xFF05101A.toInt())
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 8.5f)
            setTypeface(null, Typeface.BOLD)
            gravity = Gravity.CENTER
            background = GradientDrawable().apply {
                setColor(0xFF38BDF8.toInt())
                cornerRadius = dp(99).toFloat()
            }
            setPadding(dp(3), 0, dp(3), 0)
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                dp(13),
                Gravity.TOP or Gravity.END
            ).apply {
                topMargin = dp(1)
                rightMargin = dp(1)
            }
            visibility = View.GONE
        }
        extractWrap.addView(extractIv)
        extractWrap.addView(extractTopBadge)

        // Unified Tab Counter Badge (1.8dp stroke matching icon family)
        tabCountBtn = TextView(this).apply {
            text = "1"
            setTextColor(0xFFE2E8F0.toInt())
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            setTypeface(null, Typeface.BOLD)
            gravity = Gravity.CENTER
            background = GradientDrawable().apply {
                setColor(Color.TRANSPARENT)
                cornerRadius = dp(7).toFloat()
                setStroke((1.8f * resources.displayMetrics.density).toInt().coerceAtLeast(2), 0xFFCBD5E1.toInt())
            }
            layoutParams = LinearLayout.LayoutParams(dp(24), dp(24)).apply {
                leftMargin = dp(3)
                rightMargin = dp(4)
            }
            setOnClickListener {
                captureCurrentTabPreview()
                showTabSwitcherOverlay()
            }
        }

        val menuBtn = makeIconBtn(R.drawable.ic_b_more, 20, 0xFFE2E8F0.toInt()) {
            showCustomBrowserMenu()
        }

        topBar.addView(homeBtn)
        topBar.addView(omnibox)
        topBar.addView(extractWrap)
        topBar.addView(tabCountBtn)
        topBar.addView(menuBtn)
        mainCol.addView(topBar)

        // Animated Progress Bar
        progBar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            progressDrawable.setTint(0xFF38BDF8.toInt())
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(2))
            visibility = View.GONE
        }
        mainCol.addView(progBar)

        // Inline Find-in-Page Bar (hidden by default)
        findBar = buildFindBar()
        findBar.visibility = View.GONE
        mainCol.addView(findBar)

        // Main WebView (with Full Zoom & Desktop Mode Support!)
        web = WebView(this).apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
            setBackgroundColor(0xFF0B0C10.toInt())
            settings.apply {
                javaScriptEnabled = true
                domStorageEnabled = true
                mediaPlaybackRequiresUserGesture = true
                useWideViewPort = true
                loadWithOverviewMode = true
                setSupportZoom(true)
                builtInZoomControls = true
                displayZoomControls = false
                mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
                userAgentString = if (isDesktopMode) desktopUa else mobileUa
            }
            setFindListener { activeMatchOrdinal, numberOfMatches, _ ->
                findCountText.text = if (numberOfMatches > 0) "${activeMatchOrdinal + 1}/$numberOfMatches" else "0/0"
            }
            setOnScrollChangeListener { _, _, scrollY, _, oldScrollY ->
                if (currentUrl.isNotBlank()) {
                    if (scrollY - oldScrollY > 18) {
                        bottomBar.animate().alpha(0.28f).translationY(dp(6).toFloat()).setDuration(180).start()
                    } else if (oldScrollY - scrollY > 12 || scrollY < 20) {
                        bottomBar.animate().alpha(1f).translationY(0f).setDuration(180).start()
                    }
                }
            }
        }
        CookieManager.getInstance().setAcceptCookie(true)
        CookieManager.getInstance().setAcceptThirdPartyCookies(web, true)
        web.addJavascriptInterface(BrowserBridge(), "DeshiBrowser")

        web.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                val u = request.url.toString()
                if (!u.startsWith("http://") && !u.startsWith("https://")) return true
                if (isAdBlockEnabled && isBlockedAdUrl(u)) {
                    adBlockedCount.incrementAndGet()
                    return true
                }
                return false
            }

            override fun shouldInterceptRequest(view: WebView?, request: WebResourceRequest?): WebResourceResponse? {
                val u = request?.url?.toString() ?: return null
                if (isAdBlockEnabled && !u.startsWith("https://deshi.local") && isBlockedAdUrl(u)) {
                    adBlockedCount.incrementAndGet()
                    return WebResourceResponse("text/plain", "utf-8", ByteArrayInputStream(ByteArray(0)))
                }
                val low = u.lowercase().substringBefore("?").substringBefore("#")
                if (low.endsWith(".mp4") || low.endsWith(".m3u8") || low.endsWith(".mpd") || low.endsWith(".webm") ||
                    u.lowercase().contains(".m3u8") || u.lowercase().contains(".mpd")
                ) {
                    if (!low.contains("preview") && !low.contains("thumb") && !low.contains("_t.mp4")) {
                        detectedStreamUrl = u
                    }
                    sniffedStreams.add(u)
                }
                return super.shouldInterceptRequest(view, request)
            }

            override fun doUpdateVisitedHistory(view: WebView?, url: String?, isReload: Boolean) {
                super.doUpdateVisitedHistory(view, url, isReload)
                if (!url.isNullOrBlank() && !url.startsWith("about:") && !url.startsWith("https://deshi.local")) {
                    onNavigatedUrl(url, view?.title ?: "")
                }
            }

            override fun onPageFinished(view: WebView?, url: String?) {
                if (!url.isNullOrBlank() && !url.startsWith("about:") && !url.startsWith("https://deshi.local")) {
                    onNavigatedUrl(url, view?.title ?: url)
                    if (!isIncognito) recordHistory(url, view?.title ?: url)
                    if (isDesktopMode) injectDesktopZoomFix()
                    if (isForceDarkWeb) injectForceDarkCss(true)
                } else if (url?.startsWith("https://deshi.local") == true) {
                    currentUrl = ""
                    urlInput.setText("")
                    updateSecurityIcon("")
                    updateBottomBarForPage(false)
                    updateActiveTab("", "New Tab")
                    saveSessionState()
                }
            }
        }
        web.webChromeClient = object : WebChromeClient() {
            override fun onProgressChanged(view: WebView?, newProgress: Int) {
                progBar.visibility = if (newProgress in 1..99) View.VISIBLE else View.GONE
                progBar.progress = newProgress
            }

            override fun onReceivedTitle(view: WebView?, title: String?) {
                if (!title.isNullOrBlank() && currentUrl.isNotBlank()) {
                    updateActiveTab(currentUrl, title)
                }
            }
        }

        mainCol.addView(web)
        root.addView(mainCol)

        // 2. Bottom Floating Pill: Download (only on webpages) + Explore (always 1-tap!)
        bottomBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(dp(7), dp(7), dp(7), dp(7))
            background = GradientDrawable().apply {
                setColor(0xF011141E.toInt())
                cornerRadius = dp(99).toFloat()
                setStroke(dp(1), 0xFF282F44.toInt())
            }
            elevation = dp(10).toFloat()
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            ).apply {
                bottomMargin = dp(16)
            }
        }

        dlPill = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(15), dp(9), dp(16), dp(9))
            background = GradientDrawable().apply {
                setColor(0xFF0E7490.toInt())
                cornerRadius = dp(99).toFloat()
            }
            setOnClickListener { openDownloadSheet() }
        }
        val dlIco = ImageView(this).apply {
            setImageResource(R.drawable.ic_b_download)
            setColorFilter(Color.WHITE)
            layoutParams = LinearLayout.LayoutParams(dp(16), dp(16)).apply { rightMargin = dp(7) }
        }
        dlFabText = TextView(this).apply {
            text = "Download"
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            setTypeface(null, Typeface.BOLD)
        }
        dlPill.addView(dlIco)
        dlPill.addView(dlFabText)

        dlPillSpacer = spacer(7)

        val explorePill = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(15), dp(9), dp(16), dp(9))
            background = GradientDrawable().apply {
                setColor(0xFF172234.toInt())
                cornerRadius = dp(99).toFloat()
                setStroke(dp(1), 0x5538BDF8)
            }
            setOnClickListener { openExploreHub(null) }
        }
        val expIco = ImageView(this).apply {
            setImageResource(R.drawable.ic_b_compass)
            setColorFilter(0xFF38BDF8.toInt())
            layoutParams = LinearLayout.LayoutParams(dp(16), dp(16)).apply { rightMargin = dp(7) }
        }
        val expText = TextView(this).apply {
            text = "Explore"
            setTextColor(0xFF38BDF8.toInt())
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            setTypeface(null, Typeface.BOLD)
        }
        explorePill.addView(expIco)
        explorePill.addView(expText)

        bottomBar.addView(dlPill)
        bottomBar.addView(dlPillSpacer)
        bottomBar.addView(explorePill)
        root.addView(bottomBar)

        // 3. Overlays (Download Sheet, Custom Menu, 2-Col Tab Switcher, History/Bookmarks Sheet, Explore Hub)
        sheetScrim = buildDownloadSheet().apply { visibility = View.GONE }
        menuOverlay = FrameLayout(this).apply { visibility = View.GONE }
        tabOverlay = FrameLayout(this).apply { visibility = View.GONE }
        listOverlay = FrameLayout(this).apply { visibility = View.GONE }
        exploreOverlay = buildExploreOverlay().apply { visibility = View.GONE }

        root.addView(sheetScrim)
        root.addView(menuOverlay)
        root.addView(tabOverlay)
        root.addView(listOverlay)
        root.addView(exploreOverlay)

        setContentView(root)
        mainHandler.post(queuePoll)

        restoreTabs()
        val initial = intent.getStringExtra(EXTRA_START_URL) ?: ""
        if (initial.isNotBlank()) {
            navigate(initial)
        } else {
            val savedLast = prefs().getString("last_url", "") ?: ""
            if (savedLast.startsWith("http") && !savedLast.startsWith("https://deshi.local")) {
                navigate(savedLast)
            } else {
                loadStartPage()
            }
        }
    }

    private fun isBlockedAdUrl(url: String): Boolean {
        val host = try { Uri.parse(url).host?.lowercase() ?: "" } catch (_: Throwable) { "" }
        if (host.isBlank()) return false
        for (ad in adBlockHosts) {
            if (host == ad || host.endsWith(".$ad")) return true
        }
        return false
    }

    private fun updateSecurityIcon(url: String) {
        when {
            isIncognito -> {
                lockIcon.setImageResource(R.drawable.ic_b_incognito)
                lockIcon.setColorFilter(0xFFC084FC.toInt())
            }
            url.startsWith("https://") -> {
                lockIcon.setImageResource(R.drawable.ic_b_lock)
                lockIcon.setColorFilter(0xFF34D399.toInt())
            }
            url.startsWith("http://") -> {
                lockIcon.setImageResource(R.drawable.ic_b_alert)
                lockIcon.setColorFilter(0xFFFBBF24.toInt())
            }
            else -> {
                lockIcon.setImageResource(R.drawable.ic_b_globe)
                lockIcon.setColorFilter(0xFF38BDF8.toInt())
            }
        }
    }

    private fun updateBottomBarForPage(isWebPage: Boolean) {
        dlPill.visibility = if (isWebPage) View.VISIBLE else View.GONE
        dlPillSpacer.visibility = if (isWebPage) View.VISIBLE else View.GONE
        bottomBar.animate().alpha(1f).translationY(0f).setDuration(150).start()
    }

    private fun onNavigatedUrl(url: String, title: String) {
        if (currentUrl != url) {
            detectedStreamUrl = ""
            sniffedStreams.clear()
        }
        currentUrl = url
        if (!urlInput.hasFocus()) urlInput.setText(url)
        updateSecurityIcon(url)
        updateBottomBarForPage(true)
        updateActiveTab(url, title.ifBlank { url })
        saveSessionState()
    }

    // Desktop Mode Pinch-to-Zoom Fix
    private fun toggleDesktopMode() {
        isDesktopMode = !isDesktopMode
        prefs().edit().putBoolean("desktop_mode", isDesktopMode).apply()
        web.settings.apply {
            userAgentString = if (isDesktopMode) desktopUa else mobileUa
            useWideViewPort = true
            loadWithOverviewMode = true
            setSupportZoom(true)
            builtInZoomControls = true
            displayZoomControls = false
        }
        web.setInitialScale(0)
        Toast.makeText(
            this,
            if (isDesktopMode) "Desktop Mode ON (Pinch to zoom)" else "Mobile Mode ON",
            Toast.LENGTH_SHORT
        ).show()
        if (currentUrl.isNotBlank()) {
            web.reload()
        }
    }

    private fun injectDesktopZoomFix() {
        val js = """(function(){
          try {
            var metas = document.querySelectorAll('meta[name="viewport"]');
            metas.forEach(function(m){ m.parentNode && m.parentNode.removeChild(m); });
            var meta = document.createElement('meta');
            meta.name = 'viewport';
            meta.content = 'width=1280, initial-scale=0.35, minimum-scale=0.2, maximum-scale=5.0, user-scalable=yes';
            (document.head || document.documentElement).appendChild(meta);
            document.documentElement.style.touchAction = 'manipulation';
            if (document.body) document.body.style.touchAction = 'manipulation';
          } catch(e){}
        })();"""
        web.evaluateJavascript(js, null)
    }

    private fun injectForceDarkCss(enable: Boolean) {
        val js = if (enable) {
            """(function(){
              var id='__deshi_dark_css';
              if(document.getElementById(id)) return;
              var st=document.createElement('style'); st.id=id;
              st.textContent='html{filter:invert(90%) hue-rotate(180deg)!important;background:#111!important;}img,video,picture,canvas,svg,iframe{filter:invert(100%) hue-rotate(180deg)!important;}';
              (document.head||document.documentElement).appendChild(st);
            })();"""
        } else {
            """(function(){var el=document.getElementById('__deshi_dark_css');if(el)el.remove();})();"""
        }
        web.evaluateJavascript(js, null)
    }

    // Inline Find-in-Page Bar
    private fun buildFindBar(): LinearLayout {
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), dp(6), dp(8), dp(6))
            setBackgroundColor(0xFF151926.toInt())
        }
        findInput = EditText(this).apply {
            hint = "Find in page..."
            setHintTextColor(0xFF7D869E.toInt())
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            setSingleLine(true)
            background = null
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                    val q = s?.toString() ?: ""
                    if (q.isNotEmpty()) web.findAllAsync(q) else {
                        web.clearMatches()
                        findCountText.text = "0/0"
                    }
                }
                override fun afterTextChanged(s: Editable?) {}
            })
        }
        findCountText = TextView(this).apply {
            text = "0/0"
            setTextColor(0xFF94A3B8.toInt())
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
            setPadding(dp(8), 0, dp(8), 0)
        }
        val prevBtn = makeIconBtn(R.drawable.ic_b_chevron_up, 18, 0xFFE2E8F0.toInt(), boxDp = 32) {
            web.findNext(false)
        }
        val nextBtn = makeIconBtn(R.drawable.ic_b_chevron_down, 18, 0xFFE2E8F0.toInt(), boxDp = 32) {
            web.findNext(true)
        }
        val closeBtn = makeIconBtn(R.drawable.ic_b_close, 18, 0xFF94A3B8.toInt(), boxDp = 32) {
            web.clearMatches()
            findInput.setText("")
            findBar.visibility = View.GONE
        }
        bar.addView(findInput)
        bar.addView(findCountText)
        bar.addView(prevBtn)
        bar.addView(nextBtn)
        bar.addView(closeBtn)
        return bar
    }

    // Capture live thumbnail preview of current WebView for 2-Col Tab Switcher
    private fun captureCurrentTabPreview() {
        if (tabs.isEmpty() || web.width <= 0 || web.height <= 0) return
        try {
            val w = 260
            val h = 320
            val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.RGB_565)
            val canvas = Canvas(bmp)
            val scale = w.toFloat() / web.width.toFloat()
            canvas.scale(scale, scale)
            web.draw(canvas)
            val idx = activeTabIndex.coerceIn(0, tabs.lastIndex)
            tabs[idx].preview = bmp
        } catch (_: Throwable) {}
    }

    // 2-Column Visual Tab Switcher Overlay
    private fun showTabSwitcherOverlay() {
        tabOverlay.removeAllViews()
        tabOverlay.setBackgroundColor(0xF50B0C10.toInt())
        tabOverlay.isClickable = true

        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        }

        // Header
        val hdr = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16), dp(14), dp(12), dp(12))
            setBackgroundColor(0xFF11141E.toInt())
        }
        val titleTv = TextView(this).apply {
            text = "Tabs (${tabs.size})"
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f)
            setTypeface(null, Typeface.BOLD)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }

        // Blur Previews Privacy Pill
        val blurChip = makeHeaderChip(
            R.drawable.ic_b_eye_off,
            if (isBlurPreviews) "Blurred" else "Blur",
            isBlurPreviews
        ) {
            isBlurPreviews = !isBlurPreviews
            prefs().edit().putBoolean("blur_previews", isBlurPreviews).apply()
            showTabSwitcherOverlay()
        }

        // Close All Pill
        val closeAllBtn = TextView(this).apply {
            text = "Close All"
            setTextColor(0xFFF87171.toInt())
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setTypeface(null, Typeface.BOLD)
            setPadding(dp(10), dp(6), dp(10), dp(6))
            background = GradientDrawable().apply {
                setColor(0x1FF87171)
                cornerRadius = dp(99).toFloat()
            }
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                leftMargin = dp(6)
                rightMargin = dp(6)
            }
            setOnClickListener {
                tabs.clear()
                tabs.add(TabEntry("", "New Tab", isIncognito))
                activeTabIndex = 0
                tabCountBtn.text = "1"
                saveSessionState()
                tabOverlay.visibility = View.GONE
                loadStartPage()
            }
        }

        val closeX = makeIconBtn(R.drawable.ic_b_close, 19, 0xFFCBD5E1.toInt()) {
            tabOverlay.visibility = View.GONE
        }

        hdr.addView(titleTv)
        hdr.addView(blurChip)
        hdr.addView(closeAllBtn)
        hdr.addView(closeX)
        col.addView(hdr)

        // 2-Column Visual Card Grid
        val scroll = ScrollView(this).apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
        }
        val gridWrap = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(12), dp(12), dp(90))
        }

        var row: LinearLayout? = null
        tabs.forEachIndexed { idx, tab ->
            if (idx % 2 == 0) {
                row = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                        bottomMargin = dp(10)
                    }
                }
                gridWrap.addView(row)
            }
            val isActive = idx == activeTabIndex
            val card = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                background = GradientDrawable().apply {
                    setColor(0xFF141824.toInt())
                    cornerRadius = dp(16).toFloat()
                    setStroke(
                        dp(if (isActive) 2 else 1),
                        if (isActive) (if (tab.incognito) 0xFFC084FC.toInt() else 0xFF38BDF8.toInt()) else 0xFF242B3E.toInt()
                    )
                }
                clipToOutline = true
                layoutParams = LinearLayout.LayoutParams(0, dp(210), 1f).apply {
                    if (idx % 2 == 0) rightMargin = dp(5) else leftMargin = dp(5)
                }
                setOnClickListener {
                    activeTabIndex = idx
                    isIncognito = tab.incognito
                    updateSecurityIcon(tab.url)
                    saveSessionState()
                    tabOverlay.visibility = View.GONE
                    if (tab.url.isBlank()) loadStartPage() else navigate(tab.url)
                }
            }

            // Card Top Bar
            val cTop = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(10), dp(8), dp(6), dp(8))
                setBackgroundColor(0xFF1A1F2E.toInt())
            }
            val cIco = ImageView(this).apply {
                setImageResource(if (tab.incognito) R.drawable.ic_b_incognito else R.drawable.ic_b_globe)
                setColorFilter(if (tab.incognito) 0xFFC084FC.toInt() else 0xFF38BDF8.toInt())
                layoutParams = LinearLayout.LayoutParams(dp(14), dp(14)).apply { rightMargin = dp(6) }
            }
            val cTitle = TextView(this).apply {
                text = tab.title.ifBlank { "New Tab" }
                setTextColor(Color.WHITE)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                setTypeface(null, Typeface.BOLD)
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            }
            val cClose = makeIconBtn(R.drawable.ic_b_close, 14, 0xFF94A3B8.toInt(), boxDp = 24) {
                if (tabs.size > 1) {
                    tabs.removeAt(idx)
                    if (activeTabIndex >= tabs.size) activeTabIndex = tabs.lastIndex
                } else {
                    tabs[0] = TabEntry("", "New Tab", false)
                    activeTabIndex = 0
                }
                tabCountBtn.text = tabs.size.toString()
                saveSessionState()
                showTabSwitcherOverlay()
            }
            cTop.addView(cIco)
            cTop.addView(cTitle)
            cTop.addView(cClose)
            card.addView(cTop)

            // Preview Body
            val prevWrap = FrameLayout(this).apply {
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
                setBackgroundColor(0xFF0E1018.toInt())
            }
            if (tab.preview != null) {
                val pv = ImageView(this).apply {
                    setImageBitmap(tab.preview)
                    scaleType = ImageView.ScaleType.CENTER_CROP
                    layoutParams = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
                    if (isBlurPreviews && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                        setRenderEffect(RenderEffect.createBlurEffect(24f, 24f, Shader.TileMode.CLAMP))
                    }
                }
                prevWrap.addView(pv)
                if (isBlurPreviews) {
                    val veil = FrameLayout(this).apply {
                        setBackgroundColor(if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) 0x550B0C10 else 0xEE10131C.toInt())
                        layoutParams = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
                    }
                    val eyeIv = ImageView(this).apply {
                        setImageResource(R.drawable.ic_b_eye_off)
                        setColorFilter(0xFF94A3B8.toInt())
                        layoutParams = FrameLayout.LayoutParams(dp(24), dp(24), Gravity.CENTER)
                    }
                    veil.addView(eyeIv)
                    prevWrap.addView(veil)
                }
            } else {
                val domTv = TextView(this).apply {
                    text = if (tab.url.isBlank()) "Start Page" else (Uri.parse(tab.url).host ?: tab.url)
                    setTextColor(0xFF64748B.toInt())
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
                    gravity = Gravity.CENTER
                    setPadding(dp(10), dp(10), dp(10), dp(10))
                    layoutParams = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
                }
                prevWrap.addView(domTv)
            }
            card.addView(prevWrap)
            row?.addView(card)
        }
        // Balance odd last row
        if (tabs.size % 2 == 1 && row != null) {
            row?.addView(View(this).apply {
                layoutParams = LinearLayout.LayoutParams(0, 1, 1f).apply { leftMargin = dp(5) }
            })
        }

        scroll.addView(gridWrap)
        col.addView(scroll)

        // Bottom Bar with + New Tab and + Incognito
        val foot = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(dp(16), dp(12), dp(16), dp(18))
            setBackgroundColor(0xFF11141E.toInt())
        }
        val newTabBtn = makeActionPill(R.drawable.ic_b_plus, "New Tab", 0xFF38BDF8.toInt(), 0xFF05101A.toInt()) {
            openNewTab(false)
            tabOverlay.visibility = View.GONE
        }
        val newIncBtn = makeActionPill(R.drawable.ic_b_incognito, "Incognito", 0xFF241B35.toInt(), 0xFFC084FC.toInt()) {
            openNewTab(true)
            tabOverlay.visibility = View.GONE
        }
        foot.addView(newTabBtn)
        foot.addView(spacer(10))
        foot.addView(newIncBtn)
        col.addView(foot)

        tabOverlay.addView(col)
        tabOverlay.visibility = View.VISIBLE
    }

    private fun openNewTab(incognito: Boolean) {
        captureCurrentTabPreview()
        isIncognito = incognito
        tabs.add(TabEntry("", if (incognito) "Incognito Tab" else "New Tab", incognito))
        activeTabIndex = tabs.lastIndex
        tabCountBtn.text = tabs.size.toString()
        updateSecurityIcon("")
        saveSessionState()
        loadStartPage()
    }

    // Flagship Custom Browser Menu Bottom Sheet
    private fun showCustomBrowserMenu() {
        menuOverlay.removeAllViews()
        menuOverlay.setBackgroundColor(0xA6000000.toInt())
        menuOverlay.isClickable = true
        menuOverlay.setOnClickListener { menuOverlay.visibility = View.GONE }

        val sheet = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(10), dp(16), dp(22))
            background = GradientDrawable().apply {
                setColor(0xFF131620.toInt())
                cornerRadii = floatArrayOf(dp(24).toFloat(), dp(24).toFloat(), dp(24).toFloat(), dp(24).toFloat(), 0f, 0f, 0f, 0f)
                setStroke(dp(1), 0xFF252C40.toInt())
            }
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM
            )
            setOnClickListener { }
        }

        // Drag Handle
        sheet.addView(View(this).apply {
            background = GradientDrawable().apply {
                setColor(0xFF333B52.toInt())
                cornerRadius = dp(99).toFloat()
            }
            layoutParams = LinearLayout.LayoutParams(dp(40), dp(4)).apply {
                gravity = Gravity.CENTER_HORIZONTAL
                bottomMargin = dp(14)
            }
        })

        // Row 1: 5-Icon Quick Action Bar (Back, Forward, Reload, Bookmark, Share)
        val quickRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(dp(4), dp(4), dp(4), dp(14))
        }
        val isBookmarked = currentUrl.isNotBlank() && isUrlBookmarked(currentUrl)
        quickRow.addView(makeQuickActionBtn(R.drawable.ic_b_back, "Back", web.canGoBack()) {
            menuOverlay.visibility = View.GONE
            if (web.canGoBack()) web.goBack() else loadStartPage()
        })
        quickRow.addView(makeQuickActionBtn(R.drawable.ic_b_forward, "Forward", web.canGoForward()) {
            menuOverlay.visibility = View.GONE
            if (web.canGoForward()) web.goForward()
        })
        quickRow.addView(makeQuickActionBtn(R.drawable.ic_b_refresh, "Reload", true) {
            menuOverlay.visibility = View.GONE
            if (currentUrl.isBlank()) loadStartPage() else web.reload()
        })
        quickRow.addView(makeQuickActionBtn(
            if (isBookmarked) R.drawable.ic_b_bookmark_filled else R.drawable.ic_b_bookmark,
            if (isBookmarked) "Saved" else "Bookmark",
            currentUrl.isNotBlank(),
            tintOverride = if (isBookmarked) 0xFFF5C84C.toInt() else null
        ) {
            menuOverlay.visibility = View.GONE
            toggleBookmarkCurrent()
        })
        quickRow.addView(makeQuickActionBtn(R.drawable.ic_b_share, "Share", currentUrl.isNotBlank()) {
            menuOverlay.visibility = View.GONE
            if (currentUrl.isNotBlank()) {
                val share = Intent(Intent.ACTION_SEND).apply {
                    type = "text/plain"
                    putExtra(Intent.EXTRA_SUBJECT, web.title ?: "Link")
                    putExtra(Intent.EXTRA_TEXT, currentUrl)
                }
                startActivity(Intent.createChooser(share, "Share Page"))
            }
        })
        sheet.addView(quickRow)

        // 2-Column Feature Tiles Grid inside ScrollView
        val scroll = ScrollView(this).apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        }
        val tilesWrap = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }

        data class MenuTile(
            val icon: Int,
            val label: String,
            val badge: String? = null,
            val active: Boolean = false,
            val danger: Boolean = false,
            val onClick: () -> Unit
        )

        val tiles = listOf(
            MenuTile(R.drawable.ic_b_plus, "New Tab") {
                menuOverlay.visibility = View.GONE
                openNewTab(false)
            },
            MenuTile(R.drawable.ic_b_incognito, "Incognito", if (isIncognito) "ON" else "OFF", isIncognito) {
                menuOverlay.visibility = View.GONE
                isIncognito = !isIncognito
                updateSecurityIcon(currentUrl)
                Toast.makeText(this, if (isIncognito) "Incognito ON (No history)" else "Incognito OFF", Toast.LENGTH_SHORT).show()
            },
            MenuTile(R.drawable.ic_b_desktop, "Desktop Site", if (isDesktopMode) "ON" else "OFF", isDesktopMode) {
                menuOverlay.visibility = View.GONE
                toggleDesktopMode()
            },
            MenuTile(R.drawable.ic_b_shield, "Ad Blocker", if (isAdBlockEnabled) "${adBlockedCount.get()} blk" else "OFF", isAdBlockEnabled) {
                menuOverlay.visibility = View.GONE
                isAdBlockEnabled = !isAdBlockEnabled
                prefs().edit().putBoolean("ad_block", isAdBlockEnabled).apply()
                Toast.makeText(this, if (isAdBlockEnabled) "Ad & Popup Blocker ON" else "Ad Blocker OFF", Toast.LENGTH_SHORT).show()
            },
            MenuTile(R.drawable.ic_b_moon, "Force Dark Web", if (isForceDarkWeb) "ON" else "OFF", isForceDarkWeb) {
                menuOverlay.visibility = View.GONE
                isForceDarkWeb = !isForceDarkWeb
                prefs().edit().putBoolean("force_dark_web", isForceDarkWeb).apply()
                if (currentUrl.isNotBlank()) injectForceDarkCss(isForceDarkWeb)
            },
            MenuTile(R.drawable.ic_b_search, "Find in Page") {
                menuOverlay.visibility = View.GONE
                findBar.visibility = View.VISIBLE
                findInput.requestFocus()
            },
            MenuTile(R.drawable.ic_b_compass, "Explore Hub", "A-Z", true) {
                menuOverlay.visibility = View.GONE
                openExploreHub(null)
            },
            MenuTile(R.drawable.ic_b_link, "Extract Links", if (sniffedStreams.isNotEmpty()) "${sniffedStreams.size}" else null, sniffedStreams.isNotEmpty()) {
                menuOverlay.visibility = View.GONE
                launchLiveLinkExtractor()
            },
            MenuTile(R.drawable.ic_b_history, "History") {
                menuOverlay.visibility = View.GONE
                showHistoryOrBookmarksSheet(isBookmarks = false)
            },
            MenuTile(R.drawable.ic_b_bookmark, "Bookmarks") {
                menuOverlay.visibility = View.GONE
                showHistoryOrBookmarksSheet(isBookmarks = true)
            },
            MenuTile(R.drawable.ic_b_cookie, "Save Cookies") {
                menuOverlay.visibility = View.GONE
                saveCookiesForUrl(currentUrl.ifBlank { web.url ?: "https://youtube.com" }, silent = false)
            },
            MenuTile(R.drawable.ic_b_trash, "Clear Data", null, false, danger = true) {
                menuOverlay.visibility = View.GONE
                confirmClearAllData()
            }
        )

        var r: LinearLayout? = null
        tiles.forEachIndexed { idx, t ->
            if (idx % 2 == 0) {
                r = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                        bottomMargin = dp(8)
                    }
                }
                tilesWrap.addView(r)
            }
            val tile = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(12), dp(11), dp(10), dp(11))
                background = GradientDrawable().apply {
                    setColor(if (t.active) 0xFF172536.toInt() else 0xFF1A1E2C.toInt())
                    cornerRadius = dp(14).toFloat()
                    setStroke(dp(1), if (t.active) 0x5538BDF8 else 0xFF252B3E.toInt())
                }
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                    if (idx % 2 == 0) rightMargin = dp(4) else leftMargin = dp(4)
                }
                setOnClickListener { t.onClick() }
            }
            val iv = ImageView(this).apply {
                setImageResource(t.icon)
                setColorFilter(
                    when {
                        t.danger -> 0xFFF87171.toInt()
                        t.active -> 0xFF38BDF8.toInt()
                        else -> 0xFFCBD5E1.toInt()
                    }
                )
                layoutParams = LinearLayout.LayoutParams(dp(18), dp(18)).apply { rightMargin = dp(9) }
            }
            val tv = TextView(this).apply {
                text = t.label
                setTextColor(if (t.danger) 0xFFFCA5A5.toInt() else 0xFFF1F5F9.toInt())
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
                setTypeface(null, Typeface.BOLD)
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            }
            tile.addView(iv)
            tile.addView(tv)
            if (t.badge != null) {
                val bdg = TextView(this).apply {
                    text = t.badge
                    setTextColor(if (t.active) 0xFF05101A.toInt() else 0xFF94A3B8.toInt())
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 9.5f)
                    setTypeface(null, Typeface.BOLD)
                    setPadding(dp(6), dp(2), dp(6), dp(2))
                    background = GradientDrawable().apply {
                        setColor(if (t.active) 0xFF38BDF8.toInt() else 0xFF242B3E.toInt())
                        cornerRadius = dp(99).toFloat()
                    }
                }
                tile.addView(bdg)
            }
            r?.addView(tile)
        }

        // Exit Browser full-width subtle row
        val exitRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(dp(12), dp(11), dp(12), dp(11))
            background = GradientDrawable().apply {
                setColor(0xFF181C28.toInt())
                cornerRadius = dp(14).toFloat()
                setStroke(dp(1), 0xFF252B3E.toInt())
            }
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(2)
            }
            setOnClickListener { finish() }
        }
        exitRow.addView(ImageView(this).apply {
            setImageResource(R.drawable.ic_b_exit)
            setColorFilter(0xFF94A3B8.toInt())
            layoutParams = LinearLayout.LayoutParams(dp(17), dp(17)).apply { rightMargin = dp(8) }
        })
        exitRow.addView(TextView(this).apply {
            text = "Exit to Deshi Downloader"
            setTextColor(0xFFCBD5E1.toInt())
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            setTypeface(null, Typeface.BOLD)
        })
        tilesWrap.addView(exitRow)

        scroll.addView(tilesWrap)
        sheet.addView(scroll)
        menuOverlay.addView(sheet)
        menuOverlay.visibility = View.VISIBLE
    }

    // Explore Web Hub Overlay (A-Z Ranked Directory, Top Ranked, Favorites, AI & Tools, Quick Hub)
    @SuppressLint("SetJavaScriptEnabled", "JavascriptInterface")
    private fun buildExploreOverlay(): FrameLayout {
        val wrap = FrameLayout(this).apply {
            setBackgroundColor(0xFF0B0C10.toInt())
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
            isClickable = true
        }
        exploreWeb = WebView(this).apply {
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
            setBackgroundColor(0xFF0B0C10.toInt())
            settings.apply {
                javaScriptEnabled = true
                domStorageEnabled = true
                allowFileAccess = true
            }
            addJavascriptInterface(ExploreBridge(), "DeshiExplore")
            webViewClient = object : WebViewClient() {
                override fun onPageFinished(view: WebView?, url: String?) {
                    exploreLoaded = true
                    pushExploreData()
                    pendingExploreCategory?.let { catId ->
                        pendingExploreCategory = null
                        exploreWeb.evaluateJavascript("window.__openCategory && window.__openCategory(${JSONObject.quote(catId)})", null)
                    }
                }
            }
        }
        wrap.addView(exploreWeb)
        return wrap
    }

    private fun loadDirectoryAsset(): String {
        cachedDirectoryJson?.let { return it }
        return try {
            val txt = assets.open("web_directory.json").bufferedReader().use { it.readText() }
            cachedDirectoryJson = txt
            txt
        } catch (_: Throwable) {
            """{"categories":[],"top":[]}"""
        }
    }

    private fun buildExploreStateJson(): String {
        return JSONObject()
            .put("desktop", isDesktopMode)
            .put("adblock", isAdBlockEnabled)
            .put("adCount", adBlockedCount.get())
            .put("forceDark", isForceDarkWeb)
            .put("incognito", isIncognito)
            .put("sniffCount", sniffedStreams.size)
            .toString()
    }

    private fun pushExploreData() {
        val dir = loadDirectoryAsset()
        val favs = prefs().getString("explore_favs", "[]") ?: "[]"
        val st = buildExploreStateJson()
        exploreWeb.evaluateJavascript(
            "window.__initExplore && window.__initExplore(${JSONObject.quote(dir)}, ${JSONObject.quote(favs)}, ${JSONObject.quote(st)})",
            null
        )
    }

    private fun openExploreHub(catId: String?) {
        exploreOverlay.visibility = View.VISIBLE
        if (!exploreLoaded) {
            pendingExploreCategory = catId
            exploreWeb.loadUrl("file:///android_asset/explore_hub.html")
        } else {
            exploreWeb.evaluateJavascript("window.__updateState && window.__updateState(${JSONObject.quote(buildExploreStateJson())})", null)
            if (catId != null) {
                exploreWeb.evaluateJavascript("window.__openCategory && window.__openCategory(${JSONObject.quote(catId)})", null)
            }
        }
    }

    inner class ExploreBridge {
        @JavascriptInterface
        fun close() {
            runOnUiThread { exploreOverlay.visibility = View.GONE }
        }

        @JavascriptInterface
        fun openUrl(url: String) {
            runOnUiThread {
                exploreOverlay.visibility = View.GONE
                navigate(url)
            }
        }

        @JavascriptInterface
        fun saveFavorites(json: String) {
            prefs().edit().putString("explore_favs", json).apply()
        }

        @JavascriptInterface
        fun pinShortcut(name: String, url: String) {
            runOnUiThread {
                val arr = getCustomShortcuts()
                arr.put(JSONObject().put("n", name).put("u", url))
                saveCustomShortcuts(arr)
                Toast.makeText(this@BrowserActivity, "Pinned $name to Start Page", Toast.LENGTH_SHORT).show()
                if (currentUrl.isBlank()) loadStartPage()
            }
        }

        @JavascriptInterface
        fun runAction(id: String) {
            runOnUiThread {
                when (id) {
                    "extract" -> {
                        exploreOverlay.visibility = View.GONE
                        launchLiveLinkExtractor()
                    }
                    "desktop" -> {
                        toggleDesktopMode()
                        exploreWeb.evaluateJavascript("window.__updateState && window.__updateState(${JSONObject.quote(buildExploreStateJson())})", null)
                    }
                    "adblock" -> {
                        isAdBlockEnabled = !isAdBlockEnabled
                        prefs().edit().putBoolean("ad_block", isAdBlockEnabled).apply()
                        exploreWeb.evaluateJavascript("window.__updateState && window.__updateState(${JSONObject.quote(buildExploreStateJson())})", null)
                    }
                    "darkweb" -> {
                        isForceDarkWeb = !isForceDarkWeb
                        prefs().edit().putBoolean("force_dark_web", isForceDarkWeb).apply()
                        if (currentUrl.isNotBlank()) injectForceDarkCss(isForceDarkWeb)
                        exploreWeb.evaluateJavascript("window.__updateState && window.__updateState(${JSONObject.quote(buildExploreStateJson())})", null)
                    }
                    "history" -> {
                        exploreOverlay.visibility = View.GONE
                        showHistoryOrBookmarksSheet(isBookmarks = false)
                    }
                    "bookmarks" -> {
                        exploreOverlay.visibility = View.GONE
                        showHistoryOrBookmarksSheet(isBookmarks = true)
                    }
                    "incognito" -> {
                        isIncognito = !isIncognito
                        updateSecurityIcon(currentUrl)
                        exploreWeb.evaluateJavascript("window.__updateState && window.__updateState(${JSONObject.quote(buildExploreStateJson())})", null)
                    }
                    "clear" -> {
                        exploreOverlay.visibility = View.GONE
                        confirmClearAllData()
                    }
                }
            }
        }
    }

    // Bookmarks Storage
    private fun getBookmarksList(): JSONArray {
        val raw = prefs().getString("bookmarks", "[]") ?: "[]"
        return try { JSONArray(raw) } catch (_: Throwable) { JSONArray() }
    }

    private fun isUrlBookmarked(url: String): Boolean {
        val arr = getBookmarksList()
        for (i in 0 until arr.length()) {
            if (arr.optJSONObject(i)?.optString("u") == url) return true
        }
        return false
    }

    private fun toggleBookmarkCurrent() {
        if (currentUrl.isBlank()) return
        val arr = getBookmarksList()
        val out = JSONArray()
        var removed = false
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            if (o.optString("u") == currentUrl) {
                removed = true
            } else {
                out.put(o)
            }
        }
        if (!removed) {
            val fresh = JSONArray()
            fresh.put(JSONObject().put("u", currentUrl).put("t", (web.title ?: currentUrl).ifBlank { currentUrl }))
            for (i in 0 until out.length()) fresh.put(out.get(i))
            prefs().edit().putString("bookmarks", fresh.toString()).apply()
            Toast.makeText(this, "Bookmarked page", Toast.LENGTH_SHORT).show()
        } else {
            prefs().edit().putString("bookmarks", out.toString()).apply()
            Toast.makeText(this, "Removed bookmark", Toast.LENGTH_SHORT).show()
        }
    }

    // Custom History & Bookmarks Bottom Sheet
    private fun showHistoryOrBookmarksSheet(isBookmarks: Boolean) {
        listOverlay.removeAllViews()
        listOverlay.setBackgroundColor(0xA6000000.toInt())
        listOverlay.isClickable = true
        listOverlay.setOnClickListener { listOverlay.visibility = View.GONE }

        val arr = if (isBookmarks) getBookmarksList() else getHistoryList()
        val sheet = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(12), dp(16), dp(20))
            background = GradientDrawable().apply {
                setColor(0xFF131620.toInt())
                cornerRadii = floatArrayOf(dp(24).toFloat(), dp(24).toFloat(), dp(24).toFloat(), dp(24).toFloat(), 0f, 0f, 0f, 0f)
                setStroke(dp(1), 0xFF252C40.toInt())
            }
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                (resources.displayMetrics.heightPixels * 0.72f).toInt(),
                Gravity.BOTTOM
            )
            setOnClickListener { }
        }

        val hdr = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, dp(10))
        }
        hdr.addView(ImageView(this).apply {
            setImageResource(if (isBookmarks) R.drawable.ic_b_bookmark else R.drawable.ic_b_history)
            setColorFilter(0xFF38BDF8.toInt())
            layoutParams = LinearLayout.LayoutParams(dp(19), dp(19)).apply { rightMargin = dp(9) }
        })
        hdr.addView(TextView(this).apply {
            text = if (isBookmarks) "Bookmarks (${arr.length()})" else "History (${arr.length()})"
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            setTypeface(null, Typeface.BOLD)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        if (!isBookmarks && arr.length() > 0) {
            hdr.addView(TextView(this).apply {
                text = "Clear All"
                setTextColor(0xFFF87171.toInt())
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                setTypeface(null, Typeface.BOLD)
                setPadding(dp(10), dp(6), dp(10), dp(6))
                setOnClickListener {
                    prefs().edit().remove("history").apply()
                    listOverlay.visibility = View.GONE
                    if (currentUrl.isBlank()) loadStartPage()
                    Toast.makeText(this@BrowserActivity, "History cleared", Toast.LENGTH_SHORT).show()
                }
            })
        }
        hdr.addView(makeIconBtn(R.drawable.ic_b_close, 18, 0xFF94A3B8.toInt(), boxDp = 32) {
            listOverlay.visibility = View.GONE
        })
        sheet.addView(hdr)

        val scroll = ScrollView(this).apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
        }
        val listCol = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }

        if (arr.length() == 0) {
            listCol.addView(TextView(this).apply {
                text = if (isBookmarks) "No bookmarks saved yet." else "Browser history is empty."
                setTextColor(0xFF64748B.toInt())
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
                gravity = Gravity.CENTER
                setPadding(dp(16), dp(42), dp(16), dp(42))
            })
        } else {
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val u = o.optString("u")
                val t = o.optString("t", u)
                val row = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(dp(12), dp(10), dp(8), dp(10))
                    background = GradientDrawable().apply {
                        setColor(0xFF191D2B.toInt())
                        cornerRadius = dp(13).toFloat()
                    }
                    layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                        bottomMargin = dp(7)
                    }
                    setOnClickListener {
                        listOverlay.visibility = View.GONE
                        if (u.isNotBlank()) navigate(u)
                    }
                }
                val textCol = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                }
                textCol.addView(TextView(this).apply {
                    text = t
                    setTextColor(0xFFF1F5F9.toInt())
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                    setTypeface(null, Typeface.BOLD)
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                })
                textCol.addView(TextView(this).apply {
                    text = u.removePrefix("https://").removePrefix("http://")
                    setTextColor(0xFF7D869E.toInt())
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                })
                val delBtn = makeIconBtn(R.drawable.ic_b_close, 15, 0xFF64748B.toInt(), boxDp = 28) {
                    val key = if (isBookmarks) "bookmarks" else "history"
                    val out = JSONArray()
                    for (j in 0 until arr.length()) if (j != i) out.put(arr.get(j))
                    prefs().edit().putString(key, out.toString()).apply()
                    if (!isBookmarks && currentUrl.isBlank()) loadStartPage()
                    showHistoryOrBookmarksSheet(isBookmarks)
                }
                row.addView(textCol)
                row.addView(delBtn)
                listCol.addView(row)
            }
        }

        scroll.addView(listCol)
        sheet.addView(scroll)
        listOverlay.addView(sheet)
        listOverlay.visibility = View.VISIBLE
    }

    private fun launchLiveLinkExtractor() {
        val liveUrl = web.url?.takeIf { it.startsWith("http") && !it.startsWith("https://deshi.local") } ?: currentUrl
        if (liveUrl.isBlank()) {
            startActivity(Intent(this, LinkExtractorActivity::class.java))
            return
        }
        val domJs = """(function() {
  var out = [];
  var seen = {};
  var prevRx = /(preview|thumb|trailer|sample|teaser|sprite|poster|promo|_t\.mp4|_p\.mp4|144p|180p|\/ads\/|\/previews\/)/i;
  var junkPathRx = /(\/login|\/signin|\/signup|\/register|\/auth|\/privacy|\/terms|\/tos|\/contact|\/dmca|\/2257|\/cookie|\/help|\/about|\/faq|\/pricing|\/subscribe|\/logout)/i;
  var videoHintRx = /(\/video[s]?\/|\/watch|view_video|viewkey=|\/v\/|\/embed\/|\/clip\/|\/movie\/|\/episode\/|\/reel\/|\/shorts\/|\/media\/|\/play\/|-\d{5,}|_\d{5,}|\.html?$)/i;

  function cleanTitle(s) {
    return (s || '').replace(/\s+/g, ' ').trim().slice(0, 110);
  }

  function pushItem(url, title, cat, badge, prio) {
    if (!url || typeof url !== 'string') return;
    url = url.trim().replace(/\\u002F/gi, '/').replace(/\\\//g, '/');
    if (url.startsWith('//')) url = window.location.protocol + url;
    if (!url.startsWith('http://') && !url.startsWith('https://')) {
      if (url.startsWith('javascript:') || url.startsWith('mailto:') || url.startsWith('tel:') || url.startsWith('#') || url.startsWith('blob:') || url.startsWith('data:')) return;
      try { url = new URL(url, window.location.href).href; } catch (e) { return; }
    }
    if (!url.startsWith('http://') && !url.startsWith('https://')) return;
    if (url.startsWith('https://deshi.local')) return;
    var key = url + '|' + cat;
    if (seen[key]) return;
    seen[key] = true;
    out.push({ u: url, t: cleanTitle(title) || url, c: cat, b: badge, p: prio });
  }

  function detectMediaBadge(u) {
    var low = u.toLowerCase().split('?')[0].split('#')[0];
    if (low.endsWith('.m3u8') || u.toLowerCase().includes('.m3u8')) return 'M3U8';
    if (low.endsWith('.mpd') || u.toLowerCase().includes('.mpd')) return 'MPD';
    if (low.endsWith('.mp4') || u.toLowerCase().includes('.mp4')) return 'MP4';
    if (low.endsWith('.webm')) return 'WEBM';
    if (low.endsWith('.mkv')) return 'MKV';
    if (low.endsWith('.mov')) return 'MOV';
    if (low.endsWith('.m4a') || low.endsWith('.mp3')) return 'AUDIO';
    return null;
  }

  document.querySelectorAll('video, video source, source').forEach(function(el) {
    var vid = el.tagName === 'VIDEO' ? el : el.closest('video');
    var src = el.currentSrc || el.src || el.getAttribute('src') || el.getAttribute('data-src') || el.getAttribute('data-url') || el.getAttribute('data-video');
    if (src && !src.startsWith('blob:')) {
      var isCardPrev = vid && ((vid.muted && vid.loop && !vid.controls) || prevRx.test(src));
      var b = detectMediaBadge(src) || 'MP4';
      if (isCardPrev) pushItem(src, 'Hover Preview Clip', 'PREVIEW', 'PREV', 10);
      else pushItem(src, el.getAttribute('title') || document.title || 'Main Player Video', 'VIDEO', b, b === 'M3U8' ? 120 : 95);
    }
  });

  document.querySelectorAll('iframe, embed').forEach(function(el) {
    var src = el.src || el.getAttribute('data-src') || el.getAttribute('data-url');
    if (src) pushItem(src, el.title || 'Embedded Player', 'EMBED', 'EMBED', 60);
  });

  document.querySelectorAll('a[href], [data-href], [data-url], [data-video], [data-link], [onclick]').forEach(function(el) {
    var href = el.getAttribute('href') || el.getAttribute('data-href') || el.getAttribute('data-url') || el.getAttribute('data-video') || el.getAttribute('data-link') || '';
    if (!href && el.getAttribute('onclick')) {
      var oc = el.getAttribute('onclick');
      var m = oc.match(/['"](https?:\/\/[^'"]+|\/[^'"]+)['"]/);
      if (m) href = m[1];
    }
    if (!href || junkPathRx.test(href)) return;
    var badge = detectMediaBadge(href);
    if (badge) {
      if (prevRx.test(href)) pushItem(href, el.innerText || el.title || 'Preview Clip', 'PREVIEW', 'PREV', 10);
      else pushItem(href, el.innerText || el.title || 'Direct Video Link', 'VIDEO', badge, badge === 'M3U8' ? 110 : 85);
      return;
    }
    var card = el.closest('article, .video, .thumb, .card, .item, [class*="video"], [class*="thumb"], [class*="card"], li') || el;
    var hasMediaChild = !!(el.querySelector('img, video, picture, canvas, [class*="thumb"], [class*="duration"], [class*="time"]') ||
      (card && card !== el && card.querySelector('img, video') && card.querySelectorAll('a[href]').length <= 3));
    var hasHint = videoHintRx.test(href);
    if (!hasMediaChild && !hasHint) return;
    var img = el.querySelector('img') || (card ? card.querySelector('img') : null);
    var title = el.getAttribute('title') || el.getAttribute('aria-label') || el.getAttribute('data-title') ||
      (img && (img.getAttribute('alt') || img.getAttribute('title'))) ||
      el.innerText || (card && card.innerText) || '';
    if (cleanTitle(title).length < 2 && !hasHint) return;
    pushItem(href, title, 'LINK', 'PAGE', hasHint ? 75 : 55);
  });

  try {
    performance.getEntriesByType('resource').forEach(function(r) {
      var b = detectMediaBadge(r.name);
      if (b) {
        if (prevRx.test(r.name)) pushItem(r.name, 'Network Preview', 'PREVIEW', 'PREV', 10);
        else pushItem(r.name, document.title || 'Playing Stream', 'VIDEO', b, b === 'M3U8' ? 125 : 90);
      }
    });
  } catch (e) {}

  try {
    var scripts = document.querySelectorAll('script:not([src])');
    var urlRx = /https?:\\?\/\\?\/[^"'\s<>\\]+\.(m3u8|mpd|mp4|webm)(\?[^"'\s<>]*)?/gi;
    for (var i = 0; i < Math.min(scripts.length, 40); i++) {
      var txt = scripts[i].textContent || '';
      if (txt.length > 180000) continue;
      var cleaned = txt.replace(/\\u002F/gi, '/').replace(/\\\//g, '/');
      var matches = cleaned.match(urlRx);
      if (matches) {
        matches.slice(0, 20).forEach(function(u) {
          var b = detectMediaBadge(u) || 'MP4';
          if (prevRx.test(u)) pushItem(u, 'Script Preview', 'PREVIEW', 'PREV', 10);
          else pushItem(u, document.title || 'Embedded Stream URL', 'VIDEO', b, b === 'M3U8' ? 115 : 85);
        });
      }
    }
  } catch (e) {}

  out.sort(function(a, b) { return b.p - a.p; });
  return JSON.stringify(out.slice(0, 250));
})()"""
        web.evaluateJavascript(domJs) { rawResult ->
            var preJson = ""
            try {
                if (!rawResult.isNullOrBlank() && rawResult != "null") {
                    preJson = org.json.JSONTokener(rawResult).nextValue() as? String ?: ""
                }
            } catch (_: Throwable) {}
            val sniffArr = JSONArray()
            synchronized(sniffedStreams) {
                for (s in sniffedStreams) sniffArr.put(s)
            }
            val i = Intent(this@BrowserActivity, LinkExtractorActivity::class.java).apply {
                putExtra("url", liveUrl)
                if (preJson.isNotBlank()) putExtra("pre_extracted_json", preJson)
                if (sniffArr.length() > 0) putExtra("sniffed_urls", sniffArr.toString())
            }
            startActivity(i)
        }
    }

    private fun restoreTabs() {
        tabs.clear()
        val raw = prefs().getString("tabs_json", "[]") ?: "[]"
        try {
            val arr = JSONArray(raw)
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                tabs.add(TabEntry(o.optString("u"), o.optString("t", "New Tab"), o.optBoolean("inc", false)))
            }
        } catch (_: Throwable) {}
        if (tabs.isEmpty()) tabs.add(TabEntry("", "New Tab"))
        activeTabIndex = prefs().getInt("active_tab", 0).coerceIn(0, tabs.lastIndex)
        tabCountBtn.text = tabs.size.toString()
    }

    private fun updateActiveTab(url: String, title: String) {
        if (tabs.isEmpty()) tabs.add(TabEntry(url, title, isIncognito))
        val idx = activeTabIndex.coerceIn(0, tabs.lastIndex)
        tabs[idx].url = url
        tabs[idx].title = title.ifBlank { if (url.isBlank()) "New Tab" else url }
        tabs[idx].incognito = isIncognito
        tabCountBtn.text = tabs.size.toString()
    }

    private fun saveSessionState() {
        val arr = JSONArray()
        for (t in tabs) {
            if (!t.incognito) {
                arr.put(JSONObject().put("u", t.url).put("t", t.title).put("inc", false))
            }
        }
        prefs().edit()
            .putString("last_url", if (isIncognito) "" else currentUrl)
            .putString("tabs_json", arr.toString())
            .putInt("active_tab", activeTabIndex.coerceAtMost((arr.length() - 1).coerceAtLeast(0)))
            .apply()
    }

    private fun getHistoryList(): JSONArray {
        val raw = prefs().getString("history", "[]") ?: "[]"
        return try { JSONArray(raw) } catch (_: Throwable) { JSONArray() }
    }

    private fun recordHistory(url: String, title: String) {
        if (url.isBlank() || url.startsWith("https://deshi.local")) return
        val arr = getHistoryList()
        val out = JSONArray()
        out.put(JSONObject().put("u", url).put("t", title.ifBlank { url }).put("ts", System.currentTimeMillis()))
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            if (o.optString("u") != url) out.put(o)
            if (out.length() >= 80) break
        }
        prefs().edit().putString("history", out.toString()).apply()
    }

    private fun confirmClearAllData() {
        AlertDialog.Builder(this)
            .setTitle("Clear All Browser Data?")
            .setMessage("Clears history, cookies, cache, form data, and open tabs.")
            .setPositiveButton("Clear All") { _, _ ->
                web.clearCache(true)
                web.clearHistory()
                web.clearFormData()
                WebStorage.getInstance().deleteAllData()
                CookieManager.getInstance().removeAllCookies(null)
                CookieManager.getInstance().flush()
                prefs().edit().remove("history").remove("last_url").remove("tabs_json").remove("active_tab").apply()
                tabs.clear()
                tabs.add(TabEntry("", "New Tab"))
                activeTabIndex = 0
                isIncognito = false
                tabCountBtn.text = "1"
                Toast.makeText(this, "All browser data cleared", Toast.LENGTH_SHORT).show()
                loadStartPage()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    override fun onPause() {
        super.onPause()
        saveSessionState()
    }

    private fun buildDownloadSheet(): FrameLayout {
        val scrim = FrameLayout(this).apply {
            setBackgroundColor(0xB3000000.toInt())
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
            setOnClickListener { visibility = View.GONE }
        }

        val sheet = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(16), dp(18), dp(22))
            background = GradientDrawable().apply {
                setColor(0xFF12141C.toInt())
                cornerRadii = floatArrayOf(dp(22).toFloat(), dp(22).toFloat(), dp(22).toFloat(), dp(22).toFloat(), 0f, 0f, 0f, 0f)
                setStroke(dp(1), 0xFF262A38.toInt())
            }
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM
            )
            setOnClickListener { }
        }

        val hdr = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        sheetTitle = TextView(this).apply {
            text = "Analyzing page..."
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15.5f)
            setTypeface(null, Typeface.BOLD)
            maxLines = 2
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        val closeSheet = makeIconBtn(R.drawable.ic_b_close, 18, 0xFF9CA3AF.toInt(), boxDp = 32) {
            scrim.visibility = View.GONE
        }
        hdr.addView(sheetTitle)
        hdr.addView(closeSheet)

        sheetMeta = TextView(this).apply {
            setTextColor(0xFF8B93AB.toInt())
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setPadding(0, dp(4), 0, dp(8))
        }

        sheetProgress = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            isIndeterminate = true
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(4))
        }

        val chipScroll = ScrollView(this).apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        }
        sheetChipsWrap = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(8), 0, dp(8))
        }
        chipScroll.addView(sheetChipsWrap)

        sheetFolderSpinner = Spinner(this).apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(6)
                bottomMargin = dp(10)
            }
        }

        sheetStartBtn = TextView(this).apply {
            text = "Start Background Download"
            gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f)
            setTypeface(null, Typeface.BOLD)
            setPadding(dp(14), dp(13), dp(14), dp(13))
            background = GradientDrawable().apply {
                setColor(0xFF0E7490.toInt())
                cornerRadius = dp(14).toFloat()
            }
            setOnClickListener { startSheetDownload(false) }
        }

        sheetDirectBtn = TextView(this).apply {
            text = "Download Detected Stream"
            gravity = Gravity.CENTER
            setTextColor(0xFFD4AF37.toInt())
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
            setTypeface(null, Typeface.BOLD)
            setPadding(dp(14), dp(11), dp(14), dp(11))
            background = GradientDrawable().apply {
                setColor(0xFF1A1710.toInt())
                cornerRadius = dp(14).toFloat()
                setStroke(dp(1), 0x66D4AF37)
            }
            visibility = View.GONE
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(8)
            }
            setOnClickListener { startSheetDownload(true) }
        }

        sheet.addView(hdr)
        sheet.addView(sheetMeta)
        sheet.addView(sheetProgress)
        sheet.addView(chipScroll)
        sheet.addView(sheetFolderSpinner)
        sheet.addView(sheetStartBtn)
        sheet.addView(sheetDirectBtn)
        scrim.addView(sheet)
        return scrim
    }

    private fun openDownloadSheet() {
        val liveUrl = web.url?.takeIf { it.startsWith("http") && !it.startsWith("https://deshi.local") }
        val u = liveUrl ?: currentUrl
        if (!u.startsWith("http")) {
            Toast.makeText(this, "Open a video page first", Toast.LENGTH_SHORT).show()
            return
        }
        currentUrl = u
        urlInput.setText(u)
        val low = u.lowercase()
        if ((low.contains("youtube.com") || low.contains("youtu.be")) &&
            !low.contains("watch?v=") && !low.contains("/shorts/") && !low.contains("youtu.be/") && !low.contains("/playlist")
        ) {
            Toast.makeText(this, "Tap a specific video or Short first", Toast.LENGTH_SHORT).show()
            return
        }
        activeAnalyzeUrl = u
        activeTitleHint = web.title ?: u
        selectedMode = "video"
        selectedHeight = ""
        sheetTitle.text = "Analyzing video..."
        sheetMeta.text = u
        sheetProgress.visibility = View.VISIBLE
        sheetStartBtn.isEnabled = false
        sheetStartBtn.alpha = 0.5f
        sheetDirectBtn.visibility = if (detectedStreamUrl.isNotBlank()) View.VISIBLE else View.GONE
        populateFolderSpinner()
        renderSheetChips(emptyList())
        sheetScrim.visibility = View.VISIBLE

        thread(isDaemon = true) {
            try {
                val info = Engine.getInfo(u, "", smartDns = true)
                val title = info.optString("title").ifBlank { activeTitleHint }
                val site = info.optString("site", "")
                val hs = mutableListOf<Int>()
                val arr = info.optJSONArray("heights") ?: JSONArray()
                for (i in 0 until arr.length()) {
                    val h = arr.optJSONObject(i)?.optInt("h", 0) ?: 0
                    if (h > 0) hs.add(h)
                }
                mainHandler.post {
                    activeTitleHint = title
                    sheetTitle.text = title
                    sheetMeta.text = listOf(site, "Ready to download in background").filter { it.isNotBlank() }.joinToString(" · ")
                    sheetProgress.visibility = View.GONE
                    sheetStartBtn.isEnabled = true
                    sheetStartBtn.alpha = 1f
                    renderSheetChips(hs)
                }
            } catch (e: Throwable) {
                mainHandler.post {
                    sheetProgress.visibility = View.GONE
                    sheetTitle.text = activeTitleHint.ifBlank { "Video Page" }
                    sheetMeta.text = if (detectedStreamUrl.isNotBlank()) {
                        "Direct stream detected below — tap Download Detected Stream"
                    } else {
                        "Could not auto-detect (${e.message?.take(80)})"
                    }
                    sheetStartBtn.isEnabled = true
                    sheetStartBtn.alpha = 1f
                }
            }
        }
    }

    private fun populateFolderSpinner() {
        val list = mutableListOf("General (Downloads)", "Private Vault (Hidden)")
        val folders = Engine.folders()
        for (i in 0 until folders.length()) list.add(folders.optString(i))
        sheetFolderSpinner.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, list)
    }

    private fun renderSheetChips(heights: List<Int>) {
        sheetChipsWrap.removeAllViews()
        val options = mutableListOf<Triple<String, String, String>>()
        options.add(Triple("Best", "video", ""))
        for (h in heights.take(4)) options.add(Triple("${h}p", "video", h.toString()))
        options.add(Triple("MP3", "audio", ""))

        for ((label, m, h) in options) {
            val isSel = selectedMode == m && selectedHeight == h
            val chip = TextView(this).apply {
                text = label
                setTextColor(if (isSel) 0xFF04121A.toInt() else Color.WHITE)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
                setPadding(dp(13), dp(7), dp(13), dp(7))
                background = GradientDrawable().apply {
                    setColor(if (isSel) 0xFF22D3EE.toInt() else 0xFF1C202E.toInt())
                    cornerRadius = dp(99).toFloat()
                    setStroke(dp(1), if (isSel) 0xFF22D3EE.toInt() else 0xFF2E3345.toInt())
                }
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { rightMargin = dp(7) }
                setOnClickListener {
                    selectedMode = m
                    selectedHeight = h
                    renderSheetChips(heights)
                }
            }
            sheetChipsWrap.addView(chip)
        }
    }

    private fun startSheetDownload(useDirectStream: Boolean) {
        val targetUrl = if (useDirectStream && detectedStreamUrl.isNotBlank()) detectedStreamUrl else activeAnalyzeUrl
        val selPos = sheetFolderSpinner.selectedItemPosition
        val isVault = selPos == 1
        val folder = if (selPos >= 2) sheetFolderSpinner.selectedItem.toString() else ""
        Engine.startJob(
            url = targetUrl,
            mode = selectedMode,
            height = selectedHeight,
            abr = selectedAbr,
            opts = Engine.Opts(
                fast = true,
                smartDns = true,
                folder = folder,
                vault = isVault
            ),
            titleHint = activeTitleHint
        )
        sheetScrim.visibility = View.GONE
        Toast.makeText(
            this,
            if (isVault) "Downloading to Private Vault..." else "Download started in background!",
            Toast.LENGTH_SHORT
        ).show()
    }

    private fun navigate(raw: String) {
        val q = raw.trim()
        if (q.isEmpty()) return
        val url = when {
            q.startsWith("http://") || q.startsWith("https://") -> q
            q.contains(".") && !q.contains(" ") -> "https://$q"
            else -> "https://www.google.com/search?q=" + URLEncoder.encode(q, "UTF-8")
        }
        onNavigatedUrl(url, url)
        web.loadUrl(url)
    }

    private fun getCustomShortcuts(): JSONArray {
        val raw = prefs().getString("shortcuts", "[]") ?: "[]"
        return try { JSONArray(raw) } catch (_: Throwable) { JSONArray() }
    }

    private fun saveCustomShortcuts(arr: JSONArray) {
        prefs().edit().putString("shortcuts", arr.toString()).apply()
    }

    private fun loadStartPage() {
        currentUrl = ""
        urlInput.setText("")
        updateSecurityIcon("")
        updateBottomBarForPage(false)
        val customJson = getCustomShortcuts().toString()
        val historyJson = if (hideRecentOnStart) "[]" else getHistoryList().toString()
        val hideRecFlag = if (hideRecentOnStart) "true" else "false"
        val html = """
<!doctype html><html><head><meta name="viewport" content="width=device-width,initial-scale=1,user-scalable=no">
<style>
*{box-sizing:border-box;-webkit-tap-highlight-color:transparent}
body{margin:0;background:#0b0c10;color:#eef2ff;font-family:system-ui,-apple-system,sans-serif;padding:16px 14px 112px}
.brand-row{display:flex;align-items:center;justify-content:space-between;margin:2px 2px 14px}
.brand{font-size:24px;font-weight:800;letter-spacing:-.6px}
.g1{color:#4285F4}.g2{color:#EA4335}.g3{color:#FBBC05}.g4{color:#4285F4}.g5{color:#34A853}
.brand small{color:#e2e8f0;font-weight:600;font-size:18px;margin-left:3px}
.hub-pill{display:flex;align-items:center;gap:6px;background:rgba(56,189,248,.12);border:1px solid rgba(56,189,248,.32);color:#38bdf8;border-radius:99px;padding:6px 12px;font-size:11.5px;font-weight:700}
.sec-h{display:flex;align-items:center;justify-content:space-between;margin:16px 2px 9px}
.sec-h h3{font-size:11.5px;letter-spacing:.8px;text-transform:uppercase;color:#8b93ab;margin:0;font-weight:700}
.sec-acts{display:flex;align-items:center;gap:10px}
.sec-h span{font-size:11px;color:#38bdf8;font-weight:600}
.sec-h span.muted{color:#7d869e}
.grid{display:grid;grid-template-columns:repeat(4,1fr);gap:9px}
.tile{position:relative;display:flex;flex-direction:column;align-items:center;gap:6px;text-decoration:none;background:#131620;border:1px solid #212636;border-radius:15px;padding:11px 4px;color:#e2e8f0;font-size:11px;font-weight:600;text-align:center}
.ico{width:38px;height:38px;border-radius:12px;display:grid;place-items:center;background:#1b2030;overflow:hidden}
.ico img{width:22px;height:22px;border-radius:5px}
.del{position:absolute;top:4px;right:5px;width:16px;height:16px;display:grid;place-items:center;color:#64748b}
.exp-strip{display:flex;gap:7px;overflow-x:auto;padding-bottom:4px;scrollbar-width:none}
.exp-strip::-webkit-scrollbar{display:none}
.exp-chip{display:flex;align-items:center;gap:5px;padding:7px 12px;border-radius:12px;background:#131620;border:1px solid #22283a;color:#cbd5e1;font-size:11.5px;font-weight:600;white-space:nowrap}
.rec-row{display:flex;gap:9px;overflow-x:auto;padding-bottom:4px;scrollbar-width:none}
.rec-row::-webkit-scrollbar{display:none}
.rec-card{position:relative;flex:0 0 150px;background:#131620;border:1px solid #212636;border-radius:14px;padding:10px;text-decoration:none;color:#e2e8f0;display:flex;flex-direction:column;gap:5px}
.rec-x{position:absolute;top:6px;right:7px;color:#64748b;font-size:11px;padding:2px 4px}
.rec-top{display:flex;align-items:center;gap:6px;font-size:10.5px;color:#8b93ab;padding-right:16px}
.rec-top img{width:14px;height:14px;border-radius:4px}
.rec-top span{white-space:nowrap;overflow:hidden;text-overflow:ellipsis}
.rec-t{font-size:12px;font-weight:600;line-height:1.25;display:-webkit-box;-webkit-line-clamp:2;-webkit-box-orient:vertical;overflow:hidden}
.cats{display:flex;gap:7px;overflow-x:auto;margin-bottom:10px;scrollbar-width:none}
.cats::-webkit-scrollbar{display:none}
.cat{border:1px solid #252c40;background:#131620;color:#94a3b8;border-radius:99px;padding:6px 12px;font-size:11.5px;font-weight:600;white-space:nowrap}
.cat.on{background:#38bdf8;color:#05101a;border-color:#38bdf8}
.slider-wrap{position:relative;overflow:hidden;border-radius:15px;border:1px solid #253048;background:linear-gradient(135deg,#131b2e,#101420);margin-bottom:10px}
.slider-track{display:flex;transition:transform .55s cubic-bezier(.22,.61,.36,1)}
.slide{min-width:100%;padding:13px 14px 10px;text-decoration:none;color:#f8fafc;display:block}
.slide-badge{display:inline-block;font-size:9.5px;font-weight:700;color:#38bdf8;background:rgba(56,189,248,.14);padding:2px 8px;border-radius:99px;margin-bottom:6px}
.slide-title{font-size:14px;font-weight:700;line-height:1.32;margin-bottom:5px}
.slide-meta{font-size:10.5px;color:#8b93ab}
.dots{display:flex;justify-content:center;gap:5px;padding-bottom:9px}
.dot{width:6px;height:6px;border-radius:99px;background:#334155;transition:width .25s,background .25s}
.dot.on{width:16px;background:#38bdf8}
.news-list{display:flex;flex-direction:column;gap:8px}
.news-item{display:block;text-decoration:none;background:#131620;border:1px solid #212636;border-radius:13px;padding:11px 12px;color:#e2e8f0}
.news-src{font-size:10px;color:#38bdf8;font-weight:700;margin-bottom:4px;display:flex;justify-content:space-between}
.news-src em{font-style:normal;color:#64748b;font-weight:500}
.news-t{font-size:12.5px;font-weight:600;line-height:1.35}
</style></head><body>
<div class="brand-row">
  <div class="brand"><span class="g1">D</span><span class="g2">e</span><span class="g3">s</span><span class="g4">h</span><span class="g5">i</span><small>Browser</small></div>
  <div class="hub-pill" onclick="DeshiBrowser.openExplore('')">
    <svg width="13" height="13" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round"><circle cx="12" cy="12" r="10"/><polygon points="16.24 7.76 14.12 14.12 7.76 16.24 9.88 9.88 16.24 7.76"/></svg>
    <span>A-Z Directory</span>
  </div>
</div>

<div class="sec-h"><h3>Quick Shortcuts</h3></div>
<div class="grid" id="grid"></div>

<div class="sec-h"><h3>Explore Categories</h3><span onclick="DeshiBrowser.openExplore('')">All 38 →</span></div>
<div class="exp-strip">
  <div class="exp-chip" onclick="DeshiBrowser.openExplore('ai_chatbots')">AI & Chatbots</div>
  <div class="exp-chip" onclick="DeshiBrowser.openExplore('adult_tubes')">Adult Tubes (18+)</div>
  <div class="exp-chip" onclick="DeshiBrowser.openExplore('video_platforms')">Videos</div>
  <div class="exp-chip" onclick="DeshiBrowser.openExplore('free_tools')">Free Tools</div>
  <div class="exp-chip" onclick="DeshiBrowser.openExplore('entertainment_ott')">OTT & Movies</div>
  <div class="exp-chip" onclick="DeshiBrowser.openExplore('shopping_deals')">Shopping</div>
  <div class="exp-chip" onclick="DeshiBrowser.openExplore('govt_india')">India Govt</div>
  <div class="exp-chip" onclick="DeshiBrowser.openExplore('regional_bengali')">Bengali</div>
</div>

<div id="recSec" style="display:none">
  <div class="sec-h">
    <h3>Recent Pages</h3>
    <div class="sec-acts">
      <span class="muted" onclick="DeshiBrowser.toggleHideRecent()">Hide</span>
      <span onclick="DeshiBrowser.openHistory()">View All</span>
    </div>
  </div>
  <div class="rec-row" id="recRow"></div>
</div>

<div class="sec-h"><h3>Discover · Latest News</h3><span id="newsPulse">Live</span></div>
<div class="cats" id="cats">
  <button class="cat on" onclick="loadCat('top',this)">Top Stories</button>
  <button class="cat" onclick="loadCat('india',this)">India</button>
  <button class="cat" onclick="loadCat('tech',this)">Tech</button>
  <button class="cat" onclick="loadCat('sports',this)">Sports</button>
  <button class="cat" onclick="loadCat('ent',this)">Entertainment</button>
</div>
<div class="slider-wrap" id="sliderWrap" style="display:none">
  <div class="slider-track" id="sliderTrack"></div>
  <div class="dots" id="sliderDots"></div>
</div>
<div class="news-list" id="newsList"><div style="color:#64748b;font-size:12px;padding:12px">Loading latest news...</div></div>

<script>
const BUILTIN=[
  {n:'YouTube',u:'https://m.youtube.com',svg:'<svg viewBox="0 0 24 24" width="22" height="22"><rect width="24" height="17" y="3.5" rx="4" fill="#FF0000"/><polygon points="10,8.5 16,12 10,15.5" fill="#fff"/></svg>'},
  {n:'Instagram',u:'https://www.instagram.com',svg:'<svg viewBox="0 0 24 24" width="22" height="22"><defs><linearGradient id="ig" x1="0" y1="1" x2="1" y2="0"><stop offset="0" stop-color="#f58529"/><stop offset=".5" stop-color="#dd2a7b"/><stop offset="1" stop-color="#8134af"/></linearGradient></defs><rect width="20" height="20" x="2" y="2" rx="5.5" fill="url(#ig)"/><circle cx="12" cy="12" r="4.2" fill="none" stroke="#fff" stroke-width="2"/><circle cx="17.2" cy="6.8" r="1.2" fill="#fff"/></svg>'},
  {n:'Facebook',u:'https://m.facebook.com',svg:'<svg viewBox="0 0 24 24" width="22" height="22"><circle cx="12" cy="12" r="10.5" fill="#1877F2"/><path d="M13.5 19v-6.2h2.1l.3-2.4h-2.4V8.9c0-.7.2-1.2 1.2-1.2h1.3V5.5c-.2 0-1-.1-1.9-.1-1.9 0-3.2 1.1-3.2 3.3v1.7H8.8v2.4h2.1V19h2.6z" fill="#fff"/></svg>'},
  {n:'X',u:'https://x.com',svg:'<svg viewBox="0 0 24 24" width="20" height="20"><rect width="22" height="22" x="1" y="1" rx="6" fill="#000"/><path d="M16.8 5h2.3l-5 5.8L20 19h-4.6l-3.6-4.7L7.6 19H5.3l5.4-6.2L5 5h4.7l3.2 4.3L16.8 5zm-.8 12.6h1.3L8.9 6.3H7.5l8.5 11.3z" fill="#fff"/></svg>'},
  {n:'Google',u:'https://www.google.com',svg:'<svg viewBox="0 0 24 24" width="20" height="20"><circle cx="12" cy="12" r="10" fill="#fff"/><path d="M12 10.5v3.2h4.5c-.2 1.1-1.3 3.2-4.5 3.2a5 5 0 1 1 0-10c1.4 0 2.4.6 3 1.2l2.1-2A8 8 0 1 0 12 20c4.6 0 7.7-3.2 7.7-7.8 0-.5 0-1-.1-1.7H12z" fill="#4285F4"/></svg>'}
];
let CUSTOM=$customJson;
let HIST=$historyJson;
let HIDE_REC=$hideRecFlag;
function renderShortcuts(){
  const g=document.getElementById('grid');g.innerHTML='';
  BUILTIN.forEach(it=>{
    const a=document.createElement('a');a.className='tile';a.href=it.u;
    a.innerHTML='<div class="ico">'+it.svg+'</div><span>'+it.n+'</span>';
    g.appendChild(a);
  });
  CUSTOM.forEach((it,idx)=>{
    const a=document.createElement('a');a.className='tile';a.href=it.u;
    const dom=it.u.replace(/^https?:\/\//,'').split('/')[0];
    a.innerHTML='<span class="del" onclick="event.preventDefault();event.stopPropagation();DeshiBrowser.removeShortcut('+idx+')"><svg width="11" height="11" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2.2"><line x1="18" y1="6" x2="6" y2="18"/><line x1="6" y1="6" x2="18" y2="18"/></svg></span><div class="ico"><img src="https://www.google.com/s2/favicons?sz=128&domain='+encodeURIComponent(dom)+'" onerror="this.style.display=\'none\'"></div><span></span>';
    a.querySelector('span:last-child').textContent=it.n;
    g.appendChild(a);
  });
  const add=document.createElement('div');add.className='tile';add.style.borderStyle='dashed';add.style.color='#38bdf8';
  add.innerHTML='<div class="ico" style="color:#38bdf8"><svg width="18" height="18" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round"><line x1="12" y1="5" x2="12" y2="19"/><line x1="5" y1="12" x2="19" y2="12"/></svg></div><span>Add</span>';
  add.onclick=()=>DeshiBrowser.addShortcutPrompt();
  g.appendChild(add);
}
function renderRecent(){
  if(HIDE_REC||!HIST||!HIST.length)return;
  document.getElementById('recSec').style.display='block';
  const row=document.getElementById('recRow');row.innerHTML='';
  HIST.slice(0,8).forEach((h,idx)=>{
    const dom=h.u.replace(/^https?:\/\//,'').split('/')[0];
    const a=document.createElement('a');a.className='rec-card';a.href=h.u;
    a.innerHTML='<span class="rec-x" onclick="event.preventDefault();event.stopPropagation();DeshiBrowser.removeHistoryItem('+idx+')">✕</span><div class="rec-top"><img src="https://www.google.com/s2/favicons?sz=64&domain='+encodeURIComponent(dom)+'" onerror="this.style.display=\'none\'"><span></span></div><div class="rec-t"></div>';
    a.querySelector('.rec-top span').textContent=dom;
    a.querySelector('.rec-t').textContent=h.t||dom;
    row.appendChild(a);
  });
}
let slideIdx=0,slideCount=0,slideTimer=null;
function goSlide(i){
  if(!slideCount)return;
  slideIdx=(i+slideCount)%slideCount;
  document.getElementById('sliderTrack').style.transform='translateX(-'+(slideIdx*100)+'%)';
  document.querySelectorAll('#sliderDots .dot').forEach((d,idx)=>d.classList.toggle('on',idx===slideIdx));
}
function loadCat(cat,btn){
  document.querySelectorAll('#cats .cat').forEach(c=>c.classList.remove('on'));
  if(btn)btn.classList.add('on');
  DeshiBrowser.fetchNews(cat);
}
window.__onNewsLoaded=function(raw){
  try{
    const data=typeof raw==='string'?JSON.parse(raw):raw;
    const items=(data&&data.items)||[];
    const top=items.slice(0,5), rest=items.slice(5);
    const sw=document.getElementById('sliderWrap'), st=document.getElementById('sliderTrack'), sd=document.getElementById('sliderDots');
    if(top.length){
      sw.style.display='block';
      st.innerHTML='';sd.innerHTML='';
      top.forEach((n,i)=>{
        const a=document.createElement('a');a.className='slide';a.href=n.url;
        a.innerHTML='<div class="slide-badge">TRENDING · '+(n.source||'NEWS')+'</div><div class="slide-title"></div><div class="slide-meta">'+(n.time||'Today')+'</div>';
        a.querySelector('.slide-title').textContent=n.title;
        st.appendChild(a);
        const dot=document.createElement('div');dot.className='dot'+(i===0?' on':'');
        dot.onclick=()=>goSlide(i);
        sd.appendChild(dot);
      });
      slideCount=top.length;slideIdx=0;goSlide(0);
      if(slideTimer)clearInterval(slideTimer);
      slideTimer=setInterval(()=>goSlide(slideIdx+1),3800);
    }
    const nl=document.getElementById('newsList');nl.innerHTML='';
    (rest.length?rest:top).forEach(n=>{
      const a=document.createElement('a');a.className='news-item';a.href=n.url;
      a.innerHTML='<div class="news-src"><span></span><em>'+(n.time||'')+'</em></div><div class="news-t"></div>';
      a.querySelector('.news-src span').textContent=n.source||'News';
      a.querySelector('.news-t').textContent=n.title;
      nl.appendChild(a);
    });
  }catch(e){}
};
renderShortcuts();
renderRecent();
DeshiBrowser.fetchNews('top');
</script></body></html>
        """.trimIndent()
        web.loadDataWithBaseURL("https://deshi.local/", html, "text/html", "utf-8", null)
    }

    inner class BrowserBridge {
        @JavascriptInterface
        fun navigate(q: String) {
            runOnUiThread { this@BrowserActivity.navigate(q) }
        }

        @JavascriptInterface
        fun openHistory() {
            runOnUiThread { showHistoryOrBookmarksSheet(isBookmarks = false) }
        }

        @JavascriptInterface
        fun openExplore(catId: String) {
            runOnUiThread { openExploreHub(catId.ifBlank { null }) }
        }

        @JavascriptInterface
        fun toggleHideRecent() {
            runOnUiThread {
                hideRecentOnStart = !hideRecentOnStart
                prefs().edit().putBoolean("hide_recent_start", hideRecentOnStart).apply()
                loadStartPage()
            }
        }

        @JavascriptInterface
        fun removeHistoryItem(idx: Int) {
            runOnUiThread {
                val arr = getHistoryList()
                val out = JSONArray()
                for (i in 0 until arr.length()) if (i != idx) out.put(arr.get(i))
                prefs().edit().putString("history", out.toString()).apply()
                loadStartPage()
            }
        }

        @JavascriptInterface
        fun fetchNews(cat: String) {
            thread(isDaemon = true) {
                val res = LocalServer.fetchNewsFeed(cat)
                mainHandler.post {
                    web.evaluateJavascript("window.__onNewsLoaded && window.__onNewsLoaded(${JSONObject.quote(res.toString())})", null)
                }
            }
        }

        @JavascriptInterface
        fun addShortcutPrompt() {
            runOnUiThread {
                val box = LinearLayout(this@BrowserActivity).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding(dp(20), dp(12), dp(20), dp(4))
                }
                val nameInp = EditText(this@BrowserActivity).apply { hint = "Site name (e.g. Reddit)" }
                val urlInp = EditText(this@BrowserActivity).apply { hint = "URL (e.g. https://reddit.com)" }
                box.addView(nameInp)
                box.addView(urlInp)
                AlertDialog.Builder(this@BrowserActivity)
                    .setTitle("Add Shortcut")
                    .setView(box)
                    .setPositiveButton("Save") { _, _ ->
                        val n = nameInp.text.toString().trim()
                        var u = urlInp.text.toString().trim()
                        if (n.isNotEmpty() && u.isNotEmpty()) {
                            if (!u.startsWith("http")) u = "https://$u"
                            val arr = getCustomShortcuts()
                            arr.put(JSONObject().put("n", n).put("u", u))
                            saveCustomShortcuts(arr)
                            loadStartPage()
                        }
                    }
                    .setNegativeButton("Cancel", null)
                    .show()
            }
        }

        @JavascriptInterface
        fun removeShortcut(idx: Int) {
            runOnUiThread {
                val arr = getCustomShortcuts()
                val out = JSONArray()
                for (i in 0 until arr.length()) if (i != idx) out.put(arr.get(i))
                saveCustomShortcuts(out)
                loadStartPage()
            }
        }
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
        when {
            exploreOverlay.visibility == View.VISIBLE -> exploreOverlay.visibility = View.GONE
            tabOverlay.visibility == View.VISIBLE -> tabOverlay.visibility = View.GONE
            menuOverlay.visibility == View.VISIBLE -> menuOverlay.visibility = View.GONE
            listOverlay.visibility == View.VISIBLE -> listOverlay.visibility = View.GONE
            sheetScrim.visibility == View.VISIBLE -> sheetScrim.visibility = View.GONE
            findBar.visibility == View.VISIBLE -> {
                web.clearMatches()
                findBar.visibility = View.GONE
            }
            web.canGoBack() -> web.goBack()
            currentUrl.isNotBlank() -> loadStartPage()
            else -> super.onBackPressed()
        }
    }

    override fun onDestroy() {
        saveSessionState()
        mainHandler.removeCallbacksAndMessages(null)
        super.onDestroy()
    }

    // Unified Icon Helpers
    private fun makeIconBtn(resId: Int, iconDp: Int, tint: Int, boxDp: Int = 34, onClick: () -> Unit): FrameLayout {
        return FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(dp(boxDp), dp(boxDp))
            setOnClickListener { onClick() }
            addView(ImageView(this@BrowserActivity).apply {
                setImageResource(resId)
                setColorFilter(tint)
                layoutParams = FrameLayout.LayoutParams(dp(iconDp), dp(iconDp), Gravity.CENTER)
            })
        }
    }

    private fun makeQuickActionBtn(
        resId: Int,
        label: String,
        enabled: Boolean,
        tintOverride: Int? = null,
        onClick: () -> Unit
    ): LinearLayout {
        return LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            alpha = if (enabled) 1f else 0.35f
            isEnabled = enabled
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            setOnClickListener { if (enabled) onClick() }
            addView(FrameLayout(this@BrowserActivity).apply {
                background = GradientDrawable().apply {
                    setColor(0xFF1B2030.toInt())
                    cornerRadius = dp(13).toFloat()
                    setStroke(dp(1), 0xFF282F44.toInt())
                }
                layoutParams = LinearLayout.LayoutParams(dp(44), dp(42)).apply { bottomMargin = dp(5) }
                addView(ImageView(this@BrowserActivity).apply {
                    setImageResource(resId)
                    setColorFilter(tintOverride ?: 0xFFE2E8F0.toInt())
                    layoutParams = FrameLayout.LayoutParams(dp(19), dp(19), Gravity.CENTER)
                })
            })
            addView(TextView(this@BrowserActivity).apply {
                text = label
                setTextColor(0xFF94A3B8.toInt())
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f)
                setTypeface(null, Typeface.BOLD)
            })
        }
    }

    private fun makeHeaderChip(resId: Int, label: String, active: Boolean, onClick: () -> Unit): LinearLayout {
        return LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(10), dp(6), dp(10), dp(6))
            background = GradientDrawable().apply {
                setColor(if (active) 0x2638BDF8 else 0xFF1A1F2E.toInt())
                cornerRadius = dp(99).toFloat()
                setStroke(dp(1), if (active) 0xFF38BDF8.toInt() else 0xFF2B3246.toInt())
            }
            setOnClickListener { onClick() }
            addView(ImageView(this@BrowserActivity).apply {
                setImageResource(resId)
                setColorFilter(if (active) 0xFF38BDF8.toInt() else 0xFF94A3B8.toInt())
                layoutParams = LinearLayout.LayoutParams(dp(14), dp(14)).apply { rightMargin = dp(5) }
            })
            addView(TextView(this@BrowserActivity).apply {
                text = label
                setTextColor(if (active) 0xFF38BDF8.toInt() else 0xFFCBD5E1.toInt())
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
                setTypeface(null, Typeface.BOLD)
            })
        }
    }

    private fun makeActionPill(resId: Int, label: String, bgColor: Int, fgColor: Int, onClick: () -> Unit): LinearLayout {
        return LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(dp(18), dp(11), dp(20), dp(11))
            background = GradientDrawable().apply {
                setColor(bgColor)
                cornerRadius = dp(99).toFloat()
            }
            setOnClickListener { onClick() }
            addView(ImageView(this@BrowserActivity).apply {
                setImageResource(resId)
                setColorFilter(fgColor)
                layoutParams = LinearLayout.LayoutParams(dp(16), dp(16)).apply { rightMargin = dp(7) }
            })
            addView(TextView(this@BrowserActivity).apply {
                text = label
                setTextColor(fgColor)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                setTypeface(null, Typeface.BOLD)
            })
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
