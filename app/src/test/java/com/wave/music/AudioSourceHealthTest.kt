package com.wave.music

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A rate limit is flow control, not a broken source. These tests pin the difference: deferrals must
 * never escalate, real failures must still escalate, and a deferral must not launder a failure count.
 */
class AudioSourceHealthTest {

    @Test
    fun repeatedDeferralsNeverEscalateTheWindow() {
        val health = AudioSourceHealth()
        var now = 1_000L
        repeat(6) {
            health.defer(AudioSourceId.Qobuz, now + 15_000L)
            assertFalse(health.isAvailable(AudioSourceId.Qobuz, now + 14_999L))
            assertTrue(health.isAvailable(AudioSourceId.Qobuz, now + 15_000L))
            now += 15_000L
        }
    }

    @Test
    fun deferralAfterARealFailureDoesNotAddToTheCount() {
        val health = AudioSourceHealth()
        val start = 1_000L
        health.recordFailure(AudioSourceId.Qobuz, start) // 30s, count 1
        health.defer(AudioSourceId.Qobuz, start + 5_000L) // shorter than the failure window
        assertFalse(health.isAvailable(AudioSourceId.Qobuz, start + 29_999L))

        val afterWindow = start + 30_000L
        assertTrue(health.isAvailable(AudioSourceId.Qobuz, afterWindow))
        // The count was 1, so the next real failure lands on 60s, not on the 120s a deferral would
        // have produced if it had been counted as a failure.
        health.recordFailure(AudioSourceId.Qobuz, afterWindow)
        assertFalse(health.isAvailable(AudioSourceId.Qobuz, afterWindow + 59_999L))
        assertTrue(health.isAvailable(AudioSourceId.Qobuz, afterWindow + 60_000L))
    }

    @Test
    fun deferralNeverShortensAnExistingFailureWindow() {
        val health = AudioSourceHealth()
        val start = 1_000L
        health.recordFailure(AudioSourceId.Qobuz, start) // 30s
        health.defer(AudioSourceId.Qobuz, start + 1_000L)
        assertFalse(health.isAvailable(AudioSourceId.Qobuz, start + 29_999L))
        assertTrue(health.isAvailable(AudioSourceId.Qobuz, start + 30_000L))
    }

    @Test
    fun realFailuresStillReachTheFiveMinuteCap() {
        val health = AudioSourceHealth()
        var now = 1_000L
        repeat(6) {
            health.recordFailure(AudioSourceId.Qobuz, now)
            now += 5 * 60_000L
        }
        health.recordFailure(AudioSourceId.Qobuz, now)
        assertFalse(health.isAvailable(AudioSourceId.Qobuz, now + 299_999L))
        assertTrue(health.isAvailable(AudioSourceId.Qobuz, now + 300_000L))
    }

    @Test
    fun successClearsBothFailureAndDeferral() {
        val health = AudioSourceHealth()
        health.recordFailure(AudioSourceId.Qobuz, 1_000L)
        health.defer(AudioSourceId.Qobuz, 60_000L)
        health.recordSuccess(AudioSourceId.Qobuz)
        assertTrue(health.isAvailable(AudioSourceId.Qobuz, 1_001L))
    }
}
