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
    @get:Rule(order = 0) val offline = OfflineCatalogRule()
    @get:Rule(order = 1) val compose = createAndroidComposeRule<MainActivity>()

    @Test fun searchKeepsArtworkAndDurationDuringPlaybackAndPause() {
        compose.onNodeWithText("Buscar").performClick()
        val field = compose.onNodeWithTag("campo-busca")
        field.performTextInput("frequencia urbana")
        field.performImeAction()
        val title = "Frequência Urbana"
        val artwork = compose.onNodeWithContentDescription("Capa de $title", useUnmergedTree = true)
        val duration = compose.onNodeWithText("4:32", useUnmergedTree = true)
        artwork.assertIsDisplayed()
        duration.assertIsDisplayed()

        compose.onNodeWithText(title).performClick()
        val playing = compose.onNode(hasText(title) and
            SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Em reprodução"))
        playing.assertIsDisplayed()
        artwork.assertIsDisplayed()
        duration.assertIsDisplayed()

        playing.performClick()
        compose.onNode(hasText(title) and
            SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Pausada")).assertIsDisplayed()
        artwork.assertIsDisplayed()
        duration.assertIsDisplayed()
    }
}
