package com.fx3studio.domain.background

import com.fx3studio.domain.imaging.CpuImageProcessor
import com.fx3studio.domain.portrait.Mask
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt

data class CompositeParams(
    /** Guided-filter refinement of the segmentation matte (hair / fine edges). 0 = raw matte. */
    val edgeRefinement: Float = 1f,
    /** Matte contrast: 0 = soft, 1 = hard edges. */
    val edgeHardness: Float = 0.45f,
    /** Removes the old background's colour from semi-transparent edge pixels. */
    val colorDecontamination: Float = 1f,
    /** Moves subject colour temperature / brightness toward the new background (0..1). */
    val lightingMatch: Float = 0.5f,
    /** Ground contact + cast shadow opacity (0..1). */
    val shadowOpacity: Float = 0.45f,
    /** Horizontal shadow offset as a fraction of subject height (-1..1, light from the opposite side). */
    val shadowDirection: Float = 0.15f,
    /** Background light wrapping around subject edges (0..1). */
    val lightWrap: Float = 0.3f,
)

/** Image planes as 0..1 floats for the compositing maths. */
private class Planes(val w: Int, val h: Int, val r: FloatArray, val g: FloatArray, val b: FloatArray) {
    companion object {
        fun of(px: IntArray, w: Int, h: Int) = Planes(w, h,
            FloatArray(px.size) { (px[it] shr 16 and 0xFF) / 255f },
            FloatArray(px.size) { (px[it] shr 8 and 0xFF) / 255f },
            FloatArray(px.size) { (px[it] and 0xFF) / 255f })
    }
    fun blur(radius: Int) = Planes(w, h, CpuImageProcessor.boxBlur(r, w, h, radius), CpuImageProcessor.boxBlur(g, w, h, radius), CpuImageProcessor.boxBlur(b, w, h, radius))
    fun luma() = FloatArray(r.size) { 0.2126f * r[it] + 0.7152f * g[it] + 0.0722f * b[it] }
}

/**
 * Real foreground/background compositing (no UI simulation):
 *  1. guided-filter matte refinement using the photo as guide (He et al. 2010) → hair & edge detail,
 *  2. colour decontamination of edge pixels against an estimate of the ORIGINAL background,
 *  3. lighting/colour matching of the subject to the new background,
 *  4. contact + cast shadow generated from the matte,
 *  5. light wrap, 6. alpha blending. The input arrays are never modified.
 */
object BackgroundCompositor {

    /** Guided filter: output matte follows edges of the guide image [guide] (luminance 0..1). */
    fun guidedFilter(p: FloatArray, guide: FloatArray, w: Int, h: Int, radius: Int, eps: Float): FloatArray {
        fun mean(a: FloatArray) = CpuImageProcessor.boxBlur(a, w, h, radius)
        val meanI = mean(guide); val meanP = mean(p)
        val corrI = mean(FloatArray(guide.size) { guide[it] * guide[it] })
        val corrIp = mean(FloatArray(guide.size) { guide[it] * p[it] })
        val a = FloatArray(guide.size); val b = FloatArray(guide.size)
        for (i in guide.indices) {
            val varI = corrI[i] - meanI[i] * meanI[i]
            val covIp = corrIp[i] - meanI[i] * meanP[i]
            a[i] = covIp / (varI + eps); b[i] = meanP[i] - a[i] * meanI[i]
        }
        val ma = mean(a); val mb = mean(b)
        return FloatArray(guide.size) { (ma[it] * guide[it] + mb[it]).coerceIn(0f, 1f) }
    }

    fun refineMatte(raw: Mask, px: IntArray, params: CompositeParams): Mask {
        val w = raw.width; val h = raw.height
        var alpha = raw.data.copyOf()
        if (params.edgeRefinement > 0f) {
            val guide = Planes.of(px, w, h).luma()
            val radius = max(2, min(w, h) / 160)
            val refined = guidedFilter(alpha, guide, w, h, radius, 1e-3f)
            alpha = FloatArray(alpha.size) { alpha[it] + (refined[it] - alpha[it]) * params.edgeRefinement }
        }
        // Contrast curve around 0.5; hardness 0 keeps the soft matte.
        val k = params.edgeHardness.coerceIn(0f, 1f) * 0.45f
        if (k > 0f) for (i in alpha.indices) alpha[i] = smoothstep(k, 1f - k, alpha[i])
        return Mask(w, h, alpha)
    }

    fun smoothstep(e0: Float, e1: Float, x: Float): Float { val t = ((x - e0) / (e1 - e0)).coerceIn(0f, 1f); return t * t * (3 - 2 * t) }

