package com.wave.music

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

class Net003SearchFailureTest {
    private class Backend : YouTubeMusicBackend {
        override suspend fun search(query: String): List<YtmSong> = throw IOException("songs offline")
        override suspend fun searchPlaylists(query: String): List<Record> = throw IOException("playlists offline")
        override suspend fun searchAlbums(query: String): List<Record> = throw IllegalStateException("albums broken")
        override suspend fun searchArtists(query: String): List<Record> = emptyList()
        override suspend fun audioFormats(videoId: String, cookie: String?) = emptyList<YtmFormat>()
    }

    @Test fun searchGroupsDistinguishFailureFromAValidEmptyAnswer() = runBlocking {
        val provider = YouTubeMusicProvider(Backend())
        assertTrue(provider.searchTracks("term") is CatalogResult.Offline)
        assertTrue(provider.searchPlaylists("term") is CatalogResult.Offline)
        assertTrue(provider.searchReleases("term") is CatalogResult.Failure)
        assertTrue(provider.searchArtists("term") is CatalogResult.Empty)
    }
}
