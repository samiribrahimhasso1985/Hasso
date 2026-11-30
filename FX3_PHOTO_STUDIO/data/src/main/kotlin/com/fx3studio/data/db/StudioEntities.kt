package com.fx3studio.data.db

import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Index
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow

// ------------------------------------------------------------------ Booking
@Entity(tableName = "session_types")
data class SessionTypeEntity(@PrimaryKey(autoGenerate = true) val id: Long = 0, val name: String, val durationMinutes: Int, val priceCents: Long, val description: String = "")

@Entity(tableName = "bookings", indices = [Index("customerId"), Index("startAt")])
data class BookingEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val customerId: Long,
    val sessionTypeId: Long?,
    val startAt: Long,
    val endAt: Long,
    /** REQUESTED, CONFIRMED, COMPLETED, CANCELLED, NO_SHOW */
    val status: String,
    val notes: String = "",
    val reminderMinutesBefore: Int = 60,
    val studioSessionId: Long? = null,
)

// ------------------------------------------------------------------ Invoices
@Entity(tableName = "service_items")
data class ServiceItemEntity(@PrimaryKey(autoGenerate = true) val id: Long = 0, val name: String, val unitPriceCents: Long, val taxRateBp: Int, val unit: String = "Stk")

@Entity(tableName = "invoices", indices = [Index(value = ["number"], unique = true), Index("customerId")])
data class InvoiceEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val number: String,
    val customerId: Long,
    val bookingId: Long? = null,
    val sessionId: Long? = null,
    val issueDate: Long,
    val serviceDate: Long,
    val dueDate: Long,
    /** DRAFT, ISSUED, PARTIAL, PAID, CANCELLED */
    val status: String,
    val discountBp: Int = 0,
    val discountCents: Long = 0,
    val notes: String = "",
    val currency: String = "EUR",
    val smallBusiness: Boolean = false,
    val pdfPath: String? = null,
)

@Entity(tableName = "invoice_items", indices = [Index("invoiceId")])
data class InvoiceItemEntity(@PrimaryKey(autoGenerate = true) val id: Long = 0, val invoiceId: Long, val description: String, val quantityMilli: Long, val unitPriceCents: Long, val taxRateBp: Int)

@Entity(tableName = "payments", indices = [Index("invoiceId")])
data class PaymentEntity(@PrimaryKey(autoGenerate = true) val id: Long = 0, val invoiceId: Long, val amountCents: Long, val date: Long, val method: String, val note: String = "")

/** Single-row studio profile (invoice header, tax numbers, numbering) stored as JSON. */
@Entity(tableName = "studio_profile")
data class StudioProfileEntity(@PrimaryKey val id: Int = 1, val json: String)

// ------------------------------------------------------------------ Delivery & customer selection
@Entity(tableName = "delivery_shares", indices = [Index("customerId")])
data class DeliveryShareEntity(
    @PrimaryKey val token: String,
    val label: String,
    val customerId: Long?,
    val sessionId: Long?,
    val photoIds: String,
    val createdAt: Long,
    val expiresAt: Long,
    val passwordHash: String?,
    val allowDownload: Boolean,
    val allowSelection: Boolean,
    val revoked: Boolean = false,
    val downloads: Int = 0,
)

@Entity(tableName = "customer_selections", primaryKeys = ["token", "photoId"])
data class CustomerSelectionEntity(
    val token: String,
    val photoId: Long,
    val selected: Boolean,
    val favorite: Boolean,
    val retouchRequest: String,
    /** Customer final approval of this photo. */
    val approved: Boolean,
    /** Photographer approval / done flag for retouch request. */
    val photographerApproved: Boolean = false,
    val updatedAt: Long,
)

// ------------------------------------------------------------------ Workflow, batch, print, LUT
@Entity(tableName = "session_workflow")
data class WorkflowStateEntity(@PrimaryKey val sessionId: Long, val stage: String, val completedStages: String, val dataJson: String, val updatedAt: Long)

@Entity(tableName = "batch_jobs")
data class BatchJobEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val name: String,
    val createdAt: Long,
    /** QUEUED, RUNNING, PAUSED, DONE, FAILED, CANCELLED */
    val status: String,
    val operationsJson: String,
    val total: Int,
    val done: Int = 0,
    val failed: Int = 0,
)

