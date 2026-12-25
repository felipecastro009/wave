package com.wave.music

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Seeding the liked pages from disk, which is where the cold start stopped paying for the whole
 * pagination. The dangerous part is the refresh that follows: a seed must never pass for a sweep
 * that ran, or the reconciliation would keep only what the first page brought.
 */
class LikedTracksSeedTest {
    private val record = Record("album", "Álbum", "Artista", "", ArtKey.Night)
    private fun track(id: String) = Track(YTM_PREFIX + id, "Faixa $id", record, 200)

    private class Harness {
        var pageRequests = 0
        val fetched = listOf(track0("p1"))
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val manager = TrackLikesManager(
            scope = scope,
            localLiked = { emptySet() },
            localSet = { _, _, _ -> },
            rateRemote = { _, _ -> true },
            fetchRemotePage = {
                pageRequests++
                CatalogResult.Success(fetched, null)
            },
            accountActive = { true },
            accountGeneration = { 1L }
        )
        fun close() = scope.cancel()
    }

    // The harness builds its own track so it does not depend on the outer instance state.
    private companion object {
        val record0 = Record("album", "Álbum", "Artista", "", ArtKey.Night)
        fun track0(id: String) = Track(YTM_PREFIX + id, "Faixa $id", record0, 200)
    }

    @Test fun aFreshSeedShowsTheRowsWithoutAnyRequest() {
        val h = Harness()
        val rows = listOf(track("a"), track("b"))
        assertTrue(h.manager.seedFromCache(rows, complete = true))
        assertEquals(listOf("ytm:a", "ytm:b"), h.manager.remoteTracks.value.map(Track::id))
        assertTrue(h.manager.complete.value)
        // The whole point: a fresh entry is not allowed to cost a page.
        assertTrue(runBlocking { h.manager.ensureRemoteComplete() })
        assertEquals(0, h.pageRequests)
        h.close()
    }

    @Test fun aStaleSeedShowsTheRowsButStillReadsThePages() {
        val h = Harness()
        assertTrue(h.manager.seedFromCache(listOf(track("a")), complete = false))
        // The rows are on screen immediately…
        assertEquals(listOf("ytm:a"), h.manager.remoteTracks.value.map(Track::id))
        // …but the collection is not claimed as complete, so the next reader goes to the network.
        assertFalse(h.manager.complete.value)
        assertTrue(runBlocking { h.manager.ensureRemoteComplete() })
        assertTrue(h.pageRequests > 0)
        h.close()
    }

    @Test fun aSeedNeverReplacesWhatARequestAlreadyBrought() {
        val h = Harness()
        runBlocking { h.manager.ensureRemoteComplete() }
        assertEquals(listOf("ytm:p1"), h.manager.remoteTracks.value.map(Track::id))
        assertFalse(h.manager.seedFromCache(listOf(track("cached")), complete = true))
        assertEquals(listOf("ytm:p1"), h.manager.remoteTracks.value.map(Track::id))
        h.close()
    }

    @Test fun aSignedOutAccountIsNotSeeded() {
        val h = Harness()
        val signedOut = TrackLikesManager(
            scope = h.scope,
            localLiked = { emptySet() },
            localSet = { _, _, _ -> },
            rateRemote = { _, _ -> true },
            fetchRemotePage = { CatalogResult.Empty },
            accountActive = { false },
            accountGeneration = { 1L }
        )
        assertFalse(signedOut.seedFromCache(listOf(track("a")), complete = true))
        assertTrue(signedOut.remoteTracks.value.isEmpty())
        h.close()
    }
}
