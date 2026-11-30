package com.fx3studio.camera.sony

import com.fx3studio.domain.connection.CameraCapabilities
import com.fx3studio.domain.connection.CameraConnectionState
import com.fx3studio.domain.connection.ConnectedCamera
import com.fx3studio.domain.connection.UsbDeviceClassifier
import com.fx3studio.domain.connection.UsbDeviceInfo
import com.fx3studio.domain.connection.UsbDeviceRole
import com.fx3studio.ptp.DeviceInfo
import com.fx3studio.ptp.PtpClient
import com.fx3studio.ptp.PtpContainer
import com.fx3studio.ptp.PtpDisconnectedException
import com.fx3studio.ptp.PtpEvent
import com.fx3studio.ptp.PtpOp
import com.fx3studio.ptp.PtpResponse
import com.fx3studio.ptp.PtpResponseException
import com.fx3studio.ptp.PtpSession
import com.fx3studio.ptp.PtpTransport
import com.fx3studio.ptp.SonyOp
import com.fx3studio.ptp.SonyRemoteProtocol
import com.fx3studio.usb.UsbEvent
import com.fx3studio.usb.UsbGateway
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class ConnectionPolicy(val autoConnect: Boolean = true, val autoReconnect: Boolean = true, val enableSonyRemote: Boolean = true)

/** Live link to a connected PTP camera. Valid until the state leaves [CameraConnectionState.Connected]. */
class CameraLink(
    val device: UsbDeviceInfo,
    val transport: PtpTransport,
    val session: PtpSession,
    val client: PtpClient,
    val deviceInfo: DeviceInfo,
    /** Non-null only if the Sony PC-Remote handshake actually succeeded. */
    val sonyRemote: SonyRemoteProtocol?,
    val remotePropertyCodes: List<Int>,
)

/**
 * Owns the USB lifecycle of a Sony FX3 (or any PTP camera): detection, permission, session setup, event
 * polling, disconnection and automatic reconnection. It never reports CONNECTED unless a PTP session was
 * actually opened and DeviceInfo was read from the camera.
 */
