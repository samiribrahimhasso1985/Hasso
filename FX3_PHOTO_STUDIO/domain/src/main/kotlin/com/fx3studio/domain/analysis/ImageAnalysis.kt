package com.fx3studio.domain.analysis

import com.fx3studio.domain.imaging.ColorPipeline
import com.fx3studio.domain.imaging.CurvePoint
import com.fx3studio.domain.imaging.Curves
import com.fx3studio.domain.imaging.EditParams
import com.fx3studio.domain.imaging.ToneCurve
import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/** 256-bin histograms for luminance and RGB. */
class Histogram(val luma: IntArray, val red: IntArray, val green: IntArray, val blue: IntArray, val total: Int) {
    fun normalized(bins: IntArray): FloatArray {
        val mx = bins.maxOrNull()?.coerceAtLeast(1) ?: 1
        return FloatArray(bins.size) { bins[it].toFloat() / mx }
    }

    /** Value below which [fraction] of pixels fall. */
    fun percentile(fraction: Float, bins: IntArray = luma): Int {
        val target = (total * fraction).toLong()
        var acc = 0L
        for (i in bins.indices) { acc += bins[i]; if (acc >= target) return i }
        return 255
    }

    fun mean(bins: IntArray = luma): Float {
        var s = 0.0
        for (i in bins.indices) s += i.toDouble() * bins[i]
        return if (total == 0) 0f else (s / total).toFloat()
    }

    companion object {
        fun of(pixels: IntArray, step: Int = 1): Histogram {
            val l = IntArray(256); val r = IntArray(256); val g = IntArray(256); val b = IntArray(256)
            var n = 0
            var i = 0
            while (i < pixels.size) {
                val c = pixels[i]
                val rr = (c shr 16) and 0xFF; val gg = (c shr 8) and 0xFF; val bb = c and 0xFF
                r[rr]++; g[gg]++; b[bb]++
                l[((rr * 54 + gg * 183 + bb * 19) shr 8).coerceIn(0, 255)]++
                n++
                i += step
            }
            return Histogram(l, r, g, b, n)
        }

        /** Luminance histogram from an 8-bit plane (e.g. camera Y plane). */
        fun ofLumaPlane(plane: ByteArray, step: Int = 1): Histogram {
            val l = IntArray(256)
            var n = 0
            var i = 0
            while (i < plane.size) { l[plane[i].toInt() and 0xFF]++; n++; i += step }
            return Histogram(l, l, l, l, n)
        }
    }
}

enum class ExposureWarning { UNDEREXPOSED, OVEREXPOSED, CLIPPED_HIGHLIGHTS, CLIPPED_SHADOWS, LOW_CONTRAST }

data class QualityReport(
    /** Variance of the Laplacian on a normalised (max 512 px) luminance image. Higher = sharper. */
    val sharpness: Float,
    val isBlurry: Boolean,
    val faceSharpness: Float?,
    val meanLuma: Float,
    val clippedHighlights: Float,
    val clippedShadows: Float,
    val warnings: Set<ExposureWarning>,
    val dHash: Long,
    /** 0..100 overall score used for best-shot ranking. */
    val score: Float,
)

data class FaceRegion(
    val left: Int, val top: Int, val right: Int, val bottom: Int,
    val leftEyeOpen: Float? = null, val rightEyeOpen: Float? = null, val smiling: Float? = null,
)

object QualityAnalyzer {
    const val BLUR_THRESHOLD = 60f

    /** Laplacian variance of a luminance plane (values 0..255). */
    fun laplacianVariance(lum: FloatArray, w: Int, h: Int, region: IntArray? = null): Float {
        val x0 = region?.get(0)?.coerceIn(1, w - 2) ?: 1
        val y0 = region?.get(1)?.coerceIn(1, h - 2) ?: 1
        val x1 = region?.get(2)?.coerceIn(x0 + 1, w - 1) ?: (w - 1)
        val y1 = region?.get(3)?.coerceIn(y0 + 1, h - 1) ?: (h - 1)
        var sum = 0.0; var sumSq = 0.0; var n = 0
        for (y in y0 until y1) for (x in x0 until x1) {
            val i = y * w + x
            val v = (lum[i - 1] + lum[i + 1] + lum[i - w] + lum[i + w] - 4 * lum[i]).toDouble()
            sum += v; sumSq += v * v; n++
        }
        if (n == 0) return 0f
        val mean = sum / n
        return (sumSq / n - mean * mean).toFloat()
    }

