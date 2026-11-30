package com.fx3studio.domain.model

import kotlinx.serialization.Serializable

/** A photograph stored in the local library. The original file is never modified. */
data class Photo(
    val id: Long = 0,
    /** Absolute path of the untouched original (JPEG, HEIF or RAW). Read-only after import. */
    val originalPath: String,
    /** Optional preview path (e.g. JPEG extracted from a RAW file). */
    val previewPath: String? = null,
    /** Optional AI-processed working base (derived raster). Editing starts from it if present. */
    val workingPath: String? = null,
    /** Last rendered export of the non-destructive edit. */
    val editedPath: String? = null,
    val fileName: String,
    val mimeType: String,
    val isRaw: Boolean = false,
    val width: Int = 0,
    val height: Int = 0,
    val sizeBytes: Long = 0,
    val capturedAt: Long,
    val importedAt: Long,
    val customerId: Long? = null,
    val sessionId: Long? = null,
    val favorite: Boolean = false,
    val rating: Int = 0,
    val editJson: String? = null,
    val qualityScore: Float? = null,
    val sharpness: Float? = null,
    val dHash: Long? = null,
    val burstId: Long? = null,
    val source: PhotoSource = PhotoSource.IMPORT,
    val tags: String = "",
) {
    /** The image that should be displayed/decoded (RAW files use their embedded preview). */
    val displayPath: String get() = previewPath ?: originalPath
    val editSourcePath: String get() = workingPath ?: displayPath
}

enum class PhotoSource { PTP_TRANSFER, SONY_REMOTE, UVC_CAPTURE, IMPORT, BACKGROUND_COMPOSITE }

data class Customer(
    val id: Long = 0,
    val name: String,
    val phone: String = "",
    val email: String = "",
    val notes: String = "",
    val createdAt: Long,
)

data class StudioSession(
    val id: Long = 0,
    val customerId: Long,
    val title: String,
    val date: Long,
    val notes: String = "",
)

data class Album(val id: Long = 0, val name: String, val createdAt: Long)

data class CustomerWithStats(val customer: Customer, val sessionCount: Int, val photoCount: Int)

@Serializable
data class LightSource(
    val id: String,
    val role: LightRole,
    /** Normalised position on the diagram, 0..1. */
    val x: Float,
    val y: Float,
    val angleDeg: Float = 0f,
    val powerPercent: Float = 50f,
    val colorTempK: Int = 5600,
    val modifier: String = "",
)

@Serializable
enum class LightRole { KEY, FILL, RIM, BACKGROUND, HAIR }

@Serializable
data class LightingPreset(
    val id: Long = 0,
    val name: String,
    val lights: List<LightSource>,
    val subjectX: Float = 0.5f,
    val subjectY: Float = 0.45f,
    val cameraX: Float = 0.5f,
    val cameraY: Float = 0.92f,
    val iso: String = "",
    val shutter: String = "",
    val aperture: String = "",
    val whiteBalanceK: Int = 5600,
    val lens: String = "",
    val notes: String = "",
)
