package com.fx3studio.camera.sony

import com.fx3studio.domain.connection.CameraConnectionState
import com.fx3studio.domain.model.Photo
import com.fx3studio.domain.model.PhotoSource
import com.fx3studio.domain.repository.NewPhoto
import com.fx3studio.domain.repository.PhotoRepository
import com.fx3studio.ptp.PtpDisconnectedException
import com.fx3studio.ptp.SonyOp
import com.fx3studio.ptp.SonyProp
import com.fx3studio.ptp.SonyProperty
import com.fx3studio.ptp.SonyValueFormat
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** A camera setting the UI may show. [writable] is true only if the camera reports it as settable. */
data class RemoteSetting(val code: Int, val label: String, val value: Long, val display: String, val writable: Boolean, val options: List<Pair<Long, String>>)

data class RemoteState(
    val available: Boolean = false,
    val settings: List<RemoteSetting> = emptyList(),
    val focus: String? = null,
    val battery: String? = null,
    val busy: Boolean = false,
    val lastError: String? = null,
    val lastCapture: Photo? = null,
)

/**
 * Remote camera control through the Sony PC-Remote PTP extension (EXPERIMENTAL, see SonyRemoteProtocol).
 * Only available when the handshake succeeded; controls are derived from what the camera reports as writable.
 */