    /** 64-bit difference hash computed from a 9x8 downsample. */
    fun dHash(lum: FloatArray, w: Int, h: Int): Long {
        val small = FloatArray(9 * 8)
        for (y in 0 until 8) for (x in 0 until 9) {
            val sx0 = x * w / 9; val sx1 = max(sx0 + 1, (x + 1) * w / 9)
            val sy0 = y * h / 8; val sy1 = max(sy0 + 1, (y + 1) * h / 8)
            var s = 0f; var n = 0
            for (yy in sy0 until min(sy1, h)) for (xx in sx0 until min(sx1, w)) { s += lum[yy * w + xx]; n++ }
            small[y * 9 + x] = if (n == 0) 0f else s / n
        }
        var hash = 0L
        var bit = 0
        for (y in 0 until 8) for (x in 0 until 8) {
            if (small[y * 9 + x] > small[y * 9 + x + 1]) hash = hash or (1L shl bit)
            bit++
        }
        return hash
    }

    fun hamming(a: Long, b: Long) = java.lang.Long.bitCount(a xor b)

    /**
     * Analyses a (downscaled) image. [pixels] should be at most ~512 px on the long edge so that
     * sharpness values are comparable between photos.
     */
    fun analyze(pixels: IntArray, w: Int, h: Int, faces: List<FaceRegion> = emptyList()): QualityReport {
        val lum = FloatArray(pixels.size) { i ->
            val c = pixels[i]
            ((c shr 16 and 0xFF) * 0.2126f + (c shr 8 and 0xFF) * 0.7152f + (c and 0xFF) * 0.0722f)
        }
        val hist = Histogram.of(pixels)
        val sharp = laplacianVariance(lum, w, h)
        val faceSharp = faces.maxByOrNull { (it.right - it.left) * (it.bottom - it.top) }?.let {
            laplacianVariance(lum, w, h, intArrayOf(it.left, it.top, it.right, it.bottom))
        }
        val highClip = (hist.luma.sliceArray(250..255).sum()).toFloat() / max(1, hist.total)
        val lowClip = (hist.luma.sliceArray(0..5).sum()).toFloat() / max(1, hist.total)
        val mean = hist.mean()
        val spread = hist.percentile(0.95f) - hist.percentile(0.05f)
        val warnings = buildSet {
            if (mean < 55f) add(ExposureWarning.UNDEREXPOSED)
            if (mean > 200f) add(ExposureWarning.OVEREXPOSED)
            if (highClip > 0.02f) add(ExposureWarning.CLIPPED_HIGHLIGHTS)
            if (lowClip > 0.05f) add(ExposureWarning.CLIPPED_SHADOWS)
            if (spread < 60) add(ExposureWarning.LOW_CONTRAST)
        }
        val focusMetric = faceSharp ?: sharp
        val blurry = focusMetric < BLUR_THRESHOLD
        // Score: sharpness dominates (log scale), exposure and eyes adjust it.
        val sharpScore = (ln(1f + focusMetric) / ln(1f + 1500f)).coerceIn(0f, 1f) * 60f
        val exposureScore = 25f - min(25f, abs(mean - 118f) / 4f) - highClip * 200f - lowClip * 60f
        val eyes = faces.mapNotNull { f -> listOfNotNull(f.leftEyeOpen, f.rightEyeOpen).minOrNull() }.minOrNull()
        val eyeScore = if (eyes == null) 10f else eyes * 15f
        val score = (sharpScore + exposureScore.coerceAtLeast(0f) + eyeScore).coerceIn(0f, 100f)
        return QualityReport(sharp, blurry, faceSharp, mean, highClip, lowClip, warnings, dHash(lum, w, h), score)
    }
}

data class ShotCandidate(val photoId: Long, val capturedAt: Long, val dHash: Long?, val score: Float?)

object BurstOrganizer {
    /** Groups photos captured within [gapMillis] of each other into bursts (sorted by capture time). */
    fun groupBursts(photos: List<ShotCandidate>, gapMillis: Long = 1500): List<List<ShotCandidate>> {
        val sorted = photos.sortedBy { it.capturedAt }
        val groups = mutableListOf<MutableList<ShotCandidate>>()
        for (p in sorted) {
            val last = groups.lastOrNull()?.lastOrNull()
            if (last != null && p.capturedAt - last.capturedAt <= gapMillis) groups.last().add(p) else groups.add(mutableListOf(p))
        }
        return groups
    }