    /** Mean colour of pixels where weight is high (weights 0..1). */
    private fun weightedMean(p: Planes, weight: FloatArray, threshold: Float): FloatArray {
        var sr = 0.0; var sg = 0.0; var sb = 0.0; var n = 0.0
        for (i in weight.indices) if (weight[i] >= threshold) { sr += p.r[i]; sg += p.g[i]; sb += p.b[i]; n += 1.0 }
        if (n == 0.0) return floatArrayOf(0.5f, 0.5f, 0.5f)
        return floatArrayOf((sr / n).toFloat(), (sg / n).toFloat(), (sb / n).toFloat())
    }

    /** Per-channel gains that move the subject toward the background's colour cast and brightness. */
    fun lightingGains(subjectMean: FloatArray, backgroundMean: FloatArray, strength: Float): FloatArray {
        if (strength <= 0f) return floatArrayOf(1f, 1f, 1f)
        fun lum(c: FloatArray) = (0.2126f * c[0] + 0.7152f * c[1] + 0.0722f * c[2]).coerceAtLeast(1e-3f)
        val sl = lum(subjectMean); val bl = lum(backgroundMean)
        val brightness = (bl / 0.5f).pow(0.18f * strength).coerceIn(0.85f, 1.15f)
        return FloatArray(3) { c ->
            val bgTint = backgroundMean[c] / bl; val subjTint = subjectMean[c] / sl
            ((bgTint / subjTint.coerceAtLeast(1e-3f)).pow(0.35f * strength) * brightness).coerceIn(0.8f, 1.25f)
        }
    }

    /**
     * Soft shadow from the matte: a contact shadow at the subject's base plus a cast shadow sheared toward
     * [CompositeParams.shadowDirection] and squashed onto the floor. Returns darkening 0..1 per pixel.
     */
    fun shadowMap(alpha: FloatArray, w: Int, h: Int, params: CompositeParams): FloatArray {
        val out = FloatArray(alpha.size)
        if (params.shadowOpacity <= 0f) return out
        var top = h; var bottom = -1
        for (y in 0 until h) for (x in 0 until w) if (alpha[y * w + x] > 0.5f) { if (y < top) top = y; if (y > bottom) bottom = y }
        if (bottom < 0) return out
        val subjectH = (bottom - top + 1).coerceAtLeast(1)
        // Cast shadow: project subject rows onto the floor behind the subject's base (squash 0.25, shear by direction).
        val cast = FloatArray(alpha.size)
        val squash = 0.25f
        for (y in top..bottom) {
            val rel = (bottom - y).toFloat() / subjectH // 0 at feet, 1 at head
            val ty = (bottom - rel * subjectH * squash).roundToInt().coerceIn(0, h - 1)
            val dx = (params.shadowDirection * rel * subjectH).roundToInt()
            val fade = 1f - rel * 0.6f
            for (x in 0 until w) {
                val a = alpha[y * w + x]; if (a <= 0.02f) continue
                val tx = x + dx; if (tx !in 0 until w) continue
                val i = ty * w + tx
                cast[i] = max(cast[i], a * fade)
            }
        }
        val castBlur = CpuImageProcessor.boxBlur(CpuImageProcessor.boxBlur(cast, w, h, max(3, subjectH / 25)), w, h, max(3, subjectH / 25))
        // Contact shadow: tight, dark, right at the base.
        val contact = FloatArray(alpha.size)
        val band = max(2, subjectH / 40)
        for (y in max(0, bottom - band)..min(h - 1, bottom + band)) for (x in 0 until w) {
            val a = alpha[min(bottom, y) * w + x]; if (a > 0.3f) contact[y * w + x] = 1f
        }
        val contactBlur = CpuImageProcessor.boxBlur(contact, w, h, max(2, subjectH / 60))
        for (i in out.indices) out[i] = (max(castBlur[i] * 0.7f, contactBlur[i]) * params.shadowOpacity).coerceIn(0f, 0.9f)
        return out
    }

