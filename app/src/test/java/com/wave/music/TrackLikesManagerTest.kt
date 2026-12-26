package com.wave.music

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TrackLikesManagerTest {
    private val record = Record("album", "Álbum", "Artista", "", ArtKey.Night)
    private fun track(id: String, title: String = "Faixa") =
        Track(YTM_PREFIX + id, title, record, 200)

    private class Harness(
        val local: MutableSet<String> = mutableSetOf(),
        var active: Boolean = true,
        var generation: Long = 1L,
        val calls: MutableList<Pair<String, Boolean>> = mutableListOf(),
        var warningCount: Int = 0,
        var rate: suspend (Track, Boolean) -> Boolean = { _, _ -> true },
        var page: suspend (CatalogCursor?) -> CatalogResult<Track> = { CatalogResult.Empty }
    ) {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val manager = TrackLikesManager(
            scope = scope,
            localLiked = { local },
            localSet = { key, _, liked ->
                if (liked) local += key else local -= key
            },
            rateRemote = { track, liked ->
                calls += track.id to liked
                rate(track, liked)
            },
            fetchRemotePage = { page(it) },
            accountActive = { active },
            accountGeneration = { generation },
            onWarning = { warningCount++ }
        )
        fun close() = scope.cancel()
    }

    private fun Harness.key(track: Track) = libraryKey(LibraryKind.Track, track.id)

    private fun Harness.load(pages: List<CatalogResult<Track>>) = runBlocking {
        var index = 0
        page = { pages[index++] }
        manager.loadFirstPage()
    }

    /**
     * The counter the cache write is gated on.
     *
     * A seed from disk fills the list and marks it complete without a single request, so a caller
     * that writes the cache whenever the collection is complete renews the TTL on every cold start
     * without ever asking the account — a like made in another client could never show up here.
     */
    @Test fun aSeededCollectionIsNotANetworkRead() {
        val h = Harness()
        val seeded = track("seed")
        assertTrue(h.manager.seedFromCache(listOf(seeded), complete = true))
        assertTrue(runBlocking { h.manager.loadFirstPage() })
        assertEquals(0, h.manager.pagesReadFromNetwork)

        h.page = { CatalogResult.Success(listOf(seeded, track("real")), null) }
        assertTrue(runBlocking { h.manager.loadFirstPage(forceRefresh = true) })
        assertEquals(1, h.manager.pagesReadFromNetwork)
        h.close()
    }

    @Test fun remoteOnlyFirstTapSendsOneRemovalWithoutCreatingALocalFavorite() {        val h = Harness()
        val t = track("a")
        h.rate = { _, _ -> true }
        h.load(listOf(CatalogResult.Success(listOf(t), null)))
        h.manager.toggle(h.key(t), t)
        runBlocking { h.manager.awaitIdle() }
        assertEquals(listOf(t.id to false), h.calls)
        assertTrue(h.local.isEmpty())
        assertTrue(h.manager.remoteTracks.value.isEmpty())
        assertTrue(h.manager.pending.value.isEmpty())
        h.close()
    }

    @Test fun localOnlyAndBothRepresentationsStayConsistent() {
        val one = track("one")
        val both = track("both")
        val h = Harness(local = mutableSetOf(
            libraryKey(LibraryKind.Track, one.id),
            libraryKey(LibraryKind.Track, both.id)
        ))
        h.load(listOf(CatalogResult.Success(listOf(both), null)))
        h.manager.toggle(h.key(one), one)
        h.manager.toggle(h.key(both), both)
        runBlocking { h.manager.awaitIdle() }
        assertEquals(listOf(both.id to false), h.calls)
        assertTrue(h.local.isEmpty())
        assertTrue(h.manager.remoteTracks.value.isEmpty())
        h.close()
    }

    @Test fun newLikeAddsLocalAndRemoteAndFailureRevertsOnlyTheCurrentOperation() {
        val t = track("new")
        val h = Harness()
        h.rate = { _, _ -> false }
        h.load(listOf(CatalogResult.Empty))
        h.manager.toggle(h.key(t), t)
        runBlocking { h.manager.awaitIdle() }
        assertEquals(listOf(t.id to true), h.calls)
        assertTrue(h.local.isEmpty())
        assertTrue(h.manager.remoteTracks.value.isEmpty())
        assertTrue(h.manager.pending.value.isEmpty())
        assertEquals(1, h.warningCount)
        h.close()
    }

    @Test fun localBehaviorWithoutAccountDoesNotCallRemote() {
        val t = track("local")
        val h = Harness(active = false)
        h.load(listOf(CatalogResult.Empty))
        h.manager.toggle(h.key(t), t)
        runBlocking { h.manager.awaitIdle() }
        assertTrue(h.calls.isEmpty())
        assertTrue(t.id in h.local.map { it.removePrefix("track:") })
        h.close()
    }

    @Test fun doubleTapSerializesAndKeepsTheFinalIntent() = runBlocking {
        val t = track("double")
        val gate = CompletableDeferred<Boolean>()
        val h = Harness()
        var calls = 0
        h.rate = { _, wanted ->
            calls++
            if (calls == 1) gate.await() else wanted
        }
        h.load(listOf(CatalogResult.Success(listOf(t), null)))
        // Start from a remote-only like; the first tap removes, the second re-adds.
        h.manager.toggle(h.key(t), t)
        h.manager.toggle(h.key(t), t)
        assertEquals(1, h.calls.size)
        gate.complete(false)
        h.manager.awaitIdle()
        assertTrue(h.manager.pending.value.isEmpty())
        assertEquals(listOf(t.id to false), h.calls)
        assertTrue(h.manager.remoteTracks.value.any { it.id == t.id })
        assertTrue(h.local.isEmpty())
        h.close()
    }

    @Test fun secondPageIsLoadedOnDemandAndDeduplicated() = runBlocking {
        val one = track("one")
        val two = track("two")
        val h = Harness()
        val cursor = CatalogCursor("page-2")
        var page = 0
        h.page = { requested ->
            page++
            if (requested == null) CatalogResult.Success(listOf(one), cursor)
            else CatalogResult.Success(listOf(one, two), null)
        }
        assertTrue(h.manager.loadFirstPage())
        assertEquals(listOf(one.id), h.manager.remoteTracks.value.map { it.id })
        assertEquals(1, page)
        assertTrue(h.manager.ensureRemoteComplete())
        assertEquals(listOf(one.id, two.id), h.manager.remoteTracks.value.map { it.id })
        assertEquals(2, page)
        h.close()
    }

    @Test fun incompletePagePreservesKnownTracksAndRepeatedCursorStops() = runBlocking {
        val one = track("one")
        val two = track("two")
        val h = Harness()
        var first = true
        h.page = { requested ->
            if (requested == null) {
                first = false
                CatalogResult.Success(listOf(one, two), null)
            } else error("no continuation expected")
        }
        assertTrue(h.manager.loadFirstPage())
        // A forced first page that is incomplete must not erase the still-known second track.
        var second = 0
        h.page = { requested ->
            if (requested == null) CatalogResult.Success(listOf(one), CatalogCursor("p2"))
            else if (second++ == 0) CatalogResult.Success(listOf(one), CatalogCursor("p2"))
            else CatalogResult.Success(listOf(two), null)
        }
        assertTrue(h.manager.loadFirstPage(forceRefresh = true))
        assertEquals(listOf(one.id, two.id), h.manager.remoteTracks.value.map { it.id })
        assertEquals(2, h.manager.remoteTracks.value.size)
        h.close()
    }

    @Test fun repeatedContinuationCursorDoesNotResurrectOrLoop() = runBlocking {
        val one = track("one")
        val two = track("two")
        val h = Harness()
        var calls = 0
        h.page = { requested ->
            calls++
            if (requested == null) CatalogResult.Success(listOf(one), CatalogCursor("same"))
            else CatalogResult.Success(listOf(two), CatalogCursor("same"))
        }
        assertTrue(h.manager.loadFirstPage())
        assertFalse(h.manager.ensureRemoteComplete())
        assertEquals(2, calls)
        assertEquals(listOf(one.id, two.id), h.manager.remoteTracks.value.map { it.id })
        h.close()
    }

    @Test fun aFailedPageKeepsPartialResultsAndCanResume() = runBlocking {
        val one = track("one")
        val two = track("two")
        val h = Harness()
        var fail = true
        h.page = { requested ->
            if (requested == null) CatalogResult.Success(listOf(one), CatalogCursor("p2"))
            else if (fail) {
                fail = false
                CatalogResult.Offline
            } else CatalogResult.Success(listOf(two), null)
        }
        assertTrue(h.manager.loadFirstPage())
        assertFalse(h.manager.ensureRemoteComplete())
        assertEquals(listOf(one.id), h.manager.remoteTracks.value.map { it.id })
        assertTrue(h.manager.ensureRemoteComplete())
        assertEquals(listOf(one.id, two.id), h.manager.remoteTracks.value.map { it.id })
        h.close()
    }

    @Test fun aRemovalConfirmedBeforeARefreshWinsOverTheDelayedSnapshot() = runBlocking {
        val t = track("race")
        val gate = CompletableDeferred<CatalogResult<Track>>()
        val h = Harness()
        var useGate = false
        h.page = { if (useGate) gate.await() else CatalogResult.Success(listOf(t), null) }
        assertTrue(h.manager.loadFirstPage())
        useGate = true
        val refresh = async { h.manager.loadFirstPage(forceRefresh = true) }
        h.manager.toggle(h.key(t), t)
        gate.complete(CatalogResult.Success(listOf(t), null))
        refresh.await()
        h.manager.awaitIdle()
        assertTrue(
            "a delayed library read must not bring the removed track back",
            h.manager.remoteTracks.value.none { it.id == t.id }
        )
        assertEquals(listOf(t.id to false), h.calls)
        h.close()
    }

    @Test fun accountSwitchDropsAnOldGenerationReadAndRestartUsesFreshState() = runBlocking {
        val old = track("old")
        val fresh = track("fresh")
        val h = Harness()
        val gate = CompletableDeferred<CatalogResult<Track>>()
        h.page = { gate.await() }
        val oldLoad = async(start = CoroutineStart.UNDISPATCHED) { h.manager.loadFirstPage() }
        h.generation = 2L
        h.manager.resetRemote()
        gate.complete(CatalogResult.Success(listOf(old), null))
        oldLoad.await()
        assertTrue(h.manager.remoteTracks.value.isEmpty())
        h.page = { CatalogResult.Success(listOf(fresh), null) }
        assertTrue(h.manager.loadFirstPage())
        assertEquals(listOf(fresh.id), h.manager.remoteTracks.value.map { it.id })

        val restarted = Harness(active = true, generation = 2L)
        restarted.page = { CatalogResult.Success(listOf(fresh), null) }
        assertTrue(restarted.manager.loadFirstPage())
        assertTrue(restarted.manager.remoteTracks.value.any { it.id == fresh.id })
        h.close()
        restarted.close()
    }
}
