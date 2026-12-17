package com.wave.music

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CollectionPageLoadTest {
    private val base = Catalog.tracks.first()
    private fun entry(id: String) = TrackEntry("entry-$id", base.copy(id = id))
    private fun entries(page: Int, count: Int = 10) = (0 until count).map { entry("p$page-$it") }
    private fun page(name: String, entries: List<TrackEntry>, next: String?) = CatalogResult.Success(
        listOf(RemotePlaylist(Record("playlist", name, "Artist", "", ArtKey.Night), entries)), next?.let(::CatalogCursor)
    )

    @Test fun resolvesThreePagesAndReportsCompleteWithoutDuplicates() = runBlocking {
        val calls = mutableListOf<String>()
        val result = loadRemainingCollectionPages("id", entries(0), CatalogCursor("t1")) { cursor ->
            calls += cursor.token
            when (cursor.token) {
                "t1" -> page("P", entries(1), "t2")
                "t2" -> page("P", entries(2), null)
                else -> error("unexpected cursor")
            }
        }
        assertEquals(30, result.entries.size)
        assertEquals(30, result.entries.map { it.id }.distinct().size)
        assertTrue(result.complete)
        assertFalse(result.failed)
        assertEquals(listOf("t1", "t2"), calls)
    }

    @Test fun failureOnTheSecondPageKeepsACursorForRetry() = runBlocking {
        val result = loadRemainingCollectionPages("id", entries(0), CatalogCursor("t1")) { cursor ->
            when (cursor.token) {
                "t1" -> page("P", entries(1), "t2")
                "t2" -> CatalogResult.Offline
                else -> error("unexpected cursor")
            }
        }
        assertEquals(20, result.entries.size)
        assertEquals("t2", result.cursor?.token)
        assertFalse(result.complete)
        assertTrue(result.failed)

        val retry = loadRemainingCollectionPages("id", result.entries, result.cursor) { cursor ->
            page("P", entries(2), null)
        }
        assertEquals(30, retry.entries.size)
        assertEquals(30, retry.entries.map { it.id }.distinct().size)
        assertTrue(retry.complete)
        assertFalse(retry.failed)
    }

    @Test fun cancellationIsNotTurnedIntoAPartialResult() = runBlocking {
        var cancelled = false
        try {
            loadRemainingCollectionPages("id", entries(0), CatalogCursor("t1")) { throw CancellationException("leave") }
        } catch (_: CancellationException) {
            cancelled = true
        }
        assertTrue(cancelled)
    }
}
