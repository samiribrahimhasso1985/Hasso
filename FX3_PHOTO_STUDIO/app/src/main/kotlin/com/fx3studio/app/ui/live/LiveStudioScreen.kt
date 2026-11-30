package com.fx3studio.app.ui.live

import android.Manifest
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.view.PreviewView
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Fullscreen
import androidx.compose.material.icons.filled.FullscreenExit
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import com.fx3studio.app.AppContainer
import com.fx3studio.app.R
import com.fx3studio.app.ui.Navigator
import com.fx3studio.app.ui.components.AdaptivePanes
import com.fx3studio.app.ui.components.LabeledSlider
import com.fx3studio.app.ui.components.PhotoThumb
import com.fx3studio.app.ui.components.SectionCard
import com.fx3studio.app.ui.components.StatusPill
import com.fx3studio.app.ui.components.StatusTone
import com.fx3studio.app.ui.connectionLabel
import com.fx3studio.app.ui.theme.StudioColors
import com.fx3studio.camera.uvc.FocusPeaking
import com.fx3studio.camera.uvc.UvcState
import com.fx3studio.camera.uvc.VideoSource
import com.fx3studio.domain.analysis.Histogram
import com.fx3studio.domain.model.PhotoSource
import com.fx3studio.domain.repository.NewPhoto
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import java.io.File

sealed interface LiveSource {
    data class Uvc(val source: VideoSource) : LiveSource
    data object PtpLiveView : LiveSource
}

class LiveViewModel(val c: AppContainer) : ViewModel() {
    val ptpFrame = MutableStateFlow<Bitmap?>(null)
    val ptpHistogram = MutableStateFlow<Histogram?>(null)
    val ptpPeaking = MutableStateFlow<Bitmap?>(null)
    val message = MutableStateFlow<String?>(null)
    val busy = MutableStateFlow(false)
    val flash = MutableStateFlow(0)
    /** Photo just captured: the UI asks "add a new background?" when enabled in Settings. */
    val captured = MutableStateFlow<Long?>(null)
    var peaking = false
    private var liveJob: Job? = null

    fun startPtpLiveView() {
        liveJob?.cancel()
        liveJob = viewModelScope.launch {
            c.remote.liveView().collect { jpeg ->
                val bmp = BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size) ?: return@collect
                ptpFrame.value = bmp
                val small = Bitmap.createScaledBitmap(bmp, 320, (320f * bmp.height / bmp.width).toInt().coerceAtLeast(1), true)
                val px = IntArray(small.width * small.height).also { small.getPixels(it, 0, small.width, 0, 0, small.width, small.height) }
                ptpHistogram.value = Histogram.of(px)
                ptpPeaking.value = if (peaking) FocusPeaking.mask(px, small.width, small.height) else null
            }
            message.value = "USB live view stopped (camera did not deliver frames)."
        }
    }

    fun stopPtpLiveView() { liveJob?.cancel(); liveJob = null; ptpFrame.value = null }

    fun capture(useRemote: Boolean, uvcAvailable: Boolean) = viewModelScope.launch {
        busy.value = true
        try {
            if (useRemote) {
                val shots = c.remote.capture()
                if (shots.isNotEmpty()) { flash.value++; message.value = "✓ " + shots.joinToString { it.fileName }; captured.value = shots.last().id }
                else message.value = c.remote.state.value.lastError
            } else if (uvcAvailable) {
                val tmp = File.createTempFile("grab", ".jpg", c.app.cacheDir)
                c.uvc.captureStill(tmp)
                val s = c.settings.value
                val name = "HDMI_%d.jpg".format(System.currentTimeMillis())
                captured.value = tmp.inputStream().use { c.photos.importFromStream(NewPhoto(name, "image/jpeg", System.currentTimeMillis(), PhotoSource.UVC_CAPTURE, s.activeCustomerId, s.activeSessionId), it) }.id
                tmp.delete()
                flash.value++
                message.value = "✓ $name"
            }
        } catch (e: Exception) {
            message.value = e.message ?: e.javaClass.simpleName
        } finally {
            busy.value = false
        }
    }

    override fun onCleared() { stopPtpLiveView(); c.remote.stopPolling() }
}

