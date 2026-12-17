package com.wave.music

import org.junit.Assert.*
import org.junit.Test

class AdaptiveLayoutTest {
    @Test fun compactWidthsKeepPhoneComposition() {
        for (width in listOf(320, 360, 411, 599)) {
            assertEquals(2, gridColumns(width))
            assertFalse(usesSidePane(width))
        }
    }

    @Test fun mediumWidthsUseThreeColumnsAndSidePane() {
        for (width in listOf(600, 720, 839)) {
            assertEquals(3, gridColumns(width))
            assertTrue(usesSidePane(width))
        }
    }

    @Test fun expandedWidthsUseFourColumns() {
        for (width in listOf(840, 1280)) {
            assertEquals(4, gridColumns(width))
            assertTrue(usesSidePane(width))
        }
    }
}
