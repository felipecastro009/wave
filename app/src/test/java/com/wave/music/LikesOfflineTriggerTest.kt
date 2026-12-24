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
 * The new-like trigger. The callback is the only seam between a heart and the offline queue, so
 * these tests drive the real [TrackLikesManager] and check what reaches it: a like that stuck for
 * both the local favorite and the account, an unlike that only leaves the queue, and nothing at all
 * when the mode is off, the account call failed, or there is no account.
 */
class LikesOfflineTriggerTest {
    private val record = Record("album", "Álbum", "Artista", "", ArtKey.Night)
    private fun track(id: String) = Track(YTM_PREFIX + id, "Faixa $id", record, 200)

    private class Harness(val enabled: Boolean, var account: Boolean = true) {
        val local = mutableSetOf<String>()
        val queue = LikesOfflineQueue()
        var warnings = 0
        var rate: suspend (Track, Boolean) -> Boolean = { _, _ -> true }
        var downloaded = emptySet<String>()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val manager = TrackLikesManager(
            scope = scope,
            localLiked = { local },
            localSet = { key, _, liked -> if (liked) local += key else local -= key },
            rateRemote = { t, liked -> rate(t, liked) },
            fetchRemotePage = { CatalogResult.Empty },
            accountActive = { account },
            accountGeneration = { 1L },
            onWarning = { warnings++ },
            // The same shape MusicModel wires: a like goes through the mode and the same queue the
            // batch drains; an unlike only drops it from the queue.
            onLikeChanged = { t, liked ->
                if (liked) {
                    if (enabled) queue.offer(LikesOfflinePolicy.missingLikes(listOf(t), downloaded))
                } else {
                    queue.remove(t.id)
                }
            }
        )
        fun close() = scope.cancel()
    }

    private fun Harness.toggle(id: String) = runBlocking {
        val t = track(id)
        manager.toggle(libraryKey(LibraryKind.Track, t.id), t)
        manager.awaitIdle()
        t
    }

    @Test fun aNewLikeQueuesOnceWhileTheModeIsOn() {
        val h = Harness(enabled = true)
        val t = h.toggle("a")
        assertEquals(listOf(t.id), h.queue.drain().map(Track::id))
        // Drained, so liking the same track again after an unlike queues it again — once.
        h.queue.offer(listOf(t))
        h.queue.offer(listOf(t))
        assertEquals(1, h.queue.size())
        h.close()
    }

    @Test fun theModeOffQueuesNothingAndStillLikes() {
        val h = Harness(enabled = false)
        h.toggle("a")
        assertEquals(0, h.queue.size())
        assertEquals(1, h.local.size)
        h.close()
    }

    @Test fun anUnlikeOnlyLeavesTheQueue() {
        val h = Harness(enabled = true)
        val t = h.toggle("a")
        assertTrue(h.queue.size() > 0)
        // Same track, hearts tapped again: the pending entry goes away, and nothing else does.
        h.toggle("a")
        assertEquals(0, h.queue.size())
        // The like itself was undone locally; the download file, if any, is outside this rule.
        assertFalse(h.local.contains(libraryKey(LibraryKind.Track, t.id)))
        h.close()
    }

    @Test fun aLikeThatTheAccountRejectedQueuesNothing() {
        val h = Harness(enabled = true)
        h.rate = { _, _ -> false }
        h.toggle("a")
        assertEquals(1, h.warnings)
        assertEquals(0, h.queue.size())
        h.close()
    }

    @Test fun withoutAnAccountALikeStillQueuesInsteadOfBreaking() {
        val h = Harness(enabled = true, account = false)
        h.toggle("a")
        assertEquals(1, h.queue.size())
        assertEquals(0, h.warnings)
        h.close()
    }

    @Test fun anAlreadyDownloadedLikeIsNotQueuedAgain() {
        val h = Harness(enabled = true)
        val t = track("a")
        h.downloaded = setOf(t.id)
        h.toggle("a")
        // The like still registers; the download is simply already there.
        assertEquals(0, h.queue.size())
        assertEquals(1, h.local.size)
        h.close()
    }
}
