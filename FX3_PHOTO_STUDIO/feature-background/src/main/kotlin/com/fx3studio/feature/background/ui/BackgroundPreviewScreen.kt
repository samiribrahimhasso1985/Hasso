package com.fx3studio.feature.background.ui

import android.graphics.Bitmap
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.fx3studio.domain.background.CompositeParams
import com.fx3studio.feature.background.R
import com.fx3studio.feature.background.domain.BackgroundOption
import com.fx3studio.feature.background.processing.BackgroundComposer
import com.fx3studio.feature.background.processing.CompositeResult
import kotlinx.coroutines.launch

/** Shows the ACTUAL composite (segmentation + compositing), with before/after comparison and adjustments. */
@Composable
fun BackgroundPreviewScreen(
    photoPath: String,
    option: BackgroundOption,
    composer: BackgroundComposer,
    onReject: () -> Unit,
    onApprove: suspend (Bitmap) -> Unit,
    previewEdge: Int = 1400,
    finalEdge: Int = 4096,
) {
    val scope = rememberCoroutineScope()
    var params by remember { mutableStateOf<CompositeParams?>(null) }
    var result by remember { mutableStateOf<CompositeResult?>(null) }
    var busy by remember { mutableStateOf(true) }
    var error by remember { mutableStateOf<String?>(null) }
    var showOriginal by remember { mutableStateOf(false) }
    var split by remember { mutableFloatStateOf(1f) }
    var revision by remember { mutableIntStateOf(0) }
    val noPerson = stringResource(R.string.bg_no_person)

    LaunchedEffect(option.id, revision) {
        busy = true; error = null
        runCatching {
            val p = params ?: composer.suggestParams(photoPath, previewEdge).also { params = it }
            result = composer.compose(photoPath, option, p, previewEdge)
        }.onFailure { error = if (it.message?.contains("No person") == true) noPerson else it.message }
        busy = false
    }

    Row(Modifier.fillMaxSize().padding(16.dp), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
        Column(Modifier.weight(1f).fillMaxHeight()) {
            Text(stringResource(R.string.bg_preview_title) + " · " + option.name(), style = MaterialTheme.typography.titleLarge)
            Spacer(Modifier.height(8.dp))
            BoxWithConstraints(
                Modifier.weight(1f).fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(Color.Black)
                    .pointerInput(Unit) { detectTapGestures(onPress = { showOriginal = true; tryAwaitRelease(); showOriginal = false }) }
                    .pointerInput(Unit) { detectDragGestures { change, _ -> split = (change.position.x / size.width).coerceIn(0f, 1f) } }
                    .testTag("bg_preview"),
                contentAlignment = Alignment.Center,
            ) {
                val r = result
                if (r != null) {
                    // Before (original) underneath, after (composite) clipped to the split position.
                    Image(r.before.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = ContentScale.Fit)
                    if (!showOriginal) Image(r.after.asImageBitmap(), null, Modifier.fillMaxSize().drawWithContent {
                        clipRect(right = size.width * split) { this@drawWithContent.drawContent() }
                    }, contentScale = ContentScale.Fit)
                    if (split < 1f) Canvas(Modifier.fillMaxSize()) { drawLine(Color.White, Offset(size.width * split, 0f), Offset(size.width * split, size.height), 3f) }
                }
                if (busy) Column(horizontalAlignment = Alignment.CenterHorizontally) { CircularProgressIndicator(); Text(stringResource(R.string.bg_processing), color = Color.White) }
                error?.let { Text(it, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(24.dp)) }
            }
            Text(stringResource(R.string.bg_before_after), style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 4.dp))
        }
        Column(Modifier.width(320.dp).fillMaxHeight().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            val p = params ?: CompositeParams()
            @Composable fun s(label: Int, v: Float, range: ClosedFloatingPointRange<Float>, set: (Float) -> CompositeParams) {
                Text(stringResource(label) + "  " + "%.2f".format(v), style = MaterialTheme.typography.bodyMedium)
                Slider(v, { params = set(it) }, valueRange = range)
            }
            s(R.string.bg_edges, p.edgeRefinement, 0f..1f) { p.copy(edgeRefinement = it) }
            s(R.string.bg_hardness, p.edgeHardness, 0f..1f) { p.copy(edgeHardness = it) }
            s(R.string.bg_light_match, p.lightingMatch, 0f..1f) { p.copy(lightingMatch = it) }
            s(R.string.bg_shadow, p.shadowOpacity, 0f..0.9f) { p.copy(shadowOpacity = it) }
            s(R.string.bg_shadow_dir, p.shadowDirection, -0.6f..0.6f) { p.copy(shadowDirection = it) }
            s(R.string.bg_wrap, p.lightWrap, 0f..1f) { p.copy(lightWrap = it) }
            OutlinedButton(onClick = { revision++ }, enabled = !busy) { Text(stringResource(R.string.bg_update)) }
            Spacer(Modifier.height(12.dp))
            Button(onClick = {
                scope.launch {
                    busy = true
                    runCatching {
                        val full = composer.compose(photoPath, option, params ?: CompositeParams(), finalEdge)
                        onApprove(full.after)
                    }.onFailure { error = it.message }
                    busy = false
                }
            }, enabled = !busy && result != null, modifier = Modifier.fillMaxWidth().testTag("bg_approve")) { Text(stringResource(R.string.bg_approve)) }
            OutlinedButton(onClick = onReject, enabled = !busy, modifier = Modifier.fillMaxWidth().testTag("bg_reject")) { Text(stringResource(R.string.bg_reject)) }
        }
    }
}
