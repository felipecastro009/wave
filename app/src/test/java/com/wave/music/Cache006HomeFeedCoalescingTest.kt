package com.wave.music

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

class Cache006HomeFeedCoalescingTest {
    private fun feed(title: String) = RemoteHomeFeed(
        shelves = listOf(RemoteHomeShelf(title, null, emptyList()))
    )

    private class FakeBackend(
        private val gate: CompletableDeferred<Unit>? = null,
        private val failFirst: Boolean = false
    ) : YouTubeMusicBackend {
        var calls = 0
        val started = CompletableDeferred<Unit>()
        override suspend fun search(query: String) = emptyList<YtmSong>()
        override suspend fun audioFormats(videoId: String, cookie: String?) = emptyList<YtmFormat>()
        override suspend fun homeFeed(params: String?, cookie: String?): RemoteHomeFeed {
            calls++
            if (failFirst && calls == 1) throw IOException("first attempt fails")
            if (calls == 1 && gate != null) {
                started.complete(Unit)
                gate.await()
                return RemoteHomeFeed(shelves = listOf(RemoteHomeShelf("first", null, emptyList())))
            }
            return RemoteHomeFeed(shelves = listOf(RemoteHomeShelf("next", null, emptyList())))
        }
    }

    @Test fun eightColdConsumersShareOneNetworkCall() = runBlocking {
        val gate = CompletableDeferred<Unit>()
        val backend = FakeBackend(gate)
        val provider = YouTubeMusicProvider(backend)
        val consumers = List(8) { async { provider.homeFeed() } }
        backend.started.await()
        delay(80)
        gate.complete(Unit)
        val feeds = consumers.map { it.await() }
        assertEquals(1, backend.calls)
        assertTrue(feeds.all { it.shelves.single().title == "first" })
    }

    @Test fun forceRefreshIsIndependentAndSupersedesTheOlderCache() = runBlocking {
        val gate = CompletableDeferred<Unit>()
        val backend = FakeBackend(gate)
        val provider = YouTubeMusicProvider(backend)
        val first = async { provider.homeFeed() }
        backend.started.await()
        val forced = provider.homeFeed(forceRefresh = true)
        assertEquals("next", forced.shelves.single().title)
        assertEquals(2, backend.calls)
        gate.complete(Unit)
        assertEquals("first", first.await().shelves.single().title)
        val cached = provider.homeFeed()
        assertEquals("next", cached.shelves.single().title)
        assertEquals(2, backend.calls)
    }

    @Test fun aFailedSharedRequestDoesNotPoisonTheNextOne() = runBlocking {
        val backend = FakeBackend(failFirst = true)
        val provider = YouTubeMusicProvider(backend)
        assertTrue(provider.homeFeed().shelves.isEmpty())
        val second = provider.homeFeed()
        assertEquals("next", second.shelves.single().title)
        assertEquals(2, backend.calls)
    }

    @Test fun cancellingOneConsumerDoesNotCancelTheSharedRequest() = runBlocking {
        val gate = CompletableDeferred<Unit>()
        val backend = FakeBackend(gate)
        val provider = YouTubeMusicProvider(backend)
        val consumer = launch { provider.homeFeed() }
        backend.started.await()
        consumer.cancelAndJoin()
        gate.complete(Unit)
        val result = provider.homeFeed()
        assertEquals("first", result.shelves.single().title)
        assertEquals(1, backend.calls)
    }
}
