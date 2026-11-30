package com.fx3studio.domain.imaging

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sqrt

/**
 * Reference implementation of the per-pixel colour pipeline. The GLSL shader in :core-imaging mirrors these
 * formulas exactly so that GPU previews and CPU exports agree. All values are in display-referred 0..1 RGB.
 *
 * Order: white balance -> exposure -> highlights/shadows -> contrast -> curves (user, then look) ->
 * saturation/vibrance -> HSL -> split toning -> fade -> monochrome.
 */
class ColorPipeline(val params: EditParams) {
    val exposureGain: Float = 2f.pow(params.exposure / 2.2f)
    val rGain: Float = 1f + 0.18f * params.temperature + 0.06f * params.tint
    val gGain: Float = 1f - 0.16f * params.tint
    val bGain: Float = 1f - 0.18f * params.temperature + 0.06f * params.tint

    /** Combined per-channel LUT: channel(master(x)) then lookChannel(lookMaster(..)). 256 entries each. */
    val lutR: FloatArray
    val lutG: FloatArray
    val lutB: FloatArray
    val curvesActive: Boolean

    /** 360-entry tables (per degree of hue) for HSL band adjustments. */
    val hueShift = FloatArray(360)
    val satScale = FloatArray(360)
    val lumShift = FloatArray(360)
    val hslActive: Boolean = !params.hsl.isIdentity

    val shadowTint: FloatArray = hueToRgb(params.splitShadowHue)
    val highlightTint: FloatArray = hueToRgb(params.splitHighlightHue)

    init {
        val c = params.curves
        val l = params.lookCurves
        curvesActive = !c.isIdentity || !l.isIdentity
        val m = c.master.toLut(); val r = c.red.toLut(); val g = c.green.toLut(); val b = c.blue.toLut()
        val lm = l.master.toLut(); val lr = l.red.toLut(); val lg = l.green.toLut(); val lb = l.blue.toLut()
        fun sample(lut: FloatArray, v: Float): Float {
            val f = v.coerceIn(0f, 1f) * 255f
            val i = f.toInt().coerceAtMost(254)
            val t = f - i
            return lut[i] * (1 - t) + lut[i + 1] * t
        }
        lutR = FloatArray(256) { i -> sample(lr, sample(lm, sample(r, m[i]))) }
        lutG = FloatArray(256) { i -> sample(lg, sample(lm, sample(g, m[i]))) }
        lutB = FloatArray(256) { i -> sample(lb, sample(lm, sample(b, m[i]))) }

        val centers = HslAdjustments.BAND_CENTERS
        for (deg in 0 until 360) {
            // Partition of unity between the two neighbouring band centres (circular).
            var i = centers.indexOfLast { it <= deg }
            if (i < 0) i = centers.size - 1
            val j = (i + 1) % centers.size
            val c0 = centers[i]
            var c1 = centers[j]; if (c1 <= c0) c1 += 360f
            var d = deg.toFloat(); if (d < c0) d += 360f
            val t = ((d - c0) / (c1 - c0)).coerceIn(0f, 1f)
            val h = params.hsl
            hueShift[deg] = (h.hue[i] * (1 - t) + h.hue[j] * t) * 30f
            satScale[deg] = 1f + (h.saturation[i] * (1 - t) + h.saturation[j] * t)
            lumShift[deg] = (h.luminance[i] * (1 - t) + h.luminance[j] * t) * 0.25f
        }
    }