class SonyFx3UsbAdapter(
    private val gateway: UsbGateway,
    private val scope: CoroutineScope,
    private val policy: () -> ConnectionPolicy,
    private val io: CoroutineDispatcher = Dispatchers.IO,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private val _state = MutableStateFlow<CameraConnectionState>(CameraConnectionState.NoDevice)
    val state: StateFlow<CameraConnectionState> = _state

    private val _devices = MutableStateFlow<List<Pair<UsbDeviceInfo, UsbDeviceRole>>>(emptyList())
    val devices: StateFlow<List<Pair<UsbDeviceInfo, UsbDeviceRole>>> = _devices

    private val _log = MutableStateFlow<List<String>>(emptyList())
    val log: StateFlow<List<String>> = _log

    private val _cameraEvents = MutableSharedFlow<PtpContainer>(extraBufferCapacity = 64)
    val cameraEvents: SharedFlow<PtpContainer> = _cameraEvents

    @Volatile var link: CameraLink? = null
        private set

    /** Number of times a USB connection was opened (exposed for diagnostics and duplicate-connection tests). */
    @Volatile var openCount = 0
        private set

    private val connectMutex = Mutex()
    private var eventJob: Job? = null
    private var lastIdentity: String? = null
    private var started = false

    fun start() {
        if (started) return
        started = true
        scope.launch { gateway.events.collect { handle(it) } }
        scope.launch { refreshDevices(); autoConnectFirstCandidate() }
    }

    private fun log(msg: String) {
        val ts = SimpleDateFormat("HH:mm:ss", Locale.US).format(Date(clock()))
        _log.value = (_log.value + "$ts  $msg").takeLast(80)
    }

    private fun refreshDevices() {
        _devices.value = gateway.connectedDevices().map { it to UsbDeviceClassifier.classify(it) }
    }

    private suspend fun autoConnectFirstCandidate() {
        val candidate = _devices.value.firstOrNull { it.second == UsbDeviceRole.PTP_CAMERA }?.first
        if (candidate != null) {
            if (policy().autoConnect && link == null) connect(candidate) else if (link == null) _state.value = CameraConnectionState.Detected(candidate, UsbDeviceRole.PTP_CAMERA)
            return
        }
        if (link == null) reportNonPtpDevices()
    }

    private fun reportNonPtpDevices() {
        val massStorage = _devices.value.firstOrNull { it.second == UsbDeviceRole.MASS_STORAGE && UsbDeviceClassifier.isSony(it.first) }
        if (massStorage != null) {
            _state.value = CameraConnectionState.Error(massStorage.first, MASS_STORAGE_HELP, recoverable = true)
            log("Sony camera found in Mass Storage mode – not supported")
        } else if (_state.value !is CameraConnectionState.Disconnected) {
            _state.value = CameraConnectionState.NoDevice
        }
    }

    private suspend fun handle(e: UsbEvent) {
        when (e) {
            is UsbEvent.Attached -> {
                refreshDevices()
                val role = UsbDeviceClassifier.classify(e.device)
                log("Attached: ${e.device.displayName} (${role.name})")
                when (role) {
                    UsbDeviceRole.PTP_CAMERA -> {
                        val sameCamera = e.device.identityKey == lastIdentity
                        val p = policy()
                        if (link == null && (p.autoConnect || (sameCamera && p.autoReconnect))) connect(e.device)
                        else if (link == null) _state.value = CameraConnectionState.Detected(e.device, role)
                    }
                    UsbDeviceRole.MASS_STORAGE, UsbDeviceRole.UVC_VIDEO, UsbDeviceRole.UNSUPPORTED -> if (link == null) reportNonPtpDevices()
                }
            }
            is UsbEvent.Detached -> {
                refreshDevices()
                log("Detached: ${e.device.displayName}")
                val current = link
                if (current != null && (current.device.deviceName == e.device.deviceName || current.device.identityKey == e.device.identityKey)) {
                    tearDown()
                    _state.value = CameraConnectionState.Disconnected(e.device, "USB cable disconnected", policy().autoReconnect)
                } else if (link == null) {
                    val s = _state.value
                    val affected = when (s) {
                        is CameraConnectionState.AwaitingPermission -> s.device
                        is CameraConnectionState.Detected -> s.device
                        is CameraConnectionState.Connecting -> s.device
                        is CameraConnectionState.Error -> s.device
                        is CameraConnectionState.PermissionDenied -> s.device
                        else -> null
                    }
                    if (affected?.identityKey == e.device.identityKey) reportNonPtpDevices()
                }
            }
            is UsbEvent.Permission -> {
                log("USB permission ${if (e.granted) "granted" else "denied"} for ${e.device.displayName}")
                if (e.granted) connect(e.device) else _state.value = CameraConnectionState.PermissionDenied(e.device)
            }
        }
    }

    /** Connects to [device]; requests permission first if needed. Duplicate calls are ignored. */
    suspend fun connect(device: UsbDeviceInfo) = connectMutex.withLock {
        val current = link
        if (current != null) {
            if (current.device.identityKey == device.identityKey && current.transport.isOpen) { log("Already connected – ignoring duplicate request"); return@withLock }
            tearDown()
        }
        if (UsbDeviceClassifier.classify(device) != UsbDeviceRole.PTP_CAMERA) {
            _state.value = CameraConnectionState.Error(device, "This USB device has no PTP/MTP interface.", recoverable = false)
            return@withLock
        }
        if (!gateway.hasPermission(device)) {
            _state.value = CameraConnectionState.AwaitingPermission(device)
            log("Requesting USB permission")
            gateway.requestPermission(device)
            return@withLock
        }
        _state.value = CameraConnectionState.Connecting(device)
        log("Opening PTP session…")
        try {
            val newLink = withContext(io) { openLink(device) }
            link = newLink
            lastIdentity = device.identityKey
            val camera = describe(newLink)
            _state.value = CameraConnectionState.Connected(camera)
            log("Connected: ${camera.manufacturer} ${camera.model} (fw ${camera.deviceVersion})" +
                if (camera.capabilities.sonyRemoteProtocol) " – Sony PC Remote active" else "")
            startEventLoop(newLink)
        } catch (t: Throwable) {
            if (t is kotlinx.coroutines.CancellationException) throw t
            log("Connection failed: ${t.message}")
            _state.value = CameraConnectionState.Error(device, friendlyError(t), recoverable = true)
        }
    }

    private suspend fun openLink(device: UsbDeviceInfo): CameraLink {
        val transport = gateway.openPtp(device)
        openCount++
        try {
            val session = PtpSession(transport)
            val client = PtpClient(session)
            var info: DeviceInfo? = null
            var attempt = 0
            while (info == null) {
                try { info = client.open() } catch (e: PtpResponseException) {
                    if (e.code == PtpResponse.DEVICE_BUSY && attempt++ < 3) delay(500) else throw e
                }
            }
            var sony: SonyRemoteProtocol? = null
            var codes = emptyList<Int>()
            if (policy().enableSonyRemote && info.supports(SonyOp.SDIO_CONNECT)) {
                val candidate = SonyRemoteProtocol(session)
                runCatching { codes = candidate.connect(); sony = candidate }
                    .onFailure { log("Sony PC-Remote handshake not accepted: ${it.message}") }
            }
            return CameraLink(device, transport, session, client, info, sony, codes)
        } catch (t: Throwable) {
            transport.close()
            throw t
        }
    }

    private suspend fun describe(l: CameraLink): ConnectedCamera {
        val storages = runCatching { withContext(io) { l.client.storageIds() } }.getOrDefault(emptyList())
        val writable = if (l.sonyRemote != null) runCatching { withContext(io) { l.sonyRemote.readAllProperties() } }
            .getOrDefault(emptyMap()).values.filter { it.writable }.map { it.code }.toSet() else emptySet()
        val ops = l.deviceInfo.operationsSupported
        val caps = CameraCapabilities(
            imageTransfer = storages.isNotEmpty() && PtpOp.GET_OBJECT in ops,
            thumbnails = PtpOp.GET_THUMB in ops,
            objectAddedEvents = PtpEvent.OBJECT_ADDED in l.deviceInfo.eventsSupported || PtpEvent.SONY_OBJECT_ADDED in l.deviceInfo.eventsSupported,
            sonyRemoteProtocol = l.sonyRemote != null,
            remoteCapture = l.sonyRemote != null && SonyOp.SET_CONTROL_DEVICE_B in ops,
            remoteLiveView = l.sonyRemote != null && PtpOp.GET_OBJECT in ops,
            writableProperties = writable,
        )
        val i = l.deviceInfo
        return ConnectedCamera(l.device, i.manufacturer, i.model, i.deviceVersion, i.serialNumber, i.vendorExtensionId, ops, i.eventsSupported, caps)
    }

    private fun startEventLoop(l: CameraLink) {
        eventJob?.cancel()
        eventJob = scope.launch(io) {
            while (isActive && link === l) {
                try {
                    val e = l.session.pollEvent(250)
                    if (e != null) { _cameraEvents.emit(e); log("Camera event 0x%04X".format(e.code)) }
                    else delay(50)
                } catch (e: PtpDisconnectedException) {
                    onLinkFailure(l, e)
                    break
                }
            }
        }
    }

    /** Called by other adapters when a transaction fails with an I/O error. */
    suspend fun onLinkFailure(l: CameraLink, error: Throwable) {
        if (link !== l) return
        val stillAttached = gateway.connectedDevices().any { it.identityKey == l.device.identityKey }
        tearDown()
        if (!stillAttached) {
            _state.value = CameraConnectionState.Disconnected(l.device, "Camera disconnected", policy().autoReconnect)
            log("Link lost: device gone")
        } else {
            log("Link error (${error.message}); reconnecting…")
            if (policy().autoReconnect) connect(l.device)
            else _state.value = CameraConnectionState.Error(l.device, friendlyError(error), recoverable = true)
        }
    }

    /** Manual reconnect button. */
    suspend fun reconnect() {
        val target = link?.device ?: when (val s = _state.value) {
            is CameraConnectionState.Disconnected -> gateway.connectedDevices().firstOrNull { it.identityKey == s.lastDevice.identityKey }
            is CameraConnectionState.Error -> s.device
            is CameraConnectionState.PermissionDenied -> s.device
            is CameraConnectionState.Detected -> s.device
            is CameraConnectionState.AwaitingPermission -> s.device
            else -> null
        } ?: gateway.connectedDevices().firstOrNull { UsbDeviceClassifier.classify(it) == UsbDeviceRole.PTP_CAMERA }
        log("Manual reconnect requested")
        gateway.rescan()
        refreshDevices()
        if (target == null) { reportNonPtpDevices(); return }
        connectMutex.withLock { tearDown() }
        connect(target)
    }

    suspend fun disconnect() {
        connectMutex.withLock {
            val l = link ?: return@withLock
            tearDown()
            lastIdentity = null
            _state.value = CameraConnectionState.Detected(l.device, UsbDeviceRole.PTP_CAMERA)
            log("Disconnected by user")
        }
    }

    private fun tearDown() {
        val l = link ?: return
        link = null
        eventJob?.cancel(); eventJob = null
        runCatching { l.transport.close() }
    }

    companion object {
        const val MASS_STORAGE_HELP = "The camera is in USB Mass Storage mode. On the FX3 open MENU → Network/USB → " +
            "USB Connection and choose \"MTP\" (image transfer) or enable PC Remote, then reconnect the cable."

        fun friendlyError(t: Throwable): String = when (t) {
            is PtpResponseException -> when (t.code) {
                PtpResponse.DEVICE_BUSY -> "The camera is busy. Wait a moment and reconnect."
                PtpResponse.STORE_NOT_AVAILABLE -> "No memory card available in the camera."
                else -> "Camera error: ${t.message}"
            }
            is PtpDisconnectedException -> "USB communication lost. Check the cable and that the camera is on."
            is java.io.IOException -> t.message ?: "USB I/O error"
            else -> t.message ?: t.javaClass.simpleName
        }
    }
}
