package com.fx3studio.data.db

import androidx.room.Dao
import androidx.room.Database
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.RawQuery
import androidx.room.RoomDatabase
import androidx.room.Transaction
import androidx.room.Upsert
import androidx.sqlite.db.SupportSQLiteQuery
import kotlinx.coroutines.flow.Flow

@Dao
interface PhotoDao {
    @RawQuery(observedEntities = [PhotoEntity::class, AlbumPhotoEntity::class])
    fun observeRaw(query: SupportSQLiteQuery): Flow<List<PhotoEntity>>

    @Query("SELECT * FROM photos ORDER BY capturedAt DESC LIMIT :limit")
    fun observeRecent(limit: Int): Flow<List<PhotoEntity>>

    @Query("SELECT COUNT(*) FROM photos")
    fun observeCount(): Flow<Int>

    @Query("SELECT * FROM photos WHERE id = :id")
    suspend fun get(id: Long): PhotoEntity?

    @Query("SELECT * FROM photos WHERE id IN (:ids)")
    suspend fun getAll(ids: List<Long>): List<PhotoEntity>

    @Query("SELECT * FROM photos ORDER BY capturedAt")
    suspend fun all(): List<PhotoEntity>

    @Query("SELECT * FROM photos WHERE customerId = :customerId")
    suspend fun byCustomer(customerId: Long): List<PhotoEntity>

    @Query("SELECT * FROM photos WHERE sessionId = :sessionId")
    suspend fun bySession(sessionId: Long): List<PhotoEntity>

    @Insert
    suspend fun insert(p: PhotoEntity): Long

    @Query("UPDATE photos SET editJson = :json WHERE id = :id")
    suspend fun setEdit(id: Long, json: String?)

    @Query("UPDATE photos SET editedPath = :path WHERE id = :id")
    suspend fun setEdited(id: Long, path: String?)

    @Query("UPDATE photos SET previewPath = :path WHERE id = :id")
    suspend fun setPreview(id: Long, path: String?)

    @Query("UPDATE photos SET workingPath = :path WHERE id = :id")
    suspend fun setWorking(id: Long, path: String?)

    @Query("UPDATE photos SET favorite = :fav WHERE id = :id")
    suspend fun setFavorite(id: Long, fav: Boolean)

    @Query("UPDATE photos SET rating = :rating WHERE id = :id")
    suspend fun setRating(id: Long, rating: Int)

    @Query("UPDATE photos SET customerId = :customerId, sessionId = :sessionId WHERE id IN (:ids)")
    suspend fun assign(ids: List<Long>, customerId: Long?, sessionId: Long?)

    @Query("UPDATE photos SET qualityScore = :score, sharpness = :sharp, dHash = :hash WHERE id = :id")
    suspend fun setQuality(id: Long, score: Float, sharp: Float, hash: Long)

    @Query("UPDATE photos SET burstId = :burst WHERE id IN (:ids)")
    suspend fun setBurst(ids: List<Long>, burst: Long?)

    @Query("UPDATE photos SET width = :w, height = :h WHERE id = :id")
    suspend fun setDimensions(id: Long, w: Int, h: Int)

    @Query("DELETE FROM photos WHERE id IN (:ids)")
    suspend fun delete(ids: List<Long>)
}

@Dao
interface CustomerDao {
    @Query(
        """SELECT c.id, c.name, c.phone, c.email, c.notes, c.createdAt,
           (SELECT COUNT(*) FROM sessions s WHERE s.customerId = c.id) AS sessionCount,
           (SELECT COUNT(*) FROM photos p WHERE p.customerId = c.id) AS photoCount
           FROM customers c
           WHERE :q = '' OR c.name LIKE '%' || :q || '%' OR c.phone LIKE '%' || :q || '%' OR c.email LIKE '%' || :q || '%'
           ORDER BY c.name COLLATE NOCASE""",
    )
    fun observe(q: String): Flow<List<CustomerStatsRow>>

