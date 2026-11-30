package com.fx3studio.app.ui.ai

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import com.fx3studio.ai.BackgroundMode
import com.fx3studio.ai.DetectedFace
import com.fx3studio.app.AppContainer
import com.fx3studio.app.R
import com.fx3studio.app.ui.Navigator
import com.fx3studio.app.ui.components.AdaptivePanes
import com.fx3studio.app.ui.components.LabeledSlider
import com.fx3studio.app.ui.components.PhotoPickerDialog
import com.fx3studio.app.ui.components.PhotoThumb
import com.fx3studio.app.ui.components.SectionCard
import com.fx3studio.app.ui.theme.StudioColors
import com.fx3studio.domain.analysis.BurstOrganizer
import com.fx3studio.domain.analysis.QualityReport
import com.fx3studio.domain.analysis.ShotCandidate
import com.fx3studio.domain.imaging.EditDocument
import com.fx3studio.domain.imaging.EditParams
import com.fx3studio.domain.model.Photo
import com.fx3studio.imaging.BitmapIO
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

class AiViewModel(val c: AppContainer) : ViewModel() {
    val photo = MutableStateFlow<Photo?>(null)
    val original = MutableStateFlow<Bitmap?>(null)
    val current = MutableStateFlow<Bitmap?>(null)
    val faces = MutableStateFlow<List<DetectedFace>>(emptyList())
    val busy = MutableStateFlow(false)
    val message = MutableStateFlow<String?>(null)
    val report = MutableStateFlow<QualityReport?>(null)
    val bestShots = MutableStateFlow<List<Pair<Photo, Float>>>(emptyList())
    val recommended = MutableStateFlow<Set<Long>>(emptySet())
    val duplicates = MutableStateFlow<List<Pair<Long, Long>>>(emptyList())
    val dirty = MutableStateFlow(false)
    private val history = ArrayDeque<Bitmap>()

    fun load(id: Long) = viewModelScope.launch {
        val p = c.photos.get(id) ?: return@launch
        photo.value = p; report.value = null; history.clear(); dirty.value = false
        val bmp = withContext(Dispatchers.IO) { BitmapIO.decode(p.editSourcePath, WORK_EDGE) }
        original.value = withContext(Dispatchers.IO) { BitmapIO.decode(p.displayPath, WORK_EDGE) }
        current.value = bmp
        faces.value = emptyList()
        if (bmp != null && c.settings.value.aiOnDeviceEnabled) run { faces.value = c.portraitAi.detectFaces(bmp) }
    }

    private fun run(block: suspend () -> Unit) = viewModelScope.launch {
        if (!c.settings.value.aiOnDeviceEnabled) { message.value = "disabled"; return@launch }
        busy.value = true; message.value = null
        try { block() } catch (e: Exception) { message.value = e.message ?: e.javaClass.simpleName } finally { busy.value = false }
    }

    private fun push(b: Bitmap) { current.value?.let { history.addLast(it); if (history.size > 5) history.removeFirst() }; current.value = b; dirty.value = true }
    fun undo() { history.removeLastOrNull()?.let { current.value = it; dirty.value = history.isNotEmpty() } }

    private fun needFaces(): List<DetectedFace> = faces.value.ifEmpty { throw IllegalStateException("No face detected") }

    fun skin(i: Float) = run { push(c.portraitAi.retouchSkin(current.value!!, needFaces(), i)) }
    fun eyes(i: Float) = run { push(c.portraitAi.enhanceEyes(current.value!!, needFaces(), i)) }
    fun lighting(dir: Float, i: Float, warm: Float) = run { needFaces(); push(c.portraitAi.portraitLighting(current.value!!, faces.value, dir, i, warm, true)) }
    fun background(mode: BackgroundMode, color: Int = 0xFFFFFFFF.toInt(), image: Bitmap? = null) = run { push(c.portraitAi.replaceBackground(current.value!!, mode, color, image)) }

    /** Enhancement / auto colour produce EDIT PARAMETERS (fully adjustable in the editor), not pixels. */
    fun autoParams(enhance: Boolean, strength: Float) = run {
        val p = photo.value ?: return@run
        val params: EditParams = if (enhance) c.portraitAi.enhance(current.value!!, strength) else c.portraitAi.autoCorrect(current.value!!, strength)
        val doc = EditDocument.fromJson(p.editJson)
        c.photos.saveEdit(p.id, doc.copy(params = params.copy(geometry = doc.params.geometry)))
        current.value = c.renderer.renderBitmap(current.value!!, params.copy(geometry = com.fx3studio.domain.imaging.GeometryParams()))
        message.value = "params"
    }

    fun analyze() = run {
        val r = c.portraitAi.analyzeQuality(current.value!!)
        report.value = r
        photo.value?.let { c.photos.updateQuality(it.id, r.score, r.sharpness, r.dHash) }
    }

