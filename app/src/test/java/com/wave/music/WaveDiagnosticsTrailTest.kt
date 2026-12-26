package com.wave.music

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * What the ring does when the previous run's crash comes back into it.
 *
 * The restored trail is older than everything this run recorded, so it belongs in front — and when
 * both together do not fit, the cap has to drop the *oldest* line. Evicting from the back instead
 * threw away this run's lines, which are exactly what the restore was called to keep.
 */
class WaveDiagnosticsTrailTest {
    @Test
    fun theRestoredTrailGoesInFrontInChronologicalOrder() {
        assertEquals(
            listOf("a", "b", "c", "d", "e"),
            restoredTrail(previous = listOf("a", "b", "c"), current = listOf("d", "e"), maxLines = 100)
        )
    }

    @Test
    fun whatDoesNotFitIsTheOldestLine() {
        assertEquals(
            listOf("b", "c", "d", "e"),
            restoredTrail(previous = listOf("a", "b", "c"), current = listOf("d", "e"), maxLines = 4)
        )
    }

    @Test
    fun thisRunSurvivesEvenWhenTheRestoredTrailAloneOverflows() {
        // The exact shape of the bug: a full restored trail plus one line from this run, which the
        // old eviction dropped first because it took from the back.
        val previous = (1..10).map { "old $it" }
        val merged = restoredTrail(previous, current = listOf("this run"), maxLines = 10)
        assertEquals("this run", merged.last())
        assertEquals(10, merged.size)
        assertEquals("old 2", merged.first())
    }

    @Test
    fun anEmptyRestoreLeavesTheRingUntouched() {
        assertEquals(listOf("d", "e"), restoredTrail(emptyList(), listOf("d", "e"), maxLines = 10))
    }
}
