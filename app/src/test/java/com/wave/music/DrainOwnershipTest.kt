package com.wave.music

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
}
