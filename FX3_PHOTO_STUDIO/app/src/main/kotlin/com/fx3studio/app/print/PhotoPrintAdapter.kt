package com.fx3studio.app.print

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.pdf.PdfDocument
import android.os.Bundle
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import android.print.PageRange
import android.print.PrintAttributes
import android.print.PrintDocumentAdapter
import android.print.PrintDocumentInfo
import android.print.PrintManager
import com.fx3studio.domain.print.ImageFit
import com.fx3studio.domain.print.PrintLayoutEngine
import com.fx3studio.domain.print.PrintSettings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.FileOutputStream

/** Supplies a rendered bitmap (edits applied) for image [index], decoded to about [maxEdge] pixels. */
typealias PrintImageSource = suspend (index: Int, maxEdge: Int) -> Bitmap?

/** Draws one page (shared by the on-screen preview and the PDF sent to the Android Print Framework). */
object PrintPageRenderer {
    fun drawPage(canvas: Canvas, scale: Float, settings: PrintSettings, images: List<Bitmap?>) {
        val layout = PrintLayoutEngine.layoutPage(settings)
        canvas.drawColor(Color.WHITE)
        val paint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)
        val cut = Paint().apply { color = Color.GRAY; strokeWidth = 0.6f * scale / 2.83f }
        layout.cells.forEachIndexed { i, cell ->
            val bmp = images.getOrNull(i) ?: return@forEachIndexed
            val dst = RectF(cell.left * scale, cell.top * scale, (cell.left + cell.width) * scale, (cell.top + cell.height) * scale)
            if (settings.fit == ImageFit.FILL) {
                val c = PrintLayoutEngine.fillCrop(bmp.width, bmp.height, cell.width, cell.height)
                val src = Rect((c[0] * bmp.width).toInt(), (c[1] * bmp.height).toInt(), (c[2] * bmp.width).toInt(), (c[3] * bmp.height).toInt())
                canvas.drawBitmap(bmp, src, dst, paint)
            } else {
                val s = minOf(dst.width() / bmp.width, dst.height() / bmp.height)
                val w = bmp.width * s; val h = bmp.height * s
                canvas.drawBitmap(bmp, null, RectF(dst.centerX() - w / 2, dst.centerY() - h / 2, dst.centerX() + w / 2, dst.centerY() + h / 2), paint)
            }
            if (settings.cutMarks) {
                val m = 3f * scale
                listOf(dst.left to dst.top, dst.right to dst.top, dst.left to dst.bottom, dst.right to dst.bottom).forEach { (x, y) ->
                    canvas.drawLine(x - m, y, x - m / 3, y, cut); canvas.drawLine(x + m / 3, y, x + m, y, cut)
                    canvas.drawLine(x, y - m, x, y - m / 3, cut); canvas.drawLine(x, y + m / 3, x, y + m, cut)
                }
            }
        }
    }
}

class PhotoPrintAdapter(
    private val settings: PrintSettings,
    private val imageCount: Int,
    private val source: PrintImageSource,
) : PrintDocumentAdapter() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val pages = PrintLayoutEngine.paginate(imageCount, settings)

    override fun onLayout(old: PrintAttributes?, new: PrintAttributes, cancel: CancellationSignal, cb: LayoutResultCallback, extras: Bundle?) {
        if (cancel.isCanceled) { cb.onLayoutCancelled(); return }
        val info = PrintDocumentInfo.Builder("fx3_print.pdf").setContentType(PrintDocumentInfo.CONTENT_TYPE_PHOTO).setPageCount(pages.size).build()
        cb.onLayoutFinished(info, old != new)
    }

    override fun onWrite(range: Array<out PageRange>, dest: ParcelFileDescriptor, cancel: CancellationSignal, cb: WriteResultCallback) {
        scope.launch {
            try {
                withContext(Dispatchers.IO) {
                    val doc = PdfDocument()
                    val paper = settings.paper.oriented(settings.landscape)
                    val ptW = PrintLayoutEngine.mmToPoints(paper.widthMm).toInt(); val ptH = PrintLayoutEngine.mmToPoints(paper.heightMm).toInt()
                    val cells = PrintLayoutEngine.layoutPage(settings).cells
                    // Decode at ~300 dpi for the largest cell.
                    val maxEdge = ((cells.maxOfOrNull { maxOf(it.width, it.height) } ?: 100f) / 25.4f * 300f).toInt().coerceIn(600, 6000)
                    val decoded = HashMap<Int, Bitmap?>()
                    pages.forEachIndexed { pageIndex, imgs ->
                        if (cancel.isCanceled) return@withContext
                        if (range.none { pageIndex in it.start..it.end } && range.none { it == PageRange.ALL_PAGES }) return@forEachIndexed
                        val bitmaps = imgs.map { idx -> decoded.getOrPut(idx) { source(idx, maxEdge) } }
                        val page = doc.startPage(PdfDocument.PageInfo.Builder(ptW, ptH, pageIndex).create())
                        PrintPageRenderer.drawPage(page.canvas, 72f / 25.4f, settings, bitmaps)
                        doc.finishPage(page)
                    }
                    FileOutputStream(dest.fileDescriptor).use { doc.writeTo(it) }
                    doc.close()
                }
                if (cancel.isCanceled) cb.onWriteCancelled() else cb.onWriteFinished(arrayOf(PageRange.ALL_PAGES))
            } catch (e: Exception) {
                cb.onWriteFailed(e.message)
            }
        }
    }

    override fun onFinish() { scope.launch { } }

    companion object {
        fun mediaSize(s: PrintSettings): PrintAttributes.MediaSize {
            val p = s.paper
            val base = when (p.id) {
                "a4" -> PrintAttributes.MediaSize.ISO_A4
                "a5" -> PrintAttributes.MediaSize.ISO_A5
                "letter" -> PrintAttributes.MediaSize.NA_LETTER
                "10x15" -> PrintAttributes.MediaSize.NA_INDEX_4X6
                else -> PrintAttributes.MediaSize(p.id, p.name, (p.widthMm / 25.4f * 1000).toInt(), (p.heightMm / 25.4f * 1000).toInt())
            }
            return if (s.landscape) base.asLandscape() else base.asPortrait()
        }

        fun print(context: Context, settings: PrintSettings, imageCount: Int, source: PrintImageSource) {
            val pm = context.getSystemService(Context.PRINT_SERVICE) as PrintManager
            val attrs = PrintAttributes.Builder()
                .setMediaSize(mediaSize(settings))
                .setColorMode(PrintAttributes.COLOR_MODE_COLOR)
                .setMinMargins(PrintAttributes.Margins.NO_MARGINS)
                .build()
            pm.print("FX3 Photo Studio", PhotoPrintAdapter(settings, imageCount, source), attrs)
        }
    }
}
