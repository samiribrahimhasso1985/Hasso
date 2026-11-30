package com.fx3studio.app.ui.aiconnect

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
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
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.fx3studio.aicore.ProviderId
import com.fx3studio.aicore.api.ProviderInfo
import com.fx3studio.aicore.api.TestResult
import com.fx3studio.app.AppContainer
import com.fx3studio.app.R
import com.fx3studio.app.aiconnect.BudgetStatus
import com.fx3studio.app.ui.components.AdaptivePanes
import com.fx3studio.app.ui.components.LabeledSlider
import com.fx3studio.app.ui.components.ScreenTitle
import com.fx3studio.app.ui.components.SectionCard
import com.fx3studio.app.ui.components.StatusPill
import com.fx3studio.app.ui.components.StatusTone
import com.fx3studio.app.ui.theme.StudioColors
import kotlinx.coroutines.launch
import java.text.DateFormat
import java.util.Date
import kotlin.math.roundToInt

fun formatUsd(v: Double?): String = if (v == null) "—" else if (v < 0.01) "$%.4f".format(v) else "$%.2f".format(v)

@Composable
fun AiConnectionCenterScreen(c: AppContainer) {
    val scope = rememberCoroutineScope()
    val s by c.settings.collectAsStateWithLifecycle()
    var url by remember(s.aiBackendUrl) { mutableStateOf(s.aiBackendUrl) }
    var token by remember { mutableStateOf("") }
    var hasToken by remember { mutableStateOf(c.tokenStore.hasToken) }
    var providers by remember { mutableStateOf<List<ProviderInfo>?>(null) }
    var backendError by remember { mutableStateOf<String?>(null) }
    val tests = remember { mutableStateMapOf<ProviderId, TestResult?>() }
    val testing = remember { mutableStateMapOf<ProviderId, Boolean>() }
    val (from, to) = remember { c.aiCloud.monthRange() }
    val summary by remember { c.db.aiUsage().observeSummary(from, to) }.collectAsStateWithLifecycle(emptyList())
    val recent by remember { c.db.aiUsage().observeSince(from) }.collectAsStateWithLifecycle(emptyList())
    var budgets by remember { mutableStateOf<List<BudgetStatus>>(emptyList()) }
    fun refresh() = scope.launch {
        backendError = null
        runCatching { c.aiCloud.providers() }.onSuccess { providers = it }.onFailure { providers = null; backendError = it.message }
    }
    LaunchedEffect(Unit) { if (c.aiCloud.isConfigured && !s.offlineMode) refresh() }
    LaunchedEffect(recent.size, s.aiBudgetsUsd) { budgets = runCatching { c.aiCloud.budgets() }.getOrDefault(emptyList()) }

    AdaptivePanes(Modifier.fillMaxSize().padding(24.dp), 440.dp, paneStart = false, main = { mm ->
        Column(mm.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            ScreenTitle(stringResource(R.string.aic_title))
            SectionCard(stringResource(R.string.aic_backend)) {
                Text(stringResource(R.string.aic_backend_desc), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Spacer(Modifier.height(8.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    OutlinedTextField(url, { url = it }, label = { Text(stringResource(R.string.aic_url)) }, singleLine = true, isError = url.isNotBlank() && !url.startsWith("https://"),
                        modifier = Modifier.weight(1f).testTag("aic_url"), keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri))
                    Spacer(Modifier.width(8.dp))
                    OutlinedButton(onClick = { scope.launch { c.settingsRepository.update { it.copy(aiBackendUrl = url.trim()) } } },
                        enabled = (url.isBlank() || url.startsWith("https://")) && url != s.aiBackendUrl) { Text(stringResource(R.string.action_save)) }
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    OutlinedTextField(token, { token = it }, label = { Text(stringResource(R.string.aic_token)) }, singleLine = true,
                        visualTransformation = PasswordVisualTransformation(), modifier = Modifier.weight(1f))
                    Spacer(Modifier.width(8.dp))
                    OutlinedButton(onClick = { c.tokenStore.write(token); token = ""; hasToken = true }, enabled = token.trim().length >= 24) { Text(stringResource(R.string.action_save)) }
                }
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    StatusPill(stringResource(if (hasToken) R.string.aic_token_saved else R.string.aic_token_missing), if (hasToken) StatusTone.OK else StatusTone.WARN)
                    if (hasToken) OutlinedButton(onClick = { c.tokenStore.clear(); hasToken = false; providers = null }) { Text(stringResource(R.string.aic_remove_token)) }
                    Button(onClick = { refresh() }, enabled = !s.offlineMode) { Text(stringResource(R.string.aic_refresh)) }
                }
                if (s.offlineMode) Text(stringResource(R.string.aic_local_only), color = StudioColors.Amber)
                backendError?.let { Text(it, color = StudioColors.Amber) }
            }
            // ---- Provider cards
            ProviderId.entries.forEach { id ->
                val info = providers?.firstOrNull { it.id == id }
                val enabled = id.wireName in s.aiEnabledProviders
                val last by remember(id) { c.db.aiUsage().observeLastSuccess(id.wireName) }.collectAsStateWithLifecycle(null)
                val rows = summary.filter { it.provider == id.wireName }
                SectionCard(id.displayName + " · " + id.vendor, Modifier.testTag("card_${id.wireName}")) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        val test = tests[id]
                        val (label, tone) = when {
                            s.offlineMode -> stringResource(R.string.aic_local_only) to StatusTone.IDLE
                            !enabled -> stringResource(R.string.aic_disabled) to StatusTone.IDLE
                            info == null -> stringResource(R.string.aic_unknown) to StatusTone.IDLE
                            !info.configured -> stringResource(R.string.aic_key_missing) to StatusTone.WARN
                            test?.ok == true -> stringResource(R.string.aic_connected) + " · ${test.durationMs} ms" to StatusTone.OK
                            test != null -> (test.error?.message ?: "error") to StatusTone.ERROR
                            else -> stringResource(R.string.aic_key_configured) to StatusTone.BUSY
                        }
                        StatusPill(label, tone, Modifier.weight(1f, fill = false))
                        Spacer(Modifier.weight(1f))
                        Text(stringResource(R.string.aic_enabled)); Spacer(Modifier.width(6.dp))
                        Switch(enabled, { on -> scope.launch { c.settingsRepository.update { st -> st.copy(aiEnabledProviders = if (on) st.aiEnabledProviders + id.wireName else st.aiEnabledProviders - id.wireName) } } })
                    }
                    Spacer(Modifier.height(6.dp))
                    Text("${stringResource(R.string.aic_model)}: ${info?.model ?: "—"}" + (info?.imageModel?.let { "  ·  image: $it" } ?: ""))
                    Text(if (info?.pricingConfigured == true) "Pricing configured" else "Pricing not configured → cost shown as unknown", color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text("${stringResource(R.string.aic_last_success)}: " + (last?.let { DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(it)) } ?: stringResource(R.string.aic_never)))
                    val req = rows.sumOf { it.requests }; val unknown = rows.sumOf { it.unknownCostRequests }
                    Text("${stringResource(R.string.aic_usage_month)}: $req ${stringResource(R.string.aic_requests)} · ${rows.sumOf { it.inputTokens }} in / ${rows.sumOf { it.outputTokens }} out · " +
                        formatUsd(rows.sumOf { it.knownCostUsd }) + if (unknown > 0) " (+$unknown ${stringResource(R.string.aic_cost_unknown)})" else "")
                    Spacer(Modifier.height(6.dp))
                    OutlinedButton(onClick = {
                        testing[id] = true
                        scope.launch {
                            tests[id] = runCatching { c.aiCloud.test(id) }.getOrElse { e -> TestResult(id, false, info?.model ?: "", 0, com.fx3studio.aicore.Usage(), com.fx3studio.aicore.AiError(com.fx3studio.aicore.AiErrorKind.NETWORK, e.message ?: "error")) }
                            testing[id] = false
                        }
                    }, enabled = enabled && !s.offlineMode && c.aiCloud.isConfigured && testing[id] != true, modifier = Modifier.testTag("test_${id.wireName}")) { Text(stringResource(R.string.aic_test)) }
                }
            }
        }
    }, pane = { pm ->
        Column(pm.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            SectionCard(stringResource(R.string.aic_privacy)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(stringResource(R.string.aic_local_only), Modifier.weight(1f)); Switch(s.offlineMode, { v -> scope.launch { c.settingsRepository.update { it.copy(offlineMode = v) } } })
                }
                var edge by remember(s.aiUploadMaxEdge) { mutableStateOf(s.aiUploadMaxEdge.toFloat()) }
                LabeledSlider(stringResource(R.string.aic_upload_edge), edge, 512f..4096f, { edge = it },
                    { scope.launch { c.settingsRepository.update { it.copy(aiUploadMaxEdge = (edge / 64).roundToInt() * 64) } } }, format = { "${it.roundToInt()} px" })
                Text(stringResource(R.string.aic_no_auto_upload), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            SectionCard(stringResource(R.string.aic_budgets)) {
                (listOf("total") + ProviderId.entries.map { it.wireName }).forEach { scope_ ->
                    var text by remember(s.aiBudgetsUsd[scope_]) { mutableStateOf(s.aiBudgetsUsd[scope_]?.toString() ?: "") }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(if (scope_ == "total") stringResource(R.string.aic_budget_total) else ProviderId.fromWire(scope_)!!.displayName, Modifier.width(110.dp))
                        OutlinedTextField(text, { text = it }, singleLine = true, modifier = Modifier.weight(1f), keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal))
                        OutlinedButton(onClick = {
                            val v = text.toDoubleOrNull()
                            scope.launch { c.settingsRepository.update { st -> st.copy(aiBudgetsUsd = if (v == null || v <= 0) st.aiBudgetsUsd - scope_ else st.aiBudgetsUsd + (scope_ to v)) } }
                        }, modifier = Modifier.padding(start = 6.dp)) { Text(stringResource(R.string.action_save)) }
                    }
                }
                var warn by remember(s.aiBudgetWarnPercent) { mutableStateOf(s.aiBudgetWarnPercent.toFloat()) }
                LabeledSlider(stringResource(R.string.aic_warn_at), warn, 10f..100f, { warn = it }, { scope.launch { c.settingsRepository.update { it.copy(aiBudgetWarnPercent = warn.roundToInt()) } } }, format = { "${it.roundToInt()} %" })
                budgets.forEach { b ->
                    Text("${b.scope}: ${formatUsd(b.spentKnownUsd)} / ${formatUsd(b.budgetUsd)}", color = when { b.exceeded -> StudioColors.Red; b.warning -> StudioColors.Amber; else -> MaterialTheme.colorScheme.onSurface })
                    LinearProgressIndicator(progress = { b.fraction.toFloat().coerceIn(0f, 1f) }, modifier = Modifier.fillMaxWidth())
                    if (b.exceeded) Text(stringResource(R.string.aic_budget_exceeded), color = StudioColors.Red) else if (b.warning) Text(stringResource(R.string.aic_budget_warning), color = StudioColors.Amber)
                }
            }
            SectionCard(stringResource(R.string.aic_usage_title)) {
                Text(stringResource(R.string.aic_usage_note), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                summary.forEach { r ->
                    HorizontalDivider(Modifier.padding(vertical = 6.dp))
                    Text("${ProviderId.fromWire(r.provider)?.displayName ?: r.provider} · ${r.model}", style = MaterialTheme.typography.titleSmall)
                    Text("${r.requests} ${stringResource(R.string.aic_requests)} · ${r.errors} errors · ${r.inputTokens} in / ${r.outputTokens} out · avg ${r.avgDurationMs.roundToInt()} ms")
                    Text(formatUsd(r.knownCostUsd) + if (r.unknownCostRequests > 0) " + ${r.unknownCostRequests} × ${stringResource(R.string.aic_cost_unknown)}" else "")
                }
                if (recent.isNotEmpty()) {
                    HorizontalDivider(Modifier.padding(vertical = 6.dp))
                    recent.take(15).forEach { u ->
                        Text("${DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(u.timestamp))} · ${u.provider} · ${u.task} · ${if (u.ok) "ok" else u.error} · ${u.durationMs} ms · ${formatUsd(u.costUsd)}",
                            style = MaterialTheme.typography.bodySmall, color = if (u.ok) MaterialTheme.colorScheme.onSurface else StudioColors.Amber)
                    }
                }
            }
        }
    })
}
