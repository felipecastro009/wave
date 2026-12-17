package com.wave.music

import androidx.compose.ui.graphics.Color
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LyricsContrastTest {
    private val paper = Color(0xFFECEADF)
    private val graphite = Color(0xFF0F0E0D)
    private val ink = Color(0xFF1D1916)
    private val darkInk = Color(0xFFF2EFE9)

    @Test fun otherVersesAreRaisedAboveTheFloorWhenNeeded() {
        val alpha = contrastSafeAlpha(ink, listOf(paper), AaContrast, .58f)
        assertTrue(alpha > .58f)
        assertTrue(contrast(ink.copy(alpha = alpha).over(paper), paper) >= AaContrast)
    }

    @Test fun adjacentVersesKeepTheFloorWhenItAlreadyPasses() {
        assertEquals(.72f, contrastSafeAlpha(ink, listOf(paper), AaContrast, .72f), .001f)
    }

    @Test fun darkThemeAlsoMeetsTheFloor() {
        for (floor in listOf(.42f, .58f, .72f)) {
            val alpha = contrastSafeAlpha(darkInk, listOf(graphite), AaContrast, floor)
            assertTrue(contrast(darkInk.copy(alpha = alpha).over(graphite), graphite) >= AaContrast)
        }
    }

    @Test fun everyGradientEndpointIsChecked() {
        val alpha = contrastSafeAlpha(ink, listOf(paper, Color(0xFFFEF4E8)), AaContrast, .58f)
        for (background in listOf(paper, Color(0xFFFEF4E8))) {
            assertTrue(contrast(ink.copy(alpha = alpha).over(background), background) >= AaContrast)
        }
    }
}
