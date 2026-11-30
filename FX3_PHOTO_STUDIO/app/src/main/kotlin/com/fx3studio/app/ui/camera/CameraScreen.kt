package com.fx3studio.app.ui.camera

import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import com.fx3studio.app.AppContainer
import com.fx3studio.app.R
import com.fx3studio.app.ui.Navigator
import com.fx3studio.app.ui.components.AdaptivePanes
import com.fx3studio.app.ui.components.ScreenTitle
import com.fx3studio.app.ui.components.SectionCard
import com.fx3studio.app.ui.components.StatusPill
import com.fx3studio.app.ui.components.StatusTone
import com.fx3studio.app.ui.components.formatBytes
import com.fx3studio.app.ui.connectionLabel
import com.fx3studio.app.ui.theme.StudioColors
import com.fx3studio.camera.sony.CameraImage
import com.fx3studio.domain.connection.CameraConnectionState
import com.fx3studio.domain.connection.ImportEvent
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch

class CameraViewModel(val c: AppContainer) : ViewModel() {
    val images = MutableStateFlow<List<CameraImage>>(emptyList())
    val thumbs = mutableStateMapOf<Long, android.graphics.Bitmap?>()
    val selection = MutableStateFlow<Set<Long>>(emptySet())
    val progress = MutableStateFlow<String?>(null)
    val fraction = MutableStateFlow<Float?>(null)
    val message = MutableStateFlow<String?>(null)
    val loading = MutableStateFlow(false)
    val askBackgroundFor = MutableStateFlow<Long?>(null)

    init {
        viewModelScope.launch { c.transfer.autoImports.collect { e -> if (e is ImportEvent.Imported) message.value = "Auto-imported ${e.fileName}" } }
    }

    fun refresh() = viewModelScope.launch {
        loading.value = true
        runCatching { c.transfer.listImages() }
            .onSuccess { list ->
                images.value = list.sortedByDescending { it.info.captureDate }
                list.take(60).forEach { img -> launch { thumbs[img.info.handle] = c.transfer.thumbnail(img.info.handle)?.let { BitmapFactory.decodeByteArray(it, 0, it.size) } } }
            }
            .onFailure { message.value = it.message }
        loading.value = false
    }

    fun toggle(h: Long) { selection.value = if (h in selection.value) selection.value - h else selection.value + h }

    fun import(onlySelected: Boolean) = viewModelScope.launch {
        val list = if (onlySelected) images.value.filter { it.info.handle in selection.value } else images.value
        var lastImported: Long? = null
        c.transfer.importImages(list, onlyNew = !onlySelected).collect { e ->
            when (e) {
                is ImportEvent.Imported -> lastImported = e.photoId
                is ImportEvent.Started -> { progress.value = "0 / ${e.total}"; fraction.value = 0f }
                is ImportEvent.Progress -> {
                    progress.value = "${e.progress.index} / ${e.progress.total} · ${e.progress.fileName} · ${formatBytes(e.progress.bytesDone)}"
                    fraction.value = if (e.progress.bytesTotal > 0) e.progress.bytesDone.toFloat() / e.progress.bytesTotal else null
                }
                is ImportEvent.Failed -> message.value = "${e.fileName}: ${e.message}"
                is ImportEvent.Finished -> {
                    progress.value = null; fraction.value = null
                    message.value = "Imported ${e.imported}, skipped ${e.skipped}, failed ${e.failed}" + if (e.interrupted) " – interrupted" else ""
                    selection.value = emptySet()
                    if (e.imported == 1 && c.settings.value.askBackgroundAfterCapture) askBackgroundFor.value = lastImported
                    refresh()
                }
                else -> {}
            }
        }
    }
}

