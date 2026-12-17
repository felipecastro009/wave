package com.wave.music

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class PrototypeNavigationTest {
    @get:Rule(order = 0) val offline = OfflineCatalogRule()
    @get:Rule(order = 1) val compose = createAndroidComposeRule<MainActivity>()

    @Test fun homeShowsTheStitchSections() {
        compose.onNodeWithText("SUA TRILHA SONORA").assertIsDisplayed()
        compose.onNodeWithText("Ver tudo").assertIsDisplayed()
        compose.onAllNodes(hasScrollToNodeAction()).onFirst().performScrollToNode(hasText("Mixes para você"))
        compose.onNodeWithText("Mixes para você").assertIsDisplayed()
    }

    @Test fun playbackQueueAndLyricsShareState() {
        compose.onNodeWithContentDescription("Reproduzir Maré de Neon").performClick()
        compose.onNodeWithText("Cidade à Meia-Noite").performClick()
        compose.onNodeWithText("Reprodução simulada · sem áudio").assertIsDisplayed()
        compose.onNodeWithContentDescription("Pausar").performClick()
        compose.onNodeWithText("A seguir").performClick()
        compose.onNodeWithText("Fila").assertIsDisplayed()
        compose.onNodeWithText("Cidade à Meia-Noite").assertIsDisplayed()
        compose.onNodeWithContentDescription("Voltar").performClick()
        compose.onNodeWithContentDescription("Letras").performClick()
        compose.onNodeWithText("Quando a cidade apaga").assertIsDisplayed()
    }

    @Test fun reversedDragAndPointerCancellationKeepTheMiniPlayer() {
        compose.onNodeWithContentDescription("Reproduzir Maré de Neon").performClick()
        val mini = compose.onNodeWithText("Cidade à Meia-Noite")
        mini.performTouchInput {
            down(center)
            repeat(15) { moveBy(Offset(0f, -32f)) }
            repeat(15) { moveBy(Offset(0f, 32f)) }
            up()
        }
        mini.assertIsDisplayed()
        compose.onNodeWithContentDescription("Recolher player").assertDoesNotExist()
        mini.performTouchInput {
            down(center)
            repeat(16) { moveBy(Offset(0f, -32f)) }
            cancel()
        }
        mini.assertIsDisplayed()
        compose.onNodeWithContentDescription("Recolher player").assertDoesNotExist()
    }

    @Test fun draggingClosedRevealsTheOriginAndKeepsTheCurrentTrack() {
        compose.onNodeWithContentDescription("Reproduzir Maré de Neon").performClick()
        compose.onNodeWithText("Cidade à Meia-Noite").performClick()
        compose.onNodeWithContentDescription("Recolher player").performTouchInput {
            down(center)
            repeat(17) { moveBy(Offset(0f, 34f)) }
            up()
        }
        compose.onNodeWithText("Boa noite").assertIsDisplayed()
        compose.onNodeWithText("Cidade à Meia-Noite").assertIsDisplayed()
        compose.onNodeWithContentDescription("Recolher player").assertDoesNotExist()
    }

    @Test fun touchDownHoldsTheMovingCoverWhileTheSpringIsInFlight() {
        compose.onNodeWithContentDescription("Reproduzir Maré de Neon").performClick()
        val mini = compose.onNodeWithText("Cidade à Meia-Noite")
        mini.assertIsDisplayed()
        compose.mainClock.autoAdvance = false
        try {
            mini.performClick()
            compose.mainClock.advanceTimeBy(128)
            val art = compose.onNodeWithTag("player-shared-cover", useUnmergedTree = true)
            val before = art.fetchSemanticsNode().boundsInRoot
            art.performTouchInput { down(center) }
            compose.mainClock.advanceTimeBy(180)
            val held = art.fetchSemanticsNode().boundsInRoot
            assertTrue("A capa avançou com o dedo já apoiado", (before.center - held.center).getDistance() <= 2f)
            art.performTouchInput { cancel() }
        } finally {
            compose.mainClock.autoAdvance = true
        }
        compose.onNodeWithText("Reprodução simulada · sem áudio").assertIsDisplayed()
    }

    @Test fun searchFindsAnAccentInsensitiveTrack() {
        compose.onNodeWithText("Buscar").performClick()
        compose.onNodeWithTag("campo-busca").performTextInput("mare esmeralda")
        val result = compose.onNodeWithContentDescription("Capa de Maré de Esmeralda", useUnmergedTree = true)
        compose.waitUntil(timeoutMillis = 5000L) {
            runCatching { result.assertExists() }.isSuccess
        }
        result.assertIsDisplayed()
    }
}