    @Query("SELECT * FROM customers WHERE id = :id") suspend fun get(id: Long): CustomerEntity?
    @Query("SELECT * FROM customers") suspend fun all(): List<CustomerEntity>
    @Upsert suspend fun upsert(c: CustomerEntity): Long
    @Query("DELETE FROM customers WHERE id = :id") suspend fun delete(id: Long)

    @Query("SELECT * FROM sessions WHERE customerId = :customerId ORDER BY date DESC")
    fun observeSessions(customerId: Long): Flow<List<SessionEntity>>

    @Query(
        """SELECT s.id AS sId, s.customerId AS sCustomerId, s.title AS sTitle, s.date AS sDate, s.notes AS sNotes,
           c.id AS cId, c.name AS cName, c.phone AS cPhone, c.email AS cEmail, c.notes AS cNotes, c.createdAt AS cCreatedAt
           FROM sessions s JOIN customers c ON c.id = s.customerId ORDER BY s.date DESC LIMIT :limit""",
    )
    fun observeRecentSessions(limit: Int): Flow<List<SessionWithCustomerRow>>

    @Query("SELECT * FROM sessions WHERE id = :id") suspend fun getSession(id: Long): SessionEntity?
    @Query("SELECT * FROM sessions") suspend fun allSessions(): List<SessionEntity>
    @Upsert suspend fun upsertSession(s: SessionEntity): Long
    @Query("DELETE FROM sessions WHERE id = :id") suspend fun deleteSession(id: Long)
    @Query("DELETE FROM sessions WHERE customerId = :customerId") suspend fun deleteSessionsOf(customerId: Long)
}

@Dao
interface AlbumDao {
    @Query("SELECT * FROM albums ORDER BY name COLLATE NOCASE") fun observe(): Flow<List<AlbumEntity>>
    @Insert suspend fun insert(a: AlbumEntity): Long
    @Insert(onConflict = OnConflictStrategy.IGNORE) suspend fun add(refs: List<AlbumPhotoEntity>)
    @Query("DELETE FROM album_photos WHERE albumId = :albumId AND photoId IN (:ids)") suspend fun remove(albumId: Long, ids: List<Long>)
    @Query("DELETE FROM album_photos WHERE photoId IN (:ids)") suspend fun removePhotosEverywhere(ids: List<Long>)
    @Transaction suspend fun delete(albumId: Long) { deleteRefs(albumId); deleteAlbum(albumId) }
    @Query("DELETE FROM album_photos WHERE albumId = :albumId") suspend fun deleteRefs(albumId: Long)
    @Query("DELETE FROM albums WHERE id = :albumId") suspend fun deleteAlbum(albumId: Long)
}

@Dao
interface FilterDao {
    @Query("SELECT * FROM custom_filters ORDER BY createdAt DESC") fun observeCustom(): Flow<List<CustomFilterEntity>>
    @Query("SELECT * FROM custom_filters WHERE id = :id") suspend fun get(id: String): CustomFilterEntity?
    @Upsert suspend fun upsert(f: CustomFilterEntity)
    @Query("DELETE FROM custom_filters WHERE id = :id") suspend fun delete(id: String)
    @Query("SELECT id FROM favorite_filters") fun observeFavorites(): Flow<List<String>>
    @Insert(onConflict = OnConflictStrategy.IGNORE) suspend fun addFavorite(f: FavoriteFilterEntity)
    @Query("DELETE FROM favorite_filters WHERE id = :id") suspend fun removeFavorite(id: String)
}

@Dao
interface LightingDao {
    @Query("SELECT * FROM lighting_presets ORDER BY updatedAt DESC") fun observe(): Flow<List<LightingPresetEntity>>
    @Upsert suspend fun upsert(p: LightingPresetEntity): Long
    @Query("DELETE FROM lighting_presets WHERE id = :id") suspend fun delete(id: Long)
}

@Dao
interface LedgerDao {
    @Query("SELECT COUNT(*) FROM imported_objects WHERE `key` = :key") suspend fun count(key: String): Int
    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun insert(e: ImportedObjectEntity)
    @Query("DELETE FROM imported_objects WHERE photoId IN (:ids)") suspend fun forget(ids: List<Long>)
}

