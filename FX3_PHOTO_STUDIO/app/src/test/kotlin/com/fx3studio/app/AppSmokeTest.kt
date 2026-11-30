package com.fx3studio.app

import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import com.fx3studio.app.ui.Dest
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Launches the real MainActivity (real Room database, DataStore, USB gateway, renderer) under Robolectric and
 * visits every navigation destination. Catches composition / navigation / DI crashes. No camera hardware involved.
 */
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w1280dp-h800dp-land-xhdpi")
class AppSmokeTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    @Test fun everyScreenOpensWithoutCrashing() {
        val ctx = compose.activity
        compose.waitForIdle()
        // Dashboard shows the honest "no camera" state when nothing is attached.
        assertTrue(compose.onAllNodesWithText(ctx.getString(R.string.status_no_device), substring = true).fetchSemanticsNodes().isNotEmpty())
        for (d in Dest.entries) {
            val label = ctx.getString(d.label)
            compose.onAllNodes(hasContentDescription(label), useUnmergedTree = true).onFirst().performScrollTo().performClick()
            compose.waitForIdle()
        }
    }

    @Test fun cameraScreenExplainsUsbModesAndNeverClaimsConnection() {
        val ctx = compose.activity
        compose.onAllNodes(hasContentDescription(ctx.getString(R.string.nav_camera)), useUnmergedTree = true).onFirst().performClick()
        compose.waitForIdle()
        assertTrue(compose.onAllNodesWithText(ctx.getString(R.string.conn_help_title)).fetchSemanticsNodes().isNotEmpty())
        assertTrue(compose.onAllNodesWithText(ctx.getString(R.string.status_connected), substring = false).fetchSemanticsNodes().isEmpty())
    }
}
