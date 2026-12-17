package com.wave.music

import org.junit.Assert.assertEquals
import org.junit.Test

class PodcastExcerptPreparationTest {
    @Test fun onlyTheConfirmedTargetWithKnownDurationIsSeekedOnce() {
        assertEquals(PodcastExcerptDecision.Wait, podcastExcerptDecision("B", "B", 0L, 130_000L, false))
        assertEquals(PodcastExcerptDecision.Seek, podcastExcerptDecision("B", "B", 600_000L, 130_000L, false))
        assertEquals(PodcastExcerptDecision.Abort, podcastExcerptDecision("B", "C", 600_000L, 130_000L, false))
        assertEquals(PodcastExcerptDecision.Abort, podcastExcerptDecision("B", "B", 600_000L, 130_000L, true))
        assertEquals(PodcastExcerptDecision.Abort, podcastExcerptDecision("B", "B", 600_000L, 700_000L, false))
    }
}
