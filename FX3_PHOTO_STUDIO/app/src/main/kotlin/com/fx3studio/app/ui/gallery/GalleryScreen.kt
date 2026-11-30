package com.fx3studio.app.ui.gallery

import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.rememberTransformableState
import androidx.compose.foundation.gestures.transformable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.FavoriteBorder
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import coil.compose.AsyncImage
import com.fx3studio.app.AppContainer
import com.fx3studio.app.R
import com.fx3studio.app.ui.Navigator
import com.fx3studio.app.ui.components.ChipRow
import com.fx3studio.app.ui.components.ConfirmDialog
import com.fx3studio.app.ui.components.EmptyState
import com.fx3studio.app.ui.components.PhotoThumb
import com.fx3studio.app.ui.components.ScreenTitle
import com.fx3studio.app.ui.components.formatBytes
import com.fx3studio.domain.model.Photo
import com.fx3studio.domain.model.PhotoSource
import com.fx3studio.domain.raw.RawPreviewExtractor
import com.fx3studio.domain.repository.NewPhoto
import com.fx3studio.domain.repository.PhotoFilter
import com.fx3studio.domain.repository.PhotoQuery
import com.fx3studio.domain.repository.StorageStats
import com.fx3studio.imaging.ExportOptions
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

@OptIn(ExperimentalCoroutinesApi::class)
class GalleryViewModel(val c: AppContainer) : ViewModel() {
    val query = MutableStateFlow(PhotoQuery())
    val photos = query.flatMapLatest { c.photos.observe(it) }
    val selection = MutableStateFlow<Set<Long>>(emptySet())
    val stats = MutableStateFlow<StorageStats?>(null)
    val message = MutableStateFlow<String?>(null)

    fun refreshStats() = viewModelScope.launch { stats.value = c.photos.storageStats() }
    fun toggle(id: Long) { selection.value = if (id in selection.value) selection.value - id else selection.value + id }

    val askBackgroundFor = MutableStateFlow<Long?>(null)

    fun importUris(uris: List<Uri>) = viewModelScope.launch {
        var n = 0
        var lastId: Long? = null
        val s = c.settings.value
        for (u in uris) runCatching {
            val name = c.app.contentResolver.query(u, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null } ?: "import_${System.currentTimeMillis()}.jpg"
            val mime = c.app.contentResolver.getType(u) ?: if (RawPreviewExtractor.isRawFileName(name)) "image/x-sony-arw" else "image/jpeg"
            lastId = withContext(Dispatchers.IO) { c.app.contentResolver.openInputStream(u)!!.use { c.photos.importFromStream(NewPhoto(name, mime, System.currentTimeMillis(), PhotoSource.IMPORT, s.activeCustomerId, s.activeSessionId), it) } }.id
            n++
        }.onFailure { message.value = it.message }
        message.value = "✓ $n"; refreshStats()
        if (n == 1 && s.askBackgroundAfterCapture) askBackgroundFor.value = lastId
    }

    fun favorite(ids: Collection<Long>, fav: Boolean) = viewModelScope.launch { ids.forEach { c.photos.setFavorite(it, fav) } }
    fun delete(ids: Collection<Long>) = viewModelScope.launch { c.photos.deleteSecurely(ids.toList()); selection.value = emptySet(); refreshStats() }
    fun addToAlbum(albumId: Long, ids: Collection<Long>) = viewModelScope.launch { c.albums.addPhotos(albumId, ids.toList()); message.value = "✓" }
    fun createAlbum(name: String, ids: Collection<Long>) = viewModelScope.launch { val id = c.albums.create(name); if (ids.isNotEmpty()) c.albums.addPhotos(id, ids.toList()) }
    fun assign(customerId: Long?, ids: Collection<Long>) = viewModelScope.launch { c.photos.assign(ids.toList(), customerId, null); message.value = "✓" }

    fun export(ids: Collection<Long>, originals: Boolean) = viewModelScope.launch {
        var n = 0
        val s = c.settings.value
        for (id in ids) runCatching {
            val p = c.photos.get(id) ?: return@runCatching
            if (originals) c.exporter.exportOriginal(p) else c.exporter.exportRendered(p, c.effectiveParams(p), ExportOptions(s.exportJpegQuality, s.stripLocationOnExport))
            n++
        }.onFailure { message.value = it.message }
        message.value = "✓ $n → Pictures/FX3 Studio"
    }
}

