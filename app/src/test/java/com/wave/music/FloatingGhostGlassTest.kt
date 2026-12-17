package com.wave.music

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import org.junit.Assert.*
import org.junit.Test

/** P1: floating surfaces and the lower veil are opaque on the Android 12+ glass path too. */
class FloatingGhostGlassTest {
    private val glass = SurfaceContinuity(ContinuityMode.Hybrid, 0.dp, 0.dp, 0.dp, Color.Black, Color.Black, glassSupported = true)

    @Test fun glassPathUsesTheOpaqueTranslucencyTokens() {
        assertTrue(glass.floatingGlass)
        assertEquals(MiniTranslucency, glass.miniOpacity, 0f)
        assertEquals(NavigationTranslucency, glass.navigationOpacity, 0f)
        assertTrue(glass.navigationOpacity < glass.miniOpacity)
    }

    @Test fun lowerStripIsSolidWithAShortFade() {
        assertEquals(1f, LowerSolidAlpha, 0f)
        assertEquals(12.dp, LowerFade)
    }

    @Test fun solidStripStartsAtTheMiniPlayerOrTheNavigationMiddle() {
        // Navigation only (68 dp footer): the middle of the pill, 40 dp above the footer bottom, plus the system inset.
        assertEquals(64.dp, lowerSolidHeight(24.dp, 68.dp, miniPlayer = false, protection = 1f, lowerControls = 0.dp))
        // Mini player (144 dp footer): the whole footer is solid, with no gap between mini player and navigation.
        assertEquals(168.dp, lowerSolidHeight(24.dp, 144.dp, miniPlayer = true, protection = 1f, lowerControls = 0.dp))
        // The footer part shrinks while the navigation slides away during the expand drag.
        assertEquals(24.dp + 72.dp, lowerSolidHeight(24.dp, 144.dp, miniPlayer = true, protection = .5f, lowerControls = 0.dp))
        assertEquals(24.dp, lowerSolidHeight(24.dp, 144.dp, miniPlayer = true, protection = 0f, lowerControls = 0.dp))
        assertEquals(8.dp, lowerSolidHeight(0.dp, 0.dp, miniPlayer = false, protection = 1f, lowerControls = 8.dp))
    }

    @Test fun stripGeometryIsTheSameWithoutGlassOrWithTranslucencyOff() {
        val modes = listOf(glass, glass.copy(glassSupported = false), glass.copy(mode = ContinuityMode.Off))
        assertEquals(listOf(true, false, false), modes.map { it.floatingGlass })
        modes.forEach { edge ->
            assertEquals(64.dp, lowerSolidHeight(24.dp, 68.dp, edge.miniPlayer, 1f, 0.dp))
        }
        assertEquals(1f, glass.copy(mode = ContinuityMode.Off).miniOpacity, 0f)
    }
}
