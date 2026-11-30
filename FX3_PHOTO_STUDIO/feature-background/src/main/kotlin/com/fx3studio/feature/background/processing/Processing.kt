package com.fx3studio.feature.background.processing

import android.graphics.Bitmap
import com.fx3studio.ai.PortraitAi
import com.fx3studio.domain.background.BackgroundCompositor
import com.fx3studio.domain.background.CompositeParams
import com.fx3studio.domain.portrait.Mask
import com.fx3studio.feature.background.data.BackgroundRepository
import com.fx3studio.feature.background.domain.BackgroundOption
import com.fx3studio.imaging.BitmapIO
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Person segmentation (matte 0..1 at bitmap resolution). */
fun interface PersonSegmentationEngine {
    suspend fun segment(bitmap: Bitmap): Mask
}

/** On-device ML Kit Selfie Segmentation (bundled model, works offline). */
class MlKitPersonSegmentationEngine(private val ai: PortraitAi) : PersonSegmentationEngine {
    override suspend fun segment(bitmap: Bitmap): Mask {
        val m = ai.segmentPerson(bitmap)
        if (m.coverage() < 0.01f) throw IllegalStateException("No person found in the photo")
        return m
    }
}

/**
 * Estimates the key-light side from the subject's shading so the generated shadow falls away from the light,
 * and how strongly to match colours (larger colour difference → stronger match, capped).
 */
object LightingMatcher {
    fun suggest(px: IntArray, w: Int, h: Int, mask: Mask, base: CompositeParams = CompositeParams()): CompositeParams {
        var left = 0.0; var right = 0.0; var nl = 0; var nr = 0
        var minX = w; var maxX = 0
        for (i in px.indices) if (mask.data[i] > 0.9f) { val x = i % w; if (x < minX) minX = x; if (x > maxX) maxX = x }
        if (maxX <= minX) return base
        val mid = (minX + maxX) / 2
        for (i in px.indices) {
            if (mask.data[i] <= 0.9f) continue
            val c = px[i]; val l = ((c shr 16 and 0xFF) * 0.2126 + (c shr 8 and 0xFF) * 0.7152 + (c and 0xFF) * 0.0722)
            if (i % w < mid) { left += l; nl++ } else { right += l; nr++ }
        }
        if (nl == 0 || nr == 0) return base
        val diff = ((left / nl) - (right / nr)) / 255.0 // > 0: lit from the left → shadow to the right
        val dir = (diff * 4.0).coerceIn(-0.45, 0.45).toFloat()
        return base.copy(shadowDirection = if (kotlin.math.abs(dir) < 0.05f) base.shadowDirection else dir)
    }
}

data class CompositeResult(val before: Bitmap, val after: Bitmap, val params: CompositeParams)

/** Runs segmentation → matte refinement → lighting match → shadow → blending on a real photo. */
class BackgroundComposer(
    private val segmentation: PersonSegmentationEngine,
    private val repository: BackgroundRepository,
) {
    private var cacheKey: String? = null
    private var cachedMask: Mask? = null
    private var cachedPhoto: Bitmap? = null

    private suspend fun photoAndMask(photoPath: String, maxEdge: Int): Pair<Bitmap, Mask> {
        val key = "$photoPath@$maxEdge"
        if (key == cacheKey) return cachedPhoto!! to cachedMask!!
        val photo = withContext(Dispatchers.IO) { BitmapIO.decode(photoPath, maxEdge) } ?: throw IllegalStateException("Cannot decode photo")
        val mask = segmentation.segment(photo)
        cacheKey = key; cachedPhoto = photo; cachedMask = mask
        return photo to mask
    }

    /** Suggested parameters for this photo (light direction from subject shading). */
    suspend fun suggestParams(photoPath: String, maxEdge: Int): CompositeParams {
        val (photo, mask) = photoAndMask(photoPath, maxEdge)
        return withContext(Dispatchers.Default) { LightingMatcher.suggest(BitmapIO.pixels(photo), photo.width, photo.height, mask) }
    }

    suspend fun compose(photoPath: String, background: BackgroundOption, params: CompositeParams, maxEdge: Int): CompositeResult {
        val (photo, mask) = photoAndMask(photoPath, maxEdge)
        val w = photo.width; val h = photo.height
        val bg = repository.pixels(background, w, h)
        val out = withContext(Dispatchers.Default) { BackgroundCompositor.compose(BitmapIO.pixels(photo), bg, w, h, mask, params) }
        return CompositeResult(photo, BitmapIO.fromPixels(out, w, h), params)
    }
}
