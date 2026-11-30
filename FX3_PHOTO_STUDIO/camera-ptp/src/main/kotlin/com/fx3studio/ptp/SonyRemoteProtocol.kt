package com.fx3studio.ptp

import kotlinx.coroutines.delay

/** One Sony device property as reported by GetAllDevicePropData (0x9209). */
data class SonyProperty(
    val code: Int,
    val dataType: Int,
    /** 1 = settable by the host, 0 = read-only. */
    val getSet: Int,
    val isEnabled: Int,
    val current: Long,
    val enumValues: List<Long> = emptyList(),
    val rangeMin: Long? = null,
    val rangeMax: Long? = null,
    val rangeStep: Long? = null,
    val currentString: String? = null,
) {
    val writable get() = getSet == 1 && isEnabled != 0
}

/**
 * Sony "PC Remote" PTP extension. Implemented from the open-source libgphoto2 sources; Sony does not publish this
 * USB protocol for Android, and the official Camera Remote SDK has no Android build. Treat as EXPERIMENTAL until
 * validated on a real FX3 (see docs/HARDWARE_TEST_PLAN.md).
 */
class SonyRemoteProtocol(private val session: PtpSession) {

    /** Handshake required before a Sony body accepts remote commands. */
    suspend fun connect(): List<Int> {
        session.transaction(SonyOp.SDIO_CONNECT, listOf(1, 0, 0)).requireOk(SonyOp.SDIO_CONNECT)
        session.transaction(SonyOp.SDIO_CONNECT, listOf(2, 0, 0)).requireOk(SonyOp.SDIO_CONNECT)
        // Newer bodies use protocol version 300 (0x12C), older ones 200 (0xC8).
        var ext = session.transaction(SonyOp.SDIO_GET_EXT_DEVICE_INFO, listOf(0x12C))
        if (!ext.ok) ext = session.transaction(SonyOp.SDIO_GET_EXT_DEVICE_INFO, listOf(0xC8))
        ext.requireOk(SonyOp.SDIO_GET_EXT_DEVICE_INFO)
        session.transaction(SonyOp.SDIO_CONNECT, listOf(3, 0, 0)).requireOk(SonyOp.SDIO_CONNECT)
        return parseExtDeviceInfo(ext.data)
    }

    suspend fun readAllProperties(): Map<Int, SonyProperty> {
        val r = session.transaction(SonyOp.GET_ALL_DEVICE_PROP_DATA).requireOk(SonyOp.GET_ALL_DEVICE_PROP_DATA)
        return parseAllPropData(r.data ?: return emptyMap())
    }

    suspend fun setPropertyA(prop: SonyProperty, value: Long) {
        val data = PtpWriter().scalar(prop.dataType, value).toByteArray()
        session.transaction(SonyOp.SET_CONTROL_DEVICE_A, listOf(prop.code.toLong()), data).requireOk(SonyOp.SET_CONTROL_DEVICE_A)
    }

    /** Button-style control (half/full press, or +1/-1 stepping). */
    suspend fun setControlB(code: Int, value: Int) {
        val data = PtpWriter().u16(value).toByteArray()
        session.transaction(SonyOp.SET_CONTROL_DEVICE_B, listOf(code.toLong()), data).requireOk(SonyOp.SET_CONTROL_DEVICE_B)
    }

    /** Presses and releases the shutter (S1 then S2) as libgphoto2 does for Sony bodies. */
    suspend fun triggerShutter(halfPressMs: Long = 200) {
        setControlB(SonyProp.AUTOFOCUS_HALF_PRESS, 2)
        delay(halfPressMs)
        setControlB(SonyProp.SHUTTER_FULL_PRESS, 2)
        delay(80)
        setControlB(SonyProp.SHUTTER_FULL_PRESS, 1)
        setControlB(SonyProp.AUTOFOCUS_HALF_PRESS, 1)
    }

    /** Number of captured images waiting in the camera buffer (OBJECT_IN_MEMORY > 0x8000). */
    fun pendingCaptures(props: Map<Int, SonyProperty>): Int {
        val v = props[SonyProp.OBJECT_IN_MEMORY]?.current ?: return 0
        return if (v > 0x8000) (v - 0x8000).toInt() else 0
    }

    /** Fetches one live-view JPEG frame (virtual handle 0xFFFFC002). Returns null if not available. */
    suspend fun liveViewFrame(): ByteArray? {
        val r = session.transaction(PtpOp.GET_OBJECT, listOf(SonyOp.HANDLE_LIVE_VIEW))
        if (!r.ok) return null
        return extractJpeg(r.data ?: return null)
    }

