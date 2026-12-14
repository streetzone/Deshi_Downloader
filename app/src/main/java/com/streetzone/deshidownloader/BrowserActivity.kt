package com.streetzone.deshidownloader

import android.annotation.SuppressLint
import android.app.Activity
import android.app.AlertDialog
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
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
import android.webkit.WebStorage
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.ArrayAdapter
import android.widget.TextView
import android.widget.Toast
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder
import kotlin.concurrent.thread

/**
 * Prime In-App Mini Browser & Search Activity.
 * - Dedicated Google & URL omnibox + Start Page with official SVG logos & custom shortcuts
 * - Never exits on download: opens an in-browser Bottom Sheet popup powered by Engine
 * - Background download queue badge + automatic cookie extraction
 */
class BrowserActivity : Activity() {

    private lateinit var web: WebView
    private lateinit var urlInput: EditText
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

    @SuppressLint("SetJavaScriptEnabled", "JavascriptInterface")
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

        // Top Prime Bar
        val topBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(8), dp(8), dp(8), dp(8))
            setBackgroundColor(0xFF111319.toInt())
        }

        val closeBtn = makeTopBtn("←") { finish() }
        val backBtn = makeTopBtn("‹") { if (web.canGoBack()) web.goBack() else loadStartPage() }
        val fwdBtn = makeTopBtn("›") { if (web.canGoForward()) web.goForward() }
        val homeBtn = makeTopBtn("⌂") { saveLastUrl(""); loadStartPage() }

        urlInput = EditText(this).apply {
            hint = "Search Google or enter URL..."
            setHintTextColor(0xFF6B7280.toInt())
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
            setSingleLine(true)
            imeOptions = EditorInfo.IME_ACTION_GO
            setPadding(dp(12), dp(8), dp(12), dp(8))
            background = GradientDrawable().apply {
                setColor(0xFF1A1D26.toInt())
                cornerRadius = dp(99).toFloat()
                setStroke(dp(1), 0xFF2A2E3D.toInt())
            }
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                leftMargin = dp(4)
                rightMargin = dp(4)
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

        val refreshBtn = makeTopBtn("↻") {
            if (currentUrl.isBlank()) loadStartPage() else web.reload()
        }

        topBar.addView(closeBtn)
        topBar.addView(backBtn)
        topBar.addView(fwdBtn)
        topBar.addView(homeBtn)
        topBar.addView(urlInput)
        val extractBtn=makeTopBtn("🔗"){val u=web.url?:currentUrl;val i=android.content.Intent(this@BrowserActivity,LinkExtractorActivity::class.java);if(!u.isNullOrBlank())i.putExtra("url",u);startActivity(i)}
topBar.addView(extractBtn)
topBar.addView(refreshBtn)
        val menuBtn = makeTopBtn("⋮") { showBrowserMenu() }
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
                val low = u.lowercase().substringBefore("?")
                if (low.endsWith(".mp4") || low.endsWith(".m3u8") || low.endsWith(".webm")) {
                    detectedStreamUrl = u
                }
                return super.shouldInterceptRequest(view, request)
            }

            override fun doUpdateVisitedHistory(view: WebView?, url: String?, isReload: Boolean) {
                super.doUpdateVisitedHistory(view, url, isReload)
                if (!url.isNullOrBlank() && !url.startsWith("about:") && !url.startsWith("https://deshi.local")) {
                    currentUrl = url
                    saveLastUrl(url)
                    if (!urlInput.hasFocus()) urlInput.setText(url)
                    detectedStreamUrl = ""
                }
            }

            override fun onPageFinished(view: WebView?, url: String?) {
                if (!url.isNullOrBlank() && !url.startsWith("about:") && !url.startsWith("https://deshi.local")) {
                    currentUrl = url
                    saveLastUrl(url)
                    addHistoryEntry(url, view?.title ?: url)
                    urlInput.setText(url)
                    detectedStreamUrl = ""
                } else if (url?.startsWith("https://deshi.local") == true) {
                    currentUrl = ""
                    urlInput.setText("")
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

        // Bottom Floating Matte Bar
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

        val cookieBtn = TextView(this).apply {
            text = "Save Cookies"
            setTextColor(0xFFD4AF37.toInt())
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            setPadding(dp(13), dp(10), dp(13), dp(10))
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

        bottomBar.addView(dlFabText)
        bottomBar.addView(spacer(8))
        bottomBar.addView(cookieBtn)
        root.addView(bottomBar)

        // In-Browser Download Bottom Sheet
        sheetScrim = buildDownloadSheet()
        sheetScrim.visibility = View.GONE
        root.addView(sheetScrim)

        setContentView(root)
        mainHandler.post(queuePoll)

        val initial = intent.getStringExtra(EXTRA_START_URL) ?: ""
        if (initial.isNotBlank()) navigate(initial) else loadStartPage()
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
            setOnClickListener { /* consume */ }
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
        val adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, list)
        sheetFolderSpinner.adapter = adapter
    }

    private fun renderSheetChips(heights: List<Int>) {
        sheetChipsWrap.removeAllViews()
        val options = mutableListOf<Triple<String, String, String>>() // label, mode, height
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
        currentUrl = url
        urlInput.setText(url)
        web.loadUrl(url)
    }

    private fun getCustomShortcuts(): JSONArray {
        val raw = getSharedPreferences("deshi_browser", MODE_PRIVATE).getString("shortcuts", "[]") ?: "[]"
        return try { JSONArray(raw) } catch (_: Throwable) { JSONArray() }
    }

    private fun saveCustomShortcuts(arr: JSONArray) {
        getSharedPreferences("deshi_browser", MODE_PRIVATE).edit().putString("shortcuts", arr.toString()).apply()
    }

    private fun loadStartPage() {
        currentUrl = ""
        urlInput.setText("")
        val customJson = getCustomShortcuts().toString()
        val html = """
<!doctype html><html><head><meta name="viewport" content="width=device-width,initial-scale=1">
<style>
*{box-sizing:border-box}
body{margin:0;background:#0b0c10;color:#eef2ff;font-family:system-ui,sans-serif;padding:20px 16px 96px}
.sbox{display:flex;gap:8px;background:#141720;border:1px solid #262b3b;border-radius:14px;padding:6px 6px 6px 14px;margin-bottom:22px}
.sbox input{flex:1;min-width:0;background:none;border:0;outline:0;color:#fff;font-size:14.5px}
.sbox button{border:0;border-radius:10px;background:#0e7490;color:#fff;font-weight:700;padding:10px 14px;font-size:13px}
h3{font-size:12px;letter-spacing:.9px;text-transform:uppercase;color:#8b93ab;margin:0 0 12px}
.grid{display:grid;grid-template-columns:repeat(3,1fr);gap:10px}
.tile{position:relative;display:flex;flex-direction:column;align-items:center;justify-content:center;gap:8px;text-decoration:none;background:#12141c;border:1px solid #232736;border-radius:15px;padding:16px 6px;color:#eef2ff;font-size:12px;font-weight:650;text-align:center}
.ico{width:38px;height:38px;border-radius:11px;display:grid;place-items:center;background:#181b26;overflow:hidden}
.ico img{width:24px;height:24px;border-radius:5px}
.del{position:absolute;top:5px;right:6px;font-size:11px;color:#8b93ab;padding:2px 5px}
</style></head><body>
<div class="sbox">
  <input id="sq" type="text" placeholder="Search Google or type website...">
  <button onclick="goSearch()">Go</button>
</div>
<h3>Quick Shortcuts</h3>
<div class="grid" id="grid"></div>
<script>
const BUILTIN=[
  {n:'YouTube',u:'https://m.youtube.com',svg:'<svg viewBox="0 0 24 24" width="24" height="24"><rect width="24" height="17" y="3.5" rx="4" fill="#FF0000"/><polygon points="10,8.5 16,12 10,15.5" fill="#fff"/></svg>'},
  {n:'Instagram',u:'https://www.instagram.com',svg:'<svg viewBox="0 0 24 24" width="24" height="24"><defs><linearGradient id="ig" x1="0" y1="1" x2="1" y2="0"><stop offset="0" stop-color="#f58529"/><stop offset=".5" stop-color="#dd2a7b"/><stop offset="1" stop-color="#8134af"/></linearGradient></defs><rect width="20" height="20" x="2" y="2" rx="5.5" fill="url(#ig)"/><circle cx="12" cy="12" r="4.2" fill="none" stroke="#fff" stroke-width="2"/><circle cx="17.2" cy="6.8" r="1.2" fill="#fff"/></svg>'},
  {n:'Facebook',u:'https://m.facebook.com',svg:'<svg viewBox="0 0 24 24" width="24" height="24"><circle cx="12" cy="12" r="10.5" fill="#1877F2"/><path d="M13.5 19v-6.2h2.1l.3-2.4h-2.4V8.9c0-.7.2-1.2 1.2-1.2h1.3V5.5c-.2 0-1-.1-1.9-.1-1.9 0-3.2 1.1-3.2 3.3v1.7H8.8v2.4h2.1V19h2.6z" fill="#fff"/></svg>'},
  {n:'X / Twitter',u:'https://x.com',svg:'<svg viewBox="0 0 24 24" width="22" height="22"><rect width="22" height="22" x="1" y="1" rx="6" fill="#000"/><path d="M16.8 5h2.3l-5 5.8L20 19h-4.6l-3.6-4.7L7.6 19H5.3l5.4-6.2L5 5h4.7l3.2 4.3L16.8 5zm-.8 12.6h1.3L8.9 6.3H7.5l8.5 11.3z" fill="#fff"/></svg>'},
  {n:'Google',u:'https://www.google.com',svg:'<svg viewBox="0 0 24 24" width="22" height="22"><circle cx="12" cy="12" r="10" fill="#fff"/><path d="M12 10.5v3.2h4.5c-.2 1.1-1.3 3.2-4.5 3.2a5 5 0 1 1 0-10c1.4 0 2.4.6 3 1.2l2.1-2A8 8 0 1 0 12 20c4.6 0 7.7-3.2 7.7-7.8 0-.5 0-1-.1-1.7H12z" fill="#4285F4"/></svg>'}
];
let CUSTOM=$customJson;
function render(){
  const g=document.getElementById('grid');g.innerHTML='';
  BUILTIN.forEach(it=>{
    const a=document.createElement('a');a.className='tile';a.href=it.u;
    a.innerHTML='<div class="ico">'+it.svg+'</div><span>'+it.n+'</span>';
    g.appendChild(a);
  });
  CUSTOM.forEach((it,idx)=>{
    const a=document.createElement('a');a.className='tile';a.href=it.u;
    const dom=it.u.replace(/^https?:\/\//,'').split('/')[0];
    a.innerHTML='<span class="del" onclick="event.preventDefault();event.stopPropagation();delCustom('+idx+')">✕</span><div class="ico"><img src="https://www.google.com/s2/favicons?sz=128&domain='+encodeURIComponent(dom)+'" onerror="this.style.display=\'none\'"></div><span></span>';
    a.querySelector('span:last-child').textContent=it.n;
    g.appendChild(a);
  });
  const add=document.createElement('div');add.className='tile';add.style.borderStyle='dashed';add.style.color='#d4af37';
  add.innerHTML='<div class="ico" style="color:#d4af37;font-size:20px;font-weight:800">+</div><span>Add Shortcut</span>';
  add.onclick=()=>DeshiBrowser.addShortcutPrompt();
  g.appendChild(add);
}
function goSearch(){
  const v=document.getElementById('sq').value.trim();
  if(v)DeshiBrowser.navigate(v);
}
document.getElementById('sq').addEventListener('keydown',e=>{if(e.key==='Enter')goSearch();});
function delCustom(i){DeshiBrowser.removeShortcut(i);}
render();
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
        } else {
            super.onBackPressed()
        }
    }

    override fun onDestroy() {
        mainHandler.removeCallbacksAndMessages(null)
        super.onDestroy()
    }

    private fun makeTopBtn(label: String, onClick: () -> Unit): TextView {
        return TextView(this).apply {
            text = label
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f)
            setPadding(dp(8), dp(6), dp(8), dp(6))
            setOnClickListener { onClick() }
        }
    }

    private fun spacer(dpVal: Int): View = View(this).apply {
        layoutParams = LinearLayout.LayoutParams(dp(dpVal), 1)
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    private fun bPrefs() = getSharedPreferences("deshi_browser", MODE_PRIVATE)

    private fun saveLastUrl(u: String) {
        bPrefs().edit().putString("last_url", u).apply()
    }

    private fun getLastUrl(): String = bPrefs().getString("last_url", "") ?: ""

    private fun addHistoryEntry(url: String, title: String) {
        if (url.isBlank() || url.startsWith("https://deshi.local")) return
        try {
            val arr = JSONArray(bPrefs().getString("history", "[]") ?: "[]")
            val out = JSONArray()
            out.put(JSONObject().put("u", url).put("t", title.ifBlank { url }).put("ts", System.currentTimeMillis()))
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                if (obj.optString("u") != url && out.length() < 80) out.put(obj)
            }
            bPrefs().edit().putString("history", out.toString()).apply()
        } catch (_: Throwable) {}
    }

    private fun showBrowserMenu() {
        val opts = arrayOf("Browser History", "Extract Page Links", "Clear History", "Clear All Data (Cache, Cookies, History)", "Go Home")
        AlertDialog.Builder(this)
            .setTitle("Browser Options")
            .setItems(opts) { _, which ->
                when (which) {
                    0 -> showHistoryDialog()
                    1 -> {
                        val u = web.url ?: currentUrl
                        val i = android.content.Intent(this, LinkExtractorActivity::class.java)
                        if (u.isNotBlank()) i.putExtra("url", u)
                        startActivity(i)
                    }
                    2 -> {
                        bPrefs().edit().remove("history").apply()
                        Toast.makeText(this, "History cleared", Toast.LENGTH_SHORT).show()
                    }
                    3 -> clearAllBrowserData()
                    4 -> { saveLastUrl(""); loadStartPage() }
                }
            }
            .show()
    }

    private fun showHistoryDialog() {
        val arr = try { JSONArray(bPrefs().getString("history", "[]") ?: "[]") } catch (_: Throwable) { JSONArray() }
        if (arr.length() == 0) {
            Toast.makeText(this, "No browsing history yet", Toast.LENGTH_SHORT).show()
            return
        }
        val labels = Array(arr.length()) { i ->
            val o = arr.optJSONObject(i)
            val t = o?.optString("t") ?: ""
            val u = o?.optString("u") ?: ""
            if (t.isNotBlank() && t != u) "$t\n$u" else u
        }
        AlertDialog.Builder(this)
            .setTitle("Browser History (${arr.length()})")
            .setItems(labels) { _, which ->
                val u = arr.optJSONObject(which)?.optString("u") ?: ""
                if (u.isNotBlank()) navigate(u)
            }
            .setNeutralButton("Clear History") { _, _ ->
                bPrefs().edit().remove("history").apply()
                Toast.makeText(this, "History cleared", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("Close", null)
            .show()
    }

    private fun clearAllBrowserData() {
        try {
            web.clearCache(true)
            web.clearHistory()
            web.clearFormData()
            CookieManager.getInstance().removeAllCookies(null)
            CookieManager.getInstance().flush()
            WebStorage.getInstance().deleteAllData()
            bPrefs().edit().remove("history").remove("last_url").apply()
            loadStartPage()
            Toast.makeText(this, "All browser data cleared!", Toast.LENGTH_SHORT).show()
        } catch (_: Throwable) {
            Toast.makeText(this, "Cleared local data", Toast.LENGTH_SHORT).show()
        }
    }

    companion object {
        const val EXTRA_START_URL = "start_url"
        const val EXTRA_URL = "url"
    }
}
