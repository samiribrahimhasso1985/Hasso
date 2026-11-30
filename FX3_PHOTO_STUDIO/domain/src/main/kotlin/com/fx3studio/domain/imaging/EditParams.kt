package com.fx3studio.domain.imaging

import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlin.math.abs

@Serializable
data class CurvePoint(val x: Float, val y: Float)

/** Tone curve defined by control points in 0..1, evaluated with monotone cubic interpolation. */
@Serializable
data class ToneCurve(val points: List<CurvePoint> = IDENTITY_POINTS) {
    val isIdentity: Boolean
        get() = points.all { abs(it.x - it.y) < 1e-4f }

    fun evaluate(x: Float): Float = MonotoneCubic.evaluate(points.sortedBy { it.x }, x)

    fun toLut(size: Int = 256): FloatArray {
        val sorted = points.sortedBy { it.x }
        return FloatArray(size) { i -> MonotoneCubic.evaluate(sorted, i / (size - 1f)).coerceIn(0f, 1f) }
    }

    companion object {
        val IDENTITY_POINTS = listOf(CurvePoint(0f, 0f), CurvePoint(1f, 1f))
        val IDENTITY = ToneCurve()
        fun of(vararg xy: Pair<Float, Float>) = ToneCurve(xy.map { CurvePoint(it.first, it.second) })
    }
}

@Serializable
data class Curves(
    val master: ToneCurve = ToneCurve.IDENTITY,
    val red: ToneCurve = ToneCurve.IDENTITY,
    val green: ToneCurve = ToneCurve.IDENTITY,
    val blue: ToneCurve = ToneCurve.IDENTITY,
) {
    val isIdentity get() = master.isIdentity && red.isIdentity && green.isIdentity && blue.isIdentity
}

/** HSL adjustments for 8 hue bands: red, orange, yellow, green, aqua, blue, purple, magenta. Values -1..1. */
@Serializable
data class HslAdjustments(
    val hue: List<Float> = ZERO,
    val saturation: List<Float> = ZERO,
    val luminance: List<Float> = ZERO,
) {
    val isIdentity get() = (hue + saturation + luminance).all { abs(it) < 1e-4f }

    fun with(band: Int, h: Float? = null, s: Float? = null, l: Float? = null) = HslAdjustments(
        hue = if (h != null) hue.toMutableList().also { it[band] = h } else hue,
        saturation = if (s != null) saturation.toMutableList().also { it[band] = s } else saturation,
        luminance = if (l != null) luminance.toMutableList().also { it[band] = l } else luminance,
    )

    companion object {
        val ZERO = List(8) { 0f }
        val BAND_CENTERS = floatArrayOf(0f, 30f, 60f, 120f, 180f, 240f, 270f, 300f)
        val BAND_NAMES = listOf("red", "orange", "yellow", "green", "aqua", "blue", "purple", "magenta")
    }
}

/** Normalised crop rectangle (0..1) in the coordinate space AFTER rotation/perspective. */
@Serializable
data class NormRect(val left: Float = 0f, val top: Float = 0f, val right: Float = 1f, val bottom: Float = 1f) {
    val isFull get() = left <= 0f && top <= 0f && right >= 1f && bottom >= 1f
    val width get() = right - left
    val height get() = bottom - top

    fun sanitized(minSize: Float = 0.05f): NormRect {
        val l = left.coerceIn(0f, 1f - minSize)
        val t = top.coerceIn(0f, 1f - minSize)
        val r = right.coerceIn(l + minSize, 1f)
        val b = bottom.coerceIn(t + minSize, 1f)
        return NormRect(l, t, r, b)
    }

    /** Largest centred rect with the given aspect (w/h) inside an image of [imgW]x[imgH]. */
    companion object {
        fun centeredAspect(imgW: Int, imgH: Int, aspect: Float): NormRect {
            val imgAspect = imgW.toFloat() / imgH
            return if (aspect > imgAspect) {
                val h = imgAspect / aspect
                NormRect(0f, (1 - h) / 2, 1f, (1 + h) / 2)
            } else {
                val w = aspect / imgAspect
                NormRect((1 - w) / 2, 0f, (1 + w) / 2, 1f)
            }
        }
    }
}

