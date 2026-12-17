package com.wave.music

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class Rec002ListeningTimeTest {
    private val record = Record("r", "Álbum", "Artista", "", ArtKey.Night)
    private val track = Track("ytm:a", "Faixa", record, 200, listOf("Artista"))

    private fun tracker() = ListeningSessionTracker().apply {
        begin("queue-1:play:0", track, startedAtMs = 1_000L, privateMode = false)
    }

    @Test fun seekDoesNotBecomeListeningTime() {
        val t = tracker()
        t.onProgress(.01f, playing = true, nowMs = 1_000L)
        t.onProgress(.90f, playing = true, nowMs = 2_000L)
        val out = t.finish(nowMs = 3_000L, lastEndedTrackId = null)!!
        assertEquals(2_000L, out.playedMs)
        assertEquals(.01f, out.completionRatio, .001f)
        assertTrue(out.playEvent)
        assertFalse(out.scrobble)
        assertTrue(out.skippedEarly)
    }

    @Test fun thresholdUsesListeningTimeNotTheSeekPosition() {
        val t = tracker()
        t.onProgress(.01f, playing = true, nowMs = 1_000L)
        t.onProgress(.90f, playing = true, nowMs = 2_000L)
        assertFalse(t.reachedThreshold())
        t.onProgress(.90f, playing = true, nowMs = 172_000L)
        assertTrue(t.reachedThreshold())
    }

    @Test fun newQueueSelectionGetsANewGenerationEvenWithTheSameEntryId() {
        val engine = SimulatedPlaybackEngine(CoroutineScope(Dispatchers.Unconfined), Catalog, { 0L }, { false }, startEmpty = true)
        engine.play(listOf(track))
        val first = engine.playback.value
        engine.play(listOf(track))
        val second = engine.playback.value
        assertEquals(first.entryId, second.entryId)
        assertNotEquals(first.queueGeneration, second.queueGeneration)
    }

    @Test fun repeatedPlaybackOfTheSameTrackIsCountedSeparately() {
        val t = tracker()
        t.onProgress(.5f, playing = true, nowMs = 1_000L)
        val first = t.finish(nowMs = 11_000L, lastEndedTrackId = null)!!
        assertTrue(first.playEvent)
        t.begin("queue-2:play:0", track, startedAtMs = 20_000L, privateMode = false)
        t.onProgress(.5f, playing = true, nowMs = 21_000L)
        val second = t.finish(nowMs = 31_000L, lastEndedTrackId = track.id)!!
        assertEquals(10_000L, second.playedMs)
        assertTrue(second.repeated)
        assertTrue(second.playEvent)
    }
}
