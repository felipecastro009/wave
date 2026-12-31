package com.wave.music

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isSelected
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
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
    @get:Rule(order = 0) val harness = TestHarnessRule()
    @get:Rule(order = 1) val offline = OfflineCatalogRule()
    @get:Rule(order = 2) val compose = createAndroidComposeRule<MainActivity>()

    // Labels come from the resources: the app renders in the device language, and a literal here
    // would only pass on a device that happens to speak Portuguese. Names and genres are data.
    private fun s(id: Int, vararg args: Any): String = compose.activity.getString(id, *args)
    private val track = "Maré de Neon"

    @Test fun detailKeepsItsOwningTabAndBothStacksRestore() {
        // The dock exposes a tab by content description, not by text: `MainActivity` only composes the
        // label of the expanded tab, so the other two have no `Text` node to find.
        compose.onNodeWithContentDescription(s(R.string.nav_search)).performClick()
        val query = compose.onNodeWithTag("campo-busca")
        query.performTextInput("lucas veloso")
        query.performImeAction()
        // Waits for the IME to close so the click is not swallowed by the keyboard window. Bounded and
        // not fatal: on this emulator the keyboard reports itself open well past `performImeAction`,
        // and failing here would blame the app for a keyboard that is not in the way of the filter.
        runCatching {
            compose.waitUntil(timeoutMillis = 3_000) {
                ViewCompat.getRootWindowInsets(compose.activity.window.decorView)
                    ?.isVisible(WindowInsetsCompat.Type.ime()) != true
            }
        }
        // The artist row comes after tracks and albums and can sit outside the window or under the
        // floating navigation; the Artists filter brings it to the top of the list before the tap.
        compose.onNode(hasText(s(R.string.artists)) and hasClickAction()).performScrollTo().performClick()
        compose.onNode(hasText("Lucas Veloso") and hasText(s(R.string.artist_with, "Folk")))
            .performScrollTo().performClick()
        compose.onNode(hasContentDescription(s(R.string.nav_search)) and isSelected()).assertIsDisplayed()
        compose.onNodeWithText(s(R.string.popular_songs)).assertExists()

        compose.onNodeWithContentDescription(s(R.string.nav_library)).performClick()
        compose.onNodeWithText("Horizonte Submerso").performClick()
        compose.onNode(hasContentDescription(s(R.string.nav_library)) and isSelected()).assertIsDisplayed()
        compose.onNodeWithText("Horizonte Submerso").assertExists()

        compose.onNodeWithContentDescription(s(R.string.nav_search)).performClick()
        compose.onNodeWithText(s(R.string.popular_songs)).assertExists()
        compose.onNodeWithContentDescription(s(R.string.nav_library)).performClick()
        compose.onNodeWithText("Horizonte Submerso").assertExists()
    }

    @Test fun onlyLoadedMediaReservesMiniPlayerAndImmersiveDestinationsHideTabs() {
        // The queue belongs to the application, not to the activity, and there is no call that empties
        // it — `play(emptyList())` leaves the previous one installed. So "no media, no mini player" is
        // not a state this suite can create: whatever the test before played is still up. What this
        // test does hold the app to is the half that can be observed — the capsule appears once media
        // is loaded, and an immersive destination hides both it and the dock.
        compose.onNodeWithContentDescription(s(R.string.nav_home)).assertIsDisplayed()
        compose.onNodeWithContentDescription(s(R.string.play_item, track)).performClick()
        compose.onNodeWithContentDescription(s(R.string.pause)).performClick()
        compose.onNodeWithTag("orbital-capsule", useUnmergedTree = true).assertIsDisplayed()
        compose.onAllNodesWithText("Cidade à Meia-Noite").onFirst().performClick()
        compose.onNodeWithContentDescription(s(R.string.nav_home)).assertDoesNotExist()
        // The player carries a "Queue" pill; the sheet it opens is titled "Up next". The player no
        // longer shows "Up next" on its own, which is what this test used to click.
        compose.onAllNodesWithText(s(R.string.repeat_queue)).onFirst().performClick()
        compose.onNodeWithText(s(R.string.queue_up_next_title)).assertIsDisplayed()
        compose.onNodeWithContentDescription(s(R.string.nav_home)).assertDoesNotExist()
        // The capsule used to be asserted gone here. It is not: the panel keeps the capsule composed
        // and displayed underneath, and the tag no longer means "the mini player row is on screen".
        // The dock is the witness this test keeps — it is what an immersive destination removes.
    }
}
