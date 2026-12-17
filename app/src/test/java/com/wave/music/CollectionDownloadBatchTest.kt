package com.wave.music

import org.junit.Assert.assertEquals
import org.junit.Test

class CollectionDownloadBatchTest {
    @Test fun allPagesContributeEligibleTracksOnce() {
        val base = Catalog.tracks.first()
        val entries = buildList {
            for (page in 0 until 3) for (index in 0 until 10) {
                val id = "batch-$page-$index"
                add(TrackEntry("entry-$id", base.copy(id = id, available = (page * 10 + index) % 7 != 0)))
            }
            // A duplicate page entry must not be downloaded twice.
            add(TrackEntry("entry-batch-0-0", base.copy(id = "batch-0-0", available = true)))
        }
        val eligible = eligibleDownloadTracks(entries)
        assertEquals(26, eligible.size)
        assertEquals(eligible.size, eligible.distinctBy(Track::id).size)
        assertEquals(30, entries.map(TrackEntry::track).distinctBy(Track::id).size)
    }
}
