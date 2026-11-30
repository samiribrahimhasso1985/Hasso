package com.fx3studio.usb

import android.annotation.SuppressLint
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbDeviceConnection
import android.hardware.usb.UsbEndpoint
import android.hardware.usb.UsbInterface
import android.hardware.usb.UsbManager
import android.os.Build
import android.util.Log
import androidx.core.content.ContextCompat
import com.fx3studio.domain.connection.UsbDeviceInfo
import com.fx3studio.domain.connection.UsbInterfaceInfo
import com.fx3studio.ptp.PtpTransport
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import java.io.IOException

/** Real USB Host implementation backed by [UsbManager]. */
class AndroidUsbGateway(context: Context) : UsbGateway {
    private val appContext = context.applicationContext
    private val usbManager = appContext.getSystemService(Context.USB_SERVICE) as UsbManager
    private val _events = MutableSharedFlow<UsbEvent>(extraBufferCapacity = 32, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    override val events: SharedFlow<UsbEvent> = _events
    private var known = emptyMap<String, UsbDeviceInfo>()

    private val systemReceiver = object : BroadcastReceiver() {
        override fun onReceive(ctx: Context, intent: Intent) {
            val device = intent.usbDevice() ?: return
            when (intent.action) {
                UsbManager.ACTION_USB_DEVICE_ATTACHED -> { _events.tryEmit(UsbEvent.Attached(device.toInfo())); refreshKnown() }
                UsbManager.ACTION_USB_DEVICE_DETACHED -> {
                    val info = known[device.deviceName] ?: device.toInfo()
                    _events.tryEmit(UsbEvent.Detached(info)); refreshKnown()
                }
            }
        }
    }

    private val permissionReceiver = object : BroadcastReceiver() {
        override fun onReceive(ctx: Context, intent: Intent) {
            if (intent.action != ACTION_USB_PERMISSION) return
            val device = intent.usbDevice() ?: return
            val granted = intent.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false) || usbManager.hasPermission(device)
            _events.tryEmit(UsbEvent.Permission(device.toInfo(), granted))
        }
    }

    init {
        // ATTACHED/DETACHED are protected system broadcasts and cannot be spoofed by other apps.
        ContextCompat.registerReceiver(
            appContext, systemReceiver,
            IntentFilter().apply { addAction(UsbManager.ACTION_USB_DEVICE_ATTACHED); addAction(UsbManager.ACTION_USB_DEVICE_DETACHED) },
            ContextCompat.RECEIVER_EXPORTED,
        )
        ContextCompat.registerReceiver(appContext, permissionReceiver, IntentFilter(ACTION_USB_PERMISSION), ContextCompat.RECEIVER_NOT_EXPORTED)
        refreshKnown()
    }

    private fun refreshKnown() {
        known = usbManager.deviceList.values.associate { it.deviceName to it.toInfo() }
    }

    override fun connectedDevices(): List<UsbDeviceInfo> { refreshKnown(); return known.values.toList() }

    override fun hasPermission(device: UsbDeviceInfo): Boolean = find(device)?.let(usbManager::hasPermission) ?: false

    override fun requestPermission(device: UsbDeviceInfo) {
        val usb = find(device) ?: return
        val intent = Intent(ACTION_USB_PERMISSION).setPackage(appContext.packageName)
        // FLAG_MUTABLE is required so the system can attach EXTRA_DEVICE / EXTRA_PERMISSION_GRANTED (API 31+).
        val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_UPDATE_CURRENT else PendingIntent.FLAG_UPDATE_CURRENT
        usbManager.requestPermission(usb, PendingIntent.getBroadcast(appContext, usb.deviceId, intent, flags))
    }

    override fun rescan() {
        val before = known.keys
        refreshKnown()
        known.values.filter { it.deviceName !in before }.forEach { _events.tryEmit(UsbEvent.Attached(it)) }
    }

    private fun find(info: UsbDeviceInfo): UsbDevice? {
        val list = usbManager.deviceList.values
        return list.firstOrNull { it.deviceName == info.deviceName }
            ?: list.firstOrNull { it.vendorId == info.vendorId && it.productId == info.productId }
    }

