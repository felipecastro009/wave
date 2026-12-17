package com.wave.music

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TrackMatchingEngineTest {

    private fun fakeTrack(
        id: String,
        title: String,
        artist: String,
        seconds: Int = 210,
        album: String = "Album"
    ): Track {
        val record = Record(id = "rec:$id", name = album, artist = artist, genre = "MPB", art = ArtKey.entries.first())
        return Track(id = id, title = title, record = record, seconds = seconds, artists = listOf(artist))
    }

    @Test
    fun prefersStudioOverKaraokeAndMtg() {
        val query = TrackMatchingEngine.MatchQuery(title = "Evidências", artist = "Chitãozinho & Xororó", durationSec = 278)
        val karaoke = fakeTrack("ytm:1", "Evidências (Karaoke Instrumental)", "Chitãozinho & Xororó", seconds = 278)
        val mtg = fakeTrack("ytm:2", "MTG Evidências Slowed", "DJ Aleatorio", seconds = 190)
        val studio = fakeTrack("ytm:3", "Evidências", "Chitãozinho & Xororó", seconds = 279)

        val best = TrackMatchingEngine.selectBest(query, listOf(karaoke, mtg, studio))
        assertNotNull(best)
        assertEquals("ytm:3", best?.track?.id)
        assertEquals(TrackMatchingEngine.MatchTier.Exact, best?.tier)
    }

    @Test
    fun handlesBrazilianPartAndFeatTags() {
        val query = TrackMatchingEngine.MatchQuery(title = "Amei Te Ver", artist = "Tiago Iorc", durationSec = 240)
        val cand = fakeTrack("ytm:10", "Amei Te Ver (part. Bruna Marquezine)", "Tiago Iorc", seconds = 241)

        val best = TrackMatchingEngine.selectBest(query, listOf(cand))
        assertNotNull(best)
        assertEquals("ytm:10", best?.track?.id)
        assertTrue(best!!.score >= 0.85f)
    }

    @Test
    fun rejectsCompletelyUnrelatedCandidate() {
        val query = TrackMatchingEngine.MatchQuery(title = "Bohemian Rhapsody", artist = "Queen", durationSec = 355)
        val unrelated = fakeTrack("ytm:99", "Despacito", "Luis Fonsi", seconds = 228)

        val best = TrackMatchingEngine.selectBest(query, listOf(unrelated))
        assertNull(best)
    }
}
