package com.fx3studio.ai

import android.graphics.Bitmap
import android.graphics.Rect
import com.fx3studio.domain.analysis.AutoCorrection
import com.fx3studio.domain.analysis.FaceRegion
import com.fx3studio.domain.analysis.QualityAnalyzer
import com.fx3studio.domain.analysis.QualityReport
import com.fx3studio.domain.imaging.EditParams
import com.fx3studio.domain.portrait.Mask
import com.fx3studio.domain.portrait.PointF
import com.fx3studio.domain.portrait.PortraitOps
import com.fx3studio.imaging.BitmapIO
import com.google.android.gms.tasks.Task
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.face.Face
import com.google.mlkit.vision.face.FaceContour
import com.google.mlkit.vision.face.FaceDetection
import com.google.mlkit.vision.face.FaceDetectorOptions
import com.google.mlkit.vision.segmentation.Segmentation
import com.google.mlkit.vision.segmentation.selfie.SelfieSegmenterOptions
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.nio.ByteOrder
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.math.max
import kotlin.math.roundToInt

data class DetectedFace(
    val bounds: Rect,
    val faceOval: List<PointF>,
    val leftEye: List<PointF>,
    val rightEye: List<PointF>,
    val lips: List<PointF>,
    val eyebrows: List<List<PointF>>,
    val leftEyeOpen: Float?,
    val rightEyeOpen: Float?,
    val smiling: Float?,
) {
    fun toRegion() = FaceRegion(bounds.left, bounds.top, bounds.right, bounds.bottom, leftEyeOpen, rightEyeOpen, smiling)
}

enum class BackgroundMode { TRANSPARENT, COLOR, IMAGE, BLUR }

private suspend fun <T> Task<T>.await(): T = suspendCancellableCoroutine { c ->
    addOnSuccessListener { c.resume(it) }
    addOnFailureListener { c.resumeWithException(it) }
    addOnCanceledListener { c.cancel() }
}

/**
 * On-device portrait AI. Models: ML Kit Face Detection (bundled) and ML Kit Selfie Segmentation (bundled, beta).
 * All processing runs offline. Every operation returns a NEW bitmap; the caller stores it as a derived file and
 * the camera original is never changed. No operation warps or reshapes facial geometry.
 */
class PortraitAi {
    private val faceDetector by lazy {
        FaceDetection.getClient(
            FaceDetectorOptions.Builder()
                .setPerformanceMode(FaceDetectorOptions.PERFORMANCE_MODE_ACCURATE)
                .setContourMode(FaceDetectorOptions.CONTOUR_MODE_ALL)
                .setLandmarkMode(FaceDetectorOptions.LANDMARK_MODE_ALL)
                .setClassificationMode(FaceDetectorOptions.CLASSIFICATION_MODE_ALL)
                .setMinFaceSize(0.08f)
                .build(),
        )
    }
    private val segmenter by lazy {
        Segmentation.getClient(SelfieSegmenterOptions.Builder().setDetectorMode(SelfieSegmenterOptions.SINGLE_IMAGE_MODE).enableRawSizeMask().build())
    }

    suspend fun detectFaces(bitmap: Bitmap): List<DetectedFace> {
        val faces = faceDetector.process(InputImage.fromBitmap(bitmap, 0)).await()
        return faces.map { it.toDetected() }.sortedByDescending { it.bounds.width() * it.bounds.height() }
    }

    private fun Face.toDetected(): DetectedFace {
        fun pts(type: Int) = getContour(type)?.points?.map { PointF(it.x, it.y) } ?: emptyList()
        return DetectedFace(
            boundingBox, pts(FaceContour.FACE), pts(FaceContour.LEFT_EYE), pts(FaceContour.RIGHT_EYE),
            pts(FaceContour.UPPER_LIP_TOP) + pts(FaceContour.LOWER_LIP_BOTTOM).reversed(),
            listOf(pts(FaceContour.LEFT_EYEBROW_TOP), pts(FaceContour.RIGHT_EYEBROW_TOP)),
            leftEyeOpenProbability, rightEyeOpenProbability, smilingProbability,
        )
    }

