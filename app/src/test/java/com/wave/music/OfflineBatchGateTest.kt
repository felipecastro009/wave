package com.wave.music

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Structural guards. **Not** behaviour — and the distinction is the lesson of the tenth review.
 *
 * These assertions read the source and check that a fix is still shaped the way it was written: one
 * gate per download, one writer of the phase, the loop asking the filter. A previous version of this
 * file also claimed to prove that an interrupted track goes back to the queue, and it was green
 * while the behaviour was wrong — the download's own `finally` cleared the cancellation mark before
 * the filter read it, and the cancelled track came back anyway. Source text cannot fail where the
 * behaviour would.
 *
 * So: what the batch hands back is proved in `OfflineDownloadBatchTest`, which runs the loop and
 * cancels a track from inside its own resolution; what the card says is proved in
 * `LikesOfflineCardTest`; and what the phase does is proved where it can be, in those two. This file
 * keeps the shape that stops the next edit from undoing them, and says so instead of pretending.
 */
class OfflineBatchGateTest {
    private val manager = MainSource.read("OfflineDownloadManager.kt")
    private val model = MainSource.read("MusicModel.kt")

    @Test
    fun theConnectionPolicyIsAParameterAndNotStateOfTheSingleton() {
        // Held in a field of the singleton, two concurrent batches overwrote each other's rule: a
        // liked-collection batch on Wi-Fi started spending mobile data the moment a manual download
        // ran, and a manual download was aborted by a rule that was never about it.
        assertFalse(
            "o gate não pode voltar a ser estado do singleton",
            Regex("""@Volatile\s+private\s+var\s+chunkGate""").containsMatchIn(manager)
        )
        assertTrue(
            "cada download recebe o próprio gate",
            manager.contains("private suspend fun downloadInternal(\n        track: Track,\n        gate: () -> Boolean,")
        )
        assertTrue(manager.contains("if (!gate()) { break }"))
    }

    @Test
    fun theLoopAsksTheFilterInsteadOfDecidingWhatItOwes() {
        // The behaviour — a cancelled track is not work left over — is
        // `OfflineDownloadBatchTest.aTrackCancelledWhileItDownloadsDoesNotComeBackInTheBatch`. What
        // is checked here is that the loop still goes through the filter, because the two were made
        // to disagree once: the filter was right and the loop had already wiped its input.
        assertTrue(
            "a faixa interrompida tem de voltar para a fila",
            manager.contains("} else if (!canContinue()) {") &&
                manager.contains("onDeferred(remaining(ordered, index))")
        )
        assertTrue(manager.contains("leftoverAfterBatch("))
        // And the batch, not the single download, owns the cancellation mark until it has read it.
        assertTrue(
            "o lote não pode deixar o download limpar a marca de cancelamento",
            manager.contains("clearCancellationOnExit = false")
        )
    }

    @Test
    fun theQueueDecidesWhetherItIsDrained() {
        // The switch decides what enters the queue, never whether it is drained. The resume used to
        // require it, so a manual collection that lost Wi-Fi halfway came back to a full queue with
        // nobody draining it — and pressing the button again did nothing, because the tracks were
        // already queued and `offer` reported no new ones.
        assertTrue("o dreno precisa de uma porta única", model.contains("private fun pump() {"))
        assertFalse(
            "o dreno não pode consultar o switch",
            Regex("""private fun pump\(\) \{[\s\S]{0,700}?_likesOfflineEnabled""").containsMatchIn(model)
        )
        assertTrue(
            "a fila é o que decide",
            model.contains("likesOfflineQueue.size() == 0")
        )
        // The request and the queue are two facts: a drained queue only serves the collection when
        // the collection was what drained. They live in `LikesRequest` now, with their transitions
        // proved in `LikesRequestTest` — this only checks the model still asks it.
        assertTrue(model.contains("likesRequest.needsAsking()"))
        assertTrue(model.contains("likesRequest.markEnqueued()"))
        assertTrue(model.contains("private fun settleEmptyQueue(token: DrainToken? = null)"))
    }

    @Test
    fun thePhaseHasOneWriter() {
        // The card reads two flags; both are mirrors of one phase, written only where the phase is
        // written. Set anywhere else they drift apart again — one of them mirrored a job the cancel
        // path never stopped.
        assertEquals(
            "a fase é a única fonte de `running`",
            1,
            Regex("""_likesOfflineRunning\.value =""").findAll(model).count()
        )
        assertEquals(
            "a fase é a única fonte de `requested`",
            1,
            Regex("""_likesOfflineRequested\.value =""").findAll(model).count()
        )
        assertTrue(model.contains("private fun setPhase(phase: LikesOfflinePhase)"))
    }

    @Test
    fun everyCancelPathStopsTheDrainThroughOneDoor() {
        // Three paths stopped the drain, each with its own order: the card, the waiting request, and
        // a session change. They drifted, and only one of them revoked the ownership first. One door
        // is what keeps the order below true for all three.
        assertEquals(
            "a posse só se revoga num lugar",
            1,
            Regex("""drainOwnership\.revoke\(\)""").findAll(model).count()
        )
        assertEquals(
            "a fila só se limpa num lugar",
            1,
            Regex("""likesOfflineQueue\.clear\(\)""").findAll(model).count()
        )
        // Every path that outlives the batch goes through it too. A literal count of call sites
        // froze this at four and would have blocked exactly these two.
        listOf("onCleared", "clearOfflineDownloads").forEach { path ->
            assertTrue(
                "o caminho $path tem de parar o dreno",
                Regex("""fun $path\([^)]*\)[\s\S]{0,400}?stopDrain\(\)""").containsMatchIn(model)
            )
        }
        // The order inside the door: ownership, then the job, then the transfers, then the state.
        val revoke = model.indexOf("drainOwnership.revoke()")
        val cancel = model.indexOf("likesOfflineJob?.cancel()", revoke)
        val transfers = model.indexOf("offlineDownloads.cancel(", revoke)
        val clear = model.indexOf("likesOfflineQueue.clear()", revoke)
        assertTrue("a posse vem antes de tudo", revoke in 0 until cancel)
        assertTrue("o job antes das transferências", cancel in 0 until transfers)
        assertTrue("e o estado por último", transfers in 0 until clear)
    }
}
