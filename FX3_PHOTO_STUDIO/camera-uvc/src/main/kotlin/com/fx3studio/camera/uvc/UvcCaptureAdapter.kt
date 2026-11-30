package com.fx3studio.camera.uvc

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Matrix
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.util.Size
import androidx.camera.camera2.interop.Camera2CameraInfo
import androidx.camera.camera2.interop.ExperimentalCamera2Interop
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleOwner
import com.fx3studio.domain.analysis.Histogram
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.suspendCancellableCoroutine
import java.io.File
import java.util.concurrent.Executors
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** A video source visible to Android's camera stack. */
data class VideoSource(val cameraId: String, val external: Boolean, val label: String, val maxSize: Size?)

data class FrameStats(val histogram: Histogram?, val clippedHighlights: Float, val peakingMask: Bitmap?, val frameSize: Size?)

sealed interface UvcState {
    data object Idle : UvcState
    data object NoExternalSource : UvcState
    data class Streaming(val source: VideoSource) : UvcState
    data class Error(val message: String) : UvcState
}

/**
 * HDMI-to-USB (UVC) capture-card input. Android exposes UVC devices through Camera2 as LENS_FACING_EXTERNAL
 * only on devices whose vendor enabled the external camera HAL; this adapter never claims the USB device itself.
 * The FX3's HDMI output (clean HDMI, info display off) gives a live picture; stills are frame grabs at the
 * capture card's resolution (typically 1920×1080 or 3840×2160), not full-resolution camera files.
 */
class UvcCaptureAdapter(private val context: Context) {
    private val _state = MutableStateFlow<UvcState>(UvcState.Idle)
    val state: StateFlow<UvcState> = _state
    private val _stats = MutableStateFlow(FrameStats(null, 0f, null, null))
    val stats: StateFlow<FrameStats> = _stats

    private val analysisExecutor = Executors.newSingleThreadExecutor()
    private var provider: ProcessCameraProvider? = null
    private var camera: Camera? = null
    private var imageCapture: ImageCapture? = null
    @Volatile private var latestFrame: Bitmap? = null
    @Volatile var peakingEnabled = false
    @Volatile var analysisEnabled = true