    /** Person mask (0..1) at bitmap resolution. */
    suspend fun segmentPerson(bitmap: Bitmap): Mask {
        val result = segmenter.process(InputImage.fromBitmap(bitmap, 0)).await()
        val buf = result.buffer.order(ByteOrder.nativeOrder()).asFloatBuffer()
        val mw = result.width; val mh = result.height
        val data = FloatArray(mw * mh).also { buf.get(it) }
        if (mw == bitmap.width && mh == bitmap.height) return Mask(mw, mh, data)
        // Bilinear resize to image size.
        val w = bitmap.width; val h = bitmap.height
        val out = FloatArray(w * h)
        for (y in 0 until h) {
            val fy = (y + 0.5f) * mh / h - 0.5f; val y0 = fy.toInt().coerceIn(0, mh - 1); val y1 = (y0 + 1).coerceAtMost(mh - 1); val ty = (fy - y0).coerceIn(0f, 1f)
            for (x in 0 until w) {
                val fx = (x + 0.5f) * mw / w - 0.5f; val x0 = fx.toInt().coerceIn(0, mw - 1); val x1 = (x0 + 1).coerceAtMost(mw - 1); val tx = (fx - x0).coerceIn(0f, 1f)
                val a = data[y0 * mw + x0] * (1 - tx) + data[y0 * mw + x1] * tx
                val b = data[y1 * mw + x0] * (1 - tx) + data[y1 * mw + x1] * tx
                out[y * w + x] = a * (1 - ty) + b * ty
            }
        }
        return Mask(w, h, out)
    }

    /** Skin smoothing restricted to the face oval, excluding eyes, brows and lips. */
    suspend fun retouchSkin(bitmap: Bitmap, faces: List<DetectedFace>, intensity: Float): Bitmap = withContext(Dispatchers.Default) {
        val w = bitmap.width; val h = bitmap.height
        var px = BitmapIO.pixels(bitmap)
        for (f in faces.filter { it.faceOval.size >= 3 }) {
            var mask = Mask.polygon(f.faceOval, w, h)
            val exclude = listOf(Mask.scalePolygon(f.leftEye, 1.8f), Mask.scalePolygon(f.rightEye, 1.8f), Mask.scalePolygon(f.lips, 1.15f)) +
                f.eyebrows.map { Mask.scalePolygon(it, 1.3f) }
            for (poly in exclude.filter { it.size >= 3 }) mask = mask.minus(Mask.polygon(poly, w, h).feathered(2))
            val faceSize = max(f.bounds.width(), f.bounds.height())
            px = PortraitOps.smoothSkin(px, w, h, mask.feathered((faceSize / 30).coerceAtLeast(2)), intensity, faceSize)
        }
        BitmapIO.fromPixels(px, w, h)
    }

    suspend fun enhanceEyes(bitmap: Bitmap, faces: List<DetectedFace>, intensity: Float): Bitmap = withContext(Dispatchers.Default) {
        val w = bitmap.width; val h = bitmap.height
        var px = BitmapIO.pixels(bitmap)
        for (f in faces) for (eye in listOf(f.leftEye, f.rightEye).filter { it.size >= 3 }) {
            px = PortraitOps.enhanceEyes(px, w, h, Mask.polygon(Mask.scalePolygon(eye, 1.1f), w, h).feathered(2), intensity)
        }
        BitmapIO.fromPixels(px, w, h)
    }

