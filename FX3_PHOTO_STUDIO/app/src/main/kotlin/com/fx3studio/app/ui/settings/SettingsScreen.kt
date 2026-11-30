package com.fx3studio.app.ui.settings

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.fx3studio.app.AppContainer
import com.fx3studio.app.R
import com.fx3studio.app.ui.components.ChipRow
import com.fx3studio.app.ui.components.LabeledSlider
import com.fx3studio.app.ui.components.ScreenTitle
import com.fx3studio.app.ui.components.SectionCard
import com.fx3studio.domain.settings.AppLanguage
import com.fx3studio.domain.settings.AppSettings
import com.fx3studio.domain.settings.StorageLocation
import com.fx3studio.domain.settings.ThemeMode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

@Composable
fun SettingsScreen(c: AppContainer) {
    val s by c.settings.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    var message by remember { mutableStateOf<String?>(null) }
    fun update(t: (AppSettings) -> AppSettings) { scope.launch { c.settingsRepository.update(t) } }

    val backupLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { uri ->
        uri ?: return@rememberLauncherForActivityResult
        scope.launch {
            message = c.app.getString(R.string.loading)
            message = runCatching { withContext(Dispatchers.IO) { c.app.contentResolver.openOutputStream(uri)!!.use { c.backup.backup(it, s.backupIncludeOriginals) } } }
                .fold({ "✓ ${it.photos} / ${it.customers} / ${it.sessions}" }, { it.message })
        }
    }
    val restoreLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri ?: return@rememberLauncherForActivityResult
        scope.launch {
            message = c.app.getString(R.string.loading)
            message = runCatching { withContext(Dispatchers.IO) { c.app.contentResolver.openInputStream(uri)!!.use { c.backup.restore(it) } } }
                .fold({ "✓ ${it.photos} / ${it.customers} / ${it.sessions}" }, { it.message })
        }
    }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(24.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        ScreenTitle(stringResource(R.string.nav_settings))
        Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                SectionCard(stringResource(R.string.set_usb)) {
                    Toggle(stringResource(R.string.set_auto_connect), s.autoConnect) { v -> update { it.copy(autoConnect = v) } }
                    Toggle(stringResource(R.string.set_auto_reconnect), s.autoReconnect) { v -> update { it.copy(autoReconnect = v) } }
                    Toggle(stringResource(R.string.set_sony_remote), s.enableSonyRemote) { v -> update { it.copy(enableSonyRemote = v) } }
                    Toggle(stringResource(R.string.set_liveview), s.enableExperimentalLiveView) { v -> update { it.copy(enableExperimentalLiveView = v) } }
                }
                SectionCard(stringResource(R.string.set_import)) {
                    Toggle(stringResource(R.string.set_auto_import), s.autoImportNewCaptures) { v -> update { it.copy(autoImportNewCaptures = v) } }
                    Toggle(stringResource(R.string.set_import_raw), s.importRaw) { v -> update { it.copy(importRaw = v) } }
                    Toggle(stringResource(R.string.set_import_jpeg), s.importJpeg) { v -> update { it.copy(importJpeg = v) } }
                    Toggle(stringResource(R.string.set_ask_background), s.askBackgroundAfterCapture) { v -> update { it.copy(askBackgroundAfterCapture = v) } }
                }
                SectionCard(stringResource(R.string.set_export)) {
                    var q by remember(s.exportJpegQuality) { mutableStateOf(s.exportJpegQuality.toFloat()) }
                    LabeledSlider(stringResource(R.string.set_quality), q, 60f..100f, { q = it }, { update { it.copy(exportJpegQuality = q.roundToInt()) } }, format = { "${it.roundToInt()}" })
                    Toggle(stringResource(R.string.set_strip_gps), s.stripLocationOnExport) { v -> update { it.copy(stripLocationOnExport = v) } }
                }
                SectionCard(stringResource(R.string.set_storage)) {
                    ChipRow(listOf(stringResource(R.string.set_storage_external) to (s.storageLocation == StorageLocation.APP_EXTERNAL),
                        stringResource(R.string.set_storage_internal) to (s.storageLocation == StorageLocation.APP_INTERNAL)),
                        { i -> update { it.copy(storageLocation = if (i == 0) StorageLocation.APP_EXTERNAL else StorageLocation.APP_INTERNAL) } })
                    Text(c.fileStore.root.absolutePath, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 6.dp))
                }
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                SectionCard(stringResource(R.string.set_language)) {
                    ChipRow(listOf(stringResource(R.string.set_lang_system) to (s.language == AppLanguage.SYSTEM), "English" to (s.language == AppLanguage.ENGLISH),
                        "Deutsch" to (s.language == AppLanguage.GERMAN), "العربية" to (s.language == AppLanguage.ARABIC)),
                        { i -> update { it.copy(language = AppLanguage.entries[i]) } })
                }
                SectionCard(stringResource(R.string.set_theme)) {
                    ChipRow(listOf(stringResource(R.string.set_theme_dark) to (s.theme == ThemeMode.DARK), stringResource(R.string.set_theme_system) to (s.theme == ThemeMode.SYSTEM),
                        stringResource(R.string.set_theme_light) to (s.theme == ThemeMode.LIGHT)), { i -> update { it.copy(theme = ThemeMode.entries[i]) } })
                }
                SectionCard(stringResource(R.string.set_ai)) {
                    Toggle(stringResource(R.string.set_ai_ondevice), s.aiOnDeviceEnabled) { v -> update { it.copy(aiOnDeviceEnabled = v) } }
                    Toggle(stringResource(R.string.set_offline), s.offlineMode) { v -> update { it.copy(offlineMode = v) } }
                    Toggle(stringResource(R.string.set_cloud_ai), s.cloudAiEnabled && !s.offlineMode, enabled = !s.offlineMode) { v -> update { it.copy(cloudAiEnabled = v) } }
                    UrlField(stringResource(R.string.set_cloud_endpoint), s.cloudAiEndpoint) { v -> update { it.copy(cloudAiEndpoint = v) } }
                    UrlField(stringResource(R.string.set_share_server), s.shareServerUrl) { v -> update { it.copy(shareServerUrl = v) } }
                }
                SectionCard(stringResource(R.string.set_backup)) {
                    Toggle(stringResource(R.string.set_backup_originals), s.backupIncludeOriginals) { v -> update { it.copy(backupIncludeOriginals = v) } }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = { backupLauncher.launch("fx3studio_backup_" + SimpleDateFormat("yyyyMMdd_HHmm", Locale.US).format(Date()) + ".zip") }) { Text(stringResource(R.string.action_backup)) }
                        OutlinedButton(onClick = { restoreLauncher.launch(arrayOf("application/zip", "application/octet-stream")) }) { Text(stringResource(R.string.action_restore)) }
                    }
                    message?.let { Text(it, color = MaterialTheme.colorScheme.primary) }
                }
                SectionCard(stringResource(R.string.set_privacy)) {
                    Toggle(stringResource(R.string.set_secure_delete), s.secureDelete) { v -> update { it.copy(secureDelete = v) } }
                }
                SectionCard(stringResource(R.string.set_about)) {
                    Text(stringResource(R.string.set_about_body), style = MaterialTheme.typography.bodyMedium)
                    Text("GPU: " + (if (c.renderer.gpuAvailable) "OpenGL ES 3.0" else "CPU fallback"), color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
    }
}

@Composable
private fun Toggle(label: String, value: Boolean, enabled: Boolean = true, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f)); Switch(value, onChange, enabled = enabled)
    }
}

@Composable
private fun UrlField(label: String, value: String, onSave: (String) -> Unit) {
    var text by remember(value) { mutableStateOf(value) }
    val valid = text.isBlank() || text.startsWith("https://")
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(vertical = 4.dp)) {
        OutlinedTextField(text, { text = it }, label = { Text(label) }, singleLine = true, isError = !valid, modifier = Modifier.weight(1f).widthIn(min = 200.dp))
        OutlinedButton(onClick = { onSave(text.trim()) }, enabled = valid && text != value, modifier = Modifier.padding(start = 8.dp)) { Text(stringResource(R.string.action_save)) }
    }
}
