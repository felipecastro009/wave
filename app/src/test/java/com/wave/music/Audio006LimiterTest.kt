package com.wave.music

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class Audio006LimiterTest {
    @Test fun kneeIsContinuousAndUnitSlopeAtTheThreshold() {
        val justBelow = softKneeLimit(0.92 - 1e-7)
        val atKnee = softKneeLimit(0.92)
        val justAbove = softKneeLimit(0.92 + 1e-7)
        assertEquals(0.92, atKnee, 1e-12)
        assertTrue(kotlin.math.abs(justAbove - justBelow) < 1e-5)
        assertEquals(1.0, (justAbove - atKnee) / 1e-7, 1e-4)
    }

    @Test fun limiterIsSymmetricMonotonicAndBounded() {
        var previous = -2.0
        var sample = -2.0
        while (sample <= 2.0) {
            val out = softKneeLimit(sample)
            assertTrue(out >= previous)
            assertTrue(out in -1.000001..1.000001)
            assertEquals(out, -softKneeLimit(-sample), 1e-12)
            previous = out
            sample += 0.001
        }
        assertEquals(0.5, softKneeLimit(0.5), 0.0)
        assertEquals(-0.5, softKneeLimit(-0.5), 0.0)
    }
}
