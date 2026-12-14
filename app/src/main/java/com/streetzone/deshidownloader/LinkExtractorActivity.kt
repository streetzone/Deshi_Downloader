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
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.MediaStore
import android.text.Editable
import android.text.TextUtils
import android.text.TextWatcher
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.Window
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import org.json.JSONArray
import org.json.JSONTokener
import java.io.File
import java.io.FileOutputStream
import java.util.LinkedHashMap
import java.util.regex.Pattern

class LinkExtractorActivity : Activity() {

    data class ExtractedItem(
        val url: String,
        val title: String,
        val category: String, // "VIDEO", "VPAGE", "EMBED", "PREVIEW"
        val badge: String,
        val priority: Int = 50
    )

    private lateinit var urlInput: EditText
    private lateinit var filterInput: EditText
    private lateinit var statusText: TextView
    private lateinit var progressBar: ProgressBar
    private lateinit var webView: WebView
    private lateinit var resultsContainer: LinearLayout
    private lateinit var tabVideosBtn: Button
    private lateinit var tabVPagesBtn: Button
    private lateinit var tabEmbedsBtn: Button
    private lateinit var tabPreviewsBtn: Button
    private lateinit var togglePreviewBtn: Button
    private lateinit var uaToggleBtn: Button

    private val itemsMap = LinkedHashMap<String, ExtractedItem>()
    private var currentTab = "VIDEO"
    private var searchQuery = ""
    private var isDesktopMode = false
    private var isPreviewVisible = false

    private val mobileUa =
        "Mozilla/5.0 (Linux; Android 14; Mobile) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Mobile Safari/537.36"
    private val desktopUa =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Safari/537.36"

    private val previewKeywords = listOf(
        "preview", "thumb", "trailer", "sample", "teaser", "sprite", "poster",
        "promo", "_t.mp4", "_p.mp4", "mini", "144p", "180p", "/ads/", "ad_"
    )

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
        val sharedText = intent.getStringExtra(Intent.EXTRA_TEXT)
            ?: intent.getStringExtra("url")
            ?: intent.dataString
        if (!sharedText.isNullOrBlank()) {
            val extractedUrl = extractFirstUrl(sharedText) ?: sharedText.trim()
            urlInput.setText(extractedUrl)
            startScan(extractedUrl)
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
            setPadding(0, 0, 0, dp(10))
        }

        val backBtn = Button(this).apply {
            text = "←"
            setTextColor(Color.parseColor("#E0F2FE"))
            textSize = 16f
            background = roundedBg("#0D172A", 8, "#1E3A5F")
            setOnClickListener { finish() }
        }
        topBar.addView(backBtn, LinearLayout.LayoutParams(dp(42), dp(36)))

