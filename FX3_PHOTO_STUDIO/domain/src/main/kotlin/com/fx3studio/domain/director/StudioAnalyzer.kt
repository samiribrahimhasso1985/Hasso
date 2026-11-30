package com.fx3studio.domain.director

import com.fx3studio.domain.analysis.AutoCorrection
import com.fx3studio.domain.analysis.Histogram
import com.fx3studio.domain.analysis.QualityAnalyzer
import com.fx3studio.domain.imaging.CpuImageProcessor
import com.fx3studio.domain.imaging.EditParams
import com.fx3studio.domain.imaging.GeometryParams
import com.fx3studio.domain.imaging.NormRect
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

enum class Severity { OK, INFO, WARN, PROBLEM }
enum class FindingCategory { SHARPNESS, MOTION_BLUR, EXPOSURE, HIGHLIGHTS, SHADOWS, WHITE_BALANCE, COMPOSITION, BACKGROUND, FACE_POSITION, EYES, LIGHTING, NOISE }

/** One measurable observation. [metric] is the raw value the decision was based on (for transparency). */
data class Finding(val category: FindingCategory, val severity: Severity, val key: String, val metric: Double, val detail: String)

/** Face geometry in image pixel coordinates (from ML Kit or tests). */
data class FaceGeometry(
    val left: Float, val top: Float, val right: Float, val bottom: Float,
    val leftEye: Pair<Float, Float>? = null, val rightEye: Pair<Float, Float>? = null,
    val leftEyeOpen: Float? = null, val rightEyeOpen: Float? = null,
    val rollDeg: Float = 0f, val yawDeg: Float = 0f,
) {
    val width get() = right - left
    val height get() = bottom - top
    val cx get() = (left + right) / 2
    val cy get() = (top + bottom) / 2
    val eyeLineY: Float get() = if (leftEye != null && rightEye != null) (leftEye.second + rightEye.second) / 2 else top + height * 0.4f
}

data class LightingReport(val keySide: String, val ratioStops: Double, val catchlights: Boolean?, val skinWarmth: Double)

data class CompositionReport(val eyeLineThird: Double, val horizontalOffset: Double, val headroom: Double, val tiltDeg: Double?, val suggestedCrop: NormRect?)

data class AnalysisReport(val findings: List<Finding>, val lighting: LightingReport?, val composition: CompositionReport, val quality: Int) {
    fun problems() = findings.filter { it.severity == Severity.PROBLEM || it.severity == Severity.WARN }
}

/**
 * On-device photo analysis (no cloud): every finding is derived from measurable pixel statistics and the detected
 * face geometry, with thresholds documented in code. Works on a downscaled proxy (≤ 640 px long edge).
 */
object StudioAnalyzer {

