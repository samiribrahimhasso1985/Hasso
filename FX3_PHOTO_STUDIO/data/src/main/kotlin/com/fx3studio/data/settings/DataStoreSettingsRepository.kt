package com.fx3studio.data.settings

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import com.fx3studio.domain.settings.AppLanguage
import com.fx3studio.domain.settings.AppSettings
import com.fx3studio.domain.settings.ImportPolicy
import com.fx3studio.domain.settings.SettingsRepository
import com.fx3studio.domain.settings.StorageLocation
import com.fx3studio.domain.settings.ThemeMode
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

class DataStoreSettingsRepository(private val store: DataStore<Preferences>) : SettingsRepository {
    private object K {
        val autoConnect = booleanPreferencesKey("autoConnect")
        val autoReconnect = booleanPreferencesKey("autoReconnect")
        val autoImport = booleanPreferencesKey("autoImport")
        val importRaw = booleanPreferencesKey("importRaw")
        val importJpeg = booleanPreferencesKey("importJpeg")
        val importPolicy = stringPreferencesKey("importPolicy")
        val sonyRemote = booleanPreferencesKey("sonyRemote")
        val liveView = booleanPreferencesKey("experimentalLiveView")
        val quality = intPreferencesKey("exportQuality")
        val storage = stringPreferencesKey("storage")
        val aiOnDevice = booleanPreferencesKey("aiOnDevice")
        val cloudAi = booleanPreferencesKey("cloudAi")
        val cloudEndpoint = stringPreferencesKey("cloudEndpoint")
        val offline = booleanPreferencesKey("offline")
        val language = stringPreferencesKey("language")
        val theme = stringPreferencesKey("theme")
        val shareServer = stringPreferencesKey("shareServer")
        val shareHours = intPreferencesKey("shareHours")
        val backupOriginals = booleanPreferencesKey("backupOriginals")
        val secureDelete = booleanPreferencesKey("secureDelete")
        val stripLocation = booleanPreferencesKey("stripLocation")
        val grid = booleanPreferencesKey("grid")
        val histogram = booleanPreferencesKey("histogram")
        val activeCustomer = longPreferencesKey("activeCustomer")
        val activeSession = longPreferencesKey("activeSession")
        val aiBackend = stringPreferencesKey("aiBackendUrl")
        val aiEnabled = stringPreferencesKey("aiEnabledProviders")
        val aiTasks = stringPreferencesKey("aiTaskSelections")
        val aiBudgets = stringPreferencesKey("aiBudgets")
        val aiWarn = intPreferencesKey("aiBudgetWarn")
        val aiEdge = intPreferencesKey("aiUploadMaxEdge")
        val askBg = booleanPreferencesKey("askBackground")
    }

    private fun mapOf(s: String?): Map<String, String> = s.orEmpty().split(';').mapNotNull { e -> e.split('=').takeIf { it.size == 2 && it[0].isNotBlank() }?.let { it[0] to it[1] } }.toMap()
    private fun encode(m: Map<String, *>) = m.entries.joinToString(";") { "${it.key}=${it.value}" }

    private inline fun <reified E : Enum<E>> enumOf(v: String?, d: E): E = v?.let { runCatching { enumValueOf<E>(it) }.getOrNull() } ?: d

    override val settings: Flow<AppSettings> = store.data.map { p -> read(p) }