    /** Lists cameras; external ones are capture cards / UVC webcams. */
    fun listSources(includeBuiltIn: Boolean): List<VideoSource> {
        val cm = context.getSystemService(Context.CAMERA_SERVICE) as CameraManager
        return cm.cameraIdList.mapNotNull { id ->
            val ch = runCatching { cm.getCameraCharacteristics(id) }.getOrNull() ?: return@mapNotNull null
            val facing = ch.get(CameraCharacteristics.LENS_FACING)
            val external = facing == CameraCharacteristics.LENS_FACING_EXTERNAL
            if (!external && !includeBuiltIn) return@mapNotNull null
            val sizes = ch.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)?.getOutputSizes(android.graphics.ImageFormat.YUV_420_888)
            val label = when (facing) {
                CameraCharacteristics.LENS_FACING_EXTERNAL -> "USB video input #$id"
                CameraCharacteristics.LENS_FACING_BACK -> "Tablet rear camera"
                else -> "Tablet front camera"
            }
            VideoSource(id, external, label, sizes?.maxByOrNull { it.width * it.height })
        }.sortedByDescending { it.external }
    }

    @OptIn(ExperimentalCamera2Interop::class)
    @SuppressLint("UnsafeOptInUsageError")
    suspend fun start(owner: LifecycleOwner, source: VideoSource, preview: Preview.SurfaceProvider) {
        val p = provider ?: awaitProvider().also { provider = it }
        p.unbindAll()
        val selector = CameraSelector.Builder().addCameraFilter { infos -> infos.filter { Camera2CameraInfo.from(it).cameraId == source.cameraId } }.build()
        val resolution = ResolutionSelector.Builder().setResolutionStrategy(ResolutionStrategy.HIGHEST_AVAILABLE_STRATEGY).build()
        val previewUse = Preview.Builder().setResolutionSelector(resolution).build().also { it.surfaceProvider = preview }
        val analysis = ImageAnalysis.Builder()
            .setResolutionSelector(resolution)
            .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
            .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_RGBA_8888)
            .build().also { it.setAnalyzer(analysisExecutor, ::analyze) }
        val capture = ImageCapture.Builder().setCaptureMode(ImageCapture.CAPTURE_MODE_MAXIMIZE_QUALITY).build()
        try {
            // Not every external-camera HAL supports three simultaneous streams: degrade gracefully.
            camera = runCatching { p.bindToLifecycle(owner, selector, previewUse, analysis, capture) }
                .onSuccess { imageCapture = capture }
                .getOrElse { imageCapture = null; p.bindToLifecycle(owner, selector, previewUse, analysis) }
            _state.value = UvcState.Streaming(source)
        } catch (e: Exception) {
            _state.value = UvcState.Error(e.message ?: "Cannot open video source")
        }
    }

    fun stop() {
        provider?.unbindAll()
        camera = null; imageCapture = null; latestFrame = null
        _state.value = UvcState.Idle
    }

    fun markNoSource() { _state.value = UvcState.NoExternalSource }

    private fun analyze(image: ImageProxy) {
        try {
            if (!analysisEnabled) return
            val bmp = image.toBitmap().let { b ->
                val rot = image.imageInfo.rotationDegrees
                if (rot == 0) b else Bitmap.createBitmap(b, 0, 0, b.width, b.height, Matrix().apply { postRotate(rot.toFloat()) }, true)
            }
            latestFrame = bmp
            val small = Bitmap.createScaledBitmap(bmp, 320, (320f * bmp.height / bmp.width).toInt().coerceAtLeast(1), true)
            val px = IntArray(small.width * small.height).also { small.getPixels(it, 0, small.width, 0, 0, small.width, small.height) }
            val hist = Histogram.of(px)
            val clipped = hist.luma.sliceArray(250..255).sum().toFloat() / hist.total.coerceAtLeast(1)
            val mask = if (peakingEnabled) FocusPeaking.mask(px, small.width, small.height) else null
            _stats.value = FrameStats(hist, clipped, mask, Size(bmp.width, bmp.height))
        } finally {
            image.close()
        }
    }

    /** Captures a still: ImageCapture if supported by the HAL, otherwise the latest full-resolution frame. */
    suspend fun captureStill(target: File): File {
        val ic = imageCapture
        if (ic != null) {
            val ok = runCatching {
                suspendCancellableCoroutine { cont ->
                    ic.takePicture(ImageCapture.OutputFileOptions.Builder(target).build(), ContextCompat.getMainExecutor(context),
                        object : ImageCapture.OnImageSavedCallback {
                            override fun onImageSaved(r: ImageCapture.OutputFileResults) = cont.resume(target)
                            override fun onError(e: ImageCaptureException) = cont.resumeWithException(e)
                        })
                }
            }
            if (ok.isSuccess) return target
        }
        val frame = latestFrame ?: throw IllegalStateException("No video frame received yet")
        target.outputStream().use { frame.compress(Bitmap.CompressFormat.JPEG, 97, it) }
        return target
    }

    fun setZoom(ratio: Float) { camera?.cameraControl?.setZoomRatio(ratio) }

    private suspend fun awaitProvider(): ProcessCameraProvider = suspendCancellableCoroutine { cont ->
        val f = ProcessCameraProvider.getInstance(context)
        f.addListener({ runCatching { f.get() }.onSuccess(cont::resume).onFailure(cont::resumeWithException) }, ContextCompat.getMainExecutor(context))
    }
}

/** Edge-based focus peaking computed on a downscaled frame (Sobel magnitude threshold). */
object FocusPeaking {
    fun mask(px: IntArray, w: Int, h: Int, threshold: Int = 90, color: Int = 0xFF3FA9FF.toInt()): Bitmap {
        val lum = IntArray(px.size) { val c = px[it]; ((c shr 16 and 0xFF) * 54 + (c shr 8 and 0xFF) * 183 + (c and 0xFF) * 19) shr 8 }
        val out = IntArray(px.size)
        for (y in 1 until h - 1) for (x in 1 until w - 1) {
            val i = y * w + x
            val gx = -lum[i - w - 1] - 2 * lum[i - 1] - lum[i + w - 1] + lum[i - w + 1] + 2 * lum[i + 1] + lum[i + w + 1]
            val gy = -lum[i - w - 1] - 2 * lum[i - w] - lum[i - w + 1] + lum[i + w - 1] + 2 * lum[i + w] + lum[i + w + 1]
            if (kotlin.math.abs(gx) + kotlin.math.abs(gy) > threshold * 2) out[i] = color
        }
        return Bitmap.createBitmap(out, w, h, Bitmap.Config.ARGB_8888)
    }
}