    /** Scores a set of photos, groups bursts, flags duplicates and recommends the best of each burst. Never deletes. */
    fun bestShot(list: List<Photo>) = run {
        val scored = mutableListOf<Pair<Photo, Float>>()
        val candidates = mutableListOf<ShotCandidate>()
        for (p in list) {
            val bmp = withContext(Dispatchers.IO) { BitmapIO.decode(p.displayPath, 512) } ?: continue
            val r = c.portraitAi.analyzeQuality(bmp)
            c.photos.updateQuality(p.id, r.score, r.sharpness, r.dHash)
            scored += p to r.score
            candidates += ShotCandidate(p.id, p.capturedAt, r.dHash, r.score)
        }
        val groups = BurstOrganizer.groupBursts(candidates)
        groups.filter { it.size > 1 }.forEach { g -> c.photos.setBurst(g.map { it.photoId }, g.first().photoId) }
        recommended.value = BurstOrganizer.bestPerBurst(groups).toSet()
        duplicates.value = BurstOrganizer.findDuplicates(candidates)
        bestShots.value = scored.sortedByDescending { it.second }
    }

    fun saveVersion() = run {
        val p = photo.value ?: return@run
        val b = current.value ?: return@run
        val png = b.hasAlpha()
        val f = c.photos.newDerivedFile(p.id, "ai", if (png) "png" else "jpg")
        withContext(Dispatchers.IO) { if (png) BitmapIO.savePng(b, f) else BitmapIO.saveJpeg(b, f, 96) }
        c.photos.setWorkingBase(p.id, f.absolutePath)
        photo.value = c.photos.get(p.id); dirty.value = false
        message.value = "saved"
    }

    fun revert() = run {
        val p = photo.value ?: return@run
        c.photos.setWorkingBase(p.id, null)
        load(p.id)
    }

    fun cloud(consent: Boolean) = run {
        val p = photo.value ?: return@run
        val tmp = File.createTempFile("cloud", ".jpg", c.app.cacheDir)
        withContext(Dispatchers.IO) { BitmapIO.saveJpeg(current.value!!, tmp, 95) }
        val bytes = c.cloudAi.process(tmp, "enhance", consentGiven = consent)
        tmp.delete()
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.let { push(it) } ?: throw IllegalStateException("Server returned no image for ${p.fileName}")
    }

    companion object { const val WORK_EDGE = 3000 }
}

private enum class AiTool(val label: Int) { FACES(R.string.ai_faces), SKIN(R.string.ai_skin), EYES(R.string.ai_eyes), LIGHT(R.string.ai_lighting), BG_REMOVE(R.string.ai_bg_remove), BG_REPLACE(R.string.ai_bg_replace), ENHANCE(R.string.ai_enhance), AUTOCOLOR(R.string.ai_autocolor), QUALITY(R.string.ai_quality), BEST(R.string.ai_bestshot) }