@Composable
fun GalleryScreen(c: AppContainer, nav: Navigator) {
    val vm: GalleryViewModel = viewModel { GalleryViewModel(c) }
    val query by vm.query.collectAsStateWithLifecycle()
    val photos by vm.photos.collectAsStateWithLifecycle(emptyList())
    val selection by vm.selection.collectAsStateWithLifecycle()
    val stats by vm.stats.collectAsStateWithLifecycle()
    val message by vm.message.collectAsStateWithLifecycle()
    val albums by c.albums.observeAlbums().collectAsStateWithLifecycle(emptyList())
    val customers by c.customers.observeCustomers("").collectAsStateWithLifecycle(emptyList())
    var viewer by remember { mutableStateOf<Photo?>(null) }
    var confirmDelete by remember { mutableStateOf(false) }
    var albumDialog by remember { mutableStateOf(false) }
    var albumMenu by remember { mutableStateOf(false) }
    var customerMenu by remember { mutableStateOf(false) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { vm.importUris(it) }
    LaunchedEffect(Unit) { vm.refreshStats() }
    val askBg by vm.askBackgroundFor.collectAsStateWithLifecycle()
    LaunchedEffect(askBg) { askBg?.let { vm.askBackgroundFor.value = null; nav.background(it) } }

    Column(Modifier.fillMaxSize().padding(24.dp)) {
        ScreenTitle(stringResource(R.string.nav_gallery)) {
            stats?.let { Text("${stringResource(R.string.gal_storage)}: ${formatBytes(it.originalsBytes + it.derivedBytes)} · free ${formatBytes(it.freeBytes)}", color = MaterialTheme.colorScheme.onSurfaceVariant) }
            Spacer(Modifier.width(12.dp))
            OutlinedButton(onClick = { picker.launch(arrayOf("image/*", "application/octet-stream")) }) { Text(stringResource(R.string.gal_import_files)) }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(query.text, { vm.query.value = query.copy(text = it) }, label = { Text(stringResource(R.string.search)) }, singleLine = true, modifier = Modifier.width(320.dp))
            Spacer(Modifier.width(12.dp))
            val filters = listOf(PhotoFilter.ALL to R.string.gal_all, PhotoFilter.FAVORITES to R.string.gal_favorites, PhotoFilter.EDITED to R.string.gal_edited, PhotoFilter.RAW to R.string.gal_raw, PhotoFilter.UNASSIGNED to R.string.gal_unassigned)
            ChipRow(filters.map { stringResource(it.second) to (query.filter == it.first && query.albumId == null) } + albums.map { "▣ " + it.name to (query.albumId == it.id) }, { i ->
                vm.query.value = if (i < filters.size) query.copy(filter = filters[i].first, albumId = null) else query.copy(filter = PhotoFilter.ALL, albumId = albums[i - filters.size].id)
            }, Modifier.weight(1f))
            TextButton(onClick = { albumDialog = true }) { Text(stringResource(R.string.gal_new_album)) }
        }
        if (query.filter == PhotoFilter.RAW) Text(stringResource(R.string.gal_raw_note), color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 6.dp))
        if (selection.isNotEmpty()) Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.gal_selected, selection.size), style = MaterialTheme.typography.titleMedium)
            OutlinedButton(onClick = { vm.favorite(selection, true) }) { Icon(Icons.Default.Favorite, null) }
            OutlinedButton(onClick = { vm.favorite(selection, false) }) { Icon(Icons.Default.FavoriteBorder, null) }
            Box {
                OutlinedButton(onClick = { albumMenu = true }) { Text(stringResource(R.string.gal_add_to_album)) }
                DropdownMenu(albumMenu, { albumMenu = false }) { albums.forEach { a -> DropdownMenuItem({ Text(a.name) }, { albumMenu = false; vm.addToAlbum(a.id, selection) }) } }
            }
            Box {
                OutlinedButton(onClick = { customerMenu = true }) { Text(stringResource(R.string.gal_assign_customer)) }
                DropdownMenu(customerMenu, { customerMenu = false }) {
                    DropdownMenuItem({ Text(stringResource(R.string.no_customer)) }, { customerMenu = false; vm.assign(null, selection) })
                    customers.forEach { cs -> DropdownMenuItem({ Text(cs.customer.name) }, { customerMenu = false; vm.assign(cs.customer.id, selection) }) }
                }
            }
            OutlinedButton(onClick = { vm.export(selection, false) }) { Text(stringResource(R.string.gal_export_edited)) }
            OutlinedButton(onClick = { vm.export(selection, true) }) { Text(stringResource(R.string.gal_export_originals)) }
            OutlinedButton(onClick = { nav.print(selection.toList()) }) { Text(stringResource(R.string.action_print)) }
            OutlinedButton(onClick = { nav.share(selection.toList()) }) { Text(stringResource(R.string.action_share)) }
            Button(onClick = { confirmDelete = true }) { Text(stringResource(R.string.action_delete)) }
            TextButton(onClick = { vm.selection.value = emptySet() }) { Text(stringResource(R.string.action_cancel)) }
        }
        message?.let { Text(it, color = MaterialTheme.colorScheme.primary) }
        if (photos.isEmpty()) EmptyState(stringResource(R.string.no_photos))
        LazyVerticalGrid(GridCells.Adaptive(170.dp), Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            items(photos, key = { it.id }) { p ->
                val badge = listOfNotNull(p.qualityScore?.let { "Q%.0f".format(it) }, if (p.burstId != null) "burst" else null, if (p.editJson != null || p.workingPath != null) "✎" else null).joinToString(" ").ifBlank { null }
                PhotoThumb(p, selected = p.id in selection, badge = badge,
                    onClick = { if (selection.isNotEmpty()) vm.toggle(p.id) else viewer = p },
                    onLongClick = { vm.toggle(p.id) })
            }
        }
    }

    if (confirmDelete) ConfirmDialog(stringResource(R.string.confirm_delete_title), stringResource(R.string.confirm_delete_body), { vm.delete(selection) }, { confirmDelete = false })
    if (albumDialog) {
        var name by remember { mutableStateOf("") }
        AlertDialog(onDismissRequest = { albumDialog = false }, title = { Text(stringResource(R.string.gal_new_album)) },
            text = { OutlinedTextField(name, { name = it }, singleLine = true) },
            confirmButton = { TextButton(onClick = { if (name.isNotBlank()) vm.createAlbum(name, selection); albumDialog = false }) { Text(stringResource(R.string.action_save)) } },
            dismissButton = { TextButton(onClick = { albumDialog = false }) { Text(stringResource(R.string.action_cancel)) } })
    }
    viewer?.let { p -> PhotoViewer(p, onClose = { viewer = null }, onEdit = { viewer = null; nav.editor(p.id) }, onAi = { viewer = null; nav.ai(p.id) }, onBackground = { viewer = null; nav.background(p.id) }, onFavorite = { vm.favorite(listOf(p.id), !p.favorite); viewer = p.copy(favorite = !p.favorite) }) }
}

