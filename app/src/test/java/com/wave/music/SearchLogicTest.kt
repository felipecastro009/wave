package com.wave.music

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SearchLogicTest {
    private val album = Record("alb", "Álbum", "Artista", "", ArtKey.Night)
    private val show = Record("UCshow", "Show", "Apresentador", "", ArtKey.Night)
    private fun song(id: String, title: String, vararg artists: String) =
        Track(id, title, album, 200, artists.toList().ifEmpty { listOf("Artista") })
    private fun episode(id: String, title: String, record: Record = show) =
        Track(id, title, record, 1800, listOf(record.artist), isPodcast = true)

    private val tracks = listOf(song("a", "Aquarela"), episode("e1", "Episódio 1"), song("b", "Outra"), episode("e2", "Episódio 2"))

    @Test fun allScopeKeepsEverything() = assertEquals(tracks, tracksForScope(tracks, SearchScope.All))

    @Test fun songsScopeHidesEpisodes() =
        assertEquals(listOf("a", "b"), tracksForScope(tracks, SearchScope.Tracks).map { it.id })

    @Test fun episodesScopeKeepsOnlyEpisodes() =
        assertEquals(listOf("e1", "e2"), tracksForScope(tracks, SearchScope.Episodes).map { it.id })

    @Test fun albumAndArtistScopesShowNoTracks() {
        assertTrue(tracksForScope(tracks, SearchScope.Albums).isEmpty())
        assertTrue(tracksForScope(tracks, SearchScope.Artists).isEmpty())
        assertTrue(tracksForScope(tracks, SearchScope.Podcasts).isEmpty())
    }

    @Test fun podcastShowsAreDistinctAndSkipPlaceholderIds() {
        val placeholder = Record("ytm-podcast:x", "Sem link", "Alguém", "", ArtKey.Night)
        val shows = podcastShowsFrom(tracks + episode("e3", "Outro", placeholder))
        assertEquals(listOf("UCshow"), shows.map { it.id })
    }

    @Test fun scopeIncludesItselfAndAllIncludesEverything() {
        assertTrue(SearchScope.All.includes(SearchScope.Albums))
        assertTrue(SearchScope.Albums.includes(SearchScope.Albums))
        assertFalse(SearchScope.Albums.includes(SearchScope.Artists))
    }

    @Test fun artistPrefixMatchBeatsTrack() {
        val artist = Record("ar", "Caetano Veloso", "Caetano Veloso", "", ArtKey.Night)
        val result = bestResult("caetano", listOf(artist), listOf(song("a", "Caetano")))
        assertEquals(BestResult.OfArtist(artist), result)
    }

    @Test fun accentsAndCaseAreIgnored() {
        val artist = Record("ar", "Jorge Ben Jor", "Jorge Ben Jor", "", ArtKey.Night)
        assertEquals(BestResult.OfArtist(artist), bestResult("JORGÉ", listOf(artist), emptyList()))
    }

    @Test fun firstTrackWinsOnlyWhenItMatchesTheQuery() {
        val hit = song("a", "Aquarela do Brasil", "Ary")
        assertEquals(BestResult.OfTrack(hit), bestResult("aquarela", emptyList(), listOf(hit)))
        assertNull(bestResult("zzz", emptyList(), listOf(hit)))
    }

    @Test fun episodesAreNeverTheBestResultAndBlankQueryHasNone() {
        assertNull(bestResult("episódio", emptyList(), listOf(episode("e1", "Episódio 1"))))
        assertNull(bestResult("  ", listOf(Record("ar", "A", "A", "", ArtKey.Night)), tracks))
    }
}
