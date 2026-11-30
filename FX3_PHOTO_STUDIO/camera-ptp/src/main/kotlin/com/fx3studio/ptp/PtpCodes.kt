package com.fx3studio.ptp

/** PTP (ISO 15740) codes used by the app. */
object PtpOp {
    const val GET_DEVICE_INFO = 0x1001
    const val OPEN_SESSION = 0x1002
    const val CLOSE_SESSION = 0x1003
    const val GET_STORAGE_IDS = 0x1004
    const val GET_STORAGE_INFO = 0x1005
    const val GET_NUM_OBJECTS = 0x1006
    const val GET_OBJECT_HANDLES = 0x1007
    const val GET_OBJECT_INFO = 0x1008
    const val GET_OBJECT = 0x1009
    const val GET_THUMB = 0x100A
    const val GET_PARTIAL_OBJECT = 0x101B
}

/**
 * Sony vendor extension ("PC Remote" USB mode). These codes are NOT from an official Sony document; they are the
 * values implemented by the open-source libgphoto2 project (camlibs/ptp2), which talks to Sony Alpha/FX bodies.
 */
object SonyOp {
    const val SDIO_CONNECT = 0x9201
    const val SDIO_GET_EXT_DEVICE_INFO = 0x9202
    const val GET_DEVICE_PROP_DESC = 0x9203
    const val GET_DEVICE_PROP_VALUE = 0x9204
    const val SET_CONTROL_DEVICE_A = 0x9205
    const val GET_CONTROL_DEVICE_DESC = 0x9206
    const val SET_CONTROL_DEVICE_B = 0x9207
    const val GET_ALL_DEVICE_PROP_DATA = 0x9209

    /** Virtual object handles in PC Remote mode. */
    const val HANDLE_CAPTURED_IMAGE = 0xFFFFC001L
    const val HANDLE_LIVE_VIEW = 0xFFFFC002L

    const val VENDOR_EXTENSION_ID = 0x11L
}

object SonyProp {
    const val WHITE_BALANCE = 0x5005
    const val F_NUMBER = 0x5007
    const val FOCUS_MODE = 0x500A
    const val EXPOSURE_MODE = 0x500E
    const val EXPOSURE_COMPENSATION = 0x5010
    const val SHUTTER_SPEED = 0xD20D
    const val FOCUS_FOUND = 0xD213
    const val OBJECT_IN_MEMORY = 0xD215
    const val BATTERY_LEVEL = 0xD218
    const val ISO = 0xD21E
    const val AUTOFOCUS_HALF_PRESS = 0xD2C1 // S1
    const val SHUTTER_FULL_PRESS = 0xD2C2 // S2
}

object PtpResponse {
    const val OK = 0x2001
    const val GENERAL_ERROR = 0x2002
    const val SESSION_NOT_OPEN = 0x2003
    const val OPERATION_NOT_SUPPORTED = 0x2005
    const val INVALID_OBJECT_HANDLE = 0x2009
    const val ACCESS_DENIED = 0x200F
    const val STORE_NOT_AVAILABLE = 0x2013
    const val DEVICE_BUSY = 0x2019
    const val SESSION_ALREADY_OPEN = 0x201E

    fun name(code: Int) = when (code) {
        OK -> "OK"; GENERAL_ERROR -> "General error"; SESSION_NOT_OPEN -> "Session not open"
        OPERATION_NOT_SUPPORTED -> "Operation not supported"; INVALID_OBJECT_HANDLE -> "Invalid object handle"
        ACCESS_DENIED -> "Access denied"; STORE_NOT_AVAILABLE -> "Storage not available (card missing?)"
        DEVICE_BUSY -> "Device busy"; SESSION_ALREADY_OPEN -> "Session already open"
        else -> "Response 0x%04X".format(code)
    }
}

object PtpEvent {
    const val OBJECT_ADDED = 0x4002
    const val OBJECT_REMOVED = 0x4003
    const val STORE_ADDED = 0x4004
    const val STORE_REMOVED = 0x4005
    const val DEVICE_PROP_CHANGED = 0x4006
    const val DEVICE_INFO_CHANGED = 0x4008
    const val STORE_FULL = 0x400A
    const val CAPTURE_COMPLETE = 0x400D
    /** Sony vendor events (libgphoto2). */
    const val SONY_OBJECT_ADDED = 0xC201
    const val SONY_PROPERTY_CHANGED = 0xC203
}

object PtpFormat {
    const val UNDEFINED = 0x3000
    const val ASSOCIATION = 0x3001 // folder
    const val EXIF_JPEG = 0x3801
    const val TIFF = 0x380D
    const val JFIF = 0x3808
    const val HEIF = 0xB815
    const val SONY_ARW = 0xB101

    fun isImage(format: Int, fileName: String): Boolean {
        if (format == EXIF_JPEG || format == JFIF || format == SONY_ARW || format == TIFF || format == HEIF) return true
        val ext = fileName.substringAfterLast('.', "").lowercase()
        return ext in setOf("jpg", "jpeg", "arw", "hif", "heif", "heic", "tif", "tiff", "dng")
    }
}

object PtpContainerType {
    const val COMMAND = 1
    const val DATA = 2
    const val RESPONSE = 3
    const val EVENT = 4
}

object PtpDataType {
    const val INT8 = 0x0001; const val UINT8 = 0x0002; const val INT16 = 0x0003; const val UINT16 = 0x0004
    const val INT32 = 0x0005; const val UINT32 = 0x0006; const val INT64 = 0x0007; const val UINT64 = 0x0008
    const val INT128 = 0x0009; const val UINT128 = 0x000A
    const val ARRAY_FLAG = 0x4000
    const val STRING = 0xFFFF

    fun size(type: Int): Int = when (type and 0x0FFF) {
        INT8, UINT8 -> 1; INT16, UINT16 -> 2; INT32, UINT32 -> 4; INT64, UINT64 -> 8; INT128, UINT128 -> 16
        else -> -1
    }
}
