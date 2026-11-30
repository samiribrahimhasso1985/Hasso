package com.fx3studio.domain.portrait

import com.fx3studio.domain.imaging.CpuImageProcessor
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

data class PointF(val x: Float, val y: Float)

/** Single-channel mask with values 0..1. */
class Mask(val width: Int, val height: Int, val data: FloatArray = FloatArray(width * height)) {
    operator fun get(x: Int, y: Int) = data[y * width + x]

    fun feathered(radius: Int): Mask = if (radius <= 0) this else
        Mask(width, height, CpuImageProcessor.boxBlur(CpuImageProcessor.boxBlur(data, width, height, radius), width, height, radius))

    fun times(other: Mask) = Mask(width, height, FloatArray(data.size) { data[it] * other.data[it] })
    fun minus(other: Mask) = Mask(width, height, FloatArray(data.size) { (data[it] - other.data[it]).coerceIn(0f, 1f) })
    fun coverage(): Float = data.sum() / max(1, data.size)

    companion object {
        /** Rasterises a polygon (even-odd scanline fill). */
        fun polygon(points: List<PointF>, width: Int, height: Int): Mask {
            val m = Mask(width, height)
            if (points.size < 3) return m
            val minY = max(0, points.minOf { it.y }.toInt())
            val maxY = min(height - 1, points.maxOf { it.y }.toInt() + 1)
            val xs = ArrayList<Float>()
            for (y in minY..maxY) {
                val sy = y + 0.5f
                xs.clear()
                for (i in points.indices) {
                    val a = points[i]; val b = points[(i + 1) % points.size]
                    if ((a.y <= sy && b.y > sy) || (b.y <= sy && a.y > sy)) xs += a.x + (sy - a.y) / (b.y - a.y) * (b.x - a.x)
                }
                xs.sort()
                var k = 0
                while (k + 1 < xs.size) {
                    val x0 = max(0, xs[k].roundToInt()); val x1 = min(width - 1, xs[k + 1].roundToInt())
                    for (x in x0..x1) m.data[y * width + x] = 1f
                    k += 2
                }
            }
            return m
        }

        /** Scales a polygon about its centroid (e.g. to enlarge eye contours). */
        fun scalePolygon(points: List<PointF>, factor: Float): List<PointF> {
            if (points.isEmpty()) return points
            val cx = points.sumOf { it.x.toDouble() }.toFloat() / points.size
            val cy = points.sumOf { it.y.toDouble() }.toFloat() / points.size
            return points.map { PointF(cx + (it.x - cx) * factor, cy + (it.y - cy) * factor) }
        }
    }
}

/**
 * Portrait retouching operations. All of them only adjust tone and texture locally; none of them moves, warps
 * or reshapes facial features, so the person's identity is preserved by construction.
 */
object PortraitOps {

    /** Likelihood (0..1) that a pixel is skin, using a conservative YCbCr range test with soft edges. */
    fun skinLikelihood(c: Int): Float {
        val r = c shr 16 and 0xFF; val g = c shr 8 and 0xFF; val b = c and 0xFF
        val cb = 128 - 0.168736f * r - 0.331264f * g + 0.5f * b
        val cr = 128 + 0.5f * r - 0.418688f * g - 0.081312f * b
        fun band(v: Float, lo: Float, hi: Float, soft: Float) =
            (min((v - lo) / soft, (hi - v) / soft) + 1f).coerceIn(0f, 1f)
        return band(cb, 77f, 127f, 8f) * band(cr, 133f, 173f, 8f)
    }

    /**
     * Frequency-separation style skin smoothing restricted to [faceMask] and skin-coloured pixels.
     * Fine texture is partly retained (max 70 % removal) so skin keeps a natural look.
     */
    fun smoothSkin(pixels: IntArray, w: Int, h: Int, faceMask: Mask, intensity: Float, faceSize: Int): IntArray {
        if (intensity <= 0f) return pixels.copyOf()
        val radius = (faceSize / 40).coerceIn(2, 24)
        val r = FloatArray(pixels.size) { (pixels[it] shr 16 and 0xFF) / 255f }
        val g = FloatArray(pixels.size) { (pixels[it] shr 8 and 0xFF) / 255f }
        val b = FloatArray(pixels.size) { (pixels[it] and 0xFF) / 255f }
        val br = CpuImageProcessor.boxBlur(r, w, h, radius)
        val bg = CpuImageProcessor.boxBlur(g, w, h, radius)
        val bb = CpuImageProcessor.boxBlur(b, w, h, radius)
        val out = pixels.copyOf()
        val k = 18f
        for (i in pixels.indices) {
            val m = faceMask.data[i]
            if (m <= 0.001f) continue
            val skin = skinLikelihood(pixels[i])
            val diff = (kotlin.math.abs(r[i] - br[i]) + kotlin.math.abs(g[i] - bg[i]) + kotlin.math.abs(b[i] - bb[i])) / 3f
            val edgeKeep = exp(-diff * k) // strong edges (eyelids, lips, hairline) keep their detail
            val wgt = (m * skin * edgeKeep * intensity * 0.7f).coerceIn(0f, 0.7f)
            out[i] = CpuImageProcessor.pack(pixels[i] ushr 24, r[i] + (br[i] - r[i]) * wgt, g[i] + (bg[i] - g[i]) * wgt, b[i] + (bb[i] - b[i]) * wgt)
        }
        return out
    }

