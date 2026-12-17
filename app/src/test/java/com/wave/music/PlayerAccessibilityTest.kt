package com.wave.music

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PlayerAccessibilityTest {
    @Test fun stateDescriptionIsElapsedOfTotal() {
        val text = progressStateDescription(.425f, 240) { elapsed, total -> "$elapsed of $total" }
        assertEquals("1:42 of 4:00", text)
        assertNull(progressStateDescription(.5f, 0) { a, b -> "$a $b" })
    }

    @Test fun stateDescriptionClampsTheFraction() {
        assertEquals("0:00 of 4:00", progressStateDescription(-1f, 240) { a, b -> "$a of $b" })
        assertEquals("4:00 of 4:00", progressStateDescription(2f, 240) { a, b -> "$a of $b" })
    }

    @Test fun seekStepIsLargerForPodcasts() {
        assertEquals(10, accessibilitySeekStep(false))
        assertEquals(30, accessibilitySeekStep(true))
    }
}
