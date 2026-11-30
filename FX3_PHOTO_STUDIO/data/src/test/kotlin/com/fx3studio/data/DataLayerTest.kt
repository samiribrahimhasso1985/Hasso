package com.fx3studio.data

import android.content.Context
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.fx3studio.data.backup.BackupManager
import com.fx3studio.data.db.StudioDatabase
import com.fx3studio.data.files.FileStore
import com.fx3studio.data.repo.AlbumRepositoryImpl
import com.fx3studio.data.repo.CustomerRepositoryImpl
import com.fx3studio.data.repo.FilterRepositoryImpl
import com.fx3studio.data.repo.PhotoRepositoryImpl
import com.fx3studio.data.repo.RoomImportLedger
import com.fx3studio.data.settings.DataStoreSettingsRepository
import com.fx3studio.domain.filters.FilterCategory
import com.fx3studio.domain.filters.FilterPreset
import com.fx3studio.domain.imaging.EditDocument
import com.fx3studio.domain.imaging.EditParams
import com.fx3studio.domain.model.Customer
import com.fx3studio.domain.model.PhotoSource
import com.fx3studio.domain.model.StudioSession
import com.fx3studio.domain.repository.NewPhoto
import com.fx3studio.domain.repository.PhotoFilter
import com.fx3studio.domain.repository.PhotoQuery
import com.fx3studio.domain.settings.AppLanguage
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files

@RunWith(RobolectricTestRunner::class)
class DataLayerTest {
    private lateinit var db: StudioDatabase
    private lateinit var root: File
    private lateinit var photos: PhotoRepositoryImpl
    private lateinit var customers: CustomerRepositoryImpl

