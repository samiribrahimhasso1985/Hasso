package com.fx3studio.app.ui.director

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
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
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import com.fx3studio.aicore.ActionType
import com.fx3studio.aicore.AgreementKind
import com.fx3studio.aicore.AiTask
import com.fx3studio.aicore.AppContext
import com.fx3studio.aicore.CollaborationResult
import com.fx3studio.aicore.DirectorDefaults
import com.fx3studio.aicore.EditActionParser
import com.fx3studio.aicore.ProviderId
import com.fx3studio.aicore.ProviderSelection
import com.fx3studio.aicore.SourcedRecommendation
import com.fx3studio.aicore.api.EstimateResponse
import com.fx3studio.app.AppContainer
import com.fx3studio.app.R
import com.fx3studio.app.aiconnect.ImageUploadPreparer
import com.fx3studio.app.ui.Navigator
import com.fx3studio.app.ui.aiconnect.formatUsd
import com.fx3studio.app.ui.components.AdaptivePanes
import com.fx3studio.app.ui.components.ChipRow
import com.fx3studio.app.ui.components.PhotoPickerDialog
import com.fx3studio.app.ui.components.PhotoThumb
import com.fx3studio.app.ui.components.SectionCard
import com.fx3studio.app.ui.components.StatusPill
import com.fx3studio.app.ui.components.StatusTone
import com.fx3studio.app.ui.theme.StudioColors
import com.fx3studio.domain.filters.FilterCatalog
import com.fx3studio.domain.imaging.EditDocument
import com.fx3studio.domain.model.Photo
import com.fx3studio.feature.background.data.BackgroundCatalog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

val TASK_LABELS = mapOf(
    AiTask.PHOTO_ANALYSIS to "AI Photo Analyzer", AiTask.POSE to "AI Pose Director", AiTask.LIGHTING to "AI Lighting Director",
    AiTask.BACKGROUND to "AI Background Director", AiTask.FILTER to "AI Filter Director", AiTask.COMPOSITION to "AI Composition Director",
    AiTask.PHOTO_QUALITY to "AI Photo Quality", AiTask.FINAL_PREPARATION to "AI Final Photo Preparation",
)
val SELECTION_LABELS = mapOf(
    ProviderSelection.CLAUDE_ONLY to "Claude Only", ProviderSelection.OPENAI_ONLY to "ChatGPT Only", ProviderSelection.GEMINI_ONLY to "Gemini Only",
    ProviderSelection.CLAUDE_OPENAI to "Claude + ChatGPT", ProviderSelection.CLAUDE_GEMINI to "Claude + Gemini", ProviderSelection.OPENAI_GEMINI to "ChatGPT + Gemini",
    ProviderSelection.ALL to "All Three AI Providers", ProviderSelection.AUTOMATIC to "Automatic Selection",
)

class DirectorViewModel(val c: AppContainer) : ViewModel() {
    val photo = MutableStateFlow<Photo?>(null)
    val busy = MutableStateFlow<String?>(null)
    val result = MutableStateFlow<CollaborationResult?>(null)
    val estimate = MutableStateFlow<EstimateResponse?>(null)
    val message = MutableStateFlow<String?>(null)

    fun load(id: Long) = viewModelScope.launch { photo.value = c.photos.get(id); result.value = null }

    fun selectionFor(task: AiTask): ProviderSelection =
        c.settings.value.aiTaskSelections[task.wire]?.let { w -> ProviderSelection.entries.firstOrNull { it.name == w } } ?: DirectorDefaults.defaults.getValue(task)

    fun setSelection(task: AiTask, sel: ProviderSelection) = viewModelScope.launch { c.settingsRepository.update { it.copy(aiTaskSelections = it.aiTaskSelections + (task.wire to sel.name)) } }

