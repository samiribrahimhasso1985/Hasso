package com.fx3studio.domain.connection

/** Transport-neutral description of a USB device, so the connection logic is testable on the JVM. */
data class UsbDeviceInfo(
    val deviceName: String,
    val vendorId: Int,
    val productId: Int,
    val manufacturerName: String?,
    val productName: String?,
    val serialNumber: String?,
    val interfaces: List<UsbInterfaceInfo>,
) {
    /**
     * Stable identity used to recognise the same camera after a cable re-plug (the device node changes).
     * The USB serial is deliberately excluded: Android 10+ only reveals it after permission is granted,
     * which would make the key change mid-connection.
     */
    val identityKey: String get() = "%04x:%04x:%s".format(vendorId, productId, productName ?: "")
    val displayName: String get() = listOfNotNull(manufacturerName, productName).joinToString(" ").ifBlank {
        "USB %04X:%04X".format(vendorId, productId)
    }
}

data class UsbInterfaceInfo(val id: Int, val interfaceClass: Int, val subclass: Int, val protocol: Int)

object UsbClasses {
    const val MASS_STORAGE = 0x08
    const val STILL_IMAGE = 0x06 // PTP / MTP
    const val VIDEO = 0x0E // UVC
    const val AUDIO = 0x01
    const val VENDOR_SPECIFIC = 0xFF
    const val SONY_VENDOR_ID = 0x054C
}

/** What the app can do with a given device, derived ONLY from its USB descriptors. */
enum class UsbDeviceRole {
    /** Exposes a PTP/MTP still-image interface: image transfer is possible, Sony PC-Remote may be. */
    PTP_CAMERA,
    /** UVC video class: HDMI capture card or a camera in USB-streaming mode (handled by the OS camera stack). */
    UVC_VIDEO,
    /** Camera in "Mass Storage" USB mode: not supported, user must switch to MTP / PC Remote. */
    MASS_STORAGE,
    /** Anything else. */
    UNSUPPORTED,
}

object UsbDeviceClassifier {
    fun classify(device: UsbDeviceInfo): UsbDeviceRole {
        val classes = device.interfaces.map { it.interfaceClass }
        return when {
            device.interfaces.any { it.interfaceClass == UsbClasses.STILL_IMAGE && it.subclass == 1 } -> UsbDeviceRole.PTP_CAMERA
            UsbClasses.VIDEO in classes -> UsbDeviceRole.UVC_VIDEO
            UsbClasses.MASS_STORAGE in classes -> UsbDeviceRole.MASS_STORAGE
            else -> UsbDeviceRole.UNSUPPORTED
        }
    }

    fun isSony(device: UsbDeviceInfo) = device.vendorId == UsbClasses.SONY_VENDOR_ID

    /** Model confirmation must come from the PTP DeviceInfo, but the USB product string is a useful hint. */
    fun looksLikeFx3(productOrModel: String?): Boolean =
        productOrModel != null && productOrModel.uppercase().replace(" ", "").let { it.contains("ILME-FX3") || it.contains("FX3") }
}

/** Camera features actually reported by the device (never assumed). */
data class CameraCapabilities(
    val imageTransfer: Boolean = false,
    val thumbnails: Boolean = false,
    val objectAddedEvents: Boolean = false,
    val sonyRemoteProtocol: Boolean = false,
    val remoteCapture: Boolean = false,
    val remoteLiveView: Boolean = false,
    val writableProperties: Set<Int> = emptySet(),
)

data class ConnectedCamera(
    val usb: UsbDeviceInfo,
    val manufacturer: String,
    val model: String,
    val deviceVersion: String,
    val serial: String,
    val vendorExtensionId: Long,
    val operationsSupported: Set<Int>,
    val eventsSupported: Set<Int>,
    val capabilities: CameraCapabilities,
) {
    val isSonyFx3: Boolean get() = UsbDeviceClassifier.looksLikeFx3(model)
}

sealed interface CameraConnectionState {
    data object NoDevice : CameraConnectionState
    data class Detected(val device: UsbDeviceInfo, val role: UsbDeviceRole) : CameraConnectionState
    data class AwaitingPermission(val device: UsbDeviceInfo) : CameraConnectionState
    data class PermissionDenied(val device: UsbDeviceInfo) : CameraConnectionState
    data class Connecting(val device: UsbDeviceInfo) : CameraConnectionState
    data class Connected(val camera: ConnectedCamera) : CameraConnectionState
    /** Cable removed / device vanished while connected. Will reconnect automatically when re-attached. */
    data class Disconnected(val lastDevice: UsbDeviceInfo, val reason: String, val autoReconnect: Boolean) : CameraConnectionState
    data class Error(val device: UsbDeviceInfo?, val message: String, val recoverable: Boolean) : CameraConnectionState
}

data class TransferProgress(
    val fileName: String,
    val index: Int,
    val total: Int,
    val bytesDone: Long,
    val bytesTotal: Long,
)

sealed interface ImportEvent {
    data class Started(val total: Int) : ImportEvent
    data class Progress(val progress: TransferProgress) : ImportEvent
    data class Imported(val photoId: Long, val fileName: String) : ImportEvent
    data class Skipped(val fileName: String, val reason: String) : ImportEvent
    data class Failed(val fileName: String, val message: String) : ImportEvent
    data class Finished(val imported: Int, val skipped: Int, val failed: Int, val interrupted: Boolean) : ImportEvent
}
