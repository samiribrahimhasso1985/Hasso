package com.fx3studio.app.ui.filters

import android.graphics.Bitmap
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.FavoriteBorder
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import com.fx3studio.app.AppContainer
import com.fx3studio.app.R
import com.fx3studio.app.ui.Navigator
import com.fx3studio.app.ui.components.ChipRow
import com.fx3studio.app.ui.components.LabeledSlider
import com.fx3studio.app.ui.components.PhotoPickerDialog
import com.fx3studio.app.ui.components.ScreenTitle
import com.fx3studio.app.ui.theme.StudioColors
import com.fx3studio.domain.filters.FilterCatalog
import com.fx3studio.domain.filters.FilterCategory
import com.fx3studio.domain.filters.FilterPreset
import com.fx3studio.domain.filters.FilterPresetBundle
import com.fx3studio.domain.imaging.EditDocument
import com.fx3studio.domain.imaging.EditParams
import com.fx3studio.domain.model.Photo
import com.fx3studio.imaging.BitmapIO
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.UUID

class FiltersViewModel(val c: AppContainer) : ViewModel() {
    val sample = MutableStateFlow<Photo?>(null)
    val previews = mutableStateMapOf<String, Bitmap>()
    val message = MutableStateFlow<String?>(null)
    private var base: Bitmap? = null
    private var job: Job? = null

    fun setSample(p: Photo?) = viewModelScope.launch {
        sample.value = p
        base = p?.let { withContext(Dispatchers.IO) { BitmapIO.decode(it.editSourcePath, 320) } }
        previews.clear()
    }

    /** Renders every filter on the sample image with the real pipeline (no static preview images). */
    fun renderAll(filters: List<FilterPreset>, intensity: Float) {
        val b = base ?: return
        job?.cancel()
        job = viewModelScope.launch {
            for (f in filters) previews[f.id] = c.renderer.renderBitmap(b, EditParams().withLook(f.params.scaled(intensity)))
        }
    }

    fun applyToPhotos(filter: FilterPreset, intensity: Float, photos: List<Photo>) = viewModelScope.launch {
        for (p in photos) {
            val doc = EditDocument.fromJson(p.editJson)
            c.photos.saveEdit(p.id, doc.copy(filterId = filter.id, filterIntensity = intensity))
            c.photos.setEditedOutput(p.id, null)
        }
        message.value = "applied:${photos.size}"
    }

    fun export(uri: Uri, presets: List<FilterPreset>) = viewModelScope.launch(Dispatchers.IO) {
        runCatching { c.app.contentResolver.openOutputStream(uri)!!.use { it.write(FilterPresetBundle.encode(presets).toByteArray()) } }
            .onSuccess { message.value = "✓ ${presets.size}" }.onFailure { message.value = it.message }
    }

    fun import(uri: Uri) = viewModelScope.launch(Dispatchers.IO) {
        runCatching {
            val text = c.app.contentResolver.openInputStream(uri)!!.use { it.readBytes().decodeToString() }
            val list = FilterPresetBundle.decode(text)
            list.forEach { c.filters.saveCustom(it.copy(id = "custom_" + UUID.randomUUID().toString().take(8), category = FilterCategory.CUSTOM)) }
            list.size
        }.onSuccess { message.value = "✓ $it" }.onFailure { message.value = "Import failed: ${it.message}" }
    }
}

