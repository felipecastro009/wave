package com.wave.music

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

// Fakes only: synthetic scope/cookie placeholders, no network and no real account data.
class Cache001SessionIsolationTest {
    private fun feed(title: String) = RemoteHomeFeed(
        shelves = listOf(RemoteHomeShelf(title, null, emptyList()))
    )

    @Test fun latePrivateFeedWriteFromSessionACannotLeakIntoSessionB() = runBlocking {
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val calls = AtomicInteger()
        val backend = object : YouTubeMusicBackend {
            override suspend fun search(query: String) = emptyList<YtmSong>()
            override suspend fun audioFormats(videoId: String, cookie: String?) = emptyList<YtmFormat>()
            override suspend fun homeFeed(params: String?, cookie: String?): RemoteHomeFeed {
                calls.incrementAndGet()
                return if (cookie == "SAPISID=scope-a") {
                    started.complete(Unit)
                    release.await()
                    feed("A")
                } else feed("B")
            }
        }

        var scope = "scopeA"
        var cookie = "SAPISID=scope-a"
        val provider = YouTubeMusicProvider(backend, session = { cookie }, scope = { scope })

        val a = async { provider.homeFeed() }
        started.await()
        scope = "scopeB"
        cookie = "SAPISID=scope-b"
        val b = provider.homeFeed()
        release.complete(Unit)
        val lateA = a.await()
        val bAgain = provider.homeFeed()

        assertEquals("A", lateA.shelves.single().title)
        assertEquals("B", b.shelves.single().title)
        assertEquals("B", bAgain.shelves.single().title)
        assertEquals("A must not satisfy B's cache", 2, calls.get())
    }

    private class ScopedStore(var value: String? = null, var scope: String? = null) : SessionStore {
        override fun read() = value
        override fun write(cookie: String) { value = cookie }
        override fun clear() { value = null }
        override fun readScope() = scope
        override fun writeScope(scope: String) { this.scope = scope }
        override fun clearScope() { scope = null }
    }

    @Test fun cacheScopeRotatesWithTheSessionAndSurvivesARestart() {
        val store = ScopedStore()
        var next = 0
        val first = YouTubeMusicSession(store, newScope = { "scope-${++next}" })
        assertTrue(first.signIn("SAPISID=placeholder-a"))
        val aScope = first.cacheScope
        first.signOut()
        assertEquals("anonymous", first.cacheScope)
        assertTrue(first.signIn("SAPISID=placeholder-b"))
        val bScope = first.cacheScope
        assertNotEquals(aScope, bScope)

        val restarted = YouTubeMusicSession(store, newScope = { "scope-${++next}" })
        assertEquals(bScope, restarted.cacheScope)
    }
}
