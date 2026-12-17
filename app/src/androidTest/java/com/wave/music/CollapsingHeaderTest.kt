package com.wave.music

import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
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
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    @Test fun playlistHandsOffOneTitleAndReturnsToHero() {
        val playlist = "Mostarda & Vinil"
        compose.onNodeWithText("Biblioteca").performClick()
        compose.onNodeWithText(playlist).performClick()
        assertSingleTitle(playlist)
        compose.onNodeWithText("Reproduzir").performClick()
        val back = compose.onNodeWithContentDescription("Voltar")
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
        compose.onNodeWithText("Playlist editorial").assertIsDisplayed()
    }

    private fun assertSingleTitle(title: String) {
        compose.onAllNodesWithText(title).assertCountEquals(1)
        compose.onNodeWithText(title).assertIsDisplayed()
    }
}
