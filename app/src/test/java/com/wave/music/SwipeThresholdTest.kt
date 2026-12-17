package com.wave.music

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SwipeThresholdTest {
    private val limit = 100f

    @Test fun crossingArmsOnce() {
        val step = swipeThresholdStep(false, 101f, limit)
        assertTrue(step.armed)
        assertEquals(SwipeThresholdEvent.Crossed, step.event)
    }

    @Test fun stayingBeyondDoesNotRepeat() {
        val step = swipeThresholdStep(true, 140f, limit)
        assertTrue(step.armed)
        assertEquals(SwipeThresholdEvent.None, step.event)
    }

    @Test fun belowThresholdDoesNothing() {
        val step = swipeThresholdStep(false, 99f, limit)
        assertFalse(step.armed)
        assertEquals(SwipeThresholdEvent.None, step.event)
    }

    @Test fun revertsOnlyBelowHysteresis() {
        val inside = swipeThresholdStep(true, 90f, limit)
        assertTrue(inside.armed)
        assertEquals(SwipeThresholdEvent.None, inside.event)
        val reverted = swipeThresholdStep(true, 79f, limit)
        assertFalse(reverted.armed)
        assertEquals(SwipeThresholdEvent.Reverted, reverted.event)
    }

    @Test fun rearmBoundaryIsEightyPercent() {
        assertTrue(swipeThresholdStep(armed = true, offset = 80f, threshold = limit).armed)
        assertFalse(swipeThresholdStep(armed = true, offset = 79.9f, threshold = limit).armed)
    }

    @Test fun oscillationNearLimitDoesNotChain() {
        var armed = false
        val events = mutableListOf<SwipeThresholdEvent>()
        for (offset in listOf(99f, 101f, 98f, 102f, 90f, 101f, 95f, 103f)) {
            val step = swipeThresholdStep(armed, offset, limit)
            armed = step.armed
            if (step.event != SwipeThresholdEvent.None) events += step.event
        }
        assertEquals(listOf(SwipeThresholdEvent.Crossed), events)
    }

    @Test fun fullCycleCrossRevertCross() {
        var armed = false
        val events = mutableListOf<SwipeThresholdEvent>()
        for (offset in listOf(50f, 110f, 120f, 80f, 60f, 130f)) {
            val step = swipeThresholdStep(armed, offset, limit)
            armed = step.armed
            if (step.event != SwipeThresholdEvent.None) events += step.event
        }
        assertEquals(
            listOf(SwipeThresholdEvent.Crossed, SwipeThresholdEvent.Reverted, SwipeThresholdEvent.Crossed),
            events
        )
    }

    @Test fun negativeOffsetUsesAbsoluteValue() {
        val crossed = swipeThresholdStep(false, -101f, limit)
        assertTrue(crossed.armed)
        assertEquals(SwipeThresholdEvent.Crossed, crossed.event)
        val reverted = swipeThresholdStep(true, -50f, limit)
        assertEquals(SwipeThresholdEvent.Reverted, reverted.event)
    }
}
