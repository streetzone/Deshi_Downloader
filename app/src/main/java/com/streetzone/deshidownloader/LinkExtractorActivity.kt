package com.streetzone.deshidownloader

import android.annotation.SuppressLint
import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.text.Editable
import android.text.TextUtils
import android.text.TextWatcher
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.Window
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import org.json.JSONArray
import java.io.File
import java.io.FileOutputStream
import java.util.LinkedHashMap
import java.util.LinkedHashSet
import java.util.regex.Pattern

class LinkExtractorActivity : Activity() {

    data class ExtractedItem(
        val url: String,
        val title: String,
        val category: String,
        val badge: String,
        val priority: Int = 50
    )

    private lateinit var urlInput: EditText
    private lateinit var filterInput: EditText
    private lateinit var statusText: TextView
    private lateinit var progressBar: ProgressBar
    private lateinit var webView: WebView
    private lateinit var resultsContainer: LinearLayout
    private lateinit var tabMainBtn: Button
    private lateinit var tabPagesBtn: Button
    private lateinit var tabPrevBtn: Button
    private lateinit var tabAllBtn: Button
    private lateinit var togglePreviewBtn: Button
    private lateinit var uaToggleBtn: Button
    private lateinit var bulkBtn: Button
    private lateinit var selectAllBtn: Button

    private val mainHandler = Handler(Looper.getMainLooper())
    private val itemsMap = LinkedHashMap<String, ExtractedItem>()
    private val selectedUrls = LinkedHashSet<String>()
    private var currentTab = "MAIN"
    private var searchQuery = ""
    private var isDesktopMode = false
    private var isPageVisible = false

    private val mobileUa =
        "Mozilla/5.0 (Linux; Android 14; Mobile) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Mobile Safari/537.36"
    private val desktopUa =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Safari/537.36"

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        requestWindowFeature(Window.FEATURE_NO_TITLE)
        window.statusBarColor = Color.parseColor("#060B16")
        window.navigationBarColor = Color.parseColor("#060B16")

