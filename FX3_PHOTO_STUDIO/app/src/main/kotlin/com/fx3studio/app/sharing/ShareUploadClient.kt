package com.fx3studio.app.sharing

import android.graphics.Bitmap
import android.graphics.Color
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.UUID

/**
 * Uploads photos to a studio-operated share server that returns an expiring link.
 * Contract: POST multipart/form-data (fields: expiresHours, label, files[]) → JSON {"url": "https://…"}.
 */
class ShareUploadClient(private val endpoint: () -> String, private val networkAllowed: () -> Boolean) {
    val isConfigured get() = endpoint().startsWith("https://") && networkAllowed()

    suspend fun upload(files: List<File>, label: String, expiresHours: Int): String = withContext(Dispatchers.IO) {
        check(isConfigured) { "No HTTPS share server configured (or offline mode is on)" }
        val boundary = "----fx3" + UUID.randomUUID().toString().replace("-", "")
        val conn = (URL(endpoint()).openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"; doOutput = true; connectTimeout = 15_000; readTimeout = 120_000
            setRequestProperty("Content-Type", "multipart/form-data; boundary=$boundary")
            setChunkedStreamingMode(64 * 1024)
        }
        try {
            conn.outputStream.use { out ->
                fun line(s: String) = out.write((s + "\r\n").toByteArray())
                fun field(name: String, value: String) { line("--$boundary"); line("Content-Disposition: form-data; name=\"$name\""); line(""); line(value) }
                field("expiresHours", expiresHours.toString())
                field("label", label)
                files.forEachIndexed { i, f ->
                    line("--$boundary"); line("Content-Disposition: form-data; name=\"files[]\"; filename=\"photo_${i + 1}.jpg\""); line("Content-Type: image/jpeg"); line("")
                    f.inputStream().use { it.copyTo(out) }; line("")
                }
                line("--$boundary--")
            }
            if (conn.responseCode !in 200..299) throw IllegalStateException("Share server returned HTTP ${conn.responseCode}")
            val url = JSONObject(conn.inputStream.bufferedReader().readText()).getString("url")
            require(url.startsWith("https://")) { "Share server returned a non-HTTPS link" }
            url
        } finally { conn.disconnect() }
    }
}

object QrCode {
    fun bitmap(text: String, size: Int = 720): Bitmap {
        val matrix = QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, size, size, mapOf(EncodeHintType.ERROR_CORRECTION to ErrorCorrectionLevel.M, EncodeHintType.MARGIN to 2))
        val px = IntArray(size * size) { i -> if (matrix[i % size, i / size]) Color.BLACK else Color.WHITE }
        return Bitmap.createBitmap(px, size, size, Bitmap.Config.ARGB_8888)
    }
}
