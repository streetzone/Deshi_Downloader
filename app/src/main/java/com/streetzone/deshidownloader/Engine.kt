package com.streetzone.deshidownloader

import android.app.job.JobInfo
import android.app.job.JobScheduler
import android.content.ComponentName
import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import android.util.Size
import android.webkit.MimeTypeMap
import com.yausername.ffmpeg.FFmpeg
import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.YoutubeDLRequest
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.Collections
import java.util.TreeMap
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/** Core download, concurrent queue, playlist, Smart DNS, folder, Vault, Schedule, and FFmpeg engine. */
object Engine {
    const val PORT = 18080
    const val SAVE_FOLDER = "DeshiDownloader"
    private const val SCHEDULE_JOB_ID = 7071

    lateinit var app: Context
    private var started = false
    private val ready = CountDownLatch(1)
    @Volatile private var initError: String? = null
    private var server: LocalServer? = null

    private val queuePool = Executors.newFixedThreadPool(3)
    val jobs = ConcurrentHashMap<String, Job>()
    val jobOrder = Collections.synchronizedList(mutableListOf<String>())
    val files = ConcurrentHashMap<String, Uri>()
    val streams: MutableMap<String, Map<String, String>> = Collections.synchronizedMap(
        object : LinkedHashMap<String, Map<String, String>>() {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Map<String, String>>?): Boolean =
                size > 50
        }
    )

    class Opts(
        val proxy: String = "",
        val fast: Boolean = true,
        val subs: Boolean = false,
        val smartDns: Boolean = false,
        val folder: String = "",
        val limitRate: String = "",
        val retries: Int = 1,
        val vault: Boolean = false,
        val incognito: Boolean = false,
        val sponsorBlock: Boolean = false,
        val embedThumb: Boolean = false
    )

    class Job(val id: String, val url: String, val mode: String) {
        @Volatile var status = "queued"
        @Volatile var percent = 0.0
        @Volatile var speed: Double? = null
        @Volatile var eta: Long? = null
        @Volatile var stage = "Queued"
        @Volatile var title: String = url
        @Volatile var file: String? = null
        @Volatile var uri: String? = null
        @Volatile var folder: String = ""
        @Volatile var inVault: Boolean = false
        @Volatile var error: String? = null
        @Volatile var expected = 0
        @Volatile var destinations = 0
        @Volatile var cancel = false
        val createdAt = System.currentTimeMillis()
    }

    @Synchronized
    fun init(ctx: Context) {
        if (started) return
        started = true
        app = ctx.applicationContext
        try {
            server = LocalServer(app).also { it.start(5000, false) }
        } catch (e: Exception) {
            initError = "Could not start local server: ${e.message}"
        }
        thread(isDaemon = true) {
            try {
                YoutubeDL.getInstance().init(app)
                FFmpeg.getInstance().init(app)
            } catch (e: Throwable) {
                initError = e.message ?: e.toString()
            } finally {
                ready.countDown()
            }
        }
    }

    private fun awaitReady() {
        ready.await(180, TimeUnit.SECONDS)
        initError?.let { throw RuntimeException("Engine failed to start: $it") }
    }

    private fun JSONObject.str(k: String): String? = if (isNull(k)) null else optString(k)

    private fun isNone(f: JSONObject, k: String): Boolean = f.isNull(k) || f.optString(k) == "none"

    private fun clean(e: Throwable): String {
        val m = e.message ?: e.toString()
        val i = m.lastIndexOf("ERROR: ")
        return (if (i >= 0) m.substring(i + 7) else m).trim().take(300)
    }

    fun sanitizeFolder(raw: String): String {
        val s = raw.trim().replace(Regex("""[\\/:*?"<>|]+"""), "_").trim('.')
        return if (s.equals("General", ignoreCase = true) || s.equals(SAVE_FOLDER, ignoreCase = true)) "" else s
    }

    // ----------------------------------------------------------------- single & playlist info
    fun getInfo(url: String, proxy: String = "", smartDns: Boolean = false): JSONObject {
        awaitReady()
        val req = YoutubeDLRequest(url)
        req.addOption("--dump-single-json")
        req.addOption("--no-playlist")
        req.addOption("--no-warnings")
        req.addOption("--skip-download")
        common(req, proxy, smartDns)
        val out = try {
            YoutubeDL.getInstance().execute(req, null, null).out
        } catch (e: Exception) {
            val msg = clean(e)
            val isYtErr = msg.contains("format", ignoreCase = true) ||
                msg.contains("SABR", ignoreCase = true) ||
                msg.contains("sign in", ignoreCase = true) ||
                msg.contains("no longer supported", ignoreCase = true)
            if (isYtErr) {
                var recovered: String? = null
                var lastE: Exception = e
                val clients = listOf(
                    "android_vr" to false,
                    "android,ios" to false,
                    "mweb,web" to true
                )
                for ((client, useCookies) in clients) {
                    val fb = YoutubeDLRequest(url)
                    fb.addOption("--dump-single-json")
                    fb.addOption("--no-playlist")
                    fb.addOption("--no-warnings")
                    fb.addOption("--skip-download")
                    fb.addOption("--extractor-args", "youtube:player_client=$client")
                    common(fb, proxy, smartDns, includeCookies = useCookies)
                    try {
                        recovered = YoutubeDL.getInstance().execute(fb, null, null).out
                        break
                    } catch (e2: Exception) {
                        lastE = e2
                    }
                }
                recovered ?: throw RuntimeException(clean(lastE))
            } else {
                throw RuntimeException(msg)
            }
        }
        val line = out.lineSequence().lastOrNull { it.trimStart().startsWith("{") }
            ?: throw RuntimeException("No video found at this link")
        val d = JSONObject(line)
        val formats = d.optJSONArray("formats") ?: JSONArray()

        val dur = if (d.isNull("duration")) 0.0 else d.optDouble("duration", 0.0)
        fun sizeOf(f: JSONObject): Long {
            var s = f.optLong("filesize", 0)
            if (s <= 0) s = f.optLong("filesize_approx", 0)
            if (s <= 0) {
                val tbr = f.optDouble("tbr", 0.0)
                if (tbr > 0 && dur > 0) s = (tbr * dur * 125).toLong()
            }
            return s
        }
        fun heightOf(f: JSONObject): Int {
            val h = f.optInt("height", 0)
            if (h > 0) return h
            val res = f.str("resolution")
            if (res != null) Regex("""\d+x(\d+)""").find(res)?.let { return it.groupValues[1].toInt() }
            for (k in listOf("format_note", "format_id", "format")) {
                val t = f.str(k) ?: continue
                Regex("""(\d{3,4})p""").find(t)?.let { return it.groupValues[1].toInt() }
            }
            return 0
        }
        var audioSize = 0L
        val byHeight = TreeMap<Int, JSONObject>(Comparator<Int> { a, b -> b.compareTo(a) })
        for (i in 0 until formats.length()) {
            val f = formats.optJSONObject(i) ?: continue
            val vNone = !f.isNull("vcodec") && f.optString("vcodec") == "none"
            val aNone = !f.isNull("acodec") && f.optString("acodec") == "none"
            if (vNone) {
                if (!aNone) audioSize = maxOf(audioSize, sizeOf(f))
                continue
            }
            val h = heightOf(f)
            if (h <= 0) continue
            val cur = byHeight[h]
            if (cur == null || sizeOf(f) > sizeOf(cur)) byHeight[h] = f
        }
        val heights = JSONArray()
        for ((h, f) in byHeight) {
            var s = sizeOf(f)
            val aNone = !f.isNull("acodec") && f.optString("acodec") == "none"
            if (s > 0 && aNone) s += audioSize
            heights.put(JSONObject().put("h", h).put("size", if (s > 0) s else JSONObject.NULL))
        }
        var total = d.optLong("filesize", 0)
        if (total <= 0) total = d.optLong("filesize_approx", 0)

        return JSONObject()
            .put("title", d.str("title") ?: JSONObject.NULL)
            .put("thumbnail", d.str("thumbnail") ?: JSONObject.NULL)
            .put("duration", if (d.isNull("duration")) JSONObject.NULL else d.optDouble("duration"))
            .put("uploader", d.str("uploader") ?: d.str("channel") ?: JSONObject.NULL)
            .put("site", d.str("extractor_key") ?: d.str("extractor") ?: JSONObject.NULL)
            .put("heights", heights)
            .put("total_size", if (total > 0) total else JSONObject.NULL)
            .put("preview", pickPreview(d, formats) ?: JSONObject.NULL)
    }

    fun getPlaylistInfo(url: String, proxy: String = "", smartDns: Boolean = false): JSONObject {
        awaitReady()
        val req = YoutubeDLRequest(url)
        req.addOption("--flat-playlist")
        req.addOption("--dump-single-json")
        req.addOption("--no-warnings")
        req.addOption("--skip-download")
        common(req, proxy, smartDns)
        val out = try {
            YoutubeDL.getInstance().execute(req, null, null).out
        } catch (e: Exception) {
            throw RuntimeException(clean(e))
        }
        val line = out.lineSequence().lastOrNull { it.trimStart().startsWith("{") }
            ?: throw RuntimeException("No playlist found at this link")
        val d = JSONObject(line)
        val rawEntries = d.optJSONArray("entries") ?: JSONArray()
        val entries = JSONArray()
        for (i in 0 until rawEntries.length()) {
            val e = rawEntries.optJSONObject(i) ?: continue
            val videoUrl = e.str("url") ?: e.str("webpage_url") ?: continue
            val fullUrl = if (videoUrl.startsWith("http")) videoUrl else "https://www.youtube.com/watch?v=$videoUrl"
            entries.put(
                JSONObject()
                    .put("title", e.str("title") ?: "Video ${i + 1}")
                    .put("url", fullUrl)
                    .put("duration", if (e.isNull("duration")) JSONObject.NULL else e.optDouble("duration"))
                    .put("uploader", e.str("uploader") ?: e.str("channel") ?: JSONObject.NULL)
            )
        }
        if (entries.length() == 0) {
            entries.put(
                JSONObject()
                    .put("title", d.str("title") ?: url)
                    .put("url", d.str("webpage_url") ?: url)
                    .put("duration", if (d.isNull("duration")) JSONObject.NULL else d.optDouble("duration"))
                    .put("uploader", d.str("uploader") ?: JSONObject.NULL)
            )
        }
        return JSONObject()
            .put("title", d.str("title") ?: "Playlist")
            .put("entries", entries)
    }

    private fun better(a: IntArray, b: IntArray): Boolean {
        for (i in a.indices) if (a[i] != b[i]) return a[i] > b[i]
        return false
    }

    private fun pickPreview(d: JSONObject, formats: JSONArray): JSONObject? {
        var best: JSONObject? = null
        var bestScore = intArrayOf()
        for (i in 0 until formats.length()) {
            val f = formats.optJSONObject(i) ?: continue
            if (f.str("url") == null) continue
            if (isNone(f, "vcodec") || isNone(f, "acodec")) continue
            val proto = f.str("protocol") ?: ""
            if (!(proto.startsWith("http") || proto.startsWith("m3u8"))) continue
            val h = f.optInt("height", 0)
            val low = h <= 720
            val score = intArrayOf(if (low) 1 else 0, if (proto.startsWith("http")) 1 else 0, if (low) h else -h)
            if (best == null || better(score, bestScore)) {
                best = f
                bestScore = score
            }
        }
        val f = best ?: return null
        val token = UUID.randomUUID().toString().replace("-", "")
        val headers = LinkedHashMap<String, String>()
        for (src in listOf(d.optJSONObject("http_headers"), f.optJSONObject("http_headers"))) {
            if (src == null) continue
            val keys = src.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                if (!src.isNull(k)) headers[k] = src.getString(k)
            }
        }
        headers.keys.removeAll { it.equals("Accept-Encoding", ignoreCase = true) }
        streams[token] = headers
        val url = f.getString("url")
        val hls = (f.str("protocol") ?: "").startsWith("m3u8") || url.substringBefore("?").contains(".m3u8")
        val src = "/proxy?t=$token&u=" + java.net.URLEncoder.encode(url, "UTF-8")
        return JSONObject().put("src", src).put("hls", hls)
    }

    // ----------------------------------------------------------------- concurrent download queue
    fun startJob(
        url: String,
        mode: String,
        height: String,
        abr: String,
        opts: Opts = Opts(),
        titleHint: String = ""
    ): String {
        val id = UUID.randomUUID().toString().replace("-", "").take(10)
        val cleanFolder = sanitizeFolder(opts.folder)
        if (!opts.vault && cleanFolder.isNotEmpty()) createFolder(cleanFolder)
        val job = Job(id, url, mode).apply {
            folder = cleanFolder
            inVault = opts.vault
            if (titleHint.isNotBlank()) title = titleHint
        }
        jobs[id] = job
        synchronized(jobOrder) {
            jobOrder.add(0, id)
            while (jobOrder.size > 40) {
                val old = jobOrder.removeAt(jobOrder.size - 1)
                if (jobs[old]?.status !in listOf("running", "queued")) jobs.remove(old)
            }
        }
        DownloadService.start(app)
        queuePool.execute {
            if (job.cancel) {
                job.status = "cancelled"
                job.stage = "Cancelled"
                checkStopService()
                return@execute
            }
            job.status = "running"
            job.stage = "Starting"
            try {
                runJobWithRetry(id, job, url, mode, height, abr, opts, cleanFolder)
            } finally {
                checkStopService()
            }
        }
        return id
    }

    private fun checkStopService() {
        if (jobs.values.none { it.status == "running" || it.status == "queued" }) {
            DownloadService.stop(app)
        }
    }

    fun cancelJob(id: String) {
        val job = jobs[id] ?: return
        job.cancel = true
        if (job.status == "queued") {
            job.status = "cancelled"
            job.stage = "Cancelled"
            checkStopService()
        }
        try {
            YoutubeDL.getInstance().destroyProcessById(id)
        } catch (_: Throwable) {
        }
    }

    fun publicJob(job: Job): JSONObject = JSONObject()
        .put("id", job.id)
        .put("url", job.url)
        .put("title", job.title)
        .put("mode", job.mode)
        .put("status", job.status)
        .put("percent", job.percent)
        .put("speed", job.speed ?: JSONObject.NULL)
        .put("eta", job.eta ?: JSONObject.NULL)
        .put("stage", job.stage)
        .put("file", job.file ?: JSONObject.NULL)
        .put("uri", job.uri ?: JSONObject.NULL)
        .put("folder", job.folder)
        .put("vault", job.inVault)
        .put("error", job.error ?: JSONObject.NULL)

    fun allJobs(): JSONArray {
        val out = JSONArray()
        val ids = synchronized(jobOrder) { jobOrder.toList() }
        for (id in ids) {
            val j = jobs[id] ?: continue
            out.put(publicJob(j))
        }
        return out
    }

    private val pctRe = Regex("""\[download\]\s+([\d.]+)%""")
    private val speedRe = Regex("""at\s+([\d.]+)\s*([KMG]?i?B)/s""")
    private val destRe = Regex("""^\[download\] Destination: (.+)$""")
    private val fmtRe = Regex("""\.f[\w-]+\.\w+$""")

    private fun onLine(job: Job, raw: String, eta: Long) {
        val l = raw.trim()
        destRe.find(l)?.let { m ->
            val fname = File(m.groupValues[1]).name
            if (job.title == job.url && fname.isNotBlank()) job.title = fname
            if (job.destinations == 0) job.expected = if (fmtRe.containsMatchIn(m.groupValues[1])) 2 else 1
            job.destinations++
            return
        }
        val m = pctRe.find(l)
        if (m != null) {
            val frac = (m.groupValues[1].toDoubleOrNull() ?: 0.0) / 100.0
            val expected = if (job.expected > 0) job.expected else 1
            val done = maxOf(0, job.destinations - 1)
            job.percent = minOf(99.0, (done + frac) / expected * 100.0)
            speedRe.find(l)?.let { s ->
                val v = s.groupValues[1].toDoubleOrNull() ?: 0.0
                val mult = when (s.groupValues[2].uppercase()) {
                    "KIB", "KB" -> 1024.0
                    "MIB", "MB" -> 1024.0 * 1024
                    "GIB", "GB" -> 1024.0 * 1024 * 1024
                    else -> 1.0
                }
                job.speed = v * mult
            }
            job.eta = if (eta >= 0) eta else null
            job.stage = "Downloading"
            return
        }
        when {
            l.startsWith("[Merger]") -> setStage(job, "Merging video and audio")
            l.startsWith("[ExtractAudio]") -> setStage(job, "Converting to MP3")
            l.startsWith("[Fixup") || l.startsWith("[VideoRemuxer]") || l.startsWith("[VideoConvertor]") ||
                l.startsWith("[Metadata]") -> setStage(job, "Processing")
        }
    }

    private fun setStage(job: Job, s: String) {
        job.percent = 99.0
        job.speed = null
        job.eta = null
        job.stage = s
    }

    private fun runJobWithRetry(
        id: String,
        job: Job,
        url: String,
        mode: String,
        height: String,
        abr: String,
        opts: Opts,
        folder: String
    ) {
        val maxAttempts = (opts.retries.coerceIn(0, 3)) + 1
        var lastErr: Throwable? = null
        for (attempt in 1..maxAttempts) {
            if (job.cancel) {
                job.status = "cancelled"
                job.stage = "Cancelled"
                return
            }
            if (attempt > 1) {
                job.destinations = 0
                job.expected = 0
                job.percent = 0.0
                job.stage = "Retrying ($attempt/$maxAttempts)..."
                try { Thread.sleep(2000) } catch (_: InterruptedException) {}
            }
            try {
                runSingleAttempt(id, job, url, mode, height, abr, opts, folder)
                return
            } catch (e: Throwable) {
                lastErr = e
                if (job.cancel) {
                    job.status = "cancelled"
                    job.stage = "Cancelled"
                    return
                }
            }
        }
        job.status = "error"
        job.error = clean(lastErr ?: RuntimeException("Download failed"))
    }

    private fun runSingleAttempt(
        id: String,
        job: Job,
        url: String,
        mode: String,
        height: String,
        abr: String,
        opts: Opts,
        folder: String
    ) {
        val dir = File(app.externalCacheDir ?: app.cacheDir, "jobs/$id")
        try {
            awaitReady()
            dir.mkdirs()
            val req = YoutubeDLRequest(url)
            req.addOption("--no-playlist")
            req.addOption("--newline")
            common(req, opts.proxy, opts.smartDns)
            if (opts.fast) req.addOption("--concurrent-fragments", "4")
            if (opts.limitRate.isNotBlank()) req.addOption("--limit-rate", opts.limitRate.trim())
            if (opts.sponsorBlock) req.addOption("--sponsorblock-remove", "sponsor,intro,outro")
            if (opts.embedThumb) req.addOption("--embed-thumbnail")
            if (opts.subs) {
                req.addOption("--write-subs")
                req.addOption("--sub-langs", "en.*,bn.*")
                req.addOption("--embed-subs")
            }
            req.addOption("-o", dir.absolutePath + "/%(title).80B [%(id)s].%(ext)s")
            if (mode == "audio") {
                req.addOption("-f", "bestaudio/best")
                req.addOption("-x")
                req.addOption("--audio-format", "mp3")
                val q = if (abr in listOf("128", "192", "320")) abr else "192"
                req.addOption("--audio-quality", q + "K")
            } else {
                val fmt = when {
                    height == "worst" -> "worstvideo+worstaudio/worst"
                    height.isNotEmpty() -> {
                        val h = height.toInt()
                        "bestvideo[height<=$h]+bestaudio/best[height<=$h]/best"
                    }
                    else -> "bestvideo+bestaudio/best"
                }
                req.addOption("-f", fmt)
                req.addOption("--merge-output-format", "mp4")
            }

            try {
                YoutubeDL.getInstance().execute(req, id) { _, eta, line -> onLine(job, line, eta) }
            } catch (e: Throwable) {
                val msg = clean(e)
                val isYtErr = msg.contains("format", ignoreCase = true) ||
                    msg.contains("SABR", ignoreCase = true) ||
                    msg.contains("sign in", ignoreCase = true) ||
                    msg.contains("no longer supported", ignoreCase = true)
                if (!job.cancel && isYtErr) {
                    var ok = false
                    var lastErr: Throwable = e
                    val clients = listOf(
                        "android_vr" to false,
                        "android,ios" to false,
                        "mweb,web" to true
                    )
                    for ((client, useCookies) in clients) {
                        if (job.cancel) break
                        job.destinations = 0
                        job.expected = 0
                        job.stage = "Trying $client..."
                        val fb = YoutubeDLRequest(url)
                        fb.addOption("--no-playlist")
                        fb.addOption("--newline")
                        fb.addOption("--extractor-args", "youtube:player_client=$client")
                        common(fb, opts.proxy, opts.smartDns, includeCookies = useCookies)
                        if (opts.fast) fb.addOption("--concurrent-fragments", "4")
                        if (opts.limitRate.isNotBlank()) fb.addOption("--limit-rate", opts.limitRate.trim())
                        fb.addOption("-o", dir.absolutePath + "/%(title).80B [%(id)s].%(ext)s")
                        if (mode == "audio") {
                            fb.addOption("-f", "bestaudio/best")
                            fb.addOption("-x")
                            fb.addOption("--audio-format", "mp3")
                        } else {
                            fb.addOption("-f", "bestvideo*+bestaudio/best")
                            fb.addOption("--merge-output-format", "mp4")
                        }
                        try {
                            YoutubeDL.getInstance().execute(fb, id) { _, eta, line -> onLine(job, line, eta) }
                            ok = true
                            break
                        } catch (e2: Throwable) {
                            lastErr = e2
                        }
                    }
                    if (!ok) throw lastErr
                } else {
                    throw e
                }
            }

            val done = dir.listFiles()?.filter {
                it.isFile && !it.name.endsWith(".part") && !it.name.endsWith(".ytdl") &&
                    !it.name.endsWith(".temp") && !it.name.contains(".part-")
            }?.maxByOrNull { it.length() }
                ?: throw RuntimeException("Download finished but the file was not found")

            if (opts.vault) {
                setStage(job, "Securing in Vault")
                saveToVault(done, mode)
                job.uri = "http://127.0.0.1:$PORT/vault-file/" + java.net.URLEncoder.encode(done.name, "UTF-8").replace("+", "%20") + "?inline=1"
                job.update(done.name)
            } else {
                setStage(job, "Saving to Downloads")
                val size = done.length()
                val savedUri = saveToDownloads(done, folder)
                if (!opts.incognito) addHistory(done.name, savedUri, size, mode, folder)
                job.uri = savedUri.toString()
                job.update(done.name)
            }
        } finally {
            dir.deleteRecursively()
        }
    }

    private fun Job.update(name: String) {
        file = name
        title = name
        percent = 100.0
        stage = "Done"
        speed = null
        eta = null
        status = "done"
    }

    private fun mimeOf(name: String): String =
        MimeTypeMap.getSingleton().getMimeTypeFromExtension(name.substringAfterLast('.', "").lowercase())
            ?: "application/octet-stream"

    private fun relPath(folder: String): String {
        val f = sanitizeFolder(folder)
        return if (f.isEmpty()) Environment.DIRECTORY_DOWNLOADS + "/" + SAVE_FOLDER
        else Environment.DIRECTORY_DOWNLOADS + "/" + SAVE_FOLDER + "/" + f
    }

    private fun saveToDownloads(src: File, folder: String): Uri {
        val resolver = app.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, src.name)
            put(MediaStore.MediaColumns.MIME_TYPE, mimeOf(src.name))
            put(MediaStore.MediaColumns.RELATIVE_PATH, relPath(folder))
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
            ?: throw RuntimeException("Could not create the file in Downloads")
        resolver.openOutputStream(uri)!!.use { out -> src.inputStream().use { it.copyTo(out, 256 * 1024) } }
        val fin = ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }
        resolver.update(uri, fin, null, null)
        files[src.name] = uri
        return uri
    }

    fun mime(name: String) = mimeOf(name)

    // ----------------------------------------------------------------- Private Vault (app-private storage)
    fun vaultDir(): File = File(app.filesDir, "vault").apply {
        mkdirs()
        val nm = File(this, ".nomedia")
        if (!nm.exists()) try { nm.createNewFile() } catch (_: Throwable) {}
    }
    private fun vaultIndexFile(): File = File(app.filesDir, "vault.json")
    private fun vaultPinFile(): File = File(app.filesDir, "vault_pin.txt")
    private fun decoyPinFile(): File = File(app.filesDir, "vault_decoy.txt")

    private fun sha256(s: String): String {
        val d = MessageDigest.getInstance("SHA-256").digest(s.toByteArray(Charsets.UTF_8))
        return d.joinToString("") { "%02x".format(it) }
    }

    fun hasVaultPin(): Boolean = vaultPinFile().isFile && vaultPinFile().length() > 0

    fun setVaultPin(pin: String): Boolean {
        val cleanPin = pin.trim()
        if (cleanPin.length < 4) return false
        vaultPinFile().writeText(sha256(cleanPin))
        return true
    }

    fun setDecoyPin(pin: String): Boolean {
        val cleanPin = pin.trim()
        if (cleanPin.length < 4) return false
        decoyPinFile().writeText(sha256(cleanPin))
        return true
    }

    fun checkVaultPinMode(pin: String): String {
        val h = sha256(pin.trim())
        if (hasVaultPin() && vaultPinFile().readText().trim() == h) return "real"
        if (decoyPinFile().isFile && decoyPinFile().readText().trim() == h) return "decoy"
        return "none"
    }

    @Synchronized
    fun vaultList(): JSONArray = try {
        JSONArray(vaultIndexFile().readText())
    } catch (_: Exception) {
        JSONArray()
    }

    fun vaultFile(name: String): File? {
        val safe = File(name).name
        val arr = vaultList()
        for (i in 0 until arr.length()) {
            val o = arr.getJSONObject(i)
            if (o.optString("name") == safe) {
                val stored = o.optString("stored", safe)
                val f = File(vaultDir(), stored)
                if (f.isFile) return f
            }
        }
        val f = File(vaultDir(), safe)
        return if (f.isFile) f else null
    }

    @Synchronized
    private fun saveToVault(src: File, mode: String, displayName: String = src.name) {
        val cleanName = displayName.ifBlank { src.name }
        val storedName = UUID.randomUUID().toString().replace("-", "") + ".vault"
        val dst = File(vaultDir(), storedName)
        src.inputStream().use { inp -> dst.outputStream().use { inp.copyTo(it, 256 * 1024) } }
        val arr = vaultList()
        val out = JSONArray()
        out.put(
            JSONObject()
                .put("name", cleanName)
                .put("stored", storedName)
                .put("size", dst.length())
                .put("ts", System.currentTimeMillis())
                .put("mode", mode)
        )
        for (i in 0 until arr.length()) {
            if (arr.getJSONObject(i).optString("name") != cleanName) out.put(arr.get(i))
        }
        vaultIndexFile().writeText(out.toString())
    }

    @Synchronized
    fun moveLibraryToVault(i: Int): JSONObject {
        val arr = history()
        if (i < 0 || i >= arr.length()) return JSONObject().put("ok", false)
        val item = arr.getJSONObject(i)
        val uriStr = item.getString("uri")
        val uri = Uri.parse(uriStr)
        val name = item.getString("name")
        val mode = item.optString("mode", "video")
        val tmp = File(app.cacheDir, "vtmp_${UUID.randomUUID().toString().take(6)}_$name")
        try {
            app.contentResolver.openInputStream(uri)?.use { inp -> tmp.outputStream().use { inp.copyTo(it, 256 * 1024) } }
                ?: return JSONObject().put("ok", false)
            saveToVault(tmp, mode, name)
            var deleted = false
            try {
                deleted = app.contentResolver.delete(uri, null, null) > 0
            } catch (_: Throwable) {
                deleted = false
            }
            historyRemove(i, false)
            return JSONObject().put("ok", true).put("deleted", deleted).put("uri", uriStr)
        } finally {
            tmp.delete()
        }
    }

    @Synchronized
    fun restoreFromVault(i: Int): Boolean {
        val arr = vaultList()
        if (i < 0 || i >= arr.length()) return false
        val item = arr.getJSONObject(i)
        val name = item.getString("name")
        val mode = item.optString("mode", "video")
        val f = vaultFile(name) ?: return false
        val savedUri = saveToDownloads(f, "")
        addHistory(name, savedUri, f.length(), mode, "")
        f.delete()
        val out = JSONArray()
        for (k in 0 until arr.length()) if (k != i) out.put(arr.get(k))
        vaultIndexFile().writeText(out.toString())
        return true
    }

    @Synchronized
    fun deleteFromVault(i: Int): Boolean {
        val arr = vaultList()
        if (i < 0 || i >= arr.length()) return false
        val name = arr.getJSONObject(i).getString("name")
        vaultFile(name)?.delete()
        val out = JSONArray()
        for (k in 0 until arr.length()) if (k != i) out.put(arr.get(k))
        vaultIndexFile().writeText(out.toString())
        return true
    }

    fun vaultThumbBytes(i: Int): ByteArray? {
        val arr = vaultList()
        if (i < 0 || i >= arr.length()) return null
        val item = arr.getJSONObject(i)
        if (item.optString("mode") == "audio") return null
        val stored = item.optString("stored", item.getString("name"))
        val f = File(vaultDir(), stored).takeIf { it.isFile } ?: vaultFile(item.getString("name")) ?: return null
        val mmr = MediaMetadataRetriever()
        return try {
            mmr.setDataSource(f.absolutePath)
            val bmp = mmr.getFrameAtTime(1_000_000L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                ?: mmr.frameAtTime ?: return null
            val scaled = Bitmap.createScaledBitmap(bmp, 320, 180, true)
            if (scaled != bmp) bmp.recycle()
            val baos = ByteArrayOutputStream()
            scaled.compress(Bitmap.CompressFormat.JPEG, 80, baos)
            scaled.recycle()
            baos.toByteArray()
        } catch (_: Throwable) {
            null
        } finally {
            try { mmr.release() } catch (_: Throwable) {}
        }
    }

    // ----------------------------------------------------------------- Night & Wi-Fi Schedule (JobScheduler)
    private fun schedulesFile(): File = File(app.filesDir, "schedules.json")

    @Synchronized
    fun schedules(): JSONArray = try {
        JSONArray(schedulesFile().readText())
    } catch (_: Exception) {
        JSONArray()
    }

    @Synchronized
    fun addSchedule(
        urlsText: String,
        mode: String,
        height: String,
        abr: String,
        wifiOnly: Boolean,
        delayMinutes: Long,
        smartDns: Boolean,
        proxy: String,
        vault: Boolean,
        folder: String
    ): JSONObject {
        val urls = urlsText.lines().map { it.trim() }.filter { it.startsWith("http") }
        if (urls.isEmpty()) throw RuntimeException("No valid links provided")
        val arr = schedules()
        val id = UUID.randomUUID().toString().take(8)
        val delayMs = (delayMinutes.coerceAtLeast(1L)) * 60_000L
        val runAt = System.currentTimeMillis() + delayMs
        val entry = JSONObject()
            .put("id", id)
            .put("urls", JSONArray(urls))
            .put("count", urls.size)
            .put("mode", mode)
            .put("height", height)
            .put("abr", abr)
            .put("wifiOnly", wifiOnly)
            .put("runAt", runAt)
            .put("smartDns", smartDns)
            .put("proxy", proxy)
            .put("vault", vault)
            .put("folder", folder)
            .put("status", "scheduled")
        arr.put(entry)
        schedulesFile().writeText(arr.toString())
        scheduleNextJob()
        return entry
    }

    @Synchronized
    fun removeSchedule(id: String) {
        val arr = schedules()
        val out = JSONArray()
        for (i in 0 until arr.length()) {
            if (arr.getJSONObject(i).optString("id") != id) out.put(arr.get(i))
        }
        schedulesFile().writeText(out.toString())
        scheduleNextJob()
    }

    @Synchronized
    fun runScheduleById(id: String): Int {
        val arr = schedules()
        var startedCount = 0
        val out = JSONArray()
        for (i in 0 until arr.length()) {
            val s = arr.getJSONObject(i)
            if (s.optString("id") == id) {
                startedCount += dispatchScheduleEntry(s)
            } else {
                out.put(s)
            }
        }
        schedulesFile().writeText(out.toString())
        scheduleNextJob()
        return startedCount
    }

    @Synchronized
    fun runDueSchedules() {
        val now = System.currentTimeMillis()
        val arr = schedules()
        val keep = JSONArray()
        for (i in 0 until arr.length()) {
            val s = arr.getJSONObject(i)
            if (s.optLong("runAt", 0L) <= now + 30_000L) {
                dispatchScheduleEntry(s)
            } else {
                keep.put(s)
            }
        }
        schedulesFile().writeText(keep.toString())
        scheduleNextJob()
    }

    private fun dispatchScheduleEntry(s: JSONObject): Int {
        val urls = s.optJSONArray("urls") ?: return 0
        val opts = Opts(
            proxy = s.optString("proxy", ""),
            fast = true,
            subs = false,
            smartDns = s.optBoolean("smartDns", true),
            folder = s.optString("folder", ""),
            vault = s.optBoolean("vault", false)
        )
        val mode = s.optString("mode", "video")
        val height = s.optString("height", "")
        val abr = s.optString("abr", "192")
        for (i in 0 until urls.length()) {
            startJob(urls.getString(i), mode, height, abr, opts)
        }
        return urls.length()
    }

    private fun scheduleNextJob() {
        val js = app.getSystemService(Context.JOB_SCHEDULER_SERVICE) as? JobScheduler ?: return
        js.cancel(SCHEDULE_JOB_ID)
        val arr = schedules()
        if (arr.length() == 0) return
        var minRunAt = Long.MAX_VALUE
        var needWifi = false
        for (i in 0 until arr.length()) {
            val s = arr.getJSONObject(i)
            val r = s.optLong("runAt", Long.MAX_VALUE)
            if (r < minRunAt) {
                minRunAt = r
                needWifi = s.optBoolean("wifiOnly", true)
            }
        }
        val latency = (minRunAt - System.currentTimeMillis()).coerceAtLeast(5_000L)
        val net = if (needWifi) JobInfo.NETWORK_TYPE_UNMETERED else JobInfo.NETWORK_TYPE_ANY
        val info = JobInfo.Builder(SCHEDULE_JOB_ID, ComponentName(app, ScheduleJobService::class.java))
            .setMinimumLatency(latency)
            .setRequiredNetworkType(net)
            .build()
        js.schedule(info)
    }

    // ----------------------------------------------------------------- FFmpeg tools & Cache
    private fun findFfmpegBinary(): File? {
        val candidates = listOf(
            app.noBackupFilesDir,
            app.filesDir,
            File(app.applicationInfo.nativeLibraryDir)
        )
        for (root in candidates) {
            if (!root.exists()) continue
            val direct = File(root, "libffmpeg.so")
            if (direct.isFile) return direct
            val found = root.walkTopDown().maxDepth(6).firstOrNull {
                it.isFile && (it.name == "ffmpeg" || it.name == "libffmpeg.so") && it.canExecute()
            }
            if (found != null) return found
        }
        return null
    }

    private fun runFfmpeg(args: List<String>) {
        awaitReady()
        val bin = findFfmpegBinary() ?: throw RuntimeException("FFmpeg binary not found")
        val cmd = mutableListOf(bin.absolutePath)
        cmd.addAll(args)
        val pb = ProcessBuilder(cmd)
        val libDirs = linkedSetOf<String>()
        bin.parentFile?.parentFile?.let { File(it, "lib") }?.takeIf { it.isDirectory }?.let { libDirs.add(it.absolutePath) }
        for (base in listOf(app.noBackupFilesDir, app.filesDir)) {
            if (!base.exists()) continue
            base.walkTopDown().maxDepth(7).forEach { f ->
                if (f.isFile && (f.name.endsWith(".so") || f.name.contains(".so."))) {
                    f.parentFile?.absolutePath?.let { libDirs.add(it) }
                }
            }
        }
        libDirs.add(app.applicationInfo.nativeLibraryDir)
        pb.environment()["LD_LIBRARY_PATH"] = libDirs.joinToString(":")
        pb.redirectErrorStream(true)
        val proc = pb.start()
        val out = proc.inputStream.bufferedReader().readText()
        val code = proc.waitFor()
        if (code != 0) throw RuntimeException("FFmpeg failed: " + out.takeLast(220))
    }

    fun convertToMp3(i: Int): JSONObject {
        val arr = history()
        if (i < 0 || i >= arr.length()) throw RuntimeException("Item not found")
        val item = arr.getJSONObject(i)
        val uri = Uri.parse(item.getString("uri"))
        val origName = item.getString("name")
        val base = origName.substringBeforeLast('.', origName)
        val folder = item.optString("folder", "")
        val tmpDir = File(app.cacheDir, "ff_${UUID.randomUUID().toString().take(8)}").apply { mkdirs() }
        try {
            val inp = File(tmpDir, "in.mp4")
            app.contentResolver.openInputStream(uri)?.use { s -> inp.outputStream().use { s.copyTo(it) } }
                ?: throw RuntimeException("Cannot read source file")
            val out = File(tmpDir, "$base.mp3")
            runFfmpeg(listOf("-y", "-i", inp.absolutePath, "-vn", "-acodec", "libmp3lame", "-b:a", "192k", out.absolutePath))
            val saved = saveToDownloads(out, folder)
            addHistory(out.name, saved, out.length(), "audio", folder)
            return JSONObject().put("ok", true).put("file", out.name)
        } finally {
            tmpDir.deleteRecursively()
        }
    }

    fun trimClip(i: Int, startSec: String, endSec: String): JSONObject {
        val arr = history()
        if (i < 0 || i >= arr.length()) throw RuntimeException("Item not found")
        val item = arr.getJSONObject(i)
        val uri = Uri.parse(item.getString("uri"))
        val origName = item.getString("name")
        val ext = origName.substringAfterLast('.', "mp4")
        val base = origName.substringBeforeLast('.', origName)
        val folder = item.optString("folder", "")
        val tmpDir = File(app.cacheDir, "ff_${UUID.randomUUID().toString().take(8)}").apply { mkdirs() }
        try {
            val inp = File(tmpDir, "in.$ext")
            app.contentResolver.openInputStream(uri)?.use { s -> inp.outputStream().use { s.copyTo(it) } }
                ?: throw RuntimeException("Cannot read source file")
            val out = File(tmpDir, "${base}_clip.$ext")
            val sTime = startSec.trim().ifBlank { "0" }
            val eTime = endSec.trim()
            val args = mutableListOf("-y", "-i", inp.absolutePath, "-ss", sTime)
            if (eTime.isNotBlank()) {
                args.add("-to")
                args.add(eTime)
            }
            args.addAll(listOf("-c", "copy", "-avoid_negative_ts", "1", out.absolutePath))
            try {
                runFfmpeg(args)
            } catch (_: Throwable) {
                val fb = mutableListOf("-y", "-i", inp.absolutePath, "-ss", sTime)
                if (eTime.isNotBlank()) { fb.add("-to"); fb.add(eTime) }
                fb.addAll(listOf("-c:v", "libx264", "-preset", "veryfast", "-c:a", "aac", out.absolutePath))
                runFfmpeg(fb)
            }
            val saved = saveToDownloads(out, folder)
            addHistory(out.name, saved, out.length(), item.optString("mode", "video"), folder)
            return JSONObject().put("ok", true).put("file", out.name)
        } finally {
            tmpDir.deleteRecursively()
        }
    }

    fun compressForWhatsApp(i: Int): JSONObject {
        val arr = history()
        if (i < 0 || i >= arr.length()) throw RuntimeException("Item not found")
        val item = arr.getJSONObject(i)
        val uri = Uri.parse(item.getString("uri"))
        val origName = item.getString("name")
        val base = origName.substringBeforeLast('.', origName)
        val folder = item.optString("folder", "")
        val tmpDir = File(app.cacheDir, "ff_${UUID.randomUUID().toString().take(8)}").apply { mkdirs() }
        try {
            val inp = File(tmpDir, "in.mp4")
            app.contentResolver.openInputStream(uri)?.use { s -> inp.outputStream().use { s.copyTo(it) } }
                ?: throw RuntimeException("Cannot read source file")
            val out = File(tmpDir, "${base}_wa.mp4")
            runFfmpeg(
                listOf(
                    "-y", "-i", inp.absolutePath,
                    "-vf", "scale='min(720,iw)':-2",
                    "-c:v", "libx264", "-crf", "28", "-preset", "veryfast",
                    "-c:a", "aac", "-b:a", "96k", "-movflags", "+faststart",
                    out.absolutePath
                )
            )
            val saved = saveToDownloads(out, folder)
            addHistory(out.name, saved, out.length(), "video", folder)
            return JSONObject().put("ok", true).put("file", out.name).put("size", out.length())
        } finally {
            tmpDir.deleteRecursively()
        }
    }

    fun convertToGif(i: Int, startSec: String, durSec: String): JSONObject {
        val arr = history()
        if (i < 0 || i >= arr.length()) throw RuntimeException("Item not found")
        val item = arr.getJSONObject(i)
        val uri = Uri.parse(item.getString("uri"))
        val origName = item.getString("name")
        val base = origName.substringBeforeLast('.', origName)
        val folder = item.optString("folder", "")
        val tmpDir = File(app.cacheDir, "ff_${UUID.randomUUID().toString().take(8)}").apply { mkdirs() }
        try {
            val inp = File(tmpDir, "in.mp4")
            app.contentResolver.openInputStream(uri)?.use { s -> inp.outputStream().use { s.copyTo(it) } }
                ?: throw RuntimeException("Cannot read source file")
            val out = File(tmpDir, "${base}.gif")
            runFfmpeg(
                listOf(
                    "-y", "-ss", startSec.ifBlank { "0" }, "-t", durSec.ifBlank { "6" },
                    "-i", inp.absolutePath,
                    "-vf", "fps=12,scale=360:-1:flags=lanczos",
                    out.absolutePath
                )
            )
            val saved = saveToDownloads(out, folder)
            addHistory(out.name, saved, out.length(), "video", folder)
            return JSONObject().put("ok", true).put("file", out.name)
        } finally {
            tmpDir.deleteRecursively()
        }
    }

    fun clearThumbCache(): Long {
        val dir = File(app.cacheDir, "thumbs")
        val sz = dir.walkTopDown().filter { it.isFile }.sumOf { it.length() }
        dir.deleteRecursively()
        return sz
    }

    // ----------------------------------------------------------------- shared options
    fun cookiesFile() = File(app.filesDir, "cookies.txt")

    private fun common(req: YoutubeDLRequest, proxy: String, smartDns: Boolean, includeCookies: Boolean = true) {
        if (proxy.isNotBlank()) {
            req.addOption("--proxy", proxy.trim())
        } else if (smartDns) {
            val port = DohProxy.ensureStarted()
            req.addOption("--proxy", "http://127.0.0.1:$port")
        }
        if (includeCookies) {
            val cf = cookiesFile()
            if (cf.isFile && cf.length() > 0) req.addOption("--cookies", cf.absolutePath)
        }
    }

    // ----------------------------------------------------------------- folders
    private fun foldersFile() = File(app.filesDir, "folders.json")

    @Synchronized
    fun folders(): JSONArray {
        return try {
            JSONArray(foldersFile().readText())
        } catch (_: Exception) {
            JSONArray()
        }
    }

    @Synchronized
    fun createFolder(raw: String): JSONArray {
        val name = sanitizeFolder(raw)
        val arr = folders()
        if (name.isEmpty()) return arr
        for (i in 0 until arr.length()) {
            if (arr.optString(i).equals(name, ignoreCase = true)) return arr
        }
        arr.put(name)
        foldersFile().writeText(arr.toString())
        return arr
    }

    @Synchronized
    fun moveToFolder(i: Int, rawFolder: String): Boolean {
        val arr = history()
        if (i < 0 || i >= arr.length()) return false
        val item = arr.getJSONObject(i)
        val target = sanitizeFolder(rawFolder)
        if (target.isNotEmpty()) createFolder(target)
        val uri = Uri.parse(item.getString("uri"))
        try {
            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.RELATIVE_PATH, relPath(target))
            }
            app.contentResolver.update(uri, values, null, null)
        } catch (_: Exception) {
        }
        item.put("folder", target)
        histFile().writeText(arr.toString())
        return true
    }

    // ----------------------------------------------------------------- thumbnails
    fun thumbnailBytes(i: Int): ByteArray? {
        val arr = history()
        if (i < 0 || i >= arr.length()) return null
        val item = arr.getJSONObject(i)
        if (item.optString("mode") == "audio") return null
        val uriStr = item.optString("uri")
        if (uriStr.isBlank()) return null

        val cacheDir = File(app.cacheDir, "thumbs").apply { mkdirs() }
        val key = UUID.nameUUIDFromBytes(uriStr.toByteArray()).toString() + ".jpg"
        val cached = File(cacheDir, key)
        if (cached.isFile && cached.length() > 0) return cached.readBytes()

        return try {
            val bmp = app.contentResolver.loadThumbnail(Uri.parse(uriStr), Size(320, 180), null)
            val baos = ByteArrayOutputStream()
            bmp.compress(Bitmap.CompressFormat.JPEG, 82, baos)
            bmp.recycle()
            val bytes = baos.toByteArray()
            cached.writeBytes(bytes)
            bytes
        } catch (_: Throwable) {
            null
        }
    }

    // ----------------------------------------------------------------- history / library
    private fun histFile() = File(app.filesDir, "history.json")

    @Synchronized
    fun history(): JSONArray = try {
        JSONArray(histFile().readText())
    } catch (_: Exception) {
        JSONArray()
    }

    @Synchronized
    private fun addHistory(name: String, uri: Uri, size: Long, mode: String, folder: String) {
        val arr = history()
        val out = JSONArray()
        out.put(
            JSONObject()
                .put("name", name)
                .put("uri", uri.toString())
                .put("size", size)
                .put("ts", System.currentTimeMillis())
                .put("mode", mode)
                .put("folder", folder)
        )
        for (i in 0 until minOf(arr.length(), 199)) out.put(arr.get(i))
        histFile().writeText(out.toString())
    }

    @Synchronized
    fun renameHistory(i: Int, rawName: String): Boolean {
        val arr = history()
        if (i < 0 || i >= arr.length()) return false
        val item = arr.getJSONObject(i)
        val oldName = item.getString("name")
        val ext = oldName.substringAfterLast('.', "")
        val cleanNew = rawName.trim().replace(Regex("""[\\/:*?"<>|]+"""), "_")
        if (cleanNew.isBlank()) return false
        val finalName = if (ext.isNotEmpty() && !cleanNew.endsWith(".$ext", ignoreCase = true)) {
            "$cleanNew.$ext"
        } else cleanNew
        val uri = Uri.parse(item.getString("uri"))
        try {
            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, finalName)
            }
            app.contentResolver.update(uri, values, null, null)
        } catch (_: Exception) {
        }
        item.put("name", finalName)
        histFile().writeText(arr.toString())
        return true
    }

    @Synchronized
    fun historyClear() {
        histFile().delete()
    }

    @Synchronized
    fun historyRemove(i: Int, deleteFile: Boolean) {
        val arr = history()
        if (i < 0 || i >= arr.length()) return
        if (deleteFile) {
            try {
                app.contentResolver.delete(Uri.parse(arr.getJSONObject(i).getString("uri")), null, null)
            } catch (_: Exception) {
            }
        }
        val out = JSONArray()
        for (k in 0 until arr.length()) if (k != i) out.put(arr.get(k))
        histFile().writeText(out.toString())
    }

    // ----------------------------------------------------------------- engine updates
    fun currentVersion(): String = try {
        YoutubeDL.getInstance().version(app) ?: "unknown"
    } catch (_: Throwable) {
        "unknown"
    }

    fun updateCheck(): JSONObject {
        awaitReady()
        val current = currentVersion()
        var latest: String? = null
        try {
            val c = URL("https://api.github.com/repos/yt-dlp/yt-dlp/releases/latest").openConnection() as HttpURLConnection
            c.connectTimeout = 6000
            c.readTimeout = 6000
            c.setRequestProperty("Accept", "application/vnd.github+json")
            latest = JSONObject(c.inputStream.bufferedReader().readText()).getString("tag_name")
        } catch (_: Exception) {
        }
        return JSONObject()
            .put("current", current)
            .put("latest", latest ?: JSONObject.NULL)
            .put("update_available", latest != null && current != "unknown" && latest != current)
    }

    fun updateEngine(channel: String = "stable"): String {
        awaitReady()
        val ch = if (channel.equals("nightly", ignoreCase = true)) {
            YoutubeDL.UpdateChannel.NIGHTLY
        } else {
            YoutubeDL.UpdateChannel.STABLE
        }
        val st = YoutubeDL.getInstance().updateYoutubeDL(app, ch)
        return if (st.toString().contains("ALREADY", ignoreCase = true)) "Already up to date." else "Updated ($channel)."
    }

    fun exportBackup(): JSONObject = JSONObject()
        .put("folders", folders())
        .put("history", history())

    @Synchronized
    fun importBackup(raw: String): Boolean {
        return try {
            val o = JSONObject(raw)
            o.optJSONArray("folders")?.let { foldersFile().writeText(it.toString()) }
            o.optJSONArray("history")?.let { histFile().writeText(it.toString()) }
            true
        } catch (_: Throwable) {
            false
        }
    }

    // ----------------------------------------------------------------- In-App APK Auto-Updater
    @Volatile var appUpdState = "idle" // idle, downloading, ready, error
    @Volatile var appUpdPct = 0
    @Volatile var appUpdError = ""

    fun checkAppUpdate(): JSONObject {
        val localBuild = try { app.getString(R.string.build_number).toIntOrNull() ?: 0 } catch (_: Throwable) { 0 }
        val localVer = try { app.packageManager.getPackageInfo(app.packageName, 0).versionName ?: "6.2" } catch (_: Throwable) { "6.2" }
        var tag = ""
        var title = ""
        var apkUrl = ""
        var htmlUrl = "https://github.com/streetzone/Deshi_Downloader/releases"
        var remoteBuild = 0
        try {
            val c = URL("https://api.github.com/repos/streetzone/Deshi_Downloader/releases/latest").openConnection() as HttpURLConnection
            c.connectTimeout = 7000
            c.readTimeout = 7000
            c.setRequestProperty("Accept", "application/vnd.github+json")
            val body = c.inputStream.bufferedReader().use { it.readText() }
            c.disconnect()
            val rel = JSONObject(body)
            tag = rel.optString("tag_name", "")
            title = rel.optString("name", tag)
            htmlUrl = rel.optString("html_url", htmlUrl)
            remoteBuild = Regex("""(\d+)""").findAll(tag).lastOrNull()?.value?.toIntOrNull() ?: 0
            val assets = rel.optJSONArray("assets") ?: JSONArray()
            for (i in 0 until assets.length()) {
                val a = assets.optJSONObject(i) ?: continue
                if (a.optString("name").endsWith(".apk", ignoreCase = true)) {
                    apkUrl = a.optString("browser_download_url", "")
                    break
                }
            }
        } catch (_: Throwable) {
        }
        val available = apkUrl.isNotBlank() && remoteBuild > localBuild && localBuild > 0
        return JSONObject()
            .put("local_version", localVer)
            .put("local_build", localBuild)
            .put("remote_tag", tag)
            .put("remote_name", title)
            .put("remote_build", remoteBuild)
            .put("apk_url", apkUrl)
            .put("releases_url", htmlUrl)
            .put("update_available", available)
    }

    fun startAppUpdateDownload(apkUrl: String) {
        if (apkUrl.isBlank() || appUpdState == "downloading") return
        appUpdState = "downloading"
        appUpdPct = 0
        appUpdError = ""
        thread(isDaemon = true) {
            try {
                // Auto-backup folders & history before updating
                File(app.filesDir, "pre_update_backup.json").writeText(exportBackup().toString())
                val c = URL(apkUrl).openConnection() as HttpURLConnection
                c.connectTimeout = 15000
                c.readTimeout = 30000
                c.instanceFollowRedirects = true
                val total = c.contentLengthLong
                val outFile = File(app.cacheDir, "update.apk")
                c.inputStream.use { inp ->
                    outFile.outputStream().use { out ->
                        val buf = ByteArray(32 * 1024)
                        var done = 0L
                        while (true) {
                            val n = inp.read(buf)
                            if (n <= 0) break
                            out.write(buf, 0, n)
                            done += n
                            if (total > 0) appUpdPct = ((done * 100L) / total).toInt().coerceIn(0, 99)
                        }
                    }
                }
                c.disconnect()
                appUpdPct = 100
                appUpdState = "ready"
            } catch (e: Throwable) {
                appUpdState = "error"
                appUpdError = clean(e)
            }
        }
    }

    fun appUpdateStatus(): JSONObject = JSONObject()
        .put("state", appUpdState)
        .put("percent", appUpdPct)
        .put("error", appUpdError)
}
