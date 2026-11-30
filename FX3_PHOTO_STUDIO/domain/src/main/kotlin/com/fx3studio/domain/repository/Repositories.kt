package com.fx3studio.domain.repository

import com.fx3studio.domain.filters.FilterPreset
import com.fx3studio.domain.imaging.EditDocument
import com.fx3studio.domain.model.Album
import com.fx3studio.domain.model.Customer
import com.fx3studio.domain.model.CustomerWithStats
import com.fx3studio.domain.model.LightingPreset
import com.fx3studio.domain.model.Photo
import com.fx3studio.domain.model.PhotoSource
import com.fx3studio.domain.model.StudioSession
import kotlinx.coroutines.flow.Flow
import java.io.InputStream

enum class PhotoFilter { ALL, FAVORITES, EDITED, RAW, UNASSIGNED }

data class PhotoQuery(
    val text: String = "",
    val filter: PhotoFilter = PhotoFilter.ALL,
    val customerId: Long? = null,
    val sessionId: Long? = null,
    val albumId: Long? = null,
)

data class NewPhoto(
    val fileName: String,
    val mimeType: String,
    val capturedAt: Long,
    val source: PhotoSource,
    val customerId: Long? = null,
    val sessionId: Long? = null,
)

data class StorageStats(val photoCount: Int, val originalsBytes: Long, val derivedBytes: Long, val freeBytes: Long)

interface PhotoRepository {
    fun observe(query: PhotoQuery): Flow<List<Photo>>
    fun observeRecent(limit: Int): Flow<List<Photo>>
    fun observeCount(): Flow<Int>
    suspend fun get(id: Long): Photo?

    /**
     * Streams a new original into the library. The bytes are written to a temp file and only committed when
     * [writer] completes; on failure (e.g. cable pulled) the partial file is removed. The stored original is
     * marked read-only and is never modified afterwards.
     */
    suspend fun importOriginal(meta: NewPhoto, writer: suspend (java.io.OutputStream) -> Unit): Photo
    suspend fun importFromStream(meta: NewPhoto, input: InputStream): Photo

    suspend fun saveEdit(photoId: Long, doc: EditDocument)
    suspend fun setEditedOutput(photoId: Long, path: String?)
    suspend fun setWorkingBase(photoId: Long, path: String?)
    suspend fun setFavorite(photoId: Long, favorite: Boolean)
    suspend fun setRating(photoId: Long, rating: Int)
    suspend fun assign(photoIds: List<Long>, customerId: Long?, sessionId: Long?)
    suspend fun updateQuality(photoId: Long, score: Float, sharpness: Float, dHash: Long)
    suspend fun setBurst(photoIds: List<Long>, burstId: Long?)
    suspend fun updateDimensions(photoId: Long, width: Int, height: Int)
    /** Deletes the photo and all derived files, securely overwriting them first. Explicit user action only. */
    suspend fun deleteSecurely(photoIds: List<Long>)
    suspend fun storageStats(): StorageStats
    fun newDerivedFile(photoId: Long, suffix: String, ext: String): java.io.File
}

interface CustomerRepository {
    fun observeCustomers(search: String): Flow<List<CustomerWithStats>>
    fun observeSessions(customerId: Long): Flow<List<StudioSession>>
    fun observeRecentSessions(limit: Int): Flow<List<Pair<StudioSession, Customer>>>
    suspend fun getCustomer(id: Long): Customer?
    suspend fun getSession(id: Long): StudioSession?
    suspend fun upsertCustomer(customer: Customer): Long
    suspend fun upsertSession(session: StudioSession): Long
    suspend fun deleteSession(sessionId: Long)
    /** Removes the customer, their sessions and photos (secure overwrite of files). */
    suspend fun deleteCustomerSecurely(customerId: Long)
}

interface AlbumRepository {
    fun observeAlbums(): Flow<List<Album>>
    suspend fun create(name: String): Long
    suspend fun addPhotos(albumId: Long, photoIds: List<Long>)
    suspend fun removePhotos(albumId: Long, photoIds: List<Long>)
    suspend fun delete(albumId: Long)
}

interface FilterRepository {
    fun observeCustom(): Flow<List<FilterPreset>>
    fun observeFavorites(): Flow<Set<String>>
    suspend fun saveCustom(preset: FilterPreset)
    suspend fun deleteCustom(id: String)
    suspend fun setFavorite(id: String, favorite: Boolean)
    suspend fun findAny(id: String): FilterPreset?
}

interface LightingRepository {
    fun observe(): Flow<List<LightingPreset>>
    suspend fun save(preset: LightingPreset): Long
    suspend fun delete(id: Long)
}

/** Records which camera objects were already transferred so re-connecting never imports duplicates. */
interface ImportLedger {
    suspend fun isImported(key: String): Boolean
    suspend fun markImported(key: String, photoId: Long)
}