    /**
     * Composites [fgPx] (the photo) over [bgPx] (same size) using the person [rawMask].
     * @return new ARGB pixels; inputs untouched.
     */
    fun compose(fgPx: IntArray, bgPx: IntArray, w: Int, h: Int, rawMask: Mask, params: CompositeParams = CompositeParams()): IntArray {
        require(fgPx.size == w * h && bgPx.size == w * h && rawMask.data.size == w * h) { "size mismatch" }
        val matte = refineMatte(rawMask, fgPx, params).data
        val fg = Planes.of(fgPx, w, h); val bg = Planes.of(bgPx, w, h)
        val big = max(4, min(w, h) / 40)

        // Estimate of the ORIGINAL background behind edge pixels (normalised convolution of non-subject pixels).
        val inv = FloatArray(matte.size) { 1f - matte[it] }
        val invBlur = CpuImageProcessor.boxBlur(inv, w, h, big)
        val oldBg = Planes(w, h,
            CpuImageProcessor.boxBlur(FloatArray(matte.size) { fg.r[it] * inv[it] }, w, h, big),
            CpuImageProcessor.boxBlur(FloatArray(matte.size) { fg.g[it] * inv[it] }, w, h, big),
            CpuImageProcessor.boxBlur(FloatArray(matte.size) { fg.b[it] * inv[it] }, w, h, big))
        for (i in matte.indices) { val d = invBlur[i].coerceAtLeast(1e-3f); oldBg.r[i] /= d; oldBg.g[i] /= d; oldBg.b[i] /= d }

        val gains = lightingGains(weightedMean(fg, matte, 0.9f), weightedMean(bg, inv, 0.5f), params.lightingMatch)
        val shadow = shadowMap(matte, w, h, params)
        val bgBlur = if (params.lightWrap > 0f) bg.blur(max(3, min(w, h) / 50)) else bg
        val out = IntArray(fgPx.size)
        for (i in out.indices) {
            val a = matte[i]
            var fr = fg.r[i]; var fgc = fg.g[i]; var fb = fg.b[i]
            if (params.colorDecontamination > 0f && a > 0.02f && a < 0.98f) {
                val aa = a.coerceAtLeast(0.15f)
                val er = ((fr - (1 - aa) * oldBg.r[i]) / aa).coerceIn(0f, 1f)
                val eg = ((fgc - (1 - aa) * oldBg.g[i]) / aa).coerceIn(0f, 1f)
                val eb = ((fb - (1 - aa) * oldBg.b[i]) / aa).coerceIn(0f, 1f)
                val k = params.colorDecontamination
                fr += (er - fr) * k; fgc += (eg - fgc) * k; fb += (eb - fb) * k
            }
            fr *= gains[0]; fgc *= gains[1]; fb *= gains[2]
            if (params.lightWrap > 0f) {
                val edge = (4f * a * (1f - a)) * params.lightWrap * 0.6f
                fr += (bgBlur.r[i] - fr) * edge; fgc += (bgBlur.g[i] - fgc) * edge; fb += (bgBlur.b[i] - fb) * edge
            }
            val s = 1f - shadow[i] * (1f - a)
            val br = bg.r[i] * s; val bgg = bg.g[i] * s; val bb = bg.b[i] * s
            out[i] = CpuImageProcessor.pack(255, fr * a + br * (1 - a), fgc * a + bgg * (1 - a), fb * a + bb * (1 - a))
        }
        return out
    }

    /** Scales/crops a background to cover w×h (centre crop), nearest-neighbour-free bilinear sampling. */
    fun cover(bgPx: IntArray, bw: Int, bh: Int, w: Int, h: Int): IntArray {
        val s = max(w.toFloat() / bw, h.toFloat() / bh)
        val ox = (bw * s - w) / 2f; val oy = (bh * s - h) / 2f
        val out = IntArray(w * h)
        for (y in 0 until h) {
            val sy = ((y + oy) / s - 0.5f).coerceIn(0f, bh - 1f); val y0 = sy.toInt(); val y1 = min(bh - 1, y0 + 1); val ty = sy - y0
            for (x in 0 until w) {
                val sx = ((x + ox) / s - 0.5f).coerceIn(0f, bw - 1f); val x0 = sx.toInt(); val x1 = min(bw - 1, x0 + 1); val tx = sx - x0
                fun ch(c: Int, sh: Int) = (c shr sh) and 0xFF
                fun lerp2(sh: Int): Float {
                    val a = ch(bgPx[y0 * bw + x0], sh) * (1 - tx) + ch(bgPx[y0 * bw + x1], sh) * tx
                    val b = ch(bgPx[y1 * bw + x0], sh) * (1 - tx) + ch(bgPx[y1 * bw + x1], sh) * tx
                    return (a * (1 - ty) + b * ty) / 255f
                }
                out[y * w + x] = CpuImageProcessor.pack(255, lerp2(16), lerp2(8), lerp2(0))
            }
        }
        return out
    }
}