@Composable
fun AiStudioScreen(c: AppContainer, nav: Navigator, photoId: Long?) {
    val vm: AiViewModel = viewModel { AiViewModel(c) }
    val photo by vm.photo.collectAsStateWithLifecycle()
    val current by vm.current.collectAsStateWithLifecycle()
    val original by vm.original.collectAsStateWithLifecycle()
    val faces by vm.faces.collectAsStateWithLifecycle()
    val busy by vm.busy.collectAsStateWithLifecycle()
    val message by vm.message.collectAsStateWithLifecycle()
    val report by vm.report.collectAsStateWithLifecycle()
    val best by vm.bestShots.collectAsStateWithLifecycle()
    val recommended by vm.recommended.collectAsStateWithLifecycle()
    val duplicates by vm.duplicates.collectAsStateWithLifecycle()
    val dirty by vm.dirty.collectAsStateWithLifecycle()
    val settings by c.settings.collectAsStateWithLifecycle()
    val photos by c.photos.observeRecent(500).collectAsStateWithLifecycle(emptyList())
    var picker by remember { mutableStateOf(false) }
    var multiPicker by remember { mutableStateOf(false) }
    var tool by remember { mutableStateOf(AiTool.FACES) }
    var intensity by remember { mutableFloatStateOf(0.5f) }
    var direction by remember { mutableFloatStateOf(45f) }
    var warmth by remember { mutableFloatStateOf(0.2f) }
    var comparing by remember { mutableStateOf(false) }
    var consent by remember { mutableStateOf(false) }
    val ctx = LocalContext.current
    val bgPicker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri: Uri? ->
        uri?.let { u -> ctx.contentResolver.openInputStream(u)?.use { BitmapFactory.decodeStream(it) } }?.let { vm.background(BackgroundMode.IMAGE, image = it) }
    }

    LaunchedEffect(photoId) { if (photoId != null && photoId != vm.photo.value?.id) vm.load(photoId) }
    if (picker) PhotoPickerDialog(photos, false, onDismiss = { picker = false }) { vm.load(it.first().id) }
    if (multiPicker) PhotoPickerDialog(photos, true, onDismiss = { multiPicker = false }) { vm.bestShot(it) }
    if (consent) AlertDialog(
        onDismissRequest = { consent = false }, title = { Text(stringResource(R.string.ai_cloud_consent_title)) },
        text = { Text(stringResource(R.string.ai_cloud_consent_body, settings.cloudAiEndpoint)) },
        confirmButton = { TextButton(onClick = { consent = false; vm.cloud(true) }) { Text(stringResource(R.string.action_confirm)) } },
        dismissButton = { TextButton(onClick = { consent = false }) { Text(stringResource(R.string.action_cancel)) } },
    )

    AdaptivePanes(Modifier.fillMaxSize().padding(16.dp), 360.dp, paneStart = false, main = { mm ->
        Column(mm) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(photo?.fileName ?: stringResource(R.string.nav_ai), style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
                OutlinedButton(onClick = { picker = true }) { Text(stringResource(R.string.action_select_photo)) }
                Spacer(Modifier.width(8.dp))
                OutlinedButton(onClick = { nav.director(photo?.id) }) { Text(stringResource(R.string.nav_director)) }
                Spacer(Modifier.width(8.dp))
                OutlinedButton(onClick = vm::undo, enabled = dirty) { Text(stringResource(R.string.action_undo)) }
                Spacer(Modifier.width(8.dp))
                if (photo?.workingPath != null) { OutlinedButton(onClick = vm::revert) { Text(stringResource(R.string.ai_revert)) }; Spacer(Modifier.width(8.dp)) }
                Button(onClick = vm::saveVersion, enabled = dirty && !busy) { Text(stringResource(R.string.ai_save_version)) }
            }
            Spacer(Modifier.height(8.dp))
            BoxWithConstraints(
                Modifier.weight(1f).fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(checker())
                    .pointerInput(Unit) { detectTapGestures(onPress = { comparing = true; tryAwaitRelease(); comparing = false }) },
                contentAlignment = Alignment.Center,
            ) {
                val shown = if (comparing) original else current
                val bmp = shown
                if (bmp != null) {
                    Image(bmp.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = ContentScale.Fit)
                    if (tool == AiTool.FACES && !comparing) Canvas(Modifier.fillMaxSize()) {
                        val s = minOf(size.width / bmp.width, size.height / bmp.height)
                        val ox = (size.width - bmp.width * s) / 2; val oy = (size.height - bmp.height * s) / 2
                        faces.forEach { f ->
                            drawRect(StudioColors.Blue, Offset(ox + f.bounds.left * s, oy + f.bounds.top * s), Size(f.bounds.width() * s, f.bounds.height() * s), style = Stroke(3f))
                            (f.faceOval + f.leftEye + f.rightEye).forEach { pt -> drawCircle(StudioColors.Green, 2.5f, Offset(ox + pt.x * s, oy + pt.y * s)) }
                        }
                    }
                } else if (photo == null) Button(onClick = { picker = true }) { Text(stringResource(R.string.action_select_photo)) }
                if (busy) CircularProgressIndicator()
            }
            Text(stringResource(R.string.ai_identity_note), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 6.dp))
            message?.let {
                val t = when (it) { "saved" -> stringResource(R.string.done); "params" -> stringResource(R.string.editor_saved); "disabled" -> stringResource(R.string.ai_disabled); else -> it }
                Text(t, color = MaterialTheme.colorScheme.primary)
            }
        } }, pane = { pm ->
        Column(pm.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            SectionCard {
                Text(stringResource(R.string.ai_offline) + " · ML Kit", color = MaterialTheme.colorScheme.onSurfaceVariant)
                Spacer(Modifier.height(6.dp))
                AiTool.entries.forEach { t ->
                    Text(stringResource(t.label), Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).background(if (t == tool) StudioColors.BlueDeep else Color.Transparent).clickable { tool = t }.padding(10.dp))
                }
            }
            val hasPhoto = current != null && !busy
            SectionCard(stringResource(tool.label)) {
                when (tool) {
                    AiTool.FACES -> Text(if (faces.isEmpty()) stringResource(R.string.ai_no_face) else stringResource(R.string.ai_faces_found, faces.size) +
                        faces.joinToString("\n", prefix = "\n") { f -> "Eyes open: ${f.leftEyeOpen?.let { "%.0f%%".format(it * 100) } ?: "–"}/${f.rightEyeOpen?.let { "%.0f%%".format(it * 100) } ?: "–"} · Smile ${f.smiling?.let { "%.0f%%".format(it * 100) } ?: "–"}" })
                    AiTool.SKIN -> { LabeledSlider(stringResource(R.string.intensity), intensity, 0f..1f, { intensity = it }); Button(onClick = { vm.skin(intensity) }, enabled = hasPhoto) { Text(stringResource(R.string.action_apply)) } }
                    AiTool.EYES -> { LabeledSlider(stringResource(R.string.intensity), intensity, 0f..1f, { intensity = it }); Button(onClick = { vm.eyes(intensity) }, enabled = hasPhoto) { Text(stringResource(R.string.action_apply)) } }
                    AiTool.LIGHT -> {
                        LabeledSlider(stringResource(R.string.ai_direction), direction, 0f..360f, { direction = it }, format = { "%.0f°".format(it) })
                        LabeledSlider(stringResource(R.string.intensity), intensity, 0f..1f, { intensity = it })
                        LabeledSlider(stringResource(R.string.ai_warmth), warmth, -1f..1f, { warmth = it })
                        Button(onClick = { vm.lighting(direction, intensity, warmth) }, enabled = hasPhoto) { Text(stringResource(R.string.action_apply)) }
                    }
                    AiTool.BG_REMOVE -> Button(onClick = { vm.background(BackgroundMode.TRANSPARENT) }, enabled = hasPhoto) { Text(stringResource(R.string.action_apply)) }
                    AiTool.BG_REPLACE -> {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            listOf(0xFFFFFFFF, 0xFFE8EEF5, 0xFF8FB8E8, 0xFF2B2F36, 0xFF000000).forEach { col ->
                                Box(Modifier.size(40.dp).clip(CircleShape).background(Color(col)).clickable(enabled = hasPhoto) { vm.background(BackgroundMode.COLOR, col.toInt()) })
                            }
                        }
                        Spacer(Modifier.height(8.dp))
                        OutlinedButton(onClick = { vm.background(BackgroundMode.BLUR) }, enabled = hasPhoto) { Text("Blur") }
                        OutlinedButton(onClick = { bgPicker.launch("image/*") }, enabled = hasPhoto) { Text("Image…") }
                    }
                    AiTool.ENHANCE, AiTool.AUTOCOLOR -> {
                        LabeledSlider(stringResource(R.string.intensity), intensity, 0f..1f, { intensity = it })
                        Button(onClick = { vm.autoParams(tool == AiTool.ENHANCE, intensity) }, enabled = hasPhoto) { Text(stringResource(R.string.action_apply)) }
                        Text("→ ${stringResource(R.string.nav_editor)}", color = MaterialTheme.colorScheme.primary, modifier = Modifier.clickable { photo?.let { nav.editor(it.id) } }.padding(top = 8.dp))
                        if (c.cloudAi.isConfigured) {
                            Spacer(Modifier.height(8.dp))
                            OutlinedButton(onClick = { consent = true }, enabled = hasPhoto) { Text(stringResource(R.string.ai_cloud)) }
                        }
                    }
                    AiTool.QUALITY -> {
                        Button(onClick = vm::analyze, enabled = hasPhoto) { Text(stringResource(R.string.action_apply)) }
                        report?.let { r ->
                            Text("Score: %.0f / 100".format(r.score), style = MaterialTheme.typography.titleMedium)
                            Text("Sharpness: %.0f%s".format(r.sharpness, if (r.isBlurry) " – BLURRY" else ""), color = if (r.isBlurry) StudioColors.Amber else Color.Unspecified)
                            r.faceSharpness?.let { Text("Face sharpness: %.0f".format(it)) }
                            Text("Mean luminance: %.0f · clipped highlights %.1f%% · shadows %.1f%%".format(r.meanLuma, r.clippedHighlights * 100, r.clippedShadows * 100))
                            if (r.warnings.isNotEmpty()) Text(r.warnings.joinToString { it.name.lowercase().replace('_', ' ') }, color = StudioColors.Amber)
                        }
                    }
                    AiTool.BEST -> {
                        Button(onClick = { multiPicker = true }, enabled = !busy) { Text(stringResource(R.string.ai_analyze_session)) }
                        Text(stringResource(R.string.ai_never_delete), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        if (duplicates.isNotEmpty()) Text("${stringResource(R.string.gal_duplicates)}: ${duplicates.size}", color = StudioColors.Amber)
                        best.forEach { (p, score) ->
                            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(vertical = 4.dp)) {
                                PhotoThumb(p, Modifier.size(64.dp), badge = if (p.id in recommended) "★" else null, onClick = { vm.load(p.id); tool = AiTool.QUALITY })
                                Spacer(Modifier.width(8.dp))
                                Column {
                                    Text(p.fileName)
                                    Text("%.0f / 100".format(score) + if (p.id in recommended) " · " + stringResource(R.string.ai_recommended) else "", color = if (p.id in recommended) StudioColors.Green else MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                            }
                        }
                    }
                }
            }
        } })
}

private fun checker() = Color(0xFF101318)
