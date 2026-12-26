package com.wave.music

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
                manager.contains("onDeferred(ordered.drop(index))")
        )
    }

    @Test
    fun theCollectionRequestIsItsOwnFlag() {
        // The requested flag is cleared as soon as the batch starts, so re-arming it for every
        // deferred queue turned "download new likes" into the whole collection: the resume reads
        // that flag as the manual button's consent.
        assertTrue(model.contains("private var likesOfflineCollectionRequested = false"))
        assertTrue(model.contains("if (likesOfflineCollectionRequested) _likesOfflineRequested.value = true"))
        assertFalse(
            "o dreno não pode inventar consentimento",
            model.contains("_likesOfflineRequested.value = true\n                    startLikesOfflineNetworkWatch()")
        )
    }
}