    @Before fun setUp() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(ctx, StudioDatabase::class.java).allowMainThreadQueries().build()
        root = Files.createTempDirectory("fx3data").toFile()
        photos = PhotoRepositoryImpl(db, FileStore { root })
        customers = CustomerRepositoryImpl(db, photos)
    }

    @After fun tearDown() { db.close(); root.deleteRecursively() }

    private fun jpegBytes(n: Int = 5000) = ByteArray(n) { (it % 200).toByte() }.also { it[0] = 0xFF.toByte(); it[1] = 0xD8.toByte() }

    private suspend fun import(name: String = "DSC00001.JPG", bytes: ByteArray = jpegBytes(), customer: Long? = null, session: Long? = null, at: Long = 1_700_000_000_000) =
        photos.importFromStream(NewPhoto(name, "image/jpeg", at, PhotoSource.PTP_TRANSFER, customer, session), ByteArrayInputStream(bytes))

    @Test fun importStoresReadOnlyOriginalAndNeverModifiesIt() = runTest {
        val bytes = jpegBytes()
        val p = import(bytes = bytes)
        val f = File(p.originalPath)
        assertArrayEquals(bytes, f.readBytes())
        assertFalse("original must be read-only", java.nio.file.attribute.PosixFilePermission.OWNER_WRITE in Files.getPosixFilePermissions(f.toPath()))
        photos.saveEdit(p.id, EditDocument(EditParams(exposure = 1f), "teal_orange", 0.5f))
        val edited = photos.newDerivedFile(p.id, "edit", "jpg").apply { writeBytes(byteArrayOf(1, 2, 3)) }
        photos.setEditedOutput(p.id, edited.path)
        assertArrayEquals("editing must not touch the original", bytes, f.readBytes())
        val reloaded = photos.get(p.id)!!
        assertEquals("teal_orange", EditDocument.fromJson(reloaded.editJson).filterId)
        assertEquals(edited.path, reloaded.editedPath)
    }

    @Test fun sameNameDoesNotOverwrite() = runTest {
        val a = import(bytes = jpegBytes(100)); val b = import(bytes = jpegBytes(200))
        assertTrue(a.originalPath != b.originalPath)
        assertEquals(100, File(a.originalPath).length())
    }

    @Test fun failedTransferLeavesNoFile() = runTest {
        try {
            photos.importOriginal(NewPhoto("X.JPG", "image/jpeg", 0, PhotoSource.PTP_TRANSFER)) { out -> out.write(ByteArray(1000)); throw IOException("cable") }
            fail()
        } catch (e: IOException) { /* expected */ }
        assertEquals(0, db.photos().all().size)
        assertTrue(root.walkTopDown().none { it.isFile })
    }

    @Test fun rawImportExtractsEmbeddedPreview() = runTest {
        val jpeg = jpegBytes(300)
        val buf = ByteBuffer.allocate(1024).order(ByteOrder.LITTLE_ENDIAN)
        buf.put('I'.code.toByte()).put('I'.code.toByte()).putShort(42).putInt(8)
        buf.position(8); buf.putShort(2)
        buf.putShort(0x0201).putShort(4).putInt(1).putInt(100)
        buf.putShort(0x0202).putShort(4).putInt(1).putInt(jpeg.size)
        buf.putInt(0); buf.position(100); buf.put(jpeg)
        val p = photos.importFromStream(NewPhoto("DSC00002.ARW", "image/x-sony-arw", 0, PhotoSource.PTP_TRANSFER), ByteArrayInputStream(buf.array()))
        assertTrue(p.isRaw)
        assertNotNull(p.previewPath)
        assertArrayEquals(jpeg, File(p.previewPath!!).readBytes())
        assertEquals(1, photos.observe(PhotoQuery(filter = PhotoFilter.RAW)).first().size)
    }

    @Test fun ledgerPreventsDuplicates() = runTest {
        val ledger = RoomImportLedger(db)
        assertFalse(ledger.isImported("k"))
        ledger.markImported("k", 1)
        assertTrue(ledger.isImported("k"))
    }

    @Test fun customersSessionsSearchAndSecureDelete() = runTest {
        val cid = customers.upsertCustomer(Customer(name = "Layla Hassan", phone = "0170", createdAt = 1))
        val other = customers.upsertCustomer(Customer(name = "Max Müller", createdAt = 2))
        val sid = customers.upsertSession(StudioSession(customerId = cid, title = "Portraits", date = 10))
        val p1 = import("A.JPG", customer = cid, session = sid)
        import("B.JPG", customer = other)
        val stats = customers.observeCustomers("layla").first()
        assertEquals(1, stats.size)
        assertEquals(1, stats[0].sessionCount); assertEquals(1, stats[0].photoCount)
        assertEquals(1, photos.observe(PhotoQuery(text = "Layla")).first().size)
        assertEquals("Portraits", customers.observeRecentSessions(5).first().first().first.title)

        customers.updateName(cid, "Layla H.")
        assertEquals("Layla H.", customers.getCustomer(cid)!!.name)

        customers.deleteCustomerSecurely(cid)
        assertNull(customers.getCustomer(cid))
        assertNull(photos.get(p1.id))
        assertFalse(File(p1.originalPath).exists())
        assertEquals(1, db.photos().all().size)
        assertTrue(customers.observeSessions(cid).first().isEmpty())
    }

    private suspend fun CustomerRepositoryImpl.updateName(id: Long, name: String) = upsertCustomer(getCustomer(id)!!.copy(name = name))

    @Test fun favoritesAlbumsAndFilters() = runTest {
        val p = import()
        photos.setFavorite(p.id, true)
        assertEquals(1, photos.observe(PhotoQuery(filter = PhotoFilter.FAVORITES)).first().size)
        val albums = AlbumRepositoryImpl(db)
        val aid = albums.create("Wedding")
        albums.addPhotos(aid, listOf(p.id, p.id))
        assertEquals(1, photos.observe(PhotoQuery(albumId = aid)).first().size)
        val filters = FilterRepositoryImpl(db)
        filters.saveCustom(FilterPreset("custom_1", "My look", FilterCategory.CUSTOM, EditParams(contrast = 0.3f)))
        filters.setFavorite("teal_orange", true)
        assertEquals(0.3f, filters.observeCustom().first().single().params.contrast)
        assertEquals(setOf("teal_orange"), filters.observeFavorites().first())
        assertNotNull(filters.findAny("teal_orange")); assertNotNull(filters.findAny("custom_1"))
    }

    @Test fun backupAndRestoreRoundTrip() = runTest {
        val cid = customers.upsertCustomer(Customer(name = "Sara", createdAt = 1))
        val sid = customers.upsertSession(StudioSession(customerId = cid, title = "Family", date = 5))
        val p = import(bytes = jpegBytes(777), customer = cid, session = sid)
        photos.setFavorite(p.id, true)
        photos.saveEdit(p.id, EditDocument(EditParams(exposure = 0.5f)))
        val out = ByteArrayOutputStream()
        val r = BackupManager(db, photos).backup(out, includeOriginals = true)
        assertEquals(1, r.photos)

        // Restore into a fresh library.
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val db2 = Room.inMemoryDatabaseBuilder(ctx, StudioDatabase::class.java).allowMainThreadQueries().build()
        val root2 = Files.createTempDirectory("fx3restore").toFile()
        val photos2 = PhotoRepositoryImpl(db2, FileStore { root2 })
        val restored = BackupManager(db2, photos2).restore(ByteArrayInputStream(out.toByteArray()))
        assertEquals(1, restored.photos); assertEquals(1, restored.customers)
        val rp = db2.photos().all().single().toDomain()
        assertTrue(rp.favorite)
        assertEquals(0.5f, EditDocument.fromJson(rp.editJson).params.exposure)
        assertEquals(777, File(rp.originalPath).length())
        assertNotNull(rp.customerId); assertNotNull(rp.sessionId)
        db2.close(); root2.deleteRecursively()
    }

    @Test fun storageStatsAndSecureDeleteOverwrites() = runTest {
        val p = import(bytes = jpegBytes(4096))
        assertEquals(4096L, photos.storageStats().originalsBytes)
        val f = File(p.originalPath)
        assertTrue(FileStore.secureDelete(File(root, "nope")))
        photos.deleteSecurely(listOf(p.id))
        assertFalse(f.exists())
        assertEquals(0, photos.storageStats().photoCount)
    }

    @Test fun settingsPersist() = runTest {
        val file = File(root, "settings.preferences_pb")
        val store = PreferenceDataStoreFactory.create(scope = backgroundScope) { file }
        val repo = DataStoreSettingsRepository(store)
        assertTrue(repo.settings.first().autoConnect)
        repo.update { it.copy(autoConnect = false, language = AppLanguage.ARABIC, exportJpegQuality = 300, activeCustomerId = 9) }
        val s = repo.settings.first()
        assertFalse(s.autoConnect); assertEquals(AppLanguage.ARABIC, s.language); assertEquals(100, s.exportJpegQuality); assertEquals(9L, s.activeCustomerId)
    }
}
