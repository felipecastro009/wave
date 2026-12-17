package com.wave.music

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class AdversarialLayoutTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test fun miniPlayerClipsTitleWithoutCrowdingControlsAtLargeFontScale() {
        val app = compose.activity.application
        val model = MusicModel(app, AdversarialCatalog)
        val displayDensity = app.resources.displayMetrics.density
        val track = AdversarialCatalog.tracks.first()
        val playerProgress = mutableStateOf(0f)
        compose.setContent {
            CompositionLocalProvider(LocalDensity provides Density(displayDensity, 1.5f)) {
                WaveTheme {
                    Box(Modifier.width(320.dp)) {
                        MiniPlayer(model, Playback(listOf(track)), Neutral, {}, Modifier, playerProgress,
                            false, {}, {}, {}, {}, false)
                    }
                }
            }
        }
        val title = compose.onNodeWithText(track.title, useUnmergedTree = true).assertIsDisplayed()
        val layouts = mutableListOf<TextLayoutResult>()
        title.performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
        val layout = layouts.single()
        assertEquals(1, layout.lineCount)
        assertTrue(layout.isLineEllipsized(0))
        val action = compose.onNodeWithTag("orbital-capsule", useUnmergedTree = true)
            .assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        val cover = compose.onNodeWithTag("orbital-artwork", useUnmergedTree = true)
            .assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        assertTrue(cover.right <= title.fetchSemanticsNode().boundsInRoot.left)
        assertTrue(title.fetchSemanticsNode().boundsInRoot.right <= action.left)
        assertEquals(48f, action.height / displayDensity, .5f)
    }
}
