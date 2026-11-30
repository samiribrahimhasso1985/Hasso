package com.fx3studio.imaging

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.provider.MediaStore
import androidx.documentfile.provider.DocumentFile
import androidx.exifinterface.media.ExifInterface
import com.fx3studio.domain.imaging.CpuImageProcessor
import com.fx3studio.domain.imaging.EditParams
import com.fx3studio.domain.model.Photo
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.withContext
import java.io.File
import java.io.OutputStream
import java.util.concurrent.Executors

enum class RenderBackend { GPU, CPU }

/**
 * Renders non-destructive edits. All GL work happens on one dedicated thread that owns the EGL context.
 * Falls back to the CPU implementation when ES 3.0 is unavailable or the image exceeds GL_MAX_TEXTURE_SIZE.
 */
class ImageRenderer(private val preferGpu: Boolean = true) {
    private val glThread = Executors.newSingleThreadExecutor { r -> Thread(r, "fx3-gl").apply { isDaemon = true } }
    private val glDispatcher = glThread.asCoroutineDispatcher()
    private var gl: GlImageRenderer? = null
    private var glTried = false
    @Volatile var lastBackend: RenderBackend = RenderBackend.CPU
        private set

    val gpuAvailable: Boolean get() = gl != null

    suspend fun warmUp() = withContext(glDispatcher) { ensureGl() }

    private fun ensureGl(): GlImageRenderer? {
        if (!glTried && preferGpu) { glTried = true; gl = GlImageRenderer.create() }
        return gl
    }

    /** Decodes [path] (max [maxEdge] px), applies geometry and the tonal pipeline. */
    suspend fun render(path: String, params: EditParams, maxEdge: Int): Bitmap? = withContext(glDispatcher) {
        val decoded = BitmapIO.decode(path, maxEdge) ?: return@withContext null
        renderBitmapLocked(decoded, params)
    }

    suspend fun renderBitmap(src: Bitmap, params: EditParams): Bitmap = withContext(glDispatcher) { renderBitmapLocked(src, params) }

    private fun renderBitmapLocked(src: Bitmap, params: EditParams): Bitmap {
        val geo = GeometryRenderer.apply(src, params.geometry)
        val tonal = params.copy(geometry = com.fx3studio.domain.imaging.GeometryParams())
        if (tonal.isNeutral) { lastBackend = RenderBackend.CPU; return geo }
        val renderer = ensureGl()
        if (renderer != null && renderer.canRender(geo.width, geo.height)) {
            val ok = runCatching { renderer.render(geo, tonal) }.getOrNull()
            if (ok != null) { lastBackend = RenderBackend.GPU; return ok }
        }
        lastBackend = RenderBackend.CPU
        val out = CpuImageProcessor.process(BitmapIO.pixels(geo), geo.width, geo.height, tonal)
        return BitmapIO.fromPixels(out, geo.width, geo.height)
    }
}

data class ExportOptions(val quality: Int = 95, val stripLocation: Boolean = true, val maxEdge: Int = Int.MAX_VALUE)

/** Writes rendered images or untouched originals to shared storage (MediaStore) or a SAF folder. */
class ExportManager(private val context: Context, private val renderer: ImageRenderer) {

    /** Renders the edit at full resolution and returns the bitmap. */
    suspend fun renderFull(photo: Photo, params: EditParams, maxEdge: Int = Int.MAX_VALUE): Bitmap? =
        renderer.render(photo.editSourcePath, params, maxEdge)

    /** Saves a rendered JPEG into Pictures/FX3 Studio[/sub]. Returns the content Uri. */
    suspend fun exportRendered(photo: Photo, params: EditParams, opts: ExportOptions, subFolder: String? = null): Uri =
        withContext(kotlinx.coroutines.Dispatchers.IO) {
            val bmp = renderFull(photo, params, opts.maxEdge) ?: throw IllegalStateException("Cannot decode ${photo.fileName}")
            val name = photo.fileName.substringBeforeLast('.') + "_edit.jpg"
            val uri = insertMedia(name, "image/jpeg", subFolder)
            writeJpegWithExif(uri, bmp, photo, opts)
            uri
        }

    /** Copies the untouched original (e.g. ARW) to shared storage. */
    suspend fun exportOriginal(photo: Photo, subFolder: String? = null): Uri = withContext(kotlinx.coroutines.Dispatchers.IO) {
        val uri = insertMedia(photo.fileName, if (photo.isRaw) "image/x-sony-arw" else photo.mimeType, subFolder)
        context.contentResolver.openOutputStream(uri)!!.use { out -> File(photo.originalPath).inputStream().use { it.copyTo(out) } }
        finishPending(uri)
        uri
    }

