package com.fx3studio.core.security

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import kotlin.random.Random

class CryptoTest {
    @Test fun passwordHashVerifies() {
        val h = PasswordHasher.hash("geheim123".toCharArray(), iterations = 1000)
        assertTrue(PasswordHasher.verify("geheim123".toCharArray(), h))
        assertFalse(PasswordHasher.verify("geheim124".toCharArray(), h))
        assertNotEquals("salted", h, PasswordHasher.hash("geheim123".toCharArray(), iterations = 1000))
        assertFalse(PasswordHasher.verify("x".toCharArray(), "garbage"))
    }

    private fun roundTrip(data: ByteArray, pw: String = "pw"): ByteArray {
        val enc = ByteArrayOutputStream().also { StreamCrypto.encrypt(ByteArrayInputStream(data), it, pw.toCharArray()) }.toByteArray()
        assertTrue(StreamCrypto.isEncrypted(enc))
        return ByteArrayOutputStream().also { StreamCrypto.decrypt(ByteArrayInputStream(enc), it, pw.toCharArray()) }.toByteArray()
    }

    @Test fun multiChunkRoundTrip() {
        val data = Random(1).nextBytes(3 * (1 shl 20) + 1234)
        assertArrayEquals(data, roundTrip(data))
        assertArrayEquals(ByteArray(0), roundTrip(ByteArray(0)))
    }

    @Test fun wrongPasswordTamperingAndTruncationAreDetected() {
        val data = Random(2).nextBytes(200_000)
        val enc = ByteArrayOutputStream().also { StreamCrypto.encrypt(ByteArrayInputStream(data), it, "right".toCharArray()) }.toByteArray()
        fun expectFail(bytes: ByteArray, pw: String) {
            try { StreamCrypto.decrypt(ByteArrayInputStream(bytes), ByteArrayOutputStream(), pw.toCharArray()); fail() } catch (e: WrongPasswordException) { }
        }
        expectFail(enc, "wrong")
        expectFail(enc.copyOf().also { it[it.size / 2] = (it[it.size / 2].toInt() xor 1).toByte() }, "right")
        expectFail(enc.copyOf(enc.size - 4), "right")
        assertEquals(32, SecureRandomTokens.token().length)
    }
}
