package com.fx3studio.domain

import com.fx3studio.domain.analysis.AutoCorrection
import com.fx3studio.domain.analysis.BurstOrganizer
import com.fx3studio.domain.analysis.ExposureWarning
import com.fx3studio.domain.analysis.QualityAnalyzer
import com.fx3studio.domain.analysis.ShotCandidate
import com.fx3studio.domain.filters.FilterCatalog
import com.fx3studio.domain.filters.FilterCategory
import com.fx3studio.domain.filters.FilterPresetBundle
import com.fx3studio.domain.imaging.ColorPipeline
import com.fx3studio.domain.imaging.CpuImageProcessor
import com.fx3studio.domain.imaging.Curves
import com.fx3studio.domain.imaging.EditDocument
import com.fx3studio.domain.imaging.EditParams
import com.fx3studio.domain.imaging.HslAdjustments
import com.fx3studio.domain.imaging.ToneCurve
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

class ImagingTest {
    private fun rgb(r: Int, g: Int, b: Int) = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
    private fun r(c: Int) = c shr 16 and 0xFF
    private fun g(c: Int) = c shr 8 and 0xFF
    private fun b(c: Int) = c and 0xFF

    private fun gradient(w: Int = 64, h: Int = 48) = IntArray(w * h) { i ->
        val x = i % w; val y = i / w
        rgb(x * 255 / (w - 1), y * 255 / (h - 1), (x + y) * 255 / (w + h - 2))
    }

    @Test fun neutralParamsAreIdentity() {
        val src = gradient()
        val out = CpuImageProcessor.process(src, 64, 48, EditParams())
        assertArrayEquals(src, out)
        assertTrue(EditParams().isNeutral)
    }

    @Test fun processingDoesNotMutateInput() {
        val src = gradient()
        val copy = src.copyOf()
        CpuImageProcessor.process(src, 64, 48, EditParams(exposure = 1f, clarity = 0.5f, sharpness = 0.5f, noiseReduction = 0.5f))
        assertArrayEquals("original pixels must be preserved", copy, src)
    }

    @Test fun exposureBrightens() {
        val p = ColorPipeline(EditParams(exposure = 1f))
        val px = floatArrayOf(0.3f, 0.3f, 0.3f)
        p.apply(px)
        assertTrue(px[0] > 0.3f * 1.3f)
    }

    @Test fun temperatureWarmsAndCools() {
        val warm = floatArrayOf(0.5f, 0.5f, 0.5f).also { ColorPipeline(EditParams(temperature = 0.5f)).apply(it) }
        assertTrue(warm[0] > warm[2])
        val cool = floatArrayOf(0.5f, 0.5f, 0.5f).also { ColorPipeline(EditParams(temperature = -0.5f)).apply(it) }
        assertTrue(cool[2] > cool[0])
    }

    @Test fun saturationMinusOneIsGrey() {
        val px = floatArrayOf(0.8f, 0.2f, 0.1f).also { ColorPipeline(EditParams(saturation = -1f)).apply(it) }
        assertEquals(px[0], px[1], 1e-4f); assertEquals(px[1], px[2], 1e-4f)
    }

    @Test fun monochromeProducesGrey() {
        val out = CpuImageProcessor.process(gradient(), 64, 48, EditParams(monochrome = true))
        out.forEach { assertTrue(r(it) == g(it) && g(it) == b(it)) }
    }

    @Test fun contrastExpandsRange() {
        val dark = floatArrayOf(0.3f, 0.3f, 0.3f).also { ColorPipeline(EditParams(contrast = 0.5f)).apply(it) }
        val light = floatArrayOf(0.7f, 0.7f, 0.7f).also { ColorPipeline(EditParams(contrast = 0.5f)).apply(it) }
        assertTrue(dark[0] < 0.3f && light[0] > 0.7f)
    }

