package com.streetzone.deshidownloader

import android.content.Context
import android.os.ParcelFileDescriptor
import fi.iki.elonen.NanoHTTPD
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.FileInputStream
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/** Tiny local web server (127.0.0.1 only). */
class LocalServer(private val ctx: Context) : NanoHTTPD("127.0.0.1", Engine.PORT) {

    private val html: String by lazy {
        ctx.assets.open("index.html").bufferedReader(Charsets.UTF_8).use { it.readText() }
    }

    private class St(private val c: Int, private val d: String) : NanoHTTPD.Response.IStatus {
        override fun getRequestStatus() = c
        override fun getDescription() = "$c $d"
    }

    private fun json(o: JSONObject): NanoHTTPD.Response =
        NanoHTTPD.newFixedLengthResponse(
            NanoHTTPD.Response.Status.OK, "application/json; charset=utf-8", o.toString()
        ).also { it.addHeader("Cache-Control", "no-store") }

    private fun text(s: NanoHTTPD.Response.IStatus, msg: String): NanoHTTPD.Response =
        NanoHTTPD.newFixedLengthResponse(s, "text/plain", msg)

    override fun serve(session: IHTTPSession): NanoHTTPD.Response {
        val path = session.uri
        val q = session.parameters
        fun p(k: String, d: String = ""): String = q[k]?.firstOrNull() ?: d
        return try {
            when {
                path == "/" -> NanoHTTPD.newFixedLengthResponse(
                    NanoHTTPD.Response.Status.OK, "text/html; charset=utf-8", html
                ).also { it.addHeader("Cache-Control", "no-store") }
                path == "/version" -> json(JSONObject().put("version", Engine.currentVersion()))
                path == "/update-check" -> json(Engine.updateCheck())
                path == "/update" -> json(JSONObject().put("message", Engine.updateEngine()))
                path == "/info" -> json(Engine.getInfo(p("url"), p("proxy"), p("dns") == "1"))
                path == "/playlist-info" -> json(Engine.getPlaylistInfo(p("url"), p("proxy"), p("dns") == "1"))
                path == "/start" -> json(
                    JSONObject().put(
                        "id", Engine.startJob(
                            p("url"), p("mode", "video"), p("height"), p("abr", "192"),
                            Engine.Opts(
                                proxy = p("proxy"),
                                fast = p("fast") == "1",
                                subs = p("subs") == "1",
                                smartDns = p("dns") == "1",
                                folder = p("folder"),
                                limitRate = p("limit"),
                                retries = p("retries", "1").toIntOrNull() ?: 1
                            ),
                            p("title")
                        )
                    )
                )
                path == "/bulk-start" -> {
                    val rawUrls = p("urls").lines().map { it.trim() }.filter { it.startsWith("http") }
                    val ids = JSONArray()
                    val opts = Engine.Opts(
                        proxy = p("proxy"),
                        fast = p("fast") == "1",
                        subs = p("subs") == "1",
                        smartDns = p("dns") == "1",
                        folder = p("folder"),
                        limitRate = p("limit"),
                        retries = p("retries", "1").toIntOrNull() ?: 1
                    )
                    for (u in rawUrls) {
                        ids.put(Engine.startJob(u, p("mode", "video"), p("height"), p("abr", "192"), opts))
                    }
                    json(JSONObject().put("ids", ids).put("count", ids.length()))
                }
                path == "/jobs" -> json(JSONObject().put("items", Engine.allJobs()))
                path == "/progress" -> {
                    val job = Engine.jobs[p("id")]
                    if (job == null) json(JSONObject().put("status", "error").put("error", "unknown job"))
                    else json(Engine.publicJob(job))
                }
                path == "/cancel" -> {
                    Engine.cancelJob(p("id"))
                    json(JSONObject().put("ok", true))
                }
                path == "/history" -> json(JSONObject().put("items", Engine.history()))
                path == "/history-clear" -> {
                    Engine.historyClear()
                    json(JSONObject().put("ok", true))
                }
                path == "/history-remove" -> {
                    Engine.historyRemove(p("i", "-1").toIntOrNull() ?: -1, p("del") == "1")
                    json(JSONObject().put("ok", true))
                }
                path == "/history-rename" -> {
                    val ok = Engine.renameHistory(p("i", "-1").toIntOrNull() ?: -1, p("name"))
                    json(JSONObject().put("ok", ok))
                }
                path == "/convert-mp3" -> json(Engine.convertToMp3(p("i", "-1").toIntOrNull() ?: -1))
                path == "/trim" -> json(Engine.trimClip(p("i", "-1").toIntOrNull() ?: -1, p("start"), p("end")))
                path == "/folders" -> json(JSONObject().put("items", Engine.folders()))
                path == "/folder-create" -> json(JSONObject().put("items", Engine.createFolder(p("name"))))
                path == "/folder-move" -> {
                    val ok = Engine.moveToFolder(p("i", "-1").toIntOrNull() ?: -1, p("folder"))
                    json(JSONObject().put("ok", ok))
                }
                path == "/thumb" -> {
                    val bytes = Engine.thumbnailBytes(p("i", "-1").toIntOrNull() ?: -1)
                    if (bytes == null) text(NanoHTTPD.Response.Status.NOT_FOUND, "no thumb")
                    else NanoHTTPD.newFixedLengthResponse(
                        NanoHTTPD.Response.Status.OK,
                        "image/jpeg",
                        ByteArrayInputStream(bytes),
                        bytes.size.toLong()
                    ).also { it.addHeader("Cache-Control", "max-age=86400") }
                }
                path == "/proxy" -> proxy(session, p("t"), p("u"))
                path.startsWith("/file/") -> {
                    val name = java.io.File(path.removePrefix("/file/")).name
                    serveFile(session, name, q.containsKey("inline"))
                }
                else -> text(NanoHTTPD.Response.Status.NOT_FOUND, "not found")
            }
        } catch (e: Exception) {
            val m = (e.message ?: e.toString()).replace("ERROR: ", "")
            json(JSONObject().put("error", m.take(300)))
        }
    }

