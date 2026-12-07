package com.streetzone.deshidownloader

import android.content.Context
import android.net.Uri
import android.os.ParcelFileDescriptor
import fi.iki.elonen.NanoHTTPD
import java.io.FileInputStream
import java.io.InputStream
import java.net.Inet4Address
import java.net.NetworkInterface
import java.net.URLEncoder

/**
 * Local Wi-Fi AirDrop / TV Streaming Server (0.0.0.0:18090).
 * Any phone, laptop, or Smart TV on the same Wi-Fi/Hotspot can stream or download
 * Library files at full Wi-Fi speed without cables or internet.
 */
class LanServer(private val ctx: Context) : NanoHTTPD(PORT) {

    override fun serve(session: IHTTPSession): Response {
        val path = session.uri
        return when {
            path == "/" -> serveGallery()
            path.startsWith("/media/") -> {
                val idx = path.removePrefix("/media/").toIntOrNull() ?: -1
                serveMedia(session, idx, session.parameters.containsKey("dl"))
            }
            else -> newFixedLengthResponse(Response.Status.NOT_FOUND, "text/plain", "Not found")
        }
    }

    private fun serveGallery(): Response {
        val items = Engine.history()
        val sb = StringBuilder()
        sb.append(
            """<!doctype html><html><head><meta charset="utf-8">
            <meta name="viewport" content="width=device-width,initial-scale=1">
            <title>Deshi Wi-Fi Share</title>
            <style>
            body{margin:0;background:#0b0c10;color:#eef2ff;font-family:system-ui,sans-serif;padding:18px;max-width:680px;margin:0 auto}
            h1{font-size:20px;margin:0 0 4px} .sub{color:#8b93ab;font-size:13px;margin-bottom:18px}
            .item{background:#12141c;border:1px solid #232736;border-radius:14px;padding:13px;margin-bottom:10px;display:flex;align-items:center;justify-content:space-between;gap:10px}
            .name{font-size:14px;font-weight:650;word-break:break-word;flex:1}
            .acts{display:flex;gap:8px;flex:none}
            a{text-decoration:none;padding:8px 13px;border-radius:10px;font-size:12.5px;font-weight:700}
            .play{background:#0e7490;color:#fff} .dl{background:#1f2433;color:#eef2ff;border:1px solid #2e3448}
            </style></head><body>
            <h1>Deshi Downloader · Wi-Fi Share</h1>
            <div class="sub">Stream or download directly over local Wi-Fi</div>
            """.trimIndent()
        )
        if (items.length() == 0) {
            sb.append("<p style='color:#8b93ab'>No downloaded files yet.</p>")
        } else {
            for (i in 0 until items.length()) {
                val o = items.getJSONObject(i)
                val name = o.optString("name", "Media")
                    .replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
                sb.append("<div class='item'><div class='name'>$name</div><div class='acts'>")
                sb.append("<a class='play' href='/media/$i'>Play</a>")
                sb.append("<a class='dl' href='/media/$i?dl=1'>Save</a>")
                sb.append("</div></div>")
            }
        }
        sb.append("</body></html>")
        return newFixedLengthResponse(Response.Status.OK, "text/html; charset=utf-8", sb.toString())
    }

    private class PfdRangeStream(private val pfd: ParcelFileDescriptor, start: Long, private var left: Long) : InputStream() {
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
            try { fis.close() } finally { pfd.close() }
        }
    }

    private fun serveMedia(session: IHTTPSession, idx: Int, forceDl: Boolean): Response {
        val arr = Engine.history()
        if (idx < 0 || idx >= arr.length()) return newFixedLengthResponse(Response.Status.NOT_FOUND, "text/plain", "Not found")
        val item = arr.getJSONObject(idx)
        val uri = Uri.parse(item.getString("uri"))
        val name = item.getString("name")
        val pfd = ctx.contentResolver.openFileDescriptor(uri, "r")
            ?: return newFixedLengthResponse(Response.Status.NOT_FOUND, "text/plain", "File unavailable")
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
                if (start <= end) partial = true else { start = 0; end = size - 1 }
            } catch (_: NumberFormatException) { start = 0; end = size - 1 }
        }
        val length = end - start + 1
        val status = if (partial) Response.Status.PARTIAL_CONTENT else Response.Status.OK
        val resp = newFixedLengthResponse(status, Engine.mime(name), PfdRangeStream(pfd, start, length), length)
        resp.addHeader("Accept-Ranges", "bytes")
        if (partial) resp.addHeader("Content-Range", "bytes $start-$end/$size")
        val enc = URLEncoder.encode(name, "UTF-8").replace("+", "%20")
        resp.addHeader("Content-Disposition", (if (forceDl) "attachment" else "inline") + "; filename*=UTF-8''" + enc)
        return resp
    }

    companion object {
        const val PORT = 18090
        @Volatile private var instance: LanServer? = null

        fun isRunning(): Boolean = instance != null

        @Synchronized
        fun startServer(ctx: Context): String {
            if (instance == null) {
                instance = LanServer(ctx.applicationContext).also { it.start(5000, false) }
            }
            return "http://${getLocalIp()}:$PORT"
        }

        @Synchronized
        fun stopServer() {
            try { instance?.stop() } catch (_: Throwable) {}
            instance = null
        }

        fun getLocalIp(): String {
            try {
                val ifaces = NetworkInterface.getNetworkInterfaces()
                while (ifaces.hasMoreElements()) {
                    val nif = ifaces.nextElement()
                    if (!nif.isUp || nif.isLoopback) continue
                    val addrs = nif.inetAddresses
                    while (addrs.hasMoreElements()) {
                        val addr = addrs.nextElement()
                        if (addr is Inet4Address && !addr.isLoopbackAddress) {
                            return addr.hostAddress ?: "127.0.0.1"
                        }
                    }
                }
            } catch (_: Throwable) {
            }
            return "127.0.0.1"
        }
    }
}
