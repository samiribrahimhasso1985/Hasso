package com.fx3studio.ptp

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.IOException
import java.io.OutputStream

/** Raw USB pipe abstraction (bulk in/out + interrupt in). Implemented over Android USB Host in :core-usb. */
interface PtpTransport {
    /** Max packet size of the bulk-in endpoint, used to size reads. */
    val maxPacketSize: Int
    /** Writes all bytes or throws [IOException]. */
    fun bulkOut(data: ByteArray, timeoutMs: Int)
    /** Reads up to [buffer].size bytes; returns count (0 for a zero-length packet) or throws [IOException]. */
    fun bulkIn(buffer: ByteArray, timeoutMs: Int): Int
    /** Reads an event container; returns byte count, or -1 on timeout / no event. */
    fun interruptIn(buffer: ByteArray, timeoutMs: Int): Int
    val isOpen: Boolean
    fun close()
}

/** Thrown when the USB link breaks (cable removed, device reset). Distinct from protocol-level errors. */
class PtpDisconnectedException(message: String, cause: Throwable? = null) : IOException(message, cause)

class PtpResponseException(val code: Int, val operation: Int) :
    Exception("PTP 0x%04X failed: %s".format(operation, PtpResponse.name(code)))

data class PtpResult(val code: Int, val params: List<Long>, val data: ByteArray?) {
    val ok get() = code == PtpResponse.OK
    fun requireOk(op: Int): PtpResult { if (!ok) throw PtpResponseException(code, op); return this }
}

/**
 * Executes PTP transactions over a [PtpTransport]. Thread-safe: one transaction at a time (a mutex),
 * which also prevents interleaving between live view polling, property polling and file transfer.
 */
class PtpSession(private val transport: PtpTransport, private val timeoutMs: Int = 5000) {
    private val mutex = Mutex()
    private var nextTransactionId = 1L
    var sessionOpen = false
        private set

    /** Bytes read beyond the current container (e.g. response glued to the data phase). */
    private var pending: ByteArray = ByteArray(0)

    private val readBuffer by lazy {
        val mps = transport.maxPacketSize.coerceAtLeast(64)
        ByteArray(((256 * 1024) / mps).coerceAtLeast(1) * mps)
    }

    suspend fun openSession(sessionId: Long = 1): PtpResult = mutex.withLock {
        pending = ByteArray(0)
        val r = runLocked(PtpOp.OPEN_SESSION, listOf(sessionId), null, null, null, tid = 0)
        if (r.ok || r.code == PtpResponse.SESSION_ALREADY_OPEN) { sessionOpen = true; nextTransactionId = 1 }
        r
    }

    suspend fun closeSession() = mutex.withLock {
        if (sessionOpen && transport.isOpen) runCatching { runLocked(PtpOp.CLOSE_SESSION, emptyList(), null, null, null) }
        sessionOpen = false
    }

    /** Transaction whose data-in phase (if any) is fully buffered in memory. */
    suspend fun transaction(op: Int, params: List<Long> = emptyList(), dataOut: ByteArray? = null): PtpResult = mutex.withLock {
        val sink = java.io.ByteArrayOutputStream()
        val r = runLocked(op, params, dataOut, sink, null)
        r.copy(data = if (sink.size() > 0) sink.toByteArray() else null)
    }

    /** Transaction whose data-in phase is streamed to [sink] (used for multi-MB image files). */
    suspend fun transactionToStream(op: Int, params: List<Long>, sink: OutputStream, progress: ((Long, Long) -> Unit)?): PtpResult =
        mutex.withLock { runLocked(op, params, null, sink, progress) }

    private fun runLocked(op: Int, params: List<Long>, dataOut: ByteArray?, sink: OutputStream?, progress: ((Long, Long) -> Unit)?, tid: Long? = null): PtpResult {
        if (!transport.isOpen) throw PtpDisconnectedException("USB connection closed")
        val transactionId = tid ?: nextTransactionId++
        try {
            transport.bulkOut(PtpContainer(PtpContainerType.COMMAND, op, transactionId, params).encode(), timeoutMs)
            if (dataOut != null) {
                val header = PtpWriter().u32((PtpContainer.HEADER + dataOut.size).toLong()).u16(PtpContainerType.DATA).u16(op).u32(transactionId).toByteArray()
                transport.bulkOut(header + dataOut, timeoutMs)
            }
            while (true) {
                val first = readContainerStart()
                val r = PtpReader(first)
                val length = r.u32(); val type = r.u16(); val code = r.u16(); r.u32()
                when (type) {
                    PtpContainerType.DATA -> {
                        val total = if (length == 0xFFFFFFFFL) Long.MAX_VALUE else length - PtpContainer.HEADER
                        receiveData(first, total, sink, progress)
                    }
                    PtpContainerType.RESPONSE -> {
                        val c = PtpContainer.decodeWithParams(first, minOf(first.size, length.toInt()))
                        // Keep any bytes beyond this container for the next read.
                        if (first.size > length) pending = first.copyOfRange(length.toInt(), first.size) + pending
                        return PtpResult(code, c.params, null)
                    }
                    else -> throw PtpProtocolException("Unexpected container type $type")
                }
            }
        } catch (e: PtpDisconnectedException) {
            sessionOpen = false
            throw e
        } catch (e: IOException) {
            sessionOpen = false
            throw PtpDisconnectedException(e.message ?: "USB I/O error", e)
        }
    }

    /** Returns bytes starting at a container header (at least 12 bytes). */
    private fun readContainerStart(): ByteArray {
        var acc = pending
        pending = ByteArray(0)
        var zeroReads = 0
        while (acc.size < PtpContainer.HEADER) {
            val n = transport.bulkIn(readBuffer, timeoutMs)
            if (n < 0) throw PtpDisconnectedException("Bulk read failed")
            if (n == 0) { if (++zeroReads > 3) throw PtpProtocolException("Device sent only zero-length packets"); continue }
            acc += readBuffer.copyOf(n)
        }
        return acc
    }

    private fun receiveData(first: ByteArray, total: Long, sink: OutputStream?, progress: ((Long, Long) -> Unit)?) {
        var received = 0L
        val firstPayload = first.size - PtpContainer.HEADER
        val take = minOf(firstPayload.toLong(), total).toInt()
        sink?.write(first, PtpContainer.HEADER, take)
        received += take
        if (firstPayload > take) pending = first.copyOfRange(PtpContainer.HEADER + take, first.size)
        progress?.invoke(received, total)
        while (received < total) {
            val n = transport.bulkIn(readBuffer, timeoutMs)
            if (n < 0) throw PtpDisconnectedException("Bulk read failed during data phase")
            if (n == 0) { if (total == Long.MAX_VALUE) return else continue }
            val use = minOf(n.toLong(), total - received).toInt()
            sink?.write(readBuffer, 0, use)
            received += use
            if (n > use) pending = readBuffer.copyOfRange(use, n)
            progress?.invoke(received, total)
            if (total == Long.MAX_VALUE && n < readBuffer.size) return
        }
    }

    /** Polls the interrupt endpoint for one event container. Does not take the transaction lock. */
    fun pollEvent(timeoutMs: Int): PtpContainer? {
        if (!transport.isOpen) throw PtpDisconnectedException("USB connection closed")
        val buf = ByteArray(64)
        val n = try { transport.interruptIn(buf, timeoutMs) } catch (e: IOException) { throw PtpDisconnectedException("Event endpoint failed", e) }
        if (n < PtpContainer.HEADER) return null
        val c = PtpContainer.decodeWithParams(buf, n)
        return if (c.type == PtpContainerType.EVENT) c else null
    }
}