    /** Adds local contrast, a gentle brightening and clarity inside the eye regions. */
    fun enhanceEyes(pixels: IntArray, w: Int, h: Int, eyeMask: Mask, intensity: Float): IntArray {
        if (intensity <= 0f) return pixels.copyOf()
        val lum = CpuImageProcessor.luminance(pixels)
        val blur = CpuImageProcessor.boxBlur(lum, w, h, 2)
        val out = pixels.copyOf()
        for (i in pixels.indices) {
            val m = eyeMask.data[i] * intensity
            if (m <= 0.001f) continue
            val detail = (lum[i] - blur[i]) * 1.6f * m
            val lift = 0.05f * m
            val c = pixels[i]
            out[i] = CpuImageProcessor.pack(
                c ushr 24,
                (c shr 16 and 0xFF) / 255f + detail + lift,
                (c shr 8 and 0xFF) / 255f + detail + lift,
                (c and 0xFF) / 255f + detail + lift,
            )
        }
        return out
    }

    /**
     * Simulated portrait light: a soft key light placed relative to the face in [directionDeg]
     * (0 = from the right, 90 = from above). Optionally limited to the person by [subjectMask].
     */
    fun relight(
        pixels: IntArray, w: Int, h: Int, faceCx: Float, faceCy: Float, faceRadius: Float,
        directionDeg: Float, intensity: Float, warmth: Float = 0f, subjectMask: Mask? = null,
    ): IntArray {
        if (intensity <= 0f) return pixels.copyOf()
        val rad = Math.toRadians(directionDeg.toDouble())
        val lx = faceCx + (kotlin.math.cos(rad) * faceRadius * 0.9).toFloat()
        val ly = faceCy - (kotlin.math.sin(rad) * faceRadius * 0.9).toFloat()
        val sigma = faceRadius * 1.4f
        val inv = 1f / (2f * sigma * sigma)
        val out = pixels.copyOf()
        for (y in 0 until h) for (x in 0 until w) {
            val i = y * w + x
            val d2 = (x - lx) * (x - lx) + (y - ly) * (y - ly)
            val light = exp(-d2 * inv)
            val sm = subjectMask?.data?.get(i) ?: 1f
            val gain = 1f + intensity * sm * (0.45f * light - 0.12f)
            val c = pixels[i]
            val warmR = 1f + warmth * 0.08f * light * sm
            val warmB = 1f - warmth * 0.08f * light * sm
            out[i] = CpuImageProcessor.pack(
                c ushr 24,
                (c shr 16 and 0xFF) / 255f * gain * warmR,
                (c shr 8 and 0xFF) / 255f * gain,
                (c and 0xFF) / 255f * gain * warmB,
            )
        }
        return out
    }

    /** Replaces alpha with the mask (background removal). */
    fun cutout(pixels: IntArray, mask: Mask): IntArray = IntArray(pixels.size) { i ->
        val a = (mask.data[i] * 255f).roundToInt().coerceIn(0, 255)
        (a shl 24) or (pixels[i] and 0x00FFFFFF)
    }

    /** Composites the subject over [background] (same size) using the mask. */
    fun composite(pixels: IntArray, mask: Mask, background: IntArray): IntArray = IntArray(pixels.size) { i ->
        val m = mask.data[i]
        val f = pixels[i]; val b = background[i]
        CpuImageProcessor.pack(
            255,
            ((f shr 16 and 0xFF) * m + (b shr 16 and 0xFF) * (1 - m)) / 255f,
            ((f shr 8 and 0xFF) * m + (b shr 8 and 0xFF) * (1 - m)) / 255f,
            ((f and 0xFF) * m + (b and 0xFF) * (1 - m)) / 255f,
        )
    }
}
