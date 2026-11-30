package com.fx3studio.data.repo

import android.graphics.BitmapFactory
import android.os.StatFs
import androidx.exifinterface.media.ExifInterface
import androidx.sqlite.db.SimpleSQLiteQuery
import com.fx3studio.data.db.AlbumPhotoEntity
import com.fx3studio.data.db.CustomFilterEntity
import com.fx3studio.data.db.CustomerEntity
import com.fx3studio.data.db.FavoriteFilterEntity
import com.fx3studio.data.db.ImportedObjectEntity
import com.fx3studio.data.db.LightingPresetEntity
import com.fx3studio.data.db.PhotoEntity
import com.fx3studio.data.db.SessionEntity
import com.fx3studio.data.db.StudioDatabase
import com.fx3studio.data.files.FileStore
import com.fx3studio.domain.filters.FilterCatalog
import com.fx3studio.domain.filters.FilterCategory
import com.fx3studio.domain.filters.FilterPreset
import com.fx3studio.domain.imaging.EditDocument
import com.fx3studio.domain.imaging.EditParams
import com.fx3studio.domain.model.Album
import com.fx3studio.domain.model.Customer
import com.fx3studio.domain.model.CustomerWithStats
import com.fx3studio.domain.model.LightingPreset
import com.fx3studio.domain.model.Photo
import com.fx3studio.domain.model.StudioSession
import com.fx3studio.domain.raw.FileSource
import com.fx3studio.domain.raw.RawPreviewExtractor
import com.fx3studio.domain.repository.AlbumRepository
import com.fx3studio.domain.repository.CustomerRepository
import com.fx3studio.domain.repository.FilterRepository
import com.fx3studio.domain.repository.ImportLedger
import com.fx3studio.domain.repository.LightingRepository
import com.fx3studio.domain.repository.NewPhoto
import com.fx3studio.domain.repository.PhotoFilter
import com.fx3studio.domain.repository.PhotoQuery
import com.fx3studio.domain.repository.PhotoRepository
import com.fx3studio.domain.repository.StorageStats
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.io.InputStream
import java.io.OutputStream

