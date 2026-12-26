package com.wave.music

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * What a batch is allowed to do when the connection changes under it.
 *
 * Both rules here were regressions from a fix, and both were caught by reading the code, so the
 * contract is what keeps them: the connection policy belongs to one call, and a track interrupted
 * halfway is not the same as a track that refused.
 */
class OfflineBatchGateTest {
    private val manager = MainSource.read("OfflineDownloadManager.kt")
    private val model = MainSource.read("MusicModel.kt")

    @Test
    fun theConnectionPolicyBelongsToOneDownload() {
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
    fun aTrackInterruptedHalfwayGoesBackToTheQueue() {
        // Reporting only the rest of the queue dropped it — and for the last track there was no
        // rest, so nobody ever came back for it and the batch looked finished with a track missing.
        assertTrue(
            "a faixa interrompida tem de voltar para a fila",
            manager.contains("} else if (!canContinue()) {") &&
                manager.contains("onDeferred(remaining(ordered, index))")
        )
        // And only the ones still worth attempting: a cancelled or already-downloaded track handed
        // back is how a cancelled batch returned by itself at the next Wi-Fi.
        assertTrue(manager.contains("leftoverAfterBatch("))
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
}
