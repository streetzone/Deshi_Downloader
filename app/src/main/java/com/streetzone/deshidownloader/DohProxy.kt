package com.streetzone.deshidownloader

import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URL
import java.net.URLEncoder
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import kotlin.concurrent.thread

/**
 * Lightweight local HTTP / CONNECT proxy on 127.0.0.1 that resolves hostnames
 * using DNS-over-HTTPS (Cloudflare 1.1.1.1 with Google 8.8.8.8 fallback).
 * Allows yt-dlp to bypass ISP DNS-level blocks without touching Android Private DNS.
 */
object DohProxy {
    @Volatile
    var port: Int = 0
        private set

    private var server: ServerSocket? = null
    private val pool = Executors.newCachedThreadPool()
    private val dnsCache = ConcurrentHashMap<String, Pair<String, Long>>()
    private const val CACHE_TTL_MS = 5 * 60 * 1000L

    @Synchronized
    fun ensureStarted(): Int {
        if (port > 0 && server != null && !server!!.isClosed) return port
        val ss = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
        server = ss
        port = ss.localPort
        thread(isDaemon = true, name = "DohProxyAccept") {
            while (!ss.isClosed) {
                try {
                    val client = ss.accept()
                    pool.execute { handle(client) }
                } catch (_: Throwable) {
                    if (ss.isClosed) break
                }
            }
        }
        return port
    }

    private fun handle(client: Socket) {
        client.use { sock ->
            try {
                sock.soTimeout = 30000
                val inp = BufferedInputStream(sock.getInputStream())
                val out = sock.getOutputStream()

                val reqLine = readLine(inp) ?: return
                val parts = reqLine.split(" ")
                if (parts.size < 3) return
                val method = parts[0].uppercase()
                val target = parts[1]

                val headers = mutableListOf<String>()
                while (true) {
                    val line = readLine(inp) ?: break
                    if (line.isEmpty()) break
                    headers.add(line)
                }

                if (method == "CONNECT") {
                    val hostPort = target.split(":")
                    val host = hostPort[0]
                    val dstPort = hostPort.getOrNull(1)?.toIntOrNull() ?: 443
                    val ip = resolveDoh(host) ?: host
                    val remote = Socket()
                    remote.connect(InetSocketAddress(ip, dstPort), 15000)
                    remote.soTimeout = 30000
                    out.write("HTTP/1.1 200 Connection Established\r\n\r\n".toByteArray())
                    out.flush()
                    relayBoth(sock, inp, out, remote)
                } else {
                    val u = URL(target)
                    val host = u.host
                    val dstPort = if (u.port > 0) u.port else u.defaultPort.let { if (it > 0) it else 80 }
                    val ip = resolveDoh(host) ?: host
                    val remote = Socket()
                    remote.connect(InetSocketAddress(ip, dstPort), 15000)
                    remote.soTimeout = 30000
                    val path = buildString {
                        append(u.path.ifEmpty { "/" })
                        if (!u.query.isNullOrEmpty()) append("?").append(u.query)
                    }
                    val reqBuf = StringBuilder()
                    reqBuf.append("$method $path HTTP/1.1\r\n")
                    var hasHost = false
                    for (h in headers) {
                        if (h.startsWith("Proxy-Connection:", ignoreCase = true)) continue
                        if (h.startsWith("Host:", ignoreCase = true)) hasHost = true
                        reqBuf.append(h).append("\r\n")
                    }
                    if (!hasHost) reqBuf.append("Host: ").append(u.authority).append("\r\n")
                    reqBuf.append("Connection: close\r\n\r\n")
                    val rOut = remote.getOutputStream()
                    rOut.write(reqBuf.toString().toByteArray(Charsets.ISO_8859_1))
                    rOut.flush()
                    relayBoth(sock, inp, out, remote)
                }
            } catch (_: Throwable) {
            }
        }
    }

    private fun relayBoth(client: Socket, cIn: InputStream, cOut: OutputStream, remote: Socket) {
        remote.use { r ->
            val rIn = r.getInputStream()
            val rOut = r.getOutputStream()
            val t = thread(isDaemon = true) {
                try {
                    copyStream(cIn, rOut)
                } catch (_: Throwable) {
                } finally {
                    try { r.shutdownOutput() } catch (_: Throwable) {}
                }
            }
            try {
                copyStream(rIn, cOut)
            } catch (_: Throwable) {
            } finally {
                try { client.shutdownOutput() } catch (_: Throwable) {}
            }
            try { t.join(2000) } catch (_: Throwable) {}
        }
    }

    private fun copyStream(inp: InputStream, out: OutputStream) {
        val buf = ByteArray(16 * 1024)
        while (true) {
            val n = inp.read(buf)
            if (n <= 0) break
            out.write(buf, 0, n)
            out.flush()
        }
    }

    private fun readLine(inp: InputStream): String? {
        val baos = ByteArrayOutputStream()
        var prev = -1
        while (true) {
            val b = inp.read()
            if (b == -1) return if (baos.size() == 0) null else baos.toString("ISO-8859-1")
            if (b == '\n'.code) {
                val bytes = baos.toByteArray()
                val len = if (prev == '\r'.code && bytes.isNotEmpty()) bytes.size - 1 else bytes.size
                return String(bytes, 0, len, Charsets.ISO_8859_1)
            }
            baos.write(b)
            prev = b
        }
    }

    fun resolveDoh(host: String): String? {
        if (host.isBlank()) return null
        if (host == "localhost" || host == "127.0.0.1") return host
        if (Regex("""^\d{1,3}(\.\d{1,3}){3}$""").matches(host)) return host

        val now = System.currentTimeMillis()
        dnsCache[host]?.let { (ip, exp) ->
            if (now < exp) return ip
        }

        val enc = URLEncoder.encode(host, "UTF-8")
        val ip = queryDoh("https://1.1.1.1/dns-query?name=$enc&type=A")
            ?: queryDoh("https://8.8.8.8/resolve?name=$enc&type=A")
        if (ip != null) {
            dnsCache[host] = ip to (now + CACHE_TTL_MS)
        }
        return ip
    }

    private fun queryDoh(url: String): String? {
        return try {
            val c = URL(url).openConnection() as HttpURLConnection
            c.connectTimeout = 4000
            c.readTimeout = 4000
            c.setRequestProperty("Accept", "application/dns-json")
            if (c.responseCode != 200) {
                c.disconnect()
                return null
            }
            val body = c.inputStream.bufferedReader().use { it.readText() }
            c.disconnect()
            val ans = JSONObject(body).optJSONArray("Answer") ?: return null
            for (i in 0 until ans.length()) {
                val rec = ans.optJSONObject(i) ?: continue
                if (rec.optInt("type") == 1) {
                    val data = rec.optString("data").trim()
                    if (data.isNotEmpty()) return data
                }
            }
            null
        } catch (_: Throwable) {
            null
        }
    }
}
