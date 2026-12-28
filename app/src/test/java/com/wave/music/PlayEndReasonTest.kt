package com.wave.music

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Why an entry ended, decided from what the state and the caller know.
 *
 * The distinction the phase exists to create is here: before these columns a natural end, an advance
 * at 90 % and a source failure at 95 % left the same row behind. Each test below is one of those
 * cases, plus the rule that keeps a failure from becoming a rejection.
 */
class PlayEndReasonTest {
    private val record = Record("r", "Álbum", "Artista", "", ArtKey.Night)
    private val track = Track("ytm:a", "Faixa", record, 200, listOf("Artista"))

    private fun playing(automatic: Boolean? = null) = Playback(
        queue = listOf(track),
        phase = PlaybackPhase.Playing,
        advancedAutomatically = automatic
    )

    /** Five seconds of a two-hundred-second track: inside the failure window, under half. */
    private fun earlySkipOutcome(): ListeningSessionOutcome {
        val tracker = ListeningSessionTracker().apply {
            begin("queue-1:play:0", track, startedAtMs = 1_000L, privateMode = false)
        }
        tracker.onProgress(.01f, playing = true, nowMs = 1_000L)
        tracker.onProgress(.02f, playing = true, nowMs = 6_000L)
        return tracker.finish(nowMs = 6_000L, lastEndedTrackId = null)!!
    }

    @Test
    fun theAutomaticAdvanceIsACompletion() {
        // A ratio of zero on purpose: the card carried no duration, the entry counted nothing, and the
        // engine still knows the track ended. If this test is green only through the ratio fallback,
        // it is not testing the marker at all.
        assertEquals(
            PlayEndReason.COMPLETED,
            endReasonFor(playing(automatic = true), completionRatio = 0f, stamped = null)
        )
        assertEquals(
            "a razão entra só como reserva, quando o marcador não chegou",
            PlayEndReason.COMPLETED,
            endReasonFor(playing(automatic = null), completionRatio = .99f, stamped = null)
        )
    }

    @Test
    fun aManualAdvanceNearTheEndIsNotACompletion() {
        // 99 % of the track and still a skip: the ratio cannot tell this from the track ending, which
        // is exactly why the caller stamps it.
        assertEquals(
            PlayEndReason.USER_SKIP,
            endReasonFor(playing(automatic = false), completionRatio = .99f, stamped = PlayEndReason.USER_SKIP)
        )
    }

    @Test
    fun theQueueRunningOutIsACompletion() {
        // Also with a ratio the fallback would refuse: what says the queue ended is the phase.
        val ended = Playback(queue = listOf(track), phase = PlaybackPhase.Ended)
        assertEquals(
            PlayEndReason.COMPLETED,
            endReasonFor(ended, completionRatio = 0f, stamped = null)
        )
    }

    @Test
    fun aFailedEntryIsASourceError() {
        val failed = Playback(queue = listOf(track), phase = PlaybackPhase.Failed)
        assertEquals(
            PlayEndReason.SOURCE_ERROR,
            endReasonFor(failed, completionRatio = .03f, stamped = null)
        )
    }

    @Test
    fun theAccountChangeWinsOverTheState() {
        val failed = Playback(queue = listOf(track), phase = PlaybackPhase.Failed)
        assertEquals(
            PlayEndReason.ACCOUNT_CHANGED,
            endReasonFor(failed, completionRatio = .03f, stamped = PlayEndReason.ACCOUNT_CHANGED)
        )
    }

    @Test
    fun anEntryThatLeftWithoutAReasonIsUnknown() {
        assertEquals(
            PlayEndReason.UNKNOWN,
            endReasonFor(playing(automatic = false), completionRatio = .4f, stamped = null)
        )
    }

    @Test
    fun aFailedSourceIsNotTheListenerRejectingTheTrack() {
        val outcome = earlySkipOutcome()
        assertTrue("sem a falha, o mesmo evento é rejeição", countsAsRejection(outcome, PlayEndReason.UNKNOWN))
        assertFalse(
            "a fonte que falhou não pode ensinar o ranker a evitar a faixa",
            countsAsRejection(outcome, PlayEndReason.SOURCE_ERROR)
        )
    }
}