@Composable
fun LiveStudioScreen(c: AppContainer, nav: Navigator) {
    val vm: LiveViewModel = viewModel { LiveViewModel(c) }
    val ctx = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current
    val scope = rememberCoroutineScope()
    val settings by c.settings.collectAsStateWithLifecycle()
    val connState by c.sonyUsb.state.collectAsStateWithLifecycle()
    val remote by c.remote.state.collectAsStateWithLifecycle()
    val uvcState by c.uvc.state.collectAsStateWithLifecycle()
    val uvcStats by c.uvc.stats.collectAsStateWithLifecycle()
    val ptpFrame by vm.ptpFrame.collectAsStateWithLifecycle()
    val ptpHist by vm.ptpHistogram.collectAsStateWithLifecycle()
    val ptpPeak by vm.ptpPeaking.collectAsStateWithLifecycle()
    val message by vm.message.collectAsStateWithLifecycle()
    val busy by vm.busy.collectAsStateWithLifecycle()
    val flashCount by vm.flash.collectAsStateWithLifecycle()
    val recent by c.photos.observeRecent(12).collectAsStateWithLifecycle(emptyList())

    var showBuiltIn by remember { mutableStateOf(false) }
    var hasCamPermission by remember { mutableStateOf(ContextCompat.checkSelfPermission(ctx, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) }
    val permLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { hasCamPermission = it }
    val sources = remember(showBuiltIn, hasCamPermission, connState) { if (hasCamPermission) runCatching { c.uvc.listSources(showBuiltIn) }.getOrDefault(emptyList()) else emptyList() }
    val remoteAvailable = remote.available || c.remote.isAvailable
    var selected by remember { mutableStateOf<LiveSource?>(null) }
    var grid by remember { mutableStateOf(settings.gridOverlay) }
    var safe by remember { mutableStateOf(false) }
    var hist by remember { mutableStateOf(settings.showHistogram) }
    var peaking by remember { mutableStateOf(false) }
    var zoom by remember { mutableFloatStateOf(1f) }
    var fullscreen by remember { mutableStateOf(false) }
    val previewView = remember { PreviewView(ctx).apply { scaleType = PreviewView.ScaleType.FIT_CENTER } }
    val flashAlpha = remember { Animatable(0f) }

    LaunchedEffect(Unit) { if (!hasCamPermission) permLauncher.launch(Manifest.permission.CAMERA) }
    LaunchedEffect(sources, remoteAvailable, settings.enableExperimentalLiveView) {
        if (selected == null) selected = sources.firstOrNull { it.external }?.let { LiveSource.Uvc(it) }
            ?: if (remoteAvailable && settings.enableExperimentalLiveView) LiveSource.PtpLiveView else null
    }
    LaunchedEffect(selected) {
        when (val s = selected) {
            is LiveSource.Uvc -> { vm.stopPtpLiveView(); c.uvc.start(lifecycle, s.source, previewView.surfaceProvider) }
            LiveSource.PtpLiveView -> { c.uvc.stop(); vm.startPtpLiveView() }
            null -> { c.uvc.stop(); vm.stopPtpLiveView(); if (sources.none { it.external }) c.uvc.markNoSource() }
        }
    }
    val captured by vm.captured.collectAsStateWithLifecycle()
    LaunchedEffect(captured) { captured?.let { vm.captured.value = null; if (c.settings.value.askBackgroundAfterCapture) nav.background(it) } }
    LaunchedEffect(peaking) { c.uvc.peakingEnabled = peaking; vm.peaking = peaking }
    LaunchedEffect(flashCount) { if (flashCount > 0) { flashAlpha.snapTo(0.8f); flashAlpha.animateTo(0f, tween(350)) } }
    DisposableEffect(Unit) {
        c.remote.startPolling()
        onDispose { c.remote.stopPolling(); c.uvc.stop() }
    }

    val histogram = if (selected is LiveSource.PtpLiveView) ptpHist else uvcStats.histogram
    val peakMask = if (selected is LiveSource.PtpLiveView) ptpPeak else uvcStats.peakingMask
    val uvcStreaming = uvcState is UvcState.Streaming

    val mainContent: @Composable (Modifier) -> Unit = { mm ->
        Column(mm) {
            Box(Modifier.weight(1f).fillMaxWidth().clip(RoundedCornerShape(if (fullscreen) 0.dp else 16.dp)).background(Color.Black)) {
                Box(Modifier.fillMaxSize().graphicsLayer(scaleX = zoom, scaleY = zoom)) {
                    when (selected) {
                        is LiveSource.Uvc -> AndroidView({ previewView }, Modifier.fillMaxSize())
                        LiveSource.PtpLiveView -> ptpFrame?.let { Image(it.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = ContentScale.Fit) }
                        null -> Text(stringResource(R.string.live_no_source), color = StudioColors.TextDim, modifier = Modifier.align(Alignment.Center).padding(32.dp))
                    }
                    if (peaking && peakMask != null) Image(peakMask.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = ContentScale.Fit)
                }
                if (grid && selected != null) Canvas(Modifier.fillMaxSize()) {
                    val col = Color.White.copy(alpha = 0.35f)
                    for (i in 1..2) {
                        drawLine(col, androidx.compose.ui.geometry.Offset(size.width * i / 3, 0f), androidx.compose.ui.geometry.Offset(size.width * i / 3, size.height), 1.5f)
                        drawLine(col, androidx.compose.ui.geometry.Offset(0f, size.height * i / 3), androidx.compose.ui.geometry.Offset(size.width, size.height * i / 3), 1.5f)
                    }
                }
                if (safe && selected != null) Canvas(Modifier.fillMaxSize()) {
                    for ((f, a) in listOf(0.9f to 0.6f, 0.8f to 0.4f)) {
                        val w = size.width * f; val h = size.height * f
                        drawRect(StudioColors.Amber.copy(alpha = a), topLeft = androidx.compose.ui.geometry.Offset((size.width - w) / 2, (size.height - h) / 2),
                            size = androidx.compose.ui.geometry.Size(w, h), style = androidx.compose.ui.graphics.drawscope.Stroke(2f, pathEffect = PathEffect.dashPathEffect(floatArrayOf(16f, 10f))))
                    }
                }
                if (hist && histogram != null) HistogramView(histogram, Modifier.align(Alignment.TopEnd).padding(12.dp).size(220.dp, 110.dp))
                Box(Modifier.fillMaxSize().background(Color.White.copy(alpha = flashAlpha.value)))
                Row(Modifier.align(Alignment.TopStart).padding(12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    val (label, tone) = connectionLabel(connState)
                    StatusPill(label, tone)
                    when (selected) {
                        is LiveSource.Uvc -> StatusPill(if (uvcStreaming) "LIVE · HDMI ${uvcStats.frameSize?.let { "${it.width}×${it.height}" } ?: ""}" else "HDMI …", if (uvcStreaming) StatusTone.OK else StatusTone.BUSY)
                        LiveSource.PtpLiveView -> StatusPill(if (ptpFrame != null) "LIVE · USB (experimental)" else "USB …", if (ptpFrame != null) StatusTone.OK else StatusTone.BUSY)
                        null -> {}
                    }
                    remote.focus?.let { StatusPill("AF: $it", if (it == "Focused") StatusTone.OK else StatusTone.IDLE) }
                }
                IconButton(onClick = { fullscreen = !fullscreen }, Modifier.align(Alignment.BottomStart).padding(8.dp)) {
                    Icon(if (fullscreen) Icons.Default.FullscreenExit else Icons.Default.Fullscreen, stringResource(R.string.live_fullscreen), tint = Color.White)
                }
                // The shutter is only shown when a real capture path exists (camera remote or capture-card stream).
                val canCapture = (remoteAvailable && remote.available) || uvcStreaming
                if (canCapture) Box(
                    Modifier.align(Alignment.CenterEnd).padding(24.dp).size(96.dp).clip(CircleShape)
                        .background(if (!busy) Color.White else Color.Gray)
                        .clickable(enabled = !busy) { vm.capture(useRemote = remote.available, uvcAvailable = uvcStreaming) },
                    contentAlignment = Alignment.Center,
                ) { Box(Modifier.size(78.dp).clip(CircleShape).background(if (busy) StudioColors.Amber else StudioColors.Red)) }
            }
            message?.let { Text(it, color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(top = 8.dp)) }
            if (!fullscreen) {
                Spacer(Modifier.height(8.dp))
                Text(stringResource(R.string.live_recent), style = MaterialTheme.typography.titleMedium)
                LazyRow(Modifier.padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(recent, key = { it.id }) { p -> PhotoThumb(p, Modifier.size(96.dp), onClick = { nav.editor(p.id) }) }
                }
            }
        }
    }
    val paneContent: @Composable (Modifier) -> Unit = { pm ->
        Column(pm.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            SectionCard(stringResource(R.string.live_source)) {
                if (!hasCamPermission) {
                    Text(stringResource(R.string.camera_permission_needed), color = StudioColors.Amber)
                    OutlinedButton(onClick = { permLauncher.launch(Manifest.permission.CAMERA) }) { Text("OK") }
                }
                sources.forEach { s ->
                    FilterChip(selected = (selected as? LiveSource.Uvc)?.source?.cameraId == s.cameraId, onClick = { selected = LiveSource.Uvc(s) },
                        label = { Text(s.label + (s.maxSize?.let { " · ${it.width}×${it.height}" } ?: "")) })
                }
                if (remoteAvailable && settings.enableExperimentalLiveView) {
                    FilterChip(selected = selected is LiveSource.PtpLiveView, onClick = { selected = LiveSource.PtpLiveView }, label = { Text(stringResource(R.string.live_usb_liveview)) })
                }
                if (sources.none { it.external }) Text(stringResource(R.string.live_no_source), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(stringResource(R.string.live_builtin_camera), Modifier.weight(1f)); Switch(showBuiltIn, { showBuiltIn = it })
                }
            }
            SectionCard {
                Toggle(stringResource(R.string.live_grid), grid) { grid = it }
                Toggle(stringResource(R.string.live_safe), safe) { safe = it }
                Toggle(stringResource(R.string.live_histogram), hist) { hist = it }
                Toggle(stringResource(R.string.live_peaking), peaking) { peaking = it }
                LabeledSlider(stringResource(R.string.live_zoom), zoom, 1f..4f, { zoom = it }, format = { "%.1f×".format(it) })
            }
            if (remote.available) SectionCard(stringResource(R.string.live_camera_settings)) {
                remote.battery?.let { Text("Battery: $it", color = MaterialTheme.colorScheme.onSurfaceVariant) }
                remote.settings.forEach { s ->
                    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(s.label, Modifier.weight(1f))
                        if (s.writable) {
                            var open by remember { mutableStateOf(false) }
                            Box {
                                OutlinedButton(onClick = { open = true }, enabled = !remote.busy) { Text(s.display) }
                                DropdownMenu(open, { open = false }) {
                                    s.options.forEach { (v, label) -> DropdownMenuItem({ Text(label) }, onClick = { open = false; scope.launch { c.remote.setValue(s.code, v) } }) }
                                }
                            }
                        } else Text(s.display, color = MaterialTheme.colorScheme.primary)
                    }
                }
                remote.lastError?.let { Text(it, color = StudioColors.Amber) }
                Text(stringResource(R.string.live_capture_by_camera), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            } else if (uvcStreaming) SectionCard {
                Text(stringResource(R.string.live_capture_by_grab), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text("Clipped highlights: %.1f %%".format(uvcStats.clippedHighlights * 100), color = if (uvcStats.clippedHighlights > 0.02f) StudioColors.Amber else MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
    if (fullscreen) mainContent(Modifier.fillMaxSize())
    else AdaptivePanes(Modifier.fillMaxSize().padding(16.dp), 320.dp, paneStart = false, pane = paneContent, main = mainContent)
}

@Composable
private fun Toggle(label: String, value: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) { Text(label, Modifier.weight(1f)); Switch(value, onChange) }
}

@Composable
fun HistogramView(h: Histogram, modifier: Modifier = Modifier) {
    Canvas(modifier.clip(RoundedCornerShape(8.dp)).background(Color(0xAA000000)).padding(6.dp)) {
        val channels = listOf(h.normalized(h.red) to Color(0x88FF5050), h.normalized(h.green) to Color(0x8850FF50), h.normalized(h.blue) to Color(0x885090FF), h.normalized(h.luma) to Color(0xCCFFFFFF))
        val bw = size.width / 256f
        for ((bins, col) in channels) {
            val path = androidx.compose.ui.graphics.Path().apply {
                moveTo(0f, size.height)
                for (i in 0 until 256) lineTo(i * bw, size.height - bins[i] * size.height)
                lineTo(size.width, size.height); close()
            }
            drawPath(path, col)
        }
    }
}
