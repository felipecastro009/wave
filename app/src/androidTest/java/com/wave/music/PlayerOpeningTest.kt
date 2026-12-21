package com.wave.music

import android.content.Intent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.click
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class PlayerOpeningTest {
    @get:Rule val compose = createEmptyComposeRule()

    @Test fun partialDragGrowsTheSameCoverAndCancelRestoresTheMini() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        check(context.packageName == "com.wave.music.synctest")
        if (android.os.Build.VERSION.SDK_INT >= 33) {
            InstrumentationRegistry.getInstrumentation().uiAutomation.grantRuntimePermission(
                context.packageName, android.Manifest.permission.POST_NOTIFICATIONS
            )
        }
        val intent = Intent(context, MainActivity::class.java).putExtra("wave.fixture", "adversarial")
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        ActivityScenario.launch<MainActivity>(intent).use {
            compose.waitForIdle()
            compose.waitUntil(10_000) {
                compose.onAllNodes(hasTestTag("orbital-artwork"), true).fetchSemanticsNodes().isNotEmpty()
            }
            val mini = compose.onNodeWithTag("orbital-artwork", true)
            val start = mini.assertIsDisplayed().fetchSemanticsNode().boundsInRoot
            mini.performTouchInput {
                down(center)
                repeat(8) { moveBy(Offset(0f, -start.height / 2f)) }
            }
            val shared = compose.onNodeWithTag("player-shared-cover", true)
            val moving = shared.fetchSemanticsNode().boundsInRoot
            assertTrue("cover should move upward and grow: $start -> $moving",
                moving.top < start.top && moving.width > start.width && moving.height > start.height)
            shared.performTouchInput { cancel() }
            compose.waitForIdle()
            shared.assertDoesNotExist()
            val end = mini.assertIsDisplayed().fetchSemanticsNode().boundsInRoot
            assertTrue("cancel should restore the cover", (start.center - end.center).getDistance() < 2f)
            mini.performTouchInput { click(center) }
            compose.waitForIdle()
            compose.onNodeWithContentDescription(context.getString(R.string.collapse_player))
                .assertIsDisplayed().performClick()
            compose.waitForIdle()
            mini.assertIsDisplayed()
            shared.assertDoesNotExist()
        }
    }
}
