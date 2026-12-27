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
            event("ytm:a", "artist a", daysAgo = 1, completion = 0.98f, repeated = true, nowMs = now),
            event("ytm:a", "artist a", daysAgo = 2, completion = 0.95f, nowMs = now),
            event("ytm:b", "artist b", daysAgo = 90, completion = 0.92f, nowMs = now),
            event("ytm:c", "artist c", daysAgo = 1, completion = 0.08f, skippedEarly = true, nowMs = now)
        )
        val snap = UserTasteProfile.compute(events, nowMs = now)
        // Keys come out folded: punctuation and accents collapse, which is what the ranker
        // queries with, so the fixture uses plain names to keep the ordering assertion readable.
        assertEquals("artist a", snap.topArtists.first().artistKey)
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

    @Test
    fun artistKeyIsFoldedForMatchingButKeepsItsSpellingForDisplay() {
        val now = 1_750_000_000_000L
        val accented = UserTasteProfile.compute(
            listOf(event("ytm:a", "Zé Ramalho", daysAgo = 1, nowMs = now)),
            nowMs = now
        ).topArtists.first()
        assertEquals("ze ramalho", accented.artistKey)
        assertEquals("Zé Ramalho", accented.displayLabel)

        // Rows written after the fix only carry the folded key; display falls back to it.
        val folded = UserTasteProfile.compute(
            listOf(event("ytm:b", "ze ramalho", daysAgo = 1, nowMs = now)),
            nowMs = now
        ).topArtists.first()
        assertEquals("ze ramalho", folded.artistKey)
        assertEquals("ze ramalho", folded.displayLabel)

        // An all-caps label from a shelf must not beat the mixed-case spelling of the same artist.
        val mixedProfile = UserTasteProfile.compute(
            listOf(
                event("ytm:c", "ZE RAMALHO", daysAgo = 1, nowMs = now),
                event("ytm:d", "Zé Ramalho", daysAgo = 2, nowMs = now),
                event("ytm:e", "zé ramalho", daysAgo = 3, nowMs = now)
            ),
            nowMs = now
        )
        val mixed = mixedProfile.topArtists.first()
        assertEquals(1, UserTasteProfile.compute(
            listOf(
                event("ytm:c", "ZE RAMALHO", daysAgo = 1, nowMs = now),
                event("ytm:d", "Zé Ramalho", daysAgo = 2, nowMs = now)
            ),
            nowMs = now
        ).topArtists.size)
        assertEquals("ze ramalho", mixed.artistKey)
        assertEquals("Zé Ramalho", mixed.displayLabel)
        assertEquals(3, mixed.playCount)
        // The "most played tracks" subtitle reads this, so it must not lose the accent either.
        assertEquals("Zé Ramalho", mixedProfile.topTracks.first().artistLabel)
        assertEquals("ze ramalho", mixedProfile.topTracks.first().artistKey)
    }

    @Test
    fun accentedArtistKeyMergesWithTheFoldedKeyTheRankerQueries() {
        val now = 1_750_000_000_000L
        // Rows written before the fix stored the raw lowercase name ("zé ramalho"), while new
        // rows store the folded one ("ze ramalho"). Both describe the same artist: splitting them
        // would zero the affinity the ranker looks up through primaryArtistKey.
        val events = listOf(
            event("ytm:a", "zé ramalho", daysAgo = 1, nowMs = now),
            event("ytm:b", "ze ramalho", daysAgo = 2, nowMs = now)
        )
        val snap = UserTasteProfile.compute(events, nowMs = now)
        assertEquals(1, snap.topArtists.size)
        assertEquals("ze ramalho", snap.topArtists.first().artistKey)
        assertEquals(2, snap.topArtists.first().playCount)
        assertEquals("ze ramalho", DiversityEngine.primaryArtistKey(
            Track(
                id = "${YTM_PREFIX}whatever",
                title = "Árvore",
                record = Record("rec", "Album", "Zé Ramalho", "MPB", ArtKey.Focus),
                seconds = 200,
                artists = listOf("Zé Ramalho")
            )
        ))
    }

    @Test
    fun accentedArtistAffinityIsVisibleToTheRanker() {
        val now = 1_750_000_000_000L
        val events = (1..6).map { day ->
            event("ytm:a$day", "zé ramalho", daysAgo = day.toLong(), nowMs = now)
        }
        val snap = UserTasteProfile.compute(events, nowMs = now)
        val favourite = Track(
            id = "${YTM_PREFIX}fav",
            title = "Admirável Gado Novo",
            record = Record("rec", "Album", "Zé Ramalho", "MPB", ArtKey.Focus),
            seconds = 200,
            artists = listOf("Zé Ramalho")
        )
        val stranger = Track(
            id = "${YTM_PREFIX}new",
            title = "Outra",
            record = Record("rec2", "Album 2", "Desconhecido", "MPB", ArtKey.Focus),
            seconds = 200,
            artists = listOf("Desconhecido")
        )
        val ranked = UserTasteProfile.rankCandidates(
            candidates = listOf(stranger, favourite),
            insights = snap,
            existingQueue = emptyList(),
            dislikedIds = emptySet(),
            discoveryRatio = 0.2f,
            limit = 2
        )
        assertEquals(listOf(favourite.id, stranger.id), ranked.map(Track::id))
    }
}