class PhotoRepositoryImpl(
    private val db: StudioDatabase,
    private val files: FileStore,
    private val secureDeleteEnabled: () -> Boolean = { true },
    private val clock: () -> Long = System::currentTimeMillis,
) : PhotoRepository {
    private val dao = db.photos()

    override fun observe(query: PhotoQuery): Flow<List<Photo>> {
        val sql = StringBuilder("SELECT p.* FROM photos p")
        val args = mutableListOf<Any>()
        query.albumId?.let { sql.append(" JOIN album_photos ap ON ap.photoId = p.id AND ap.albumId = ?"); args.add(it) }
        sql.append(" WHERE 1=1")
        if (query.text.isNotBlank()) {
            sql.append(" AND (p.fileName LIKE ? OR p.tags LIKE ? OR p.customerId IN (SELECT id FROM customers WHERE name LIKE ?))")
            val like = "%${query.text.trim()}%"; args += like; args += like; args += like
        }
        when (query.filter) {
            PhotoFilter.ALL -> {}
            PhotoFilter.FAVORITES -> sql.append(" AND p.favorite = 1")
            PhotoFilter.EDITED -> sql.append(" AND (p.editJson IS NOT NULL OR p.workingPath IS NOT NULL OR p.editedPath IS NOT NULL)")
            PhotoFilter.RAW -> sql.append(" AND p.isRaw = 1")
            PhotoFilter.UNASSIGNED -> sql.append(" AND p.customerId IS NULL")
        }
        query.customerId?.let { sql.append(" AND p.customerId = ?"); args.add(it) }
        query.sessionId?.let { sql.append(" AND p.sessionId = ?"); args.add(it) }
        sql.append(" ORDER BY p.capturedAt DESC")
        return dao.observeRaw(SimpleSQLiteQuery(sql.toString(), args.toTypedArray())).map { l -> l.map { it.toDomain() } }
    }

    override fun observeRecent(limit: Int) = dao.observeRecent(limit).map { l -> l.map { it.toDomain() } }
    override fun observeCount() = dao.observeCount()
    override suspend fun get(id: Long) = dao.get(id)?.toDomain()

    override suspend fun importOriginal(meta: NewPhoto, writer: suspend (OutputStream) -> Unit): Photo {
        val tmp = withContext(Dispatchers.IO) { files.newTempFile("import") }
        try {
            tmp.outputStream().buffered(256 * 1024).use { writer(it) }
        } catch (t: Throwable) {
            tmp.delete() // never keep a partial original
            throw t
        }
        return withContext(Dispatchers.IO) { commit(tmp, meta) }
    }

    override suspend fun importFromStream(meta: NewPhoto, input: InputStream): Photo =
        importOriginal(meta) { out -> withContext(Dispatchers.IO) { input.copyTo(out, 256 * 1024) } }

    private suspend fun commit(tmp: File, meta: NewPhoto): Photo {
        if (tmp.length() == 0L) { tmp.delete(); throw IllegalStateException("Empty file received for ${meta.fileName}") }
        val target = files.originalTarget(meta.fileName, meta.capturedAt)
        if (!tmp.renameTo(target)) { tmp.copyTo(target); tmp.delete() }
        target.setReadOnly() // originals are never modified
        val isRaw = RawPreviewExtractor.isRawFileName(meta.fileName) || meta.mimeType.contains("arw") || meta.mimeType.contains("dng")
        val entity = PhotoEntity(
            originalPath = target.absolutePath, previewPath = null, workingPath = null, editedPath = null,
            fileName = target.name, mimeType = meta.mimeType, isRaw = isRaw, width = 0, height = 0, sizeBytes = target.length(),
            capturedAt = meta.capturedAt, importedAt = clock(), customerId = meta.customerId, sessionId = meta.sessionId,
            favorite = false, rating = 0, editJson = null, qualityScore = null, sharpness = null, dHash = null, burstId = null,
            source = meta.source.name, tags = "",
        )
        val id = dao.insert(entity)
        var preview: String? = null
        if (isRaw) {
            runCatching {
                FileSource(target).use { src -> RawPreviewExtractor.extractLargest(src) }?.let { jpeg ->
                    val f = files.previewFile(id); f.writeBytes(jpeg); preview = f.absolutePath
                }
            }
        }
        val display = File(preview ?: target.absolutePath)
        val (w, h) = readDimensions(display)
        db.photos().setDimensions(id, w, h)
        if (preview != null) dao.setPreview(id, preview)
        return dao.get(id)!!.toDomain()
    }

    private fun readDimensions(f: File): Pair<Int, Int> = runCatching {
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(f.absolutePath, o)
        var w = o.outWidth; var h = o.outHeight
        val orientation = runCatching { ExifInterface(f).getAttributeInt(ExifInterface.TAG_ORIENTATION, 1) }.getOrDefault(1)
        if (orientation in 5..8) { val t = w; w = h; h = t }
        (w.coerceAtLeast(0)) to (h.coerceAtLeast(0))
    }.getOrDefault(0 to 0)

    override suspend fun saveEdit(photoId: Long, doc: EditDocument) {
        val neutral = doc.params == EditParams() && doc.filterId == null
        dao.setEdit(photoId, if (neutral) null else doc.toJson())
    }
    override suspend fun setEditedOutput(photoId: Long, path: String?) {
        dao.get(photoId)?.editedPath?.takeIf { it != path }?.let { FileStore.secureDelete(File(it), false) }
        dao.setEdited(photoId, path)
    }
    override suspend fun setWorkingBase(photoId: Long, path: String?) {
        dao.get(photoId)?.workingPath?.takeIf { it != path }?.let { FileStore.secureDelete(File(it), false) }
        dao.setWorking(photoId, path)
    }
    override suspend fun setFavorite(photoId: Long, favorite: Boolean) = dao.setFavorite(photoId, favorite)
    override suspend fun setRating(photoId: Long, rating: Int) = dao.setRating(photoId, rating.coerceIn(0, 5))
    override suspend fun assign(photoIds: List<Long>, customerId: Long?, sessionId: Long?) = dao.assign(photoIds, customerId, sessionId)
    override suspend fun updateQuality(photoId: Long, score: Float, sharpness: Float, dHash: Long) = dao.setQuality(photoId, score, sharpness, dHash)
    override suspend fun setBurst(photoIds: List<Long>, burstId: Long?) = dao.setBurst(photoIds, burstId)
    override suspend fun updateDimensions(photoId: Long, width: Int, height: Int) = dao.setDimensions(photoId, width, height)

    override suspend fun deleteSecurely(photoIds: List<Long>) = withContext(Dispatchers.IO) {
        if (photoIds.isEmpty()) return@withContext
        val overwrite = secureDeleteEnabled()
        for (p in dao.getAll(photoIds)) {
            listOf(p.originalPath, p.previewPath, p.workingPath, p.editedPath).forEach { path -> path?.let { FileStore.secureDelete(File(it), overwrite) } }
        }
        db.albums().removePhotosEverywhere(photoIds)
        db.ledger().forget(photoIds)
        dao.delete(photoIds)
    }

    override suspend fun storageStats(): StorageStats = withContext(Dispatchers.IO) {
        val free = runCatching { StatFs(files.root.absolutePath).availableBytes }.getOrDefault(files.root.usableSpace)
        StorageStats(dao.all().size, files.sizeOf(files.originals), files.sizeOf(files.previews) + files.sizeOf(files.derived), free)
    }

    override fun newDerivedFile(photoId: Long, suffix: String, ext: String): File = files.derivedFile(photoId, suffix, ext)
}

class CustomerRepositoryImpl(private val db: StudioDatabase, private val photos: PhotoRepository) : CustomerRepository {
    private val dao = db.customers()

