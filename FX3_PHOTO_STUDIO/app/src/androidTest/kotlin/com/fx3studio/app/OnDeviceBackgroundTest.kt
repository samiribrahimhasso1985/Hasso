package com.fx3studio.app

import android.graphics.Color
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.fx3studio.app.ui.background.saveComposite
import com.fx3studio.domain.background.CompositeParams
import com.fx3studio.domain.model.PhotoSource
import com.fx3studio.domain.repository.NewPhoto
import com.fx3studio.imaging.BitmapIO
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.security.MessageDigest

/**
 * Runs on a device/emulator with the REAL ML Kit selfie segmentation model, the real compositor, the real Room
 * database and file store. Test image: NASA portrait of Eileen Collins (public domain, shipped with scikit-image).
 */
@RunWith(AndroidJUnit4::class)
class OnDeviceBackgroundTest {
    private val ctx = InstrumentationRegistry.getInstrumentation().targetContext
    private val c get() = (ctx.applicationContext as FX3App).container
    private fun sha(f: File) = MessageDigest.getInstance("SHA-256").digest(f.readBytes())

    @Test fun appStartsAndMainActivityLaunches() {
        ActivityScenario.launch(MainActivity::class.java).use { s -> s.onActivity { a -> assertTrue(!a.isFinishing) } }
    }

    @Test fun realSegmentationReplacesBackgroundAndPreservesOriginal() = runBlocking {
        val asset = InstrumentationRegistry.getInstrumentation().context.assets.open("portrait_nasa_public_domain.png")
        val photo = asset.use { c.photos.importFromStream(NewPhoto("astronaut.png", "image/png", System.currentTimeMillis(), PhotoSource.IMPORT), it) }
        val original = File(photo.originalPath)
        val before = sha(original)

        val mask = c.backgroundComposer.let { comp ->
            val bmp = BitmapIO.decode(photo.editSourcePath, 1024)!!
            com.fx3studio.feature.background.processing.MlKitPersonSegmentationEngine(c.portraitAi).segment(bmp)
        }
        val coverage = mask.coverage()
        android.util.Log.i("FX3Test", "ML Kit person coverage = $coverage")
        assertTrue("person should cover a plausible part of the portrait (was $coverage)", coverage in 0.2f..0.9f)
        // Face area (top centre) is person, top-left flag corner is background.
        assertTrue(mask[256, 130] > 0.5f)
        assertTrue(mask[10, 10] < 0.5f)

        val bg = c.backgrounds.find("studio_white")!!
        val result = c.backgroundComposer.compose(photo.editSourcePath, bg, CompositeParams(), 1024)
        val cornerBefore = result.before.getPixel(10, 10); val cornerAfter = result.after.getPixel(10, 10)
        assertNotEquals(cornerBefore, cornerAfter)
        assertTrue("background now near-white", Color.red(cornerAfter) > 200 && Color.green(cornerAfter) > 200 && Color.blue(cornerAfter) > 200)
        assertTrue("face kept", Color.red(result.after.getPixel(256, 140)) > 120)

        val newId = saveComposite(c, photo, result.after, bg)
        val saved = c.photos.get(newId)!!
        assertEquals(PhotoSource.BACKGROUND_COMPOSITE, saved.source)
        assertNotEquals(photo.originalPath, saved.originalPath)
        assertArrayEquals("original file must be byte-identical", before, sha(original))
        val outFile = File(ctx.getExternalFilesDir(null), "test_composite.jpg")
        File(saved.originalPath).copyTo(outFile, overwrite = true)
    }
}
