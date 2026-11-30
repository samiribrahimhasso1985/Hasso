package com.fx3studio.ptp.sim

import com.fx3studio.ptp.PtpContainer
import com.fx3studio.ptp.PtpContainerType
import com.fx3studio.ptp.PtpDataType
import com.fx3studio.ptp.PtpEvent
import com.fx3studio.ptp.PtpFormat
import com.fx3studio.ptp.PtpOp
import com.fx3studio.ptp.PtpReader
import com.fx3studio.ptp.PtpResponse
import com.fx3studio.ptp.PtpTransport
import com.fx3studio.ptp.PtpWriter
import com.fx3studio.ptp.SonyOp
import com.fx3studio.ptp.SonyProp
import java.io.IOException
import java.util.ArrayDeque
import java.util.concurrent.ConcurrentLinkedQueue

/**
 * SIMULATED PTP camera used ONLY by automated tests (test fixtures are never packaged into the app).
 * It speaks the PTP container protocol plus the subset of the Sony vendor extension the app uses.
 * Passing tests against this simulator does NOT prove compatibility with a real Sony FX3.
 */
class SimulatedPtpCamera(
    val model: String = "ILME-FX3",
    val serial: String = "SIM0001",
    val sonyExtension: Boolean = true,
    override val maxPacketSize: Int = 512,
) : PtpTransport {
    data class SimFile(val name: String, val bytes: ByteArray, val format: Int = PtpFormat.EXIF_JPEG, val captureDate: String = "20260101T120000")

    private val files = LinkedHashMap<Long, SimFile>()
    private var nextHandle = 0x100L
    private val outQueue = ArrayDeque<ByteArray>()
    private val events = ConcurrentLinkedQueue<ByteArray>()
    private var pendingDataOut: Pair<PtpContainer, ByteArray?>? = null
    @Volatile var connected = true
        private set
    @Volatile override var isOpen = true
        private set
    var sessionOpen = false
        private set
    /** Throw an I/O error after this many bytes of a GetObject data phase (simulates a pulled cable). */
    var disconnectAfterBytes: Long? = null
    private var bytesSent = 0L
    val commandLog = mutableListOf<Int>()

    // Sony state
    var iso = 400L; var shutter = (1L shl 16) or 250L; var whiteBalance = 0x0002L
    private val captured = ArrayDeque<SimFile>()
    private var s1 = 1; private var captureCounter = 0
    var liveViewJpeg: ByteArray = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 1, 2, 3, 0xFF.toByte(), 0xD9.toByte())

    fun addFile(f: SimFile, emitEvent: Boolean = false): Long {
        val h = nextHandle++
        files[h] = f
        if (emitEvent) events.add(PtpContainer(PtpContainerType.EVENT, PtpEvent.OBJECT_ADDED, 0, listOf(h)).encode())
        return h
    }

    fun unplug() { connected = false; isOpen = false }

    override fun close() { isOpen = false }

    override fun bulkOut(data: ByteArray, timeoutMs: Int) {
        if (!connected) throw IOException("device unplugged")
        val c = PtpContainer.decodeWithParams(data)
        if (c.type == PtpContainerType.DATA) {
            val cmd = pendingDataOut?.first ?: throw IOException("unexpected data phase")
            pendingDataOut = null
            handle(cmd, data.copyOfRange(PtpContainer.HEADER, data.size))
            return
        }
        commandLog += c.code
        if (c.code == SonyOp.SET_CONTROL_DEVICE_A || c.code == SonyOp.SET_CONTROL_DEVICE_B) { pendingDataOut = c to null; return }
        handle(c, null)
    }

    override fun bulkIn(buffer: ByteArray, timeoutMs: Int): Int {
        if (!connected) throw IOException("device unplugged")
        val chunk = outQueue.pollFirst() ?: return -1
        val n = minOf(buffer.size, chunk.size)
        System.arraycopy(chunk, 0, buffer, 0, n)
        if (n < chunk.size) outQueue.addFirst(chunk.copyOfRange(n, chunk.size))
        if (disconnectAfterBytes != null) {
            bytesSent += n
            if (bytesSent > disconnectAfterBytes!!) { unplug(); throw IOException("cable removed during transfer") }
        }
        return n
    }

    override fun interruptIn(buffer: ByteArray, timeoutMs: Int): Int {
        if (!connected) throw IOException("device unplugged")
        val e = events.poll() ?: return -1
        System.arraycopy(e, 0, buffer, 0, e.size)
        return e.size
    }

    private fun respond(c: PtpContainer, code: Int, params: List<Long> = emptyList()) {
        outQueue.add(PtpContainer(PtpContainerType.RESPONSE, code, c.transactionId, params).encode())
    }

    private fun data(c: PtpContainer, payload: ByteArray) {
        val bytes = PtpContainer(PtpContainerType.DATA, c.code, c.transactionId, payload = payload).encode()
        // Deliver as one USB transfer per 64 KiB to exercise multi-read data phases.
        var off = 0
        while (off < bytes.size) { val end = minOf(bytes.size, off + 65536); outQueue.add(bytes.copyOfRange(off, end)); off = end }
    }

    private fun handle(c: PtpContainer, dataIn: ByteArray?) {
        if (c.code != PtpOp.OPEN_SESSION && c.code != PtpOp.GET_DEVICE_INFO && !sessionOpen) { respond(c, PtpResponse.SESSION_NOT_OPEN); return }
        when (c.code) {
            PtpOp.OPEN_SESSION -> if (sessionOpen) respond(c, PtpResponse.SESSION_ALREADY_OPEN) else { sessionOpen = true; respond(c, PtpResponse.OK) }
            PtpOp.CLOSE_SESSION -> { sessionOpen = false; respond(c, PtpResponse.OK) }
            PtpOp.GET_DEVICE_INFO -> { data(c, deviceInfo()); respond(c, PtpResponse.OK) }
            PtpOp.GET_STORAGE_IDS -> { data(c, PtpWriter().u32Array(listOf(0x00010001L)).toByteArray()); respond(c, PtpResponse.OK) }
            PtpOp.GET_OBJECT_HANDLES -> { data(c, PtpWriter().u32Array(files.keys.toList()).toByteArray()); respond(c, PtpResponse.OK) }
            PtpOp.GET_OBJECT_INFO -> {
                val h = c.params.firstOrNull() ?: 0
                val f = if (h == SonyOp.HANDLE_CAPTURED_IMAGE) captured.peekFirst() else files[h]
                if (f == null) respond(c, PtpResponse.INVALID_OBJECT_HANDLE) else { data(c, objectInfo(f)); respond(c, PtpResponse.OK) }
            }
            PtpOp.GET_OBJECT -> {
                val h = c.params.firstOrNull() ?: 0
                when {
                    h == SonyOp.HANDLE_LIVE_VIEW -> { data(c, ByteArray(16) + liveViewJpeg); respond(c, PtpResponse.OK) }
                    h == SonyOp.HANDLE_CAPTURED_IMAGE -> {
                        val f = captured.pollFirst()
                        if (f == null) respond(c, PtpResponse.INVALID_OBJECT_HANDLE) else { data(c, f.bytes); respond(c, PtpResponse.OK) }
                    }
                    files[h] == null -> respond(c, PtpResponse.INVALID_OBJECT_HANDLE)
                    else -> { data(c, files[h]!!.bytes); respond(c, PtpResponse.OK) }
                }
            }
            PtpOp.GET_THUMB -> {
                val f = files[c.params.firstOrNull() ?: 0]
                if (f == null) respond(c, PtpResponse.INVALID_OBJECT_HANDLE) else { data(c, f.bytes.copyOf(minOf(32, f.bytes.size))); respond(c, PtpResponse.OK) }
            }
            SonyOp.SDIO_CONNECT -> if (!sonyExtension) respond(c, PtpResponse.OPERATION_NOT_SUPPORTED) else { data(c, ByteArray(8)); respond(c, PtpResponse.OK) }
            SonyOp.SDIO_GET_EXT_DEVICE_INFO -> if (!sonyExtension) respond(c, PtpResponse.OPERATION_NOT_SUPPORTED) else {
                data(c, PtpWriter().u16(300).u16Array(listOf(SonyProp.ISO, SonyProp.SHUTTER_SPEED, SonyProp.WHITE_BALANCE, SonyProp.OBJECT_IN_MEMORY)).u16Array(listOf(SonyProp.AUTOFOCUS_HALF_PRESS, SonyProp.SHUTTER_FULL_PRESS)).toByteArray())
                respond(c, PtpResponse.OK)
            }
            SonyOp.GET_ALL_DEVICE_PROP_DATA -> { data(c, allProps()); respond(c, PtpResponse.OK) }
            SonyOp.SET_CONTROL_DEVICE_A -> {
                val v = PtpReader(dataIn ?: ByteArray(4)).let { if (dataIn!!.size >= 4) it.u32() else it.u16().toLong() }
                when (c.params.first().toInt()) {
                    SonyProp.ISO -> if (v in isoValues) iso = v
                    SonyProp.SHUTTER_SPEED -> if (v in shutterValues) shutter = v
                    SonyProp.WHITE_BALANCE -> whiteBalance = v
                }
                respond(c, PtpResponse.OK)
            }
            SonyOp.SET_CONTROL_DEVICE_B -> {
                val v = PtpReader(dataIn ?: ByteArray(2)).u16()
                when (c.params.first().toInt()) {
                    SonyProp.AUTOFOCUS_HALF_PRESS -> s1 = v
                    SonyProp.SHUTTER_FULL_PRESS -> if (v == 2) {
                        captureCounter++
                        captured.add(SimFile("DSC%05d.JPG".format(captureCounter), ByteArray(150_000) { (it % 251).toByte() }.also { it[0] = 0xFF.toByte(); it[1] = 0xD8.toByte() }))
                    }
                }
                respond(c, PtpResponse.OK)
            }
            else -> respond(c, PtpResponse.OPERATION_NOT_SUPPORTED)
        }
    }

    val isoValues = listOf(100L, 200L, 400L, 800L, 1600L, 3200L, 0xFFFFFFL)
    val shutterValues = listOf((1L shl 16) or 1000L, (1L shl 16) or 250L, (1L shl 16) or 60L, (10L shl 16) or 10L)

    private fun deviceInfo(): ByteArray {
        val ops = mutableListOf(PtpOp.GET_DEVICE_INFO, PtpOp.OPEN_SESSION, PtpOp.CLOSE_SESSION, PtpOp.GET_STORAGE_IDS, PtpOp.GET_OBJECT_HANDLES, PtpOp.GET_OBJECT_INFO, PtpOp.GET_OBJECT, PtpOp.GET_THUMB)
        if (sonyExtension) ops += listOf(SonyOp.SDIO_CONNECT, SonyOp.SDIO_GET_EXT_DEVICE_INFO, SonyOp.SET_CONTROL_DEVICE_A, SonyOp.SET_CONTROL_DEVICE_B, SonyOp.GET_ALL_DEVICE_PROP_DATA)
        return PtpWriter().u16(100).u32(if (sonyExtension) 0x11 else 6).u16(100).string("Sony PTP Extensions").u16(0)
            .u16Array(ops).u16Array(listOf(PtpEvent.OBJECT_ADDED)).u16Array(emptyList()).u16Array(listOf(PtpFormat.EXIF_JPEG))
            .u16Array(listOf(PtpFormat.EXIF_JPEG, PtpFormat.SONY_ARW)).string("Sony Corporation").string(model).string("1.00").string(serial)
            .toByteArray()
    }

    private fun objectInfo(f: SimFile): ByteArray = PtpWriter().u32(0x00010001).u16(f.format).u16(0).u32(f.bytes.size.toLong())
        .u16(PtpFormat.EXIF_JPEG).u32(32).u32(160).u32(120).u32(6000).u32(4000).u32(24).u32(0).u16(0).u32(0).u32(0)
        .string(f.name).string(f.captureDate).string(f.captureDate).string("").toByteArray()

    private fun allProps(): ByteArray {
        val w = PtpWriter().u64(5)
        fun enumProp(code: Int, type: Int, getSet: Int, current: Long, values: List<Long>) {
            w.u16(code).u16(type).u8(getSet).u8(1).scalar(type, current).scalar(type, current).u8(2).u16(values.size)
            values.forEach { w.scalar(type, it) }
            // second (settable) list as on protocol v300
            w.u16(values.size); values.forEach { w.scalar(type, it) }
        }
        enumProp(SonyProp.ISO, PtpDataType.UINT32, 1, iso, isoValues)
        enumProp(SonyProp.SHUTTER_SPEED, PtpDataType.UINT32, 1, shutter, shutterValues)
        enumProp(SonyProp.WHITE_BALANCE, PtpDataType.UINT16, 1, whiteBalance, listOf(2L, 4L, 0x8011L))
        w.u16(SonyProp.OBJECT_IN_MEMORY).u16(PtpDataType.UINT16).u8(0).u8(1).u16(0).u16(if (captured.isEmpty()) 0 else 0x8000 + captured.size).u8(0)
        w.u16(SonyProp.F_NUMBER).u16(PtpDataType.UINT16).u8(0).u8(1).u16(280).u16(280).u8(0)
        return w.toByteArray()
    }
}
