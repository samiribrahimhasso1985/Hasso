package com.fx3studio.camera.sony

import com.fx3studio.domain.connection.CameraConnectionState
import com.fx3studio.domain.connection.ImportEvent
import com.fx3studio.domain.connection.TransferProgress
import com.fx3studio.domain.model.PhotoSource
import com.fx3studio.domain.repository.ImportLedger
import com.fx3studio.domain.repository.NewPhoto
import com.fx3studio.domain.repository.PhotoRepository
import com.fx3studio.ptp.ObjectInfo
import com.fx3studio.ptp.PtpDisconnectedException
import com.fx3studio.ptp.PtpEvent
import com.fx3studio.ptp.PtpFormat
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

data class CameraImage(val info: ObjectInfo, val alreadyImported: Boolean) {
    val isRaw get() = info.format == PtpFormat.SONY_ARW || info.fileName.lowercase().endsWith(".arw")
}

data class ImportOptions(
    val includeRaw: Boolean = true,
    val includeJpeg: Boolean = true,
    val customerId: Long? = null,
    val sessionId: Long? = null,
    val autoImportNewCaptures: Boolean = true,
)

/**
 * Transfers images from the camera's memory card over standard PTP (camera USB mode "MTP"). Each transfer is
 * streamed straight to disk; an interrupted transfer leaves no partial file (see PhotoRepository.importOriginal),
 * and already-imported files are skipped using the [ImportLedger].
 */
class PtpImageTransferAdapter(
    private val usb: SonyFx3UsbAdapter,
    private val photos: PhotoRepository,
    private val ledger: ImportLedger,
    private val scope: CoroutineScope,
    private val options: () -> ImportOptions,
    private val io: CoroutineDispatcher = Dispatchers.IO,
) {
    private val transferMutex = Mutex()
    private val _autoImports = MutableSharedFlow<ImportEvent>(extraBufferCapacity = 64)
    /** Events produced by automatic imports of newly captured images. */
    val autoImports: SharedFlow<ImportEvent> = _autoImports

    fun start() {
        scope.launch {
            usb.cameraEvents.collect { e ->
                if ((e.code == PtpEvent.OBJECT_ADDED || e.code == PtpEvent.SONY_OBJECT_ADDED) && options().autoImportNewCaptures) {
                    val handle = e.params.firstOrNull() ?: return@collect
                    importHandles(listOf(handle)).collect { _autoImports.emit(it) }
                }
            }
        }
    }

    private fun requireLink(): CameraLink {
        val l = usb.link
        if (l == null || usb.state.value !is CameraConnectionState.Connected) throw IllegalStateException("Camera not connected")
        return l
    }

    private fun wanted(info: ObjectInfo): Boolean {
        val o = options()
        val raw = info.format == PtpFormat.SONY_ARW || info.fileName.lowercase().endsWith(".arw")
        return if (raw) o.includeRaw else o.includeJpeg
    }

    suspend fun listImages(): List<CameraImage> = withContext(io) {
        val l = requireLink()
        transferMutex.withLock {
            try {
                l.client.listImages().map { CameraImage(it, ledger.isImported(it.ledgerKey(l.deviceInfo.serialNumber))) }
            } catch (e: PtpDisconnectedException) { usb.onLinkFailure(l, e); throw e }
        }
    }

    suspend fun thumbnail(handle: Long): ByteArray? = withContext(io) {
        val l = usb.link ?: return@withContext null
        transferMutex.withLock { runCatching { l.client.thumbnail(handle) }.getOrNull() }
    }

    fun importImages(images: List<CameraImage>, onlyNew: Boolean = true): Flow<ImportEvent> =
        importInfos(images.filter { !onlyNew || !it.alreadyImported }.map { it.info })

    fun importHandles(handles: List<Long>): Flow<ImportEvent> = channelFlow {
        val l = requireLink()
        val infos = handles.mapNotNull { h -> runCatching { transferMutex.withLock { l.client.objectInfo(h) } }.getOrNull() }
        importInfos(infos).collect { send(it) }
    }.flowOn(io)

    private fun importInfos(infos: List<ObjectInfo>): Flow<ImportEvent> = channelFlow {
        suspend fun emit(e: ImportEvent) = send(e)
        val l = requireLink()
        val selected = infos.filter { !it.isFolder && PtpFormat.isImage(it.format, it.fileName) && wanted(it) }
        emit(ImportEvent.Started(selected.size))
        var imported = 0; var skipped = 0; var failed = 0
        val opts = options()
        for ((index, info) in selected.withIndex()) {
            val key = info.ledgerKey(l.deviceInfo.serialNumber)
            if (ledger.isImported(key)) { skipped++; emit(ImportEvent.Skipped(info.fileName, "already imported")); continue }
            try {
                var lastEmit = 0L
                val photo = transferMutex.withLock {
                    photos.importOriginal(
                        NewPhoto(info.fileName, mimeFor(info), info.captureTimeMillis ?: System.currentTimeMillis(), PhotoSource.PTP_TRANSFER, opts.customerId, opts.sessionId),
                    ) { out ->
                        l.client.downloadObject(info.handle, out) { done, total ->
                            if (done - lastEmit > 512 * 1024 || done == total) {
                                lastEmit = done
                                trySend(ImportEvent.Progress(TransferProgress(info.fileName, index + 1, selected.size, done, total)))
                            }
                        }
                    }
                }
                ledger.markImported(key, photo.id)
                imported++
                emit(ImportEvent.Imported(photo.id, info.fileName))
            } catch (e: PtpDisconnectedException) {
                failed++
                emit(ImportEvent.Failed(info.fileName, "Camera disconnected during transfer – partial file discarded"))
                usb.onLinkFailure(l, e)
                emit(ImportEvent.Finished(imported, skipped, failed, interrupted = true))
                return@channelFlow
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                failed++
                emit(ImportEvent.Failed(info.fileName, e.message ?: "transfer failed"))
            }
        }
        emit(ImportEvent.Finished(imported, skipped, failed, interrupted = false))
    }.flowOn(io)

    companion object {
        fun mimeFor(info: ObjectInfo): String {
            val ext = info.fileName.substringAfterLast('.', "").lowercase()
            return when {
                info.format == PtpFormat.SONY_ARW || ext == "arw" -> "image/x-sony-arw"
                ext == "hif" || ext == "heif" || ext == "heic" || info.format == PtpFormat.HEIF -> "image/heif"
                ext == "tif" || ext == "tiff" -> "image/tiff"
                ext == "dng" -> "image/x-adobe-dng"
                else -> "image/jpeg"
            }
        }
    }
}
