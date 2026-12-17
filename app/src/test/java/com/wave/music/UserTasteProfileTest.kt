package com.wave.music

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class UserTasteProfileTest {

    private val dayMs = 24L * 60L * 60L * 1000L

    private fun event(
        trackId: String,
        artist: String,
        daysAgo: Long,
        completion: Float = 0.95f,
        skippedEarly: Boolean = false,
        repeated: Boolean = false,
        hourBucket: Int = 6,
        nowMs: Long = 1_750_000_000_000L
    ) = PlayEventRow(
        trackId = trackId,
        artistKey = artist,
        startedAtMs = nowMs - (daysAgo * dayMs),
        playedMs = 180_000L,
        durationMs = 200_000L,
        completionRatio = completion,
        skippedEarly = skippedEarly,
        repeated = repeated,
        hourBucket = hourBucket,
        sourceType = "queue"
    )

    @Test
    fun dualDecayRanksRecentCompletedAboveOldAndSkipped() {
        val now = 1_750_000_000_000L
        val events = listOf(
            event("ytm:a", "artist_a", daysAgo = 1, completion = 0.98f, repeated = true, nowMs = now),
            event("ytm:a", "artist_a", daysAgo = 2, completion = 0.95f, nowMs = now),
            event("ytm:b", "artist_b", daysAgo = 90, completion = 0.92f, nowMs = now),
            event("ytm:c", "artist_c", daysAgo = 1, completion = 0.08f, skippedEarly = true, nowMs = now)
        )
        val snap = UserTasteProfile.compute(events, nowMs = now)
        assertEquals("artist_a", snap.topArtists.first().artistKey)
        assertTrue(snap.topArtists.first().combined > snap.topArtists.last().combined)
        assertEquals(3, snap.completedPlays)
    }

    @Test
    fun identifiesForgottenFavoritesOver60DaysOld() {
        val now = 1_750_000_000_000L
        val events = listOf(
            event("ytm:old", "classic", daysAgo = 75, completion = 0.95f, nowMs = now),
            event("ytm:old", "classic", daysAgo = 80, completion = 0.95f, repeated = true, nowMs = now),
            event("ytm:old", "classic", daysAgo = 85, completion = 0.95f, nowMs = now),
            event("ytm:new", "recent", daysAgo = 2, completion = 0.95f, nowMs = now)
        )
        val snap = UserTasteProfile.compute(events, nowMs = now)
        assertTrue("ytm:old" in snap.forgottenTrackIds)
        assertTrue("ytm:new" !in snap.forgottenTrackIds)
    }

    @Test
    fun discoveredArtistsCountFirstPlayInsideTheSelectedPeriod() {
        val now = 1_750_000_000_000L
        val events = listOf(
            event("ytm:old", "classic", daysAgo = 100, nowMs = now),
            event("ytm:new1", "recent", daysAgo = 2, nowMs = now),
            event("ytm:new2", "recent", daysAgo = 1, nowMs = now),
            event("ytm:new3", "fresh", daysAgo = 1, nowMs = now)
        )
        assertEquals(2, InsightMetrics.discoveredArtists(events, now, days = 7))
        assertEquals(3, InsightMetrics.discoveredArtists(events, now, days = null))
        assertEquals(0, InsightMetrics.discoveredArtists(events, now, days = 0))
    }

    @Test
    fun currentStreakCountsConsecutiveDaysEndingTodayOrYesterday() {
        val now = java.time.Instant.parse("2026-12-16T12:00:00Z").toEpochMilli()
        fun dayEvent(daysAgo: Long): PlayEventRow = PlayEventRow(
            trackId = "ytm:s", artistKey = "a", startedAtMs = now - daysAgo * dayMs,
            playedMs = 100_000L, durationMs = 120_000L, completionRatio = 1f,
            skippedEarly = false, repeated = false, hourBucket = 4, sourceType = "queue"
        )
        val zone = java.time.ZoneOffset.UTC
        assertEquals(3, InsightMetrics.currentStreakDays(listOf(dayEvent(0), dayEvent(1), dayEvent(2), dayEvent(5)), now, zone))
        assertEquals(2, InsightMetrics.currentStreakDays(listOf(dayEvent(1), dayEvent(2)), now, zone))
        assertEquals(0, InsightMetrics.currentStreakDays(listOf(dayEvent(3), dayEvent(4)), now, zone))
        assertEquals(0, InsightMetrics.currentStreakDays(emptyList(), now, zone))
    }
}
