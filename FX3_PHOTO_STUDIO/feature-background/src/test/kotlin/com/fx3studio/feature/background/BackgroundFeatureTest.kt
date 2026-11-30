package com.fx3studio.feature.background

import android.graphics.Bitmap
import com.fx3studio.domain.background.BackgroundCategory
import com.fx3studio.domain.background.CompositeParams
import com.fx3studio.domain.portrait.Mask
import com.fx3studio.feature.background.data.BackgroundCatalog
import com.fx3studio.feature.background.data.BackgroundRepository
import com.fx3studio.feature.background.domain.BackgroundDirector
import com.fx3studio.feature.background.domain.BackgroundOutcome
import com.fx3studio.feature.background.domain.BackgroundSource
import com.fx3studio.feature.background.domain.BackgroundStep
import com.fx3studio.feature.background.processing.BackgroundComposer
import com.fx3studio.feature.background.processing.LightingMatcher
import com.fx3studio.feature.background.processing.PersonSegmentationEngine
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import java.security.MessageDigest

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35])
class BackgroundFeatureTest {
    private val opt = BackgroundCatalog.defaultBackgrounds.first { it.id == "studio_grey" }

    @Test fun noPathKeepsOriginalAndChoicesAreNotReachableBeforeYes() {
        val d = BackgroundDirector()
        assertEquals(BackgroundStep.ASK, d.state.value.step)
        assertFalse("selection must be impossible before accepting", d.select(opt))
        assertEquals(BackgroundStep.ASK, d.state.value.step)
        d.keepOriginal()
        assertEquals(BackgroundStep.COMPLETED, d.state.value.step)
        assertEquals(BackgroundOutcome.KeptOriginal, d.state.value.outcome)
    }

    @Test fun yesPathSelectPreviewRejectApprove() {
        val d = BackgroundDirector()
        d.accept(); assertEquals(BackgroundStep.CHOOSE, d.state.value.step)
        d.approved(5); assertEquals("cannot approve without a preview", BackgroundStep.CHOOSE, d.state.value.step)
        assertTrue(d.select(opt)); assertEquals(BackgroundStep.PREVIEW, d.state.value.step)
        d.reject(); assertEquals(BackgroundStep.CHOOSE, d.state.value.step)
        d.select(opt); d.approved(42)
        assertEquals(BackgroundOutcome.Saved(42, opt), d.state.value.outcome)
        d.keepOriginal(); assertEquals("completed state is final", BackgroundOutcome.Saved(42, opt), d.state.value.outcome)
    }

    @Test fun catalogHasAllTwelveCategoriesWithLocalisedNames() {
        assertEquals(12, BackgroundCatalog.categories.size)
        assertEquals("أبيض احترافي", BackgroundCatalog.defaultBackgrounds.first { it.id == "studio_white" }.names["ar"])
        assertEquals("مولّدة بالذكاء الاصطناعي", BackgroundCatalog.categoryLabel(BackgroundCategory.AI_GENERATED, "ar"))
    }

    /** Writes a synthetic portrait JPEG: warm "person" block on a green wall. */
    private fun photo(dir: File): File {
        val w = 240; val h = 180
        val px = IntArray(w * h) { i -> val x = i % w; val y = i / w; if (x in 90..150 && y in 40..175) 0xFFD08060.toInt() else 0xFF30A050.toInt() }
        val f = File(dir, "portrait.jpg")
        f.outputStream().use { Bitmap.createBitmap(px, w, h, Bitmap.Config.ARGB_8888).compress(Bitmap.CompressFormat.JPEG, 95, it) }
        return f
    }

    private val fakeSegmentation = PersonSegmentationEngine { b ->
        Mask(b.width, b.height, FloatArray(b.width * b.height) { i -> val x = i % b.width; val y = i / b.width; if (x in 90..150 && y in 40..175) 1f else 0f })
    }

    private fun sha(f: File) = MessageDigest.getInstance("SHA-256").digest(f.readBytes())

    @Test fun realCompositeReplacesBackgroundAndPreservesOriginalFile() = runTest {
        val dir = Files.createTempDirectory("bg").toFile()
        val src = photo(dir)
        val before = sha(src)
        val repo = BackgroundRepository(File(dir, "backgrounds"))
        val composer = BackgroundComposer(fakeSegmentation, repo)
        val res = composer.compose(src.path, repo.find("luxury_gold")!!, CompositeParams(), 1000)
        assertEquals(240, res.after.width)
        val corner = res.after.getPixel(5, 5); val subject = res.after.getPixel(120, 100); val origCorner = res.before.getPixel(5, 5)
        assertNotEquals("background replaced", origCorner, corner)
        assertTrue("old green wall gone", ((corner shr 8) and 0xFF) < 150 || ((corner shr 16) and 0xFF) > 60)
        assertTrue("subject kept warm", ((subject shr 16) and 0xFF) > 150)
        assertArrayEquals("original file untouched", before, sha(src))
        dir.deleteRecursively()
    }

    @Test fun lightingMatcherPlacesShadowAwayFromLight() {
        val w = 40; val h = 40
        val px = IntArray(w * h) { i -> val x = i % w; if (x < 20) 0xFFE0E0E0.toInt() else 0xFF404040.toInt() } // lit from the left
        val mask = Mask(w, h, FloatArray(w * h) { i -> if (i % w in 5..34) 1f else 0f })
        assertTrue(LightingMatcher.suggest(px, w, h, mask).shadowDirection > 0f)
    }

    @Test fun importedAndGeneratedBackgroundsArePersisted() = runTest {
        val dir = Files.createTempDirectory("bgrepo").toFile()
        val repo = BackgroundRepository(dir)
        val png = ByteArrayOutputStream().also { Bitmap.createBitmap(IntArray(64 * 48) { 0xFF336699.toInt() }, 64, 48, Bitmap.Config.ARGB_8888).compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
        val imported = repo.import(BackgroundCategory.NATURE, ByteArrayInputStream(png), "my forest")
        val generated = repo.saveGenerated(png, "soft grey backdrop")
        assertEquals(BackgroundSource.IMPORTED, imported.source)
        assertEquals(BackgroundCategory.AI_GENERATED, generated.category)
        val reopened = BackgroundRepository(dir)
        assertTrue(reopened.options.value.any { it.id == imported.id } && reopened.options.value.any { it.id == generated.id })
        val px = reopened.pixels(reopened.find(imported.id)!!, 120, 90)
        assertEquals(120 * 90, px.size)
        reopened.delete(reopened.find(imported.id)!!)
        assertFalse(reopened.options.value.any { it.id == imported.id })
        dir.deleteRecursively()
    }
}