    fun analyze(px: IntArray, w: Int, h: Int, faces: List<FaceGeometry>, personMask: FloatArray? = null): AnalysisReport {
        val f = mutableListOf<Finding>()
        val lum = FloatArray(px.size) { val c = px[it]; ((c shr 16 and 0xFF) * 0.2126f + (c shr 8 and 0xFF) * 0.7152f + (c and 0xFF) * 0.0722f) }
        val hist = Histogram.of(px)
        val main = faces.maxByOrNull { it.width * it.height }

        // Sharpness (on face if available)
        val region = main?.let { intArrayOf(it.left.toInt(), it.top.toInt(), it.right.toInt(), it.bottom.toInt()) }
        val sharp = QualityAnalyzer.laplacianVariance(lum, w, h, region).toDouble()
        f += when {
            sharp < QualityAnalyzer.BLUR_THRESHOLD -> Finding(FindingCategory.SHARPNESS, Severity.PROBLEM, "sharpness_low", sharp, "Focus/sharpness too low${if (main != null) " on the face" else ""}.")
            sharp < 150 -> Finding(FindingCategory.SHARPNESS, Severity.WARN, "sharpness_soft", sharp, "Slightly soft; check focus on the eyes.")
            else -> Finding(FindingCategory.SHARPNESS, Severity.OK, "sharpness_ok", sharp, "Sharp.")
        }
        // Motion blur: strong anisotropy of gradient energy when overall detail is low.
        val (gx, gy) = gradientEnergy(lum, w, h, region)
        val aniso = max(gx, gy) / max(1e-6, min(gx, gy))
        if (aniso > 3.0 || (aniso > 2.2 && sharp < 250)) f += Finding(FindingCategory.MOTION_BLUR, Severity.PROBLEM, "motion_blur", aniso,
            "Directional blur (${if (gx < gy) "horizontal" else "vertical"} movement or camera shake). Use a faster shutter speed.")
        else f += Finding(FindingCategory.MOTION_BLUR, Severity.OK, "no_motion_blur", aniso, "No directional motion blur detected.")

        // Exposure, highlights, shadows
        val mean = hist.mean().toDouble()
        val hi = hist.luma.sliceArray(250..255).sum().toDouble() / hist.total
        val lo = hist.luma.sliceArray(0..8).sum().toDouble() / hist.total
        f += when {
            mean < 60 -> Finding(FindingCategory.EXPOSURE, Severity.PROBLEM, "underexposed", mean, "Underexposed (mean luminance ${mean.toInt()}/255).")
            mean > 195 -> Finding(FindingCategory.EXPOSURE, Severity.WARN, "overexposed", mean, "Bright exposure (mean ${mean.toInt()}/255) – fine for high-key, otherwise reduce.")
            else -> Finding(FindingCategory.EXPOSURE, Severity.OK, "exposure_ok", mean, "Balanced exposure.")
        }
        val faceClip = main?.let { clippedFraction(px, w, it) } ?: 0.0
        f += when {
            faceClip > 0.02 -> Finding(FindingCategory.HIGHLIGHTS, Severity.PROBLEM, "face_clipped", faceClip, "Highlights clipped on the face (${pct(faceClip)}). Lower key light or exposure.")
            hi > 0.02 -> Finding(FindingCategory.HIGHLIGHTS, Severity.WARN, "highlights_clipped", hi, "${pct(hi)} of the image is clipped white.")
            else -> Finding(FindingCategory.HIGHLIGHTS, Severity.OK, "highlights_ok", hi, "Highlights preserved.")
        }
        val shadowDetail = shadowDetail(lum, w, h)
        f += when {
            lo > 0.08 -> Finding(FindingCategory.SHADOWS, Severity.WARN, "shadows_crushed", lo, "${pct(lo)} of pixels are pure black; shadow detail lost.")
            shadowDetail < 1.0 && lo > 0.02 -> Finding(FindingCategory.SHADOWS, Severity.INFO, "shadows_flat", shadowDetail, "Shadows contain little texture.")
            else -> Finding(FindingCategory.SHADOWS, Severity.OK, "shadows_ok", lo, "Shadow detail preserved.")
        }
        // White balance from near-neutral pixels.
        val (rb, gm) = neutralCast(px)
        f += if (abs(rb) > 0.06 || abs(gm) > 0.05) Finding(FindingCategory.WHITE_BALANCE, Severity.WARN, "wb_cast", rb,
            "Colour cast: " + listOfNotNull(if (rb > 0.06) "warm/orange" else if (rb < -0.06) "cool/blue" else null, if (gm > 0.05) "green" else if (gm < -0.05) "magenta" else null).joinToString(" + ") + " in neutral areas.")
        else Finding(FindingCategory.WHITE_BALANCE, Severity.OK, "wb_ok", rb, "Neutral areas are neutral.")

        // Noise estimate: median absolute deviation of the high-pass in flat areas.
        val noise = noiseSigma(lum, w, h)
        if (noise > 4.0) f += Finding(FindingCategory.NOISE, if (noise > 7) Severity.WARN else Severity.INFO, "noise", noise, "Visible noise (σ≈${"%.1f".format(noise)}). Consider noise reduction.")

        // Faces & eyes
        if (faces.isEmpty()) f += Finding(FindingCategory.FACE_POSITION, Severity.INFO, "no_face", 0.0, "No face detected.")
        for ((i, face) in faces.withIndex()) {
            val tag = if (faces.size > 1) " (face ${i + 1})" else ""
            if (face.left < w * 0.01 || face.right > w * 0.99 || face.top < h * 0.005 || face.bottom > h * 0.995)
                f += Finding(FindingCategory.FACE_POSITION, Severity.PROBLEM, "face_cut", 0.0, "Face touches the frame edge$tag.")
            val open = listOfNotNull(face.leftEyeOpen, face.rightEyeOpen).minOrNull()
            if (open != null) f += if (open < 0.35) Finding(FindingCategory.EYES, Severity.PROBLEM, "eyes_closed", open.toDouble(), "Eyes closed or blinking$tag.")
            else Finding(FindingCategory.EYES, Severity.OK, "eyes_open", open.toDouble(), "Eyes open$tag.")
            if (abs(face.rollDeg) > 15) f += Finding(FindingCategory.FACE_POSITION, Severity.INFO, "head_tilt", face.rollDeg.toDouble(), "Strong head tilt (${face.rollDeg.toInt()}°)$tag.")
        }
        if (main != null && main.height < h * 0.08) f += Finding(FindingCategory.FACE_POSITION, Severity.INFO, "face_small", (main.height / h).toDouble(), "Face is small in the frame; consider a tighter crop for portraits.")

        val composition = composition(lum, w, h, main, personMask)
        if (main != null) {
            f += if (abs(composition.eyeLineThird) > 0.12) Finding(FindingCategory.COMPOSITION, Severity.INFO, "eyes_off_third", composition.eyeLineThird,
                "Eye line is ${if (composition.eyeLineThird > 0) "below" else "above"} the upper third line.")
            else Finding(FindingCategory.COMPOSITION, Severity.OK, "eyes_on_third", composition.eyeLineThird, "Eyes near the upper third.")
            if (composition.headroom < 0.02) f += Finding(FindingCategory.COMPOSITION, Severity.WARN, "headroom_tight", composition.headroom, "Very little headroom.")
            else if (composition.headroom > 0.35) f += Finding(FindingCategory.COMPOSITION, Severity.INFO, "headroom_large", composition.headroom, "A lot of empty space above the head.")
        }
        composition.tiltDeg?.let { t -> if (abs(t) > 1.2) f += Finding(FindingCategory.COMPOSITION, Severity.WARN, "horizon_tilt", t, "Horizontal lines tilted by ${"%.1f".format(t)}°.") }
        if (personMask != null) {
            val d = backgroundDistraction(lum, px, w, h, personMask)
            f += if (d > 0.18) Finding(FindingCategory.BACKGROUND, Severity.WARN, "background_busy", d, "Busy background (high edge density/colour variety) competes with the subject.")
            else Finding(FindingCategory.BACKGROUND, Severity.OK, "background_clean", d, "Background is calm.")
        }
        val lighting = main?.let { lighting(px, lum, w, h, it) }
        lighting?.let { l ->
            f += Finding(FindingCategory.LIGHTING, if (l.ratioStops > 2.5) Severity.INFO else Severity.OK, "lighting_ratio", l.ratioStops,
                "Key light from the ${l.keySide}; face lighting ratio ≈ ${"%.1f".format(l.ratioStops)} stops." + if (l.catchlights == false) " No catchlights in the eyes." else "")
        }
        val score = (100 - f.sumOf { when (it.severity) { Severity.PROBLEM -> 20; Severity.WARN -> 8; Severity.INFO -> 2; Severity.OK -> 0 }.toInt() }).coerceIn(0, 100)
        return AnalysisReport(f, lighting, composition, score)
    }

