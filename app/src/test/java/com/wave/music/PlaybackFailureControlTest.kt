package com.wave.music

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

class PlaybackFailureControlTest {
    @Test fun failedAudioOffersRetryInsteadOfPlainPlay() {
        assertEquals(R.string.retry, playbackToggleLabelRes(playing = false, failed = true))
        assertEquals(R.string.pause, playbackToggleLabelRes(playing = true, failed = false))
        assertEquals(R.string.play, playbackToggleLabelRes(playing = false, failed = false))
        assertNotEquals(R.string.play, playbackToggleLabelRes(playing = false, failed = true))
    }

    @Test fun collectionFailureIsNotSilentlyShownAsAPartialList() {
        assertEquals(R.string.ai_error_generic, collectionFailureBodyRes(entriesLoaded = false))
        assertEquals(R.string.track_detail_unavailable, collectionFailureBodyRes(entriesLoaded = true))
        assertNotEquals(collectionFailureBodyRes(false), collectionFailureBodyRes(true))
    }
}