    suspend fun portraitLighting(bitmap: Bitmap, faces: List<DetectedFace>, directionDeg: Float, intensity: Float, warmth: Float, useSegmentation: Boolean): Bitmap {
        val face = faces.firstOrNull() ?: throw IllegalStateException("No face detected")
        val mask = if (useSegmentation) runCatching { segmentPerson(bitmap) }.getOrNull() else null
        return withContext(Dispatchers.Default) {
            val b = face.bounds
            val out = PortraitOps.relight(BitmapIO.pixels(bitmap), bitmap.width, bitmap.height, b.exactCenterX(), b.exactCenterY(),
                max(b.width(), b.height()) / 2f, directionDeg, intensity, warmth, mask)
            BitmapIO.fromPixels(out, bitmap.width, bitmap.height)
        }
    }

    suspend fun replaceBackground(bitmap: Bitmap, mode: BackgroundMode, color: Int = 0xFFFFFFFF.toInt(), background: Bitmap? = null, feather: Int = 3): Bitmap {
        val mask = segmentPerson(bitmap).feathered(feather)
        return withContext(Dispatchers.Default) {
            val w = bitmap.width; val h = bitmap.height
            val px = BitmapIO.pixels(bitmap)
            when (mode) {
                BackgroundMode.TRANSPARENT -> BitmapIO.fromPixels(PortraitOps.cutout(px, mask), w, h, hasAlpha = true)
                BackgroundMode.COLOR -> BitmapIO.fromPixels(PortraitOps.composite(px, mask, IntArray(px.size) { color or (0xFF shl 24) }), w, h)
                BackgroundMode.IMAGE -> {
                    val bg = background ?: throw IllegalArgumentException("Background image missing")
                    BitmapIO.fromPixels(PortraitOps.composite(px, mask, BitmapIO.pixels(coverScale(bg, w, h))), w, h)
                }
                BackgroundMode.BLUR -> {
                    val small = Bitmap.createScaledBitmap(bitmap, (w / 8).coerceAtLeast(1), (h / 8).coerceAtLeast(1), true)
                    val blurred = Bitmap.createScaledBitmap(small, w, h, true)
                    BitmapIO.fromPixels(PortraitOps.composite(px, mask, BitmapIO.pixels(blurred)), w, h)
                }
            }
        }
    }

    private fun coverScale(src: Bitmap, w: Int, h: Int): Bitmap {
        val s = max(w.toFloat() / src.width, h.toFloat() / src.height)
        val scaled = Bitmap.createScaledBitmap(src, (src.width * s).roundToInt().coerceAtLeast(w), (src.height * s).roundToInt().coerceAtLeast(h), true)
        return Bitmap.createBitmap(scaled, (scaled.width - w) / 2, (scaled.height - h) / 2, w, h)
    }

    /** Algorithmic auto colour/exposure suggestion, returned as non-destructive edit parameters. */
    suspend fun autoCorrect(bitmap: Bitmap, strength: Float): EditParams = withContext(Dispatchers.Default) {
        AutoCorrection.suggest(BitmapIO.pixels(BitmapIO.scaleDown(bitmap, 1024)), strength)
    }

    /** "Photo enhancement": auto-correction plus mild clarity, sharpening and noise reduction. */
    suspend fun enhance(bitmap: Bitmap, strength: Float): EditParams =
        autoCorrect(bitmap, strength).copy(clarity = 0.15f * strength, sharpness = 0.25f * strength, noiseReduction = 0.15f * strength)

    /** Blur, exposure, face sharpness and eyes-open analysis on a 512px proxy. */
    suspend fun analyzeQuality(bitmap: Bitmap, useFaces: Boolean = true): QualityReport {
        val proxy = BitmapIO.scaleDown(bitmap, 512)
        val faces = if (useFaces) runCatching { detectFaces(proxy) }.getOrDefault(emptyList()) else emptyList()
        return withContext(Dispatchers.Default) { QualityAnalyzer.analyze(BitmapIO.pixels(proxy), proxy.width, proxy.height, faces.map { it.toRegion() }) }
    }

    fun close() {
        runCatching { faceDetector.close() }
        runCatching { segmenter.close() }
    }
}