    private class RangeStream(private val pfd: ParcelFileDescriptor, start: Long, private var left: Long) :
        InputStream() {
        private val fis = FileInputStream(pfd.fileDescriptor).also { it.channel.position(start) }
        override fun read(): Int {
            val b = ByteArray(1)
            return if (read(b, 0, 1) <= 0) -1 else b[0].toInt() and 0xff
        }

        override fun read(buf: ByteArray, off: Int, len: Int): Int {
            if (left <= 0) return -1
            val n = fis.read(buf, off, minOf(len.toLong(), left).toInt())
            if (n > 0) left -= n
            return n
        }

        override fun close() {
            try {
                fis.close()
            } finally {
                pfd.close()
            }
        }
    }

    private fun serveFile(session: IHTTPSession, name: String, inline: Boolean): NanoHTTPD.Response {
        val uri = Engine.files[name] ?: return text(NanoHTTPD.Response.Status.NOT_FOUND, "not found")
        val pfd = ctx.contentResolver.openFileDescriptor(uri, "r")
            ?: return text(NanoHTTPD.Response.Status.NOT_FOUND, "not found")
        val size = pfd.statSize
        var start = 0L
        var end = size - 1
        var partial = false
        val rng = session.headers["range"]
        if (rng != null && rng.startsWith("bytes=")) {
            val a = rng.substring(6).substringBefore("-")
            val b = rng.substring(6).substringAfter("-", "")
            try {
                if (a.isNotEmpty()) {
                    start = a.toLong()
                    end = if (b.isNotEmpty()) b.toLong() else size - 1
                } else {
                    start = maxOf(0L, size - b.toLong())
                }
                end = minOf(end, size - 1)
                if (start <= end) partial = true else {
                    start = 0
                    end = size - 1
                }
            } catch (_: NumberFormatException) {
                start = 0
                end = size - 1
            }
        }
        val length = end - start + 1
        val status = if (partial) NanoHTTPD.Response.Status.PARTIAL_CONTENT else NanoHTTPD.Response.Status.OK
        val resp = NanoHTTPD.newFixedLengthResponse(status, Engine.mime(name), RangeStream(pfd, start, length), length)
        resp.addHeader("Accept-Ranges", "bytes")
        if (partial) resp.addHeader("Content-Range", "bytes $start-$end/$size")
        val enc = URLEncoder.encode(name, "UTF-8").replace("+", "%20")
        resp.addHeader("Content-Disposition", (if (inline) "inline" else "attachment") + "; filename*=UTF-8''" + enc)
        return resp
    }

    private class ConnStream(private val c: HttpURLConnection, private val s: InputStream) : InputStream() {
        override fun read(): Int = s.read()
        override fun read(b: ByteArray, off: Int, len: Int): Int = s.read(b, off, len)
        override fun close() {
            try {
                s.close()
            } finally {
                c.disconnect()
            }
        }
    }

    private fun proxy(session: IHTTPSession, token: String, target: String): NanoHTTPD.Response {
        val headers = Engine.streams[token]
        if (headers == null || !(target.startsWith("http://") || target.startsWith("https://")))
            return text(NanoHTTPD.Response.Status.NOT_FOUND, "not found")

        val c = URL(target).openConnection() as HttpURLConnection
        c.connectTimeout = 30000
        c.readTimeout = 30000
        c.instanceFollowRedirects = true
        for ((k, v) in headers) c.setRequestProperty(k, v)
        session.headers["range"]?.let { c.setRequestProperty("Range", it) }

        val code = try {
            c.responseCode
        } catch (e: Exception) {
            c.disconnect()
            return text(St(502, "Bad Gateway"), "upstream error")
        }
        if (code >= 400) {
            c.disconnect()
            return text(St(code, "Error"), "upstream error")
        }

        val ctype = c.contentType ?: "application/octet-stream"
        if (target.substringBefore("?").endsWith(".m3u8") || ctype.lowercase().contains("mpegurl")) {
            val body = c.inputStream.use { String(it.readBytes(), Charsets.UTF_8) }
            val base = c.url
            c.disconnect()
            fun wrap(u: String) =
                "/proxy?t=$token&u=" + URLEncoder.encode(URL(base, u).toString(), "UTF-8")
            val uriRe = Regex("URI=\"([^\"]+)\"")
            val out = body.lines().joinToString("\n") { line ->
                val s = line.trim()
                when {
                    s.isNotEmpty() && !s.startsWith("#") -> wrap(s)
                    line.contains("URI=\"") -> uriRe.replace(line) { m -> "URI=\"" + wrap(m.groupValues[1]) + "\"" }
                    else -> line
                }
            }
            return NanoHTTPD.newFixedLengthResponse(
                NanoHTTPD.Response.Status.OK, "application/vnd.apple.mpegurl", out
            )
        }

        val len = c.getHeaderField("Content-Length")?.toLongOrNull()
        val stream = ConnStream(c, c.inputStream)
        val status = St(code, if (code == 206) "Partial Content" else "OK")
        val resp = if (len != null) NanoHTTPD.newFixedLengthResponse(status, ctype, stream, len)
        else NanoHTTPD.newChunkedResponse(status, ctype, stream)
        c.getHeaderField("Content-Range")?.let { resp.addHeader("Content-Range", it) }
        resp.addHeader("Accept-Ranges", c.getHeaderField("Accept-Ranges") ?: "bytes")
        return resp
    }
}
