package com.fx3studio.camera.sony

import com.fx3studio.domain.connection.CameraConnectionState
import com.fx3studio.domain.connection.ImportEvent
import com.fx3studio.domain.connection.UsbDeviceInfo
import com.fx3studio.domain.connection.UsbInterfaceInfo
import com.fx3studio.domain.imaging.EditDocument
import com.fx3studio.domain.model.Photo
import com.fx3studio.domain.repository.ImportLedger
import com.fx3studio.domain.repository.NewPhoto
import com.fx3studio.domain.repository.PhotoQuery
import com.fx3studio.domain.repository.PhotoRepository
import com.fx3studio.domain.repository.StorageStats
import com.fx3studio.ptp.PtpFormat
import com.fx3studio.ptp.PtpTransport
import com.fx3studio.ptp.SonyProp
import com.fx3studio.ptp.sim.SimulatedPtpCamera
import com.fx3studio.usb.UsbEvent
import com.fx3studio.usb.UsbGateway
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.io.IOException
import java.nio.file.Files

/** SIMULATED-DEVICE tests of the connection state machine. Real FX3 behaviour is covered by the hardware test plan. */
@OptIn(ExperimentalCoroutinesApi::class)
class ConnectionTest {

    class FakeGateway : UsbGateway {
        val flow = MutableSharedFlow<UsbEvent>(extraBufferCapacity = 16)
        override val events: Flow<UsbEvent> = flow
        val attached = mutableListOf<UsbDeviceInfo>()
        val permitted = mutableSetOf<String>()
        var permissionRequests = 0
        var cameraFactory: () -> SimulatedPtpCamera = { SimulatedPtpCamera() }
        val cameras = mutableListOf<SimulatedPtpCamera>()
        override fun connectedDevices() = attached.toList()
        override fun hasPermission(device: UsbDeviceInfo) = device.identityKey in permitted
        override fun requestPermission(device: UsbDeviceInfo) { permissionRequests++ }
        override fun openPtp(device: UsbDeviceInfo): PtpTransport {
            if (attached.none { it.identityKey == device.identityKey }) throw IOException("not attached")
            return cameraFactory().also { cameras += it }
        }
        override fun rescan() {}
    }

    class FakeLedger : ImportLedger {
        val keys = mutableMapOf<String, Long>()
        override suspend fun isImported(key: String) = key in keys
        override suspend fun markImported(key: String, photoId: Long) { keys[key] = photoId }
    }

    /** Minimal file-backed repository implementing the parts the adapters use. */
    class FakePhotos(val dir: File) : PhotoRepository {
        val stored = mutableListOf<Photo>()
        override suspend fun importOriginal(meta: NewPhoto, writer: suspend (OutputStream) -> Unit): Photo {
            val tmp = File(dir, meta.fileName + ".part")
            try { tmp.outputStream().use { writer(it) } } catch (t: Throwable) { tmp.delete(); throw t }
            val f = File(dir, meta.fileName); tmp.renameTo(f)
            return Photo(id = stored.size + 1L, originalPath = f.path, fileName = meta.fileName, mimeType = meta.mimeType,
                capturedAt = meta.capturedAt, importedAt = 0, sizeBytes = f.length(), source = meta.source).also { stored += it }
        }
        override suspend fun importFromStream(meta: NewPhoto, input: InputStream) = importOriginal(meta) { input.copyTo(it) }
        override fun observe(query: PhotoQuery) = throw UnsupportedOperationException()
        override fun observeRecent(limit: Int) = throw UnsupportedOperationException()
        override fun observeCount() = throw UnsupportedOperationException()
        override suspend fun get(id: Long) = stored.firstOrNull { it.id == id }
        override suspend fun saveEdit(photoId: Long, doc: EditDocument) {}
        override suspend fun setEditedOutput(photoId: Long, path: String?) {}
        override suspend fun setWorkingBase(photoId: Long, path: String?) {}
        override suspend fun setFavorite(photoId: Long, favorite: Boolean) {}
        override suspend fun setRating(photoId: Long, rating: Int) {}
        override suspend fun assign(photoIds: List<Long>, customerId: Long?, sessionId: Long?) {}
        override suspend fun updateQuality(photoId: Long, score: Float, sharpness: Float, dHash: Long) {}
        override suspend fun setBurst(photoIds: List<Long>, burstId: Long?) {}
        override suspend fun updateDimensions(photoId: Long, width: Int, height: Int) {}
        override suspend fun deleteSecurely(photoIds: List<Long>) {}
        override suspend fun storageStats() = StorageStats(0, 0, 0, 0)
        override fun newDerivedFile(photoId: Long, suffix: String, ext: String) = File(dir, "$photoId$suffix.$ext")
    }

