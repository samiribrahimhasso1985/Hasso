package com.fx3studio.domain

import com.fx3studio.domain.background.BackdropRenderer
import com.fx3studio.domain.background.BackgroundCategory
import com.fx3studio.domain.background.BackgroundCompositor
import com.fx3studio.domain.background.CompositeParams
import com.fx3studio.domain.portrait.Mask
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.sqrt

class BackgroundTest {
    private fun rgb(r: Int, g: Int, b: Int) = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
    private fun r(c: Int) = c shr 16 and 0xFF
    private fun g(c: Int) = c shr 8 and 0xFF
    private fun b(c: Int) = c and 0xFF
    private val none = CompositeParams(edgeRefinement = 0f, edgeHardness = 0f, colorDecontamination = 0f, lightingMatch = 0f, shadowOpacity = 0f, lightWrap = 0f)

    /** Synthetic portrait: red "person" rectangle (x 30..70, y 20..95) on a green studio wall. */
    private fun scene(w: Int = 100, h: Int = 100): Triple<IntArray, Mask, IntArray> {
        val fg = IntArray(w * h) { i -> val x = i % w; val y = i / w; if (x in 30..70 && y in 20..95) rgb(200, 60, 50) else rgb(40, 160, 60) }
        val mask = Mask(w, h, FloatArray(w * h) { i -> val x = i % w; val y = i / w; if (x in 30..70 && y in 20..95) 1f else 0f })
        val bg = IntArray(w * h) { rgb(30, 60, 200) }
        return Triple(fg, mask, bg)
    }

    @Test fun pureAlphaBlendKeepsSubjectAndReplacesBackground() {
        val (fg, mask, bg) = scene()
        val out = BackgroundCompositor.compose(fg, bg, 100, 100, mask, none)
        assertEquals(fg[50 * 100 + 50], out[50 * 100 + 50])
        assertEquals(bg[5 * 100 + 5], out[5 * 100 + 5])
    }

    @Test fun inputsAreNeverModified() {
        val (fg, mask, bg) = scene()
        val f0 = fg.copyOf(); val b0 = bg.copyOf(); val m0 = mask.data.copyOf()
        BackgroundCompositor.compose(fg, bg, 100, 100, mask, CompositeParams())
        assertArrayEquals(f0, fg); assertArrayEquals(b0, bg); assertTrue(m0.contentEquals(mask.data))
    }

    @Test fun shadowDarkensFloorBelowSubjectOnly() {
        val w = 120; val h = 120
        val fg = IntArray(w * h) { rgb(128, 128, 128) }
        val mask = Mask(w, h, FloatArray(w * h) { i -> val x = i % w; val y = i / w; if (x in 50..70 && y in 30..100) 1f else 0f })
        val bg = IntArray(w * h) { rgb(220, 220, 220) }
        val out = BackgroundCompositor.compose(fg, bg, w, h, mask, none.copy(shadowOpacity = 0.6f, shadowDirection = 0.3f))
        val feet = out[102 * w + 60]; val sky = out[10 * w + 60]; val far = out[102 * w + 5]
        assertTrue("floor at the feet must be darker", r(feet) < 200)
        assertEquals(220, r(sky)); assertTrue(r(far) > r(feet))
    }

    @Test fun guidedFilterSnapsMatteToImageEdge() {
        // Image edge at x=50; the raw matte is blurry/misaligned (ramp 40..60).
        val w = 100; val h = 40
        val guide = FloatArray(w * h) { i -> if (i % w < 50) 0.9f else 0.1f }
        val raw = FloatArray(w * h) { i -> ((i % w - 40) / 20f).coerceIn(0f, 1f).let { 1f - it } }
        val refined = BackgroundCompositor.guidedFilter(raw, guide, w, h, 4, 1e-4f)
        val y = 20 * w
        assertTrue("left of edge should be more opaque", refined[y + 46] > raw[y + 46])
        assertTrue("right of edge should be more transparent", refined[y + 54] < raw[y + 54])
    }

    @Test fun lightingMatchMovesSubjectTowardBackgroundTint() {
        val gains = BackgroundCompositor.lightingGains(floatArrayOf(0.6f, 0.5f, 0.45f), floatArrayOf(0.2f, 0.3f, 0.7f), 1f)
        assertTrue(gains[2] > 1f && gains[0] < 1f)
        assertArrayEquals(floatArrayOf(1f, 1f, 1f), BackgroundCompositor.lightingGains(floatArrayOf(0.6f, 0.5f, 0.4f), floatArrayOf(0.1f, 0.2f, 0.9f), 0f), 0f)
    }

    @Test fun decontaminationRemovesOldBackgroundSpillOnEdges() {
        val w = 100; val h = 100
        // 50 % edge pixel column at x=30 that mixes red subject with green wall.
        val (fg0, mask0, bg) = scene()
        val fg = fg0.copyOf(); val m = mask0.data.copyOf()
        for (y in 20..95) { fg[y * w + 29] = rgb(120, 110, 55); m[y * w + 29] = 0.5f }
        val withDecon = BackgroundCompositor.compose(fg, bg, w, h, Mask(w, h, m), none.copy(colorDecontamination = 1f))
        val without = BackgroundCompositor.compose(fg, bg, w, h, Mask(w, h, m), none)
        val p = 50 * w + 29
        assertTrue("green spill reduced", g(withDecon[p]) < g(without[p]))
    }

    @Test fun everyBackdropIsARealDistinctImage() {
        assertTrue(BackdropRenderer.CATALOG.size >= 25)
        BackgroundCategory.entries.filter { it != BackgroundCategory.AI_GENERATED }.forEach { c ->
            assertTrue("category $c has backdrops", BackdropRenderer.CATALOG.any { it.category == c })
        }
        val renders = BackdropRenderer.CATALOG.associate { it.id to BackdropRenderer.render(it.id, 96, 64) }
        renders.forEach { (id, px) ->
            val lum = px.map { (r(it) + g(it) + b(it)) / 3.0 }
            val mean = lum.average(); val sd = sqrt(lum.map { (it - mean) * (it - mean) }.average())
            assertTrue("$id must not be a flat placeholder (sd=$sd)", sd > 1.5)
        }
        val ids = renders.keys.toList()
        for (i in ids.indices) for (j in i + 1 until ids.size) {
            val a = renders[ids[i]]!!; val bb = renders[ids[j]]!!
            val diff = a.indices.sumOf { abs(r(a[it]) - r(bb[it])) + abs(g(a[it]) - g(bb[it])) + abs(b(a[it]) - b(bb[it])) } / a.size.toDouble()
            assertTrue("${ids[i]} vs ${ids[j]} too similar", diff > 4)
        }
        assertArrayEquals(BackdropRenderer.render("luxury_gold", 50, 40), BackdropRenderer.render("luxury_gold", 50, 40))
    }

    @Test fun coverScalesBackgroundToTargetSize() {
        val src = IntArray(20 * 10) { i -> if (i % 20 < 10) rgb(255, 0, 0) else rgb(0, 0, 255) }
        val out = BackgroundCompositor.cover(src, 20, 10, 40, 40)
        assertEquals(1600, out.size)
        assertTrue(r(out[20 * 40 + 2]) > 200 && b(out[20 * 40 + 37]) > 200)
    }
}
