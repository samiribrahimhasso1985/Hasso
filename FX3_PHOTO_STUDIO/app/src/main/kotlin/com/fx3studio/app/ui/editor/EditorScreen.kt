package com.fx3studio.app.ui.editor

import android.graphics.Bitmap
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Redo
import androidx.compose.material.icons.automirrored.filled.Undo
import androidx.compose.material.icons.filled.Compare
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.ScrollableTabRow
import androidx.compose.material3.Switch
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import com.fx3studio.app.AppContainer
import com.fx3studio.app.R
import com.fx3studio.app.ui.Navigator
import com.fx3studio.app.ui.components.AdaptivePanes
import com.fx3studio.app.ui.components.ChipRow
import com.fx3studio.app.ui.components.LabeledSlider
import com.fx3studio.app.ui.components.PhotoPickerDialog
import com.fx3studio.app.ui.theme.StudioColors
import com.fx3studio.domain.filters.FilterCatalog
import com.fx3studio.domain.filters.FilterCategory
import com.fx3studio.domain.filters.FilterPreset
import com.fx3studio.domain.imaging.CurvePoint
import com.fx3studio.domain.imaging.Curves
import com.fx3studio.domain.imaging.EditDocument
import com.fx3studio.domain.imaging.EditParams
import com.fx3studio.domain.imaging.GeometryParams
import com.fx3studio.domain.imaging.HslAdjustments
import com.fx3studio.domain.imaging.NormRect
import com.fx3studio.domain.imaging.ToneCurve
import com.fx3studio.domain.model.Photo
import com.fx3studio.imaging.BitmapIO
import com.fx3studio.imaging.ExportOptions
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.UUID

/** Non-destructive editor state with an undo/redo history of [EditDocument]s. */
class EditorViewModel(val c: AppContainer) : ViewModel() {
    val photo = MutableStateFlow<Photo?>(null)
    val doc = MutableStateFlow(EditDocument())
    val preview = MutableStateFlow<Bitmap?>(null)
    val original = MutableStateFlow<Bitmap?>(null)
    val busy = MutableStateFlow(false)
    val message = MutableStateFlow<String?>(null)
    val canUndo = MutableStateFlow(false)
    val canRedo = MutableStateFlow(false)
    private val undo = ArrayDeque<EditDocument>()
    private val redo = ArrayDeque<EditDocument>()
    private var base: Bitmap? = null
    private var renderJob: Job? = null

    fun load(id: Long) = viewModelScope.launch {
        val p = c.photos.get(id) ?: return@launch
        photo.value = p
        doc.value = EditDocument.fromJson(p.editJson)
        undo.clear(); redo.clear(); updateFlags()
        base = withContext(Dispatchers.IO) { BitmapIO.decode(p.editSourcePath, PREVIEW_EDGE) }
        original.value = base
        render()
    }

    /** Live update while dragging (no history entry). */
    fun preview(transform: (EditDocument) -> EditDocument) { doc.value = transform(doc.value); render() }

    /** Commits a change to the history. */
    fun commit(before: EditDocument) {
        if (before == doc.value) return
        undo.addLast(before); if (undo.size > 100) undo.removeFirst()
        redo.clear(); updateFlags()
    }

    fun change(transform: (EditDocument) -> EditDocument) { val before = doc.value; preview(transform); commit(before) }

    fun undo() { val prev = undo.removeLastOrNull() ?: return; redo.addLast(doc.value); doc.value = prev; updateFlags(); render() }
    fun redo() { val next = redo.removeLastOrNull() ?: return; undo.addLast(doc.value); doc.value = next; updateFlags(); render() }
    private fun updateFlags() { canUndo.value = undo.isNotEmpty(); canRedo.value = redo.isNotEmpty() }

    private fun render() {
        val b = base ?: return
        renderJob?.cancel()
        renderJob = viewModelScope.launch {
            delay(30) // coalesce slider events
            val params = doc.value.effective(c::lookupFilter)
            preview.value = c.renderer.renderBitmap(b, params)
        }
    }

