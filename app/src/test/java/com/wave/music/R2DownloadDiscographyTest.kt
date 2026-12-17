package com.wave.music

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class R2DownloadDiscographyTest {
    @Test fun realModeUsesRealDownloadLabels() {
        assertEquals(R.string.offline_cancel_download, downloadActionLabelRes(true, true, false))
        assertEquals(R.string.remove_download, downloadActionLabelRes(true, false, true))
        assertEquals(R.string.download_track, downloadActionLabelRes(true, false, false))
        assertEquals(R.string.filter_downloaded, downloadBadgeLabelRes(true))
    }

    @Test fun simulatedModeNeverPromisesOffline() {
        assertEquals(R.string.offline_cancel_download, downloadActionLabelRes(false, true, false))
        assertEquals(R.string.remove_simulated_download, downloadActionLabelRes(false, false, true))
        assertEquals(R.string.simulate_download, downloadActionLabelRes(false, false, false))
        assertEquals(R.string.simulated_download, downloadBadgeLabelRes(false))
    }

    @Test fun albumPageNeverShowsTheDiscographyNotice() {
        assertNull(discographyNoticeRes(artist = false, loading = false, hasTracks = true, albumsEmpty = true, failed = false))
        assertNull(discographyNoticeRes(artist = false, loading = false, hasTracks = true, albumsEmpty = true, failed = true))
    }

    @Test fun artistPageDistinguishesEmptyFromFailure() {
        assertEquals(R.string.discography_empty,
            discographyNoticeRes(artist = true, loading = false, hasTracks = true, albumsEmpty = true, failed = false))
        assertEquals(R.string.discography_unavailable,
            discographyNoticeRes(artist = true, loading = false, hasTracks = true, albumsEmpty = true, failed = true))
        assertNull(discographyNoticeRes(artist = true, loading = true, hasTracks = true, albumsEmpty = true, failed = true))
        assertNull(discographyNoticeRes(artist = true, loading = false, hasTracks = false, albumsEmpty = true, failed = true))
    }
}