    /** Applies the colour pipeline in place to [rgb] (size 3). */
    fun apply(rgb: FloatArray) {
        val p = params
        var r = rgb[0] * rGain * exposureGain
        var g = rgb[1] * gGain * exposureGain
        var b = rgb[2] * bGain * exposureGain

        // Highlights / shadows: luminance-weighted lift or recovery.
        if (p.highlights != 0f || p.shadows != 0f) {
            val lum = luma(r, g, b).coerceIn(0f, 1f)
            val sw = (1f - lum) * (1f - lum)
            val hw = lum * lum
            val d = 0.35f * (p.shadows * sw + p.highlights * hw)
            r += d; g += d; b += d
        }
        // Contrast around mid-grey.
        if (p.contrast != 0f) {
            val k = 1f + p.contrast
            r = (r - 0.5f) * k + 0.5f; g = (g - 0.5f) * k + 0.5f; b = (b - 0.5f) * k + 0.5f
        }
        r = r.coerceIn(0f, 1f); g = g.coerceIn(0f, 1f); b = b.coerceIn(0f, 1f)
        if (curvesActive) { r = lut(lutR, r); g = lut(lutG, g); b = lut(lutB, b) }

        if (p.saturation != 0f || p.vibrance != 0f) {
            val lum = luma(r, g, b)
            val curSat = max(r, max(g, b)) - min(r, min(g, b))
            val f = (1f + p.saturation) * (1f + p.vibrance * (1f - curSat))
            r = lum + (r - lum) * f; g = lum + (g - lum) * f; b = lum + (b - lum) * f
            r = r.coerceIn(0f, 1f); g = g.coerceIn(0f, 1f); b = b.coerceIn(0f, 1f)
        }
        if (hslActive) {
            val hsl = rgbToHsl(r, g, b)
            if (hsl[1] > 1e-4f) {
                val deg = ((hsl[0] * 360f).toInt() % 360 + 360) % 360
                var h = hsl[0] + hueShift[deg] / 360f
                h -= kotlin.math.floor(h)
                val s = (hsl[1] * satScale[deg]).coerceIn(0f, 1f)
                // Luminance shift weighted by saturation so greys stay untouched.
                val l = (hsl[2] + lumShift[deg] * hsl[1]).coerceIn(0f, 1f)
                val out = hslToRgb(h, s, l)
                r = out[0]; g = out[1]; b = out[2]
            }
        }
        if (p.splitShadowAmount > 0f || p.splitHighlightAmount > 0f) {
            val lum = luma(r, g, b).coerceIn(0f, 1f)
            val sw = (1f - lum) * (1f - lum) * p.splitShadowAmount * 0.5f
            val hw = lum * lum * p.splitHighlightAmount * 0.5f
            r += (shadowTint[0] - 0.5f) * sw + (highlightTint[0] - 0.5f) * hw
            g += (shadowTint[1] - 0.5f) * sw + (highlightTint[1] - 0.5f) * hw
            b += (shadowTint[2] - 0.5f) * sw + (highlightTint[2] - 0.5f) * hw
        }
        if (p.fade > 0f) {
            val f = p.fade * 0.15f
            r = f + r * (1f - f); g = f + g * (1f - f); b = f + b * (1f - f)
        }
        if (p.monochrome) {
            val lum = r * 0.30f + g * 0.59f + b * 0.11f
            r = lum; g = lum; b = lum
        }
        rgb[0] = r.coerceIn(0f, 1f); rgb[1] = g.coerceIn(0f, 1f); rgb[2] = b.coerceIn(0f, 1f)
    }

    companion object {
        fun luma(r: Float, g: Float, b: Float) = 0.2126f * r + 0.7152f * g + 0.0722f * b

        fun lut(t: FloatArray, v: Float): Float {
            val f = v * 255f
            val i = f.toInt().coerceIn(0, 254)
            val k = f - i
            return t[i] * (1 - k) + t[i + 1] * k
        }

        fun hueToRgb(deg: Float): FloatArray = hslToRgb(((deg % 360f) + 360f) % 360f / 360f, 1f, 0.5f)

        fun rgbToHsl(r: Float, g: Float, b: Float): FloatArray {
            val mx = max(r, max(g, b)); val mn = min(r, min(g, b))
            val l = (mx + mn) / 2f
            if (mx - mn < 1e-6f) return floatArrayOf(0f, 0f, l)
            val d = mx - mn
            val s = if (l > 0.5f) d / (2f - mx - mn) else d / (mx + mn)
            val h = when (mx) {
                r -> ((g - b) / d + (if (g < b) 6f else 0f))
                g -> ((b - r) / d + 2f)
                else -> ((r - g) / d + 4f)
            } / 6f
            return floatArrayOf(h, s, l)
        }

        fun hslToRgb(h: Float, s: Float, l: Float): FloatArray {
            if (s <= 0f) return floatArrayOf(l, l, l)
            val q = if (l < 0.5f) l * (1 + s) else l + s - l * s
            val p = 2 * l - q
            fun hue(t0: Float): Float {
                var t = t0
                if (t < 0) t += 1f
                if (t > 1) t -= 1f
                return when {
                    t < 1f / 6f -> p + (q - p) * 6f * t
                    t < 0.5f -> q
                    t < 2f / 3f -> p + (q - p) * (2f / 3f - t) * 6f
                    else -> p
                }
            }
            return floatArrayOf(hue(h + 1f / 3f), hue(h), hue(h - 1f / 3f))
        }

        /** Smoothstep shared with the shader. */
        fun smoothstep(e0: Float, e1: Float, x: Float): Float {
            val t = ((x - e0) / (e1 - e0)).coerceIn(0f, 1f)
            return t * t * (3 - 2 * t)
        }

        /** Vignette multiplier for a pixel at normalised position (nx, ny in -1..1). */
        fun vignetteFactor(amount: Float, nx: Float, ny: Float): Float {
            if (amount == 0f) return 1f
            val d = sqrt(nx * nx + ny * ny) / 1.41421356f
            return 1f + amount * 0.8f * smoothstep(0.35f, 1.0f, d)
        }

        /** Deterministic hash noise in -0.5..0.5 (same integer hash as the shader uses). */
        fun grainNoise(x: Int, y: Int, seed: Int): Float {
            var h = x * 374761393 + y * 668265263 + seed * 982451653
            h = (h xor (h ushr 13)) * 1274126177
            h = h xor (h ushr 16)
            return (h and 0xFFFF) / 65535f - 0.5f
        }

        fun isClose(a: Float, b: Float, eps: Float = 1e-3f) = abs(a - b) <= eps
    }
}