@Composable
fun CameraScreen(c: AppContainer, nav: Navigator) {
    val vm: CameraViewModel = viewModel { CameraViewModel(c) }
    val state by c.sonyUsb.state.collectAsStateWithLifecycle()
    val devices by c.sonyUsb.devices.collectAsStateWithLifecycle()
    val log by c.sonyUsb.log.collectAsStateWithLifecycle()
    val images by vm.images.collectAsStateWithLifecycle()
    val selection by vm.selection.collectAsStateWithLifecycle()
    val progress by vm.progress.collectAsStateWithLifecycle()
    val fraction by vm.fraction.collectAsStateWithLifecycle()
    val message by vm.message.collectAsStateWithLifecycle()
    val loading by vm.loading.collectAsStateWithLifecycle()
    val settings by c.settings.collectAsStateWithLifecycle()
    val customers by c.customers.observeCustomers("").collectAsStateWithLifecycle(emptyList())
    val connected = state as? CameraConnectionState.Connected
    val askBg by vm.askBackgroundFor.collectAsStateWithLifecycle()
    LaunchedEffect(askBg) { askBg?.let { vm.askBackgroundFor.value = null; nav.background(it) } }

    LaunchedEffect(connected?.camera?.serial, connected?.camera?.capabilities?.imageTransfer) {
        if (connected?.camera?.capabilities?.imageTransfer == true) vm.refresh()
    }

    AdaptivePanes(Modifier.fillMaxSize().padding(24.dp), 460.dp, paneStart = true, pane = { pm ->
        Column(pm.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            ScreenTitle(stringResource(R.string.nav_camera))
            SectionCard {
                val (label, tone) = connectionLabel(state)
                StatusPill(label, tone)
                when (val s = state) {
                    is CameraConnectionState.Error -> Text(s.message, color = StudioColors.Amber, modifier = Modifier.padding(top = 10.dp))
                    is CameraConnectionState.Connected -> {
                        Spacer(Modifier.height(10.dp))
                        Text("${s.camera.manufacturer} ${s.camera.model}", style = MaterialTheme.typography.titleLarge)
                        Text("Firmware ${s.camera.deviceVersion} · S/N ${s.camera.serial}", color = MaterialTheme.colorScheme.onSurfaceVariant)
                        if (!s.camera.isSonyFx3) Text("Note: model reported is not an FX3; standard PTP functions are used.", color = StudioColors.Amber)
                        Spacer(Modifier.height(8.dp))
                        Cap(stringResource(R.string.conn_usb_transfer), s.camera.capabilities.imageTransfer)
                        Cap(stringResource(R.string.conn_remote), s.camera.capabilities.remoteCapture)
                    }
                    else -> {}
                }
                Spacer(Modifier.height(12.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = { vm.viewModelScope.launch { c.sonyUsb.reconnect() } }) { Text(stringResource(R.string.action_reconnect)) }
                    if (connected != null) OutlinedButton(onClick = { vm.viewModelScope.launch { c.sonyUsb.disconnect() } }) { Text(stringResource(R.string.action_disconnect)) }
                    if (state is CameraConnectionState.Detected) OutlinedButton(onClick = {
                        (state as CameraConnectionState.Detected).device.let { d -> vm.viewModelScope.launch { c.sonyUsb.connect(d) } }
                    }) { Text(stringResource(R.string.action_connect)) }
                }
            }
            SectionCard(stringResource(R.string.conn_devices)) {
                if (devices.isEmpty()) Text("—", color = MaterialTheme.colorScheme.onSurfaceVariant)
                devices.forEach { (d, role) ->
                    Text("${d.displayName}  ·  %04X:%04X  ·  ${role.name}".format(d.vendorId, d.productId), modifier = Modifier.padding(vertical = 4.dp))
                }
            }
            SectionCard(stringResource(R.string.conn_help_title)) { Text(stringResource(R.string.conn_help_body), style = MaterialTheme.typography.bodyMedium) }
            SectionCard(stringResource(R.string.conn_log)) {
                Column(Modifier.heightIn(max = 240.dp).verticalScroll(rememberScrollState())) {
                    log.reversed().forEach { Text(it, fontFamily = FontFamily.Monospace, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                }
            }
        } }, main = { mm ->
        Column(mm) {
            SectionCard(stringResource(R.string.camera_images), Modifier.fillMaxSize()) {
                if (connected == null) {
                    Text(stringResource(R.string.status_no_device), color = MaterialTheme.colorScheme.onSurfaceVariant)
                } else if (!connected.camera.capabilities.imageTransfer) {
                    Text(stringResource(R.string.transfer_unavailable), color = StudioColors.Amber)
                } else {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(stringResource(R.string.import_target) + ":")
                        var open by remember { mutableStateOf(false) }
                        Box {
                            OutlinedButton(onClick = { open = true }) {
                                Text(customers.firstOrNull { it.customer.id == settings.activeCustomerId }?.customer?.name ?: stringResource(R.string.no_customer))
                            }
                            DropdownMenu(open, { open = false }) {
                                DropdownMenuItem({ Text(stringResource(R.string.no_customer)) }, onClick = {
                                    open = false; vm.viewModelScope.launch { c.settingsRepository.update { it.copy(activeCustomerId = null, activeSessionId = null) } }
                                })
                                customers.forEach { cs ->
                                    DropdownMenuItem({ Text(cs.customer.name) }, onClick = {
                                        open = false; vm.viewModelScope.launch { c.settingsRepository.update { it.copy(activeCustomerId = cs.customer.id, activeSessionId = null) } }
                                    })
                                }
                            }
                        }
                        Spacer(Modifier.weight(1f))
                        OutlinedButton(onClick = { vm.refresh() }) { Text(stringResource(R.string.refresh)) }
                        Button(onClick = { vm.import(false) }, enabled = progress == null) { Text(stringResource(R.string.import_new)) }
                        Button(onClick = { vm.import(true) }, enabled = progress == null && selection.isNotEmpty()) { Text(stringResource(R.string.import_selected) + " (${selection.size})") }
                    }
                    Spacer(Modifier.height(8.dp))
                    if (progress != null || loading) {
                        if (fraction != null) LinearProgressIndicator(progress = { fraction!! }, modifier = Modifier.fillMaxWidth()) else LinearProgressIndicator(Modifier.fillMaxWidth())
                        progress?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
                    }
                    message?.let { Text(it, color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(vertical = 4.dp)) }
                    Text("${images.size} · ${images.count { it.alreadyImported }} ${stringResource(R.string.imported_badge)}", color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Spacer(Modifier.height(8.dp))
                    LazyVerticalGrid(GridCells.Adaptive(140.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        items(images, key = { it.info.handle }) { img ->
                            val sel = img.info.handle in selection
                            Column(
                                Modifier.clip(RoundedCornerShape(10.dp)).background(StudioColors.Panel)
                                    .then(if (sel) Modifier.border(3.dp, StudioColors.Blue, RoundedCornerShape(10.dp)) else Modifier)
                                    .clickable { vm.toggle(img.info.handle) },
                            ) {
                                Box(Modifier.fillMaxWidth().aspectRatio(1.5f).background(StudioColors.Black)) {
                                    vm.thumbs[img.info.handle]?.let { Image(it.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop) }
                                    if (img.alreadyImported) Text(stringResource(R.string.imported_badge), color = StudioColors.Green, modifier = Modifier.align(Alignment.TopEnd).padding(4.dp), fontSize = 11.sp)
                                }
                                Text(img.info.fileName, Modifier.padding(6.dp), fontSize = 12.sp, maxLines = 1)
                                Text(formatBytes(img.info.compressedSize) + if (img.isRaw) " · RAW" else "", Modifier.padding(start = 6.dp, bottom = 6.dp), fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                    }
                }
            }
        } })
}

@Composable
private fun Cap(label: String, ok: Boolean) {
    Row(Modifier.fillMaxWidth().padding(vertical = 3.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f)); Spacer(Modifier.width(8.dp))
        StatusPill(stringResource(if (ok) R.string.conn_available else R.string.conn_unavailable), if (ok) StatusTone.OK else StatusTone.IDLE)
    }
}
