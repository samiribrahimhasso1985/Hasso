package com.fx3studio.app

import android.graphics.Bitmap
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.fx3studio.domain.portrait.Mask
import com.fx3studio.feature.background.data.BackgroundRepository
import com.fx3studio.feature.background.processing.BackgroundComposer
import com.fx3studio.feature.background.processing.PersonSegmentationEngine
import com.fx3studio.feature.background.ui.SmartBackgroundDirector
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.nio.file.Files
import java.security.MessageDigest

/**
 * UI test of the AI Smart Background Director with the REAL compositor and backdrop renderer.
 * Only person segmentation is replaced (ML Kit models need a device): the matte is the known subject rectangle.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "en-w1280dp-h800dp-land-mdpi")
class BackgroundFlowUiTest {
    @get:Rule val compose = createComposeRule()

    private val dir: File = Files.createTempDirectory("bgui").toFile()
    private val photo = File(dir, "portrait.jpg").also { f ->
        val w = 300; val h = 200
        val px = IntArray(w * h) { i -> val x = i % w; val y = i / w; if (x in 110..190 && y in 40..199) 0xFFD08060.toInt() else 0xFF30A050.toInt() }
        f.outputStream().use { Bitmap.createBitmap(px, w, h, Bitmap.Config.ARGB_8888).compress(Bitmap.CompressFormat.JPEG, 95, it) }
    }
    private val segmentation = PersonSegmentationEngine { b ->
        Mask(b.width, b.height, FloatArray(b.width * b.height) { i -> val x = i % b.width; val y = i / b.width; if (x in 110..190 && y in 40..199) 1f else 0f })
    }
    private val repo = BackgroundRepository(File(dir, "bgs"))
    private val composer = BackgroundComposer(segmentation, repo)
    private fun sha(f: File) = MessageDigest.getInstance("SHA-256").digest(f.readBytes())

    @Test fun noPathKeepsOriginalAndNeverShowsChoices() {
        var kept = false
        compose.setContent {
            SmartBackgroundDirector(photo.path, repo, composer, advisor = null, onKeepOriginal = { kept = true }, onSaveComposite = { _, _ -> error("must not save") }, onOpenEditor = {})
        }
        compose.onNodeWithText("Would you like to add a new background to this photo?").assertIsDisplayed()
        assertEquals("choices hidden before YES", 0, compose.onAllNodes(androidx.compose.ui.test.hasTestTag("bg_option_studio_white")).fetchSemanticsNodes().size)
        compose.onNodeWithTag("bg_no").performClick()
        compose.waitForIdle()
        assertTrue(kept)
        compose.onNodeWithTag("bg_kept").assertIsDisplayed()
    }

    @Test fun yesPathSelectPreviewApproveSavesNewImageAndKeepsOriginal() {
        val before = sha(photo)
        var saved: Bitmap? = null
        compose.setContent {
            SmartBackgroundDirector(photo.path, repo, composer, advisor = null, onKeepOriginal = {}, onSaveComposite = { b, _ -> saved = b; 99L }, onOpenEditor = {})
        }
        compose.onNodeWithTag("bg_yes").performClick()
        compose.waitUntil(10_000) { compose.onAllNodes(androidx.compose.ui.test.hasTestTag("bg_option_luxury_gold")).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("bg_option_luxury_gold").performClick()
        compose.waitUntil(30_000) { compose.onAllNodes(androidx.compose.ui.test.hasTestTag("bg_approve") and androidx.compose.ui.test.isEnabled()).fetchSemanticsNodes().isNotEmpty() }
        // Reject → back to choices, then select again and approve.
        compose.onNodeWithTag("bg_reject").performClick()
        compose.waitUntil(10_000) { compose.onAllNodes(androidx.compose.ui.test.hasTestTag("bg_option_studio_grey")).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("bg_option_studio_grey").performClick()
        compose.waitUntil(30_000) { compose.onAllNodes(androidx.compose.ui.test.hasTestTag("bg_approve") and androidx.compose.ui.test.isEnabled()).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("bg_approve").performClick()
        compose.waitUntil(30_000) { compose.onAllNodes(androidx.compose.ui.test.hasTestTag("bg_saved")).fetchSemanticsNodes().isNotEmpty() }
        val out = assertNotNullAndGet(saved)
        assertEquals(300, out.width)
        val corner = out.getPixel(5, 5)
        assertTrue("green wall replaced by grey backdrop", ((corner shr 8) and 0xFF) - ((corner shr 16) and 0xFF) < 40)
        assertTrue("subject retained", ((out.getPixel(150, 120) shr 16) and 0xFF) > 140)
        assertArrayEquals("original never overwritten", before, sha(photo))
    }

    private fun <T> assertNotNullAndGet(v: T?): T { assertNotNull(v); return v!! }
}