    fun estimate(task: AiTask, sel: ProviderSelection) = viewModelScope.launch {
        estimate.value = null
        val p = photo.value ?: return@launch
        if (!c.aiCloud.isConfigured || c.aiCloud.isLocalOnly) return@launch
        val edge = c.settings.value.aiUploadMaxEdge
        val (w, h) = scaled(p.width, p.height, edge)
        estimate.value = runCatching { c.aiCloud.estimate(task, sel, w, h, hasImage = true) }.getOrNull()
    }

    private fun scaled(w: Int, h: Int, edge: Int): Pair<Int?, Int?> {
        if (w <= 0 || h <= 0) return null to null
        if (edge <= 0 || maxOf(w, h) <= edge) return w to h
        val s = edge.toDouble() / maxOf(w, h); return (w * s).toInt() to (h * s).toInt()
    }

    /** Providers that would receive the photo for a selection (automatic: every enabled provider is a candidate). */
    fun targets(sel: ProviderSelection): List<ProviderId> =
        (sel.providers?.toList() ?: ProviderId.entries).filter { it in c.aiCloud.enabledProviders() }.sortedBy { it.ordinal }

    suspend fun budgetIssues(): List<String> {
        val est = estimate.value ?: return emptyList()
        return c.aiCloud.budgetViolations(est.perProviderUsd).map { "${it.scope} (${formatUsd(it.spentKnownUsd)} / ${formatUsd(it.budgetUsd)})" }
    }

    fun run(task: AiTask, sel: ProviderSelection, explicit: List<ProviderId>?, consented: Set<ProviderId>, notes: String) = viewModelScope.launch {
        val p = photo.value ?: return@launch
        busy.value = consented.joinToString { it.displayName }; message.value = null
        try {
            val image = withContext(Dispatchers.Default) { ImageUploadPreparer.fromPath(p.editSourcePath, c.settings.value.aiUploadMaxEdge) } ?: error("Cannot read photo")
            val ctx = AppContext(FilterCatalog.builtIn.map { it.id } + c.customFilters.value.map { it.id }, BackgroundCatalog.defaultBackgrounds.map { it.id }, notes)
            val providers = explicit ?: if (sel == ProviderSelection.AUTOMATIC) emptyList() else sel.providers!!.toList().sortedBy { it.ordinal }
            result.value = c.aiCloud.analyze(task, providers, if (providers.isEmpty()) sel else null, consented, image, ctx, notes)
        } catch (e: Exception) {
            message.value = e.message
        } finally { busy.value = null }
    }

    /** Applies chosen recommendations: filters/edits into the non-destructive edit, advisory items into session notes. */
    fun apply(items: List<SourcedRecommendation>, openBackground: (String) -> Unit) = viewModelScope.launch {
        val p = photo.value ?: return@launch
        var doc = EditDocument.fromJson(p.editJson)
        var applied = 0
        val notes = mutableListOf<String>()
        for (it in items) {
            val r = it.recommendation
            when (r.actionType) {
                ActionType.FILTER -> { doc = doc.copy(filterId = r.actionValue, filterIntensity = 0.8f); applied++ }
                ActionType.EDIT -> {
                    var params = doc.params
                    EditActionParser.parse(r.actionValue).forEach { (k, v) ->
                        params = when (k) {
                            "exposure" -> params.copy(exposure = params.exposure + v); "contrast" -> params.copy(contrast = params.contrast + v)
                            "highlights" -> params.copy(highlights = params.highlights + v); "shadows" -> params.copy(shadows = params.shadows + v)
                            "temperature" -> params.copy(temperature = params.temperature + v); "tint" -> params.copy(tint = params.tint + v)
                            "saturation" -> params.copy(saturation = params.saturation + v); "vibrance" -> params.copy(vibrance = params.vibrance + v)
                            "clarity" -> params.copy(clarity = params.clarity + v); "sharpness" -> params.copy(sharpness = (params.sharpness + v).coerceIn(0f, 1f))
                            "vignette" -> params.copy(vignette = params.vignette + v); else -> params
                        }
                    }
                    doc = doc.copy(params = params); applied++
                }
                ActionType.BACKGROUND -> { openBackground(r.actionValue); applied++ }
                ActionType.NONE -> { notes += "[${it.provider}] ${r.title}: ${r.description}"; applied++ }
            }
        }
        c.photos.saveEdit(p.id, doc)
        c.photos.setEditedOutput(p.id, null)
        if (notes.isNotEmpty()) p.sessionId?.let { sid ->
            c.customers.getSession(sid)?.let { s -> c.customers.upsertSession(s.copy(notes = (s.notes + "\n" + notes.joinToString("\n")).trim().take(8000))) }
        }
        message.value = "applied:$applied"
        photo.value = c.photos.get(p.id)
    }
}

