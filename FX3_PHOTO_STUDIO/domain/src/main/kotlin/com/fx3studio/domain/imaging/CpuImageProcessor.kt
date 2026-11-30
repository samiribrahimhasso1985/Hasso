package com.fx3studio.domain.imaging

import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * CPU implementation of the full tonal + spatial pipeline on packed ARGB pixels. Used for exports when the GPU
 * path is unavailable, for batch filter application and as the reference implementation in unit tests.
 * Geometry (crop/rotate/perspective) is handled separately by the platform layer before this step.
 */
object CpuImageProcessor {

    fun process(src: IntArray, width: Int, height: Int, params: EditParams, seed: Int = 1): IntArray {
        require(src.size == width * height) { "pixel buffer size mismatch" }
        var pixels = src
        if (params.noiseReduction > 0f) pixels = denoise(pixels, width, height, params.noiseReduction)

        val pipeline = ColorPipeline(params)
        val out = IntArray(pixels.size)
        val rgb = FloatArray(3)
        for (i in pixels.indices) {
            val c = pixels[i]
            rgb[0] = ((c shr 16) and 0xFF) / 255f
            rgb[1] = ((c shr 8) and 0xFF) / 255f
            rgb[2] = (c and 0xFF) / 255f
            pipeline.apply(rgb)
            out[i] = pack(c ushr 24, rgb[0], rgb[1], rgb[2])
        }

        if (params.clarity != 0f) applyClarity(out, width, height, params.clarity)
        if (params.sharpness > 0f) applySharpen(out, width, height, params.sharpness)
        if (params.vignette != 0f || params.grain > 0f) applyFinishing(out, width, height, params, seed)
        return out
    }

    fun pack(a: Int, r: Float, g: Float, b: Float): Int =
        (a shl 24) or ((r * 255f).roundToInt().coerceIn(0, 255) shl 16) or
            ((g * 255f).roundToInt().coerceIn(0, 255) shl 8) or (b * 255f).roundToInt().coerceIn(0, 255)

    fun luminance(pixels: IntArray): FloatArray = FloatArray(pixels.size) { i ->
        val c = pixels[i]
        ColorPipeline.luma(((c shr 16) and 0xFF) / 255f, ((c shr 8) and 0xFF) / 255f, (c and 0xFF) / 255f)
    }

    /** Separable box blur on a float plane (O(n) regardless of radius). */
    fun boxBlur(src: FloatArray, w: Int, h: Int, radius: Int): FloatArray {
        if (radius <= 0) return src.copyOf()
        val tmp = FloatArray(src.size)
        val out = FloatArray(src.size)
        val norm = 1f / (2 * radius + 1)
        for (y in 0 until h) {
            val row = y * w
            var acc = 0f
            for (k in -radius..radius) acc += src[row + k.coerceIn(0, w - 1)]
            for (x in 0 until w) {
                tmp[row + x] = acc * norm
                acc += src[row + min(x + radius + 1, w - 1)] - src[row + max(x - radius, 0)]
            }
        }
        for (x in 0 until w) {
            var acc = 0f
            for (k in -radius..radius) acc += tmp[k.coerceIn(0, h - 1) * w + x]
            for (y in 0 until h) {
                out[y * w + x] = acc * norm
                acc += tmp[min(y + radius + 1, h - 1) * w + x] - tmp[max(y - radius, 0) * w + x]
            }
        }
        return out
    }

    private fun channel(pixels: IntArray, shift: Int) = FloatArray(pixels.size) { ((pixels[it] shr shift) and 0xFF) / 255f }

    /** Edge-preserving noise reduction: blends toward a local mean, less so where the local difference is large. */
    fun denoise(pixels: IntArray, w: Int, h: Int, amount: Float): IntArray {
        val radius = if (amount > 0.6f) 2 else 1
        val r = channel(pixels, 16); val g = channel(pixels, 8); val b = channel(pixels, 0)
        val br = boxBlur(r, w, h, radius); val bg = boxBlur(g, w, h, radius); val bb = boxBlur(b, w, h, radius)
        val out = IntArray(pixels.size)
        val k = 40f
        for (i in pixels.indices) {
            val diff = (kotlin.math.abs(r[i] - br[i]) + kotlin.math.abs(g[i] - bg[i]) + kotlin.math.abs(b[i] - bb[i])) / 3f
            val wgt = amount * exp(-diff * k)
            out[i] = pack(pixels[i] ushr 24, r[i] + (br[i] - r[i]) * wgt, g[i] + (bg[i] - g[i]) * wgt, b[i] + (bb[i] - b[i]) * wgt)
        }
        return out
    }

    /** Local contrast on a large radius, weighted toward midtones. */
    fun applyClarity(pixels: IntArray, w: Int, h: Int, amount: Float) {
        val lum = luminance(pixels)
        val radius = max(2, min(w, h) / 60)
        val blur = boxBlur(boxBlur(lum, w, h, radius), w, h, radius)
        for (i in pixels.indices) {
            val l = lum[i]
            val mid = 1f - (2f * l - 1f) * (2f * l - 1f)
            val d = (l - blur[i]) * amount * 1.2f * mid
            pixels[i] = addLum(pixels[i], d)
        }
    }

    /** Unsharp mask, radius 1. */
    fun applySharpen(pixels: IntArray, w: Int, h: Int, amount: Float) {
        val lum = luminance(pixels)
        val blur = boxBlur(lum, w, h, 1)
        for (i in pixels.indices) pixels[i] = addLum(pixels[i], (lum[i] - blur[i]) * amount * 2.0f)
    }

    fun applyFinishing(pixels: IntArray, w: Int, h: Int, params: EditParams, seed: Int) {
        for (y in 0 until h) {
            val ny = (y + 0.5f) / h * 2f - 1f
            for (x in 0 until w) {
                val nx = (x + 0.5f) / w * 2f - 1f
                val i = y * w + x
                val c = pixels[i]
                val v = ColorPipeline.vignetteFactor(params.vignette, nx, ny)
                val n = if (params.grain > 0f) ColorPipeline.grainNoise(x, y, seed) * params.grain * 0.18f else 0f
                val r = ((c shr 16) and 0xFF) / 255f * v + n
                val g = ((c shr 8) and 0xFF) / 255f * v + n
                val b = (c and 0xFF) / 255f * v + n
                pixels[i] = pack(c ushr 24, r, g, b)
            }
        }
    }

    private fun addLum(c: Int, d: Float): Int = pack(
        c ushr 24,
        ((c shr 16) and 0xFF) / 255f + d,
        ((c shr 8) and 0xFF) / 255f + d,
        (c and 0xFF) / 255f + d,
    )
}