@Dao
interface AiUsageDao {
    @Insert suspend fun insert(e: AiUsageEntity): Long

    @Query("SELECT * FROM ai_usage WHERE timestamp >= :from ORDER BY timestamp DESC LIMIT 500")
    fun observeSince(from: Long): Flow<List<AiUsageEntity>>

    @Query(
        """SELECT provider, model, COUNT(*) AS requests, SUM(CASE WHEN ok THEN 0 ELSE 1 END) AS errors,
           COALESCE(SUM(inputTokens), 0) AS inputTokens, COALESCE(SUM(outputTokens), 0) AS outputTokens,
           COALESCE(SUM(costUsd), 0) AS knownCostUsd, SUM(CASE WHEN costUsd IS NULL THEN 1 ELSE 0 END) AS unknownCostRequests,
           AVG(durationMs) AS avgDurationMs, MAX(CASE WHEN ok THEN timestamp END) AS lastSuccess
           FROM ai_usage WHERE timestamp >= :from AND timestamp < :to GROUP BY provider, model ORDER BY provider""",
    )
    fun observeSummary(from: Long, to: Long): Flow<List<AiUsageSummaryRow>>

    @Query("SELECT COALESCE(SUM(costUsd), 0) FROM ai_usage WHERE timestamp >= :from AND timestamp < :to AND (:provider = '' OR provider = :provider)")
    suspend fun knownCost(from: Long, to: Long, provider: String): Double

    @Query("SELECT MAX(timestamp) FROM ai_usage WHERE ok = 1 AND provider = :provider")
    fun observeLastSuccess(provider: String): Flow<Long?>
}

@Database(
    entities = [
        CustomerEntity::class, SessionEntity::class, PhotoEntity::class, AlbumEntity::class, AlbumPhotoEntity::class,
        CustomFilterEntity::class, FavoriteFilterEntity::class, LightingPresetEntity::class, ImportedObjectEntity::class, AiUsageEntity::class,
        SessionTypeEntity::class, BookingEntity::class, ServiceItemEntity::class, InvoiceEntity::class, InvoiceItemEntity::class,
        PaymentEntity::class, StudioProfileEntity::class, DeliveryShareEntity::class, CustomerSelectionEntity::class,
        WorkflowStateEntity::class, BatchJobEntity::class, BatchItemEntity::class, PrintJobEntity::class, LutEntity::class,
    ],
    version = 3,
    autoMigrations = [androidx.room.AutoMigration(from = 2, to = 3)],
    exportSchema = true,
)
abstract class StudioDatabase : RoomDatabase() {
    abstract fun photos(): PhotoDao
    abstract fun customers(): CustomerDao
    abstract fun albums(): AlbumDao
    abstract fun filters(): FilterDao
    abstract fun lighting(): LightingDao
    abstract fun ledger(): LedgerDao
    abstract fun aiUsage(): AiUsageDao
    abstract fun bookings(): BookingDao
    abstract fun invoices(): InvoiceDao
    abstract fun delivery(): DeliveryDao
    abstract fun workflow(): WorkflowDao
    abstract fun batch(): BatchDao
    abstract fun prints(): PrintDao
    abstract fun luts(): LutDao

    companion object {
        /** v1 -> v2: adds the AI usage table. Existing photos, customers and edits are untouched. */
        val MIGRATION_1_2 = object : androidx.room.migration.Migration(1, 2) {
            override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `ai_usage` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `timestamp` INTEGER NOT NULL, " +
                        "`provider` TEXT NOT NULL, `model` TEXT NOT NULL, `task` TEXT NOT NULL, `inputTokens` INTEGER, `outputTokens` INTEGER, " +
                        "`costUsd` REAL, `durationMs` INTEGER NOT NULL, `ok` INTEGER NOT NULL, `error` TEXT)",
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_ai_usage_timestamp` ON `ai_usage` (`timestamp`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_ai_usage_provider` ON `ai_usage` (`provider`)")
            }
        }
    }
}