    /** Pairs of near-duplicate photos (dHash Hamming distance <= [maxDistance]). Never deletes anything. */
    fun findDuplicates(photos: List<ShotCandidate>, maxDistance: Int = 6): List<Pair<Long, Long>> {
        val withHash = photos.filter { it.dHash != null }
        val result = mutableListOf<Pair<Long, Long>>()
        for (i in withHash.indices) for (j in i + 1 until withHash.size) {
            if (QualityAnalyzer.hamming(withHash[i].dHash!!, withHash[j].dHash!!) <= maxDistance) {
                result += withHash[i].photoId to withHash[j].photoId
            }
        }
        return result
    }

    /** Recommends the best photo per burst (highest score). Recommendation only. */
    fun bestPerBurst(groups: List<List<ShotCandidate>>): List<Long> =
        groups.mapNotNull { g -> g.filter { it.score != null }.maxByOrNull { it.score!! }?.photoId ?: g.firstOrNull()?.photoId }
}

/**
 * Algorithmic (not neural) automatic colour & exposure correction. Produces EditParams, so the result is
 * non-destructive and fully adjustable afterwards.
 */
object AutoCorrection {
    fun suggest(pixels: IntArray, strength: Float = 1f): EditParams {
        val hist = Histogram.of(pixels, step = max(1, pixels.size / 250_000))
        // Grey-world white balance on mid-tones.
        var sr = 0.0; var sg = 0.0; var sb = 0.0; var n = 0
        val step = max(1, pixels.size / 100_000)
        var i = 0
        while (i < pixels.size) {
            val c = pixels[i]
            val r = c shr 16 and 0xFF; val g = c shr 8 and 0xFF; val b = c and 0xFF
            val l = (r + g + b) / 3
            if (l in 30..225) { sr += r; sg += g; sb += b; n++ }
            i += step
        }
        var temperature = 0f; var tint = 0f
        if (n > 0) {
            val mr = sr / n; val mg = sg / n; val mb = sb / n
            // temperature gain affects r (+) and b (-) by 0.18 each per unit.
            temperature = (((mb - mr) / max(1.0, (mr + mb) / 2)) / 0.36).toFloat().coerceIn(-0.6f, 0.6f)
            tint = (((mg - (mr + mb) / 2) / max(1.0, mg)) / 0.22).toFloat().coerceIn(-0.6f, 0.6f)
        }
        // Exposure: bring median toward ~0.46.
        val median = hist.percentile(0.5f).coerceAtLeast(1) / 255f
        val exposure = (2.2f * (ln(0.46f / median) / ln(2f))).coerceIn(-1.5f, 1.5f)
        // Levels via a curve that maps the 0.5% / 99.5% percentiles to the full range.
        val lo = hist.percentile(0.005f) / 255f
        val hi = hist.percentile(0.995f) / 255f
        val curve = if (hi - lo > 0.2f && (lo > 0.02f || hi < 0.98f)) {
            ToneCurve(listOf(CurvePoint(0f, 0f), CurvePoint(lo.coerceAtMost(0.2f), 0f), CurvePoint(hi.coerceAtLeast(0.8f), 1f), CurvePoint(1f, 1f)).distinctBy { it.x })
        } else ToneCurve.IDENTITY
        val spread = (hist.percentile(0.95f) - hist.percentile(0.05f)) / 255f
        val contrast = ((0.6f - spread) * 0.5f).coerceIn(-0.2f, 0.25f)
        return EditParams(
            exposure = exposure, temperature = temperature, tint = tint, contrast = contrast, vibrance = 0.15f,
            curves = Curves(master = curve),
        ).scaled(strength)
    }
}

object PixelMath {
    fun distance(x0: Float, y0: Float, x1: Float, y1: Float) = sqrt((x1 - x0) * (x1 - x0) + (y1 - y0) * (y1 - y0))
    fun lerp(a: Float, b: Float, t: Float) = a + (b - a) * t
    fun luma(c: Int) = ColorPipeline.luma((c shr 16 and 0xFF) / 255f, (c shr 8 and 0xFF) / 255f, (c and 0xFF) / 255f)
}