@Composable
fun FiltersScreen(c: AppContainer, nav: Navigator) {
    val vm: FiltersViewModel = viewModel { FiltersViewModel(c) }
    val sample by vm.sample.collectAsStateWithLifecycle()
    val message by vm.message.collectAsStateWithLifecycle()
    val custom by c.customFilters.collectAsStateWithLifecycle()
    val favorites by c.filters.observeFavorites().collectAsStateWithLifecycle(emptySet())
    val photos by c.photos.observeRecent(500).collectAsStateWithLifecycle(emptyList())
    var category by remember { mutableStateOf<FilterCategory?>(null) }
    var favoritesOnly by remember { mutableStateOf(false) }
    var intensity by remember { mutableFloatStateOf(1f) }
    var selected by remember { mutableStateOf<FilterPreset?>(null) }
    var samplePicker by remember { mutableStateOf(false) }
    var batchPicker by remember { mutableStateOf(false) }
    val all = FilterCatalog.builtIn + custom
    val shown = all.filter { (category == null || it.category == category) && (!favoritesOnly || it.id in favorites) }

    val exportLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { it?.let { u -> vm.export(u, custom.ifEmpty { all }) } }
    val importLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { it?.let(vm::import) }

    LaunchedEffect(photos.firstOrNull()?.id) { if (vm.sample.value == null && photos.isNotEmpty()) vm.setSample(photos.first()) }
    LaunchedEffect(sample, intensity, all.size) { vm.renderAll(all, intensity) }
    if (samplePicker) PhotoPickerDialog(photos, false, onDismiss = { samplePicker = false }) { vm.setSample(it.first()) }
    if (batchPicker && selected != null) PhotoPickerDialog(photos, true, onDismiss = { batchPicker = false }) { vm.applyToPhotos(selected!!, intensity, it) }

    Column(Modifier.fillMaxSize().padding(24.dp)) {
        ScreenTitle(stringResource(R.string.nav_filters)) {
            OutlinedButton(onClick = { samplePicker = true }) { Text(stringResource(R.string.action_select_photo)) }
            Spacer(Modifier.width(8.dp))
            OutlinedButton(onClick = { importLauncher.launch(arrayOf("application/json", "text/plain", "*/*")) }) { Text(stringResource(R.string.filters_import)) }
            Spacer(Modifier.width(8.dp))
            OutlinedButton(onClick = { exportLauncher.launch("fx3_filters.json") }) { Text(stringResource(R.string.filters_export)) }
        }
        ChipRow(
            listOf(stringResource(R.string.gal_all) to (category == null && !favoritesOnly), stringResource(R.string.filters_favorites) to favoritesOnly) +
                FilterCategory.entries.map { (if (it == FilterCategory.CUSTOM) stringResource(R.string.filters_custom) else it.name.lowercase().replaceFirstChar { ch -> ch.uppercase() }) to (category == it) },
            { i -> when (i) { 0 -> { category = null; favoritesOnly = false }; 1 -> { favoritesOnly = !favoritesOnly; category = null }; else -> { category = FilterCategory.entries[i - 2]; favoritesOnly = false } } },
        )
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.weight(1f)) { LabeledSlider(stringResource(R.string.intensity), intensity, 0f..1f, { intensity = it }) }
            Spacer(Modifier.width(16.dp))
            Button(onClick = { batchPicker = true }, enabled = selected != null) { Text(stringResource(R.string.filters_batch)) }
            if (sample != null && selected != null) {
                Spacer(Modifier.width(8.dp))
                OutlinedButton(onClick = { vm.applyToPhotos(selected!!, intensity, listOf(sample!!)); nav.editor(sample!!.id) }) { Text(stringResource(R.string.nav_editor)) }
            }
        }
        message?.let {
            Text(if (it.startsWith("applied:")) stringResource(R.string.filters_applied, it.removePrefix("applied:").toInt()) else it, color = MaterialTheme.colorScheme.primary)
        }
        if (sample == null) Text(stringResource(R.string.no_photos), color = MaterialTheme.colorScheme.onSurfaceVariant)
        LazyVerticalGrid(GridCells.Adaptive(180.dp), Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            items(shown, key = { it.id }) { f ->
                val sel = selected?.id == f.id
                Column(
                    Modifier.clip(RoundedCornerShape(12.dp)).background(StudioColors.Panel)
                        .then(if (sel) Modifier.border(3.dp, StudioColors.Blue, RoundedCornerShape(12.dp)) else Modifier)
                        .clickable { selected = f },
                ) {
                    Box(Modifier.fillMaxWidth().aspectRatio(1.3f).background(StudioColors.Black)) {
                        vm.previews[f.id]?.let { Image(it.asImageBitmap(), f.name, Modifier.fillMaxSize(), contentScale = ContentScale.Crop) }
                    }
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(start = 10.dp)) {
                        Column(Modifier.weight(1f)) {
                            Text(f.name, style = MaterialTheme.typography.titleMedium, maxLines = 1)
                            Text(f.category.name.lowercase(), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        val fav = f.id in favorites
                        IconButton(onClick = { vm.viewModelScope.launch { c.filters.setFavorite(f.id, !fav) } }) {
                            Icon(if (fav) Icons.Default.Favorite else Icons.Default.FavoriteBorder, null, tint = if (fav) StudioColors.Red else StudioColors.TextDim)
                        }
                        if (!f.builtIn) IconButton(onClick = { vm.viewModelScope.launch { c.filters.deleteCustom(f.id) } }) { Icon(Icons.Default.Delete, null) }
                    }
                }
            }
            item(span = { GridItemSpan(maxLineSpan) }) { Spacer(Modifier.padding(16.dp)) }
        }
    }
}