    companion object {
        fun parseExtDeviceInfo(data: ByteArray?): List<Int> {
            if (data == null || data.size < 6) return emptyList()
            return runCatching {
                val r = PtpReader(data)
                r.u16() // protocol version
                val props = r.u16Array()
                val controls = if (r.remaining >= 4) r.u16Array() else emptyList()
                props + controls
            }.getOrDefault(emptyList())
        }

        private fun plausibleCode(c: Int) = c in 0x5000..0x5FFF || c in 0xD000..0xDFFF

        fun parseAllPropData(data: ByteArray): Map<Int, SonyProperty> {
            val result = LinkedHashMap<Int, SonyProperty>()
            if (data.size < 8) return result
            val r = PtpReader(data, 8) // u64 count header
            while (r.remaining >= 6) {
                val start = r.pos
                try {
                    val code = r.u16(); val type = r.u16(); val getSet = r.u8(); val enabled = r.u8()
                    if (!plausibleCode(code)) break
                    r.value(type) // factory default
                    val currentAny = r.value(type)
                    val form = r.u8()
                    var enums = emptyList<Long>(); var min: Long? = null; var max: Long? = null; var step: Long? = null
                    when (form) {
                        1 -> if (type != PtpDataType.STRING) { min = r.scalar(type); max = r.scalar(type); step = r.scalar(type) }
                        2 -> {
                            val n = r.u16()
                            enums = List(n) { r.scalar(type) }
                            // Newer protocol versions append a second ("settable") enum list.
                            if (r.remaining >= 2) {
                                val save = r.pos
                                val peek = r.u16()
                                if (!plausibleCode(peek) && peek <= 512 && r.remaining >= peek * PtpDataType.size(type)) {
                                    val second = List(peek) { r.scalar(type) }
                                    if (r.remaining == 0 || (r.remaining >= 2 && plausibleCode(PtpReader(data, r.pos).u16()))) {
                                        if (second.isNotEmpty()) enums = second
                                    } else r.pos = save
                                } else r.pos = save
                            }
                        }
                    }
                    result[code] = SonyProperty(
                        code, type, getSet, enabled,
                        current = (currentAny as? Long) ?: 0L, enumValues = enums, rangeMin = min, rangeMax = max, rangeStep = step,
                        currentString = currentAny as? String,
                    )
                } catch (e: PtpProtocolException) {
                    r.pos = start
                    break
                }
            }
            return result
        }

        /** Finds the JPEG (SOI..EOI) inside a Sony live-view object which has a vendor header. */
        fun extractJpeg(data: ByteArray): ByteArray? {
            var start = -1
            for (i in 0 until data.size - 1) if (data[i] == 0xFF.toByte() && data[i + 1] == 0xD8.toByte()) { start = i; break }
            if (start < 0) return null
            var end = -1
            for (i in data.size - 2 downTo start) if (data[i] == 0xFF.toByte() && data[i + 1] == 0xD9.toByte()) { end = i + 2; break }
            if (end < 0) return null
            return data.copyOfRange(start, end)
        }
    }
}

/** Human-readable formatting of Sony property values. */
object SonyValueFormat {
    fun iso(v: Long): String = when {
        v == 0xFFFFFFL || v == 0xFFFFFFFFL -> "ISO AUTO"
        else -> "ISO ${v and 0xFFFFFF}"
    }

    fun shutter(v: Long): String {
        if (v == 0L) return "BULB"
        val num = (v shr 16) and 0xFFFF; val den = v and 0xFFFF
        if (den == 0L) return "—"
        return when {
            num == 1L && den > 1 -> "1/$den"
            den == 1L -> "${num}\""
            den == 10L -> "${num / 10.0}\""
            else -> "$num/$den"
        }
    }

    fun fNumber(v: Long): String = if (v <= 0) "—" else "f/" + (if (v % 100 == 0L) "${v / 100}" else "%.1f".format(v / 100.0))

    fun exposureComp(v: Long): String {
        val ev = v.toShort() / 1000.0
        return (if (ev > 0) "+" else "") + "%.1f EV".format(ev)
    }

    fun whiteBalance(v: Long): String = when (v.toInt()) {
        0x0002 -> "AWB"; 0x0004 -> "Daylight"; 0x8011 -> "Shade"; 0x8010 -> "Cloudy"; 0x0006 -> "Tungsten"
        0x8001 -> "Fluor. Warm"; 0x8002 -> "Fluor. Cool"; 0x8003 -> "Fluor. Day White"; 0x8004 -> "Fluor. Daylight"
        0x0007 -> "Flash"; 0x8012 -> "Color Temp."; 0x8020, 0x8021, 0x8022, 0x8023 -> "Custom"; 0x8030 -> "Underwater"
        else -> "WB 0x%04X".format(v)
    }

    fun focusFound(v: Long): String = when (v) { 2L -> "Focused"; 1L -> "Not focused"; 3L -> "Focus failed"; else -> "—" }

    fun format(code: Int, v: Long): String = when (code) {
        SonyProp.ISO -> iso(v)
        SonyProp.SHUTTER_SPEED -> shutter(v)
        SonyProp.F_NUMBER -> fNumber(v)
        SonyProp.EXPOSURE_COMPENSATION -> exposureComp(v)
        SonyProp.WHITE_BALANCE -> whiteBalance(v)
        SonyProp.FOCUS_FOUND -> focusFound(v)
        SonyProp.BATTERY_LEVEL -> if (v in 0..100) "$v %" else "—"
        else -> "0x%X".format(v)
    }
}
