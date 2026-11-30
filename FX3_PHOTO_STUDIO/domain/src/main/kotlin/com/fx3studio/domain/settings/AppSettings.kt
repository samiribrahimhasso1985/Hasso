package com.fx3studio.domain.settings

import kotlinx.coroutines.flow.Flow

enum class AppLanguage(val tag: String) { SYSTEM(""), ENGLISH("en"), GERMAN("de"), ARABIC("ar") }
enum class ThemeMode { DARK, SYSTEM, LIGHT }
enum class StorageLocation { APP_EXTERNAL, APP_INTERNAL }
enum class ImportPolicy { ASK, NEW_ONLY, ALL }

data class AppSettings(
    val autoConnect: Boolean = true,
    val autoReconnect: Boolean = true,
    val autoImportNewCaptures: Boolean = true,
    val importRaw: Boolean = true,
    val importJpeg: Boolean = true,
    val importPolicy: ImportPolicy = ImportPolicy.NEW_ONLY,
    val enableSonyRemote: Boolean = true,
    val enableExperimentalLiveView: Boolean = false,
    val exportJpegQuality: Int = 95,
    val storageLocation: StorageLocation = StorageLocation.APP_EXTERNAL,
    val aiOnDeviceEnabled: Boolean = true,
    val cloudAiEnabled: Boolean = false,
    val cloudAiEndpoint: String = "",
    val offlineMode: Boolean = true,
    val language: AppLanguage = AppLanguage.SYSTEM,
    val theme: ThemeMode = ThemeMode.DARK,
    val shareServerUrl: String = "",
    val shareLinkHours: Int = 24,
    val backupIncludeOriginals: Boolean = true,
    val secureDelete: Boolean = true,
    val stripLocationOnExport: Boolean = true,
    val gridOverlay: Boolean = true,
    val showHistogram: Boolean = true,
    val activeCustomerId: Long? = null,
    val activeSessionId: Long? = null,
)

interface SettingsRepository {
    val settings: Flow<AppSettings>
    suspend fun update(transform: (AppSettings) -> AppSettings)
}
