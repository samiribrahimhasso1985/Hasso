package com.fx3studio.feature.background.data

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import com.fx3studio.domain.background.BackdropRenderer
import com.fx3studio.domain.background.BackgroundCategory
import com.fx3studio.domain.background.BackgroundCompositor
import com.fx3studio.feature.background.domain.BackgroundOption
import com.fx3studio.feature.background.domain.BackgroundSource
import com.fx3studio.imaging.BitmapIO
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext
import java.io.File
import java.io.InputStream
import java.util.UUID

/**
 * Built-in + photographer-imported + AI-generated backgrounds. Imported / generated files are stored privately in
 * [dir]/<category>/<id>.(jpg|png) and survive app restarts.
 */
class BackgroundRepository(private val dir: File) {
    private val _options = MutableStateFlow(load())
    val options: StateFlow<List<BackgroundOption>> = _options
    private val thumbs = LruCache<String, Bitmap>(64)

    private fun load(): List<BackgroundOption> {
        val files = BackgroundCategory.entries.flatMap { cat ->
            File(dir, cat.name).listFiles()?.filter { it.isFile && it.length() > 0 }?.sortedByDescending { it.lastModified() }?.map { f ->
                val src = if (cat == BackgroundCategory.AI_GENERATED) BackgroundSource.AI_GENERATED else BackgroundSource.IMPORTED
                val label = f.nameWithoutExtension.substringAfter("__", "").ifBlank { f.nameWithoutExtension }.replace('_', ' ').take(40)
                BackgroundOption("file:" + f.name.substringBefore("__"), mapOf("en" to label), cat, src, f.absolutePath)
            } ?: emptyList()
        }
        return BackgroundCatalog.defaultBackgrounds + files
    }

    fun refresh() { _options.value = load() }

    fun find(id: String): BackgroundOption? = _options.value.firstOrNull { it.id == id }

    suspend fun import(category: BackgroundCategory, input: InputStream, label: String): BackgroundOption = withContext(Dispatchers.IO) {
        val id = UUID.randomUUID().toString().take(10)
        val target = File(File(dir, category.name).also { it.mkdirs() }, "${id}__${safe(label)}.jpg")
        val bytes = input.readBytes()
        val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: throw IllegalArgumentException("Not an image")
        BitmapIO.scaleDown(bmp, 6000).let { b -> target.outputStream().use { b.compress(Bitmap.CompressFormat.JPEG, 95, it) } }
        refresh(); find("file:$id")!!
    }

    suspend fun saveGenerated(bytes: ByteArray, prompt: String): BackgroundOption = withContext(Dispatchers.IO) {
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: throw IllegalArgumentException("The provider returned no decodable image")
        val id = UUID.randomUUID().toString().take(10)
        File(File(dir, BackgroundCategory.AI_GENERATED.name).also { it.mkdirs() }, "${id}__${safe(prompt)}.png").writeBytes(bytes)
        refresh(); find("file:$id")!!
    }

    fun delete(option: BackgroundOption) {
        if (option.source != BackgroundSource.BUILT_IN) option.filePath?.let { File(it).delete() }
        thumbs.remove(option.id); refresh()
    }

    private fun safe(s: String) = s.replace(Regex("[^A-Za-z0-9 _-]"), "").trim().replace(' ', '_').take(40).ifBlank { "background" }

    /** Background pixels covering exactly w×h. Built-ins are rendered at that resolution (no upscaling). */
    suspend fun pixels(option: BackgroundOption, w: Int, h: Int): IntArray = withContext(Dispatchers.Default) {
        when (option.source) {
            BackgroundSource.BUILT_IN -> BackdropRenderer.render(option.id, w, h)
            else -> {
                val b = BitmapIO.decode(option.filePath ?: error("missing file"), max(w, h) * 2) ?: error("Cannot decode background")
                BackgroundCompositor.cover(BitmapIO.pixels(b), b.width, b.height, w, h)
            }
        }
    }

    /** Real preview thumbnail of the background (rendered/decoded, cached). */
    suspend fun thumbnail(option: BackgroundOption, w: Int = 300, h: Int = 200): Bitmap {
        thumbs.get(option.id)?.let { return it }
        val px = pixels(option, w, h)
        return BitmapIO.fromPixels(px, w, h).also { thumbs.put(option.id, it) }
    }

    private fun max(a: Int, b: Int) = if (a > b) a else b
}
