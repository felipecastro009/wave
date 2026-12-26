package com.wave.music

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.withContext
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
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
        handOver(listOf(previous), timeoutMs = 5_000L) { sawPreviousFinished = previousFinished }
        assertTrue("o dreno novo só pode começar depois que o antigo sair", sawPreviousFinished)
        scope.cancel()
    }

    @Test
    fun aDrainThatNeverFinishesDoesNotHoldTheQueueForever() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val wedged = scope.launch { awaitCancellation() }
        val started = CompletableDeferred<Unit>()
        val began = System.currentTimeMillis()
        handOver(listOf(wedged), timeoutMs = 120L) { started.complete(Unit) }
        val elapsed = System.currentTimeMillis() - began
        assertTrue("o dreno tem de começar mesmo com o anterior preso", started.isCompleted)
        assertTrue("e só depois do limite: $elapsed ms", elapsed >= 100L)
        scope.cancel()
    }

    @Test
    fun everyDrainStillUnwindingIsWaitedForNotJustTheLastOne() = runBlocking {
        // The shape that broke: two drains alive, the second one only waiting for the first. A
        // handover that joined "the previous job" joined the finished one and ran alongside the
        // first, which was still transferring.
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        var firstFinished = false
        val first = scope.launch {
            delay(200)
            firstFinished = true
        }
        val second = scope.launch { first.join() }
        var sawFirstFinished = false
        handOver(listOf(first, second), timeoutMs = 5_000L) { sawFirstFinished = firstFinished }
        assertTrue("o dreno antigo que ainda transferia tem de ser esperado", sawFirstFinished)
        scope.cancel()
    }

    @Test
    fun aFinishedJobCostsNothingToWaitFor() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val done = scope.launch { }
        done.join()
        var ran = false
        handOver(listOf(done), timeoutMs = 60_000L) { ran = true }
        assertTrue(ran)
        scope.cancel()
    }

    @Test
    fun aCancelledDrainStaysInTheRosterUntilItActuallyFinishes() = runBlocking {
        // The defect the roster exists for: the reference a caller keeps is nulled by the stop, so
        // "the previous drain" was gone exactly when it was still transferring. The roster is only
        // useful if a cancelled drain stays in it until it really ends.
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val gate = CompletableDeferred<Unit>()
        val roster = DrainRoster()
        val job = scope.launch { withContext(NonCancellable) { gate.await() } }
        roster.add(job)

        job.cancel()
        assertFalse("cancelada, mas ainda rodando", job.isCompleted)
        assertEquals("ainda tem de ser esperada", listOf(job), roster.earlier())

        gate.complete(Unit)
        job.join()
        assertTrue("e sai da lista quando realmente termina", roster.earlier().isEmpty())
        scope.cancel()
    }

    @Test
    fun cancellingReachesEveryDrainAndNotOnlyTheLastOne() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val roster = DrainRoster()
        val first = scope.launch { withContext(NonCancellable) { CompletableDeferred<Unit>().await() } }
        val second = scope.launch { withContext(NonCancellable) { CompletableDeferred<Unit>().await() } }
        roster.add(first)
        roster.add(second)

        roster.cancelAll()

        assertTrue(first.isCancelled)
        assertTrue(second.isCancelled)
        // Still listed: they have not finished, and the next handover has to wait for them.
        assertEquals(listOf(first, second), roster.earlier())
        first.cancel(); second.cancel()
        scope.cancel()
    }
}
