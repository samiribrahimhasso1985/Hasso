package com.fx3studio.domain.raw

import java.io.File
import java.io.RandomAccessFile

/** Random-access byte source so the parser works on files and in-memory buffers. */
interface ByteSource : AutoCloseable {
    val size: Long
    fun read(offset: Long, length: Int): ByteArray
    override fun close() {}
}

class ByteArraySource(private val bytes: ByteArray) : ByteSource {
    override val size: Long get() = bytes.size.toLong()
    override fun read(offset: Long, length: Int): ByteArray {
        if (offset < 0 || offset >= bytes.size) return ByteArray(0)
        val end = minOf(bytes.size.toLong(), offset + length).toInt()
        return bytes.copyOfRange(offset.toInt(), end)
    }
}

class FileSource(file: File) : ByteSource {
    private val raf = RandomAccessFile(file, "r")
    override val size: Long get() = raf.length()
    override fun read(offset: Long, length: Int): ByteArray {
        if (offset < 0 || offset >= size) return ByteArray(0)
        val n = minOf(size - offset, length.toLong()).toInt()
        val buf = ByteArray(n)
        raf.seek(offset); raf.readFully(buf)
        return buf
    }
    override fun close() = raf.close()
}

data class EmbeddedJpeg(val offset: Long, val length: Int)
data class RawInfo(val previews: List<EmbeddedJpeg>, val orientation: Int, val make: String?, val model: String?) {
    val largest: EmbeddedJpeg? get() = previews.maxByOrNull { it.length }
}

/**
 * Locates the JPEG previews embedded in TIFF-based RAW files (Sony ARW/SR2, also DNG, NEF, CR2).
 *
 * Full RAW demosaicing is NOT performed: Android has no system decoder for Sony ARW. The app keeps the RAW file
 * untouched and uses the camera-generated embedded JPEG for display, culling and printing.
 */
object RawPreviewExtractor {
    val RAW_EXTENSIONS = setOf("arw", "srf", "sr2", "dng", "nef", "cr2", "cr3", "raf", "orf", "rw2")

    fun isRawFileName(name: String) = name.substringAfterLast('.', "").lowercase() in RAW_EXTENSIONS

    fun parse(src: ByteSource): RawInfo? {
        val header = src.read(0, 8)
        if (header.size < 8) return null
        val little = when {
            header[0] == 'I'.code.toByte() && header[1] == 'I'.code.toByte() -> true
            header[0] == 'M'.code.toByte() && header[1] == 'M'.code.toByte() -> false
            else -> return null
        }
        val r = Reader(src, little)
        if (r.u16(2) != 42) return null
        val previews = mutableListOf<EmbeddedJpeg>()
        var orientation = 1
        var make: String? = null
        var model: String? = null
        val visited = HashSet<Long>()
        val queue = ArrayDeque<Long>()
        queue.add(r.u32(4))
        var guard = 0
        while (queue.isNotEmpty() && guard++ < 64) {
            val ifd = queue.removeFirst()
            if (ifd <= 0 || ifd >= src.size || !visited.add(ifd)) continue
            val count = r.u16(ifd)
            if (count <= 0 || count > 1000) continue
            var jpegOffset = -1L; var jpegLen = -1L
            var stripOffset = -1L; var stripLen = -1L; var compression = -1
            for (e in 0 until count) {
                val p = ifd + 2 + e * 12L
                val tag = r.u16(p); val type = r.u16(p + 2); val n = r.u32(p + 4)
                val valueOffset = p + 8
                fun firstValue(): Long = if (type == 3) r.u16(valueOffset).toLong() else r.u32(valueOffset)
                when (tag) {
                    0x0201 -> jpegOffset = firstValue()
                    0x0202 -> jpegLen = firstValue()
                    0x0111 -> stripOffset = if (n == 1L) firstValue() else -1
                    0x0117 -> stripLen = if (n == 1L) firstValue() else -1
                    0x0103 -> compression = r.u16(valueOffset)
                    0x0112 -> orientation = r.u16(valueOffset)
                    0x010F -> make = r.ascii(type, n, valueOffset)
                    0x0110 -> model = r.ascii(type, n, valueOffset)
                    0x014A, 0x8769 -> {
                        if (n == 1L) queue.add(r.u32(valueOffset))
                        else if (n in 2..16) { val base = r.u32(valueOffset); for (k in 0 until n) queue.add(r.u32(base + k * 4)) }
                    }
                }
            }
            if (jpegOffset > 0 && jpegLen > 0 && isJpeg(src, jpegOffset)) previews += EmbeddedJpeg(jpegOffset, jpegLen.toInt())
            if ((compression == 6 || compression == 7) && stripOffset > 0 && stripLen > 0 && isJpeg(src, stripOffset)) {
                previews += EmbeddedJpeg(stripOffset, stripLen.toInt())
            }
            val next = r.u32(ifd + 2 + count * 12L)
            if (next > 0) queue.add(next)
        }
        return RawInfo(previews.distinct(), orientation, make, model)
    }

    fun extractLargest(src: ByteSource): ByteArray? {
        val info = parse(src) ?: return null
        val best = info.largest ?: return null
        return src.read(best.offset, best.length)
    }

    private fun isJpeg(src: ByteSource, offset: Long): Boolean {
        val b = src.read(offset, 2)
        return b.size == 2 && b[0] == 0xFF.toByte() && b[1] == 0xD8.toByte()
    }

    private class Reader(val src: ByteSource, val little: Boolean) {
        fun u16(off: Long): Int {
            val b = src.read(off, 2); if (b.size < 2) return 0
            val a = b[0].toInt() and 0xFF; val c = b[1].toInt() and 0xFF
            return if (little) a or (c shl 8) else (a shl 8) or c
        }
        fun u32(off: Long): Long {
            val b = src.read(off, 4); if (b.size < 4) return 0
            val v = IntArray(4) { b[it].toInt() and 0xFF }
            return if (little) (v[0].toLong() or (v[1].toLong() shl 8) or (v[2].toLong() shl 16) or (v[3].toLong() shl 24))
            else ((v[0].toLong() shl 24) or (v[1].toLong() shl 16) or (v[2].toLong() shl 8) or v[3].toLong())
        }
        fun ascii(type: Int, n: Long, valueOffset: Long): String? {
            if (type != 2 || n <= 0 || n > 256) return null
            val off = if (n <= 4) valueOffset else u32(valueOffset)
            return String(src.read(off, n.toInt()), Charsets.US_ASCII).trimEnd('\u0000', ' ')
        }
    }
}
