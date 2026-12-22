package com.wave.music

import org.junit.Assert.*
import org.junit.Test

class AdaptiveLayoutTest {
    @Test fun compactWidthsKeepPhoneComposition() {
        for (width in listOf(320, 360, 411, 599)) {
            assertEquals(WaveWindowClass.Compact, windowClassFor(width))
            assertEquals(2, gridColumns(width))
            assertFalse(usesSidePane(width))
        }
        assertTrue(isCompactPhoneWidth(360))
        assertFalse(isCompactPhoneWidth(361))
        assertTrue(isNarrowPhoneWidth(359))
        assertFalse(isNarrowPhoneWidth(360))
    }

    @Test fun mediumWidthsUseThreeColumnsAndSidePane() {
        for (width in listOf(600, 720, 839)) {
            assertEquals(WaveWindowClass.Medium, windowClassFor(width))
            assertEquals(3, gridColumns(width))
            assertTrue(usesSidePane(width))
        }
    }

    @Test fun expandedWidthsUseFourColumns() {
        for (width in listOf(840, 1280)) {
            assertEquals(WaveWindowClass.Expanded, windowClassFor(width))
            assertEquals(4, gridColumns(width))
            assertTrue(usesSidePane(width))
        }
    }
}
