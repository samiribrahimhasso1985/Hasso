package com.fx3studio.data.files

import java.io.File
import java.io.RandomAccessFile
import java.security.SecureRandom
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Local on-device file layout:
 *  originals/yyyy/MM/<name>   untouched camera files (read-only)
 *  previews/<id>.jpg          JPEG extracted from RAW files
 *  derived/<id>_<suffix>.<e>  AI working bases, rendered edits
 *  tmp/                       in-flight transfers
 */
class FileStore(private val rootProvider: () -> File) {
    val root: File get() = rootProvider().also { it.mkdirs() }
    val originals get() = File(root, "originals").also { it.mkdirs() }
    val previews get() = File(root, "previews").also { it.mkdirs() }
    val derived get() = File(root, "derived").also { it.mkdirs() }
    val tmp get() = File(root, "tmp").also { it.mkdirs() }

    fun newTempFile(prefix: String): File = File.createTempFile(prefix, ".part", tmp)

    /** Final location for an original, never overwriting an existing file. */
    fun originalTarget(fileName: String, capturedAt: Long): File {
        val dir = File(originals, SimpleDateFormat("yyyy/MM", Locale.US).format(Date(capturedAt))).also { it.mkdirs() }
        val safe = sanitize(fileName)
        var f = File(dir, safe)
        var i = 1
        val base = safe.substringBeforeLast('.'); val ext = safe.substringAfterLast('.', "")
        while (f.exists()) { f = File(dir, if (ext.isEmpty()) "${base}_$i" else "${base}_$i.$ext"); i++ }
        return f
    }

    fun previewFile(id: Long) = File(previews, "$id.jpg")
    fun derivedFile(id: Long, suffix: String, ext: String) = File(derived, "${id}_${sanitize(suffix)}_${System.currentTimeMillis()}.$ext")

    fun sizeOf(dir: File): Long = dir.walkTopDown().filter { it.isFile }.sumOf { it.length() }

    /** Cleans up stale partial transfers left by a crash or power loss. */
    fun purgeTemp() { tmp.listFiles()?.forEach { it.delete() } }

    companion object {
        fun sanitize(name: String): String =
            name.replace(Regex("[^A-Za-z0-9._-]"), "_").trimStart('.').ifBlank { "image" }.take(120)

        private val random = SecureRandom()

        /**
         * Overwrites the file with random data before deleting it. Note: on flash storage with wear-levelling the
         * controller may keep stale blocks; full-disk encryption (default on Android 10+) is what protects those.
         */
        fun secureDelete(file: File?, overwrite: Boolean = true): Boolean {
            if (file == null || !file.exists()) return true
            if (overwrite && file.isFile) runCatching {
                file.setWritable(true)
                RandomAccessFile(file, "rws").use { raf ->
                    val buf = ByteArray(64 * 1024)
                    var remaining = raf.length()
                    raf.seek(0)
                    while (remaining > 0) {
                        random.nextBytes(buf)
                        val n = minOf(remaining, buf.size.toLong()).toInt()
                        raf.write(buf, 0, n)
                        remaining -= n
                    }
                    raf.fd.sync()
                }
            }
            return file.delete()
        }
    }
}
