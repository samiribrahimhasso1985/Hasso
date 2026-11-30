package com.fx3studio.app.aiconnect

import android.graphics.Bitmap
import android.util.Base64
import com.fx3studio.imaging.BitmapIO
import java.io.ByteArrayOutputStream

data class PreparedImage(val base64: String, val width: Int, val height: Int, val bytes: Int)

/**
 * Prepares a COPY of a photo for an approved upload: decoded with EXIF orientation, resized to the configured long
 * edge and re-encoded as JPEG. Re-encoding drops all metadata (GPS, serial numbers). The original stays untouched.
 */
object ImageUploadPreparer {
    fun fromPath(path: String, maxEdge: Int): PreparedImage? = BitmapIO.decode(path, if (maxEdge <= 0) 4096 else maxEdge)?.let { fromBitmap(it, maxEdge) }

    fun fromBitmap(src: Bitmap, maxEdge: Int): PreparedImage {
        val b = if (maxEdge > 0) BitmapIO.scaleDown(src, maxEdge) else src
        val out = ByteArrayOutputStream()
        b.compress(Bitmap.CompressFormat.JPEG, 88, out)
        val bytes = out.toByteArray()
        return PreparedImage(Base64.encodeToString(bytes, Base64.NO_WRAP), b.width, b.height, bytes.size)
    }
}
