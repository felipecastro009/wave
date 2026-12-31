package com.wave.music

import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeDown
import androidx.compose.ui.test.swipeUp
import kotlin.math.abs
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class CollapsingHeaderTest {
    @get:Rule(order = 0) val harness = TestHarnessRule()
    @get:Rule(order = 1) val compose = createAndroidComposeRule<MainActivity>()

    // Labels come from the resources: the app renders in the device language.
    private fun s(id: Int): String = compose.activity.getString(id)

    @Test fun playlistHandsOffOneTitleAndReturnsToHero() {
        val playlist = "Mostarda & Vinil"
        // The Library no longer lists the catalog's editorial albums — signed out it offers only local
        // playlists, downloads and files — so the album is opened from the Home shelf that carries it.
        compose.onAllNodesWithText(playlist).onFirst().performClick()
        assertSingleTitle(playlist)
        // The play control carries its label in the unmerged tree only.
        compose.onAllNodesWithText(s(R.string.play), useUnmergedTree = true).onFirst().performClick()
        val back = compose.onNodeWithContentDescription(s(R.string.back))
        val hero = compose.onNodeWithText(playlist).fetchSemanticsNode().boundsInRoot
        val initialBack = back.fetchSemanticsNode().boundsInRoot

        val list = compose.onNode(SemanticsMatcher.keyIsDefined(SemanticsProperties.VerticalScrollAxisRange))
        list.performTouchInput { swipeUp(startY = height * .76f, endY = height * .23f) }
        assertSingleTitle(playlist)
        back.assertIsDisplayed()
        val docked = compose.onNodeWithText(playlist).fetchSemanticsNode().boundsInRoot
        val fixedBack = back.fetchSemanticsNode().boundsInRoot
        assertTrue(hero.center.y > docked.center.y)
        assertTrue(docked.left >= fixedBack.right)
        assertTrue(abs(docked.center.y - fixedBack.center.y) <= 1f)
        assertTrue(initialBack == fixedBack)

        list.performTouchInput { swipeDown(startY = height * .24f, endY = height * .78f) }
        assertSingleTitle(playlist)
        compose.onNodeWithText(s(R.string.editorial_playlist)).assertIsDisplayed()
    }

    private fun assertSingleTitle(title: String) {
        compose.onAllNodesWithText(title).assertCountEquals(1)
        compose.onNodeWithText(title).assertIsDisplayed()
    }
}
