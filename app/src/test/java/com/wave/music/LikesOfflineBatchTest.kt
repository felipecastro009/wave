package com.wave.music

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * The batch of the liked collection: it only starts from a complete list, on a local connection,
 * with the mode on — and it never asks for a track that already has a file or cannot be fetched.
 */
class LikesOfflineBatchTest {
    private val record = Record("album", "Álbum", "Artista", "", ArtKey.Night)
    private fun track(id: String, available: Boolean = true) =
        Track(YTM_PREFIX + id, "Faixa $id", record, 200, available = available)

    @Test fun theBatchWaitsForTheModeTheConnectionAndTheCompleteList() {
        assertNull(
            LikesOfflinePolicy.batchBlocker(true, LikesOfflineNetwork.Local, listComplete = true)
        )
        assertEquals(
            LikesOfflineStart.Disabled,
            LikesOfflinePolicy.batchBlocker(false, LikesOfflineNetwork.Local, listComplete = true)
        )
        assertEquals(
            LikesOfflineStart.NotOnWifi,
            LikesOfflinePolicy.batchBlocker(true, LikesOfflineNetwork.Metered, listComplete = true)
        )
        assertEquals(
            LikesOfflineStart.NotOnWifi,
            LikesOfflinePolicy.batchBlocker(true, LikesOfflineNetwork.Offline, listComplete = true)
        )
        // A list still paginating would promise a size it cannot honour, and would miss likes.
        assertEquals(
            LikesOfflineStart.IncompleteList,
            LikesOfflinePolicy.batchBlocker(true, LikesOfflineNetwork.Local, listComplete = false)
        )
        // The mode is reported before the list, which is the order the person can act on.
        assertEquals(
            LikesOfflineStart.Disabled,
            LikesOfflinePolicy.batchBlocker(false, LikesOfflineNetwork.Offline, listComplete = false)
        )
    }

    @Test fun theBatchSkipsDownloadedAndUnavailableLikes() {
        val liked = listOf(
            track("a"),
            track("b"),
            track("c", available = false),
            track("d"),
            // The same track can appear twice when a local favorite and an account like coincide.
            track("a")
        )
        val downloaded = setOf("ytm:d")
        val batch = LikesOfflinePolicy.missingLikes(liked, downloaded)
        assertEquals(listOf("ytm:a", "ytm:b"), batch.map(Track::id))
    }

    @Test fun aFullyDownloadedCollectionHasNothingToAskFor() {
        val liked = listOf(track("a"), track("b"))
        val batch = LikesOfflinePolicy.missingLikes(liked, setOf("ytm:a", "ytm:b"))
        assertEquals(0, batch.size)
    }

    @Test fun anEmptyCollectionNeverStartsABatch() {
        assertNull(LikesOfflinePolicy.batchBlocker(true, LikesOfflineNetwork.Local, listComplete = true))
        assertEquals(0, LikesOfflinePolicy.missingLikes(emptyList(), emptySet()).size)
        assertEquals("0 MB", LikesOfflinePolicy.sizeLabel(0, java.util.Locale.US))
    }
}
