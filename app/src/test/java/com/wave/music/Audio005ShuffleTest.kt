package com.wave.music

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class Audio005ShuffleTest {
    @Test fun shuffleAndUnshuffleKeepTheActiveEntryAndFullOrder() {
        val engine = SimulatedPlaybackEngine(CoroutineScope(Dispatchers.Unconfined), Catalog, { 0L }, { false }, startEmpty = true)
        val tracks = listOf("a", "b", "c", "d").map { id ->
            Catalog.tracks.first().copy(id = id, title = id)
        }
        val entries = tracks.map { TrackEntry("entry-${it.id}", it) }
        engine.playEntries(entries)
        val original = engine.playback.value.entryIds
        val active = engine.playback.value.entryId
        engine.shuffle()
        assertEquals(active, engine.playback.value.entryId)
        engine.shuffle()
        assertEquals(original, engine.playback.value.entryIds)
        assertEquals(active, engine.playback.value.entryId)
    }

    @Test fun longUnshuffleIsLinearEnoughForALongQueue() {
        val engine = SimulatedPlaybackEngine(CoroutineScope(Dispatchers.Unconfined), Catalog, { 0L }, { false }, startEmpty = true)
        val tracks = (0 until 10_000).map { index ->
            Catalog.tracks.first().copy(id = "long-$index", title = "long-$index")
        }
        engine.play(tracks)
        engine.shuffle()
        val started = System.nanoTime()
        engine.shuffle()
        val elapsedMs = (System.nanoTime() - started) / 1_000_000L
        assertEquals(10_000, engine.playback.value.queue.size)
        assertTrue("unshuffle took ${elapsedMs}ms", elapsedMs < 1_000L)
    }
}
