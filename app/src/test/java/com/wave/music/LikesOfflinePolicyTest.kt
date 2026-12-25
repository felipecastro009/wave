package com.wave.music

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The rules of "curtidas offline", exercised without a download, a network or a screen: what may
 * start and what still needs a file.
 */
class LikesOfflinePolicyTest {
    private val record = Record("album", "Álbum", "Artista", "", ArtKey.Night)
    private fun track(id: String, available: Boolean = true) =
        Track(YTM_PREFIX + id, "Faixa $id", record, 200, available = available)

    @Test fun aDownloadStartsOnlyWhenTheModeIsOnAndTheConnectionIsLocal() {
        assertTrue(LikesOfflinePolicy.permitsDownload(true, LikesOfflineNetwork.Local))
        assertFalse(LikesOfflinePolicy.permitsDownload(false, LikesOfflineNetwork.Local))
        // "Só no Wi-Fi": mobile data and no connection never start an automatic download.
        assertFalse(LikesOfflinePolicy.permitsDownload(true, LikesOfflineNetwork.Metered))
        assertFalse(LikesOfflinePolicy.permitsDownload(true, LikesOfflineNetwork.Offline))
        assertFalse(LikesOfflinePolicy.permitsDownload(false, LikesOfflineNetwork.Metered))
    }

    @Test fun onlyLikesWithoutAFileAreMissing() {
        val liked = listOf(track("a"), track("b"), track("c", available = false), track("a"))
        assertEquals(listOf("ytm:a", "ytm:b"), LikesOfflinePolicy.missingLikes(liked, emptySet()).map(Track::id))
        // Already downloaded ones are skipped, unavailable ones cannot be fetched at all.
        assertEquals(
            listOf("ytm:b"),
            LikesOfflinePolicy.missingLikes(liked, setOf("ytm:a")).map(Track::id)
        )
        assertTrue(LikesOfflinePolicy.missingLikes(emptyList(), setOf("ytm:a")).isEmpty())
    }

    @Test fun aNewLikeIsWhatThePreviousSnapshotDidNotHave() {
        val current = listOf(track("a"), track("b"))
        assertEquals(
            listOf("ytm:b"),
            LikesOfflinePolicy.newlyLiked(setOf("ytm:a"), current).map(Track::id)
        )
        // Nothing new: a rebuilt list must not re-queue the whole collection.
        assertTrue(LikesOfflinePolicy.newlyLiked(setOf("ytm:a", "ytm:b"), current).isEmpty())
        // First snapshot after opening the app: everything is new, and catch-up decides the rest.
        assertEquals(2, LikesOfflinePolicy.newlyLiked(emptySet(), current).size)
    }

    @Test fun likingTwiceQueuesTheTrackOnce() {
        val queue = LikesOfflineQueue()
        assertTrue(queue.offer(listOf(track("a"))))
        assertFalse(queue.offer(listOf(track("a"))))
        assertEquals(1, queue.size())
        assertEquals(listOf("ytm:a"), queue.drain().map(Track::id))
        // Drained means empty: the same track may come back later as a new like.
        assertEquals(0, queue.size())
        assertTrue(queue.offer(listOf(track("a"))))
        assertEquals(1, queue.size())
    }

    @Test fun anUnavailableLikeNeverEntersTheQueue() {
        val queue = LikesOfflineQueue()
        assertFalse(queue.offer(listOf(track("x", available = false))))
        assertEquals(0, queue.size())
        queue.offer(listOf(track("a"), track("b")))
        queue.clear()
        assertEquals(0, queue.size())
        assertTrue(queue.drain().isEmpty())
    }

    @Test fun theQueueKeepsTheOrderTheLikesWereQueued() {
        val queue = LikesOfflineQueue()
        queue.offer(listOf(track("a"), track("b")))
        queue.offer(listOf(track("c")))
        assertEquals(listOf("ytm:a", "ytm:b", "ytm:c"), queue.drain().map(Track::id))
    }

    /**
     * The button downloads the collection that exists now; the switch arms future likes. They used
     * to be one dialog, which made "download everything" an implicit consequence of a switch.
     */
    @Test fun theExplicitButtonDoesNotNeedTheAutomaticSwitch() {
        assertNull(LikesOfflinePolicy.manualBatchBlocker(LikesOfflineNetwork.Local, listComplete = true))
        assertEquals(
            LikesOfflineStart.NotOnWifi,
            LikesOfflinePolicy.manualBatchBlocker(LikesOfflineNetwork.Metered, listComplete = true)
        )
        // Still one shared rule: a list that is not complete cannot promise a size, whichever
        // control asked for it.
        assertEquals(
            LikesOfflineStart.IncompleteList,
            LikesOfflinePolicy.manualBatchBlocker(LikesOfflineNetwork.Local, listComplete = false)
        )
        // The automatic path keeps refusing while the switch is off.
        assertEquals(
            LikesOfflineStart.Disabled,
            LikesOfflinePolicy.batchBlocker(false, LikesOfflineNetwork.Local, listComplete = true)
        )
    }
}