    fun save() = viewModelScope.launch {
        val p = photo.value ?: return@launch
        c.photos.saveEdit(p.id, doc.value)
        message.value = "saved"
    }

    fun export() = viewModelScope.launch {
        val p = photo.value ?: return@launch
        busy.value = true
        try {
            c.photos.saveEdit(p.id, doc.value)
            val q = c.settings.value.exportJpegQuality
            c.exporter.exportRendered(p.copy(editJson = doc.value.toJson()), doc.value.effective(c::lookupFilter), ExportOptions(q, c.settings.value.stripLocationOnExport))
            // Keep a rendered copy for the gallery thumbnail.
            val out = c.photos.newDerivedFile(p.id, "edit", "jpg")
            c.renderer.render(p.editSourcePath, doc.value.effective(c::lookupFilter), 2048)?.let { withContext(Dispatchers.IO) { BitmapIO.saveJpeg(it, out, 90) } }
            c.photos.setEditedOutput(p.id, out.absolutePath)
            message.value = "exported"
        } catch (e: Exception) { message.value = e.message } finally { busy.value = false }
    }

    fun saveAsFilter(name: String) = viewModelScope.launch {
        val params = doc.value.effective(c::lookupFilter).copy(geometry = GeometryParams())
        c.filters.saveCustom(FilterPreset("custom_" + UUID.randomUUID().toString().take(8), name.ifBlank { "Custom" }, FilterCategory.CUSTOM, params))
        message.value = "filter"
    }

    companion object { const val PREVIEW_EDGE = 1600 }
}

private enum class Tool(val label: Int) { LIGHT(R.string.tab_light), COLOR(R.string.tab_color), DETAIL(R.string.tab_detail), EFFECTS(R.string.tab_effects), CURVES(R.string.tab_curves), HSL(R.string.tab_hsl), GEOMETRY(R.string.tab_geometry), FILTERS(R.string.tab_filters) }