@Composable
fun AiDirectorScreen(c: AppContainer, nav: Navigator, photoId: Long?) {
    val vm: DirectorViewModel = viewModel { DirectorViewModel(c) }
    val photo by vm.photo.collectAsStateWithLifecycle()
    val busy by vm.busy.collectAsStateWithLifecycle()
    val result by vm.result.collectAsStateWithLifecycle()
    val estimate by vm.estimate.collectAsStateWithLifecycle()
    val message by vm.message.collectAsStateWithLifecycle()
    val settings by c.settings.collectAsStateWithLifecycle()
    val photos by c.photos.observeRecent(500).collectAsStateWithLifecycle(emptyList())
    var task by remember { mutableStateOf(AiTask.PHOTO_ANALYSIS) }
    var picker by remember { mutableStateOf(photoId == null) }
    var notes by remember { mutableStateOf("") }
    var consentFor by remember { mutableStateOf<Pair<ProviderSelection, List<ProviderId>?>?>(null) }
    var budgetWarning by remember { mutableStateOf<Pair<List<String>, () -> Unit>?>(null) }
    val chosen = remember { mutableStateMapOf<String, Boolean>() }
    val selection = remember(task, settings.aiTaskSelections) { vm.selectionFor(task) }

    LaunchedEffect(photoId) { photoId?.let { vm.load(it) } }
    LaunchedEffect(task, selection, photo?.id) { vm.estimate(task, selection) }
    if (picker) PhotoPickerDialog(photos, false, onDismiss = { picker = false }) { vm.load(it.first().id) }

    AdaptivePanes(Modifier.fillMaxSize().padding(20.dp), 400.dp, paneStart = true, pane = { pm ->
        Column(pm.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(stringResource(R.string.dir_title), style = MaterialTheme.typography.headlineMedium)
            SectionCard {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    photo?.let { PhotoThumb(it, Modifier.size(72.dp)) }
                    Spacer(Modifier.width(10.dp))
                    OutlinedButton(onClick = { picker = true }) { Text(stringResource(R.string.action_select_photo)) }
                }
            }
            SectionCard(stringResource(R.string.dir_module)) {
                AiTask.entries.forEach { t ->
                    Text(TASK_LABELS.getValue(t), Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp))
                        .background(if (t == task) StudioColors.BlueDeep else Color.Transparent).clickable { task = t }.padding(10.dp).testTag("task_${t.wire}"))
                }
            }
            SectionCard(stringResource(R.string.dir_selector)) {
                ChipRow(ProviderSelection.entries.map { SELECTION_LABELS.getValue(it) to (it == selection) }, { vm.setSelection(task, ProviderSelection.entries[it]) })
                Spacer(Modifier.height(6.dp))
                Text(stringResource(R.string.dir_estimate) + ": " + (estimate?.totalUsd?.let { formatUsd(it) } ?: stringResource(R.string.dir_estimate_unknown)),
                    style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                OutlinedTextField(notes, { notes = it }, label = { Text(stringResource(R.string.dir_notes)) }, minLines = 2, modifier = Modifier.fillMaxWidth())
                Spacer(Modifier.height(6.dp))
                val ready = photo != null && c.aiCloud.isConfigured && !settings.offlineMode && busy == null
                Button(onClick = { consentFor = selection to null }, enabled = ready, modifier = Modifier.fillMaxWidth().testTag("dir_run")) { Text(stringResource(R.string.dir_run)) }
                if (!c.aiCloud.isConfigured || settings.offlineMode) Text(stringResource(if (settings.offlineMode) R.string.aic_local_only else R.string.dir_not_configured), color = StudioColors.Amber)
                Text(stringResource(R.string.aic_no_auto_upload), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }, main = { mm ->
        Column(mm.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            busy?.let { Row(verticalAlignment = Alignment.CenterVertically) { CircularProgressIndicator(Modifier.size(24.dp)); Spacer(Modifier.width(8.dp)); Text(stringResource(R.string.dir_uploading, it)) } }
            message?.let { m -> Text(if (m.startsWith("applied:")) stringResource(R.string.dir_applied, m.removePrefix("applied:").toInt()) else m,
                color = if (m.startsWith("applied:")) MaterialTheme.colorScheme.primary else StudioColors.Amber) }
            val r = result
            if (r != null) {
                // Per-provider outcome (including errors and fallback offers)
                SectionCard {
                    r.outcomes.forEach { o ->
                        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(vertical = 2.dp)) {
                            StatusPill(o.provider.displayName, if (o.ok) StatusTone.OK else StatusTone.ERROR)
                            Spacer(Modifier.width(8.dp))
                            Text(if (o.ok) "${o.model} · ${o.durationMs} ms · ${o.usage.inputTokens ?: "?"} in / ${o.usage.outputTokens ?: "?"} out · ${formatUsd(o.usage.costUsd)}"
                                else o.error?.message ?: "error", style = MaterialTheme.typography.bodyMedium)
                        }
                    }
                    val failed = r.outcomes.filter { !it.ok }
                    if (failed.isNotEmpty() && r.fallbackCandidates.isNotEmpty()) {
                        Text(stringResource(R.string.dir_fallback, failed.joinToString { it.provider.displayName }), color = StudioColors.Amber)
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            r.fallbackCandidates.forEach { p -> OutlinedButton(onClick = { consentFor = ProviderSelection.of(setOf(p)) to listOf(p) }) { Text(stringResource(R.string.dir_try_with, p.displayName)) } }
                        }
                    }
                }
                r.report?.let { rep ->
                    SectionCard(stringResource(R.string.dir_quality)) {
                        Text(rep.quality.scores.entries.joinToString("   ") { "${it.key.uppercase()}: ${it.value}/100" }, style = MaterialTheme.typography.titleMedium)
                        if (rep.quality.disagree) Text(stringResource(R.string.dir_scores_disagree), color = StudioColors.Amber)
                        Text(stringResource(R.string.dir_confidence_note), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    rep.groups.forEach { g ->
                        val (label, tone) = when (g.kind) {
                            AgreementKind.AGREEMENT -> stringResource(R.string.dir_agreement) to StatusTone.OK
                            AgreementKind.SINGLE_PROVIDER -> stringResource(R.string.dir_single) to StatusTone.BUSY
                            AgreementKind.CONFLICT -> stringResource(R.string.dir_conflict) to StatusTone.WARN
                        }
                        SectionCard {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                StatusPill(label, tone); Spacer(Modifier.width(8.dp))
                                Text("${g.category.name.lowercase()} · ${g.priority.name.lowercase()} · ${g.providers.joinToString { it.uppercase() }}", style = MaterialTheme.typography.bodyMedium)
                            }
                            g.items.forEachIndexed { i, item ->
                                val key = "${g.id}:$i"
                                Row(verticalAlignment = Alignment.Top, modifier = Modifier.padding(top = 6.dp)) {
                                    Checkbox(chosen[key] == true, { chosen[key] = it })
                                    Column {
                                        Text("${item.provider.uppercase()} — ${item.recommendation.title}", style = MaterialTheme.typography.titleSmall)
                                        Text(item.recommendation.description, style = MaterialTheme.typography.bodyMedium)
                                        Text("self-reported confidence ${"%.2f".format(item.recommendation.confidence)}" +
                                            if (item.recommendation.actionType != ActionType.NONE) " · action: ${item.recommendation.actionType.name.lowercase()} ${item.recommendation.actionValue}" else "",
                                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    }
                                }
                            }
                        }
                    }
                    if (rep.limitations.values.any { it.isNotEmpty() }) SectionCard(stringResource(R.string.dir_limitations)) {
                        rep.limitations.forEach { (p, l) -> l.forEach { Text("${p.uppercase()}: $it", style = MaterialTheme.typography.bodyMedium) } }
                    }
                    val selected = rep.groups.flatMap { g -> g.items.mapIndexedNotNull { i, item -> item.takeIf { chosen["${g.id}:$i"] == true } } }
                    Button(onClick = { vm.apply(selected) { bg -> photo?.let { nav.background(it.id, bg) } } }, enabled = selected.isNotEmpty()) { Text(stringResource(R.string.dir_apply) + " (${selected.size})") }
                }
            }
        }
    })

    consentFor?.let { (sel, explicit) ->
        val targets = explicit ?: vm.targets(sel)
        val consent = remember(sel, explicit) { mutableStateMapOf<ProviderId, Boolean>() }
        AlertDialog(
            onDismissRequest = { consentFor = null },
            title = { Text(stringResource(R.string.dir_consent_title)) },
            text = {
                Column {
                    Text(stringResource(R.string.dir_consent_body, settings.aiUploadMaxEdge))
                    if ((estimate?.providers?.size ?: 0) > 1 || sel.providers.orEmpty().size > 1)
                        Text(stringResource(R.string.dir_estimate) + ": " + (estimate?.totalUsd?.let { formatUsd(it) } ?: stringResource(R.string.dir_estimate_unknown)), color = StudioColors.Amber)
                    targets.forEach { p ->
                        Row(verticalAlignment = Alignment.CenterVertically) { Checkbox(consent[p] == true, { consent[p] = it }, Modifier.testTag("consent_${p.wireName}")); Text("${p.displayName} (${p.vendor})") }
                    }
                }
            },
            confirmButton = {
                val agreed = consent.filterValues { it }.keys
                // Manual / collaboration: every listed provider needs consent. Automatic: at least one.
                val ok = if (explicit == null && sel == ProviderSelection.AUTOMATIC) agreed.isNotEmpty() else agreed.containsAll(targets) && agreed.isNotEmpty()
                TextButton(enabled = ok, onClick = {
                    consentFor = null
                    val go: () -> Unit = { vm.run(task, sel, explicit, agreed, notes) }
                    vm.viewModelScope.launch { val issues = vm.budgetIssues(); if (issues.isEmpty()) go() else budgetWarning = issues to go }
                }, modifier = Modifier.testTag("consent_send")) { Text(stringResource(R.string.dir_send)) }
            },
            dismissButton = { TextButton(onClick = { consentFor = null }) { Text(stringResource(R.string.action_cancel)) } },
        )
    }
    budgetWarning?.let { (issues, go) ->
        AlertDialog(onDismissRequest = { budgetWarning = null }, title = { Text(stringResource(R.string.dir_budget_title)) },
            text = { Text(stringResource(R.string.dir_budget_body, issues.joinToString())) },
            confirmButton = { TextButton(onClick = { budgetWarning = null; go() }) { Text(stringResource(R.string.action_confirm)) } },
            dismissButton = { TextButton(onClick = { budgetWarning = null }) { Text(stringResource(R.string.action_cancel)) } })
    }
}
