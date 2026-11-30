package com.fx3studio.domain

import com.fx3studio.domain.director.FaceGeometry
import com.fx3studio.domain.director.FinalPreparation
import com.fx3studio.domain.director.Joint
import com.fx3studio.domain.director.Landmark
import com.fx3studio.domain.director.PoseCoach
import com.fx3studio.domain.director.PoseLibrary
import com.fx3studio.domain.director.PortraitCrop
import com.fx3studio.domain.director.StudioAnalyzer
import com.fx3studio.domain.imaging.CpuImageProcessor
import com.fx3studio.domain.imaging.EditParams
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

class DirectorTest {
    private fun rgb(r: Int, g: Int, b: Int) = (0xFF shl 24) or (r.coerceIn(0, 255) shl 16) or (g.coerceIn(0, 255) shl 8) or b.coerceIn(0, 255)
    private val w = 200; private val h = 250

    /** Textured scene: checker detail so the image is sharp. */
    private fun scene(dr: Int = 0, db: Int = 0, base: Int = 128) = IntArray(w * h) { i ->
        val x = i % w; val y = i / w; val v = base + if ((x / 3 + y / 3) % 2 == 0) 40 else -40
        rgb(v + dr, v, v + db)
    }
    private fun keys(px: IntArray, faces: List<FaceGeometry> = emptyList(), mask: FloatArray? = null) = StudioAnalyzer.analyze(px, w, h, faces, mask).findings.map { it.key }.toSet()

    @Test fun detectsUnderexposureAndColourCast() {
        assertTrue("underexposed" in keys(scene(base = 35)))
        assertTrue("wb_cast" in keys(IntArray(w * h) { i -> val v = (i % 5) * 4; rgb(150 + v, 140 + v, 128 + v) }))
        assertTrue("wb_ok" in keys(IntArray(w * h) { i -> val v = 100 + (i % 7) * 10; rgb(v, v, v) }))
    }

    @Test fun detectsMotionBlurAsDirectional() {
        val rnd = Random(7)
        val sharp = IntArray(w * h) { val v = 128 + rnd.nextInt(-70, 71); rgb(v, v, v) }
        val lum = CpuImageProcessor.luminance(sharp).map { it * 255f }.toFloatArray()
        // horizontal box blur only (simulated horizontal motion)
        val blurred = IntArray(w * h) { i ->
            val x = i % w; val y = i / w
            var s = 0f; var n = 0
            for (k in -6..6) { val xx = (x + k).coerceIn(0, w - 1); s += lum[y * w + xx]; n++ }
            val v = (s / n).toInt(); rgb(v, v, v)
        }
        assertTrue("motion_blur" in keys(blurred))
        assertTrue("no_motion_blur" in keys(sharp))
    }

    @Test fun clippedHighlightsAndClosedEyesAndFaceCut() {
        val px = IntArray(w * h) { rgb(255, 255, 255) }
        val face = FaceGeometry(60f, 50f, 140f, 150f, 80f to 90f, 120f to 90f, leftEyeOpen = 0.1f, rightEyeOpen = 0.9f)
        val k = keys(px, listOf(face))
        assertTrue("face_clipped" in k && "eyes_closed" in k)
        assertTrue("face_cut" in keys(scene(), listOf(FaceGeometry(0f, 10f, 60f, 80f))))
    }

    @Test fun horizonTiltIsMeasured() {
        // Background with a line tilted by ~3°.
        val px = IntArray(w * h) { i -> val x = i % w; val y = i / w; val line = 120 + x * kotlin.math.tan(Math.toRadians(3.0)); if (y > line) rgb(40, 40, 40) else rgb(220, 220, 220) }
        val lum = CpuImageProcessor.luminance(px).map { it * 255f }.toFloatArray()
        val t = StudioAnalyzer.horizonTilt(lum, w, h, null)
        assertNotNull(t); assertTrue("tilt $t", kotlin.math.abs(kotlin.math.abs(t!!) - 3.0) <= 1.0)
        assertNull(StudioAnalyzer.horizonTilt(FloatArray(w * h) { 128f }, w, h, null))
    }

    @Test fun cropPutsEyesOnUpperThird() {
        val face = FaceGeometry(800f, 900f, 1100f, 1300f, 880f to 1050f, 1020f to 1050f)
        val c = PortraitCrop.suggest(3000, 4000, face, 0.8f)!!
        val eyeInCrop = (1050f / 4000f - c.top) / c.height
        assertEquals(1.0 / 3.0, eyeInCrop.toDouble(), 0.02)
        assertEquals(0.8, ((c.right - c.left) * 3000 / ((c.bottom - c.top) * 4000)).toDouble(), 0.01)
    }

    @Test fun finalPreparationProposesFixesForProblems() {
        val dark = scene(base = 35, dr = 30)
        val report = StudioAnalyzer.analyze(dark, w, h, emptyList())
        val steps = FinalPreparation.plan(report, dark).map { it.key }
        assertTrue("auto_color" in steps && "output_sharpen" in steps)
        val applied = FinalPreparation.plan(report, dark).fold(EditParams()) { p, s -> s.params(p) }
        assertTrue(applied.exposure > 0f)
    }

    @Test fun poseCoachRules() {
        val face = FaceGeometry(90f, 40f, 130f, 90f, yawDeg = 2f)
        val lm = mapOf(
            Joint.LEFT_SHOULDER to Landmark(40f, 120f), Joint.RIGHT_SHOULDER to Landmark(170f, 120f),
            Joint.LEFT_WRIST to Landmark(60f, 230f), Joint.RIGHT_WRIST to Landmark(150f, 230f),
            Joint.LEFT_HIP to Landmark(80f, 228f), Joint.RIGHT_HIP to Landmark(130f, 228f),
        )
        val tips = PoseCoach.analyze(lm, face, 200, 300).map { it.key }
        assertTrue("head_frontal" in tips && "body_square" in tips && "hands_hanging" in tips)
        val group = PoseCoach.group(listOf(FaceGeometry(10f, 50f, 50f, 100f), FaceGeometry(60f, 50f, 100f, 100f), FaceGeometry(300f, 52f, 340f, 102f, leftEyeOpen = 0.1f, rightEyeOpen = 0.2f)), 400)
            .map { it.key }
        assertTrue("group_flat_line" in group && "group_gap" in group && "group_eyes" in group)
        assertTrue(PoseLibrary.ALL.all { it.title.keys.containsAll(listOf("en", "de", "ar")) && it.steps["ar"]!!.isNotEmpty() })
    }

    @Test fun noiseEstimateIncreasesWithNoise() {
        val rnd = Random(4)
        val clean = IntArray(w * h) { rgb(120, 120, 120) }
        val noisy = IntArray(w * h) { val v = 120 + rnd.nextInt(-25, 26); rgb(v, v, v) }
        assertTrue("noise" in keys(noisy)); assertTrue("noise" !in keys(clean))
    }
}