@Entity(tableName = "batch_items", indices = [Index("jobId")])
data class BatchItemEntity(@PrimaryKey(autoGenerate = true) val id: Long = 0, val jobId: Long, val photoId: Long, val status: String = "PENDING", val error: String? = null, val output: String? = null)

@Entity(tableName = "print_jobs")
data class PrintJobEntity(@PrimaryKey(autoGenerate = true) val id: Long = 0, val timestamp: Long, val photoIds: String, val paper: String, val layout: String, val copies: Int, val pages: Int, val quality: String, val status: String)

@Entity(tableName = "luts")
data class LutEntity(@PrimaryKey val id: String, val name: String, val path: String, val size: Int, val createdAt: Long)

// ------------------------------------------------------------------ DAOs
@Dao interface BookingDao {
    @Query("SELECT * FROM session_types ORDER BY name") fun observeTypes(): Flow<List<SessionTypeEntity>>
    @Upsert suspend fun upsertType(t: SessionTypeEntity): Long
    @Query("DELETE FROM session_types WHERE id = :id") suspend fun deleteType(id: Long)
    @Query("SELECT * FROM bookings WHERE startAt < :to AND endAt > :from ORDER BY startAt") fun observeRange(from: Long, to: Long): Flow<List<BookingEntity>>
    @Query("SELECT * FROM bookings WHERE customerId = :customerId ORDER BY startAt DESC") fun observeForCustomer(customerId: Long): Flow<List<BookingEntity>>
    @Query("SELECT * FROM bookings WHERE id = :id") suspend fun get(id: Long): BookingEntity?
    @Query("SELECT * FROM bookings WHERE startAt < :to AND endAt > :from AND status != 'CANCELLED' AND id != :exclude") suspend fun overlapping(from: Long, to: Long, exclude: Long): List<BookingEntity>
    @Upsert suspend fun upsert(b: BookingEntity): Long
    @Query("DELETE FROM bookings WHERE id = :id") suspend fun delete(id: Long)
}

@Dao interface InvoiceDao {
    @Query("SELECT * FROM service_items ORDER BY name") fun observeServices(): Flow<List<ServiceItemEntity>>
    @Upsert suspend fun upsertService(s: ServiceItemEntity): Long
    @Query("DELETE FROM service_items WHERE id = :id") suspend fun deleteService(id: Long)
    @Query("SELECT * FROM invoices ORDER BY issueDate DESC, id DESC") fun observeInvoices(): Flow<List<InvoiceEntity>>
    @Query("SELECT * FROM invoices WHERE id = :id") suspend fun get(id: Long): InvoiceEntity?
    @Query("SELECT * FROM invoices WHERE issueDate >= :from AND issueDate < :to") suspend fun inRange(from: Long, to: Long): List<InvoiceEntity>
    @Insert suspend fun insert(i: InvoiceEntity): Long
    @Upsert suspend fun upsert(i: InvoiceEntity): Long
    @Query("SELECT * FROM invoice_items WHERE invoiceId = :invoiceId ORDER BY id") suspend fun items(invoiceId: Long): List<InvoiceItemEntity>
    @Query("SELECT * FROM invoice_items WHERE invoiceId = :invoiceId ORDER BY id") fun observeItems(invoiceId: Long): Flow<List<InvoiceItemEntity>>
    @Upsert suspend fun upsertItem(i: InvoiceItemEntity): Long
    @Query("DELETE FROM invoice_items WHERE id = :id") suspend fun deleteItem(id: Long)
    @Query("SELECT * FROM payments WHERE invoiceId = :invoiceId ORDER BY date") suspend fun payments(invoiceId: Long): List<PaymentEntity>
    @Query("SELECT * FROM payments WHERE invoiceId = :invoiceId ORDER BY date") fun observePayments(invoiceId: Long): Flow<List<PaymentEntity>>
    @Query("SELECT * FROM payments WHERE date >= :from AND date < :to") suspend fun paymentsInRange(from: Long, to: Long): List<PaymentEntity>
    @Insert suspend fun insertPayment(p: PaymentEntity): Long
    @Query("DELETE FROM payments WHERE id = :id") suspend fun deletePayment(id: Long)
    @Query("SELECT * FROM studio_profile WHERE id = 1") suspend fun profile(): StudioProfileEntity?
    @Upsert suspend fun saveProfile(p: StudioProfileEntity)
}