    @Test fun toneCurveIsMonotoneAndHitsEndpoints() {
        val c = ToneCurve.of(0f to 0f, 0.25f to 0.15f, 0.75f to 0.85f, 1f to 1f)
        val lut = c.toLut()
        assertEquals(0f, lut[0], 1e-4f); assertEquals(1f, lut[255], 1e-4f)
        for (i in 1 until 256) assertTrue(lut[i] >= lut[i - 1] - 1e-5f)
        assertTrue(ToneCurve.IDENTITY.isIdentity)
    }

    @Test fun hslShiftsOnlyTargetBand() {
        val hsl = HslAdjustments().with(5, s = -1f) // blue band desaturated
        val p = ColorPipeline(EditParams(hsl = hsl))
        val blue = floatArrayOf(0.1f, 0.1f, 0.9f).also(p::apply)
        val red = floatArrayOf(0.9f, 0.1f, 0.1f).also(p::apply)
        assertEquals(blue[0], blue[2], 0.02f) // blue became grey
        assertEquals(0.9f, red[0], 0.01f) // red unaffected
    }

    @Test fun vignetteDarkensCornersOnly() {
        val src = IntArray(100 * 100) { rgb(128, 128, 128) }
        val out = CpuImageProcessor.process(src, 100, 100, EditParams(vignette = -1f))
        assertTrue(r(out[0]) < 100)
        assertEquals(128, r(out[50 * 100 + 50]))
    }

    @Test fun grainIsDeterministic() {
        val src = IntArray(32 * 32) { rgb(128, 128, 128) }
        val a = CpuImageProcessor.process(src, 32, 32, EditParams(grain = 1f), seed = 7)
        val b2 = CpuImageProcessor.process(src, 32, 32, EditParams(grain = 1f), seed = 7)
        assertArrayEquals(a, b2)
        assertFalse(a.all { it == a[0] })
    }

    @Test fun noiseReductionReducesVariance() {
        val rnd = Random(3)
        val src = IntArray(64 * 64) { val v = (128 + rnd.nextInt(-12, 13)); rgb(v, v, v) }
        val out = CpuImageProcessor.process(src, 64, 64, EditParams(noiseReduction = 1f))
        fun variance(p: IntArray): Double { val m = p.map { r(it) }.average(); return p.map { (r(it) - m) * (r(it) - m) }.average() }
        assertTrue(variance(out) < variance(src) * 0.7)
    }

    @Test fun sharpenIncreasesLaplacianVariance() {
        val src = gradient(64, 64).map { val v = r(it) / 2 + (if ((it and 0x10) != 0) 30 else 0); rgb(v, v, v) }.toIntArray()
        val out = CpuImageProcessor.process(src, 64, 64, EditParams(sharpness = 1f))
        val l0 = CpuImageProcessor.luminance(src).map { it * 255 }.toFloatArray()
        val l1 = CpuImageProcessor.luminance(out).map { it * 255 }.toFloatArray()
        assertTrue(QualityAnalyzer.laplacianVariance(l1, 64, 64) > QualityAnalyzer.laplacianVariance(l0, 64, 64))
    }

    @Test fun filterIntensityScalesFromNeutral() {
        val f = FilterCatalog.find("dark_drama")!!.params
        assertEquals(EditParams().copy(geometry = f.geometry).exposure, f.scaled(0f).exposure, 0f)
        assertEquals(f.exposure / 2, f.scaled(0.5f).exposure, 1e-5f)
    }

    @Test fun everyBuiltInFilterChangesTheImage() {
        val src = gradient()
        assertTrue(FilterCatalog.builtIn.size >= 22)
        FilterCategory.entries.filter { it != FilterCategory.CUSTOM }.forEach { assertTrue(FilterCatalog.byCategory(it).isNotEmpty()) }
        for (f in FilterCatalog.builtIn) {
            val out = CpuImageProcessor.process(src, 64, 48, EditParams().withLook(f.params))
            assertFalse("${f.id} had no effect", out.contentEquals(src))
        }
    }

    @Test fun lookCurvesComposeAfterUserCurves() {
        val user = EditParams(curves = Curves(master = ToneCurve.of(0f to 0f, 1f to 0.5f)))
        val look = EditParams(curves = Curves(master = ToneCurve.of(0f to 0f, 1f to 0.5f)))
        val p = ColorPipeline(user.withLook(look))
        val px = floatArrayOf(1f, 1f, 1f).also(p::apply)
        assertEquals(0.25f, px[0], 0.01f)
    }

