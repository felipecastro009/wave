package com.wave.music

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

class Cache002HomeFreshnessTest {
    private class Backend : YouTubeMusicBackend {
        var calls = 0
        var fail = false
        var title = "A"
        override suspend fun search(query: String) = emptyList<YtmSong>()
        override suspend fun audioFormats(videoId: String, cookie: String?) = emptyList<YtmFormat>()
        override suspend fun homeFeed(params: String?, cookie: String?): RemoteHomeFeed {
            calls++
            if (fail) throw IOException("offline")
            return RemoteHomeFeed(shelves = listOf(RemoteHomeShelf(title, null, emptyList())))
        }
    }

    @Test fun providerRevalidatesAfterTheFiveMinuteWindowAndNotBefore() = runBlocking {
        val backend = Backend()
        val provider = YouTubeMusicProvider(backend)
        var now = 1_000L
        provider.nowMs = { now }
        assertEquals("A", provider.homeFeed().shelves.single().title)
        now = 300_999L
        assertEquals("A", provider.homeFeed().shelves.single().title)
        assertEquals(1, backend.calls)
        now = 301_000L
        backend.title = "B"
        assertEquals("B", provider.homeFeed().shelves.single().title)
        assertEquals(2, backend.calls)
    }

    @Test fun failedRevalidationDoesNotPromoteTheStaleHit() = runBlocking {
        val backend = Backend()
        val provider = YouTubeMusicProvider(backend)
        var now = 1_000L
        provider.nowMs = { now }
        provider.homeFeed()
        now = 301_000L
        backend.fail = true
        assertTrue(provider.homeFeed().shelves.isEmpty())
        assertEquals(2, backend.calls)
        backend.fail = false
        backend.title = "Recovered"
        now = 301_001L
        assertEquals("Recovered", provider.homeFeed().shelves.single().title)
        assertEquals(3, backend.calls)
    }

    @Test fun aDifferentScopeOrLocaleMissesTheCache() = runBlocking {
        val backend = Backend()
        var scope = "session|BR|pt-BR"
        val provider = YouTubeMusicProvider(backend, scope = { scope })
        provider.nowMs = { 1_000L }
        provider.homeFeed()
        scope = "session|US|en-US"
        provider.homeFeed()
        assertEquals(2, backend.calls)
    }
}
