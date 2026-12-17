package com.wave.music

import org.junit.Assert.assertEquals
import org.junit.Test

class SeekHapticsTest {
    // 200 s track: step = 200 / 40 = 5 s.
    private val duration = 200f
    private var state = seekHapticStart(0.5f, duration, 0L)
    private var now = 1000L

    private fun drag(seconds: Float, gap: Long = 100L): SeekHapticEvent {
        now += gap
        val (next, event) = seekHapticStep(state, seconds / duration, duration, now)
        state = next
        return event
    }

    @Test fun stepIsClampedAndRounded() {
        assertEquals(2f, seekHapticStepSeconds(30f), 0f)
        assertEquals(5f, seekHapticStepSeconds(200f), 0f)
        assertEquals(15f, seekHapticStepSeconds(3600f), 0f)
        assertEquals(8f, seekHapticStepSeconds(320f), 0f)
    }

    @Test fun ticksWhenCrossingAStepForward() {
        assertEquals(SeekHapticEvent.None, drag(101f))
        assertEquals(SeekHapticEvent.Tick, drag(106f))
    }

    @Test fun ticksWhenCrossingAStepBackwardAfterReversal() {
        drag(110f)
        assertEquals(SeekHapticEvent.Reversal, drag(104f))
        assertEquals(SeekHapticEvent.Tick, drag(98f))
    }

    @Test fun manyStepsInOneFrameGiveOneTick() {
        assertEquals(SeekHapticEvent.Tick, drag(160f))
        assertEquals(SeekHapticEvent.None, drag(161f))
    }

    @Test fun reversalNeedsHalfAStepSoJitterIsIgnored() {
        drag(127f)
        assertEquals(SeekHapticEvent.None, drag(126f))
        assertEquals(SeekHapticEvent.Reversal, drag(124.4f))
        assertEquals(SeekHapticEvent.None, drag(124.9f))
    }

    @Test fun reversingTwiceFiresTwice() {
        drag(120f)
        assertEquals(SeekHapticEvent.Reversal, drag(110f))
        assertEquals(SeekHapticEvent.Reversal, drag(125f))
    }

    @Test fun reachingTheStartOrEndWavesOnce() {
        drag(120f)
        assertEquals(SeekHapticEvent.Limit, drag(0f))
        assertEquals(SeekHapticEvent.None, drag(0f))
        drag(60f)
        assertEquals(SeekHapticEvent.Limit, drag(200f))
        assertEquals(SeekHapticEvent.None, drag(200f))
    }

    @Test fun leavingALimitAllowsItAgain() {
        assertEquals(SeekHapticEvent.Limit, drag(200f))
        drag(150f)
        assertEquals(SeekHapticEvent.Limit, drag(200f))
    }

    @Test fun shortTrackUsesTwoSecondSteps() {
        val short = 30f
        var s = seekHapticStart(0f, short, 0L)
        val (next, event) = seekHapticStep(s, 2.5f / short, short, 100L)
        s = next
        assertEquals(SeekHapticEvent.Tick, event)
        assertEquals(SeekHapticEvent.None, seekHapticStep(s, 3.5f / short, short, 200L).second)
    }

    @Test fun ticksAreRateLimitedButLimitsAreNot() {
        assertEquals(SeekHapticEvent.Tick, drag(106f, gap = 100L))
        assertEquals(SeekHapticEvent.None, drag(111f, gap = 10L))
        assertEquals(SeekHapticEvent.Tick, drag(116f, gap = 40L))
        assertEquals(SeekHapticEvent.Limit, drag(200f, gap = 1L))
    }

    @Test fun unknownDurationIsSilent() {
        assertEquals(SeekHapticEvent.None, seekHapticStep(state, 0.9f, 0f, 5000L).second)
    }
}
