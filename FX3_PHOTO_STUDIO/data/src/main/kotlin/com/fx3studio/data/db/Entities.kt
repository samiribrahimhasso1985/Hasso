package com.fx3studio.data.db

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import com.fx3studio.domain.model.Album
import com.fx3studio.domain.model.Customer
import com.fx3studio.domain.model.Photo
import com.fx3studio.domain.model.PhotoSource
import com.fx3studio.domain.model.StudioSession

@Entity(tableName = "customers", indices = [Index("name")])
data class CustomerEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val name: String,
    val phone: String,
    val email: String,
    val notes: String,
    val createdAt: Long,
) {
    fun toDomain() = Customer(id, name, phone, email, notes, createdAt)
    companion object { fun from(c: Customer) = CustomerEntity(c.id, c.name, c.phone, c.email, c.notes, c.createdAt) }
}

@Entity(tableName = "sessions", indices = [Index("customerId"), Index("date")])
data class SessionEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val customerId: Long,
    val title: String,
    val date: Long,
    val notes: String,
) {
    fun toDomain() = StudioSession(id, customerId, title, date, notes)
    companion object { fun from(s: StudioSession) = SessionEntity(s.id, s.customerId, s.title, s.date, s.notes) }
}

@Entity(tableName = "photos", indices = [Index("customerId"), Index("sessionId"), Index("capturedAt"), Index("burstId")])
data class PhotoEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val originalPath: String,
    val previewPath: String?,
    val workingPath: String?,
    val editedPath: String?,
    val fileName: String,
    val mimeType: String,
    val isRaw: Boolean,
    val width: Int,
    val height: Int,
    val sizeBytes: Long,
    val capturedAt: Long,
    val importedAt: Long,
    val customerId: Long?,
    val sessionId: Long?,
    val favorite: Boolean,
    val rating: Int,
    val editJson: String?,
    val qualityScore: Float?,
    val sharpness: Float?,
    val dHash: Long?,
    val burstId: Long?,
    val source: String,
    val tags: String,
) {
    fun toDomain() = Photo(
        id, originalPath, previewPath, workingPath, editedPath, fileName, mimeType, isRaw, width, height, sizeBytes,
        capturedAt, importedAt, customerId, sessionId, favorite, rating, editJson, qualityScore, sharpness, dHash, burstId,
        runCatching { PhotoSource.valueOf(source) }.getOrDefault(PhotoSource.IMPORT), tags,
    )

    companion object {
        fun from(p: Photo) = PhotoEntity(
            p.id, p.originalPath, p.previewPath, p.workingPath, p.editedPath, p.fileName, p.mimeType, p.isRaw, p.width, p.height,
            p.sizeBytes, p.capturedAt, p.importedAt, p.customerId, p.sessionId, p.favorite, p.rating, p.editJson, p.qualityScore,
            p.sharpness, p.dHash, p.burstId, p.source.name, p.tags,
        )
    }
}

@Entity(tableName = "albums")
data class AlbumEntity(@PrimaryKey(autoGenerate = true) val id: Long = 0, val name: String, val createdAt: Long) {
    fun toDomain() = Album(id, name, createdAt)
}

@Entity(tableName = "album_photos", primaryKeys = ["albumId", "photoId"], indices = [Index("photoId")])
data class AlbumPhotoEntity(val albumId: Long, val photoId: Long)

@Entity(tableName = "custom_filters")
data class CustomFilterEntity(@PrimaryKey val id: String, val name: String, val category: String, val paramsJson: String, val createdAt: Long)

@Entity(tableName = "favorite_filters")
data class FavoriteFilterEntity(@PrimaryKey val id: String)

@Entity(tableName = "lighting_presets")
data class LightingPresetEntity(@PrimaryKey(autoGenerate = true) val id: Long = 0, val name: String, val json: String, val updatedAt: Long)

@Entity(tableName = "imported_objects")
data class ImportedObjectEntity(@PrimaryKey val key: String, val photoId: Long, val importedAt: Long)

data class CustomerStatsRow(
    val id: Long, val name: String, val phone: String, val email: String, val notes: String, val createdAt: Long,
    val sessionCount: Int, val photoCount: Int,
)

data class SessionWithCustomerRow(
    val sId: Long, val sCustomerId: Long, val sTitle: String, val sDate: Long, val sNotes: String,
    val cId: Long, val cName: String, val cPhone: String, val cEmail: String, val cNotes: String, val cCreatedAt: Long,
)

/** One cloud AI call as reported by the backend (no images, prompts or keys). */
@Entity(tableName = "ai_usage", indices = [Index("timestamp"), Index("provider")])
data class AiUsageEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val timestamp: Long,
    val provider: String,
    val model: String,
    val task: String,
    val inputTokens: Long?,
    val outputTokens: Long?,
    /** Null = unknown (provider did not report usage or no price configured). */
    val costUsd: Double?,
    val durationMs: Long,
    val ok: Boolean,
    val error: String?,
)

data class AiUsageSummaryRow(
    val provider: String,
    val model: String,
    val requests: Int,
    val errors: Int,
    val inputTokens: Long,
    val outputTokens: Long,
    val knownCostUsd: Double,
    val unknownCostRequests: Int,
    val avgDurationMs: Double,
    val lastSuccess: Long?,
)
