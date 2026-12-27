package com.wave.music

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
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

    private fun track(id: String, artists: List<String>) = Track(
        id = "$YTM_PREFIX$id",
        title = "Track $id",
        record = Record("rec-$id", "Album $id", artists.firstOrNull().orEmpty(), "Pop", ArtKey.Focus),
        seconds = 180,
        artists = artists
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
        // rows store the artist's own spelling ("Zé Ramalho"). All of them describe the same
        // artist: splitting them would zero the affinity the ranker looks up.
        val events = listOf(
            event("ytm:a", "zé ramalho", daysAgo = 1, nowMs = now),
            event("ytm:b", "ze ramalho", daysAgo = 2, nowMs = now)
        )
        val snap = UserTasteProfile.compute(events, nowMs = now)
        assertEquals(1, snap.topArtists.size)
        assertEquals("ze ramalho", snap.topArtists.first().artistKey)
        assertEquals(2, snap.topArtists.first().playCount)
        assertEquals("ze ramalho", DiversityEngine.artistIdentity(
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
    fun duoCreditIsFiledUnderTheSameKeyTheRankerQueries() {
        val now = 1_750_000_000_000L
        // The profile always stored the whole credit, but the ranker used to look the act up by its
        // first name only, cutting the credit at "&". Every duo — the most common billing in the
        // library — scored zero familiarity and lost its place in the radio.
        val profile = UserTasteProfile.compute(
            listOf(event("ytm:duo", "Zé Neto & Cristiano", daysAgo = 1, nowMs = now)),
            nowMs = now
        )
        val familiar = track("duo", listOf("Zé Neto & Cristiano"))
        val stranger = track("other", listOf("Ninguém Conhecido"))

        assertEquals("ze neto cristiano", profile.topArtists.first().artistKey)
        assertEquals(profile.topArtists.first().artistKey, DiversityEngine.artistIdentity(familiar))

        val ranked = UserTasteProfile.rankCandidates(
            candidates = listOf(stranger, familiar),
            insights = profile,
            existingQueue = emptyList(),
            dislikedIds = emptySet(),
            discoveryRatio = 0f
        )
        assertEquals(familiar.id, ranked.first().id)
    }

    @Test
    fun duoSpelledAsOneCreditOrTwoArtistsFoldsTheSame() {
        // The catalog spells the same act both ways depending on the source. The whole credit is
        // the identity, so both shapes have to land on the same key.
        val oneCredit = track("a", listOf("Zé Neto & Cristiano"))
        val twoArtists = track("b", listOf("Zé Neto", "Cristiano"))
        assertEquals(
            DiversityEngine.artistIdentity(oneCredit),
            DiversityEngine.artistIdentity(twoArtists)
        )
        assertEquals(DiversityEngine.artistIdentity("Zé Neto & Cristiano"), DiversityEngine.artistIdentity(oneCredit))
    }

    @Test
    fun blockingADuoLeavesTheSoloArtistAlone() {
        // The exclusion is keyed by the whole credit. Keying it by the first name would silently
        // block every solo project of the same singer.
        assertEquals("ze neto cristiano", DiversityEngine.artistIdentity("Zé Neto & Cristiano"))
        assertEquals("ze neto", DiversityEngine.artistIdentity(track("solo", listOf("Zé Neto"))))
    }

    @Test
    fun featAndRepeatedCreditsFoldToTheSameIdentity() {
        // The catalog spells a collaboration three ways; all three describe the same act.
        val separators = DiversityEngine.artistIdentity(track("a", listOf("Zé Neto & Cristiano")))
        val feat = DiversityEngine.artistIdentity(track("b", listOf("Zé Neto feat. Cristiano")))
        val ft = DiversityEngine.artistIdentity(track("c", listOf("Zé Neto ft. Cristiano")))
        val repeated = DiversityEngine.artistIdentity(track("d", listOf("Zé Neto", "Zé Neto", "Cristiano")))
        assertEquals("ze neto cristiano", separators)
        assertEquals(separators, feat)
        assertEquals(separators, ft)
        assertEquals(separators, repeated)
        // Blocking the collaboration is about the collaboration, not about the singer alone.
        assertEquals("ze neto cristiano", DiversityEngine.artistIdentity("Zé Neto feat. Cristiano"))
    }

    @Test
    fun theCreditTheHistoryStoresFoldsToTheKeyTheRankerQueries() {
        // The history stored the credit with its own join, a bare space. A repeated credit then
        // folded to "ze neto ze neto cristiano" while the ranker queried "ze neto cristiano", and
        // the affinity for that track silently read zero. Storing and querying share one join now.
        val repeated = track("a", listOf("Zé Neto", "Zé Neto", "Cristiano"))
        val withSpace = repeated.artists.joinToString(" ")
        assertNotEquals(
            DiversityEngine.artistIdentity(repeated),
            DiversityEngine.artistIdentity(withSpace)
        )
        listOf(
            repeated,
            track("b", listOf("Zé Neto", "Cristiano")),
            track("c", listOf("Zé Neto & Cristiano"))
        ).forEach { t ->
            assertEquals(
                DiversityEngine.artistIdentity(t),
                DiversityEngine.artistIdentity(DiversityEngine.artistCreditText(t))
            )
        }
    }

    @Test
    fun symbolOnlyArtistKeepsItsOwnIdentity() {
        // Folding strips every character of a name made only of symbols. Returning the empty key
        // made all of those artists one another and dropped their exclusion on load.
        val bang = DiversityEngine.artistIdentity("!!!")
        val dagger = DiversityEngine.artistIdentity("†††")
        assertTrue(bang.isNotBlank())
        assertEquals("sym:!!!", bang)
        assertTrue(bang != dagger)
        // A name that folds to nothing at all is still nothing.
        assertEquals("", DiversityEngine.artistIdentity(""))
    }

    @Test
    fun foldingAKeyThatIsAlreadyStoredKeepsIt() {
        // The exclusion set persists canonical keys and folds them again on every start. A second
        // pass over "sym:!!!" used to strip it to "sym", match no candidate, and silently lose the
        // listener's block on the next launch. Folding has to be idempotent.
        listOf("!!!", "†††", "Zé Neto & Cristiano", "Zé Neto feat. Cristiano", "Zé Neto").forEach { name ->
            val key = DiversityEngine.artistIdentity(name)
            assertTrue(key.isNotBlank())
            assertEquals(key, DiversityEngine.artistIdentity(key))
        }
    }

    @Test
    fun aStoredExclusionIsFoldedOnceAndOnlyOnce() {
        // "R.E.M." folds to "r e m" — and that key is not a fixed point: the lone "e" reads as a
        // credit separator on a second pass and becomes "r m", which matches no candidate, so the
        // blocked artist came back after every restart.
        val legacy = setOf("R.E.M.")
        val folded = DiversityEngine.foldStoredExclusions(legacy, alreadyFolded = false)
        assertEquals(setOf("r e m"), folded)
        assertEquals("r m", DiversityEngine.artistIdentity("r e m"))
        assertEquals(folded, DiversityEngine.foldStoredExclusions(folded, alreadyFolded = true))
    }

    @Test
    fun newestPlayDecidesTheCreditOfTheTrack() {
        val now = 1_750_000_000_000L
        // Rows written before the credit stopped being cut at the first artist say "Zé Neto" for a
        // duo. The newest row describes the track best, and the answer must not depend on the order
        // the rows come back in.
        val old = event("ytm:t", "Zé Neto", daysAgo = 30, nowMs = now)
        val new = event("ytm:t", "Zé Neto & Cristiano", daysAgo = 1, nowMs = now)
        assertEquals(
            "ze neto cristiano",
            UserTasteProfile.compute(listOf(old, new), nowMs = now).topTracks.first().artistKey
        )
        assertEquals(
            "ze neto cristiano",
            UserTasteProfile.compute(listOf(new, old), nowMs = now).topTracks.first().artistKey
        )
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
