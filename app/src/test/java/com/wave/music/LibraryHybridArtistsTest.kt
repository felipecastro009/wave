package com.wave.music

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LibraryHybridArtistsTest {

    private fun record(
        id: String,
        name: String,
        artist: String,
        artworkUrl: String? = null
    ) = Record(
        id = id,
        name = name,
        artist = artist,
        genre = "",
        art = ArtKey.Night,
        artworkUrl = artworkUrl
    )

    @Test
    fun mergesSavedAndListenedWithListenedFirst() {
        val savedOnly = record("UC1", "Saved Only", "Saved Only", artworkUrl = "https://img/saved")
        val both = record("UC2", "Zé Ramalho", "Zé Ramalho", artworkUrl = "https://img/ze")
        val topArtists = listOf(
            ArtistAffinity(
                artistKey = "ze ramalho",
                shortTerm = 2f,
                longTerm = 1f,
                combined = 3f,
                playCount = 12,
                lastPlayedAtMs = 1000L,
                displayLabel = "Zé Ramalho"
            ),
            ArtistAffinity(
                artistKey = "coldplay",
                shortTerm = 1f,
                longTerm = 0.5f,
                combined = 1.5f,
                playCount = 4,
                lastPlayedAtMs = 900L,
                displayLabel = "Coldplay"
            )
        )
        val albums = listOf(
            record("ALB1", "A Head Full of Dreams", "Coldplay", artworkUrl = "https://img/coldplay-album")
        )

        val result = buildHybridLibraryArtists(
            topArtists = topArtists,
            historyTracks = emptyList(),
            savedYtmArtists = listOf(savedOnly, both),
            savedLocalArtists = emptyList(),
            savedYtmAlbums = albums
        )

        assertEquals(listOf("Zé Ramalho", "Coldplay", "Saved Only"), result.map { it.displayName })
        assertEquals(HybridArtistSource.SavedAndListened, result[0].source)
        assertEquals("https://img/ze", result[0].artworkUrl)
        assertEquals(12, result[0].playCount)

        assertEquals(HybridArtistSource.Listened, result[1].source)
        assertEquals("https://img/coldplay-album", result[1].artworkUrl)
        assertEquals("ALB1", result[1].fallbackAlbumId)
        assertNull(result[1].record)
        assertFalse(result[1].isSaved)

        assertEquals(HybridArtistSource.Saved, result[2].source)
        assertTrue(result[2].isSaved)
        assertFalse(result[2].isListened)
    }

    @Test
    fun filtersByScope() {
        val saved = record("UC1", "A", "A")
        val top = listOf(
            ArtistAffinity("b", 1f, 1f, 2f, playCount = 3, lastPlayedAtMs = 1L, displayLabel = "B")
        )
        val all = buildHybridLibraryArtists(top, emptyList(), listOf(saved), emptyList(), emptyList())

        assertEquals(2, filterHybridLibraryArtists(all, ArtistLibraryScope.All).size)
        assertEquals(listOf("B"), filterHybridLibraryArtists(all, ArtistLibraryScope.Listened).map { it.displayName })
        assertEquals(listOf("A"), filterHybridLibraryArtists(all, ArtistLibraryScope.Saved).map { it.displayName })
    }
}