    override fun openPtp(device: UsbDeviceInfo): PtpTransport {
        val usb = find(device) ?: throw IOException("Device is no longer attached")
        if (!usbManager.hasPermission(usb)) throw IOException("USB permission not granted")
        val intf = (0 until usb.interfaceCount).map(usb::getInterface).firstOrNull { it.interfaceClass == UsbConstants.USB_CLASS_STILL_IMAGE }
            ?: throw IOException("Device has no PTP/MTP interface (check the camera's USB Connection mode)")
        val connection = usbManager.openDevice(usb) ?: throw IOException("Could not open USB device (in use by another app?)")
        if (!connection.claimInterface(intf, true)) { connection.close(); throw IOException("Could not claim the PTP interface") }
        return UsbBulkTransport(connection, intf)
    }

    companion object {
        const val ACTION_USB_PERMISSION = "com.fx3studio.USB_PERMISSION"
        private const val TAG = "UsbGateway"

        @Suppress("DEPRECATION")
        fun Intent.usbDevice(): UsbDevice? =
            if (Build.VERSION.SDK_INT >= 33) getParcelableExtra(UsbManager.EXTRA_DEVICE, UsbDevice::class.java) else getParcelableExtra(UsbManager.EXTRA_DEVICE)

        @SuppressLint("MissingPermission")
        fun UsbDevice.toInfo(): UsbDeviceInfo = UsbDeviceInfo(
            deviceName = deviceName, vendorId = vendorId, productId = productId,
            manufacturerName = runCatching { manufacturerName }.getOrNull(),
            productName = runCatching { productName }.getOrNull(),
            // Reading the serial requires permission on Android 10+; it is optional for identity.
            serialNumber = runCatching { serialNumber }.onFailure { Log.d(TAG, "serial unavailable") }.getOrNull(),
            interfaces = (0 until interfaceCount).map { getInterface(it) }.map { UsbInterfaceInfo(it.id, it.interfaceClass, it.interfaceSubclass, it.interfaceProtocol) },
        )
    }
}

/** PTP transport over a claimed USB interface using synchronous bulk transfers. */
class UsbBulkTransport(private val connection: UsbDeviceConnection, private val intf: UsbInterface) : PtpTransport {
    private val epIn: UsbEndpoint
    private val epOut: UsbEndpoint
    private val epEvent: UsbEndpoint?
    @Volatile private var open = true
    /** Before Android 9 a single bulk transfer was limited to 16 KiB. */
    private val maxTransfer = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) 256 * 1024 else 16 * 1024
    private val readScratch = ByteArray(maxTransfer)

    init {
        val eps = (0 until intf.endpointCount).map(intf::getEndpoint)
        epIn = eps.first { it.type == UsbConstants.USB_ENDPOINT_XFER_BULK && it.direction == UsbConstants.USB_DIR_IN }
        epOut = eps.first { it.type == UsbConstants.USB_ENDPOINT_XFER_BULK && it.direction == UsbConstants.USB_DIR_OUT }
        epEvent = eps.firstOrNull { it.type == UsbConstants.USB_ENDPOINT_XFER_INT && it.direction == UsbConstants.USB_DIR_IN }
    }

    override val maxPacketSize: Int get() = epIn.maxPacketSize
    override val isOpen: Boolean get() = open

    override fun bulkOut(data: ByteArray, timeoutMs: Int) {
        var off = 0
        while (off < data.size) {
            val len = minOf(maxTransfer, data.size - off)
            val n = connection.bulkTransfer(epOut, data, off, len, timeoutMs)
            if (n < 0) throw IOException("USB bulk OUT failed")
            off += n
        }
        // A transfer that is an exact multiple of the packet size must be terminated by a zero-length packet.
        if (data.isNotEmpty() && data.size % epOut.maxPacketSize == 0) connection.bulkTransfer(epOut, ByteArray(0), 0, timeoutMs)
    }

    override fun bulkIn(buffer: ByteArray, timeoutMs: Int): Int {
        if (buffer.size <= maxTransfer) {
            val n = connection.bulkTransfer(epIn, buffer, buffer.size, timeoutMs)
            if (n < 0) throw IOException("USB bulk IN failed or timed out")
            return n
        }
        val n = connection.bulkTransfer(epIn, readScratch, readScratch.size, timeoutMs)
        if (n < 0) throw IOException("USB bulk IN failed or timed out")
        System.arraycopy(readScratch, 0, buffer, 0, n)
        return n
    }

    override fun interruptIn(buffer: ByteArray, timeoutMs: Int): Int {
        val ep = epEvent ?: return -1
        return connection.bulkTransfer(ep, buffer, buffer.size, timeoutMs)
    }

    override fun close() {
        if (!open) return
        open = false
        runCatching { connection.releaseInterface(intf) }
        runCatching { connection.close() }
    }
}
