package com.wave.music

import org.junit.Assert.assertEquals
import org.junit.Test

class DurationIdentityTest {
    @Test fun metadataSecondsWinWhenValid() {
        assertEquals(212, currentTrackDurationSeconds(212, 200, staleTransportSeconds = 180))
        assertEquals(212, currentTrackDurationSeconds(212, 0, staleTransportSeconds = 180))
    }

    @Test fun staleTransportDurationIsRejected() {
        assertEquals(0, currentTrackDurationSeconds(0, 200, staleTransportSeconds = 200))
    }

    @Test fun aNewTransportDurationIsAcceptedWhenMetadataIsUnknown() {
        assertEquals(241, currentTrackDurationSeconds(0, 241, staleTransportSeconds = 200))
        assertEquals(0, currentTrackDurationSeconds(0, 0, staleTransportSeconds = 200))
    }

    @Test fun artworkDecodeSizeDependsOnlyOnTheDestinationWidth() {
        assertEquals(544, artworkRequestSize(400f))
        assertEquals(960, artworkRequestSize(900f))
        assertEquals(1080, artworkRequestSize(1080f))
    }

    @Test fun durationIsOnlyUsedForItsOwnTrack() {
        assertEquals(241, durationForTrack("new", "new", 241, 200))
        assertEquals(200, durationForTrack("new", "old", 241, 200))
        assertEquals(200, durationForTrack("new", "new", 0, 200))
        assertEquals(0, durationForTrack("new", "old", 241, 0))
    }
}
