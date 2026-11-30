package com.fx3studio.app

import com.fx3studio.app.sharing.LocalShareServer
import com.fx3studio.app.sharing.ShareImageSource
import com.fx3studio.domain.sharing.ShareRegistry
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/** Exercises the local QR share server over real HTTP on the loopback interface. */
class ShareServerTest {
    private var now = 1_000L
    private val registry = ShareRegistry { now }
    private val jpeg = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 1, 2, 3, 0xFF.toByte(), 0xD9.toByte())
    private val file = File.createTempFile("share", ".jpg").apply { writeBytes(jpeg) }
    private val server = LocalShareServer(registry, ShareImageSource { id -> if (id == 42L) file else null }, port = 0)

    @After fun stop() { server.stop(); file.delete() }

    private fun get(url: String): Pair<Int, ByteArray> {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 3000; c.readTimeout = 5000
        val code = c.responseCode
        val body = (if (code < 400) c.inputStream else c.errorStream)?.use { it.readBytes() } ?: ByteArray(0)
        c.disconnect()
        return code to body
    }

    @Test fun servesOnlyValidUnexpiredTokens() {
        val base = server.start(hostOverride = "127.0.0.1")!!
        assertEquals(404, get("$base/").first)
        assertEquals(404, get("$base/s/" + "0".repeat(32)).first)
        assertEquals(404, get("$base/s/../../etc/passwd").first)

        val share = registry.create(listOf(42L), "Session <script>", ttlMillis = 60_000)
        val (code, html) = get("$base/s/${share.token}")
        assertEquals(200, code)
        val page = html.decodeToString()
        assertTrue("label must be HTML-escaped", page.contains("Session &lt;script&gt;") && !page.contains("<script>"))
        val (imgCode, img) = get("$base/s/${share.token}/0")
        assertEquals(200, imgCode); assertArrayEquals(jpeg, img)
        assertEquals("index outside the share", 404, get("$base/s/${share.token}/1").first)

        now += 60_000
        assertEquals("expired token", 404, get("$base/s/${share.token}").first)
    }
}
