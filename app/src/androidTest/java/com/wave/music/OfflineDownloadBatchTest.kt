package com.wave.music

import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The batch loop, run for real.
 *
 * The filter that decides what a stopped batch still owes was proved as a pure function, and the
 * loop that calls it was proved by reading the source for the call. Both were green while the
 * behaviour was wrong: the download's own `finally` cleared the cancellation mark before the filter
 * looked at it, so the track that had just been cancelled came back in the deferred list. This test
 * cancels a track from inside its resolution and checks the list the batch hands back.
 */
class OfflineDownloadBatchTest {
    private val record = Record("album", "Álbum", "Artista", "", ArtKey.Night)
    private fun track(id: String) = Track(YTM_PREFIX + id, "Faixa $id", record, 200)

    @Test
    fun aTrackCancelledWhileItDownloadsDoesNotComeBackInTheBatch() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val manager = OfflineDownloadManager(context)
        val a = track("a")
        val b = track("b")
        val c = track("c")
        var connected = true
        var deferred: List<Track> = emptyList()

        val count = manager.downloadAllResolved(
            listOf(a, b, c),
            canContinue = { connected },
            onDeferred = { deferred = it }
        ) { candidate ->
            if (candidate.id == a.id) {
                // The person unlikes the track that is downloading right now, and the connection
                // goes with it. The download aborts; the mark has to survive the abort.
                manager.cancel(listOf(a.id))
                connected = false
            }
            // No source: the download is refused without touching the network.
            null
        }

        assertEquals(0, count)
        assertEquals(
            "a faixa cancelada não volta para a fila",
            listOf(b.id, c.id),
            deferred.map { it.id }
        )
    }

    @Test
    fun aTrackThatWasNotCancelledComesBack() = runBlocking {        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val manager = OfflineDownloadManager(context)
        val a = track("a")
        val b = track("b")
        var connected = true
        var deferred: List<Track> = emptyList()

        val count = manager.downloadAllResolved(
            listOf(a, b),
            canContinue = { connected },
            onDeferred = { deferred = it }
        ) { candidate ->
            if (candidate.id == a.id) connected = false
            null
        }

        // The control: the same loop, without a cancellation, still owes the interrupted track and
        // the one after it. Without this, the test above would pass on a loop that never defers.
        assertEquals(0, count)
        assertEquals(listOf(a.id, b.id), deferred.map { it.id })
    }

    @Test
    fun aCancelledBatchDoesNotFinishAsIfItHadEnded() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val manager = OfflineDownloadManager(context)
        val a = track("a")
        val b = track("b")
        var returned = false
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        lateinit var job: Job
        job = scope.launch {
            manager.downloadAllResolved(listOf(a, b)) { candidate ->
                if (candidate.id == a.id) {
                    job.cancel()
                    awaitCancellation()
                }
                null
            }
            returned = true
        }
        job.join()

        // `CancellationException` is an `Exception`, so the download's own catch swallowed it: the
        // batch took the cancellation for a refused track, went on to the next one, and the drain
        // loop carried on believing it was alive. The call returning at all is the symptom.
        assertTrue(job.isCancelled)
        assertFalse("o lote cancelado não pode terminar como se tivesse acabado", returned)
        scope.cancel()
    }
}
