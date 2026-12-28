package com.wave.music

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The milestone and the close, kept apart.
 *
 * Before this split the milestone *was* the close: once an entry was heard through, `flushed` was
 * true and every report after it was dropped, so a natural end, an advance at 90 % and a source
 * failure at 95 % left exactly the same row behind — no way to tell them apart, and no number to
 * learn from. These tests pin the two facts: the milestone publishes once and does not stop the
 * clock; the close stops it and still returns the final numbers.
 */
class SessionLifecycleTest {
    private val record = Record("r", "Álbum", "Artista", "", ArtKey.Night)
    private val track = Track("ytm:a", "Faixa", record, 200, listOf("Artista"))

    private fun tracker() = ListeningSessionTracker().apply {
        begin("queue-1:play:0", track, startedAtMs = 1_000L, privateMode = false)
    }

    /** Plays the entry to 170 s of a 200 s track — exactly 85 %, the milestone. */
    private fun ListeningSessionTracker.playToTheMilestone() {
        onProgress(.01f, playing = true, nowMs = 1_000L)
        onProgress(.90f, playing = true, nowMs = 171_000L)
    }

    @Test
    fun theEntryKeepsBeingObservedAfterTheMilestone() {
        val tracker = tracker()
        tracker.playToTheMilestone()
        val milestone = tracker.takeMilestone(nowMs = 171_000L, lastEndedTrackId = null)!!
        assertEquals(170_000L, milestone.playedMs)
        assertTrue("no marco, todo o áudio tinha vindo do YouTube", milestone.audioFromYoutube)

        // The source falls back after the milestone. On the old single-flag tracker this report was
        // dropped, and the entry went on claiming every second had come from the account — which is
        // the fact the close needs and could never see.
        tracker.onAudioProvider(track.id, AudioSourceId.Qobuz, nowMs = 180_000L)
        tracker.onProgress(.95f, playing = true, nowMs = 190_000L)
        val close = tracker.finish(nowMs = 190_000L, lastEndedTrackId = null)!!

        assertFalse("o encerramento tem de ver a fonte que terminou a entrada", close.audioFromYoutube)
        assertTrue("e o tempo que ela forneceu", close.otherPlayedMs > 0L)
        assertEquals(189_000L, close.playedMs)
    }

    @Test
    fun theMilestoneIsTakenOnlyOnce() {
        val tracker = tracker()
        tracker.playToTheMilestone()

        assertNotNull(tracker.takeMilestone(nowMs = 171_000L, lastEndedTrackId = null))
        assertNull("o marco não pode se repetir a cada progresso", tracker.takeMilestone(172_000L, null))
        assertFalse("e o coletor não é chamado de novo", tracker.reachedThreshold())
        assertTrue(tracker.milestoneTaken)

        assertNotNull("o encerramento continua acontecendo depois do marco", tracker.finish(180_000L, null))
        assertNull("mas ele também acontece uma vez só", tracker.finish(181_000L, null))
    }

    @Test
    fun anEntryClosedBeforeTheMilestoneStillPublishesOnce() {
        val tracker = tracker()
        tracker.onProgress(.05f, playing = true, nowMs = 1_000L)
        tracker.onProgress(.10f, playing = true, nowMs = 6_000L)

        val close = tracker.finish(nowMs = 6_000L, lastEndedTrackId = null)!!
        assertFalse("sem marco, é o encerramento quem publica", tracker.milestoneTaken)
        assertEquals(5_000L, close.playedMs)
        assertNull(tracker.finish(7_000L, null))
    }

    @Test
    fun aPrivateToggleAfterTheMilestoneDoesNotRewriteWhatWasPublished() {
        val tracker = tracker()
        tracker.playToTheMilestone()
        tracker.takeMilestone(nowMs = 171_000L, lastEndedTrackId = null)

        // The entry already reached its destinations as a public play; the account was told. Marking
        // it private afterwards would describe a different entry than the one that was published.
        tracker.onPrivateModeChanged(true)
        val close = tracker.finish(200_000L, null)!!

        assertFalse(close.privateSession)
        assertTrue(close.recordHistory)
    }
}