@Serializable
data class GeometryParams(
    /** Free rotation (straighten), -45..45 degrees. */
    val rotation: Float = 0f,
    /** Additional 90 degree clockwise turns. */
    val quarterTurns: Int = 0,
    val flipHorizontal: Boolean = false,
    /** Keystone correction -1..1. */
    val perspectiveVertical: Float = 0f,
    val perspectiveHorizontal: Float = 0f,
    val crop: NormRect = NormRect(),
) {
    val isIdentity get() = abs(rotation) < 1e-3f && quarterTurns % 4 == 0 && !flipHorizontal &&
        abs(perspectiveVertical) < 1e-3f && abs(perspectiveHorizontal) < 1e-3f && crop.isFull
}

/**
 * Complete, non-destructive description of an edit. The original pixels are never touched; this object is
 * stored as JSON and re-applied whenever the image is rendered or exported.
 */
@Serializable
data class EditParams(
    val exposure: Float = 0f, // EV, -3..3
    val contrast: Float = 0f, // -1..1
    val highlights: Float = 0f, // -1..1
    val shadows: Float = 0f, // -1..1
    val temperature: Float = 0f, // -1..1 (cool..warm)
    val tint: Float = 0f, // -1..1 (green..magenta)
    val saturation: Float = 0f, // -1..1
    val vibrance: Float = 0f, // -1..1
    val sharpness: Float = 0f, // 0..1
    val clarity: Float = 0f, // -1..1
    val noiseReduction: Float = 0f, // 0..1
    val vignette: Float = 0f, // -1..1 (negative darkens corners)
    val grain: Float = 0f, // 0..1
    val fade: Float = 0f, // 0..1 lifts blacks
    val splitShadowHue: Float = 0f, // degrees
    val splitShadowAmount: Float = 0f, // 0..1
    val splitHighlightHue: Float = 0f,
    val splitHighlightAmount: Float = 0f,
    val monochrome: Boolean = false,
    val curves: Curves = Curves(),
    val hsl: HslAdjustments = HslAdjustments(),
    val geometry: GeometryParams = GeometryParams(),
    /** Curves contributed by a filter look; applied after [curves]. */
    val lookCurves: Curves = Curves(),
) {
    val isNeutral: Boolean get() = this.copy(geometry = GeometryParams()) == NEUTRAL && geometry.isIdentity

    /** Interpolates every tonal/colour parameter from neutral (t=0) to this (t=1). Geometry is not scaled. */
    fun scaled(t: Float): EditParams {
        val k = t.coerceIn(0f, 1.5f)
        fun s(v: Float) = v * k
        fun curve(c: ToneCurve) = if (c.isIdentity) c else ToneCurve(c.points.map { CurvePoint(it.x, it.x + (it.y - it.x) * k) })
        return EditParams(
            exposure = s(exposure), contrast = s(contrast), highlights = s(highlights), shadows = s(shadows),
            temperature = s(temperature), tint = s(tint), saturation = s(saturation), vibrance = s(vibrance),
            sharpness = s(sharpness), clarity = s(clarity), noiseReduction = s(noiseReduction), vignette = s(vignette),
            grain = s(grain), fade = s(fade),
            splitShadowHue = splitShadowHue, splitShadowAmount = s(splitShadowAmount),
            splitHighlightHue = splitHighlightHue, splitHighlightAmount = s(splitHighlightAmount),
            monochrome = monochrome && k >= 0.5f,
            curves = Curves(curve(curves.master), curve(curves.red), curve(curves.green), curve(curves.blue)),
            hsl = HslAdjustments(hsl.hue.map(::s), hsl.saturation.map(::s), hsl.luminance.map(::s)),
            geometry = geometry,
            lookCurves = lookCurves,
        )
    }

    /**
     * Applies a filter look on top of the user's adjustments. Numeric sliders add, HSL adds, curves compose
     * (filter curve after the user's curve, realised when building LUTs), split tone falls back to the filter's.
     */
    fun withLook(look: EditParams): EditParams = copy(
        exposure = exposure + look.exposure, contrast = contrast + look.contrast,
        highlights = highlights + look.highlights, shadows = shadows + look.shadows,
        temperature = temperature + look.temperature, tint = tint + look.tint,
        saturation = saturation + look.saturation, vibrance = vibrance + look.vibrance,
        sharpness = sharpness + look.sharpness, clarity = clarity + look.clarity,
        noiseReduction = noiseReduction + look.noiseReduction, vignette = vignette + look.vignette,
        grain = grain + look.grain, fade = fade + look.fade,
        splitShadowHue = if (splitShadowAmount > 0f) splitShadowHue else look.splitShadowHue,
        splitShadowAmount = splitShadowAmount + look.splitShadowAmount,
        splitHighlightHue = if (splitHighlightAmount > 0f) splitHighlightHue else look.splitHighlightHue,
        splitHighlightAmount = splitHighlightAmount + look.splitHighlightAmount,
        monochrome = monochrome || look.monochrome,
        hsl = HslAdjustments(
            hsl.hue.zip(look.hsl.hue) { a, b -> a + b },
            hsl.saturation.zip(look.hsl.saturation) { a, b -> a + b },
            hsl.luminance.zip(look.hsl.luminance) { a, b -> a + b },
        ),
        lookCurves = look.curves,
    )


    companion object {
        val NEUTRAL = EditParams()
    }
}

