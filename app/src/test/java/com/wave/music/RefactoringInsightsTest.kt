package com.wave.music

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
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

    private fun snapshot(buckets: IntArray, peak: Int) = ListeningInsightsSnapshot(
        0L, buckets.sum(), 0, 0, buckets, peak, emptyList(), emptyList(), emptyList()
    )
}
