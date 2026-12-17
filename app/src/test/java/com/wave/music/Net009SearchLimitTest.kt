package com.wave.music

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test

class Net009SearchLimitTest {
    private class FakeBackend(private val songs: List<YtmSong>) : YouTubeMusicBackend {
        override suspend fun search(query: String) = songs
        override suspend fun audioFormats(videoId: String, cookie: String?) = emptyList<YtmFormat>()
    }

    @Test fun limitIsAppliedAfterDeduplicationBeforeMapping() = runBlocking {
        val songs = listOf(
            YtmSong("a", "A", listOf("Artista"), "Álbum", 200),
            YtmSong("a", "A duplicate", listOf("Artista"), "Álbum", 200),
            YtmSong("b", "B", listOf("Artista"), "Álbum", 200),
            YtmSong("c", "C", listOf("Artista"), "Álbum", 200)
        )
        val provider = YouTubeMusicProvider(FakeBackend(songs))
        val one = provider.searchTracks("x", limit = 1) as CatalogResult.Success
        val five = provider.searchTracks("x", limit = 5) as CatalogResult.Success
        val twenty = provider.searchTracks("x", limit = 20) as CatalogResult.Success
        assertEquals(listOf("ytm:a"), one.items.map { it.id })
        assertEquals(listOf("ytm:a", "ytm:b", "ytm:c"), five.items.map { it.id })
        assertEquals(3, twenty.items.size)
    }
}
