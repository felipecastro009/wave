package com.wave.music

import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.unit.dp
import org.junit.Assert.*
import org.junit.Test

class FloatingVisibilityTest {
    private fun request(tab: Int?, loaded: Boolean, keyboard: Boolean, progress: Float, holds: Boolean = false) =
        FloatingVisibilityRequest(tab, loaded, keyboard, holds, mutableStateOf(progress))

    @Test fun catalogAndImmersiveDestinationsUseOnePolicy() {
        for (tab in 0..2) {
            for (loaded in listOf(false, true)) {
                val visible = request(tab, loaded, false, 0f).resolve()
                assertEquals(tab, visible.tab)
                assertEquals(loaded, visible.miniPlayer)
                assertTrue(visible.controlsInteractive.value)
                val typing = request(tab, loaded, true, 0f).resolve()
                assertFalse(typing.hasFooter)
                assertFalse(typing.controlsInteractive.value)
                // The sheet that raised the keyboard lives inside the footer: it has to survive.
                val sheetTyping = request(tab, loaded, true, 0f, holds = true).resolve()
                assertEquals(tab, sheetTyping.tab)
                assertEquals(loaded, sheetTyping.miniPlayer)
                assertTrue(sheetTyping.controlsInteractive.value)
            }
        }
        assertFalse(request(null, true, false, 0f).resolve().hasFooter)
        // Ownership of the keyboard only excuses the footer while there is a footer to keep.
        assertFalse(request(null, true, true, 0f, holds = true).resolve().hasFooter)
    }

    @Test fun gestureFadesContinuouslyAndKeepsTheMiniPlayerAnchor() {
        for (step in 0..10) {
            val progress = step / 10f
            val visible = request(1, true, false, progress).resolve()
            assertEquals(1f - progress, visible.navigationOpacity.value, .0001f)
            assertTrue(visible.miniPlayer)
            assertEquals(step == 0, visible.controlsInteractive.value)
        }
    }

    @Test fun navigationGivesLongLabelsMoreSpaceWithoutShrinkingTouchTargets() {
        val slots = FloatingTokens.navigationSlots(360.dp, listOf(53.dp, 67.dp, 94.dp, 110.dp))
        assertEquals(360f, slots.sumOf { it.value.toDouble() }.toFloat(), .01f)
        assertTrue(slots.all { it >= 48.dp })
        assertTrue(slots.last() > slots.first())
    }

    @Test fun navigationExpandsToFitLongLabelsWithinTheViewport() {
        assertEquals(288.dp, FloatingTokens.navigationWidth(380.dp, 58.dp, 4))
        assertEquals(360.dp, FloatingTokens.navigationWidth(380.dp, 80.dp, 4))
        assertEquals(268.dp, FloatingTokens.navigationWidth(268.dp, 80.dp, 4))
    }
}
