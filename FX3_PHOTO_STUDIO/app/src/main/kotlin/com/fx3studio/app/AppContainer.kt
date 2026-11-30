package com.fx3studio.app

import android.app.Application
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.preferencesDataStoreFile
import androidx.room.Room
import com.fx3studio.ai.CloudAiClient
import com.fx3studio.ai.PortraitAi
import com.fx3studio.app.sharing.LocalShareServer
import com.fx3studio.app.sharing.ShareUploadClient
import com.fx3studio.camera.sony.CameraRemoteControlAdapter
import com.fx3studio.camera.sony.ConnectionPolicy
import com.fx3studio.camera.sony.ImportOptions
import com.fx3studio.camera.sony.PtpImageTransferAdapter
import com.fx3studio.camera.sony.SonyFx3UsbAdapter
import com.fx3studio.camera.uvc.UvcCaptureAdapter
import com.fx3studio.data.backup.BackupManager
import com.fx3studio.data.db.StudioDatabase
import com.fx3studio.data.files.FileStore
import com.fx3studio.data.repo.AlbumRepositoryImpl
import com.fx3studio.data.repo.CustomerRepositoryImpl
import com.fx3studio.data.repo.FilterRepositoryImpl
import com.fx3studio.data.repo.LightingRepositoryImpl
import com.fx3studio.data.repo.PhotoRepositoryImpl
import com.fx3studio.data.repo.RoomImportLedger
import com.fx3studio.data.settings.DataStoreSettingsRepository
import com.fx3studio.domain.filters.FilterCatalog
import com.fx3studio.domain.filters.FilterPreset
import com.fx3studio.domain.imaging.EditDocument
import com.fx3studio.domain.imaging.EditParams
import com.fx3studio.domain.model.Photo
import com.fx3studio.domain.settings.AppSettings
import com.fx3studio.domain.settings.StorageLocation
import com.fx3studio.domain.sharing.ShareRegistry
import com.fx3studio.imaging.ExportManager
import com.fx3studio.imaging.ImageRenderer
import com.fx3studio.usb.AndroidUsbGateway
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.io.File

/** Manual dependency injection: one instance per process. */
class AppContainer(val app: Application) {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    val settingsRepository = DataStoreSettingsRepository(PreferenceDataStoreFactory.create { app.preferencesDataStoreFile("settings") })
    val settings: StateFlow<AppSettings> = settingsRepository.settings.stateIn(scope, SharingStarted.Eagerly, AppSettings())

    val db: StudioDatabase = Room.databaseBuilder(app, StudioDatabase::class.java, "studio.db").addMigrations(StudioDatabase.MIGRATION_1_2).build()

    /** Library root. Changing the location affects new imports; existing files keep their paths. */
    val fileStore = FileStore {
        if (settings.value.storageLocation == StorageLocation.APP_INTERNAL) File(app.filesDir, "library")
        else (app.getExternalFilesDir(null)?.let { File(it, "library") } ?: File(app.filesDir, "library"))
    }

    val photos = PhotoRepositoryImpl(db, fileStore, secureDeleteEnabled = { settings.value.secureDelete })
    val customers = CustomerRepositoryImpl(db, photos)
    val albums = AlbumRepositoryImpl(db)
    val filters = FilterRepositoryImpl(db)
    val lighting = LightingRepositoryImpl(db)
    val ledger = RoomImportLedger(db)
    val backup = BackupManager(db, photos)

    val customFilters: StateFlow<List<FilterPreset>> = filters.observeCustom().stateIn(scope, SharingStarted.Eagerly, emptyList())

    // Camera integration (separate adapters per connection type).
    val usbGateway = AndroidUsbGateway(app)
    val sonyUsb = SonyFx3UsbAdapter(usbGateway, scope, {
        val s = settings.value
        ConnectionPolicy(s.autoConnect, s.autoReconnect, s.enableSonyRemote)
    })
    val transfer = PtpImageTransferAdapter(sonyUsb, photos, ledger, scope, {
        val s = settings.value
        ImportOptions(s.importRaw, s.importJpeg, s.activeCustomerId, s.activeSessionId, s.autoImportNewCaptures)
    })
    val remote = CameraRemoteControlAdapter(sonyUsb, photos, scope, { settings.value.activeCustomerId to settings.value.activeSessionId })
    val uvc = UvcCaptureAdapter(app)

    val renderer = ImageRenderer()
    val exporter = ExportManager(app, renderer)
    val portraitAi = PortraitAi()
    val cloudAi = CloudAiClient({ settings.value.cloudAiEndpoint }, { settings.value.cloudAiEnabled && !settings.value.offlineMode })

    val shareRegistry = ShareRegistry()
    val shareServer = LocalShareServer(this)
    val shareUpload = ShareUploadClient({ settings.value.shareServerUrl }, { !settings.value.offlineMode })

    // ---- AI Connection Center: provider keys live on the backend; the app holds only an encrypted access token.
    val tokenStore: com.fx3studio.app.aiconnect.TokenStore = com.fx3studio.app.aiconnect.KeystoreTokenStore(app)
    val aiCloud = com.fx3studio.app.aiconnect.AiCloudService({ settings.value }, tokenStore, db.aiUsage())

    // ---- Smart Background Director
    val backgrounds = com.fx3studio.feature.background.data.BackgroundRepository(File(app.filesDir, "backgrounds"))
    val backgroundComposer = com.fx3studio.feature.background.processing.BackgroundComposer(
        com.fx3studio.feature.background.processing.MlKitPersonSegmentationEngine(portraitAi), backgrounds,
    )
    val backgroundAdvisor = com.fx3studio.app.aiconnect.CloudBackgroundAdvisor(this)

    fun lookupFilter(id: String): EditParams? = (FilterCatalog.find(id) ?: customFilters.value.firstOrNull { it.id == id })?.params

    fun effectiveParams(photo: Photo): EditParams = EditDocument.fromJson(photo.editJson).effective(::lookupFilter)

    fun start() {
        fileStore.purgeTemp()
        scope.launch {
            // Wait until the persisted settings are loaded before auto-connecting.
            val persisted = settingsRepository.settings.first()
            settings.first { it == persisted }
            sonyUsb.start()
            transfer.start()
        }
        scope.launch { runCatching { renderer.warmUp() } }
    }
}
