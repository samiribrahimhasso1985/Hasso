package com.fx3studio.ptp

import java.io.OutputStream
import java.util.Calendar
import java.util.TimeZone

data class DeviceInfo(
    val standardVersion: Int,
    val vendorExtensionId: Long,
    val vendorExtensionVersion: Int,
    val vendorExtensionDesc: String,
    val functionalMode: Int,
    val operationsSupported: Set<Int>,
    val eventsSupported: Set<Int>,
    val propertiesSupported: Set<Int>,
    val captureFormats: List<Int>,
    val imageFormats: List<Int>,
    val manufacturer: String,
    val model: String,
    val deviceVersion: String,
    val serialNumber: String,
) {
    fun supports(op: Int) = op in operationsSupported

    companion object {
        fun parse(data: ByteArray): DeviceInfo {
            val r = PtpReader(data)
            return DeviceInfo(
                standardVersion = r.u16(), vendorExtensionId = r.u32(), vendorExtensionVersion = r.u16(),
                vendorExtensionDesc = r.string(), functionalMode = r.u16(),
                operationsSupported = r.u16Array().toSet(), eventsSupported = r.u16Array().toSet(),
                propertiesSupported = r.u16Array().toSet(), captureFormats = r.u16Array(), imageFormats = r.u16Array(),
                manufacturer = r.string(), model = r.string(), deviceVersion = r.string(),
                serialNumber = if (r.remaining > 0) r.string() else "",
            )
        }
    }
}

data class ObjectInfo(
    val handle: Long,
    val storageId: Long,
    val format: Int,
    val compressedSize: Long,
    val thumbFormat: Int,
    val thumbSize: Long,
    val imageWidth: Long,
    val imageHeight: Long,
    val parent: Long,
    val associationType: Int,
    val fileName: String,
    val captureDate: String,
    val modificationDate: String,
) {
    val isFolder get() = format == PtpFormat.ASSOCIATION
    val captureTimeMillis: Long? get() = PtpDate.parse(captureDate)

    /** Key that identifies this file on this camera independently of the (session-scoped) handle. */
    fun ledgerKey(cameraSerial: String) = "$cameraSerial|$storageId|$fileName|$compressedSize|$captureDate"

    companion object {
        fun parse(handle: Long, data: ByteArray): ObjectInfo {
            val r = PtpReader(data)
            val storage = r.u32(); val format = r.u16(); r.u16() // protection
            val size = r.u32(); val thumbFmt = r.u16(); val thumbSize = r.u32()
            r.u32(); r.u32() // thumb w/h
            val w = r.u32(); val h = r.u32(); r.u32() // bit depth
            val parent = r.u32(); val assocType = r.u16(); r.u32(); r.u32() // assoc desc, seq
            val name = r.string()
            val capture = if (r.remaining > 0) r.string() else ""
            val modified = if (r.remaining > 0) r.string() else ""
            return ObjectInfo(handle, storage, format, size, thumbFmt, thumbSize, w, h, parent, assocType, name, capture, modified)
        }
    }
}

object PtpDate {
    /** Parses "YYYYMMDDThhmmss[.s][Z|+hhmm]" (camera local time unless a zone is given). */
    fun parse(s: String): Long? {
        if (s.length < 15 || s[8] != 'T') return null
        return runCatching {
            val cal = Calendar.getInstance()
            if (s.endsWith("Z")) cal.timeZone = TimeZone.getTimeZone("UTC")
            cal.clear()
            cal.set(s.substring(0, 4).toInt(), s.substring(4, 6).toInt() - 1, s.substring(6, 8).toInt(),
                s.substring(9, 11).toInt(), s.substring(11, 13).toInt(), s.substring(13, 15).toInt())
            cal.timeInMillis
        }.getOrNull()
    }
}

/** High-level standard PTP operations. */
class PtpClient(val session: PtpSession) {

    suspend fun open(): DeviceInfo {
        val r = session.openSession()
        if (!r.ok && r.code != PtpResponse.SESSION_ALREADY_OPEN) throw PtpResponseException(r.code, PtpOp.OPEN_SESSION)
        return deviceInfo()
    }

    suspend fun deviceInfo(): DeviceInfo {
        val r = session.transaction(PtpOp.GET_DEVICE_INFO).requireOk(PtpOp.GET_DEVICE_INFO)
        return DeviceInfo.parse(r.data ?: throw PtpProtocolException("DeviceInfo without data"))
    }

    suspend fun storageIds(): List<Long> {
        val r = session.transaction(PtpOp.GET_STORAGE_IDS).requireOk(PtpOp.GET_STORAGE_IDS)
        // Storage IDs with a zero low word are "logical storage not present" placeholders.
        return PtpReader(r.data ?: return emptyList()).u32Array().filter { it and 0xFFFF != 0L }
    }

    suspend fun objectHandles(storageId: Long = 0xFFFFFFFFL, format: Int = 0, parent: Long = 0): List<Long> {
        val r = session.transaction(PtpOp.GET_OBJECT_HANDLES, listOf(storageId, format.toLong(), parent)).requireOk(PtpOp.GET_OBJECT_HANDLES)
        return PtpReader(r.data ?: return emptyList()).u32Array()
    }

    suspend fun objectInfo(handle: Long): ObjectInfo {
        val r = session.transaction(PtpOp.GET_OBJECT_INFO, listOf(handle)).requireOk(PtpOp.GET_OBJECT_INFO)
        return ObjectInfo.parse(handle, r.data ?: throw PtpProtocolException("ObjectInfo without data"))
    }

    suspend fun downloadObject(handle: Long, sink: OutputStream, progress: ((Long, Long) -> Unit)? = null) {
        session.transactionToStream(PtpOp.GET_OBJECT, listOf(handle), sink, progress).requireOk(PtpOp.GET_OBJECT)
    }

    suspend fun objectBytes(handle: Long): ByteArray {
        val r = session.transaction(PtpOp.GET_OBJECT, listOf(handle)).requireOk(PtpOp.GET_OBJECT)
        return r.data ?: ByteArray(0)
    }

    suspend fun thumbnail(handle: Long): ByteArray? {
        val r = session.transaction(PtpOp.GET_THUMB, listOf(handle))
        return if (r.ok) r.data else null
    }

    /** Lists every image object on every available storage, walking folders breadth-first. */
    suspend fun listImages(): List<ObjectInfo> {
        val result = mutableListOf<ObjectInfo>()
        for (storage in storageIds()) {
            val handles = runCatching { objectHandles(storage) }.getOrElse { emptyList() }
            for (h in handles) {
                val info = runCatching { objectInfo(h) }.getOrNull() ?: continue
                if (!info.isFolder && PtpFormat.isImage(info.format, info.fileName)) result += info
            }
        }
        return result
    }

    suspend fun close() = session.closeSession()
}