    /** Exports into a user-selected SAF tree (e.g. USB stick / SD card / cloud provider). */
    suspend fun exportToTree(tree: Uri, photo: Photo, params: EditParams?, opts: ExportOptions): Uri = withContext(kotlinx.coroutines.Dispatchers.IO) {
        val dir = DocumentFile.fromTreeUri(context, tree) ?: throw IllegalArgumentException("Invalid folder")
        if (params == null) {
            val f = dir.createFile(photo.mimeType, photo.fileName) ?: throw IllegalStateException("Cannot create file")
            context.contentResolver.openOutputStream(f.uri)!!.use { out -> File(photo.originalPath).inputStream().use { it.copyTo(out) } }
            f.uri
        } else {
            val bmp = renderFull(photo, params, opts.maxEdge) ?: throw IllegalStateException("Cannot decode ${photo.fileName}")
            val f = dir.createFile("image/jpeg", photo.fileName.substringBeforeLast('.') + "_edit.jpg") ?: throw IllegalStateException("Cannot create file")
            val tmp = File.createTempFile("export", ".jpg", context.cacheDir)
            BitmapIO.saveJpeg(bmp, tmp, opts.quality); copyExif(photo, tmp, opts)
            context.contentResolver.openOutputStream(f.uri)!!.use { out -> tmp.inputStream().use { it.copyTo(out) } }
            tmp.delete()
            f.uri
        }
    }

    /** Renders to a private cache file (for printing, sharing and the local share server). */
    suspend fun renderToCacheFile(photo: Photo, params: EditParams, opts: ExportOptions): File = withContext(kotlinx.coroutines.Dispatchers.IO) {
        val bmp = renderFull(photo, params, opts.maxEdge) ?: throw IllegalStateException("Cannot decode ${photo.fileName}")
        val dir = File(context.cacheDir, "shared").also { it.mkdirs() }
        val f = File(dir, "${photo.id}_${System.currentTimeMillis()}.jpg")
        BitmapIO.saveJpeg(bmp, f, opts.quality); copyExif(photo, f, opts)
        f
    }

    private fun insertMedia(name: String, mime: String, sub: String?): Uri {
        val values = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, name)
            put(MediaStore.Images.Media.MIME_TYPE, mime)
            put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/FX3 Studio" + (sub?.let { "/" + it.replace("/", "_") } ?: ""))
            put(MediaStore.Images.Media.IS_PENDING, 1)
        }
        return context.contentResolver.insert(MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), values)
            ?: throw IllegalStateException("MediaStore insert failed")
    }

    private fun finishPending(uri: Uri) {
        context.contentResolver.update(uri, ContentValues().apply { put(MediaStore.Images.Media.IS_PENDING, 0) }, null, null)
    }

    private fun writeJpegWithExif(uri: Uri, bmp: Bitmap, photo: Photo, opts: ExportOptions) {
        val tmp = File.createTempFile("export", ".jpg", context.cacheDir)
        try {
            BitmapIO.saveJpeg(bmp, tmp, opts.quality)
            copyExif(photo, tmp, opts)
            context.contentResolver.openOutputStream(uri)!!.use { out: OutputStream -> tmp.inputStream().use { it.copyTo(out) } }
            finishPending(uri)
        } finally { tmp.delete() }
    }

    /** Copies descriptive EXIF (camera, lens, exposure, date) but never GPS when stripping is enabled. */
    private fun copyExif(photo: Photo, target: File, opts: ExportOptions) {
        runCatching {
            val src = ExifInterface(photo.displayPath)
            val dst = ExifInterface(target)
            val tags = listOf(
                ExifInterface.TAG_MAKE, ExifInterface.TAG_MODEL, ExifInterface.TAG_LENS_MODEL, ExifInterface.TAG_DATETIME_ORIGINAL,
                ExifInterface.TAG_EXPOSURE_TIME, ExifInterface.TAG_F_NUMBER, ExifInterface.TAG_PHOTOGRAPHIC_SENSITIVITY,
                ExifInterface.TAG_FOCAL_LENGTH, ExifInterface.TAG_ARTIST, ExifInterface.TAG_COPYRIGHT,
            ) + if (opts.stripLocation) emptyList() else listOf(
                ExifInterface.TAG_GPS_LATITUDE, ExifInterface.TAG_GPS_LATITUDE_REF, ExifInterface.TAG_GPS_LONGITUDE, ExifInterface.TAG_GPS_LONGITUDE_REF,
            )
            tags.forEach { t -> src.getAttribute(t)?.let { dst.setAttribute(t, it) } }
            dst.setAttribute(ExifInterface.TAG_SOFTWARE, "FX3 Photo Studio")
            dst.setAttribute(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL.toString())
            dst.saveAttributes()
        }
    }
}