/** Stored per photo: user adjustments + optional filter reference with intensity. */
@Serializable
data class EditDocument(
    val params: EditParams = EditParams(),
    val filterId: String? = null,
    val filterIntensity: Float = 1f,
    val version: Int = 1,
) {
    fun toJson(): String = json.encodeToString(this)

    /** Resolves the final parameters given a filter lookup. */
    fun effective(lookup: (String) -> EditParams?): EditParams {
        val look = filterId?.let(lookup) ?: return params
        return params.withLook(look.scaled(filterIntensity))
    }

    companion object {
        val json = Json { ignoreUnknownKeys = true; encodeDefaults = false }
        fun fromJson(s: String?): EditDocument =
            if (s.isNullOrBlank()) EditDocument() else runCatching { json.decodeFromString<EditDocument>(s) }.getOrDefault(EditDocument())
    }
}

internal object MonotoneCubic {
    fun evaluate(pts: List<CurvePoint>, x: Float): Float {
        if (pts.isEmpty()) return x
        if (pts.size == 1) return pts[0].y
        if (x <= pts.first().x) return pts.first().y
        if (x >= pts.last().x) return pts.last().y
        val n = pts.size
        val dx = FloatArray(n - 1) { pts[it + 1].x - pts[it].x }
        val slope = FloatArray(n - 1) { if (dx[it] == 0f) 0f else (pts[it + 1].y - pts[it].y) / dx[it] }
        val m = FloatArray(n)
        m[0] = slope[0]; m[n - 1] = slope[n - 2]
        for (i in 1 until n - 1) m[i] = if (slope[i - 1] * slope[i] <= 0f) 0f else (slope[i - 1] + slope[i]) / 2f
        for (i in 0 until n - 1) {
            if (slope[i] == 0f) { m[i] = 0f; m[i + 1] = 0f; continue }
            val a = m[i] / slope[i]; val b = m[i + 1] / slope[i]
            val h = a * a + b * b
            if (h > 9f) { val t = 3f / kotlin.math.sqrt(h); m[i] = t * a * slope[i]; m[i + 1] = t * b * slope[i] }
        }
        var k = 0
        while (k < n - 2 && x > pts[k + 1].x) k++
        val h = dx[k]
        val t = (x - pts[k].x) / h
        val t2 = t * t; val t3 = t2 * t
        return (2 * t3 - 3 * t2 + 1) * pts[k].y + (t3 - 2 * t2 + t) * h * m[k] +
            (-2 * t3 + 3 * t2) * pts[k + 1].y + (t3 - t2) * h * m[k + 1]
    }
}
