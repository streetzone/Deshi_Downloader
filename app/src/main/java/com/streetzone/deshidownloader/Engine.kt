package com.streetzone.deshidownloader

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import android.webkit.MimeTypeMap
import com.yausername.ffmpeg.FFmpeg
import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.YoutubeDLRequest
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.Collections
import java.util.TreeMap
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/** Same job as the Python functions in downloader.py, but running on Android. */
object Engine {
    const val PORT = 18080
    const val SAVE_FOLDER = "DeshiDownloader"

    lateinit var app: Context
    private var started = false
    private val ready = CountDownLatch(1)
    @Volatile private var initError: String? = null
    private var server: LocalServer? = null

    val jobs = ConcurrentHashMap<String, Job>()
    val files = ConcurrentHashMap<String, Uri>()          // saved file name -> MediaStore uri
    val streams: MutableMap<String, Map<String, String>> = Collections.synchronizedMap(
        object : LinkedHashMap<String, Map<String, String>>() {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Map<String, String>>?): Boolean =
                size > 50
        }
    )

    class Job {
        @Volatile var status = "running"
        @Volatile var percent = 0.0
        @Volatile var speed: Double? = null
        @Volatile var eta: Long? = null
        @Volatile var stage = "Starting"
        @Volatile var file: String? = null
        @Volatile var error: String? = null
        @Volatile var expected = 0
        @Volatile var destinations = 0
        @Volatile var cancel = false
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

    // ----------------------------------------------------------------- helpers
    private fun JSONObject.str(k: String): String? = if (isNull(k)) null else optString(k)

    private fun isNone(f: JSONObject, k: String): Boolean = f.isNull(k) || f.optString(k) == "none"

    private fun clean(e: Throwable): String {
        val m = e.message ?: e.toString()
        val i = m.lastIndexOf("ERROR: ")
        return (if (i >= 0) m.substring(i + 7) else m).trim().take(300)
    }

    // ----------------------------------------------------------------- info
    fun getInfo(url: String): JSONObject {
        awaitReady()
        val req = YoutubeDLRequest(url)
        req.addOption("--dump-single-json")
        req.addOption("--no-playlist")
        req.addOption("--no-warnings")
        req.addOption("--skip-download")
        val out = try {
            YoutubeDL.getInstance().execute(req, null, null).out
        } catch (e: Exception) {
            throw RuntimeException(clean(e))
        }
        val line = out.lineSequence().lastOrNull { it.trimStart().startsWith("{") }
            ?: throw RuntimeException("No video found at this link")
        val d = JSONObject(line)
        val formats = d.optJSONArray("formats") ?: JSONArray()

        val sizes = TreeMap<Int, Long>(Comparator<Int> { a, b -> b.compareTo(a) })
        for (i in 0 until formats.length()) {
            val f = formats.optJSONObject(i) ?: continue
            val h = f.optInt("height", 0)
            if (h > 0 && !isNone(f, "vcodec")) {
                var s = f.optLong("filesize", 0)
                if (s <= 0) s = f.optLong("filesize_approx", 0)
                sizes[h] = maxOf(sizes[h] ?: 0L, s)
            }
        }
        val heights = JSONArray()
        for ((h, s) in sizes) {
            heights.put(JSONObject().put("h", h).put("size", if (s > 0) s else JSONObject.NULL))
        }

        return JSONObject()
            .put("title", d.str("title") ?: JSONObject.NULL)
            .put("thumbnail", d.str("thumbnail") ?: JSONObject.NULL)
            .put("duration", if (d.isNull("duration")) JSONObject.NULL else d.optDouble("duration"))
            .put("uploader", d.str("uploader") ?: d.str("channel") ?: JSONObject.NULL)
            .put("site", d.str("extractor_key") ?: d.str("extractor") ?: JSONObject.NULL)
            .put("heights", heights)
            .put("preview", pickPreview(d, formats) ?: JSONObject.NULL)
    }

    private fun better(a: IntArray, b: IntArray): Boolean {
        for (i in a.indices) if (a[i] != b[i]) return a[i] > b[i]
        return false
    }

    /** Choose a stream the web player can play (video + audio in one file). */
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

    // ----------------------------------------------------------------- download jobs
    fun startJob(url: String, mode: String, height: String, abr: String): String {
        val id = UUID.randomUUID().toString().replace("-", "").take(10)
        val job = Job()
        jobs[id] = job
        DownloadService.start(app)
        thread(isDaemon = true) {
            try {
                runJob(id, job, url, mode, height, abr)
            } finally {
                if (jobs.values.none { it.status == "running" }) DownloadService.stop(app)
            }
        }
        return id
    }

    fun cancelJob(id: String) {
        val job = jobs[id] ?: return
        job.cancel = true
        try {
            YoutubeDL.getInstance().destroyProcessById(id)
        } catch (_: Throwable) {
        }
    }

    fun publicJob(job: Job): JSONObject = JSONObject()
        .put("status", job.status)
        .put("percent", job.percent)
        .put("speed", job.speed ?: JSONObject.NULL)
        .put("eta", job.eta ?: JSONObject.NULL)
        .put("stage", job.stage)
        .put("file", job.file ?: JSONObject.NULL)
        .put("error", job.error ?: JSONObject.NULL)

    private val pctRe = Regex("""\[download\]\s+([\d.]+)%""")
    private val speedRe = Regex("""at\s+([\d.]+)\s*([KMG]?i?B)/s""")
    private val destRe = Regex("""^\[download\] Destination: (.+)$""")
    private val fmtRe = Regex("""\.f[\w-]+\.\w+$""")

    private fun onLine(job: Job, raw: String, eta: Long) {
        val l = raw.trim()
        destRe.find(l)?.let { m ->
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

    private fun runJob(id: String, job: Job, url: String, mode: String, height: String, abr: String) {
        val dir = File(app.externalCacheDir ?: app.cacheDir, "jobs/$id")
        try {
            awaitReady()
            dir.mkdirs()
            val req = YoutubeDLRequest(url)
            req.addOption("--no-playlist")
            req.addOption("--newline")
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

            YoutubeDL.getInstance().execute(req, id) { _, eta, line -> onLine(job, line, eta) }

            val done = dir.listFiles()?.filter {
                it.isFile && !it.name.endsWith(".part") && !it.name.endsWith(".ytdl") &&
                    !it.name.endsWith(".temp") && !it.name.contains(".part-")
            }?.maxByOrNull { it.length() }
                ?: throw RuntimeException("Download finished but the file was not found")

            setStage(job, "Saving to Downloads")
            val name = saveToDownloads(done)
            job.update(name)
        } catch (e: Throwable) {
            if (job.cancel) {
                job.status = "cancelled"
                job.stage = "Cancelled"
            } else {
                job.status = "error"
                job.error = clean(e)
            }
        } finally {
            dir.deleteRecursively()
        }
    }

    private fun Job.update(name: String) {
        file = name
        percent = 100.0
        stage = "Done"
        speed = null
        eta = null
        status = "done"
    }

    private fun mimeOf(name: String): String =
        MimeTypeMap.getSingleton().getMimeTypeFromExtension(name.substringAfterLast('.', "").lowercase())
            ?: "application/octet-stream"

    /** Copies the finished file into the public Downloads/DeshiDownloader folder. Returns its name. */
    private fun saveToDownloads(src: File): String {
        val resolver = app.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, src.name)
            put(MediaStore.MediaColumns.MIME_TYPE, mimeOf(src.name))
            put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/" + SAVE_FOLDER)
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
            ?: throw RuntimeException("Could not create the file in Downloads")
        resolver.openOutputStream(uri)!!.use { out -> src.inputStream().use { it.copyTo(out, 256 * 1024) } }
        val fin = ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }
        resolver.update(uri, fin, null, null)
        files[src.name] = uri
        return src.name
    }

    fun mime(name: String) = mimeOf(name)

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

    fun updateEngine(): String {
        awaitReady()
        val st = YoutubeDL.getInstance().updateYoutubeDL(app, YoutubeDL.UpdateChannel.STABLE)
        return if (st.toString().contains("ALREADY", ignoreCase = true)) "Already up to date." else "Updated. Reloading..."
    }
}
