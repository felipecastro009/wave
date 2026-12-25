package com.wave.music

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The catch-up at app open. It is the composition of two production pieces — what a like still
 * needs and the queue that deduplicates — so these tests drive exactly what the model runs, and
 * check the promise: it queues only what is missing, and running it twice queues nothing twice.
 */
class LikesOfflineCatchUpTest {
    private val record = Record("album", "Álbum", "Artista", "", ArtKey.Night)
    private fun track(id: String, available: Boolean = true) =
        Track(YTM_PREFIX + id, "Faixa $id", record, 200, available = available)

    /** What `MusicModel.startLikesOfflineBatch` does once the collection is known to be complete. */
    private fun catchUp(liked: List<Track>, downloaded: Set<String>, queue: LikesOfflineQueue) {
        queue.offer(LikesOfflinePolicy.missingLikes(liked, downloaded))
    }

    @Test fun theCatchUpQueuesOnlyWhatIsMissing() {
        val liked = listOf(track("a"), track("b"), track("c"), track("d", available = false))
        val queue = LikesOfflineQueue()
        catchUp(liked, setOf("ytm:a"), queue)
        assertEquals(listOf("ytm:b", "ytm:c"), queue.drain().map(Track::id))
    }

    @Test fun aSecondCatchUpInTheSameRunAddsNothing() {
        val liked = listOf(track("a"), track("b"))
        val queue = LikesOfflineQueue()
        catchUp(liked, emptySet(), queue)
        catchUp(liked, emptySet(), queue)
        assertEquals(2, queue.size())
        assertEquals(listOf("ytm:a", "ytm:b"), queue.drain().map(Track::id))
        // Nothing left, so a third pass has nothing to hand the download loop.
        catchUp(emptyList(), emptySet(), queue)
        assertTrue(queue.drain().isEmpty())
    }

    @Test fun anAlreadyCompleteCollectionLeavesTheQueueEmpty() {
        val liked = listOf(track("a"), track("b"))
        val queue = LikesOfflineQueue()
        catchUp(liked, setOf("ytm:a", "ytm:b"), queue)
        assertEquals(0, queue.size())
    }

    @Test fun withTheModeOffTheCatchUpNeverGetsThatFar() {
        // The model reads the mode before asking for the collection and for the connection, so this
        // is the decision that stops a catch-up from touching the queue or the network at all.
        assertEquals(
            LikesOfflineStart.Disabled,
            LikesOfflinePolicy.batchBlocker(false, LikesOfflineNetwork.Local, listComplete = true)
        )
        assertEquals(0, LikesOfflinePolicy.missingLikes(emptyList(), emptySet()).size)
    }
}
