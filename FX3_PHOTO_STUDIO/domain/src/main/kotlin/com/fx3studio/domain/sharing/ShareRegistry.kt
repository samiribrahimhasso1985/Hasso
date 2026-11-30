package com.fx3studio.domain.sharing

import java.security.SecureRandom
import java.util.concurrent.ConcurrentHashMap

data class PhotoShare(
    val token: String,
    val photoIds: List<Long>,
    val label: String,
    val createdAt: Long,
    val expiresAt: Long,
    val customerId: Long?,
)

/**
 * In-memory registry of share tokens for the local (LAN) share server. Tokens are 128-bit random values,
 * expire automatically and grant access ONLY to the listed photos. Nothing is ever exposed without a token.
 */
class ShareRegistry(private val clock: () -> Long = System::currentTimeMillis) {
    private val random = SecureRandom()
    private val shares = ConcurrentHashMap<String, PhotoShare>()

    fun create(photoIds: List<Long>, label: String, ttlMillis: Long, customerId: Long? = null): PhotoShare {
        require(photoIds.isNotEmpty()) { "No photos selected" }
        require(ttlMillis > 0) { "Expiry must be positive" }
        val bytes = ByteArray(16).also(random::nextBytes)
        val token = bytes.joinToString("") { "%02x".format(it) }
        val now = clock()
        val share = PhotoShare(token, photoIds.distinct(), label, now, now + ttlMillis, customerId)
        shares[token] = share
        return share
    }

    /** Returns the share only if the token exists and is not expired (expired tokens are purged). */
    fun resolve(token: String): PhotoShare? {
        if (!TOKEN_REGEX.matches(token)) return null
        val s = shares[token] ?: return null
        if (clock() >= s.expiresAt) { shares.remove(token); return null }
        return s
    }

    fun revoke(token: String) { shares.remove(token) }
    fun revokeAll() = shares.clear()
    fun active(): List<PhotoShare> { purge(); return shares.values.sortedByDescending { it.createdAt } }
    fun purge() { val now = clock(); shares.values.removeAll { now >= it.expiresAt } }

    companion object { val TOKEN_REGEX = Regex("^[0-9a-f]{32}$") }
}
