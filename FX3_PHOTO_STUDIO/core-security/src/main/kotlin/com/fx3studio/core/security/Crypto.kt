package com.fx3studio.core.security

import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.EOFException
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

object SecureRandomTokens {
    private val rnd = SecureRandom()
    fun bytes(n: Int) = ByteArray(n).also(rnd::nextBytes)
    /** URL-safe random token with [bytes] bytes of entropy (default 128 bit). */
    fun token(bytes: Int = 16): String = bytes(bytes).joinToString("") { "%02x".format(it) }
}

/** Salted PBKDF2-HMAC-SHA256 password hashes: "pbkdf2$<iterations>$<saltHex>$<hashHex>". */
object PasswordHasher {
    private const val ITERATIONS = 120_000

    fun hash(password: CharArray, iterations: Int = ITERATIONS): String {
        val salt = SecureRandomTokens.bytes(16)
        return "pbkdf2$$iterations$${salt.hex()}$${derive(password, salt, iterations, 256).hex()}"
    }

    fun verify(password: CharArray, stored: String): Boolean {
        val p = stored.split('$')
        if (p.size != 4 || p[0] != "pbkdf2") return false
        val it = p[1].toIntOrNull() ?: return false
        val expected = p[3].unhex()
        return MessageDigest.isEqual(derive(password, p[2].unhex(), it, expected.size * 8), expected)
    }

    internal fun derive(password: CharArray, salt: ByteArray, iterations: Int, bits: Int): ByteArray =
        SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(PBEKeySpec(password, salt, iterations, bits)).encoded
}

class WrongPasswordException : Exception("Wrong password or corrupted file")

/**
 * Password-based streaming encryption for backups: AES-256-GCM in independent 1 MiB chunks, so files of any size
 * can be encrypted/decrypted with constant memory and any tampering is detected per chunk.
 * Format: "FX3E" | version(1) | iterations(int) | salt(16) | noncePrefix(8) | { chunkLen(int) | ciphertext+tag }* | 0
 */
object StreamCrypto {
    private val MAGIC = byteArrayOf('F'.code.toByte(), 'X'.code.toByte(), '3'.code.toByte(), 'E'.code.toByte())
    private const val CHUNK = 1 shl 20
    private const val ITERATIONS = 120_000

    fun encrypt(input: InputStream, output: OutputStream, password: CharArray) {
        val salt = SecureRandomTokens.bytes(16); val prefix = SecureRandomTokens.bytes(8)
        val key = SecretKeySpec(PasswordHasher.derive(password, salt, ITERATIONS, 256), "AES")
        val out = DataOutputStream(output)
        out.write(MAGIC); out.writeByte(1); out.writeInt(ITERATIONS); out.write(salt); out.write(prefix)
        val buf = ByteArray(CHUNK)
        var counter = 0
        while (true) {
            val n = input.readNBytes(buf, 0, CHUNK)
            if (n <= 0) break
            val c = Cipher.getInstance("AES/GCM/NoPadding")
            c.init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(128, nonce(prefix, counter)))
            c.updateAAD(ByteBuffer.allocate(4).putInt(counter).array())
            val ct = c.doFinal(buf, 0, n)
            out.writeInt(ct.size); out.write(ct)
            counter++
            if (n < CHUNK) break
        }
        out.writeInt(0) // explicit end marker: truncation is detected
        out.flush()
    }

    fun decrypt(input: InputStream, output: OutputStream, password: CharArray) {
        val inp = DataInputStream(input)
        val magic = ByteArray(4); inp.readFully(magic)
        if (!magic.contentEquals(MAGIC)) throw IllegalArgumentException("Not an encrypted FX3 file")
        require(inp.readByte().toInt() == 1) { "Unsupported version" }
        val iterations = inp.readInt()
        val salt = ByteArray(16).also { inp.readFully(it) }; val prefix = ByteArray(8).also { inp.readFully(it) }
        val key = SecretKeySpec(PasswordHasher.derive(password, salt, iterations, 256), "AES")
        var counter = 0
        while (true) {
            val len = try { inp.readInt() } catch (e: EOFException) { throw WrongPasswordException() }
            if (len == 0) break
            if (len < 16 || len > CHUNK + 16) throw WrongPasswordException()
            val ct = ByteArray(len).also { inp.readFully(it) }
            val c = Cipher.getInstance("AES/GCM/NoPadding")
            c.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, nonce(prefix, counter)))
            c.updateAAD(ByteBuffer.allocate(4).putInt(counter).array())
            val pt = try { c.doFinal(ct) } catch (e: AEADBadTagException) { throw WrongPasswordException() }
            output.write(pt)
            counter++
        }
        output.flush()
    }

    fun isEncrypted(head: ByteArray) = head.size >= 4 && head.copyOf(4).contentEquals(MAGIC)

    private fun nonce(prefix: ByteArray, counter: Int) = prefix + ByteBuffer.allocate(4).putInt(counter).array()
}

object Hashes {
    fun sha256(input: InputStream): String {
        val md = MessageDigest.getInstance("SHA-256"); val buf = ByteArray(65536)
        while (true) { val n = input.read(buf); if (n < 0) break; md.update(buf, 0, n) }
        return md.digest().hex()
    }
}

internal fun ByteArray.hex() = joinToString("") { "%02x".format(it) }
internal fun String.unhex(): ByteArray = ByteArray(length / 2) { substring(it * 2, it * 2 + 2).toInt(16).toByte() }
