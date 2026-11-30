package com.fx3studio.usb

import com.fx3studio.domain.connection.UsbDeviceInfo
import com.fx3studio.ptp.PtpTransport
import kotlinx.coroutines.flow.Flow

sealed interface UsbEvent {
    data class Attached(val device: UsbDeviceInfo) : UsbEvent
    data class Detached(val device: UsbDeviceInfo) : UsbEvent
    data class Permission(val device: UsbDeviceInfo, val granted: Boolean) : UsbEvent
}

/** Abstraction over Android's UsbManager so the connection state machine can be unit-tested. */
interface UsbGateway {
    val events: Flow<UsbEvent>
    fun connectedDevices(): List<UsbDeviceInfo>
    fun hasPermission(device: UsbDeviceInfo): Boolean
    fun requestPermission(device: UsbDeviceInfo)
    /** Opens the PTP (still image class) interface. Throws [java.io.IOException] on failure. */
    fun openPtp(device: UsbDeviceInfo): PtpTransport
    /** Re-scans the bus (e.g. when the app returns to the foreground or was launched by an attach intent). */
    fun rescan()
}
