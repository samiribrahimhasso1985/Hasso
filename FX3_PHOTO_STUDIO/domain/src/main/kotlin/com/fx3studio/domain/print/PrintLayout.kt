package com.fx3studio.domain.print

import kotlin.math.floor
import kotlin.math.max

data class PaperSize(val id: String, val name: String, val widthMm: Float, val heightMm: Float) {
    fun oriented(landscape: Boolean) = if (landscape == (widthMm > heightMm)) this else copy(widthMm = heightMm, heightMm = widthMm)

    companion object {
        val ALL = listOf(
            PaperSize("a4", "A4 (210 × 297 mm)", 210f, 297f),
            PaperSize("a5", "A5 (148 × 210 mm)", 148f, 210f),
            PaperSize("letter", "Letter (8.5 × 11 in)", 215.9f, 279.4f),
            PaperSize("10x15", "10 × 15 cm (4 × 6 in)", 101.6f, 152.4f),
            PaperSize("13x18", "13 × 18 cm (5 × 7 in)", 127f, 177.8f),
            PaperSize("20x25", "20 × 25 cm (8 × 10 in)", 203.2f, 254f),
        )
    }
}

enum class ImageFit { FIT, FILL }

data class PrintSettings(
    val paper: PaperSize = PaperSize.ALL.first(),
    val landscape: Boolean = false,
    val marginMm: Float = 5f,
    val spacingMm: Float = 3f,
    /** Requested image size; null = use the whole printable area divided by [columns] x [rows]. */
    val imageWidthMm: Float? = null,
    val imageHeightMm: Float? = null,
    val columns: Int = 1,
    val rows: Int = 1,
    val fit: ImageFit = ImageFit.FILL,
    val copies: Int = 1,
    val cutMarks: Boolean = false,
)

data class RectMm(val left: Float, val top: Float, val width: Float, val height: Float)

data class PageLayout(val pageWidthMm: Float, val pageHeightMm: Float, val cells: List<RectMm>)

object PrintLayoutEngine {
    /** Computes the cells on one page. When an explicit image size is set the grid is as large as fits. */
    fun layoutPage(s: PrintSettings): PageLayout {
        val paper = s.paper.oriented(s.landscape)
        val availW = paper.widthMm - 2 * s.marginMm
        val availH = paper.heightMm - 2 * s.marginMm
        require(availW > 0 && availH > 0) { "Margins are larger than the paper" }
        val cells = mutableListOf<RectMm>()
        if (s.imageWidthMm != null && s.imageHeightMm != null) {
            val w = s.imageWidthMm; val h = s.imageHeightMm
            val cols = max(0, floor((availW + s.spacingMm) / (w + s.spacingMm)).toInt())
            val rows = max(0, floor((availH + s.spacingMm) / (h + s.spacingMm)).toInt())
            val usedW = cols * w + (cols - 1).coerceAtLeast(0) * s.spacingMm
            val usedH = rows * h + (rows - 1).coerceAtLeast(0) * s.spacingMm
            val x0 = s.marginMm + (availW - usedW) / 2
            val y0 = s.marginMm + (availH - usedH) / 2
            for (r in 0 until rows) for (c in 0 until cols) cells += RectMm(x0 + c * (w + s.spacingMm), y0 + r * (h + s.spacingMm), w, h)
        } else {
            val cols = s.columns.coerceAtLeast(1); val rows = s.rows.coerceAtLeast(1)
            val w = (availW - (cols - 1) * s.spacingMm) / cols
            val h = (availH - (rows - 1) * s.spacingMm) / rows
            for (r in 0 until rows) for (c in 0 until cols) cells += RectMm(s.marginMm + c * (w + s.spacingMm), s.marginMm + r * (h + s.spacingMm), w, h)
        }
        return PageLayout(paper.widthMm, paper.heightMm, cells)
    }

    /** Distributes images (each repeated [PrintSettings.copies] times) across pages. */
    fun paginate(imageCount: Int, s: PrintSettings): List<List<Int>> {
        val perPage = layoutPage(s).cells.size
        if (perPage == 0 || imageCount == 0) return emptyList()
        val sequence = (0 until imageCount).flatMap { idx -> List(s.copies.coerceAtLeast(1)) { idx } }
        return sequence.chunked(perPage)
    }

    /** Source crop (normalised) that makes an image of [imgW]x[imgH] fill a cell of the given aspect. */
    fun fillCrop(imgW: Int, imgH: Int, cellW: Float, cellH: Float): FloatArray {
        val imgA = imgW.toFloat() / imgH; val cellA = cellW / cellH
        return if (imgA > cellA) { val w = cellA / imgA; floatArrayOf((1 - w) / 2, 0f, (1 + w) / 2, 1f) }
        else { val h = imgA / cellA; floatArrayOf(0f, (1 - h) / 2, 1f, (1 + h) / 2) }
    }

    fun mmToPoints(mm: Float) = mm / 25.4f * 72f
}

/**
 * Configurable ID/passport photo template. The app only produces correctly-sized prints; it does NOT validate
 * compliance with any country's rules (background, head size, expression, lighting, recency, etc.).
 */
data class PassportTemplate(
    val id: String,
    val name: String,
    val widthMm: Float,
    val heightMm: Float,
    /** Recommended chin-to-crown height range, informational only. */
    val headHeightMinMm: Float? = null,
    val headHeightMaxMm: Float? = null,
) {
    companion object {
        val PRESETS = listOf(
            PassportTemplate("35x45", "35 × 45 mm", 35f, 45f, 32f, 36f),
            PassportTemplate("2x2in", "2 × 2 in (51 × 51 mm)", 50.8f, 50.8f, 25.4f, 35f),
            PassportTemplate("33x48", "33 × 48 mm", 33f, 48f),
            PassportTemplate("40x50", "40 × 50 mm", 40f, 50f),
            PassportTemplate("custom", "Custom", 35f, 45f),
        )
    }
}
