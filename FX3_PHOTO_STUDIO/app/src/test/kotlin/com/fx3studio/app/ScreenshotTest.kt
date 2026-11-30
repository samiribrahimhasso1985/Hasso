package com.fx3studio.app

import android.graphics.Bitmap
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import com.fx3studio.app.ui.Dest
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/** Renders every screen to PNG (build/screenshots) for visual review – English LTR and Arabic RTL. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ScreenshotTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    private fun captureAll(prefix: String, only: List<Dest> = Dest.entries) {
        val dir = File("build/screenshots").apply { mkdirs() }
        for (d in only) {
            val label = compose.activity.getString(d.label)
            compose.onAllNodes(hasContentDescription(label), useUnmergedTree = true).onFirst().performScrollTo().performClick()
            compose.waitForIdle()
            val view = compose.activity.window.decorView
            val img = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
            compose.runOnUiThread { view.draw(android.graphics.Canvas(img)) }
            File(dir, "${prefix}_${d.ordinal.toString().padStart(2, '0')}_${d.route}.png").outputStream().use { img.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
    }

    @Test @Config(qualifiers = "en-w1280dp-h800dp-land-mdpi")
    fun englishTabletLandscape() = captureAll("en")

    @Test @Config(qualifiers = "ar-w1280dp-h800dp-land-mdpi")
    fun arabicRightToLeft() = captureAll("ar", listOf(Dest.HOME, Dest.CAMERA, Dest.EDITOR, Dest.SETTINGS))

    @Test @Config(qualifiers = "de-w800dp-h1280dp-port-mdpi")
    fun germanPortrait() = captureAll("de", listOf(Dest.HOME, Dest.CAMERA, Dest.LIVE, Dest.EDITOR, Dest.PRINT, Dest.LIGHTING, Dest.SHARE))
}
