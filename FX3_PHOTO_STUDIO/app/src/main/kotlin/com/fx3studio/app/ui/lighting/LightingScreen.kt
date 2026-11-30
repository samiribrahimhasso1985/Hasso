package com.fx3studio.app.ui.lighting

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.fx3studio.app.AppContainer
import com.fx3studio.app.R
import com.fx3studio.app.ui.components.ChipRow
import com.fx3studio.app.ui.components.LabeledSlider
import com.fx3studio.app.ui.components.ScreenTitle
import com.fx3studio.app.ui.components.SectionCard
import com.fx3studio.app.ui.theme.StudioColors
import com.fx3studio.domain.model.LightRole
import com.fx3studio.domain.model.LightSource
import com.fx3studio.domain.model.LightingPreset
import kotlinx.coroutines.launch
import java.util.UUID
import kotlin.math.roundToInt

private fun defaultPreset() = LightingPreset(
    name = "Rembrandt", lights = listOf(
        LightSource("k", LightRole.KEY, 0.25f, 0.3f, 45f, 70f, 5600, "Octabox 120"),
        LightSource("f", LightRole.FILL, 0.72f, 0.42f, -30f, 30f, 5600, "Reflector"),
        LightSource("b", LightRole.BACKGROUND, 0.5f, 0.08f, 0f, 40f, 5600, "Grid"),
    ), iso = "100", shutter = "1/200", aperture = "f/8", lens = "FE 85mm F1.4 GM",
)

private fun roleColor(r: LightRole) = when (r) {
    LightRole.KEY -> Color(0xFFFFC857); LightRole.FILL -> Color(0xFF7CC4FF); LightRole.RIM -> Color(0xFFFF7A7A)
    LightRole.BACKGROUND -> Color(0xFFB28DFF); LightRole.HAIR -> Color(0xFF7DFFB2)
}

