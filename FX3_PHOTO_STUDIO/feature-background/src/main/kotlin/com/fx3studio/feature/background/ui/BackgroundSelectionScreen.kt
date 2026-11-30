package com.fx3studio.feature.background.ui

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
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.fx3studio.domain.background.BackgroundCategory
import com.fx3studio.feature.background.R
import com.fx3studio.feature.background.data.BackgroundCatalog
import com.fx3studio.feature.background.data.BackgroundRepository
import com.fx3studio.feature.background.domain.AiBackgroundSuggestion
import com.fx3studio.feature.background.domain.BackgroundAiAdvisor
import com.fx3studio.feature.background.domain.BackgroundOption
import com.fx3studio.feature.background.domain.BackgroundSource
import kotlinx.coroutines.launch
import java.util.Locale

@Composable
fun BackgroundSelectionScreen(
    photoPath: String,
    repository: BackgroundRepository,
    advisor: BackgroundAiAdvisor?,
    onSelect: (BackgroundOption) -> Unit,
) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val lang = Locale.getDefault().language
    val options by repository.options.collectAsStateWithLifecycle()
    var category by remember { mutableStateOf<BackgroundCategory?>(null) }
    val thumbs = remember { mutableStateMapOf<String, Bitmap>() }
    var suggestions by remember { mutableStateOf<List<AiBackgroundSuggestion>>(emptyList()) }
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    var consentDialog by remember { mutableStateOf(false) }
    var generateDialog by remember { mutableStateOf(false) }
    val importLauncher = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri: Uri? ->
        uri ?: return@rememberLauncherForActivityResult
        scope.launch {
            runCatching { ctx.contentResolver.openInputStream(uri)!!.use { repository.import(category ?: BackgroundCategory.PROFESSIONAL_STUDIO, it, "imported") } }
                .onSuccess { thumbs.remove(it.id) }.onFailure { message = it.message }
        }
    }
    val shown = options.filter { category == null || it.category == category }
    LaunchedEffect(shown.map { it.id }) { for (o in shown) if (o.id !in thumbs) thumbs[o.id] = repository.thumbnail(o) }

    Column(Modifier.fillMaxSize().padding(16.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.bg_choose_title), style = MaterialTheme.typography.headlineSmall, modifier = Modifier.weight(1f))
            OutlinedButton(onClick = { importLauncher.launch("image/*") }) { Text(stringResource(R.string.bg_import)) }
        }
        Text(stringResource(R.string.bg_rendered_note), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.height(8.dp))
        LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            item { FilterChip(selected = category == null, onClick = { category = null }, label = { Text("★") }) }
            items(BackgroundCatalog.categories) { c ->
                FilterChip(selected = category == c, onClick = { category = c }, label = { Text(BackgroundCatalog.categoryLabel(c, lang)) }, modifier = Modifier.testTag("cat_${c.name}"))
            }
        }
        Spacer(Modifier.height(8.dp))
        // AI section (cloud, consent-gated)
        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(12.dp)) {
                if (advisor == null || !advisor.available) Text(stringResource(R.string.bg_ai_unavailable), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                else Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Button(onClick = { consentDialog = true }, enabled = !busy) { Text(stringResource(R.string.bg_ai_recommend)) }
                    if (advisor.generationProviders.isNotEmpty()) OutlinedButton(onClick = { generateDialog = true }, enabled = !busy) { Text(stringResource(R.string.bg_ai_generate)) }
                    if (busy) CircularProgressIndicator(Modifier.padding(start = 8.dp).width(24.dp).height(24.dp))
                }
                message?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium) }
                if (suggestions.isNotEmpty()) {
                    Spacer(Modifier.height(6.dp))
                    suggestions.groupBy { it.backgroundId }.forEach { (id, s) ->
                        val opt = repository.find(id) ?: return@forEach
                        Text("• ${opt.name()} — ${stringResource(R.string.bg_recommended)} ${s.joinToString { it.provider.uppercase() }}: ${s.first().reason}",
                            style = MaterialTheme.typography.bodyMedium, modifier = Modifier.clickable { onSelect(opt) }.padding(vertical = 3.dp))
                    }
                }
            }
        }
        Spacer(Modifier.height(10.dp))
        val recommended = suggestions.map { it.backgroundId }.toSet()
        LazyVerticalGrid(GridCells.Adaptive(190.dp), horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            items(shown, key = { it.id }) { o ->
                Column(
                    Modifier.clip(RoundedCornerShape(12.dp)).background(MaterialTheme.colorScheme.surfaceVariant)
                        .then(if (o.id in recommended) Modifier.border(3.dp, MaterialTheme.colorScheme.primary, RoundedCornerShape(12.dp)) else Modifier)
                        .clickable { onSelect(o) }.testTag("bg_option_${o.id}"),
                ) {
                    Box(Modifier.fillMaxWidth().aspectRatio(1.5f).background(Color.Black)) {
                        thumbs[o.id]?.let { Image(it.asImageBitmap(), o.name(), Modifier.fillMaxSize(), contentScale = ContentScale.Crop) }
                    }
                    Row(Modifier.padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(o.name(), style = MaterialTheme.typography.titleSmall, maxLines = 1)
                            Text(BackgroundCatalog.categoryLabel(o.category, lang), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        if (o.source != BackgroundSource.BUILT_IN) TextButton(onClick = { repository.delete(o) }) { Text(stringResource(R.string.bg_delete)) }
                    }
                }
            }
            item(span = { GridItemSpan(maxLineSpan) }) { Spacer(Modifier.height(24.dp)) }
        }
    }

    if (consentDialog && advisor != null) {
        val chosen = remember { mutableStateMapOf<String, Boolean>() }
        AlertDialog(
            onDismissRequest = { consentDialog = false },
            title = { Text(stringResource(R.string.bg_consent_title)) },
            text = {
                Column {
                    Text(stringResource(R.string.bg_consent_body))
                    advisor.analysisProviders.forEach { (id, name) ->
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(chosen[id] == true, { chosen[id] = it }, modifier = Modifier.testTag("consent_$id")); Text(name)
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(enabled = chosen.values.any { it }, onClick = {
                    consentDialog = false; busy = true; message = null
                    val consented = chosen.filterValues { it }.keys
                    scope.launch {
                        advisor.recommend(photoPath, options.map { it.id }, consented)
                            .onSuccess { suggestions = it; if (it.isEmpty()) message = "—" }
                            .onFailure { message = it.message }
                        busy = false
                    }
                }) { Text(stringResource(R.string.bg_send)) }
            },
            dismissButton = { TextButton(onClick = { consentDialog = false }) { Text(stringResource(R.string.bg_cancel)) } },
        )
    }

    if (generateDialog && advisor != null) {
        var prompt by remember { mutableStateOf("") }
        var provider by remember { mutableStateOf(advisor.generationProviders.first().first) }
        AlertDialog(
            onDismissRequest = { generateDialog = false },
            title = { Text(stringResource(R.string.bg_ai_generate)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(prompt, { prompt = it }, label = { Text(stringResource(R.string.bg_ai_prompt)) }, minLines = 2)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        advisor.generationProviders.forEach { (id, name) -> FilterChip(selected = provider == id, onClick = { provider = id }, label = { Text(name) }) }
                    }
                    Text(stringResource(R.string.bg_ai_generate_note), style = MaterialTheme.typography.bodySmall)
                }
            },
            confirmButton = {
                TextButton(enabled = prompt.isNotBlank(), onClick = {
                    generateDialog = false; busy = true; message = null
                    scope.launch {
                        advisor.generate(provider, prompt, landscape = false)
                            .mapCatching { repository.saveGenerated(it, prompt) }
                            .onSuccess { category = BackgroundCategory.AI_GENERATED }
                            .onFailure { message = it.message }
                        busy = false
                    }
                }) { Text(stringResource(R.string.bg_send)) }
            },
            dismissButton = { TextButton(onClick = { generateDialog = false }) { Text(stringResource(R.string.bg_cancel)) } },
        )
    }
}
