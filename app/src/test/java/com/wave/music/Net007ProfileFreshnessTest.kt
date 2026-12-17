package com.wave.music

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class Net007ProfileFreshnessTest {
    @Test fun confirmationIsReusedWithinTheSessionWindow() {
        var now = 1_000L
        val freshness = ProfileFreshness(ttlMs = 300_000L, nowMs = { now })
        assertFalse(freshness.isFresh())
        freshness.markConfirmed()
        now = 300_999L
        assertTrue(freshness.isFresh())
        now = 301_000L
        assertFalse(freshness.isFresh())
        freshness.markConfirmed()
        freshness.invalidate()
        assertFalse(freshness.isFresh())
    }

    @Test fun concurrentRequestJoinsAndFreshRequestReuses() {
        assertEquals(ProfileLoadAction.Load, profileLoadAction(fresh = false, inFlight = false))
        assertEquals(ProfileLoadAction.Join, profileLoadAction(fresh = false, inFlight = true))
        assertEquals(ProfileLoadAction.Reuse, profileLoadAction(fresh = true, inFlight = false))
        assertEquals(ProfileLoadAction.Reuse, profileLoadAction(fresh = true, inFlight = true))
    }
}
