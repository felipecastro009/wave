package com.wave.music

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PlayerSettleTest {
    @Test fun slowReleaseAtFortyPercentCancelsTheClose() {
        assertTrue(playerSettleTarget(.61f, 0f, startedOpen = true, cancelled = false))
        assertTrue(playerSettleTarget(.75f, 0f, startedOpen = true, cancelled = false))
    }

    @Test fun slowReleaseBeyondFortyPercentCloses() {
        assertFalse(playerSettleTarget(.59f, 0f, startedOpen = true, cancelled = false))
        assertFalse(playerSettleTarget(.3f, 0f, startedOpen = true, cancelled = false))
    }

    @Test fun downwardFlingClosesEvenAfterAShortDrag() {
        assertFalse(playerSettleTarget(.95f, -.9f, startedOpen = true, cancelled = false))
    }

    @Test fun upwardFlingOpensEvenAfterAShortDrag() {
        assertTrue(playerSettleTarget(.05f, .9f, startedOpen = false, cancelled = false))
    }

    @Test fun slowPullFromTheMiniPlayerNeedsTwentyFourPercent() {
        assertFalse(playerSettleTarget(.2f, 0f, startedOpen = false, cancelled = false))
        assertTrue(playerSettleTarget(.3f, 0f, startedOpen = false, cancelled = false))
    }

    @Test fun cancelledGestureReturnsToItsOrigin() {
        assertTrue(playerSettleTarget(.1f, 0f, startedOpen = true, cancelled = true))
        assertFalse(playerSettleTarget(.9f, 0f, startedOpen = false, cancelled = true))
    }
}