@Composable
fun EditorScreen(c: AppContainer, nav: Navigator, photoId: Long?) {
    val vm: EditorViewModel = viewModel { EditorViewModel(c) }
    val photo by vm.photo.collectAsStateWithLifecycle()
    val doc by vm.doc.collectAsStateWithLifecycle()
    val preview by vm.preview.collectAsStateWithLifecycle()
    val original by vm.original.collectAsStateWithLifecycle()
    val busy by vm.busy.collectAsStateWithLifecycle()
    val message by vm.message.collectAsStateWithLifecycle()
    val canUndo by vm.canUndo.collectAsStateWithLifecycle()
    val canRedo by vm.canRedo.collectAsStateWithLifecycle()
    val allPhotos by c.photos.observeRecent(500).collectAsStateWithLifecycle(emptyList())
    val customFilters by c.customFilters.collectAsStateWithLifecycle()
    var picker by remember { mutableStateOf(false) }
    var comparing by remember { mutableStateOf(false) }
    var tool by remember { mutableStateOf(Tool.LIGHT) }
    var filterDialog by remember { mutableStateOf(false) }

    LaunchedEffect(photoId) { if (photoId != null && photoId != vm.photo.value?.id) vm.load(photoId) }
    if (picker) PhotoPickerDialog(allPhotos, multi = false, onDismiss = { picker = false }) { vm.load(it.first().id) }

    if (photo == null) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Button(onClick = { picker = true }) { Text(stringResource(R.string.action_select_photo)) }
        }
        return
    }

    // Slider helper: preview while dragging, commit one history entry at the end.
    var dragStart by remember { mutableStateOf<EditDocument?>(null) }
    @Composable
    fun slider(label: Int, value: Float, range: ClosedFloatingPointRange<Float>, fmt: (Float) -> String = { "%+.0f".format(it * 100) }, set: (EditParams, Float) -> EditParams) =
        LabeledSlider(stringResource(label), value, range, onChange = { v ->
            if (dragStart == null) dragStart = vm.doc.value
            vm.preview { d -> d.copy(params = set(d.params, v)) }
        }, onFinished = { dragStart?.let(vm::commit); dragStart = null }, format = fmt)

    val p = doc.params
    AdaptivePanes(Modifier.fillMaxSize().padding(16.dp), 380.dp, paneStart = false, main = { mm ->
        Column(mm) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(photo!!.fileName, style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
                IconButton(onClick = vm::undo, enabled = canUndo) { Icon(Icons.AutoMirrored.Filled.Undo, stringResource(R.string.action_undo)) }
                IconButton(onClick = vm::redo, enabled = canRedo) { Icon(Icons.AutoMirrored.Filled.Redo, stringResource(R.string.action_redo)) }
                OutlinedButton(onClick = { picker = true }) { Text(stringResource(R.string.action_select_photo)) }
                Spacer(Modifier.width(8.dp))
                OutlinedButton(onClick = { nav.background(photo!!.id) }) { Text(stringResource(R.string.nav_background)) }
                Spacer(Modifier.width(8.dp))
                OutlinedButton(onClick = { nav.director(photo!!.id) }) { Text(stringResource(R.string.nav_director)) }
                Spacer(Modifier.width(8.dp))
                OutlinedButton(onClick = { vm.change { EditDocument() } }) { Text(stringResource(R.string.action_reset)) }
                Spacer(Modifier.width(8.dp))
                Button(onClick = vm::save) { Text(stringResource(R.string.action_save)) }
                Spacer(Modifier.width(8.dp))
                Button(onClick = vm::export, enabled = !busy) { Text(stringResource(R.string.action_export)) }
            }
            Spacer(Modifier.height(8.dp))
            Box(
                Modifier.weight(1f).fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(Color.Black)
                    .pointerInput(Unit) { detectTapGestures(onPress = { comparing = true; tryAwaitRelease(); comparing = false }) },
                contentAlignment = Alignment.Center,
            ) {
                val shown = if (comparing) original else preview ?: original
                shown?.let { Image(it.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = ContentScale.Fit) }
                if (busy || shown == null) CircularProgressIndicator()
                Row(Modifier.align(Alignment.BottomStart).padding(10.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Default.Compare, null, tint = Color.White)
                    Text(if (comparing) stringResource(R.string.editor_original) else stringResource(R.string.action_compare), color = Color.White, modifier = Modifier.padding(start = 6.dp))
                    Text("  ·  ${stringResource(R.string.editor_backend)}: ${c.renderer.lastBackend}", color = StudioColors.TextDim)
                }
            }
            message?.let {
                val txt = when (it) { "saved" -> stringResource(R.string.editor_saved); "exported" -> stringResource(R.string.editor_exported); "filter" -> stringResource(R.string.done); else -> it }
                Text(txt, color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(top = 6.dp))
            }
        } }, pane = { pm ->
        Column(pm) {
            ScrollableTabRow(selectedTabIndex = tool.ordinal, edgePadding = 0.dp) {
                Tool.entries.forEach { t -> Tab(selected = tool == t, onClick = { tool = t }, text = { Text(stringResource(t.label)) }) }
            }
            Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(top = 12.dp)) {
                when (tool) {
                    Tool.LIGHT -> {
                        slider(R.string.adj_exposure, p.exposure, -3f..3f, { "%+.2f EV".format(it) }) { e, v -> e.copy(exposure = v) }
                        slider(R.string.adj_contrast, p.contrast, -1f..1f) { e, v -> e.copy(contrast = v) }
                        slider(R.string.adj_highlights, p.highlights, -1f..1f) { e, v -> e.copy(highlights = v) }
                        slider(R.string.adj_shadows, p.shadows, -1f..1f) { e, v -> e.copy(shadows = v) }
                        slider(R.string.adj_fade, p.fade, 0f..1f) { e, v -> e.copy(fade = v) }
                    }
                    Tool.COLOR -> {
                        slider(R.string.adj_temperature, p.temperature, -1f..1f) { e, v -> e.copy(temperature = v) }
                        slider(R.string.adj_tint, p.tint, -1f..1f) { e, v -> e.copy(tint = v) }
                        slider(R.string.adj_saturation, p.saturation, -1f..1f) { e, v -> e.copy(saturation = v) }
                        slider(R.string.adj_vibrance, p.vibrance, -1f..1f) { e, v -> e.copy(vibrance = v) }
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(stringResource(R.string.adj_mono), Modifier.weight(1f))
                            Switch(p.monochrome, { m -> vm.change { d -> d.copy(params = d.params.copy(monochrome = m)) } })
                        }
                    }
                    Tool.DETAIL -> {
                        slider(R.string.adj_sharpness, p.sharpness, 0f..1f) { e, v -> e.copy(sharpness = v) }
                        slider(R.string.adj_clarity, p.clarity, -1f..1f) { e, v -> e.copy(clarity = v) }
                        slider(R.string.adj_noise, p.noiseReduction, 0f..1f) { e, v -> e.copy(noiseReduction = v) }
                    }
                    Tool.EFFECTS -> {
                        slider(R.string.adj_vignette, p.vignette, -1f..1f) { e, v -> e.copy(vignette = v) }
                        slider(R.string.adj_grain, p.grain, 0f..1f) { e, v -> e.copy(grain = v) }
                    }
                    Tool.CURVES -> CurvesPanel(p.curves, onPreview = { cv -> if (dragStart == null) dragStart = vm.doc.value; vm.preview { d -> d.copy(params = d.params.copy(curves = cv)) } },
                        onCommit = { dragStart?.let(vm::commit); dragStart = null })
                    Tool.HSL -> {
                        var band by remember { mutableIntStateOf(0) }
                        ChipRow(HslAdjustments.BAND_NAMES.mapIndexed { i, n -> n.replaceFirstChar { it.uppercase() } to (i == band) }, { band = it })
                        Spacer(Modifier.height(8.dp))
                        slider(R.string.adj_hue, p.hsl.hue[band], -1f..1f) { e, v -> e.copy(hsl = e.hsl.with(band, h = v)) }
                        slider(R.string.adj_saturation, p.hsl.saturation[band], -1f..1f) { e, v -> e.copy(hsl = e.hsl.with(band, s = v)) }
                        slider(R.string.adj_luminance, p.hsl.luminance[band], -1f..1f) { e, v -> e.copy(hsl = e.hsl.with(band, l = v)) }
                    }
                    Tool.GEOMETRY -> {
                        val g = p.geometry
                        slider(R.string.adj_rotation, g.rotation, -45f..45f, { "%.1f°".format(it) }) { e, v -> e.copy(geometry = e.geometry.copy(rotation = v)) }
                        slider(R.string.adj_persp_v, g.perspectiveVertical, -1f..1f) { e, v -> e.copy(geometry = e.geometry.copy(perspectiveVertical = v)) }
                        slider(R.string.adj_persp_h, g.perspectiveHorizontal, -1f..1f) { e, v -> e.copy(geometry = e.geometry.copy(perspectiveHorizontal = v)) }
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedButton(onClick = { vm.change { d -> d.copy(params = d.params.copy(geometry = d.params.geometry.copy(quarterTurns = (d.params.geometry.quarterTurns + 1) % 4, crop = NormRect()))) } }) { Text(stringResource(R.string.adj_rotate90)) }
                            OutlinedButton(onClick = { vm.change { d -> d.copy(params = d.params.copy(geometry = d.params.geometry.copy(flipHorizontal = !d.params.geometry.flipHorizontal))) } }) { Text(stringResource(R.string.adj_flip)) }
                        }
                        Spacer(Modifier.height(12.dp))
                        Text(stringResource(R.string.adj_crop))
                        val ratios = listOf("Free" to 0f, "1:1" to 1f, "4:5" to 0.8f, "3:2" to 1.5f, "2:3" to 2f / 3f, "16:9" to 16f / 9f, "35×45" to 35f / 45f)
                        ChipRow(ratios.map { it.first to false }, { i ->
                            val ph = photo ?: return@ChipRow
                            val turns = g.quarterTurns % 2 == 1
                            val w = if (turns) ph.height else ph.width; val h = if (turns) ph.width else ph.height
                            val rect = if (ratios[i].second == 0f || w <= 0 || h <= 0) NormRect() else NormRect.centeredAspect(w, h, ratios[i].second)
                            vm.change { d -> d.copy(params = d.params.copy(geometry = d.params.geometry.copy(crop = rect))) }
                        })
                        Spacer(Modifier.height(8.dp))
                        CropInsets(g.crop) { r -> vm.change { d -> d.copy(params = d.params.copy(geometry = d.params.geometry.copy(crop = r))) } }
                    }
                    Tool.FILTERS -> {
                        val all = FilterCatalog.builtIn + customFilters
                        ChipRow(listOf(stringResource(R.string.none) to (doc.filterId == null)) + all.map { it.name to (it.id == doc.filterId) }, { i ->
                            vm.change { d -> d.copy(filterId = if (i == 0) null else all[i - 1].id) }
                        })
                        Spacer(Modifier.height(8.dp))
                        all.groupBy { it.category }.forEach { (cat, list) ->
                            Text(cat.name, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 8.dp))
                            ChipRow(list.map { it.name to (it.id == doc.filterId) }, { i -> vm.change { d -> d.copy(filterId = list[i].id) } })
                        }
                        if (doc.filterId != null) LabeledSlider(stringResource(R.string.intensity), doc.filterIntensity, 0f..1f,
                            onChange = { v -> if (dragStart == null) dragStart = vm.doc.value; vm.preview { d -> d.copy(filterIntensity = v) } },
                            onFinished = { dragStart?.let(vm::commit); dragStart = null })
                        Spacer(Modifier.height(12.dp))
                        OutlinedButton(onClick = { filterDialog = true }) { Text(stringResource(R.string.save_as_filter)) }
                    }
                }
            }
        } })
    if (filterDialog) {
        var name by remember { mutableStateOf("") }
        AlertDialog(onDismissRequest = { filterDialog = false }, title = { Text(stringResource(R.string.save_as_filter)) },
            text = { OutlinedTextField(name, { name = it }, label = { Text(stringResource(R.string.filter_name)) }) },
            confirmButton = { TextButton(onClick = { vm.saveAsFilter(name); filterDialog = false }) { Text(stringResource(R.string.action_save)) } },
            dismissButton = { TextButton(onClick = { filterDialog = false }) { Text(stringResource(R.string.action_cancel)) } })
    }
}

