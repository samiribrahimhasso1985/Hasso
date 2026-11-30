package com.fx3studio.ai

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.UUID

class CloudConsentRequired : Exception("The customer's consent is required before uploading a photograph")

/**
 * Optional cloud processing against a server the studio configures itself (no third-party endpoint is built in).
 * Contract: POST multipart/form-data with fields "operation" and "image" (JPEG); the response body is the
 * processed JPEG/PNG. HTTPS is required. Nothing is uploaded unless [consentGiven] is true for that call.
 */
class CloudAiClient(private val endpoint: () -> String, private val enabled: () -> Boolean) {
    val isConfigured: Boolean get() = enabled() && endpoint().startsWith("https://")

    suspend fun process(image: File, operation: String, consentGiven: Boolean, timeoutMs: Int = 60_000): ByteArray = withContext(Dispatchers.IO) {
        if (!consentGiven) throw CloudConsentRequired()
        check(isConfigured) { "Cloud AI is disabled or no HTTPS endpoint is configured" }
        val boundary = "----fx3" + UUID.randomUUID().toString().replace("-", "")
        val conn = (URL(endpoint()).openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"; doOutput = true; connectTimeout = 15_000; readTimeout = timeoutMs
            setRequestProperty("Content-Type", "multipart/form-data; boundary=$boundary")
            setChunkedStreamingMode(64 * 1024)
        }
        try {
            conn.outputStream.use { out ->
                fun line(s: String) = out.write((s + "\r\n").toByteArray())
                line("--$boundary"); line("Content-Disposition: form-data; name=\"operation\""); line(""); line(operation)
                line("--$boundary"); line("Content-Disposition: form-data; name=\"image\"; filename=\"image.jpg\""); line("Content-Type: image/jpeg"); line("")
                image.inputStream().use { it.copyTo(out) }
                line(""); line("--$boundary--")
            }
            val code = conn.responseCode
            if (code !in 200..299) throw IllegalStateException("Cloud AI server returned HTTP $code")
            conn.inputStream.use { it.readBytes() }
        } finally {
            conn.disconnect()
        }
    }
}
