package com.fx3studio.imaging

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import androidx.exifinterface.media.ExifInterface
import com.fx3studio.domain.imaging.GeometryParams
import java.io.File
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.math.sin

object BitmapIO {
    /** Decodes an image honouring EXIF orientation, downsampled so the long edge is at most [maxEdge]. */
    fun decode(path: String, maxEdge: Int = Int.MAX_VALUE): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(path, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        var sample = 1
        val longEdge = max(bounds.outWidth, bounds.outHeight)
        while (longEdge / (sample * 2) >= maxEdge) sample *= 2
        val opts = BitmapFactory.Options().apply { inSampleSize = sample; inPreferredConfig = Bitmap.Config.ARGB_8888; inMutable = false }
        val decoded = BitmapFactory.decodeFile(path, opts) ?: return null
        val oriented = applyExifOrientation(decoded, readOrientation(path))
        return scaleDown(oriented, maxEdge)
    }

    fun readOrientation(path: String): Int =
        runCatching { ExifInterface(File(path)).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL) }.getOrDefault(1)

    fun applyExifOrientation(src: Bitmap, orientation: Int): Bitmap {
        val m = Matrix()
        when (orientation) {
            ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> m.setScale(-1f, 1f)
            ExifInterface.ORIENTATION_ROTATE_180 -> m.setRotate(180f)
            ExifInterface.ORIENTATION_FLIP_VERTICAL -> m.setScale(1f, -1f)
            ExifInterface.ORIENTATION_TRANSPOSE -> { m.setRotate(90f); m.postScale(-1f, 1f) }
            ExifInterface.ORIENTATION_ROTATE_90 -> m.setRotate(90f)
            ExifInterface.ORIENTATION_TRANSVERSE -> { m.setRotate(-90f); m.postScale(-1f, 1f) }
            ExifInterface.ORIENTATION_ROTATE_270 -> m.setRotate(270f)
            else -> return src
        }
        return Bitmap.createBitmap(src, 0, 0, src.width, src.height, m, true).also { if (it !== src) src.recycle() }
    }

    fun scaleDown(src: Bitmap, maxEdge: Int): Bitmap {
        val long = max(src.width, src.height)
        if (long <= maxEdge) return src
        val s = maxEdge.toFloat() / long
        return Bitmap.createScaledBitmap(src, (src.width * s).roundToInt().coerceAtLeast(1), (src.height * s).roundToInt().coerceAtLeast(1), true)
    }

    fun pixels(b: Bitmap): IntArray = IntArray(b.width * b.height).also { b.getPixels(it, 0, b.width, 0, 0, b.width, b.height) }

    fun fromPixels(px: IntArray, w: Int, h: Int, hasAlpha: Boolean = false): Bitmap =
        Bitmap.createBitmap(px, w, h, Bitmap.Config.ARGB_8888).also { it.setHasAlpha(hasAlpha) }

    fun saveJpeg(b: Bitmap, file: File, quality: Int) { file.outputStream().use { b.compress(Bitmap.CompressFormat.JPEG, quality.coerceIn(1, 100), it) } }
    fun savePng(b: Bitmap, file: File) { file.outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) } }
}

/** Applies crop / straighten / 90° turns / flip / keystone correction. */
object GeometryRenderer {
    fun apply(src: Bitmap, g: GeometryParams): Bitmap {
        if (g.isIdentity) return src
        val turns = ((g.quarterTurns % 4) + 4) % 4
        val w = src.width.toFloat(); val h = src.height.toFloat()
        val outW = if (turns % 2 == 1) h else w
        val outH = if (turns % 2 == 1) w else h

        val m = Matrix()
        // Keystone: move corners inward on one edge; output keeps the source size.
        if (g.perspectiveVertical != 0f || g.perspectiveHorizontal != 0f) {
            val kv = g.perspectiveVertical * 0.25f * w
            val kh = g.perspectiveHorizontal * 0.25f * h
            val srcPts = floatArrayOf(0f, 0f, w, 0f, w, h, 0f, h)
            val dst = floatArrayOf(
                0f + maxOf(0f, -kv), 0f + maxOf(0f, -kh),
                w - maxOf(0f, -kv), 0f + maxOf(0f, kh),
                w - maxOf(0f, kv), h - maxOf(0f, kh),
                0f + maxOf(0f, kv), h - maxOf(0f, -kh),
            )
            m.setPolyToPoly(srcPts, 0, dst, 0, 4)
        }
        // Rotate around the centre, then scale so that no empty corners appear after straightening.
        val rad = Math.toRadians(g.rotation.toDouble())
        val c = abs(cos(rad)).toFloat(); val s = abs(sin(rad)).toFloat()
        val fill = max((w * c + h * s) / w, (w * s + h * c) / h)
        m.postTranslate(-w / 2, -h / 2)
        if (g.flipHorizontal) m.postScale(-1f, 1f)
        m.postRotate(g.rotation + turns * 90f)
        m.postScale(fill, fill)
        m.postTranslate(outW / 2, outH / 2)

        val full = Bitmap.createBitmap(outW.roundToInt(), outH.roundToInt(), Bitmap.Config.ARGB_8888)
        Canvas(full).apply { drawColor(android.graphics.Color.BLACK); drawBitmap(src, m, Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)) }
        val crop = g.crop.sanitized()
        if (crop.isFull) return full
        val x = (crop.left * full.width).roundToInt(); val y = (crop.top * full.height).roundToInt()
        val cw = (crop.width * full.width).roundToInt().coerceIn(1, full.width - x)
        val ch = (crop.height * full.height).roundToInt().coerceIn(1, full.height - y)
        return Bitmap.createBitmap(full, x, y, cw, ch).also { if (it !== full) full.recycle() }
    }
}
