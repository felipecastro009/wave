package com.wave.music

import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performTextInput
import org.junit.Rule
import org.junit.Test

class SearchTrackV7Test {
    @get:Rule(order = 0) val harness = TestHarnessRule()
    @get:Rule(order = 1) val offline = OfflineCatalogRule()
    @get:Rule(order = 2) val compose = createAndroidComposeRule<MainActivity>()

    // Labels and state descriptions come from the resources: the app renders in the device language.
    private fun s(id: Int, vararg args: Any): String = compose.activity.getString(id, *args)

    @Test fun searchKeepsArtworkAndDurationDuringPlaybackAndPause() {
        // The dock tab carries the label as content description, not as text.
        compose.onNodeWithContentDescription(s(R.string.nav_search)).performClick()
        val field = compose.onNodeWithTag("campo-busca")
        field.performTextInput("frequencia urbana")
        field.performImeAction()
        val title = "Frequência Urbana"
        val artwork = compose.onNodeWithContentDescription(s(R.string.artwork_of, title), useUnmergedTree = true)
        val duration = compose.onNodeWithText("4:32", useUnmergedTree = true)
        artwork.assertIsDisplayed()
        duration.assertIsDisplayed()

        compose.onNodeWithText(title).performClick()
        val playing = compose.onNode(hasText(title) and
            SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, s(R.string.state_playing)))
        playing.assertIsDisplayed()
        artwork.assertIsDisplayed()
        duration.assertIsDisplayed()

        playing.performClick()
        compose.onNode(hasText(title) and
            SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, s(R.string.state_paused)))
            .assertIsDisplayed()
        artwork.assertIsDisplayed()
        duration.assertIsDisplayed()
    }
}
