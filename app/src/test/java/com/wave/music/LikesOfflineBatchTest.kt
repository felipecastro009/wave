package com.wave.music

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The batch of the liked collection: it only starts from a complete list, on a local connection,
 * with the mode on — and it never asks for a track that already has a file or cannot be fetched.
 */
class LikesOfflineBatchTest {
    private val record = Record("album", "Álbum", "Artista", "", ArtKey.Night)
    private fun track(id: String, available: Boolean = true) =
        Track(YTM_PREFIX + id, "Faixa $id", record, 200, available = available)

    @Test fun aStoppedBatchOwesOnlyWhatWasNotAttemptedAndIsStillWorthIt() {
        val a = track("a")
        val cancelled = track("b")
        val already = track("c")
        val unavailable = track("d", available = false)
        val pending = track("e")
        val ordered = listOf(a, cancelled, already, unavailable, pending)

        // From the interrupted track on: it is owed. Everything after it that was cancelled, already
        // downloaded or cannot be fetched is not — putting those back made a cancelled batch return
        // by itself at the next Wi-Fi, and put a track the account no longer offers in the queue
        // forever.
        assertEquals(
            listOf(a, pending),
            leftoverAfterBatch(
                ordered,
                from = 0,
                isDownloaded = { it == already.id },
                isCancelled = { it == cancelled.id }
            )
        )
        // The same call from the interrupted track itself keeps it and drops the rest.
        assertEquals(
            listOf(pending),
            leftoverAfterBatch(
                ordered,
                from = 4,
                isDownloaded = { false },
                isCancelled = { false }
            )
        )
        assertTrue(
            "nada depois do fim",
            leftoverAfterBatch(ordered, from = ordered.size, isDownloaded = { false }, isCancelled = { false }).isEmpty()
        )
    }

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
    }

    @Test
    fun anEmptyQueueOnlyServesTheRequestItDrained() {
        // The collection was asked for and put in the queue: draining it is the delivery.
        assertEquals(
            LikesOfflinePhase.IDLE,
            phaseForEmptyQueue(collectionRequested = true, collectionEnqueued = true)
        )
        // Asked for while the liked list was still loading: nothing was enqueued for the collection,
        // so an empty queue is not a delivery. Reading it as one cancelled the request silently.
        assertEquals(
            LikesOfflinePhase.WAITING_LIST,
            phaseForEmptyQueue(collectionRequested = true, collectionEnqueued = false)
        )
        // Nothing was asked for: an empty queue is just an empty queue.
        assertEquals(
            LikesOfflinePhase.IDLE,
            phaseForEmptyQueue(collectionRequested = false, collectionEnqueued = true)
        )
        assertEquals(
            LikesOfflinePhase.IDLE,
            phaseForEmptyQueue(collectionRequested = false, collectionEnqueued = false)
        )
    }

    @Test
    fun theCollectionIsOnlyServedWhenItWasTheCollectionThatDrained() {
        // A like in the queue is not the collection. Asking again was gated on the queue being
        // empty, so the batch drained that one like and the card waited, for good, for a list that
        // had already arrived.
        assertTrue(collectionNeedsAsking(collectionRequested = true, collectionEnqueued = false))
        assertFalse(collectionNeedsAsking(collectionRequested = true, collectionEnqueued = true))
        assertFalse(collectionNeedsAsking(collectionRequested = false, collectionEnqueued = false))
        assertFalse(collectionNeedsAsking(collectionRequested = false, collectionEnqueued = true))
    }
}
