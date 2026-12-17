package com.wave.music

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.fail
import org.junit.Test
import java.io.IOException

class Net001ArtistFallbackTest {
    private fun song(id: String, artist: String) = YtmSong(id, "Faixa", listOf(artist), "Álbum", 200)

    @Test fun searchesTheArtistNameOnlyOnceAndKeepsTheOriginalOrder() = runBlocking {
        var calls = 0
        val hits = listOf(
            song("match-1", "Artista X"),
            song("other", "Outro"),
            song("match-2", "Artista X")
        )
        val selected = artistFallbackSongs("Artista X") {
            calls++
            hits
        }
        assertEquals(1, calls)
        assertEquals(listOf("match-1", "match-2"), selected.map { it.videoId })
    }

    @Test fun noMatchReusesTheSameHitsForTheFallback() = runBlocking {
        var calls = 0
        val hits = (0 until 12).map { song("other-$it", "Outro") }
        val selected = artistFallbackSongs("Artista X") {
            calls++
            hits
        }
        assertEquals(1, calls)
        assertEquals(hits.take(10).map { it.videoId }, selected.map { it.videoId })
    }

    @Test fun aFailedFallbackSearchIsAnErrorNotAnEmptyResult() = runBlocking {
        var calls = 0
        try {
            artistFallbackSongs("Artista X") {
                calls++
                throw IOException("offline")
            }
            fail("an offline fallback must not be reported as a valid empty result")
        } catch (_: IOException) {
            // Expected: the caller can surface the failure instead of caching an absence.
        }
        assertEquals(1, calls)
    }
}