    private fun pct(v: Double) = "%.1f %%".format(v * 100)

    fun gradientEnergy(lum: FloatArray, w: Int, h: Int, region: IntArray? = null): Pair<Double, Double> {
        val x0 = region?.get(0)?.coerceIn(1, w - 2) ?: 1; val y0 = region?.get(1)?.coerceIn(1, h - 2) ?: 1
        val x1 = region?.get(2)?.coerceIn(x0 + 1, w - 1) ?: (w - 1); val y1 = region?.get(3)?.coerceIn(y0 + 1, h - 1) ?: (h - 1)
        var ex = 0.0; var ey = 0.0
        for (y in y0 until y1) for (x in x0 until x1) {
            val i = y * w + x
            val dx = (lum[i + 1] - lum[i - 1]).toDouble(); val dy = (lum[i + w] - lum[i - w]).toDouble()
            ex += dx * dx; ey += dy * dy
        }
        return ex to ey
    }

    private fun clippedFraction(px: IntArray, w: Int, face: FaceGeometry): Double {
        var n = 0; var c = 0
        for (y in face.top.toInt().coerceAtLeast(0) until face.bottom.toInt().coerceAtMost(px.size / w)) for (x in face.left.toInt().coerceAtLeast(0) until face.right.toInt().coerceAtMost(w)) {
            val p = px[y * w + x]; n++
            if ((p shr 16 and 0xFF) >= 250 && (p shr 8 and 0xFF) >= 248) c++
        }
        return if (n == 0) 0.0 else c.toDouble() / n
    }

    private fun shadowDetail(lum: FloatArray, w: Int, h: Int): Double {
        var sum = 0.0; var n = 0
        for (y in 1 until h - 1) for (x in 1 until w - 1) {
            val i = y * w + x; if (lum[i] > 40) continue
            sum += abs(lum[i] - lum[i - 1]) + abs(lum[i] - lum[i - w]); n++
        }
        return if (n == 0) 10.0 else sum / n
    }

