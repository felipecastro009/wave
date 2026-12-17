package com.wave.music

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isSelected
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import org.junit.Rule
import org.junit.Test

class CatalogNavigationTest {
    // MB_PILOT is on in debug; without this rule Buscar renders MusicBrainz rows instead of "Artista · Folk".
    @get:Rule(order = 0) val offline = OfflineCatalogRule()
    @get:Rule(order = 1) val compose = createAndroidComposeRule<MainActivity>()

    @Test fun detailKeepsItsOwningTabAndBothStacksRestore() {
        compose.onNodeWithText("Buscar").performClick()
        val query = compose.onNodeWithTag("campo-busca")
        query.performTextInput("lucas veloso")
        query.performImeAction()
        // Waits for the IME to close so the click is not swallowed by the keyboard window.
        compose.waitUntil(timeoutMillis = 5_000) {
            ViewCompat.getRootWindowInsets(compose.activity.window.decorView)
                ?.isVisible(WindowInsetsCompat.Type.ime()) != true
        }
        // The artist row comes after tracks and albums and can sit outside the window or under the
        // floating navigation; the Artists filter brings it to the top of the list before the tap.
        compose.onNode(hasText("Artistas") and hasClickAction()).performScrollTo().performClick()
        compose.onNode(hasText("Lucas Veloso") and hasText("Artista · Folk")).performScrollTo().performClick()
        compose.onNode(hasText("Buscar") and isSelected()).assertIsDisplayed()
        compose.onNodeWithText("Músicas populares").assertExists()

        compose.onNodeWithText("Biblioteca").performClick()
        compose.onNodeWithText("Horizonte Submerso").performClick()
        compose.onNode(hasText("Biblioteca") and isSelected()).assertIsDisplayed()
        compose.onNodeWithText("Horizonte Submerso").assertExists()

        compose.onNodeWithText("Buscar").performClick()
        compose.onNodeWithText("Músicas populares").assertExists()
        compose.onNodeWithText("Biblioteca").performClick()
        compose.onNodeWithText("Horizonte Submerso").assertExists()
    }

    @Test fun onlyLoadedMediaReservesMiniPlayerAndImmersiveDestinationsHideTabs() {
        compose.onNodeWithTag("orbital-capsule", useUnmergedTree = true).assertDoesNotExist()
        compose.onNodeWithText("Início").assertIsDisplayed()
        compose.onNodeWithContentDescription("Reproduzir Maré de Neon").performClick()
        compose.onNodeWithContentDescription("Pausar").performClick()
        compose.onNodeWithTag("orbital-capsule", useUnmergedTree = true).assertIsDisplayed()
        compose.onNodeWithText("Cidade à Meia-Noite").performClick()
        compose.onNodeWithText("Início").assertDoesNotExist()
        compose.onNodeWithText("A seguir").performClick()
        compose.onNodeWithText("Fila").assertIsDisplayed()
        compose.onNodeWithText("Início").assertDoesNotExist()
        compose.onNodeWithTag("orbital-capsule", useUnmergedTree = true).assertDoesNotExist()
    }
}