    private val fx3 = UsbDeviceInfo("/dev/bus/usb/001/002", 0x054C, 0x0D9F, "Sony", "ILME-FX3", null, listOf(UsbInterfaceInfo(0, 6, 1, 1)))

    private class Env(val scope: TestScope, val gw: FakeGateway, val adapter: SonyFx3UsbAdapter, val policy: ConnectionPolicy)

    private fun TestScope.env(policy: ConnectionPolicy = ConnectionPolicy()): Env {
        val gw = FakeGateway()
        val dispatcher = StandardTestDispatcher(testScheduler)
        val adapter = SonyFx3UsbAdapter(gw, backgroundScope, { policy }, io = dispatcher, clock = { 0L })
        adapter.start()
        runCurrent()
        return Env(this, gw, adapter, policy)
    }

    private fun Env.attach(d: UsbDeviceInfo = fx3, permitted: Boolean = true) {
        gw.attached += d
        if (permitted) gw.permitted += d.identityKey
        gw.flow.tryEmit(UsbEvent.Attached(d))
        scope.runCurrent()
    }

    private fun Env.detach(d: UsbDeviceInfo = fx3) {
        gw.attached.removeAll { it.identityKey == d.identityKey }
        gw.cameras.lastOrNull()?.unplug()
        gw.flow.tryEmit(UsbEvent.Detached(d))
        scope.runCurrent()
    }

    @Test fun autoConnectsOnAttachAndReportsRealDeviceInfo() = runTest {
        val e = env()
        assertEquals(CameraConnectionState.NoDevice, e.adapter.state.value)
        e.attach()
        val s = e.adapter.state.value as CameraConnectionState.Connected
        assertEquals("ILME-FX3", s.camera.model)
        assertTrue(s.camera.isSonyFx3)
        assertTrue(s.camera.capabilities.sonyRemoteProtocol)
        assertTrue(SonyProp.ISO in s.camera.capabilities.writableProperties)
    }

    @Test fun permissionFlowRequestsThenConnectsOnGrant() = runTest {
        val e = env()
        e.attach(permitted = false)
        assertTrue(e.adapter.state.value is CameraConnectionState.AwaitingPermission)
        assertEquals(1, e.gw.permissionRequests)
        e.gw.permitted += fx3.identityKey
        e.gw.flow.tryEmit(UsbEvent.Permission(fx3, true)); runCurrent()
        assertTrue(e.adapter.state.value is CameraConnectionState.Connected)
    }

    @Test fun permissionDeniedIsReported() = runTest {
        val e = env()
        e.attach(permitted = false)
        e.gw.flow.tryEmit(UsbEvent.Permission(fx3, false)); runCurrent()
        assertTrue(e.adapter.state.value is CameraConnectionState.PermissionDenied)
    }

    @Test fun duplicateAttachEventsDoNotOpenTwice() = runTest {
        val e = env()
        e.attach()
        e.gw.flow.tryEmit(UsbEvent.Attached(fx3)); e.gw.flow.tryEmit(UsbEvent.Permission(fx3, true)); runCurrent()
        e.adapter.connect(fx3); runCurrent()
        assertEquals(1, e.adapter.openCount)
        assertTrue(e.adapter.state.value is CameraConnectionState.Connected)
    }

    @Test fun detachThenReattachReconnectsAutomatically() = runTest {
        val e = env(ConnectionPolicy(autoConnect = false, autoReconnect = true))
        e.attach()
        // autoConnect off: only detected
        assertTrue(e.adapter.state.value is CameraConnectionState.Detected)
        e.adapter.connect(fx3); runCurrent()
        assertTrue(e.adapter.state.value is CameraConnectionState.Connected)
        e.detach()
        val d = e.adapter.state.value as CameraConnectionState.Disconnected
        assertTrue(d.autoReconnect)
        assertEquals(null, e.adapter.link)
        // Same camera re-plugged on a new device node.
        e.attach(fx3.copy(deviceName = "/dev/bus/usb/001/007"))
        assertTrue(e.adapter.state.value is CameraConnectionState.Connected)
        assertEquals(2, e.adapter.openCount)
    }

    @Test fun massStorageModeExplainsHowToSwitch() = runTest {
        val e = env()
        e.attach(fx3.copy(interfaces = listOf(UsbInterfaceInfo(0, 8, 6, 0x50))))
        val s = e.adapter.state.value as CameraConnectionState.Error
        assertTrue(s.message.contains("MTP"))
    }