    @Test fun editDocumentRoundTripsJson() {
        val doc = EditDocument(EditParams(exposure = 0.4f, hsl = HslAdjustments().with(2, h = 0.3f)), "teal_orange", 0.6f)
        assertEquals(doc, EditDocument.fromJson(doc.toJson()))
        assertEquals(EditDocument(), EditDocument.fromJson("garbage"))
    }

    @Test fun presetBundleRoundTrip() {
        val presets = FilterCatalog.builtIn.take(3)
        val decoded = FilterPresetBundle.decode(FilterPresetBundle.encode(presets))
        assertEquals(presets.map { it.params }, decoded.map { it.params })
        assertTrue(decoded.none { it.builtIn })
    }

    @Test fun blurDetection() {
        val w = 128; val h = 128
        val sharp = IntArray(w * h) { i -> val v = if (((i % w) / 4 + (i / w) / 4) % 2 == 0) 230 else 25; rgb(v, v, v) }
        val lum = CpuImageProcessor.luminance(sharp)
        val blurred = CpuImageProcessor.boxBlur(CpuImageProcessor.boxBlur(lum, w, h, 4), w, h, 4)
        val blurredPx = IntArray(w * h) { val v = (blurred[it] * 255).toInt(); rgb(v, v, v) }
        val rs = QualityAnalyzer.analyze(sharp, w, h)
        val rb = QualityAnalyzer.analyze(blurredPx, w, h)
        assertFalse(rs.isBlurry); assertTrue(rb.isBlurry)
        assertTrue(rs.score > rb.score)
    }

    @Test fun exposureWarnings() {
        val dark = IntArray(64 * 64) { rgb(10, 10, 10) }
        assertTrue(ExposureWarning.UNDEREXPOSED in QualityAnalyzer.analyze(dark, 64, 64).warnings)
        val bright = IntArray(64 * 64) { rgb(255, 255, 255) }
        val w = QualityAnalyzer.analyze(bright, 64, 64).warnings
        assertTrue(ExposureWarning.OVEREXPOSED in w && ExposureWarning.CLIPPED_HIGHLIGHTS in w)
    }

    @Test fun duplicateDetectionAndBestShot() {
        val a = gradient(); val bArr = a.map { rgb((r(it) + 3).coerceAtMost(255), g(it), b(it)) }.toIntArray()
        val c = gradient().reversedArray()
        val ha = QualityAnalyzer.analyze(a, 64, 48).dHash
        val hb = QualityAnalyzer.analyze(bArr, 64, 48).dHash
        val hc = QualityAnalyzer.analyze(c, 64, 48).dHash
        assertTrue(QualityAnalyzer.hamming(ha, hb) <= 6)
        assertTrue(QualityAnalyzer.hamming(ha, hc) > 6)
        val shots = listOf(ShotCandidate(1, 1000, ha, 50f), ShotCandidate(2, 1500, hb, 70f), ShotCandidate(3, 9000, hc, 40f))
        assertEquals(listOf(1L to 2L), BurstOrganizer.findDuplicates(shots))
        val groups = BurstOrganizer.groupBursts(shots)
        assertEquals(2, groups.size)
        assertEquals(listOf(2L, 3L), BurstOrganizer.bestPerBurst(groups))
    }

    @Test fun autoCorrectionCountersColourCast() {
        val blueCast = IntArray(64 * 64) { i -> val v = 60 + (i % 64) * 2; rgb(v, v, (v + 50).coerceAtMost(255)) }
        val params = AutoCorrection.suggest(blueCast)
        assertTrue("should warm a blue cast", params.temperature > 0.05f)
        val out = CpuImageProcessor.process(blueCast, 64, 64, params)
        val before = blueCast.sumOf { b(it) - r(it) }
        val after = out.sumOf { b(it) - r(it) }
        assertTrue(after < before)
        assertNotEquals(EditParams(), params)
    }
}