    /** Average (R−B) and (G − (R+B)/2) over low-saturation mid-tone pixels, normalised by luminance. */
    fun neutralCast(px: IntArray): Pair<Double, Double> {
        var rb = 0.0; var gm = 0.0; var n = 0
        val step = max(1, px.size / 60_000)
        var i = 0
        while (i < px.size) {
            val c = px[i]; val r = (c shr 16 and 0xFF) / 255.0; val g = (c shr 8 and 0xFF) / 255.0; val b = (c and 0xFF) / 255.0
            val mx = max(r, max(g, b)); val mn = min(r, min(g, b)); val l = (r + g + b) / 3
            if (l in 0.25..0.85 && (mx - mn) < 0.18) { rb += (r - b) / l; gm += (g - (r + b) / 2) / l; n++ }
            i += step
        }
        return if (n < 50) 0.0 to 0.0 else rb / n to gm / n
    }

    fun noiseSigma(lum: FloatArray, w: Int, h: Int): Double {
        val blur = CpuImageProcessor.boxBlur(lum, w, h, 1)
        val res = ArrayList<Float>()
        for (y in 2 until h - 2 step 2) for (x in 2 until w - 2 step 2) {
            val i = y * w + x
            val g = abs(lum[i + 1] - lum[i - 1]) + abs(lum[i + w] - lum[i - w])
            if (g < 6f) res += abs(lum[i] - blur[i])
        }
        if (res.size < 100) return 0.0
        res.sort()
        return res[res.size / 2] * 1.4826 * 1.5
    }

    private fun composition(lum: FloatArray, w: Int, h: Int, face: FaceGeometry?, mask: FloatArray?): CompositionReport {
        val tilt = horizonTilt(lum, w, h, mask)
        if (face == null) return CompositionReport(0.0, 0.0, 0.0, tilt, null)
        val eyeThird = (face.eyeLineY / h - 1.0 / 3.0)
        val headTop = face.top - face.height * 0.25f
        val headroom = (headTop / h).toDouble()
        val hOffset = (face.cx / w - 0.5).toDouble()
        return CompositionReport(eyeThird, hOffset, headroom, tilt, PortraitCrop.suggest(w, h, face, 4f / 5f))
    }

    /**
     * Tilt (degrees) of near-horizontal background edges from the structure tensor summed over all such edges
     * (robust against pixel staircases); null when there are not enough horizontal structures.
     */
    fun horizonTilt(lumIn: FloatArray, w: Int, h: Int, mask: FloatArray?): Double? {
        val lum = CpuImageProcessor.boxBlur(CpuImageProcessor.boxBlur(lumIn, w, h, 2), w, h, 2)
        var sxx = 0.0; var syy = 0.0; var sxy = 0.0; var weight = 0.0
        for (y in 2 until h - 2) for (x in 2 until w - 2) {
            val i = y * w + x
            if (mask != null && mask[i] > 0.3f) continue
            val gx = (lum[i + 1] - lum[i - 1]).toDouble(); val gy = (lum[i + w] - lum[i - w]).toDouble()
            val mag = sqrt(gx * gx + gy * gy)
            if (mag < 4 || abs(gx) > abs(gy) * 0.7) continue // keep edges within ~35° of horizontal
            sxx += gx * gx; syy += gy * gy; sxy += gx * gy; weight += mag
        }
        if (weight < w * 15.0) return null
        val phi = Math.toDegrees(0.5 * atan2(2 * sxy, sxx - syy))
        val tilt = if (phi < 0) phi + 90 else phi - 90
        return if (abs(tilt) <= 10) tilt else null
    }

    private fun backgroundDistraction(lum: FloatArray, px: IntArray, w: Int, h: Int, mask: FloatArray): Double {
        var edges = 0; var n = 0
        var sumH = 0.0; var sumH2 = 0.0
        for (y in 1 until h - 1) for (x in 1 until w - 1) {
            val i = y * w + x; if (mask[i] > 0.3f) continue
            n++
            if (abs(lum[i + 1] - lum[i - 1]) + abs(lum[i + w] - lum[i - w]) > 40) edges++
            val c = px[i]; val r = c shr 16 and 0xFF; val g = c shr 8 and 0xFF; val b = c and 0xFF
            val sat = (max(r, max(g, b)) - min(r, min(g, b))) / 255.0
            sumH += sat; sumH2 += sat * sat
        }
        if (n == 0) return 0.0
        val satVar = sumH2 / n - (sumH / n) * (sumH / n)
        return edges.toDouble() / n + satVar * 2
    }