    @Test fun uvcCaptureCardIsNotClaimed() = runTest {
        val e = env()
        e.attach(UsbDeviceInfo("/dev/x", 0x534D, 0x2109, "MACROSILICON", "USB Video", null, listOf(UsbInterfaceInfo(0, 0x0E, 1, 0), UsbInterfaceInfo(1, 0x0E, 2, 0))))
        assertEquals(0, e.adapter.openCount)
        assertEquals(CameraConnectionState.NoDevice, e.adapter.state.value)
    }

    @Test fun importsWithDedupeAndSurvivesDisconnectMidTransfer() = runTest {
        val e = env()
        val dir = Files.createTempDirectory("fx3").toFile()
        val repo = FakePhotos(dir); val ledger = FakeLedger()
        e.gw.cameraFactory = {
            SimulatedPtpCamera().apply {
                addFile(SimulatedPtpCamera.SimFile("DSC00001.JPG", ByteArray(300_000) { 7 }))
                addFile(SimulatedPtpCamera.SimFile("DSC00001.ARW", ByteArray(900_000) { 9 }, PtpFormat.SONY_ARW))
                addFile(SimulatedPtpCamera.SimFile("DSC00002.JPG", ByteArray(2_000_000) { 3 }))
            }
        }
        e.attach()
        val transfer = PtpImageTransferAdapter(e.adapter, repo, ledger, backgroundScope, { ImportOptions() }, io = StandardTestDispatcher(testScheduler))
        val images = transfer.listImages()
        assertEquals(3, images.size)
        assertTrue(images.first { it.info.fileName.endsWith("ARW") }.isRaw)

        // Pull the cable during the 3rd (2 MB) file.
        e.gw.cameras.last().disconnectAfterBytes = 300_000L + 900_000L + 500_000L
        val events = transfer.importImages(images).toList()
        val finished = events.last() as ImportEvent.Finished
        assertEquals(2, finished.imported); assertTrue(finished.interrupted)
        assertTrue(events.any { it is ImportEvent.Progress })
        assertFalse("partial file must be removed", File(dir, "DSC00002.JPG.part").exists())
        assertFalse(File(dir, "DSC00002.JPG").exists())
        runCurrent()
        assertTrue(e.adapter.state.value is CameraConnectionState.Error || e.adapter.state.value is CameraConnectionState.Connected)

        // Reconnect and import again: only the missing file is transferred.
        e.gw.cameras.lastOrNull()?.disconnectAfterBytes = null
        e.adapter.reconnect(); runCurrent()
        val again = transfer.importImages(transfer.listImages(), onlyNew = true).toList().last() as ImportEvent.Finished
        assertEquals(1, again.imported)
        assertEquals(3, repo.stored.size)
        assertEquals(3, ledger.keys.size)
    }

    @Test fun remoteCaptureImportsImageAndExposesOnlyWritableSettings() = runTest {
        val e = env()
        e.attach()
        val repo = FakePhotos(Files.createTempDirectory("fx3r").toFile())
        val remote = CameraRemoteControlAdapter(e.adapter, repo, backgroundScope, { null to null }, io = StandardTestDispatcher(testScheduler))
        remote.refresh()
        val st = remote.state.value
        assertTrue(st.available)
        assertTrue(st.settings.first { it.code == SonyProp.ISO }.writable)
        assertFalse(st.settings.first { it.code == SonyProp.F_NUMBER }.writable)
        assertTrue(remote.setValue(SonyProp.ISO, 800))
        assertEquals("ISO 800", remote.state.value.settings.first { it.code == SonyProp.ISO }.display)
        val shots = remote.capture()
        assertEquals(1, shots.size)
        assertEquals(150_000L, File(shots[0].originalPath).length())
    }

    @Test fun remoteUnavailableWhenSonyExtensionMissing() = runTest {
        val e = env()
        e.gw.cameraFactory = { SimulatedPtpCamera(model = "Generic PTP", sonyExtension = false) }
        e.attach()
        val s = e.adapter.state.value as CameraConnectionState.Connected
        assertFalse(s.camera.capabilities.sonyRemoteProtocol)
        assertFalse(s.camera.capabilities.remoteCapture)
        val remote = CameraRemoteControlAdapter(e.adapter, FakePhotos(Files.createTempDirectory("x").toFile()), backgroundScope, { null to null })
        assertFalse(remote.isAvailable)
    }
}