@Dao interface DeliveryDao {
    @Query("SELECT * FROM delivery_shares ORDER BY createdAt DESC") fun observeShares(): Flow<List<DeliveryShareEntity>>
    @Query("SELECT * FROM delivery_shares WHERE token = :token") suspend fun get(token: String): DeliveryShareEntity?
    @Insert suspend fun insert(s: DeliveryShareEntity)
    @Query("UPDATE delivery_shares SET revoked = 1 WHERE token = :token") suspend fun revoke(token: String)
    @Query("UPDATE delivery_shares SET downloads = downloads + 1 WHERE token = :token") suspend fun countDownload(token: String)
    @Query("SELECT * FROM customer_selections WHERE token = :token") suspend fun selections(token: String): List<CustomerSelectionEntity>
    @Query("SELECT * FROM customer_selections WHERE token = :token") fun observeSelections(token: String): Flow<List<CustomerSelectionEntity>>
    @Upsert suspend fun upsertSelection(s: CustomerSelectionEntity)
}

@Dao interface WorkflowDao {
    @Query("SELECT * FROM session_workflow WHERE sessionId = :sessionId") suspend fun get(sessionId: Long): WorkflowStateEntity?
    @Query("SELECT * FROM session_workflow WHERE sessionId = :sessionId") fun observe(sessionId: Long): Flow<WorkflowStateEntity?>
    @Query("SELECT * FROM session_workflow ORDER BY updatedAt DESC LIMIT 20") fun observeRecent(): Flow<List<WorkflowStateEntity>>
    @Upsert suspend fun save(s: WorkflowStateEntity)
}

@Dao interface BatchDao {
    @Query("SELECT * FROM batch_jobs ORDER BY createdAt DESC") fun observeJobs(): Flow<List<BatchJobEntity>>
    @Query("SELECT * FROM batch_jobs WHERE id = :id") suspend fun job(id: Long): BatchJobEntity?
    @Insert suspend fun insertJob(j: BatchJobEntity): Long
    @Insert suspend fun insertItems(items: List<BatchItemEntity>)
    @Query("UPDATE batch_jobs SET status = :status WHERE id = :id") suspend fun setStatus(id: Long, status: String)
    @Query("SELECT * FROM batch_items WHERE jobId = :jobId AND status = 'PENDING' ORDER BY id LIMIT 1") suspend fun nextPending(jobId: Long): BatchItemEntity?
    @Query("SELECT * FROM batch_items WHERE jobId = :jobId ORDER BY id") fun observeItems(jobId: Long): Flow<List<BatchItemEntity>>
    @Query("UPDATE batch_items SET status = :status, error = :error, output = :output WHERE id = :id") suspend fun setItem(id: Long, status: String, error: String?, output: String?)
    @Query("UPDATE batch_items SET status = 'PENDING', error = NULL WHERE jobId = :jobId AND status = 'FAILED'") suspend fun retryFailed(jobId: Long)
    @Transaction suspend fun refreshCounts(jobId: Long) { updateCounts(jobId) }
    @Query("UPDATE batch_jobs SET done = (SELECT COUNT(*) FROM batch_items WHERE jobId = :jobId AND status = 'DONE'), failed = (SELECT COUNT(*) FROM batch_items WHERE jobId = :jobId AND status = 'FAILED') WHERE id = :jobId")
    suspend fun updateCounts(jobId: Long)
}

@Dao interface PrintDao {
    @Insert suspend fun insert(p: PrintJobEntity): Long
    @Query("SELECT * FROM print_jobs ORDER BY timestamp DESC LIMIT 200") fun observe(): Flow<List<PrintJobEntity>>
    @Query("UPDATE print_jobs SET status = :status WHERE id = :id") suspend fun setStatus(id: Long, status: String)
}

@Dao interface LutDao {
    @Query("SELECT * FROM luts ORDER BY name") fun observe(): Flow<List<LutEntity>>
    @Query("SELECT * FROM luts WHERE id = :id") suspend fun get(id: String): LutEntity?
    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun insert(l: LutEntity)
    @Query("DELETE FROM luts WHERE id = :id") suspend fun delete(id: String)
}
