package com.wave.music

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SpotifyPlaylistImporterTest {
    @Test
    fun extractsPlaylistIdFromStandardUrlsAndUris() {
        assertEquals(
            "37i9dQZF1DXcBWIGoYBM5M",
            SpotifyPlaylistImporter.extractPlaylistId("https://open.spotify.com/playlist/37i9dQZF1DXcBWIGoYBM5M?si=abc123")
        )
        assertEquals(
            "37i9dQZF1DXcBWIGoYBM5M",
            SpotifyPlaylistImporter.extractPlaylistId("https://open.spotify.com/embed/playlist/37i9dQZF1DXcBWIGoYBM5M")
        )
        assertEquals(
            "37i9dQZF1DXcBWIGoYBM5M",
            SpotifyPlaylistImporter.extractPlaylistId("https://open.spotify.com/intl-pt/playlist/37i9dQZF1DXcBWIGoYBM5M")
        )
        assertEquals(
            "37i9dQZF1DXcBWIGoYBM5M",
            SpotifyPlaylistImporter.extractPlaylistId("spotify:playlist:37i9dQZF1DXcBWIGoYBM5M")
        )
        assertEquals(
            "37i9dQZF1DXcBWIGoYBM5M",
            SpotifyPlaylistImporter.extractPlaylistId("37i9dQZF1DXcBWIGoYBM5M")
        )
    }

    @Test
    fun rejectsNonPlaylistLinks() {
        assertNull(SpotifyPlaylistImporter.extractPlaylistId(""))
        assertNull(SpotifyPlaylistImporter.extractPlaylistId("https://open.spotify.com/track/4cOdK2wGLETKBW3PvgPWqT"))
        assertNull(SpotifyPlaylistImporter.extractPlaylistId("https://example.com/playlist/short"))
    }
}
