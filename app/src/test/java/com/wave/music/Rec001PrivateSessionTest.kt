package com.wave.music

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class Rec001PrivateSessionTest {
    @Test fun privacyToggleBeforeFirstTrackOrAfterEndHasNoActiveListeningEntry() {
        assertFalse(Playback(emptyList()).matchesActiveListeningSong(null))
        assertFalse(Playback(emptyList(), phase = PlaybackPhase.Playing).matchesActiveListeningSong("0:queue:0"))
        val playing = Playback(listOf(Catalog.tracks.first().copy(isPodcast = false)), phase = PlaybackPhase.Playing)
        // Read from the definition instead of spelling it out: the key grew a part once already, and
        // a literal here kept passing while the toggle it describes had stopped matching.
        val key = playing.listeningEntryKey()
        assertEquals("0:queue:0:0", key)
        assertTrue(playing.matchesActiveListeningSong(key))
        assertFalse(playing.copy(phase = PlaybackPhase.Ended).matchesActiveListeningSong(key))
        assertFalse(playing.copy(entryIds = emptyList()).matchesActiveListeningSong(key))
        assertFalse(playing.copy(queue = listOf(playing.track.copy(isPodcast = true))).matchesActiveListeningSong(key))
    }

    private val record = Record("r", "Álbum", "Artista", "", ArtKey.Night)
    private val track = Track("ytm:a", "Faixa", record, 200, listOf("Artista"))

    private fun tracker(privateStart: Boolean = false) = ListeningSessionTracker().apply {
        begin("entry-1", track, startedAtMs = 1_000L, privateMode = privateStart)
    }

    @Test fun privateFromTheStartDiscardsEveryDestination() {
        val t = tracker(privateStart = true)
        t.onProgress(.6f, playing = true, nowMs = 2_000L)
        val out = t.finish(nowMs = 62_000L, lastEndedTrackId = null)!!
        assertTrue(out.privateSession)
        assertFalse(out.recordHistory)
        assertFalse(out.recordStatistics)
        assertFalse(out.playEvent)
        assertFalse(out.earlySkip)
        assertFalse(out.scrobble)
    }

    @Test fun privateIntervalInvalidatesUntilTheNextEntry() {
        val t = tracker()
        t.onProgress(.6f, playing = true, nowMs = 2_000L)
        t.onPrivateModeChanged(true)
        t.onPrivateModeChanged(false)
        val out = t.finish(nowMs = 62_000L, lastEndedTrackId = null)!!
        assertTrue("turning private off must not clear the active entry flag", out.privateSession)
        assertFalse(out.recordHistory)
        assertFalse(out.recordStatistics)
        assertFalse(out.playEvent)
        assertFalse(out.scrobble)

        t.begin("entry-2", track, startedAtMs = 100_000L, privateMode = false)
        t.onProgress(.5f, playing = true, nowMs = 101_000L)
        val next = t.finish(nowMs = 205_000L, lastEndedTrackId = null)!!
        assertFalse(next.privateSession)
        assertTrue(next.recordHistory)
        assertTrue(next.recordStatistics)
        assertTrue(next.playEvent)
        assertTrue(next.scrobble)
    }

    @Test fun publicEntryStillRecordsHistoryAndStatistics() {
        val t = tracker()
        t.onProgress(.5f, playing = true, nowMs = 2_000L)
        val out = t.finish(nowMs = 102_000L, lastEndedTrackId = null)!!
        assertFalse(out.privateSession)
        assertTrue(out.recordHistory)
        assertTrue(out.recordStatistics)
        assertTrue(out.playEvent)
        assertEquals(100_000L, out.playedMs)
        assertEquals(2_000L, out.firstPlayedAtMs)
        assertTrue(out.scrobble)
        assertEquals(.5f, out.completionRatio, .001f)
    }

    @Test fun historyIsKeptBelowThePlayEventThresholdButNotForPrivate() {
        val t = tracker()
        t.onProgress(.001f, playing = true, nowMs = 2_000L)
        val out = t.finish(nowMs = 2_200L, lastEndedTrackId = null)!!
        assertTrue(out.recordHistory)
        assertTrue(out.recordStatistics)
        assertFalse(out.playEvent)
        assertFalse(out.scrobble)

        val p = tracker()
        p.onProgress(.001f, playing = true, nowMs = 2_000L)
        p.onPrivateModeChanged(true)
        val privateOut = p.finish(nowMs = 2_200L, lastEndedTrackId = null)!!
        assertFalse(privateOut.recordHistory)
        assertFalse(privateOut.recordStatistics)
    }

    @Test fun earlySkipIsSuppressedForPrivateAndOnlyForPendingEntries() {
        val t = tracker()
        t.onProgress(.1f, playing = true, nowMs = 2_000L)
        t.onPrivateModeChanged(true)
        val out = t.finish(nowMs = 22_000L, lastEndedTrackId = null)!!
        assertTrue(out.skippedEarly)
        assertFalse(out.earlySkip)

        val p = tracker()
        p.onProgress(.9f, playing = true, nowMs = 2_000L)
        p.onProgress(.9f, playing = true, nowMs = 172_000L)
        assertTrue(p.reachedThreshold())
        val publicOut = p.finish(nowMs = 172_000L, lastEndedTrackId = null)!!
        assertTrue(publicOut.playEvent)
        p.onPrivateModeChanged(true)
        assertNull("a flushed entry is not a pending entry", p.finish(nowMs = 173_000L, lastEndedTrackId = null))
    }

    @Test fun pausedProgressDoesNotCountAsPlayback() {
        val t = tracker()
        t.onProgress(.5f, playing = false, nowMs = 2_000L)
        val out = t.finish(nowMs = 72_000L, lastEndedTrackId = null)!!
        assertFalse(out.recordHistory)
        assertFalse(out.recordStatistics)
        assertFalse(out.playEvent)
        assertFalse(out.scrobble)
    }
}
