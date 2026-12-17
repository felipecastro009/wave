package com.wave.music

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

class Net006AccountLibraryTest {
    private class Backend(
        private val playlistsError: Boolean = false,
        private val likedEmpty: Boolean = false,
        private val artistsError: Boolean = false
    ) : YouTubeMusicBackend {
        override suspend fun search(query: String) = emptyList<YtmSong>()
        override suspend fun audioFormats(videoId: String, cookie: String?) = emptyList<YtmFormat>()
        override suspend fun accountPlaylists(cookie: String?): List<Record> {
            if (playlistsError) throw IOException("playlists unavailable")
            return listOf(Catalog.tracks.first().record.copy(id = "pl"))
        }
        override suspend fun accountLikedSongs(cookie: String?): List<YtmSong> {
            if (likedEmpty) return emptyList()
            return listOf(YtmSong("v", "Liked", listOf("Artist"), "Album", 180))
        }
        override suspend fun accountAlbums(cookie: String?): List<Record> =
            listOf(Catalog.tracks.first().record.copy(id = "alb"))
        override suspend fun accountArtists(cookie: String?): List<Record> {
            if (artistsError) throw IOException("artists unavailable")
            return listOf(Catalog.tracks.first().record.copy(id = "art"))
        }
    }

    @Test fun emptyIsDistinctFromFailureAndCollectionsKeepTheirOwnResults() = runBlocking {
        val provider = YouTubeMusicProvider(
            Backend(playlistsError = true, likedEmpty = true, artistsError = true),
            session = { "SAPISID=secret" }
        )
        assertTrue(provider.accountPlaylistsResult() is CatalogResult.Offline)
        assertTrue(provider.accountLikedSongsResult() is CatalogResult.Empty)
        assertTrue(provider.accountAlbumsResult() is CatalogResult.Success)
        assertTrue(provider.accountArtistsResult() is CatalogResult.Offline)
    }

    @Test fun aFailedSectionStaysPendingWhileSuccessfulOnesDoNotRepeat() {
        val status = AccountLibraryStatus()
        assertEquals(AccountLibrarySection.entries.toSet(), status.prepare(1L, forceRefresh = false))
        status.complete(AccountLibrarySection.Playlists)
        status.complete(AccountLibrarySection.LikedSongs)
        assertEquals(
            setOf(AccountLibrarySection.Albums, AccountLibrarySection.Artists),
            status.prepare(1L, forceRefresh = false)
        )
        status.complete(AccountLibrarySection.Albums)
        status.complete(AccountLibrarySection.Artists)
        assertTrue(status.prepare(1L, forceRefresh = false).isEmpty())
        assertEquals(AccountLibrarySection.entries.toSet(), status.prepare(2L, forceRefresh = false))
        status.clear()
        assertEquals(AccountLibrarySection.entries.toSet(), status.prepare(2L, forceRefresh = false))
    }

    @Test fun forceRefreshRequestsEveryCollectionAgain() {
        val status = AccountLibraryStatus()
        status.prepare(1L, forceRefresh = false)
        AccountLibrarySection.entries.forEach(status::complete)
        assertEquals(AccountLibrarySection.entries.toSet(), status.prepare(1L, forceRefresh = true))
    }
}