    private fun read(p: Preferences): AppSettings {
        val d = AppSettings()
        return AppSettings(
            autoConnect = p[K.autoConnect] ?: d.autoConnect,
            autoReconnect = p[K.autoReconnect] ?: d.autoReconnect,
            autoImportNewCaptures = p[K.autoImport] ?: d.autoImportNewCaptures,
            importRaw = p[K.importRaw] ?: d.importRaw,
            importJpeg = p[K.importJpeg] ?: d.importJpeg,
            importPolicy = enumOf(p[K.importPolicy], d.importPolicy),
            enableSonyRemote = p[K.sonyRemote] ?: d.enableSonyRemote,
            enableExperimentalLiveView = p[K.liveView] ?: d.enableExperimentalLiveView,
            exportJpegQuality = (p[K.quality] ?: d.exportJpegQuality).coerceIn(50, 100),
            storageLocation = enumOf(p[K.storage], d.storageLocation),
            aiOnDeviceEnabled = p[K.aiOnDevice] ?: d.aiOnDeviceEnabled,
            cloudAiEnabled = p[K.cloudAi] ?: d.cloudAiEnabled,
            cloudAiEndpoint = p[K.cloudEndpoint] ?: d.cloudAiEndpoint,
            offlineMode = p[K.offline] ?: d.offlineMode,
            language = enumOf(p[K.language], d.language),
            theme = enumOf(p[K.theme], d.theme),
            shareServerUrl = p[K.shareServer] ?: d.shareServerUrl,
            shareLinkHours = p[K.shareHours] ?: d.shareLinkHours,
            backupIncludeOriginals = p[K.backupOriginals] ?: d.backupIncludeOriginals,
            secureDelete = p[K.secureDelete] ?: d.secureDelete,
            stripLocationOnExport = p[K.stripLocation] ?: d.stripLocationOnExport,
            gridOverlay = p[K.grid] ?: d.gridOverlay,
            showHistogram = p[K.histogram] ?: d.showHistogram,
            activeCustomerId = p[K.activeCustomer],
            activeSessionId = p[K.activeSession],
            aiBackendUrl = p[K.aiBackend] ?: d.aiBackendUrl,
            aiEnabledProviders = p[K.aiEnabled]?.split(',')?.filter { it.isNotBlank() }?.toSet() ?: d.aiEnabledProviders,
            aiTaskSelections = mapOf(p[K.aiTasks]),
            aiBudgetsUsd = mapOf(p[K.aiBudgets]).mapNotNull { (k, v) -> v.toDoubleOrNull()?.let { k to it } }.toMap(),
            aiBudgetWarnPercent = (p[K.aiWarn] ?: d.aiBudgetWarnPercent).coerceIn(10, 100),
            aiUploadMaxEdge = p[K.aiEdge] ?: d.aiUploadMaxEdge,
            askBackgroundAfterCapture = p[K.askBg] ?: d.askBackgroundAfterCapture,
        )
    }

    override suspend fun update(transform: (AppSettings) -> AppSettings) {
        store.edit { p ->
            val s = transform(read(p))
            p[K.autoConnect] = s.autoConnect; p[K.autoReconnect] = s.autoReconnect; p[K.autoImport] = s.autoImportNewCaptures
            p[K.importRaw] = s.importRaw; p[K.importJpeg] = s.importJpeg; p[K.importPolicy] = s.importPolicy.name
            p[K.sonyRemote] = s.enableSonyRemote; p[K.liveView] = s.enableExperimentalLiveView
            p[K.quality] = s.exportJpegQuality.coerceIn(50, 100); p[K.storage] = s.storageLocation.name
            p[K.aiOnDevice] = s.aiOnDeviceEnabled; p[K.cloudAi] = s.cloudAiEnabled; p[K.cloudEndpoint] = s.cloudAiEndpoint.trim()
            p[K.offline] = s.offlineMode; p[K.language] = s.language.name; p[K.theme] = s.theme.name
            p[K.shareServer] = s.shareServerUrl.trim(); p[K.shareHours] = s.shareLinkHours.coerceIn(1, 24 * 30)
            p[K.backupOriginals] = s.backupIncludeOriginals; p[K.secureDelete] = s.secureDelete; p[K.stripLocation] = s.stripLocationOnExport
            p[K.grid] = s.gridOverlay; p[K.histogram] = s.showHistogram
            if (s.activeCustomerId != null) p[K.activeCustomer] = s.activeCustomerId!! else p.remove(K.activeCustomer)
            if (s.activeSessionId != null) p[K.activeSession] = s.activeSessionId!! else p.remove(K.activeSession)
            p[K.aiBackend] = s.aiBackendUrl.trim(); p[K.aiEnabled] = s.aiEnabledProviders.joinToString(",")
            p[K.aiTasks] = encode(s.aiTaskSelections); p[K.aiBudgets] = encode(s.aiBudgetsUsd.filterValues { it > 0 })
            p[K.aiWarn] = s.aiBudgetWarnPercent.coerceIn(10, 100); p[K.aiEdge] = s.aiUploadMaxEdge.coerceIn(0, 4096); p[K.askBg] = s.askBackgroundAfterCapture
        }
    }

    suspend fun current(): AppSettings = settings.first()
}

@Suppress("unused") private val unusedEnums = listOf(AppLanguage.SYSTEM, ImportPolicy.ASK, StorageLocation.APP_EXTERNAL, ThemeMode.DARK)