@Composable
fun LightingScreen(c: AppContainer) {
    val scope = rememberCoroutineScope()
    val presets by c.lighting.observe().collectAsStateWithLifecycle(emptyList())
    var edit by remember { mutableStateOf(defaultPreset()) }
    var selectedLight by remember { mutableStateOf<String?>(edit.lights.firstOrNull()?.id) }
    var dragging by remember { mutableStateOf<String?>(null) }

    fun updateLight(id: String, t: (LightSource) -> LightSource) { edit = edit.copy(lights = edit.lights.map { if (it.id == id) t(it) else it }) }

    val presetList: @Composable (Modifier) -> Unit = { m -> Column(m) {
            ScreenTitle(stringResource(R.string.nav_lighting))
            Button(onClick = { edit = defaultPreset().copy(name = "Preset ${presets.size + 1}"); selectedLight = edit.lights.first().id }) { Text(stringResource(R.string.light_new)) }
            presets.forEach { p ->
                Text(p.name, Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).background(if (p.id == edit.id) StudioColors.BlueDeep else Color.Transparent)
                    .clickable { edit = p; selectedLight = p.lights.firstOrNull()?.id }.padding(12.dp))
            }
            Text(stringResource(R.string.light_note), style = MaterialTheme.typography.bodyMedium, color = StudioColors.Amber, modifier = Modifier.padding(top = 16.dp))
        } }
    val diagram: @Composable (Modifier) -> Unit = { m -> Column(m) {
            Canvas(
                Modifier.fillMaxWidth().aspectRatio(1.4f).clip(RoundedCornerShape(16.dp)).background(StudioColors.Panel)
                    .pointerInput(edit.lights.size) {
                        detectDragGestures(
                            onDragStart = { o ->
                                dragging = edit.lights.minByOrNull { (Offset(it.x * size.width, it.y * size.height) - o).getDistance() }?.id
                                selectedLight = dragging
                            },
                            onDragEnd = { dragging = null },
                            onDrag = { change, _ ->
                                dragging?.let { id -> updateLight(id) { l -> l.copy(x = (change.position.x / size.width).coerceIn(0f, 1f), y = (change.position.y / size.height).coerceIn(0f, 1f)) } }
                            },
                        )
                    },
            ) {
                // Backdrop, subject and camera.
                drawRect(Color(0xFF2B3240), Offset(size.width * 0.15f, 0f), androidx.compose.ui.geometry.Size(size.width * 0.7f, size.height * 0.04f))
                val subject = Offset(edit.subjectX * size.width, edit.subjectY * size.height)
                val camera = Offset(edit.cameraX * size.width, edit.cameraY * size.height)
                drawCircle(Color(0xFFE8EDF3), size.minDimension * 0.045f, subject)
                drawRect(Color(0xFF9AA5B4), Offset(camera.x - 22f, camera.y - 14f), androidx.compose.ui.geometry.Size(44f, 28f))
                drawLine(Color(0x559AA5B4), camera, subject, 2f)
                edit.lights.forEach { l ->
                    val p = Offset(l.x * size.width, l.y * size.height)
                    val col = roleColor(l.role)
                    drawLine(col.copy(alpha = 0.35f), p, subject, 2f + l.powerPercent / 25f)
                    rotate(l.angleDeg, p) { drawRect(col, Offset(p.x - 26f, p.y - 10f), androidx.compose.ui.geometry.Size(52f, 20f)) }
                    if (l.id == selectedLight) drawCircle(Color.White, 36f, p, style = androidx.compose.ui.graphics.drawscope.Stroke(2f))
                }
            }
            Text(stringResource(R.string.light_drag), color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 6.dp))
        } }
    val editor: @Composable (Modifier) -> Unit = { m -> Column(m, verticalArrangement = Arrangement.spacedBy(12.dp)) {
            SectionCard {
                OutlinedTextField(edit.name, { edit = edit.copy(name = it) }, label = { Text("Name") }, singleLine = true)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(edit.iso, { edit = edit.copy(iso = it) }, label = { Text("ISO") }, singleLine = true, modifier = Modifier.weight(1f))
                    OutlinedTextField(edit.shutter, { edit = edit.copy(shutter = it) }, label = { Text("Shutter") }, singleLine = true, modifier = Modifier.weight(1f))
                    OutlinedTextField(edit.aperture, { edit = edit.copy(aperture = it) }, label = { Text("f/") }, singleLine = true, modifier = Modifier.weight(1f))
                }
                OutlinedTextField(edit.lens, { edit = edit.copy(lens = it) }, label = { Text(stringResource(R.string.light_lens)) }, singleLine = true)
                OutlinedTextField("${edit.whiteBalanceK}", { v -> v.toIntOrNull()?.let { edit = edit.copy(whiteBalanceK = it) } }, label = { Text("WB (K)") }, singleLine = true)
                OutlinedTextField(edit.notes, { edit = edit.copy(notes = it) }, label = { Text(stringResource(R.string.cust_notes)) }, minLines = 2)
            }
            SectionCard(stringResource(R.string.light_add)) {
                val roles = listOf(LightRole.KEY to R.string.light_key, LightRole.FILL to R.string.light_fill, LightRole.RIM to R.string.light_rim, LightRole.BACKGROUND to R.string.light_background, LightRole.HAIR to R.string.light_hair)
                ChipRow(roles.map { stringResource(it.second) to false }, { i ->
                    val l = LightSource(UUID.randomUUID().toString().take(6), roles[i].first, 0.5f, 0.5f)
                    edit = edit.copy(lights = edit.lights + l); selectedLight = l.id
                })
                edit.lights.firstOrNull { it.id == selectedLight }?.let { l ->
                    Text(roles.first { it.first == l.role }.let { stringResource(it.second) }, style = MaterialTheme.typography.titleMedium, color = roleColor(l.role))
                    LabeledSlider(stringResource(R.string.light_power), l.powerPercent, 0f..100f, { v -> updateLight(l.id) { it.copy(powerPercent = v) } }, format = { "${it.roundToInt()} %" })
                    LabeledSlider(stringResource(R.string.light_temp), l.colorTempK.toFloat(), 2700f..10000f, { v -> updateLight(l.id) { it.copy(colorTempK = (v / 100).roundToInt() * 100) } }, format = { "${it.roundToInt()} K" })
                    LabeledSlider("°", l.angleDeg, -180f..180f, { v -> updateLight(l.id) { it.copy(angleDeg = v) } }, format = { "${it.roundToInt()}°" })
                    OutlinedTextField(l.modifier, { v -> updateLight(l.id) { it.copy(modifier = v) } }, label = { Text("Modifier") }, singleLine = true)
                    TextButton(onClick = { edit = edit.copy(lights = edit.lights.filter { it.id != l.id }); selectedLight = edit.lights.firstOrNull()?.id }) { Text(stringResource(R.string.action_delete)) }
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = { scope.launch { val id = c.lighting.save(edit); edit = edit.copy(id = id) } }) { Text(stringResource(R.string.action_save)) }
                if (edit.id != 0L) OutlinedButton(onClick = { scope.launch { c.lighting.delete(edit.id); edit = defaultPreset() } }) { Text(stringResource(R.string.action_delete)) }
            }
        } }
    androidx.compose.foundation.layout.BoxWithConstraints(Modifier.fillMaxSize().padding(24.dp)) {
        if (maxWidth >= 1000.dp) Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            presetList(Modifier.width(260.dp).fillMaxHeight().verticalScroll(rememberScrollState()))
            diagram(Modifier.weight(1f))
            editor(Modifier.width(340.dp).fillMaxHeight().verticalScroll(rememberScrollState()))
        } else Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            presetList(Modifier.fillMaxWidth())
            diagram(Modifier.fillMaxWidth())
            editor(Modifier.fillMaxWidth())
        }
    }
}
