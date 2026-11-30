package com.fx3studio.app.sharing

import com.fx3studio.app.AppContainer
import com.fx3studio.domain.sharing.ShareRegistry
import com.fx3studio.imaging.ExportOptions
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.runBlocking
import java.io.BufferedOutputStream
import java.io.File
import java.io.OutputStream
import java.net.Inet4Address
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

/**
 * Minimal HTTP server for sharing photos with customers on the studio Wi-Fi. Every URL requires a valid,
 * unexpired 128-bit token from [ShareRegistry]; there is no directory listing and nothing else is served.
 * Traffic is plain HTTP inside the local network – use the optional share-link server for remote delivery.
 */
/** Supplies the rendered JPEG for a shared photo (edits applied, location stripped). */
fun interface ShareImageSource { suspend fun render(photoId: Long): File? }

class LocalShareServer(private val registry: ShareRegistry, private val images: ShareImageSource, private val port: Int = 8765) {
    constructor(container: AppContainer) : this(container.shareRegistry, ShareImageSource { id ->
        val photo = container.photos.get(id) ?: return@ShareImageSource null
        val q = container.settings.value.exportJpegQuality
        container.exporter.renderToCacheFile(photo, container.effectiveParams(photo), ExportOptions(quality = q, stripLocation = true, maxEdge = 4096))
    })

    private var server: ServerSocket? = null
    private val pool = Executors.newFixedThreadPool(4)
    private val cache = ConcurrentHashMap<Long, File>()
    private val _address = MutableStateFlow<String?>(null)
    /** "http://ip:port" while running. */
    val address: StateFlow<String?> = _address

    /** Starts the server on the Wi-Fi interface ([hostOverride] is used by tests). Returns null without Wi-Fi. */
    @Synchronized fun start(hostOverride: String? = null): String? {
        if (server != null) return _address.value
        val ip = hostOverride ?: wifiAddress() ?: return null
        val s = ServerSocket()
        s.reuseAddress = true
        runCatching { s.bind(InetSocketAddress(port)) }.getOrElse { s.bind(InetSocketAddress(0)) }
        server = s
        _address.value = "http://$ip:${s.localPort}"
        Thread({ acceptLoop(s) }, "fx3-share").apply { isDaemon = true }.start()
        return _address.value
    }

    @Synchronized fun stop() {
        runCatching { server?.close() }
        server = null
        _address.value = null
        cache.values.forEach { it.delete() }; cache.clear()
    }

    fun urlFor(token: String): String? = _address.value?.let { "$it/s/$token" }

    private fun acceptLoop(s: ServerSocket) {
        while (!s.isClosed) {
            val client = try { s.accept() } catch (e: SocketException) { break }
            pool.execute { runCatching { handle(client) }; runCatching { client.close() } }
        }
    }

    private fun handle(socket: Socket) {
        socket.soTimeout = 15_000
        val reader = socket.getInputStream().bufferedReader()
        val requestLine = reader.readLine() ?: return
        while (true) { val l = reader.readLine() ?: break; if (l.isEmpty()) break } // skip headers
        val out = BufferedOutputStream(socket.getOutputStream())
        val parts = requestLine.split(" ")
        if (parts.size < 2 || parts[0] != "GET") { status(out, 405, "Method Not Allowed"); return }
        val path = parts[1].substringBefore('?')
        val download = parts[1].contains("dl=1")
        val seg = path.trim('/').split('/')
        if (seg.size < 2 || seg[0] != "s") { status(out, 404, "Not Found"); return }
        val share = registry.resolve(seg[1]) ?: run { status(out, 404, "Link expired or invalid"); return }
        if (seg.size == 2) {
            html(out, page(seg[1], share.label, share.photoIds.size))
            return
        }
        val index = seg[2].toIntOrNull()
        val photoId = index?.let { share.photoIds.getOrNull(it) } ?: run { status(out, 404, "Not Found"); return }
        val file = cache[photoId]?.takeIf { it.exists() } ?: runBlocking { images.render(photoId) }
            ?.also { cache[photoId] = it } ?: run { status(out, 404, "Not Found"); return }
        val headers = buildString {
            append("HTTP/1.1 200 OK\r\nContent-Type: image/jpeg\r\nContent-Length: ${file.length()}\r\n")
            append(SECURITY_HEADERS)
            if (download) append("Content-Disposition: attachment; filename=\"photo_${index + 1}.jpg\"\r\n")
            append("Connection: close\r\n\r\n")
        }
        out.write(headers.toByteArray()); file.inputStream().use { it.copyTo(out) }; out.flush()
    }

    private fun page(token: String, label: String, count: Int): String {
        val safeLabel = label.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
        val items = (0 until count).joinToString("") { i ->
            """<figure><img loading="lazy" src="/s/$token/$i" alt="Photo ${i + 1}"><a href="/s/$token/$i?dl=1">Download ${i + 1}</a></figure>"""
        }
        return """<!doctype html><html><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1">
<title>$safeLabel</title><style>body{margin:0;background:#0b0d10;color:#e8edf3;font-family:sans-serif;padding:16px}
h1{font-size:20px}figure{margin:0 0 20px}img{width:100%;border-radius:8px;background:#1c2129}a{display:inline-block;margin-top:8px;color:#3fa9ff}</style>
</head><body><h1>$safeLabel</h1>$items</body></html>"""
    }

    private fun html(out: OutputStream, body: String) {
        val bytes = body.toByteArray()
        out.write("HTTP/1.1 200 OK\r\nContent-Type: text/html; charset=utf-8\r\nContent-Length: ${bytes.size}\r\n${SECURITY_HEADERS}Connection: close\r\n\r\n".toByteArray())
        out.write(bytes); out.flush()
    }

    private fun status(out: OutputStream, code: Int, msg: String) {
        val b = msg.toByteArray()
        out.write("HTTP/1.1 $code $msg\r\nContent-Type: text/plain\r\nContent-Length: ${b.size}\r\n${SECURITY_HEADERS}Connection: close\r\n\r\n".toByteArray())
        out.write(b); out.flush()
    }

    companion object {
        private const val SECURITY_HEADERS = "Cache-Control: no-store\r\nX-Content-Type-Options: nosniff\r\nReferrer-Policy: no-referrer\r\nX-Robots-Tag: noindex\r\n"

        /** Site-local IPv4 address of the Wi-Fi (or Ethernet) interface. */
        fun wifiAddress(): String? = runCatching {
            NetworkInterface.getNetworkInterfaces().toList()
                .filter { it.isUp && !it.isLoopback && !it.isVirtual }
                .sortedByDescending { it.name.startsWith("wlan") }
                .flatMap { it.inetAddresses.toList() }
                .firstOrNull { it is Inet4Address && it.isSiteLocalAddress }?.hostAddress
        }.getOrNull()
    }
}
