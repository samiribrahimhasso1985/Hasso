package com.fx3studio.data.backup

import com.fx3studio.data.db.AlbumPhotoEntity
import com.fx3studio.data.db.CustomerEntity
import com.fx3studio.data.db.SessionEntity
import com.fx3studio.data.db.StudioDatabase
import com.fx3studio.domain.model.PhotoSource
import com.fx3studio.domain.repository.NewPhoto
import com.fx3studio.domain.repository.PhotoRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

@Serializable data class BackupCustomer(val id: Long, val name: String, val phone: String, val email: String, val notes: String, val createdAt: Long)
@Serializable data class BackupSession(val id: Long, val customerId: Long, val title: String, val date: Long, val notes: String)
@Serializable data class BackupPhoto(
    val id: Long, val entry: String?, val fileName: String, val mimeType: String, val capturedAt: Long,
    val customerId: Long?, val sessionId: Long?, val favorite: Boolean, val rating: Int, val editJson: String?, val tags: String, val source: String,
)
@Serializable data class BackupManifest(
    val format: String = "fx3studio.backup", val version: Int = 1, val createdAt: Long,
    val customers: List<BackupCustomer>, val sessions: List<BackupSession>, val photos: List<BackupPhoto>,
)

data class BackupResult(val customers: Int, val sessions: Int, val photos: Int)

/** Writes/reads a ZIP backup (manifest.json + originals). Used with Storage Access Framework streams. */
class BackupManager(private val db: StudioDatabase, private val photos: PhotoRepository, private val clock: () -> Long = System::currentTimeMillis) {
    private val json = Json { ignoreUnknownKeys = true; prettyPrint = false }

    suspend fun backup(out: OutputStream, includeOriginals: Boolean): BackupResult = withContext(Dispatchers.IO) {
        val customers = db.customers().all()
        val sessions = db.customers().allSessions()
        val all = db.photos().all()
        ZipOutputStream(out.buffered()).use { zip ->
            val bp = all.map { p ->
                val entry = if (includeOriginals && File(p.originalPath).exists()) "originals/${p.id}_${p.fileName}" else null
                BackupPhoto(p.id, entry, p.fileName, p.mimeType, p.capturedAt, p.customerId, p.sessionId, p.favorite, p.rating, p.editJson, p.tags, p.source)
            }
            val manifest = BackupManifest(
                createdAt = clock(),
                customers = customers.map { BackupCustomer(it.id, it.name, it.phone, it.email, it.notes, it.createdAt) },
                sessions = sessions.map { BackupSession(it.id, it.customerId, it.title, it.date, it.notes) },
                photos = bp,
            )
            zip.putNextEntry(ZipEntry("manifest.json")); zip.write(json.encodeToString(manifest).toByteArray()); zip.closeEntry()
            for (p in bp) {
                val e = p.entry ?: continue
                val src = all.first { it.id == p.id }.originalPath
                zip.putNextEntry(ZipEntry(e)); File(src).inputStream().use { it.copyTo(zip) }; zip.closeEntry()
            }
        }
        BackupResult(customers.size, sessions.size, all.size)
    }

    /** Restores a backup into the current library (ids are remapped; nothing existing is overwritten). */
    suspend fun restore(input: InputStream): BackupResult = withContext(Dispatchers.IO) {
        var manifest: BackupManifest? = null
        val staged = HashMap<String, File>()
        val stageDir = File.createTempFile("restore", "").also { it.delete(); it.mkdirs() }
        try {
            ZipInputStream(input.buffered()).use { zip ->
                while (true) {
                    val e = zip.nextEntry ?: break
                    if (e.isDirectory || e.name.contains("..")) continue
                    if (e.name == "manifest.json") manifest = json.decodeFromString<BackupManifest>(zip.readBytes().decodeToString())
                    else { val f = File(stageDir, staged.size.toString()); f.outputStream().use { zip.copyTo(it) }; staged[e.name] = f }
                }
            }
            val m = manifest ?: throw IllegalArgumentException("Not an FX3 Studio backup (manifest missing)")
            require(m.format == "fx3studio.backup") { "Unknown backup format" }
            val customerMap = HashMap<Long, Long>()
            for (c in m.customers) customerMap[c.id] = db.customers().upsert(CustomerEntity(0, c.name, c.phone, c.email, c.notes, c.createdAt))
            val sessionMap = HashMap<Long, Long>()
            for (s in m.sessions) {
                val cid = customerMap[s.customerId] ?: continue
                sessionMap[s.id] = db.customers().upsertSession(SessionEntity(0, cid, s.title, s.date, s.notes))
            }
            var restored = 0
            for (p in m.photos) {
                val f = p.entry?.let { staged[it] } ?: continue
                val photo = f.inputStream().use {
                    photos.importFromStream(NewPhoto(p.fileName, p.mimeType, p.capturedAt,
                        runCatching { PhotoSource.valueOf(p.source) }.getOrDefault(PhotoSource.IMPORT),
                        p.customerId?.let(customerMap::get), p.sessionId?.let(sessionMap::get)), it)
                }
                if (p.favorite) photos.setFavorite(photo.id, true)
                if (p.rating > 0) photos.setRating(photo.id, p.rating)
                if (p.editJson != null) db.photos().setEdit(photo.id, p.editJson)
                restored++
            }
            BackupResult(customerMap.size, sessionMap.size, restored)
        } finally {
            stageDir.deleteRecursively()
        }
    }

    @Suppress("unused") private fun unused(a: AlbumPhotoEntity) = a
}
