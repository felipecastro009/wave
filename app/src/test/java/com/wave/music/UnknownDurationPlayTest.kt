package com.wave.music

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A track whose metadata carries no duration is the ordinary shape of a card on the home or the
 * search screen, and it used to be a play that could never happen: the entry was treated as one
 * second long, so it closed after 0.85 s and the history gate refused anything under half a minute
 * of metadata. Measured on the emulator on 2026-12-27: two real plays of two minutes recorded as
 * 1.5 s and 3.8 s, with `durationMs` 1000, and zero history writes.
 */
class UnknownDurationPlayTest {
    private val record = Record("r", "Álbum", "Artista", "", ArtKey.Night)
    private fun track(seconds: Int) = Track("ytm:a", "Faixa", record, seconds, listOf("Artista"))

    private fun tracker(seconds: Int) = ListeningSessionTracker().apply {
        begin("queue-1:play:0", track(seconds), startedAtMs = 0L, privateMode = false)
    }

    private fun outcome(seconds: Int, playedMs: Long) = ListeningSessionOutcome(
        entryId = "queue-1:play:0",
        track = track(seconds),
        startedAtMs = 0L,
        firstPlayedAtMs = 0L,
        playedMs = playedMs,
        durationMs = seconds * 1_000L,
        completionRatio = 0f,
        skippedEarly = false,
        privateSession = false,
        recordHistory = true,
        recordStatistics = true,
        playEvent = true,
        earlySkip = false,
        scrobble = false,
        repeated = false,
        audioFromYoutube = true,
        audioFromLocalFile = false
    )

    @Test fun aTrackWithoutDurationStaysOpenInsteadOfClosingAfterOneSecond() {
        val t = tracker(seconds = 0)
        t.onProgress(.01f, playing = true, nowMs = 1_000L)
        t.onProgress(.02f, playing = true, nowMs = 120_000L)
        assertFalse("two minutes of audio must not look like the end of a one-second track", t.reachedThreshold())
        val out = t.finish(nowMs = 120_000L, lastEndedTrackId = null)!!
        assertEquals(119_000L, out.playedMs)
        assertEquals("an unknown duration is not a one-second duration", 0L, out.durationMs)
    }

    @Test fun aKnownDurationStillClosesAtEightyFivePercent() {
        val t = tracker(seconds = 200)
        t.onProgress(.01f, playing = true, nowMs = 1_000L)
        t.onProgress(.90f, playing = true, nowMs = 100_000L)
        assertFalse(t.reachedThreshold())
        t.onProgress(.95f, playing = true, nowMs = 175_000L)
        assertTrue(t.reachedThreshold())
    }

    @Test fun halfAMinuteHeardRegistersAPlayWithNoDurationInTheMetadata() {
        assertTrue(SyncHistoryPolicy.eligible(outcome(seconds = 0, playedMs = 30_000L), syncEnabled = true))
        assertFalse(SyncHistoryPolicy.eligible(outcome(seconds = 0, playedMs = 29_000L), syncEnabled = true))
    }

    @Test fun aKnownLongTrackKeepsTheHalfOrHalfMinuteRule() {
        assertTrue(SyncHistoryPolicy.eligible(outcome(seconds = 200, playedMs = 40_000L), syncEnabled = true))
        assertFalse(SyncHistoryPolicy.eligible(outcome(seconds = 200, playedMs = 20_000L), syncEnabled = true))
    }

    @Test fun aKnownClipIsStillNotWorthAHistoryWrite() {
        assertFalse(SyncHistoryPolicy.eligible(outcome(seconds = 20, playedMs = 20_000L), syncEnabled = true))
    }

    @Test fun thePlayersOwnDurationBeatsTheMissingMetadata() {
        val t = tracker(seconds = 0)
        t.onProgress(.01f, playing = true, nowMs = 1_000L, durationMs = 773_000L)
        t.onProgress(.10f, playing = true, nowMs = 60_000L, durationMs = 773_000L)
        assertFalse("85% of 773 s is not 60 s", t.reachedThreshold())
        t.onProgress(.86f, playing = true, nowMs = 700_000L, durationMs = 773_000L)
        assertTrue(t.reachedThreshold())
        val out = t.finish(nowMs = 700_000L, lastEndedTrackId = null)!!
        assertEquals("the session reports the length the player knew", 773_000L, out.durationMs)
    }

    @Test fun withoutADurationAnywhereTheFallbacksStillDecide() {
        val t = tracker(seconds = 0)
        t.onProgress(.01f, playing = true, nowMs = 1_000L)
        t.onProgress(.02f, playing = true, nowMs = 40_000L)
        assertFalse(t.reachedThreshold())
        assertEquals(0L, t.finish(nowMs = 40_000L, lastEndedTrackId = null)!!.durationMs)
    }

    @Test fun theScrobblerUsesTheKnownLengthAndFallsBackToFourMinutes() {
        // Known length: half of it, capped at four minutes — unchanged.
        assertTrue(LastFmScrobbler.shouldScrobble(playedMs = 100_000L, durationMs = 200_000L))
        assertFalse(LastFmScrobbler.shouldScrobble(playedMs = 90_000L, durationMs = 200_000L))
        assertFalse("a known clip is still not a scrobble", LastFmScrobbler.shouldScrobble(20_000L, 20_000L))
        // Unknown length: Last.fm's own rule, four minutes heard.
        assertTrue(LastFmScrobbler.shouldScrobble(playedMs = 240_000L, durationMs = 0L))
        assertFalse(LastFmScrobbler.shouldScrobble(playedMs = 239_000L, durationMs = 0L))
    }

    @Test fun theOldGatesStillHold() {
        assertFalse(SyncHistoryPolicy.eligible(outcome(seconds = 0, playedMs = 60_000L), syncEnabled = false))
        assertFalse(
            SyncHistoryPolicy.eligible(
                outcome(seconds = 0, playedMs = 60_000L).copy(privateSession = true),
                syncEnabled = true
            )
        )
        assertFalse(
            SyncHistoryPolicy.eligible(
                outcome(seconds = 0, playedMs = 60_000L).copy(track = Track("local:1", "x", record, 0)),
                syncEnabled = true
            )
        )
    }
}