@Composable
private fun CropInsets(crop: NormRect, onChange: (NormRect) -> Unit) {
    var r by remember(crop) { mutableStateOf(crop) }
    LabeledSlider("←", r.left, 0f..0.45f, { r = r.copy(left = it) }, { onChange(r.sanitized()) })
    LabeledSlider("→", 1f - r.right, 0f..0.45f, { r = r.copy(right = 1f - it) }, { onChange(r.sanitized()) })
    LabeledSlider("↑", r.top, 0f..0.45f, { r = r.copy(top = it) }, { onChange(r.sanitized()) })
    LabeledSlider("↓", 1f - r.bottom, 0f..0.45f, { r = r.copy(bottom = 1f - it) }, { onChange(r.sanitized()) })
}

/** Interactive tone-curve editor: drag points, tap to add, double-tap a point to remove it. */
@Composable
private fun CurvesPanel(curves: Curves, onPreview: (Curves) -> Unit, onCommit: () -> Unit) {
    var channel by remember { mutableIntStateOf(0) }
    val names = listOf("RGB", "R", "G", "B")
    val colors = listOf(Color.White, Color(0xFFFF6B6B), Color(0xFF6BFF8E), Color(0xFF6BB0FF))
    fun get(cv: Curves) = when (channel) { 1 -> cv.red; 2 -> cv.green; 3 -> cv.blue; else -> cv.master }
    fun set(cv: Curves, t: ToneCurve) = when (channel) { 1 -> cv.copy(red = t); 2 -> cv.copy(green = t); 3 -> cv.copy(blue = t); else -> cv.copy(master = t) }
    var current by remember(curves) { mutableStateOf(curves) }
    Text(stringResource(R.string.curve_channel))
    ChipRow(names.mapIndexed { i, n -> n to (i == channel) }, { channel = it })
    Spacer(Modifier.height(8.dp))
    var dragIndex by remember { mutableIntStateOf(-1) }
    Canvas(
        Modifier.fillMaxWidth().aspectRatio(1f).clip(RoundedCornerShape(8.dp)).background(StudioColors.Black)
            .pointerInput(channel, curves) {
                detectTapGestures(
                    onTap = { o ->
                        val x = (o.x / size.width).coerceIn(0f, 1f); val y = 1f - (o.y / size.height).coerceIn(0f, 1f)
                        val pts = get(current).points
                        if (pts.none { kotlin.math.abs(it.x - x) < 0.04f }) {
                            current = set(current, ToneCurve((pts + CurvePoint(x, y)).sortedBy { it.x })); onPreview(current); onCommit()
                        }
                    },
                    onDoubleTap = { o ->
                        val x = o.x / size.width
                        val pts = get(current).points
                        val idx = pts.indices.minByOrNull { kotlin.math.abs(pts[it].x - x) } ?: return@detectTapGestures
                        if (idx != 0 && idx != pts.lastIndex) { current = set(current, ToneCurve(pts.filterIndexed { i, _ -> i != idx })); onPreview(current); onCommit() }
                    },
                )
            }
            .pointerInput(channel, curves) {
                detectDragGestures(
                    onDragStart = { o ->
                        val pts = get(current).points
                        dragIndex = pts.indices.minByOrNull { i -> (Offset(pts[i].x * size.width, (1 - pts[i].y) * size.height) - o).getDistance() } ?: -1
                    },
                    onDragEnd = { dragIndex = -1; onCommit() },
                    onDrag = { change, _ ->
                        val pts = get(current).points.toMutableList()
                        if (dragIndex in pts.indices) {
                            val minX = if (dragIndex == 0) 0f else pts[dragIndex - 1].x + 0.01f
                            val maxX = if (dragIndex == pts.lastIndex) 1f else pts[dragIndex + 1].x - 0.01f
                            val x = if (dragIndex == 0 || dragIndex == pts.lastIndex) pts[dragIndex].x else (change.position.x / size.width).coerceIn(minX, maxX)
                            pts[dragIndex] = CurvePoint(x, (1f - change.position.y / size.height).coerceIn(0f, 1f))
                            current = set(current, ToneCurve(pts)); onPreview(current)
                        }
                    },
                )
            },
    ) {
        val grid = Color.White.copy(alpha = 0.12f)
        for (i in 1..3) {
            drawLine(grid, Offset(size.width * i / 4, 0f), Offset(size.width * i / 4, size.height))
            drawLine(grid, Offset(0f, size.height * i / 4), Offset(size.width, size.height * i / 4))
        }
        val curve = get(current)
        val path = Path()
        for (i in 0..100) {
            val x = i / 100f; val y = curve.evaluate(x).coerceIn(0f, 1f)
            if (i == 0) path.moveTo(0f, (1 - y) * size.height) else path.lineTo(x * size.width, (1 - y) * size.height)
        }
        drawPath(path, colors[channel], style = Stroke(3f))
        curve.points.forEach { drawCircle(colors[channel], 9f, Offset(it.x * size.width, (1 - it.y) * size.height)) }
    }
    Text("Tap: add point · Drag: move · Double-tap: remove", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    OutlinedButton(onClick = { current = set(current, ToneCurve.IDENTITY); onPreview(current); onCommit() }) { Text(stringResource(R.string.action_reset)) }
}
