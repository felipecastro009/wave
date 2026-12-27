package com.wave.music

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RefactoringInsightsTest {
    @Test fun emptyPeriodHasNoPeakOrActivityBars() {
        val buckets = IntArray(8)
        assertNull(snapshot(buckets, 0).peakHourDisplayRange())
        assertEquals(0f, insightBucketBarRatio(0, 0), 0f)
    }

    @Test fun onePlayOutsideMidnightShowsOnlyItsActualBucketAndAnEmptyNextPeriodResets() {
        val buckets = IntArray(8).apply { this[5] = 1 }
        assertEquals("15h–18h", snapshot(buckets, 5).peakHourDisplayRange())
        assertEquals(listOf(0f, 0f, 0f, 0f, 0f, 1f, 0f, 0f), buckets.map { insightBucketBarRatio(it, 1) })
        assertNull(snapshot(IntArray(8), 0).peakHourDisplayRange())
    }

    @Test fun smallNonzeroAndEndOfDayActivityStillDisplay() {
        assertEquals("21h–00h", snapshot(intArrayOf(0, 0, 0, 0, 0, 0, 0, 120), 7).peakHourDisplayRange())
        assertEquals(0.08f, insightBucketBarRatio(1, 120), 0f)
    }

    @Test fun aShortListenIsStillHistoryAndReadsAsUnderAMinute() {
        // One 12-second play: the summary used to be replaced by the "no history" card because
        // the rounded minute count was zero, even with an artist listed underneath.
        val short = snapshot(IntArray(8).apply { this[4] = 1 }, 4).copy(totalListeningMs = 12_000L)
        assertTrue(short.hasListeningHistory())
        assertEquals("<1m", insightTimeLabel(short.totalListeningMs))
    }

    @Test fun emptyPeriodHasNoHistoryAndTimeLabelKeepsTheEstablishedShape() {
        assertFalse(snapshot(IntArray(8), 0).hasListeningHistory())
        assertEquals("0m", insightTimeLabel(0L))
        assertEquals("45m", insightTimeLabel(45 * 60_000L))
        assertEquals("2h 5m", insightTimeLabel(125 * 60_000L))
    }

    private fun snapshot(buckets: IntArray, peak: Int) = ListeningInsightsSnapshot(
        0L, buckets.sum(), 0, 0, buckets, peak, emptyList(), emptyList(), emptyList()
    )
}