        val titleView = TextView(this).apply {
            text = "Main Video Extractor"
            setTextColor(Color.parseColor("#38BDF8"))
            textSize = 17f
            setTypeface(null, Typeface.BOLD)
            setPadding(dp(10), 0, 0, 0)
        }
        topBar.addView(titleView, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))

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
        topBar.addView(uaToggleBtn, LinearLayout.LayoutParams(dp(50), dp(34)).apply { rightMargin = dp(6) })

        togglePreviewBtn = Button(this).apply {
            text = "Page"
            setTextColor(Color.parseColor("#E0F2FE"))
            textSize = 11f
            background = roundedBg("#0D172A", 8, "#1E3A5F")
            setOnClickListener {
                isPreviewVisible = !isPreviewVisible
                webView.visibility = if (isPreviewVisible) View.VISIBLE else View.GONE
                text = if (isPreviewVisible) "Hide" else "Page"
            }
        }
        topBar.addView(togglePreviewBtn, LinearLayout.LayoutParams(dp(52), dp(34)))
        root.addView(topBar)

        val urlRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, dp(8))
        }

        urlInput = EditText(this).apply {
            hint = "Paste Chrome / page URL..."
            setHintTextColor(Color.parseColor("#64748B"))
            setTextColor(Color.parseColor("#F8FAFC"))
            textSize = 13f
            isSingleLine = true
            background = roundedBg("#0D172A", 10, "#1E3A5F")
            setPadding(dp(12), dp(10), dp(12), dp(10))
        }
        urlRow.addView(urlInput, LinearLayout.LayoutParams(0, dp(42), 1f).apply { rightMargin = dp(6) })

        val pasteBtn = Button(this).apply {
            text = "Paste"
            setTextColor(Color.parseColor("#E0F2FE"))
            textSize = 12f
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
        urlRow.addView(pasteBtn, LinearLayout.LayoutParams(dp(60), dp(42)).apply { rightMargin = dp(6) })

        val scanBtn = Button(this).apply {
            text = "Scan"
            setTextColor(Color.parseColor("#060B16"))
            textSize = 12f
            setTypeface(null, Typeface.BOLD)
            background = roundedBg("#38BDF8", 8)
            setOnClickListener {
                val u = urlInput.text.toString().trim()
                if (u.isNotEmpty()) startScan(u)
            }
        }
        urlRow.addView(scanBtn, LinearLayout.LayoutParams(dp(60), dp(42)))
        root.addView(urlRow)

        progressBar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            visibility = View.GONE
        }
        root.addView(progressBar, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(4)))

        statusText = TextView(this).apply {
            text = "Main = playing stream · Pages = related video links for Bulk Queue."
            setTextColor(Color.parseColor("#7DD3FC"))
            textSize = 11.5f
            setPadding(dp(2), dp(6), dp(2), dp(8))
        }
        root.addView(statusText)

        webView = WebView(this).apply {
            visibility = View.GONE
            setBackgroundColor(Color.BLACK)
        }
        root.addView(webView, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(220)).apply {
            bottomMargin = dp(8)
        })

        val tabsRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, 0, 0, dp(8))
        }
        tabVideosBtn = Button(this).apply { textSize = 11f; setOnClickListener { switchTab("VIDEO") } }
        tabVPagesBtn = Button(this).apply { textSize = 11f; setOnClickListener { switchTab("VPAGE") } }
        tabEmbedsBtn = Button(this).apply { textSize = 11f; setOnClickListener { switchTab("EMBED") } }
        tabPreviewsBtn = Button(this).apply { textSize = 11f; setOnClickListener { switchTab("PREVIEW") } }

        tabsRow.addView(tabVideosBtn, LinearLayout.LayoutParams(0, dp(36), 1.15f).apply { rightMargin = dp(3) })
        tabsRow.addView(tabVPagesBtn, LinearLayout.LayoutParams(0, dp(36), 1.15f).apply { rightMargin = dp(3) })
        tabsRow.addView(tabEmbedsBtn, LinearLayout.LayoutParams(0, dp(36), 0.85f).apply { rightMargin = dp(3) })
        tabsRow.addView(tabPreviewsBtn, LinearLayout.LayoutParams(0, dp(36), 0.95f))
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
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                    searchQuery = s?.toString()?.trim()?.lowercase() ?: ""
                    renderResults()
                }
                override fun afterTextChanged(s: Editable?) {}
            })
        }
        actionRow.addView(filterInput, LinearLayout.LayoutParams(0, dp(36), 1f).apply { rightMargin = dp(4) })

        val bulkBtn = Button(this).apply {
            text = "Bulk Queue"
            setTextColor(Color.parseColor("#060B16"))
            textSize = 11f
            setTypeface(null, Typeface.BOLD)
            background = roundedBg("#2DD4BF", 8)
            setOnClickListener { sendFilteredToBulkQueue() }
        }
        actionRow.addView(bulkBtn, LinearLayout.LayoutParams(dp(82), dp(36)).apply { rightMargin = dp(4) })

        val copyAllBtn = Button(this).apply {
            text = "Copy All"
            setTextColor(Color.parseColor("#38BDF8"))
            textSize = 11f
            setTypeface(null, Typeface.BOLD)
            background = roundedBg("#0D172A", 8, "#38BDF8")
            setOnClickListener { copyAllFiltered() }
        }
        actionRow.addView(copyAllBtn, LinearLayout.LayoutParams(dp(68), dp(36)).apply { rightMargin = dp(4) })

        val exportBtn = Button(this).apply {
            text = ".TXT"
            setTextColor(Color.parseColor("#FBBF24"))
            textSize = 11f
            setTypeface(null, Typeface.BOLD)
            background = roundedBg("#1F1A0E", 8, "#FBBF24")
            setOnClickListener { exportFilteredTxt() }
        }
        actionRow.addView(exportBtn, LinearLayout.LayoutParams(dp(48), dp(36)))
        root.addView(actionRow)

        val scroll = ScrollView(this).apply { isFillViewport = true }
        resultsContainer = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        scroll.addView(resultsContainer)
        root.addView(scroll, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))

        setContentView(root)
        updateTabStyles()
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun setupWebView() {
        webView.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            databaseEnabled = true
            mediaPlaybackRequiresUserGesture = true
            mixedContentMode = WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
            userAgentString = mobileUa
        }

        webView.webChromeClient = object : WebChromeClient() {
            override fun onProgressChanged(view: WebView?, newProgress: Int) {
                progressBar.progress = newProgress
                if (newProgress >= 100) progressBar.visibility = View.GONE
            }
        }

        webView.webViewClient = object : WebViewClient() {
            override fun onPageFinished(view: WebView?, url: String?) {
                super.onPageFinished(view, url)
                progressBar.visibility = View.GONE
                statusText.text = "Page loaded. Filtering previews & extracting video links..."
                runDomExtractor()
            }

            override fun shouldInterceptRequest(view: WebView?, request: WebResourceRequest?): WebResourceResponse? {
                val reqUrl = request?.url?.toString()
                if (!reqUrl.isNullOrBlank()) {
                    val badge = detectMediaBadge(reqUrl)
                    if (badge != null) {
                        val fileName = Uri.parse(reqUrl).lastPathSegment ?: "Stream"
                        val isPrev = isPreviewUrl(reqUrl)
                        val cat = if (isPrev) "PREVIEW" else "VIDEO"
                        val prio = computePriority(reqUrl, badge, isPrev)
                        runOnUiThread { addItem(ExtractedItem(reqUrl, fileName, cat, if (isPrev) "PREV" else badge, prio)) }
                    }
                }
                return super.shouldInterceptRequest(view, request)
            }
        }
    }

    private fun startScan(rawUrl: String) {
        val url = if (rawUrl.startsWith("http://") || rawUrl.startsWith("https://")) rawUrl else "https://$rawUrl"
        urlInput.setText(url)
        itemsMap.clear()
        renderResults()
        progressBar.visibility = View.VISIBLE
        progressBar.progress = 10
        statusText.text = "Scanning for main streams & video pages..."
        webView.loadUrl(url)
    }

    private fun isPreviewUrl(url: String): Boolean {
        val low = url.lowercase()
        if (low.endsWith(".ts") || low.contains(".ts?")) return false
        return previewKeywords.any { low.contains(it) }
    }

    private fun computePriority(url: String, badge: String, isPrev: Boolean): Int {
        if (isPrev) return 10
        val low = url.lowercase()
        var score = when (badge) {
            "M3U8", "MPD" -> 100
            "MP4", "MKV", "WEBM" -> 80
            else -> 60
        }
        if (low.contains("master") || low.contains("playlist") || low.contains("index")) score += 15
        if (low.contains("1080") || low.contains("720") || low.contains("hd")) score += 10
        if (low.contains("360") || low.contains("240")) score -= 10
        return score
    }

    private fun detectMediaBadge(url: String): String? {
        val clean = url.substringBefore("?").substringBefore("#").lowercase()
        return when {
            clean.endsWith(".m3u8") || clean.contains(".m3u8") -> "M3U8"
            clean.endsWith(".mpd") || clean.contains(".mpd") -> "MPD"
            clean.endsWith(".mp4") -> "MP4"
            clean.endsWith(".webm") -> "WEBM"
            clean.endsWith(".mkv") -> "MKV"
            clean.endsWith(".mov") -> "MOV"
            clean.endsWith(".m4a") || clean.endsWith(".mp3") -> "AUDIO"
            clean.endsWith(".flv") || clean.endsWith(".avi") || clean.endsWith(".3gp") -> "VIDEO"
            else -> null
        }
    }

    private fun runDomExtractor() {
        val js = """
            (function() {
                var out = [];
                var seen = {};
                var prevRx = /(preview|thumb|trailer|sample|teaser|sprite|poster|promo|_t\.mp4|_p\.mp4|144p|180p|\/ads\/)/i;
                var vpageRx = /(\/video[s]?\/|\/watch|view_video|viewkey=|\/v\/|\/clip\/|\/movie\/|\/reel\/|\/shorts\/|-\d{5,}|\/\d{5,})/i;
                var junkRx = /(login|signup|register|terms|privacy|contact|about|category|categories|\/tag\/|\/tags\/|\/search|\/ads\/|javascript:|#)/i;
                function pushItem(url, title, cat, badge, prio) {
                    if (!url || typeof url !== 'string') return;
                    url = url.trim();
                    if (!url.startsWith('http://') && !url.startsWith('https://')) {
                        try { url = new URL(url, window.location.href).href; } catch(e) { return; }
                    }
                    if (!url.startsWith('http://') && !url.startsWith('https://')) return;
                    if (seen[url + '|' + cat]) return;
                    seen[url + '|' + cat] = true;
                    out.push({u: url, t: (title || '').trim().slice(0, 120), c: cat, b: badge, p: prio});
                }
                document.querySelectorAll('video, video source, source').forEach(function(el) {
                    var vid = el.tagName === 'VIDEO' ? el : el.closest('video');
                    var src = el.currentSrc || el.src || el.getAttribute('data-src') || el.getAttribute('data-url');
                    if (src && !src.startsWith('blob:')) {
                        var isCardPrev = vid && ((vid.muted && vid.loop && !vid.controls) || prevRx.test(src));
                        var b = src.toLowerCase().includes('.m3u8') ? 'M3U8' : (src.toLowerCase().includes('.mpd') ? 'MPD' : 'MP4');
                        if (isCardPrev) {
                            pushItem(src, 'Hover Preview Clip', 'PREVIEW', 'PREV', 10);
                        } else {
                            pushItem(src, el.getAttribute('title') || document.title || 'Main Player Video', 'VIDEO', b, b === 'M3U8' ? 110 : 90);
                        }
                    }
                });
                document.querySelectorAll('iframe').forEach(function(el) {
                    var src = el.src || el.getAttribute('data-src');
                    if (src && !src.startsWith('about:')) pushItem(src, el.getAttribute('title') || 'Embedded Player', 'EMBED', 'EMBED', 70);
                });
                var vidExt = /\.(mp4|m3u8|mpd|webm|mkv|mov|avi|flv|m4v|3gp)(\?|#|$)/i;
                document.querySelectorAll('a[href], [data-href], [data-url], [data-video-url]').forEach(function(el) {
                    var href = el.href || el.getAttribute('data-href') || el.getAttribute('data-url') || el.getAttribute('data-video-url') || '';
                    if (!href || junkRx.test(href)) return;
                    var label = (el.innerText || el.getAttribute('title') || el.getAttribute('aria-label') || '').trim();
                    if (vidExt.test(href)) {
                        var isP = prevRx.test(href);
                        var ext = href.match(vidExt)[1].toUpperCase();
                        pushItem(href, label || (isP ? 'Preview Clip' : 'Direct Video'), isP ? 'PREVIEW' : 'VIDEO', isP ? 'PREV' : ext, isP ? 10 : 85);
                    } else if (href !== window.location.href) {
                        var hasThumb = !!el.querySelector('img,video,picture');
                        var parentCard = el.closest('div,li,article');
                        var siblingThumb = !!(parentCard && parentCard.querySelector('img,video'));
                        if (hasThumb || (siblingThumb && vpageRx.test(href)) || vpageRx.test(href)) {
                            var im = el.querySelector('img') || (parentCard ? parentCard.querySelector('img') : null);
                            var vt = label || (im ? (im.alt || im.title || '') : '') || 'Video Page';
                            pushItem(href, vt, 'VPAGE', 'PAGE', hasThumb ? 80 : 72);
                        }
                    }
                });
                var html = document.documentElement ? document.documentElement.innerHTML : '';
                var rx = /https?:\/\/[^\s"'<>\\]+\.(?:m3u8|mp4|mpd)(?:\?[^\s"'<>\\]*)?/gi;
                var m, count = 0;
                while ((m = rx.exec(html)) !== null && count < 80) {
                    count++;
                    var found = m[0].replace(/\\\//g, '/');
                    var isP = prevRx.test(found);
                    var b = found.toLowerCase().includes('.m3u8') ? 'M3U8' : (found.toLowerCase().includes('.mpd') ? 'MPD' : 'MP4');
                    pushItem(found, isP ? 'Preview Script URL' : 'Main Script Stream', isP ? 'PREVIEW' : 'VIDEO', isP ? 'PREV' : b, isP ? 10 : (b === 'M3U8' ? 105 : 80));
                }
                return JSON.stringify(out);
            })();
        """.trimIndent()

        webView.evaluateJavascript(js) { rawResult ->
            try {
                if (rawResult.isNullOrBlank() || rawResult == "null") return@evaluateJavascript
                val unescaped = JSONTokener(rawResult).nextValue() as? String ?: return@evaluateJavascript
                val arr = JSONArray(unescaped)
                for (i in 0 until arr.length()) {
                    val obj = arr.getJSONObject(i)
                    val u = obj.optString("u")
                    val t = obj.optString("t")
                    val c = obj.optString("c", "VPAGE")
                    val b = obj.optString("b", "PAGE")
                    val p = obj.optInt("p", 50)
                    if (u.isNotBlank()) addItem(ExtractedItem(u, t.ifBlank { u }, c, b, p), refreshNow = false)
                }
                renderResults()
                val vCount = itemsMap.values.count { it.category == "VIDEO" }
                val vpCount = itemsMap.values.count { it.category == "VPAGE" }
                val prCount = itemsMap.values.count { it.category == "PREVIEW" }
                statusText.text = "$vCount main stream(s), $vpCount video page(s) ($prCount previews hidden)."
            } catch (e: Exception) {
                statusText.text = "Scan complete (${itemsMap.size} items)."
            }
        }
    }

    private fun addItem(item: ExtractedItem, refreshNow: Boolean = true) {
        val existing = itemsMap[item.url]
        if (existing == null || item.priority > existing.priority) {
            itemsMap[item.url] = item
            if (refreshNow) {
                renderResults()
                val vCount = itemsMap.values.count { it.category == "VIDEO" }
                statusText.text = "Found $vCount main stream(s) (${itemsMap.size} total)."
            }
        }
    }

    private fun switchTab(tab: String) {
        currentTab = tab
        updateTabStyles()
        renderResults()
    }

    private fun updateTabStyles() {
        val vCount = itemsMap.values.count { it.category == "VIDEO" }
        val vpCount = itemsMap.values.count { it.category == "VPAGE" }
        val eCount = itemsMap.values.count { it.category == "EMBED" }
        val pCount = itemsMap.values.count { it.category == "PREVIEW" }

        tabVideosBtn.text = "Main ($vCount)"
        tabVPagesBtn.text = "Pages ($vpCount)"
        tabEmbedsBtn.text = "Embed ($eCount)"
        tabPreviewsBtn.text = "Prev ($pCount)"

        listOf(
            tabVideosBtn to "VIDEO",
            tabVPagesBtn to "VPAGE",
            tabEmbedsBtn to "EMBED",
            tabPreviewsBtn to "PREVIEW"
        ).forEach { (btn, key) ->
            val active = currentTab == key
            btn.background = if (active) roundedBg("#38BDF8", 8) else roundedBg("#0D172A", 8, "#1E3A5F")
            btn.setTextColor(if (active) Color.parseColor("#060B16") else Color.parseColor("#CBD5E1"))
            btn.setTypeface(null, if (active) Typeface.BOLD else Typeface.NORMAL)
        }
    }

    private fun getFilteredItems(): List<ExtractedItem> {
        return itemsMap.values
            .filter { item ->
                item.category == currentTab &&
                    (searchQuery.isEmpty() ||
                        item.url.lowercase().contains(searchQuery) ||
                        item.title.lowercase().contains(searchQuery) ||
                        item.badge.lowercase().contains(searchQuery))
            }
            .sortedByDescending { it.priority }
    }

    private fun renderResults() {
        updateTabStyles()
        resultsContainer.removeAllViews()
        val list = getFilteredItems()

        if (list.isEmpty()) {
            val hintMsg = if (currentTab == "VIDEO") {
                "No main video stream caught yet.\nTap 'Page' above and press Play on the main video, OR switch to 'Pages' tab for related video links."
            } else {
                "No items in this tab."
            }
            val empty = TextView(this).apply {
                text = hintMsg
                setTextColor(Color.parseColor("#64748B"))
                textSize = 13f
                gravity = Gravity.CENTER
                setPadding(dp(16), dp(32), dp(16), dp(32))
            }
            resultsContainer.addView(empty)
            return
        }

        for (item in list) {
            val card = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                background = roundedBg("#0D172A", 10, "#1E3A5F")
                setPadding(dp(12), dp(10), dp(12), dp(10))
            }

            val headRow = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }

            val badgeColor = when (item.badge) {
                "M3U8", "MPD" -> "#A855F7"
                "MP4", "WEBM", "MKV", "VIDEO" -> "#10B981"
                "PAGE" -> "#38BDF8"
                "EMBED" -> "#F59E0B"
                else -> "#64748B"
            }

            val badgeView = TextView(this).apply {
                text = item.badge
                setTextColor(Color.WHITE)
                textSize = 10f
                setTypeface(null, Typeface.BOLD)
                background = roundedBg(badgeColor, 4)
                setPadding(dp(6), dp(2), dp(6), dp(2))
            }
            headRow.addView(badgeView, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { rightMargin = dp(8) })

            val titleView = TextView(this).apply {
                text = item.title
                setTextColor(Color.parseColor("#E0F2FE"))
                textSize = 13f
                setTypeface(null, Typeface.BOLD)
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            }
            headRow.addView(titleView, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            card.addView(headRow)

            val urlView = TextView(this).apply {
                text = item.url
                setTextColor(Color.parseColor("#94A3B8"))
                textSize = 11f
                maxLines = 2
                ellipsize = TextUtils.TruncateAt.MIDDLE
                setPadding(0, dp(4), 0, dp(8))
            }
            card.addView(urlView)

            val btnRow = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.END
            }

            val copyBtn = Button(this).apply {
                text = "Copy"
                setTextColor(Color.parseColor("#E0F2FE"))
                textSize = 11f
                background = roundedBg("#13223B", 6, "#1E3A5F")
                setOnClickListener { copyToClipboard(item.url, "Link copied") }
            }
            btnRow.addView(copyBtn, LinearLayout.LayoutParams(dp(68), dp(32)).apply { rightMargin = dp(6) })

            val downloadBtn = Button(this).apply {
                text = "Download"
                setTextColor(Color.parseColor("#060B16"))
                textSize = 11f
                setTypeface(null, Typeface.BOLD)
                background = roundedBg("#38BDF8", 6)
                setOnClickListener { sendToMainDownloader(item.url) }
            }
            btnRow.addView(downloadBtn, LinearLayout.LayoutParams(dp(86), dp(32)))

            card.addView(btnRow)
            resultsContainer.addView(card, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(8) })
        }
    }

    private fun copyToClipboard(text: String, toastMsg: String) {
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText("DeshiLink", text))
        Toast.makeText(this, toastMsg, Toast.LENGTH_SHORT).show()
    }

    private fun copyAllFiltered() {
        val list = getFilteredItems()
        if (list.isEmpty()) {
            Toast.makeText(this, "Nothing to copy", Toast.LENGTH_SHORT).show()
            return
        }
        copyToClipboard(list.joinToString("\n") { it.url }, "Copied ${list.size} links")
    }

    private fun sendFilteredToBulkQueue() {
        val list = getFilteredItems()
        if (list.isEmpty()) {
            Toast.makeText(this, "No links in this tab", Toast.LENGTH_SHORT).show()
            return
        }
        val joined = list.joinToString("\n") { it.url }
        if (callingActivity != null) {
            setResult(RESULT_OK, Intent().putExtra("extra_bulk_urls", joined))
            finish()
        } else {
            copyToClipboard(joined, "Copied ${list.size} links for Bulk Queue")
            startActivity(Intent(this, MainActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            })
        }
    }

    private fun exportFilteredTxt() {
        val list = getFilteredItems()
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
                action = Intent.ACTION_SEND
                type = "text/plain"
                putExtra(Intent.EXTRA_TEXT, url)
                addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            })
        }
    }
}
