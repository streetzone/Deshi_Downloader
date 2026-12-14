package com.streetzone.deshidownloader

import android.annotation.SuppressLint
import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.TextUtils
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
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder
import java.util.Collections
import kotlin.concurrent.thread

/**
 * Chrome-style In-App Browser with:
 * - Material-You dark pill omnibox, lock indicator, live Link Extractor, Tab Switcher, Chrome Menu
 * - Chrome Start Page: Google-style search pill, Quick Shortcuts, Recent Pages, auto-sliding Latest News
 * - Full state persistence (last URL, multi-tab list, Browser History, Clear All Data)
 * - Live DOM + network-sniffed stream extraction passed directly to LinkExtractorActivity
 */
class BrowserActivity : Activity() {

    data class TabEntry(var url: String, var title: String)

    private lateinit var web: WebView
    private lateinit var urlInput: EditText
    private lateinit var lockIcon: TextView
    private lateinit var tabCountBtn: TextView
    private lateinit var progBar: ProgressBar
    private lateinit var dlFabText: TextView

    // In-Browser Download Bottom Sheet
    private lateinit var sheetScrim: FrameLayout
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

    private val mobileUa =
        "Mozilla/5.0 (Linux; Android 14; Mobile) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Mobile Safari/537.36"
    private val desktopUa =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Safari/537.36"

    private var selectedMode = "video"
    private var selectedHeight = ""
    private var selectedAbr = "192"
    private var activeAnalyzeUrl = ""
    private var activeTitleHint = ""

    private val queuePoll = object : Runnable {
        override fun run() {
            val active = Engine.jobs.values.count { it.status == "running" || it.status == "queued" }
            dlFabText.text = if (active > 0) "Download ($active)" else "Download"
            mainHandler.postDelayed(this, 1200)
        }
    }

    private fun prefs() = getSharedPreferences("deshi_browser", MODE_PRIVATE)

    @SuppressLint("SetJavaScriptEnabled", "JavascriptInterface")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = 0xFF141720.toInt()
        window.navigationBarColor = 0xFF0B0C10.toInt()

