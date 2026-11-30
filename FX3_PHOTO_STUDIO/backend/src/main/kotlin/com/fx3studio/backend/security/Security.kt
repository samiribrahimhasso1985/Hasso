package com.fx3studio.backend.security

import com.fx3studio.backend.config.BackendConfig
import java.security.MessageDigest

object Hashing {
    fun sha256Hex(s: String): String = MessageDigest.getInstance("SHA-256").digest(s.toByteArray()).joinToString("") { "%02x".format(it) }
}

/** Bearer-token authentication of the FX3 app. Only SHA-256 hashes are configured; several hashes allow rotation. */
class ClientAuth(private val config: BackendConfig) {
    fun allowed(authorizationHeader: String?): Boolean {
        val token = authorizationHeader?.removePrefix("Bearer ")?.trim()?.takeIf { it.length >= 24 } ?: return false
        val hashes = config.clientTokenHashes.get()?.split(',', '\n')?.map { it.trim().lowercase() }?.filter { it.length == 64 } ?: return false
        val presented = Hashing.sha256Hex(token).toByteArray()
        var ok = false
        for (h in hashes) if (MessageDigest.isEqual(presented, h.toByteArray())) ok = true // constant time per entry
        return ok
    }
}

/** Removes every configured secret (and anything that looks like a provider key) from text before it is logged or returned. */
class Redactor(private val config: BackendConfig) {
    private val patterns = listOf(
        Regex("sk-ant-[A-Za-z0-9_\\-]{10,}"), Regex("sk-[A-Za-z0-9_\\-]{16,}"), Regex("AIza[0-9A-Za-z_\\-]{20,}"),
        Regex("(?i)(x-api-key|x-goog-api-key|authorization)\\s*[:=]\\s*\\S+"),
    )

    fun redact(text: String?): String {
        if (text == null) return ""
        var t: String = text
        config.providers.values.mapNotNull { it.apiKey.get() }.filter { it.length >= 8 }.forEach { t = t.replace(it, "***") }
        patterns.forEach { p -> t = p.replace(t) { m -> if (m.value.contains(':') || m.value.contains('=')) m.value.substringBefore(':').substringBefore('=') + ": ***" else "***" } }
        return t
    }
}

object Log {
    @Volatile var sink: (String) -> Unit = { System.err.println(it) }
    fun info(redactor: Redactor, msg: String) = sink("[fx3-backend] " + redactor.redact(msg))
}

/** Token bucket per client token hash: [perMinute] requests per minute with a burst of the same size. */
class RateLimiter(private val perMinute: Int, private val clock: () -> Long = System::currentTimeMillis) {
    private data class Bucket(var tokens: Double, var last: Long)
    private val buckets = java.util.concurrent.ConcurrentHashMap<String, Bucket>()

    fun tryAcquire(key: String): Boolean {
        if (perMinute <= 0) return true
        val now = clock()
        val b = buckets.computeIfAbsent(key) { Bucket(perMinute.toDouble(), now) }
        synchronized(b) {
            b.tokens = minOf(perMinute.toDouble(), b.tokens + (now - b.last) * perMinute / 60_000.0)
            b.last = now
            if (b.tokens < 1.0) return false
            b.tokens -= 1.0
            return true
        }
    }
}
