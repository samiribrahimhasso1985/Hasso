package com.fx3studio.app.ui.print

import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.fx3studio.app.AppContainer
import com.fx3studio.app.R
import com.fx3studio.app.print.PhotoPrintAdapter
import com.fx3studio.app.print.PrintPageRenderer
import com.fx3studio.app.ui.Navigator
import com.fx3studio.app.ui.components.AdaptivePanes
import com.fx3studio.app.ui.components.ChipRow
import com.fx3studio.app.ui.components.LabeledSlider
import com.fx3studio.app.ui.components.PhotoPickerDialog
import com.fx3studio.app.ui.components.PhotoThumb
import com.fx3studio.app.ui.components.ScreenTitle
import com.fx3studio.app.ui.components.SectionCard
import com.fx3studio.app.ui.theme.StudioColors
import com.fx3studio.domain.model.Photo
import com.fx3studio.domain.print.ImageFit
import com.fx3studio.domain.print.PaperSize
import com.fx3studio.domain.print.PassportTemplate
import com.fx3studio.domain.print.PrintLayoutEngine
import com.fx3studio.domain.print.PrintSettings
import kotlin.math.roundToInt

@Composable
fun PrintScreen(c: AppContainer, nav: Navigator, initialIds: List<Long>) {
    val ctx = LocalContext.current
    val all by c.photos.observeRecent(500).collectAsStateWithLifecycle(emptyList())
    var chosen by remember { mutableStateOf<List<Photo>>(emptyList()) }
    var picker by remember { mutableStateOf(false) }
    var s by remember { mutableStateOf(PrintSettings()) }
    var passport by remember { mutableStateOf<PassportTemplate?>(null) }
    var preview by remember { mutableStateOf<Bitmap?>(null) }
    var page by remember { mutableIntStateOf(0) }
    LaunchedEffect(initialIds, all.size) { if (chosen.isEmpty() && initialIds.isNotEmpty()) chosen = all.filter { it.id in initialIds } }
    if (picker) PhotoPickerDialog(all, true, chosen.map { it.id }.toSet(), { picker = false }) { chosen = it }

    val layoutOk = runCatching { PrintLayoutEngine.layoutPage(s) }.isSuccess
    val pages = if (layoutOk) PrintLayoutEngine.paginate(chosen.size, s) else emptyList()

    // Render an on-screen preview of the current page using the same renderer as the PDF.
    LaunchedEffect(s, chosen, page) {
        if (!layoutOk || pages.isEmpty()) { preview = null; return@LaunchedEffect }
        val paper = s.paper.oriented(s.landscape)
        val scale = 4f // px per mm
        val bmp = Bitmap.createBitmap((paper.widthMm * scale).roundToInt(), (paper.heightMm * scale).roundToInt(), Bitmap.Config.ARGB_8888)
        val imgs = pages.getOrNull(page.coerceAtMost(pages.lastIndex))?.map { idx -> chosen.getOrNull(idx)?.let { p -> c.renderer.render(p.editSourcePath, c.effectiveParams(p), 800) } } ?: emptyList()
        PrintPageRenderer.drawPage(android.graphics.Canvas(bmp), scale, s, imgs)
        preview = bmp
    }

    AdaptivePanes(Modifier.fillMaxSize().padding(24.dp), 380.dp, paneStart = true, pane = { pm ->
        Column(pm.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            ScreenTitle(stringResource(R.string.nav_print))
            SectionCard {
                Button(onClick = { picker = true }) { Text(stringResource(R.string.action_select_photo) + " (${chosen.size})") }
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.padding(top = 8.dp)) { chosen.take(6).forEach { PhotoThumb(it, Modifier.width(48.dp)) } }
            }
            SectionCard(stringResource(R.string.print_paper)) {
                ChipRow(PaperSize.ALL.map { it.name to (it.id == s.paper.id) }, { s = s.copy(paper = PaperSize.ALL[it]) })
                Row(verticalAlignment = Alignment.CenterVertically) { Text(stringResource(R.string.print_landscape), Modifier.weight(1f)); Switch(s.landscape, { v -> s = s.copy(landscape = v) }) }
                LabeledSlider(stringResource(R.string.print_margins), s.marginMm, 0f..25f, { v -> s = s.copy(marginMm = v) }, format = { "%.0f".format(it) })
                LabeledSlider(stringResource(R.string.print_spacing), s.spacingMm, 0f..15f, { v -> s = s.copy(spacingMm = v) }, format = { "%.0f".format(it) })
                Row(verticalAlignment = Alignment.CenterVertically) { Text(stringResource(R.string.print_cut_marks), Modifier.weight(1f)); Switch(s.cutMarks, { v -> s = s.copy(cutMarks = v) }) }
            }
            SectionCard(stringResource(R.string.print_layout)) {
                ChipRow(listOf(stringResource(R.string.print_fill) to (s.fit == ImageFit.FILL), stringResource(R.string.print_fit) to (s.fit == ImageFit.FIT)), { s = s.copy(fit = if (it == 0) ImageFit.FILL else ImageFit.FIT) })
                if (s.imageWidthMm == null) {
                    LabeledSlider(stringResource(R.string.print_grid) + " ↔", s.columns.toFloat(), 1f..6f, { v -> s = s.copy(columns = v.roundToInt()) }, format = { "${it.roundToInt()}" })
                    LabeledSlider(stringResource(R.string.print_grid) + " ↕", s.rows.toFloat(), 1f..6f, { v -> s = s.copy(rows = v.roundToInt()) }, format = { "${it.roundToInt()}" })
                }
                Text(stringResource(R.string.print_size))
                val sizes = listOf("Auto" to null, "9×13" to (89f to 127f), "10×15" to (102f to 152f), "13×18" to (127f to 178f), "6×9" to (60f to 90f))
                ChipRow(sizes.map { it.first to (s.imageWidthMm == it.second?.first && passport == null) }, { i ->
                    passport = null; val v = sizes[i].second; s = s.copy(imageWidthMm = v?.first, imageHeightMm = v?.second)
                })
                LabeledSlider(stringResource(R.string.print_copies), s.copies.toFloat(), 1f..12f, { v -> s = s.copy(copies = v.roundToInt()) }, format = { "${it.roundToInt()}" })
            }
            SectionCard(stringResource(R.string.print_passport)) {
                ChipRow(PassportTemplate.PRESETS.map { it.name to (passport?.id == it.id) }, { i ->
                    val t = PassportTemplate.PRESETS[i]; passport = t
                    s = s.copy(imageWidthMm = t.widthMm, imageHeightMm = t.heightMm, fit = ImageFit.FILL, cutMarks = true, spacingMm = 2f)
                })
                passport?.let { t ->
                    if (t.id == "custom") {
                        LabeledSlider("W (mm)", s.imageWidthMm ?: 35f, 20f..80f, { v -> s = s.copy(imageWidthMm = v.roundToInt().toFloat()) }, format = { "%.0f".format(it) })
                        LabeledSlider("H (mm)", s.imageHeightMm ?: 45f, 20f..80f, { v -> s = s.copy(imageHeightMm = v.roundToInt().toFloat()) }, format = { "%.0f".format(it) })
                    }
                    if (t.headHeightMinMm != null) Text("Head height guide: ${t.headHeightMinMm?.roundToInt()}–${t.headHeightMaxMm?.roundToInt()} mm", color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text(stringResource(R.string.print_passport_note), color = StudioColors.Amber, style = MaterialTheme.typography.bodyMedium)
                }
            }
        } }, main = { mm ->
        Column(mm) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.print_preview) + " · " + stringResource(R.string.print_pages, pages.size), style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
                OutlinedButton(onClick = { page = (page - 1).coerceAtLeast(0) }, enabled = page > 0) { Text("‹") }
                Text(" ${page + 1} ")
                OutlinedButton(onClick = { page = (page + 1).coerceAtMost(pages.lastIndex) }, enabled = page < pages.lastIndex) { Text("›") }
                Spacer(Modifier.width(12.dp))
                Button(onClick = {
                    val photos = chosen
                    PhotoPrintAdapter.print(ctx, s, photos.size) { idx, edge -> photos.getOrNull(idx)?.let { p -> c.renderer.render(p.editSourcePath, c.effectiveParams(p), edge) } }
                }, enabled = chosen.isNotEmpty() && layoutOk) { Text(stringResource(R.string.action_print)) }
            }
            Spacer(Modifier.height(12.dp))
            Box(Modifier.weight(1f).fillMaxWidth().background(StudioColors.Black), contentAlignment = Alignment.Center) {
                preview?.let { Image(it.asImageBitmap(), null, Modifier.fillMaxSize().padding(16.dp), contentScale = ContentScale.Fit) }
                    ?: Text(if (!layoutOk) "Margins too large" else stringResource(R.string.select_photo_first), color = Color.Gray)
            }
        } })
}