    private fun lighting(px: IntArray, lum: FloatArray, w: Int, h: Int, face: FaceGeometry): LightingReport {
        var l = 0.0; var r = 0.0; var nl = 0; var nr = 0; var sumR = 0.0; var sumB = 0.0
        val x0 = face.left.toInt().coerceAtLeast(0); val x1 = face.right.toInt().coerceAtMost(w); val mid = face.cx.toInt()
        val y0 = (face.top + face.height * 0.25f).toInt().coerceAtLeast(0); val y1 = (face.bottom - face.height * 0.1f).toInt().coerceAtMost(h)
        for (y in y0 until y1) for (x in x0 until x1) {
            val v = lum[y * w + x].toDouble(); if (x < mid) { l += v; nl++ } else { r += v; nr++ }
            val c = px[y * w + x]; sumR += c shr 16 and 0xFF; sumB += c and 0xFF
        }
        val ml = l / max(1, nl); val mr = r / max(1, nr)
        val stops = abs(ln(max(ml, 1.0) / max(mr, 1.0)) / ln(2.0))
        val side = if (stops < 0.25) "front" else if (ml > mr) "left" else "right"
        val catch = if (face.leftEye != null && face.rightEye != null) {
            val rad = max(2, (face.width * 0.05f).toInt())
            listOf(face.leftEye, face.rightEye).any { (ex, ey) ->
                var found = false
                for (y in (ey - rad).toInt()..(ey + rad).toInt()) for (x in (ex - rad).toInt()..(ex + rad).toInt())
                    if (x in 0 until w && y in 0 until h && lum[y * w + x] > 225) found = true
                found
            }
        } else null
        return LightingReport(side, stops, catch, (sumR - sumB) / max(1.0, sumR + sumB))
    }
}

object PortraitCrop {
    /** Crop that places the eye line on the upper third with the face horizontally centred, for [aspect] = w/h. */
    fun suggest(w: Int, h: Int, face: FaceGeometry, aspect: Float): NormRect? {
        val cropH = min(h.toFloat(), min(w / aspect, face.height * 4.2f).let { max(it, face.height * 2.2f) })
        val cropW = cropH * aspect
        if (cropW > w) return null
        val top = (face.eyeLineY - cropH / 3f).coerceIn(0f, h - cropH)
        val left = (face.cx - cropW / 2f).coerceIn(0f, w - cropW)
        return NormRect(left / w, top / h, (left + cropW) / w, (top + cropH) / h)
    }
}

/** Builds the "final photo preparation" plan: concrete, reversible edit proposals from an analysis. */
object FinalPreparation {
    data class Step(val key: String, val title: String, val params: (EditParams) -> EditParams)

    fun plan(report: AnalysisReport, px: IntArray): List<Step> {
        val steps = mutableListOf<Step>()
        val keys = report.findings.map { it.key }.toSet()
        if ("wb_cast" in keys || "underexposed" in keys || "overexposed" in keys) {
            val auto = AutoCorrection.suggest(px, 0.8f)
            steps += Step("auto_color", "Correct exposure and white balance") { p -> p.copy(exposure = p.exposure + auto.exposure, temperature = p.temperature + auto.temperature, tint = p.tint + auto.tint, curves = auto.curves) }
        }
        if ("highlights_clipped" in keys || "face_clipped" in keys) steps += Step("recover_highlights", "Recover highlights") { p -> p.copy(highlights = (p.highlights - 0.4f).coerceAtLeast(-1f)) }
        if ("shadows_crushed" in keys) steps += Step("lift_shadows", "Lift shadows") { p -> p.copy(shadows = (p.shadows + 0.35f).coerceAtMost(1f)) }
        report.composition.tiltDeg?.let { t -> if (abs(t) > 1.2) steps += Step("straighten", "Straighten by ${"%.1f".format(-t)}°") { p -> p.copy(geometry = p.geometry.copy(rotation = (-t).toFloat())) } }
        report.composition.suggestedCrop?.let { c -> if ("eyes_off_third" in keys || "headroom_large" in keys || "face_small" in keys)
            steps += Step("crop", "Portrait crop 4:5 (eyes on upper third)") { p -> p.copy(geometry = (p.geometry.takeIf { true } ?: GeometryParams()).copy(crop = c)) } }
        if ("noise" in keys) steps += Step("denoise", "Noise reduction") { p -> p.copy(noiseReduction = max(p.noiseReduction, 0.4f)) }
        steps += Step("output_sharpen", "Output sharpening") { p -> p.copy(sharpness = max(p.sharpness, 0.25f)) }
        return steps
    }
}
