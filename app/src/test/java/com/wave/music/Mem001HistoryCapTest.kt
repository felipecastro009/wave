package com.wave.music

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class Mem001HistoryCapTest {
    @Test fun transientHistoryStabilizesAfterManyAdvances() {
        val tracks = (0 until 10_001).map { index ->
            Catalog.tracks.first().copy(id = "h-$index", title = "h-$index")
        }
        var playback = Playback(queue = tracks, index = 0, phase = PlaybackPhase.Playing)
        repeat(10_000) { playback = playback.advance(automatic = false) }
        assertEquals(TRANSIENT_HISTORY_LIMIT, playback.history.size)
        assertTrue(playback.history.isNotEmpty())
        assertEquals(10_001, playback.queue.size)
    }

    @Test fun repeatOneDoesNotGrowHistory() {
        val tracks = Catalog.tracks.take(3)
        val playback = Playback(queue = tracks, index = 0, phase = PlaybackPhase.Playing, repeat = RepeatMode.One)
        val advanced = playback.advance(automatic = true)
        assertEquals(playback, advanced)
        assertTrue(advanced.history.isEmpty())
    }
}
