package com.wave.music

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.assertNotEquals
import org.junit.Test

class PlaybackFailureControlTest {
    @Test fun failedAudioOffersRetryInsteadOfPlainPlay() {
        assertEquals(R.string.retry, playbackToggleLabelRes(playing = false, failed = true))
        assertEquals(R.string.pause, playbackToggleLabelRes(playing = true, failed = false))
        assertEquals(R.string.play, playbackToggleLabelRes(playing = false, failed = false))
        assertNotEquals(R.string.play, playbackToggleLabelRes(playing = false, failed = true))
    }

    @Test fun playerFeedbackDistinguishesFailureReconnectAndIntentionalPause() {
        assertEquals(R.string.playback_interrupted, playerFeedbackRes(PlaybackPhase.Failed, false))
        assertEquals(R.string.playback_interrupted, playerFeedbackRes(PlaybackPhase.Failed, true))
        assertEquals(R.string.reconnecting, playerFeedbackRes(PlaybackPhase.Buffering, true))
        assertNull(playerFeedbackRes(PlaybackPhase.Paused, true))
        assertNull(playerFeedbackRes(PlaybackPhase.Playing, false))
    }

    @Test fun emptyQueueOffersSimilarOnlyForEligibleOnlineTracks() {
        val local = Catalog.tracks.first().copy(id = "local:test")
        val online = local.copy(id = "${YTM_PREFIX}test")
        val podcast = online.copy(id = "${YTM_PREFIX}podcast", isPodcast = true)
        assertFalse(queueMayOfferSimilar(local, true, false, true))
        assertFalse(queueMayOfferSimilar(online, true, true, true))
        assertFalse(queueMayOfferSimilar(online, true, false, false))
        assertFalse(queueMayOfferSimilar(online, false, false, true))
        assertFalse(queueMayOfferSimilar(podcast, true, false, true))
        assertTrue(queueMayOfferSimilar(online, true, false, true))
    }

    @Test fun collectionFailureIsNotSilentlyShownAsAPartialList() {
        assertEquals(R.string.ai_error_generic, collectionFailureBodyRes(entriesLoaded = false))
        assertEquals(R.string.track_detail_unavailable, collectionFailureBodyRes(entriesLoaded = true))
        assertNotEquals(collectionFailureBodyRes(false), collectionFailureBodyRes(true))
    }
}
