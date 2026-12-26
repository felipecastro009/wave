package com.wave.music

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The rule that made "one drain at a time" true again.
 *
 * `pump()` can start a drain from any event, and a cancelled drain keeps running until its next
 * suspension point — so two of them alive at once was reachable, and the old one could drain the new
 * one's queue or overwrite its phase. This is the whole of the guard: a token, who holds it, and
 * whether a given drain is still the holder.
 */
class DrainOwnershipTest {
    @Test
    fun theTokenThatStartedTheDrainIsTheOwner() {
        val ownership = DrainOwnership()
        val first = ownership.start()
        assertTrue(ownership.isOwner(first))
    }

    @Test
    fun aNewDrainDisplacesTheOldOne() {
        val ownership = DrainOwnership()
        val first = ownership.start()
        val second = ownership.start()
        assertNotSame(first, second)
        assertFalse("o dreno antigo não pode mais escrever", ownership.isOwner(first))
        assertTrue(ownership.isOwner(second))
    }

    @Test
    fun revokingLeavesNobodyInCharge() {
        val ownership = DrainOwnership()
        val token = ownership.start()
        assertSame(token, ownership.revoke())
        assertFalse(ownership.isOwner(token))
        // Revoking twice is not a second owner appearing out of nowhere.
        assertNull(ownership.revoke())
    }

    @Test
    fun aDrainThatWasDisplacedCannotGiveUpTheNewOwnersPlace() {
        // The exit path of a drain calls release. Called by the old one after a new drain started,
        // it must not hand the queue back to nobody — that would leave the live drain unowned and
        // free for the next `pump()` to displace for no reason.
        val ownership = DrainOwnership()
        val first = ownership.start()
        val second = ownership.start()
        assertFalse(ownership.release(first))
        assertTrue("a posse continua com quem a tomou", ownership.isOwner(second))
    }

    @Test
    fun aDrainReleasesItsOwnPlaceOnTheWayOut() {
        val ownership = DrainOwnership()
        val token = ownership.start()
        assertTrue(ownership.release(token))
        assertFalse(ownership.isOwner(token))
    }

    @Test
    fun theNextDrainStartsOnlyAfterThePreviousOneStops() = runBlocking {
        // Two drains on the same file is what the handover exists to prevent. The wait is bounded so
        // that a wedge cannot hold the queue, not so that it can be skipped.
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        var previousFinished = false
        val previous = scope.launch {
            delay(150)
            previousFinished = true
        }
        var sawPreviousFinished = false
        handOver(previous, timeoutMs = 5_000L) { sawPreviousFinished = previousFinished }
        assertTrue("o dreno novo só pode começar depois que o antigo sair", sawPreviousFinished)
        scope.cancel()
    }

    @Test
    fun aDrainThatNeverFinishesDoesNotHoldTheQueueForever() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val wedged = scope.launch { awaitCancellation() }
        val started = CompletableDeferred<Unit>()
        val began = System.currentTimeMillis()
        handOver(wedged, timeoutMs = 120L) { started.complete(Unit) }
        val elapsed = System.currentTimeMillis() - began
        assertTrue("o dreno tem de começar mesmo com o anterior preso", started.isCompleted)
        assertTrue("e só depois do limite: $elapsed ms", elapsed >= 100L)
        scope.cancel()
    }
}