        val root = FrameLayout(this).apply { setBackgroundColor(0xFF0B0C10.toInt()) }
        val mainCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        }

        // Chrome-style Top Bar
        val topBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(6), dp(8), dp(6), dp(8))
            setBackgroundColor(0xFF141720.toInt())
        }

        val homeBtn = makeTopBtn("⌂", 18f) {
            updateActiveTab("", "New Tab")
            loadStartPage()
        }

        // Chrome Pill Omnibox
        val omnibox = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(10), dp(4), dp(8), dp(4))
            background = GradientDrawable().apply {
                setColor(0xFF222634.toInt())
                cornerRadius = dp(99).toFloat()
                setStroke(dp(1), 0xFF31374A.toInt())
            }
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                leftMargin = dp(4)
                rightMargin = dp(4)
            }
        }

        lockIcon = TextView(this).apply {
            text = "🌐"
            textSize = 13f
            setPadding(0, 0, dp(6), 0)
        }

        urlInput = EditText(this).apply {
            hint = "Search Google or type URL"
            setHintTextColor(0xFF8B93AB.toInt())
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
            setSingleLine(true)
            setSelectAllOnFocus(true)
            background = null
            imeOptions = EditorInfo.IME_ACTION_GO
            setPadding(0, dp(4), dp(4), dp(4))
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

        val refreshBtn = TextView(this).apply {
            text = "↻"
            setTextColor(0xFFCBD5E1.toInt())
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            setPadding(dp(6), dp(2), dp(4), dp(2))
            setOnClickListener {
                if (currentUrl.isBlank()) loadStartPage() else web.reload()
            }
        }

        omnibox.addView(lockIcon)
        omnibox.addView(urlInput)
        omnibox.addView(refreshBtn)

        // Live Extract Links Button
        val extractBtn = TextView(this).apply {
            text = "🔗"
            textSize = 15f
            gravity = Gravity.CENTER
            setPadding(dp(8), dp(6), dp(8), dp(6))
            background = GradientDrawable().apply {
                setColor(0xFF172536.toInt())
                cornerRadius = dp(10).toFloat()
                setStroke(dp(1), 0xFF38BDF8.toInt())
            }
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { rightMargin = dp(4) }
            setOnClickListener { launchLiveLinkExtractor() }
        }

        // Chrome Tab Counter Badge
        tabCountBtn = TextView(this).apply {
            text = "1"
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
            setTypeface(null, Typeface.BOLD)
            gravity = Gravity.CENTER
            background = GradientDrawable().apply {
                setColor(Color.TRANSPARENT)
                cornerRadius = dp(6).toFloat()
                setStroke(dp(1.8f).toInt(), 0xFFCBD5E1.toInt())
            }
            layoutParams = LinearLayout.LayoutParams(dp(26), dp(24)).apply {
                leftMargin = dp(2)
                rightMargin = dp(4)
            }
            setOnClickListener { showTabSwitcher() }
        }

        val menuBtn = makeTopBtn("⋮", 20f) { showChromeMenu() }

        topBar.addView(homeBtn)
        topBar.addView(omnibox)
        topBar.addView(extractBtn)
        topBar.addView(tabCountBtn)
        topBar.addView(menuBtn)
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
                mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
                userAgentString = mobileUa
            }
        }
        CookieManager.getInstance().setAcceptCookie(true)
        CookieManager.getInstance().setAcceptThirdPartyCookies(web, true)
        web.addJavascriptInterface(BrowserBridge(), "DeshiBrowser")

        web.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                val u = request.url.toString()
                if (u.startsWith("http://") || u.startsWith("https://")) return false
                return true
            }

            override fun shouldInterceptRequest(view: WebView?, request: WebResourceRequest?): WebResourceResponse? {
                val u = request?.url?.toString() ?: return null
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
                    recordHistory(url, view?.title ?: url)
                } else if (url?.startsWith("https://deshi.local") == true) {
                    currentUrl = ""
                    urlInput.setText("")
                    lockIcon.text = "🌐"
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

        // Bottom Floating Matte Bar
        val bottomBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(dp(10), dp(8), dp(10), dp(8))
            background = GradientDrawable().apply {
                setColor(0xEE141720.toInt())
                cornerRadius = dp(99).toFloat()
                setStroke(dp(1), 0xFF2D3346.toInt())
            }
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            ).apply {
                bottomMargin = dp(16)
            }
        }

        dlFabText = TextView(this).apply {
            text = "Download"
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
            setPadding(dp(18), dp(10), dp(18), dp(10))
            background = GradientDrawable().apply {
                setColor(0xFF0E7490.toInt())
                cornerRadius = dp(99).toFloat()
            }
            setOnClickListener { openDownloadSheet() }
        }

        val extractPillBtn = TextView(this).apply {
            text = "Extract Links"
            setTextColor(0xFF38BDF8.toInt())
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            setPadding(dp(13), dp(10), dp(13), dp(10))
            background = GradientDrawable().apply {
                setColor(0xFF132238.toInt())
                cornerRadius = dp(99).toFloat()
                setStroke(dp(1), 0x6638BDF8)
            }
            setOnClickListener { launchLiveLinkExtractor() }
        }

        bottomBar.addView(dlFabText)
        bottomBar.addView(spacer(8))
        bottomBar.addView(extractPillBtn)
        root.addView(bottomBar)

        sheetScrim = buildDownloadSheet()
        sheetScrim.visibility = View.GONE
        root.addView(sheetScrim)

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

    private fun onNavigatedUrl(url: String, title: String) {
        if (currentUrl != url) {
            detectedStreamUrl = ""
            sniffedStreams.clear()
        }
        currentUrl = url
        if (!urlInput.hasFocus()) urlInput.setText(url)
        lockIcon.text = if (url.startsWith("https://")) "🔒" else "⚠"
        updateActiveTab(url, title.ifBlank { url })
        saveSessionState()
    }

    private fun launchLiveLinkExtractor() {
        val liveUrl = web.url?.takeIf { it.startsWith("http") && !it.startsWith("https://deshi.local") } ?: currentUrl
        if (liveUrl.isBlank()) {
            val i = Intent(this, LinkExtractorActivity::class.java)
            startActivity(i)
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

  // 1. Live <video> and <source> elements
  document.querySelectorAll('video, video source, source').forEach(function(el) {
    var vid = el.tagName === 'VIDEO' ? el : el.closest('video');
    var src = el.currentSrc || el.src || el.getAttribute('src') || el.getAttribute('data-src') || el.getAttribute('data-url') || el.getAttribute('data-video');
    if (src && !src.startsWith('blob:')) {
      var isCardPrev = vid && ((vid.muted && vid.loop && !vid.controls) || prevRx.test(src));
      var b = detectMediaBadge(src) || 'MP4';
      if (isCardPrev) {
        pushItem(src, 'Hover Preview Clip', 'PREVIEW', 'PREV', 10);
      } else {
        pushItem(src, el.getAttribute('title') || document.title || 'Main Player Video', 'VIDEO', b, b === 'M3U8' ? 120 : 95);
      }
    }
  });

  // 2. Embeds / iframes
  document.querySelectorAll('iframe, embed').forEach(function(el) {
    var src = el.src || el.getAttribute('data-src') || el.getAttribute('data-url');
    if (src) pushItem(src, el.title || 'Embedded Player', 'EMBED', 'EMBED', 60);
  });

  // 3. Clickable video cards & links (<a>, [data-href], [data-url], [data-video], [onclick])
  document.querySelectorAll('a[href], [data-href], [data-url], [data-video], [data-link], [onclick]').forEach(function(el) {
    var href = el.getAttribute('href') || el.getAttribute('data-href') || el.getAttribute('data-url') || el.getAttribute('data-video') || el.getAttribute('data-link') || '';
    if (!href && el.getAttribute('onclick')) {
      var oc = el.getAttribute('onclick');
      var m = oc.match(/['"](https?:\/\/[^'"]+|\/[^'"]+)['"]/);
      if (m) href = m[1];
    }
    if (!href) return;
    if (junkPathRx.test(href)) return;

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

  // 4. Performance API sniffed resources & inline <script> stream URLs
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
                tabs.add(TabEntry(o.optString("u"), o.optString("t", "New Tab")))
            }
        } catch (_: Throwable) {}
        if (tabs.isEmpty()) tabs.add(TabEntry("", "New Tab"))
        activeTabIndex = prefs().getInt("active_tab", 0).coerceIn(0, tabs.lastIndex)
        tabCountBtn.text = tabs.size.toString()
    }

    private fun updateActiveTab(url: String, title: String) {
        if (tabs.isEmpty()) tabs.add(TabEntry(url, title))
        val idx = activeTabIndex.coerceIn(0, tabs.lastIndex)
        tabs[idx].url = url
        tabs[idx].title = title.ifBlank { if (url.isBlank()) "New Tab" else url }
        tabCountBtn.text = tabs.size.toString()
    }

    private fun saveSessionState() {
        val arr = JSONArray()
        for (t in tabs) {
            arr.put(JSONObject().put("u", t.url).put("t", t.title))
        }
        prefs().edit()
            .putString("last_url", currentUrl)
            .putString("tabs_json", arr.toString())
            .putInt("active_tab", activeTabIndex)
            .apply()
    }

    private fun showTabSwitcher() {
        val labels = tabs.mapIndexed { idx, t ->
            val mark = if (idx == activeTabIndex) "● " else ""
            val name = t.title.ifBlank { "New Tab" }.take(38)
            val sub = if (t.url.isBlank()) "Start Page" else t.url.removePrefix("https://").removePrefix("http://").take(42)
            "$mark$name\n   $sub"
        }.toMutableList()
        labels.add("＋ Open New Tab")

        AlertDialog.Builder(this)
            .setTitle("Tabs (${tabs.size})")
            .setItems(labels.toTypedArray()) { _, which ->
                if (which == tabs.size) {
                    tabs.add(TabEntry("", "New Tab"))
                    activeTabIndex = tabs.lastIndex
                    tabCountBtn.text = tabs.size.toString()
                    saveSessionState()
                    loadStartPage()
                } else {
                    activeTabIndex = which
                    saveSessionState()
                    val u = tabs[which].url
                    if (u.isBlank()) loadStartPage() else navigate(u)
                }
            }
            .setNeutralButton("Close Current") { _, _ ->
                if (tabs.size > 1) {
                    tabs.removeAt(activeTabIndex)
                    activeTabIndex = (activeTabIndex - 1).coerceAtLeast(0)
                } else {
                    tabs[0] = TabEntry("", "New Tab")
                    activeTabIndex = 0
                }
                tabCountBtn.text = tabs.size.toString()
                saveSessionState()
                val u = tabs[activeTabIndex].url
                if (u.isBlank()) loadStartPage() else navigate(u)
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun showChromeMenu() {
        val desktopLabel = if (isDesktopMode) "✓ Desktop Site" else "🖥 Desktop Site"
        val items = arrayOf(
            "＋ New Tab",
            "‹ Back Page",
            "› Forward Page",
            "🔗 Extract Page Links",
            "🕒 History",
            desktopLabel,
            "🍪 Save Site Cookies",
            "🗑 Clear All Browser Data",
            "✕ Exit to Deshi Downloader"
        )
        AlertDialog.Builder(this)
            .setTitle("Chrome Menu")
            .setItems(items) { _, which ->
                when (which) {
                    0 -> {
                        tabs.add(TabEntry("", "New Tab"))
                        activeTabIndex = tabs.lastIndex
                        tabCountBtn.text = tabs.size.toString()
                        saveSessionState()
                        loadStartPage()
                    }
                    1 -> if (web.canGoBack()) web.goBack() else loadStartPage()
                    2 -> if (web.canGoForward()) web.goForward()
                    3 -> launchLiveLinkExtractor()
                    4 -> showHistoryDialog()
                    5 -> {
                        isDesktopMode = !isDesktopMode
                        web.settings.userAgentString = if (isDesktopMode) desktopUa else mobileUa
                        Toast.makeText(this, if (isDesktopMode) "Desktop mode ON" else "Mobile mode ON", Toast.LENGTH_SHORT).show()
                        if (currentUrl.isNotBlank()) web.reload()
                    }
                    6 -> saveCookiesForUrl(currentUrl.ifBlank { web.url ?: "https://youtube.com" }, silent = false)
                    7 -> confirmClearAllData()
                    8 -> finish()
                }
            }
            .show()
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

    private fun showHistoryDialog() {
        val arr = getHistoryList()
        if (arr.length() == 0) {
            Toast.makeText(this, "Browser history is empty", Toast.LENGTH_SHORT).show()
            return
        }
        val labels = Array(arr.length()) { i ->
            val o = arr.getJSONObject(i)
            val t = o.optString("t", "Page").take(36)
            val u = o.optString("u", "").removePrefix("https://").removePrefix("http://").take(44)
            "$t\n$u"
        }
        AlertDialog.Builder(this)
            .setTitle("History (${arr.length()})")
            .setItems(labels) { _, which ->
                val u = arr.getJSONObject(which).optString("u")
                if (u.isNotBlank()) navigate(u)
            }
            .setNeutralButton("Clear History") { _, _ ->
                prefs().edit().remove("history").apply()
                Toast.makeText(this, "History cleared", Toast.LENGTH_SHORT).show()
                if (currentUrl.isBlank()) loadStartPage()
            }
            .setNegativeButton("Close", null)
            .show()
    }

    private fun confirmClearAllData() {
        AlertDialog.Builder(this)
            .setTitle("Clear All Browser Data?")
            .setMessage("This will clear browser history, cookies, cache, form data, and open tabs.")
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
            maxLines = 2
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        val closeSheet = TextView(this).apply {
            text = "✕"
            setTextColor(0xFF9CA3AF.toInt())
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            setPadding(dp(10), dp(4), dp(4), dp(4))
            setOnClickListener { scrim.visibility = View.GONE }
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
        lockIcon.text = "🌐"
        val customJson = getCustomShortcuts().toString()
        val historyJson = getHistoryList().toString()
        val html = """
<!doctype html><html><head><meta name="viewport" content="width=device-width,initial-scale=1">
<style>
*{box-sizing:border-box}
body{margin:0;background:#0b0c10;color:#eef2ff;font-family:system-ui,-apple-system,sans-serif;padding:18px 14px 98px}
.brand{text-align:center;font-size:30px;font-weight:800;letter-spacing:-.8px;margin:8px 0 16px}
.g1{color:#4285F4}.g2{color:#EA4335}.g3{color:#FBBC05}.g4{color:#4285F4}.g5{color:#34A853}.g6{color:#EA4335}
.sbox{display:flex;align-items:center;gap:8px;background:#1e222e;border:1px solid #2e3447;border-radius:99px;padding:6px 6px 6px 16px;margin-bottom:22px;box-shadow:0 8px 24px rgba(0,0,0,.35)}
.sbox input{flex:1;min-width:0;background:none;border:0;outline:0;color:#fff;font-size:14.5px}
.sbox button{border:0;border-radius:99px;background:#38bdf8;color:#06101c;font-weight:800;padding:9px 16px;font-size:13px}
.sec-h{display:flex;align-items:center;justify-content:space-between;margin:18px 2px 10px}
.sec-h h3{font-size:12px;letter-spacing:.9px;text-transform:uppercase;color:#94a3b8;margin:0}
.sec-h span{font-size:11px;color:#38bdf8;font-weight:600}
.grid{display:grid;grid-template-columns:repeat(4,1fr);gap:10px}
.tile{position:relative;display:flex;flex-direction:column;align-items:center;gap:7px;text-decoration:none;background:#131620;border:1px solid #222738;border-radius:16px;padding:12px 4px;color:#e2e8f0;font-size:11px;font-weight:600;text-align:center}
.ico{width:40px;height:40px;border-radius:50%;display:grid;place-items:center;background:#1b2030;overflow:hidden}
.ico img{width:24px;height:24px;border-radius:6px}
.del{position:absolute;top:4px;right:6px;font-size:10px;color:#64748b}
.rec-row{display:flex;gap:10px;overflow-x:auto;padding-bottom:6px;scrollbar-width:none}
.rec-row::-webkit-scrollbar{display:none}
.rec-card{flex:0 0 148px;background:#131620;border:1px solid #23283a;border-radius:14px;padding:10px;text-decoration:none;color:#e2e8f0;display:flex;flex-direction:column;gap:5px}
.rec-top{display:flex;align-items:center;gap:6px;font-size:10.5px;color:#94a3b8}
.rec-top img{width:15px;height:15px;border-radius:4px}
.rec-t{font-size:12px;font-weight:600;line-height:1.25;display:-webkit-box;-webkit-line-clamp:2;-webkit-box-orient:vertical;overflow:hidden}
.cats{display:flex;gap:7px;overflow-x:auto;margin-bottom:10px;scrollbar-width:none}
.cats::-webkit-scrollbar{display:none}
.cat{border:1px solid #282f42;background:#131620;color:#94a3b8;border-radius:99px;padding:6px 12px;font-size:11.5px;font-weight:600;white-space:nowrap}
.cat.on{background:#38bdf8;color:#06101c;border-color:#38bdf8}
.slider-wrap{position:relative;overflow:hidden;border-radius:16px;border:1px solid #263048;background:linear-gradient(135deg,#131b2e,#101420);margin-bottom:12px}
.slider-track{display:flex;transition:transform .55s cubic-bezier(.22,.61,.36,1)}
.slide{min-width:100%;padding:15px 16px;text-decoration:none;color:#f8fafc;display:block}
.slide-badge{display:inline-block;font-size:10px;font-weight:700;color:#38bdf8;background:rgba(56,189,248,.14);padding:3px 8px;border-radius:99px;margin-bottom:7px}
.slide-title{font-size:14.5px;font-weight:700;line-height:1.35;margin-bottom:6px}
.slide-meta{font-size:11px;color:#94a3b8}
.dots{display:flex;justify-content:center;gap:5px;padding-bottom:10px}
.dot{width:6px;height:6px;border-radius:99px;background:#334155;transition:width .25s,background .25s}
.dot.on{width:16px;background:#38bdf8}
.news-list{display:flex;flex-direction:column;gap:9px}
.news-item{display:block;text-decoration:none;background:#131620;border:1px solid #212636;border-radius:14px;padding:12px 13px;color:#e2e8f0}
.news-src{font-size:10.5px;color:#38bdf8;font-weight:700;margin-bottom:4px;display:flex;justify-content:space-between}
.news-src em{font-style:normal;color:#64748b;font-weight:500}
.news-t{font-size:13px;font-weight:600;line-height:1.35}
</style></head><body>
<div class="brand"><span class="g1">D</span><span class="g2">e</span><span class="g3">s</span><span class="g4">h</span><span class="g5">i</span> <span style="color:#e2e8f0;font-weight:600;font-size:22px">Browser</span></div>
<div class="sbox">
  <input id="sq" type="text" placeholder="Search Google or type web address">
  <button onclick="goSearch()">Go</button>
</div>
<div class="sec-h"><h3>Quick Shortcuts</h3><span onclick="DeshiBrowser.addShortcutPrompt()">+ Add</span></div>
<div class="grid" id="grid"></div>
<div id="recSec" style="display:none">
  <div class="sec-h"><h3>Recent Pages</h3><span onclick="DeshiBrowser.openHistory()">View All</span></div>
  <div class="rec-row" id="recRow"></div>
</div>
<div class="sec-h"><h3>Discover · Latest News</h3><span id="newsPulse">● Live</span></div>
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
    a.innerHTML='<span class="del" onclick="event.preventDefault();event.stopPropagation();DeshiBrowser.removeShortcut('+idx+')">✕</span><div class="ico"><img src="https://www.google.com/s2/favicons?sz=128&domain='+encodeURIComponent(dom)+'" onerror="this.style.display=\'none\'"></div><span></span>';
    a.querySelector('span:last-child').textContent=it.n;
    g.appendChild(a);
  });
  const add=document.createElement('div');add.className='tile';add.style.borderStyle='dashed';add.style.color='#38bdf8';
  add.innerHTML='<div class="ico" style="color:#38bdf8;font-size:18px;font-weight:800">+</div><span>Add</span>';
  add.onclick=()=>DeshiBrowser.addShortcutPrompt();
  g.appendChild(add);
}
function renderRecent(){
  if(!HIST||!HIST.length)return;
  document.getElementById('recSec').style.display='block';
  const row=document.getElementById('recRow');row.innerHTML='';
  HIST.slice(0,8).forEach(h=>{
    const dom=h.u.replace(/^https?:\/\//,'').split('/')[0];
    const a=document.createElement('a');a.className='rec-card';a.href=h.u;
    a.innerHTML='<div class="rec-top"><img src="https://www.google.com/s2/favicons?sz=64&domain='+encodeURIComponent(dom)+'" onerror="this.style.display=\'none\'"><span></span></div><div class="rec-t"></div>';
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
function goSearch(){
  const v=document.getElementById('sq').value.trim();
  if(v)DeshiBrowser.navigate(v);
}
document.getElementById('sq').addEventListener('keydown',e=>{if(e.key==='Enter')goSearch();});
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
            runOnUiThread { showHistoryDialog() }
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
        if (sheetScrim.visibility == View.VISIBLE) {
            sheetScrim.visibility = View.GONE
        } else if (web.canGoBack()) {
            web.goBack()
        } else if (currentUrl.isNotBlank()) {
            loadStartPage()
        } else {
            super.onBackPressed()
        }
    }

    override fun onDestroy() {
        saveSessionState()
        mainHandler.removeCallbacksAndMessages(null)
        super.onDestroy()
    }

    private fun makeTopBtn(label: String, sizeSp: Float = 17f, onClick: () -> Unit): TextView {
        return TextView(this).apply {
            text = label
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, sizeSp)
            setPadding(dp(7), dp(6), dp(7), dp(6))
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
