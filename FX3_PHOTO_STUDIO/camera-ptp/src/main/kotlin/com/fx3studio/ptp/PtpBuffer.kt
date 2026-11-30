package com.fx3studio.ptp

import java.io.ByteArrayOutputStream

class PtpProtocolException(message: String) : Exception(message)

/** Little-endian reader for PTP datasets. */
class PtpReader(val data: ByteArray, var pos: Int = 0) {
    val remaining get() = data.size - pos
    private fun need(n: Int) { if (pos + n > data.size) throw PtpProtocolException("Truncated PTP data at $pos (+$n of ${data.size})") }

    fun u8(): Int { need(1); return data[pos++].toInt() and 0xFF }
    fun i8(): Int { need(1); return data[pos++].toInt() }
    fun u16(): Int { need(2); val v = (data[pos].toInt() and 0xFF) or ((data[pos + 1].toInt() and 0xFF) shl 8); pos += 2; return v }
    fun i16(): Int = u16().toShort().toInt()
    fun u32(): Long { need(4); var v = 0L; for (i in 0 until 4) v = v or ((data[pos + i].toLong() and 0xFF) shl (8 * i)); pos += 4; return v }
    fun i32(): Int = u32().toInt()
    fun u64(): Long { need(8); var v = 0L; for (i in 0 until 8) v = v or ((data[pos + i].toLong() and 0xFF) shl (8 * i)); pos += 8; return v }
    fun skip(n: Int) { need(n); pos += n }

    /** PTP string: u8 number of UTF-16 chars including the terminating NUL. */
    fun string(): String {
        val n = u8()
        if (n == 0) return ""
        need(n * 2)
        val sb = StringBuilder()
        for (i in 0 until n) { val c = u16(); if (c != 0) sb.append(c.toChar()) }
        return sb.toString()
    }

    fun u16Array(): List<Int> { val n = u32(); if (n > 100_000) throw PtpProtocolException("array too large"); return List(n.toInt()) { u16() } }
    fun u32Array(): List<Long> { val n = u32(); if (n > 1_000_000) throw PtpProtocolException("array too large"); return List(n.toInt()) { u32() } }

    /** Reads a value of the given PTP datatype as a Long (or String for strings, List for arrays). */
    fun value(type: Int): Any = when {
        type == PtpDataType.STRING -> string()
        type and PtpDataType.ARRAY_FLAG != 0 -> { val n = u32().toInt(); List(n) { scalar(type and 0x0FFF) } }
        else -> scalar(type)
    }

    fun scalar(type: Int): Long = when (type) {
        PtpDataType.INT8 -> i8().toLong(); PtpDataType.UINT8 -> u8().toLong()
        PtpDataType.INT16 -> i16().toLong(); PtpDataType.UINT16 -> u16().toLong()
        PtpDataType.INT32 -> i32().toLong(); PtpDataType.UINT32 -> u32()
        PtpDataType.INT64, PtpDataType.UINT64 -> u64()
        PtpDataType.INT128, PtpDataType.UINT128 -> { val lo = u64(); skip(8); lo }
        else -> throw PtpProtocolException("Unsupported datatype 0x%04X".format(type))
    }
}

/** Little-endian writer. */
class PtpWriter {
    private val out = ByteArrayOutputStream()
    fun u8(v: Int) = apply { out.write(v and 0xFF) }
    fun u16(v: Int) = apply { out.write(v and 0xFF); out.write((v shr 8) and 0xFF) }
    fun u32(v: Long) = apply { for (i in 0 until 4) out.write(((v shr (8 * i)) and 0xFF).toInt()) }
    fun u64(v: Long) = apply { for (i in 0 until 8) out.write(((v shr (8 * i)) and 0xFF).toInt()) }
    fun bytes(b: ByteArray) = apply { out.write(b) }
    fun string(s: String) = apply {
        if (s.isEmpty()) { u8(0); return@apply }
        u8(s.length + 1); s.forEach { u16(it.code) }; u16(0)
    }
    fun u16Array(v: List<Int>) = apply { u32(v.size.toLong()); v.forEach { u16(it) } }
    fun u32Array(v: List<Long>) = apply { u32(v.size.toLong()); v.forEach { u32(it) } }
    fun scalar(type: Int, v: Long) = apply {
        when (PtpDataType.size(type)) { 1 -> u8(v.toInt()); 2 -> u16(v.toInt()); 4 -> u32(v); 8 -> u64(v); else -> throw PtpProtocolException("bad type") }
    }
    fun toByteArray(): ByteArray = out.toByteArray()
}

data class PtpContainer(val type: Int, val code: Int, val transactionId: Long, val params: List<Long> = emptyList(), val payload: ByteArray = ByteArray(0)) {
    fun encode(): ByteArray {
        val w = PtpWriter()
        val len = HEADER + params.size * 4 + payload.size
        w.u32(len.toLong()).u16(type).u16(code).u32(transactionId)
        params.forEach { w.u32(it) }
        w.bytes(payload)
        return w.toByteArray()
    }

    override fun equals(other: Any?) = other is PtpContainer && type == other.type && code == other.code &&
        transactionId == other.transactionId && params == other.params && payload.contentEquals(other.payload)
    override fun hashCode() = code * 31 + transactionId.hashCode()

    companion object {
        const val HEADER = 12

        /** Decodes a command/response/event container (params follow the header). */
        fun decodeWithParams(bytes: ByteArray, length: Int = bytes.size): PtpContainer {
            if (length < HEADER) throw PtpProtocolException("Short container ($length bytes)")
            val r = PtpReader(bytes)
            val len = r.u32().toInt(); val type = r.u16(); val code = r.u16(); val tid = r.u32()
            val end = minOf(len, length)
            val params = mutableListOf<Long>()
            while (r.pos + 4 <= end && params.size < 5) params += r.u32()
            return PtpContainer(type, code, tid, params)
        }
    }
}