class CameraRemoteControlAdapter(
    private val usb: SonyFx3UsbAdapter,
    private val photos: PhotoRepository,
    private val scope: CoroutineScope,
    private val assignment: () -> Pair<Long?, Long?>,
    private val io: CoroutineDispatcher = Dispatchers.IO,
) {
    private val _state = MutableStateFlow(RemoteState())
    val state: StateFlow<RemoteState> = _state
    private var pollJob: Job? = null
    private var raw: Map<Int, SonyProperty> = emptyMap()

    private fun link(): CameraLink? = usb.link?.takeIf { it.sonyRemote != null && usb.state.value is CameraConnectionState.Connected }

    val isAvailable: Boolean get() = link() != null

    /** Starts periodic property polling (call while the Live Studio is visible). */
    fun startPolling(intervalMs: Long = 1000) {
        if (pollJob?.isActive == true) return
        pollJob = scope.launch(io) {
            while (isActive) {
                refresh()
                delay(intervalMs)
            }
        }
    }

    fun stopPolling() { pollJob?.cancel(); pollJob = null }

    suspend fun refresh() {
        val l = link()
        if (l == null) { _state.value = RemoteState(available = false); return }
        try {
            raw = withContext(io) { l.sonyRemote!!.readAllProperties() }
            _state.value = _state.value.copy(
                available = true,
                settings = SHOWN.mapNotNull { (code, label) -> raw[code]?.let { toSetting(it, label) } },
                focus = raw[SonyProp.FOCUS_FOUND]?.let { SonyValueFormat.focusFound(it.current) },
                battery = raw[SonyProp.BATTERY_LEVEL]?.let { SonyValueFormat.format(SonyProp.BATTERY_LEVEL, it.current) },
                lastError = null,
            )
        } catch (e: PtpDisconnectedException) {
            usb.onLinkFailure(l, e)
            _state.value = RemoteState(available = false, lastError = e.message)
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            _state.value = _state.value.copy(lastError = e.message)
        }
    }

    private fun toSetting(p: SonyProperty, label: String) = RemoteSetting(
        code = p.code, label = label, value = p.current, display = SonyValueFormat.format(p.code, p.current),
        writable = p.writable && p.enumValues.isNotEmpty(),
        options = p.enumValues.map { it to SonyValueFormat.format(p.code, it) },
    )

    /**
     * Sets a property. First tries an absolute write (SetControlDeviceA); if the camera keeps the old value, it
     * falls back to +1/-1 stepping (SetControlDeviceB) toward the requested enum position, as libgphoto2 does.
     */
    suspend fun setValue(code: Int, value: Long): Boolean = withContext(io) {
        val l = link() ?: return@withContext false
        val sony = l.sonyRemote!!
        val prop = raw[code] ?: return@withContext false
        if (!prop.writable) return@withContext false
        _state.value = _state.value.copy(busy = true)
        try {
            runCatching { sony.setPropertyA(prop, value) }
            delay(150)
            refresh()
            if (raw[code]?.current == value) return@withContext true
            val values = prop.enumValues
            val target = values.indexOf(value)
            if (target < 0) return@withContext false
            repeat(values.size) {
                val cur = values.indexOf(raw[code]?.current ?: return@withContext false)
                if (cur == target) return@withContext true
                if (cur < 0) return@withContext false
                sony.setControlB(code, if (target > cur) 1 else 0xFFFF)
                delay(150)
                refresh()
            }
            raw[code]?.current == value
        } catch (e: PtpDisconnectedException) {
            usb.onLinkFailure(l, e); false
        } finally {
            _state.value = _state.value.copy(busy = false)
        }
    }

    /**
     * Fires the shutter and downloads the resulting image(s) from the camera buffer into the library.
     * Returns the imported photos (empty if the camera did not report a new image within the timeout).
     */
    suspend fun capture(timeoutMs: Long = 10_000): List<Photo> = withContext(io) {
        val l = link() ?: throw IllegalStateException("Remote control not available")
        val sony = l.sonyRemote!!
        _state.value = _state.value.copy(busy = true, lastError = null)
        val result = mutableListOf<Photo>()
        try {
            sony.triggerShutter()
            val deadline = System.currentTimeMillis() + timeoutMs
            var pending = 0
            while (System.currentTimeMillis() < deadline) {
                pending = sony.pendingCaptures(sony.readAllProperties())
                if (pending > 0) break
                delay(150)
            }
            var guard = 0
            while (pending > 0 && guard++ < 8) {
                val info = l.client.objectInfo(SonyOp.HANDLE_CAPTURED_IMAGE)
                val (customer, session) = assignment()
                val photo = photos.importOriginal(
                    NewPhoto(info.fileName.ifBlank { "FX3_${System.currentTimeMillis()}.JPG" }, PtpImageTransferAdapter.mimeFor(info),
                        info.captureTimeMillis ?: System.currentTimeMillis(), PhotoSource.SONY_REMOTE, customer, session),
                ) { out -> l.client.downloadObject(SonyOp.HANDLE_CAPTURED_IMAGE, out) }
                result += photo
                pending = sony.pendingCaptures(sony.readAllProperties())
            }
            if (result.isEmpty()) _state.value = _state.value.copy(lastError = "The camera did not deliver an image (check card/focus).")
            else _state.value = _state.value.copy(lastCapture = result.last())
            result
        } catch (e: PtpDisconnectedException) {
            usb.onLinkFailure(l, e)
            _state.value = _state.value.copy(lastError = "Disconnected during capture")
            result
        } finally {
            _state.value = _state.value.copy(busy = false)
        }
    }

    /** Polls JPEG live-view frames (EXPERIMENTAL). Stops on error. Typical rate is limited by USB and the camera. */
    fun liveView(targetFps: Int = 12): Flow<ByteArray> = flow {
        val frameMs = 1000L / targetFps.coerceIn(1, 30)
        var failures = 0
        while (true) {
            val l = link() ?: break
            val start = System.currentTimeMillis()
            val frame = try { l.sonyRemote!!.liveViewFrame() } catch (e: PtpDisconnectedException) { usb.onLinkFailure(l, e); null }
            if (frame != null) { failures = 0; emit(frame) } else if (++failures > 20) break
            val elapsed = System.currentTimeMillis() - start
            if (elapsed < frameMs) delay(frameMs - elapsed)
        }
    }.flowOn(io)

    companion object {
        val SHOWN = listOf(
            SonyProp.ISO to "ISO",
            SonyProp.SHUTTER_SPEED to "Shutter",
            SonyProp.F_NUMBER to "Aperture",
            SonyProp.EXPOSURE_COMPENSATION to "Exposure comp.",
            SonyProp.WHITE_BALANCE to "White balance",
        )
    }
}