    override fun observeCustomers(search: String): Flow<List<CustomerWithStats>> = dao.observe(search.trim()).map { rows ->
        rows.map { CustomerWithStats(Customer(it.id, it.name, it.phone, it.email, it.notes, it.createdAt), it.sessionCount, it.photoCount) }
    }
    override fun observeSessions(customerId: Long) = dao.observeSessions(customerId).map { l -> l.map { it.toDomain() } }
    override fun observeRecentSessions(limit: Int) = dao.observeRecentSessions(limit).map { rows ->
        rows.map { StudioSession(it.sId, it.sCustomerId, it.sTitle, it.sDate, it.sNotes) to Customer(it.cId, it.cName, it.cPhone, it.cEmail, it.cNotes, it.cCreatedAt) }
    }
    override suspend fun getCustomer(id: Long) = dao.get(id)?.toDomain()
    override suspend fun getSession(id: Long) = dao.getSession(id)?.toDomain()
    override suspend fun upsertCustomer(customer: Customer): Long {
        require(customer.name.isNotBlank()) { "Customer name is required" }
        val r = dao.upsert(CustomerEntity.from(customer.copy(name = customer.name.trim())))
        return if (customer.id != 0L) customer.id else r
    }
    override suspend fun upsertSession(session: StudioSession): Long {
        val r = dao.upsertSession(SessionEntity.from(session))
        return if (session.id != 0L) session.id else r
    }
    override suspend fun deleteSession(sessionId: Long) {
        // Photos stay in the library but are detached from the deleted session.
        db.photos().bySession(sessionId).map { it.id }.takeIf { it.isNotEmpty() }?.let { ids ->
            val first = db.photos().get(ids.first())
            db.photos().assign(ids, first?.customerId, null)
        }
        dao.deleteSession(sessionId)
    }
    override suspend fun deleteCustomerSecurely(customerId: Long) {
        photos.deleteSecurely(db.photos().byCustomer(customerId).map { it.id })
        dao.deleteSessionsOf(customerId)
        dao.delete(customerId)
    }
}

class AlbumRepositoryImpl(private val db: StudioDatabase, private val clock: () -> Long = System::currentTimeMillis) : AlbumRepository {
    override fun observeAlbums(): Flow<List<Album>> = db.albums().observe().map { l -> l.map { it.toDomain() } }
    override suspend fun create(name: String) = db.albums().insert(com.fx3studio.data.db.AlbumEntity(name = name.trim(), createdAt = clock()))
    override suspend fun addPhotos(albumId: Long, photoIds: List<Long>) = db.albums().add(photoIds.map { AlbumPhotoEntity(albumId, it) })
    override suspend fun removePhotos(albumId: Long, photoIds: List<Long>) = db.albums().remove(albumId, photoIds)
    override suspend fun delete(albumId: Long) = db.albums().delete(albumId)
}

private val json = Json { ignoreUnknownKeys = true; encodeDefaults = false }

class FilterRepositoryImpl(private val db: StudioDatabase, private val clock: () -> Long = System::currentTimeMillis) : FilterRepository {
    private val dao = db.filters()
    override fun observeCustom(): Flow<List<FilterPreset>> = dao.observeCustom().map { l -> l.mapNotNull { it.toPreset() } }
    override fun observeFavorites(): Flow<Set<String>> = dao.observeFavorites().map { it.toSet() }
    override suspend fun saveCustom(preset: FilterPreset) = dao.upsert(
        CustomFilterEntity(preset.id, preset.name, FilterCategory.CUSTOM.name, json.encodeToString(preset.params), clock()),
    )
    override suspend fun deleteCustom(id: String) { dao.delete(id); dao.removeFavorite(id) }
    override suspend fun setFavorite(id: String, favorite: Boolean) = if (favorite) dao.addFavorite(FavoriteFilterEntity(id)) else dao.removeFavorite(id)
    override suspend fun findAny(id: String): FilterPreset? = FilterCatalog.find(id) ?: dao.get(id)?.toPreset()

    private fun CustomFilterEntity.toPreset() = runCatching {
        FilterPreset(id, name, FilterCategory.CUSTOM, json.decodeFromString<EditParams>(paramsJson), builtIn = false)
    }.getOrNull()
}

class LightingRepositoryImpl(private val db: StudioDatabase, private val clock: () -> Long = System::currentTimeMillis) : LightingRepository {
    override fun observe(): Flow<List<LightingPreset>> = db.lighting().observe().map { l ->
        l.mapNotNull { e -> runCatching { json.decodeFromString<LightingPreset>(e.json).copy(id = e.id, name = e.name) }.getOrNull() }
    }
    override suspend fun save(preset: LightingPreset): Long {
        val r = db.lighting().upsert(LightingPresetEntity(preset.id, preset.name, json.encodeToString(preset), clock()))
        return if (preset.id != 0L) preset.id else r
    }
    override suspend fun delete(id: Long) = db.lighting().delete(id)
}

class RoomImportLedger(private val db: StudioDatabase, private val clock: () -> Long = System::currentTimeMillis) : ImportLedger {
    override suspend fun isImported(key: String) = db.ledger().count(key) > 0
    override suspend fun markImported(key: String, photoId: Long) = db.ledger().insert(ImportedObjectEntity(key, photoId, clock()))
}
