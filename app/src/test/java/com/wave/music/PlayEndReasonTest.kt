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
    fun theAutomaticAdvanceIsACompletionOnlyWhenTheEntryWasHeard() {
        // The marker says how the entry left, not whether it was heard. With the numbers behind it,
        // it is a completion even below the ratio that would claim one on its own.
        assertEquals(
            PlayEndReason.COMPLETED,
            endReasonFor(playing(automatic = true), completionRatio = .90f, stamped = null)
        )
        // Without them — a card that carried no duration counts nothing — the honest answer is that
        // nothing observed why: invariant 2 forbids a completion under 0,80.
        assertEquals(
            PlayEndReason.UNKNOWN,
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
    fun theQueueRunningOutIsACompletionOnlyWhenTheEntryWasHeard() {
        val ended = Playback(queue = listOf(track), phase = PlaybackPhase.Ended)
        assertEquals(
            PlayEndReason.COMPLETED,
            endReasonFor(ended, completionRatio = .99f, stamped = null)
        )
        // A seek to the last seconds ends the track in the player and leaves 4 % of listening. The
        // phase alone used to call that a completion, and the row kept `completionRatio = 0,04`.
        assertEquals(
            PlayEndReason.UNKNOWN,
            endReasonFor(ended, completionRatio = .04f, stamped = null)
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
    fun onlyASkipTheListenerMadeCountsAgainstTheTrack() {
        val outcome = earlySkipOutcome()
        assertTrue("pular é rejeição", countsAsRejection(outcome, PlayEndReason.USER_SKIP))
        assertFalse(
            "a fonte que falhou não pode ensinar o ranker a evitar a faixa",
            countsAsRejection(outcome, PlayEndReason.SOURCE_ERROR)
        )
        // Invariant 1: `skippedEarly = 1` implies `endReason = USER_SKIP`, so no other reason may
        // write the column. Leaving early to another queue or another account is not a refusal.
        assertFalse(
            "trocar de fila não é rejeição",
            countsAsRejection(outcome, PlayEndReason.QUEUE_REPLACED)
        )
        assertFalse(countsAsRejection(outcome, PlayEndReason.ACCOUNT_CHANGED))
        assertFalse(countsAsRejection(outcome, PlayEndReason.COMPLETED))
    }
}