/** Full-screen viewer with pinch zoom and pan. */
@Composable
fun PhotoViewer(p: Photo, onClose: () -> Unit, onEdit: () -> Unit, onAi: () -> Unit, onBackground: () -> Unit, onFavorite: () -> Unit) {
    var scale by remember { mutableFloatStateOf(1f) }
    var offset by remember { mutableStateOf(Offset.Zero) }
    val state = rememberTransformableState { z, pan, _ -> scale = (scale * z).coerceIn(1f, 8f); offset += pan }
    val ctx = LocalContext.current
    Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Box(Modifier.fillMaxSize().background(Color.Black)) {
            val path = p.editedPath?.takeIf { File(it).exists() } ?: p.workingPath ?: p.displayPath
            AsyncImage(
                model = coil.request.ImageRequest.Builder(ctx).data(File(path)).size(3000).build(), contentDescription = p.fileName, contentScale = ContentScale.Fit,
                modifier = Modifier.fillMaxSize().transformable(state).graphicsLayer(scaleX = scale, scaleY = scale, translationX = offset.x, translationY = offset.y),
            )
            Row(Modifier.align(Alignment.TopEnd).padding(12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("${p.fileName} · ${p.width}×${p.height}" + if (p.isRaw) " · RAW (preview)" else "", color = Color.White)
                IconButton(onClick = onFavorite) { Icon(if (p.favorite) Icons.Default.Favorite else Icons.Default.FavoriteBorder, null, tint = Color.White) }
                Button(onClick = onEdit) { Text(stringResource(R.string.nav_editor)) }
                Button(onClick = onAi) { Text(stringResource(R.string.nav_ai)) }
                Button(onClick = onBackground) { Text(stringResource(R.string.nav_background)) }
                IconButton(onClick = onClose) { Icon(Icons.Default.Close, stringResource(R.string.action_close), tint = Color.White) }
            }
        }
    }
}