        buildUi()
        setupWebView()
        handleIncomingIntent(intent)
    }

    override fun onNewIntent(intent: Intent?) {
        super.onNewIntent(intent)
        if (intent != null) handleIncomingIntent(intent)
    }

    private fun handleIncomingIntent(intent: Intent) {
        val preJson = intent.getStringExtra("pre_extracted_json")
        val sniffJson = intent.getStringExtra("sniffed_urls")
        val sharedText = intent.getStringExtra(Intent.EXTRA_TEXT)
            ?: intent.getStringExtra("url")
            ?: intent.dataString

        if (!sharedText.isNullOrBlank()) {
            val extractedUrl = extractFirstUrl(sharedText) ?: sharedText.trim()
            urlInput.setText(extractedUrl)
        }

        var gotPre = false
        if (!sniffJson.isNullOrBlank()) {
            try {
                val arr = JSONArray(sniffJson)
                for (i in 0 until arr.length()) {
                    val u = arr.optString(i)
                    if (u.startsWith("http")) {
                        val b = detectMediaBadge(u) ?: "VIDEO"
                        val isPrev = isPreviewUrl(u)
                        addItem(
                            ExtractedItem(u, if (isPrev) "Sniffed Preview" else "Sniffed Stream", if (isPrev) "PREVIEW" else "VIDEO", b, if (b == "M3U8") 120 else 90),
                            refreshNow = false
                        )
                        gotPre = true
                    }
                }
            } catch (_: Throwable) {}
        }
        if (!preJson.isNullOrBlank()) {
            ingestDomJson(preJson)
            gotPre = true
        }

        if (!gotPre && !sharedText.isNullOrBlank()) {
            val extractedUrl = extractFirstUrl(sharedText) ?: sharedText.trim()
            startScan(extractedUrl)
        } else if (gotPre) {
            // Auto-select best tab
            val mCount = itemsMap.values.count { it.category == "VIDEO" }
            val pCount = itemsMap.values.count { it.category == "LINK" }
            currentTab = if (mCount > 0) "MAIN" else if (pCount > 0) "PAGES" else "ALL"
            renderResults()
            statusText.text = "Live-extracted ${itemsMap.size} links from active page!"
        }
    }

    private fun extractFirstUrl(text: String): String? {
        val matcher = Pattern.compile("https?://[^\\s\"'<>]+", Pattern.CASE_INSENSITIVE).matcher(text)
        return if (matcher.find()) matcher.group() else null
    }

    private fun dp(value: Int): Int =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value.toFloat(), resources.displayMetrics).toInt()

    private fun roundedBg(colorHex: String, radiusDp: Int = 10, strokeHex: String? = null): GradientDrawable {
        return GradientDrawable().apply {
            setColor(Color.parseColor(colorHex))
            cornerRadius = dp(radiusDp).toFloat()
            if (strokeHex != null) setStroke(dp(1), Color.parseColor(strokeHex))
        }
    }

    private fun buildUi() {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#060B16"))
            setPadding(dp(12), dp(12), dp(12), dp(12))
        }

        val topBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, dp(8))
        }

        val backBtn = Button(this).apply {
            text = "←"
            setTextColor(Color.parseColor("#E0F2FE"))
            textSize = 16f
            background = roundedBg("#0D172A", 8, "#1E3A5F")
            setOnClickListener { finish() }
        }
        topBar.addView(backBtn, LinearLayout.LayoutParams(dp(40), dp(34)))

        val titleView = TextView(this).apply {
            text = "Smart Link Extractor"
            setTextColor(Color.parseColor("#38BDF8"))
            textSize = 16.5f
            setTypeface(null, Typeface.BOLD)
            setPadding(dp(10), 0, 0, 0)
        }
        topBar.addView(titleView, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))

        val rescanBtn = Button(this).apply {
            text = "↻"
            setTextColor(Color.parseColor("#38BDF8"))
            textSize = 14f
            background = roundedBg("#0D172A", 8, "#1E3A5F")
            setOnClickListener { runDomExtractor() }
        }
        topBar.addView(rescanBtn, LinearLayout.LayoutParams(dp(40), dp(34)).apply { rightMargin = dp(6) })

        uaToggleBtn = Button(this).apply {
            text = "MOB"
            setTextColor(Color.parseColor("#E0F2FE"))
            textSize = 11f
            background = roundedBg("#0D172A", 8, "#1E3A5F")
            setOnClickListener {
                isDesktopMode = !isDesktopMode
                text = if (isDesktopMode) "PC" else "MOB"
                webView.settings.userAgentString = if (isDesktopMode) desktopUa else mobileUa
                val current = urlInput.text.toString().trim()
                if (current.isNotEmpty()) startScan(current)
            }
        }
        topBar.addView(uaToggleBtn, LinearLayout.LayoutParams(dp(48), dp(34)).apply { rightMargin = dp(6) })

        togglePreviewBtn = Button(this).apply {
            text = "Page"
            setTextColor(Color.parseColor("#E0F2FE"))
            textSize = 11f
            background = roundedBg("#0D172A", 8, "#1E3A5F")
            setOnClickListener {
                isPageVisible = !isPageVisible
                webView.visibility = if (isPageVisible) View.VISIBLE else View.GONE
                text = if (isPageVisible) "Hide" else "Page"
            }
        }
        topBar.addView(togglePreviewBtn, LinearLayout.LayoutParams(dp(50), dp(34)))
        root.addView(topBar)

        val urlRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, dp(8))
        }

        urlInput = EditText(this).apply {
            hint = "Paste Chrome / video page URL..."
            setHintTextColor(Color.parseColor("#64748B"))
            setTextColor(Color.parseColor("#F8FAFC"))
            textSize = 13f
            isSingleLine = true
            background = roundedBg("#0D172A", 10, "#1E3A5F")
            setPadding(dp(12), dp(9), dp(12), dp(9))
        }
        urlRow.addView(urlInput, LinearLayout.LayoutParams(0, dp(40), 1f).apply { rightMargin = dp(6) })

        val pasteBtn = Button(this).apply {
            text = "Paste"
            setTextColor(Color.parseColor("#E0F2FE"))
            textSize = 11.5f
            background = roundedBg("#13223B", 8, "#1E3A5F")
            setOnClickListener {
                val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                val clip = cm.primaryClip
                if (clip != null && clip.itemCount > 0) {
                    val txt = clip.getItemAt(0).coerceToText(this@LinkExtractorActivity).toString()
                    val u = extractFirstUrl(txt) ?: txt.trim()
                    urlInput.setText(u)
                    startScan(u)
                } else {
                    Toast.makeText(this@LinkExtractorActivity, "Clipboard empty", Toast.LENGTH_SHORT).show()
                }
            }
        }
        urlRow.addView(pasteBtn, LinearLayout.LayoutParams(dp(58), dp(40)).apply { rightMargin = dp(6) })

        val scanBtn = Button(this).apply {
            text = "Scan"
            setTextColor(Color.parseColor("#060B16"))
            textSize = 11.5f
            setTypeface(null, Typeface.BOLD)
            background = roundedBg("#38BDF8", 8)
            setOnClickListener {
                val u = urlInput.text.toString().trim()
                if (u.isNotEmpty()) startScan(u)
            }
        }
        urlRow.addView(scanBtn, LinearLayout.LayoutParams(dp(58), dp(40)))
        root.addView(urlRow)

        progressBar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            visibility = View.GONE
        }
        root.addView(progressBar, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(3)))

        statusText = TextView(this).apply {
            text = "Ready. Open a video page in Browser & tap 🔗, or paste URL."
            setTextColor(Color.parseColor("#7DD3FC"))
            textSize = 11.5f
            setPadding(dp(2), dp(4), dp(2), dp(6))
        }
        root.addView(statusText)

        webView = WebView(this).apply {
            visibility = View.GONE
            setBackgroundColor(Color.BLACK)
        }
        root.addView(webView, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(210)).apply {
            bottomMargin = dp(8)
        })

        // 4-Tab Bar: Main | Pages | Previews | All
        val tabsRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, 0, 0, dp(8))
        }
        tabMainBtn = Button(this).apply { text = "Main (0)"; textSize = 11.5f; setOnClickListener { switchTab("MAIN") } }
        tabPagesBtn = Button(this).apply { text = "Pages (0)"; textSize = 11.5f; setOnClickListener { switchTab("PAGES") } }
        tabPrevBtn = Button(this).apply { text = "Prev (0)"; textSize = 11.5f; setOnClickListener { switchTab("PREV") } }
        tabAllBtn = Button(this).apply { text = "All (0)"; textSize = 11.5f; setOnClickListener { switchTab("ALL") } }

        tabsRow.addView(tabMainBtn, LinearLayout.LayoutParams(0, dp(34), 1f).apply { rightMargin = dp(4) })
        tabsRow.addView(tabPagesBtn, LinearLayout.LayoutParams(0, dp(34), 1f).apply { rightMargin = dp(4) })
        tabsRow.addView(tabPrevBtn, LinearLayout.LayoutParams(0, dp(34), 1f).apply { rightMargin = dp(4) })
        tabsRow.addView(tabAllBtn, LinearLayout.LayoutParams(0, dp(34), 1f))
        root.addView(tabsRow)

        val actionRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, dp(8))
        }
        filterInput = EditText(this).apply {
            hint = "Filter..."
            setHintTextColor(Color.parseColor("#64748B"))
            setTextColor(Color.parseColor("#F8FAFC"))
            textSize = 12f
            isSingleLine = true
            background = roundedBg("#0D172A", 8, "#1E3A5F")
            setPadding(dp(10), dp(6), dp(10), dp(6))
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
                override fun afterTextChanged(s: Editable?) {
                    searchQuery = s?.toString()?.trim()?.lowercase() ?: ""
                    renderResults()
                }
            })
        }
        actionRow.addView(filterInput, LinearLayout.LayoutParams(0, dp(34), 1f).apply { rightMargin = dp(5) })

        selectAllBtn = Button(this).apply {
            text = "All"
            setTextColor(Color.parseColor("#E0F2FE"))
            textSize = 10.5f
            background = roundedBg("#13223B", 8, "#1E3A5F")
            setOnClickListener { toggleSelectAllFiltered() }
        }
        actionRow.addView(selectAllBtn, LinearLayout.LayoutParams(dp(44), dp(34)).apply { rightMargin = dp(5) })

        val copyAllBtn = Button(this).apply {
            text = "Copy"
            setTextColor(Color.parseColor("#E0F2FE"))
            textSize = 10.5f
            background = roundedBg("#13223B", 8, "#1E3A5F")
            setOnClickListener { copySelectedOrFiltered() }
        }
        actionRow.addView(copyAllBtn, LinearLayout.LayoutParams(dp(50), dp(34)).apply { rightMargin = dp(5) })

        bulkBtn = Button(this).apply {
            text = "Bulk"
            setTextColor(Color.parseColor("#060B16"))
            textSize = 10.5f
            setTypeface(null, Typeface.BOLD)
            background = roundedBg("#38BDF8", 8)
            setOnClickListener { sendSelectedToBulkQueue() }
        }
        actionRow.addView(bulkBtn, LinearLayout.LayoutParams(dp(64), dp(34)).apply { rightMargin = dp(5) })

        val txtBtn = Button(this).apply {
            text = ".TXT"
            setTextColor(Color.parseColor("#E0F2FE"))
            textSize = 10.5f
            background = roundedBg("#13223B", 8, "#1E3A5F")
            setOnClickListener { exportFilteredTxt() }
        }
        actionRow.addView(txtBtn, LinearLayout.LayoutParams(dp(46), dp(34)))
        root.addView(actionRow)

        val scroll = ScrollView(this)
        resultsContainer = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        scroll.addView(resultsContainer)
        root.addView(scroll, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))

        setContentView(root)
        updateTabStyles()
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun setupWebView() {
        CookieManager.getInstance().setAcceptCookie(true)
        CookieManager.getInstance().setAcceptThirdPartyCookies(webView, true)
        webView.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            mediaPlaybackRequiresUserGesture = false
            mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
            userAgentString = mobileUa
        }
        webView.webChromeClient = object : WebChromeClient() {
            override fun onProgressChanged(view: WebView?, newProgress: Int) {
                progressBar.visibility = if (newProgress in 1..99) View.VISIBLE else View.GONE
                progressBar.progress = newProgress
            }
        }
        webView.webViewClient = object : WebViewClient() {
            override fun shouldInterceptRequest(view: WebView?, request: WebResourceRequest?): WebResourceResponse? {
                val u = request?.url?.toString() ?: return null
                val badge = detectMediaBadge(u)
                if (badge != null) {
                    val isPrev = isPreviewUrl(u)
                    runOnUiThread {
                        addItem(
                            ExtractedItem(u, if (isPrev) "Hover Preview" else "Sniffed Stream", if (isPrev) "PREVIEW" else "VIDEO", badge, if (badge == "M3U8") 120 else 90),
                            refreshNow = true
                        )
                    }
                }
                return super.shouldInterceptRequest(view, request)
            }

            override fun onPageFinished(view: WebView?, url: String?) {
                runDomExtractor()
                mainHandler.postDelayed({ runDomExtractor() }, 1500)
                mainHandler.postDelayed({ runDomExtractor() }, 3500)
            }
        }
    }

    private fun startScan(rawUrl: String) {
        val url = if (rawUrl.startsWith("http://") || rawUrl.startsWith("https://")) rawUrl else "https://$rawUrl"
        itemsMap.clear()
        selectedUrls.clear()
        renderResults()
        statusText.text = "Scanning page & sniffing streams..."
        webView.loadUrl(url)
    }

    private fun isPreviewUrl(u: String): Boolean {
        val low = u.lowercase()
        return low.contains("preview") || low.contains("thumb") || low.contains("trailer") ||
            low.contains("sample") || low.contains("teaser") || low.contains("_t.mp4") ||
            low.contains("_p.mp4") || low.contains("/ads/")
    }

    private fun detectMediaBadge(url: String): String? {
        val clean = url.substringBefore("?").substringBefore("#").lowercase()
        val low = url.lowercase()
        return when {
            clean.endsWith(".m3u8") || low.contains(".m3u8") -> "M3U8"
            clean.endsWith(".mpd") || low.contains(".mpd") -> "MPD"
            clean.endsWith(".mp4") || low.contains(".mp4") -> "MP4"
            clean.endsWith(".webm") -> "WEBM"
            clean.endsWith(".mkv") -> "MKV"
            clean.endsWith(".mov") -> "MOV"
            clean.endsWith(".m4a") || clean.endsWith(".mp3") -> "AUDIO"
            else -> null
        }
    }

    private fun runDomExtractor() {
        val js = """(function() {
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
        webView.evaluateJavascript(js) { rawResult ->
            try {
                if (rawResult.isNullOrBlank() || rawResult == "null") return@evaluateJavascript
                val unescaped = org.json.JSONTokener(rawResult).nextValue() as? String ?: return@evaluateJavascript
                ingestDomJson(unescaped)
            } catch (_: Exception) {
                statusText.text = "Scan complete (${itemsMap.size} links)."
            }
        }
    }

    private fun ingestDomJson(jsonStr: String) {
        try {
            val arr = JSONArray(jsonStr)
            for (i in 0 until arr.length()) {
                val obj = arr.getJSONObject(i)
                val u = obj.optString("u")
                val t = obj.optString("t")
                val c = obj.optString("c", "LINK")
                val b = obj.optString("b", "PAGE")
                val p = obj.optInt("p", 50)
                if (u.isNotBlank()) addItem(ExtractedItem(u, t.ifBlank { u }, c, b, p), refreshNow = false)
            }
            renderResults()
            val mCount = itemsMap.values.count { it.category == "VIDEO" }
            val pCount = itemsMap.values.count { it.category == "LINK" }
            val prevCount = itemsMap.values.count { it.category == "PREVIEW" }
            statusText.text = "Found $mCount Main stream(s), $pCount Video Page(s), $prevCount Preview(s) skipped."
        } catch (_: Throwable) {}
    }

    private fun addItem(item: ExtractedItem, refreshNow: Boolean = true) {
        val existing = itemsMap[item.url]
        if (existing == null || item.priority > existing.priority) {
            itemsMap[item.url] = item
            if (refreshNow) renderResults()
        }
    }

    private fun switchTab(tab: String) {
        currentTab = tab
        updateTabStyles()
        renderResults()
    }

    private fun updateTabStyles() {
        val mCount = itemsMap.values.count { it.category == "VIDEO" }
        val pCount = itemsMap.values.count { it.category == "LINK" }
        val prevCount = itemsMap.values.count { it.category == "PREVIEW" }
        val allCount = itemsMap.size

        tabMainBtn.text = "Main ($mCount)"
        tabPagesBtn.text = "Pages ($pCount)"
        tabPrevBtn.text = "Prev ($prevCount)"
        tabAllBtn.text = "All ($allCount)"

        listOf(tabMainBtn to "MAIN", tabPagesBtn to "PAGES", tabPrevBtn to "PREV", tabAllBtn to "ALL").forEach { (btn, key) ->
            val active = currentTab == key
            btn.background = if (active) roundedBg("#38BDF8", 8) else roundedBg("#0D172A", 8, "#1E3A5F")
            btn.setTextColor(if (active) Color.parseColor("#060B16") else Color.parseColor("#CBD5E1"))
            btn.setTypeface(null, if (active) Typeface.BOLD else Typeface.NORMAL)
        }
    }

    private fun getFilteredItems(): List<ExtractedItem> {
        return itemsMap.values.filter { item ->
            val tabMatch = when (currentTab) {
                "MAIN" -> item.category == "VIDEO"
                "PAGES" -> item.category == "LINK"
                "PREV" -> item.category == "PREVIEW"
                else -> true
            }
            tabMatch && (searchQuery.isEmpty() ||
                item.url.lowercase().contains(searchQuery) ||
                item.title.lowercase().contains(searchQuery) ||
                item.badge.lowercase().contains(searchQuery))
        }.sortedByDescending { it.priority }
    }

    private fun updateBulkBtnLabel() {
        val list = getFilteredItems()
        val selCount = list.count { selectedUrls.contains(it.url) }
        bulkBtn.text = if (selCount > 0) "Bulk ($selCount)" else "Bulk (${list.size})"
    }

    private fun toggleSelectAllFiltered() {
        val list = getFilteredItems()
        if (list.isEmpty()) return
        val allSelected = list.all { selectedUrls.contains(it.url) }
        if (allSelected) {
            list.forEach { selectedUrls.remove(it.url) }
        } else {
            list.forEach { selectedUrls.add(it.url) }
        }
        renderResults()
    }

    private fun renderResults() {
        updateTabStyles()
        updateBulkBtnLabel()
        resultsContainer.removeAllViews()
        val list = getFilteredItems()

        if (list.isEmpty()) {
            val empty = TextView(this).apply {
                text = if (currentTab == "MAIN") {
                    "No main video stream yet.\nTap 'Pages' tab for related video links, or tap 'Page' above & press Play."
                } else {
                    "No links in this tab yet. Tap ↻ to rescan."
                }
                setTextColor(Color.parseColor("#64748B"))
                textSize = 12.5f
                gravity = Gravity.CENTER
                setPadding(dp(16), dp(28), dp(16), dp(28))
            }
            resultsContainer.addView(empty)
            return
        }

        for (item in list) {
            val card = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                background = roundedBg("#0D172A", 10, if (selectedUrls.contains(item.url)) "#38BDF8" else "#1E3A5F")
                setPadding(dp(10), dp(9), dp(10), dp(9))
            }

            val headRow = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }

            val cb = CheckBox(this).apply {
                isChecked = selectedUrls.contains(item.url)
                setOnCheckedChangeListener { _, checked ->
                    if (checked) selectedUrls.add(item.url) else selectedUrls.remove(item.url)
                    card.background = roundedBg("#0D172A", 10, if (checked) "#38BDF8" else "#1E3A5F")
                    updateBulkBtnLabel()
                }
            }
            headRow.addView(cb)

            val badgeColor = when (item.badge) {
                "M3U8", "MPD" -> "#A855F7"
                "MP4", "WEBM", "MKV", "VIDEO" -> "#10B981"
                "PREV" -> "#EF4444"
                "EMBED" -> "#F59E0B"
                else -> "#38BDF8"
            }

            val badgeView = TextView(this).apply {
                text = item.badge
                setTextColor(Color.WHITE)
                textSize = 9.5f
                setTypeface(null, Typeface.BOLD)
                background = roundedBg(badgeColor, 4)
                setPadding(dp(6), dp(2), dp(6), dp(2))
            }
            headRow.addView(badgeView, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { rightMargin = dp(7) })

            val titleView = TextView(this).apply {
                text = item.title
                setTextColor(Color.parseColor("#E0F2FE"))
                textSize = 12.5f
                setTypeface(null, Typeface.BOLD)
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            }
            headRow.addView(titleView, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            card.addView(headRow)

            val urlView = TextView(this).apply {
                text = item.url
                setTextColor(Color.parseColor("#94A3B8"))
                textSize = 10.5f
                maxLines = 2
                ellipsize = TextUtils.TruncateAt.MIDDLE
                setPadding(dp(4), dp(3), 0, dp(7))
            }
            card.addView(urlView)

            val btnRow = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.END
            }

            val copyBtn = Button(this).apply {
                text = "Copy"
                setTextColor(Color.parseColor("#E0F2FE"))
                textSize = 10.5f
                background = roundedBg("#13223B", 6, "#1E3A5F")
                setOnClickListener { copyToClipboard(item.url, "Link copied") }
            }
            btnRow.addView(copyBtn, LinearLayout.LayoutParams(dp(64), dp(30)).apply { rightMargin = dp(6) })

            val downloadBtn = Button(this).apply {
                text = "Download"
                setTextColor(Color.parseColor("#060B16"))
                textSize = 10.5f
                setTypeface(null, Typeface.BOLD)
                background = roundedBg("#38BDF8", 6)
                setOnClickListener { sendToMainDownloader(item.url) }
            }
            btnRow.addView(downloadBtn, LinearLayout.LayoutParams(dp(84), dp(30)))

            card.addView(btnRow)
            resultsContainer.addView(card, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(8) })
        }
    }

    private fun getActionList(): List<ExtractedItem> {
        val filtered = getFilteredItems()
        val chosen = filtered.filter { selectedUrls.contains(it.url) }
        return if (chosen.isNotEmpty()) chosen else filtered
    }

    private fun copyToClipboard(text: String, toastMsg: String) {
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText("DeshiLink", text))
        Toast.makeText(this, toastMsg, Toast.LENGTH_SHORT).show()
    }

    private fun copySelectedOrFiltered() {
        val list = getActionList()
        if (list.isEmpty()) {
            Toast.makeText(this, "Nothing to copy", Toast.LENGTH_SHORT).show()
            return
        }
        copyToClipboard(list.joinToString("\n") { it.url }, "Copied ${list.size} links")
    }

    private fun sendSelectedToBulkQueue() {
        val list = getActionList()
        if (list.isEmpty()) {
            Toast.makeText(this, "No links in this tab", Toast.LENGTH_SHORT).show()
            return
        }
        val joined = list.joinToString("\n") { it.url }
        if (callingActivity != null) {
            setResult(RESULT_OK, Intent().putExtra("extra_bulk_urls", joined))
            finish()
        } else {
            startActivity(Intent(this, MainActivity::class.java).apply {
                putExtra("extra_bulk_urls", joined)
                addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            })
            finish()
        }
    }

    private fun exportFilteredTxt() {
        val list = getActionList()
        if (list.isEmpty()) {
            Toast.makeText(this, "Nothing to export", Toast.LENGTH_SHORT).show()
            return
        }
        val content = list.joinToString("\n") { "[${it.badge}] ${it.title}\n${it.url}\n" }
        val fileName = "Deshi_Links_${System.currentTimeMillis()}.txt"
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val values = ContentValues().apply {
                    put(MediaStore.Downloads.DISPLAY_NAME, fileName)
                    put(MediaStore.Downloads.MIME_TYPE, "text/plain")
                    put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
                }
                val uri = contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                if (uri != null) {
                    contentResolver.openOutputStream(uri)?.use { it.write(content.toByteArray()) }
                    Toast.makeText(this, "Saved to Downloads/$fileName", Toast.LENGTH_LONG).show()
                }
            } else {
                val dir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
                if (!dir.exists()) dir.mkdirs()
                FileOutputStream(File(dir, fileName)).use { it.write(content.toByteArray()) }
                Toast.makeText(this, "Saved to Downloads/$fileName", Toast.LENGTH_LONG).show()
            }
        } catch (e: Exception) {
            Toast.makeText(this, "Export failed: ${e.message}", Toast.LENGTH_SHORT).show()
        }
    }

    private fun sendToMainDownloader(url: String) {
        if (callingActivity != null) {
            setResult(RESULT_OK, Intent().putExtra("extra_url", url))
            finish()
        } else {
            startActivity(Intent(this, MainActivity::class.java).apply {
                putExtra("extra_url", url)
                addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            })
            finish()
        }
    }
}
