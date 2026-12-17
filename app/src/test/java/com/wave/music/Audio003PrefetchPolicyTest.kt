package com.wave.music

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class Audio003PrefetchPolicyTest {
    private class FakeTransport : AudioTransport {
        override var onEnded: () -> Unit = {}
        override var onFailed: () -> Unit = {}
        override var onPlayingChanged: (Boolean) -> Unit = {}
        override var positionMs = 0L
        override var durationMs = 10_000L
        override var failureHttpStatus = 0
        override var resumePositionMs = 0L
        override var videoStreams: YtmVideoStreams? = null
        val loads = mutableListOf<String>()
        override fun load(uri: String) { loads += uri; positionMs = 0 }
        override fun play() = Unit
        override fun pause() = Unit
        override fun seekTo(ms: Long) { positionMs = ms }
        override fun setVolume(volume: Float) = Unit
        override fun release() = Unit
    }

    private val a = Catalog.tracks[0]
    private val b = Catalog.tracks[1]

    private fun engine(
        transport: FakeTransport,
        activeCalls: MutableList<String>,
        prefetchCalls: MutableList<String>,
        prefetched: CompletableDeferred<Unit>,
        policy: () -> String = { "v1" },
        reusable: () -> Boolean = { true }
    ): TransportPlaybackEngine {
        val scope = CoroutineScope(Dispatchers.Unconfined)
        val engine = TransportPlaybackEngine(
            scope,
            SimulatedPlaybackEngine(scope, Catalog, { 0L }, { false }),
            transport
        ) { track ->
            activeCalls += track.id
            "active:${track.id}"
        }
        engine.prefetchUriFor = { track ->
            prefetchCalls += track.id
            prefetched.complete(Unit)
            "prefetch:${track.id}"
        }
        engine.prefetchIdentity = policy
        engine.canReusePrefetched = { reusable() }
        return engine
    }

    private suspend fun awaitPrefetchThenNext(
        activeCalls: MutableList<String>,
        transport: FakeTransport
    ): TransportPlaybackEngine {
        val prefetched = CompletableDeferred<Unit>()
        val prefetchCalls = mutableListOf<String>()
        val engine = engine(transport, activeCalls, prefetchCalls, prefetched)
        engine.play(listOf(a, b))
        withTimeout(3_000) { prefetched.await() }
        delay(80)
        engine.next()
        assertEquals(listOf(b.id), prefetchCalls)
        return engine
    }

    @Test fun prefetchUsesThePreloadResolverAndActivePlaybackReusesIt() = runBlocking {
        val transport = FakeTransport()
        val activeCalls = mutableListOf<String>()
        awaitPrefetchThenNext(activeCalls, transport)
        assertEquals(listOf(a.id), activeCalls)
        assertEquals("prefetch:${b.id}", transport.loads.last())
    }

    @Test fun changingTheQualityOrSessionIdentityForcesANewActiveResolution() = runBlocking {
        val transport = FakeTransport()
        val activeCalls = mutableListOf<String>()
        var policy = "v1"
        val prefetched = CompletableDeferred<Unit>()
        val prefetchCalls = mutableListOf<String>()
        val engine = engine(transport, activeCalls, prefetchCalls, prefetched, policy = { policy })
        engine.play(listOf(a, b))
        withTimeout(3_000) { prefetched.await() }
        delay(80)
        policy = "v2"
        engine.next()
        assertTrue(b.id in activeCalls)
        assertEquals("active:${b.id}", transport.loads.last())
    }

    @Test fun localOrOfflinePolicyForbidsReuseOfTheRemotePrefetch() = runBlocking {
        val transport = FakeTransport()
        val activeCalls = mutableListOf<String>()
        var reusable = true
        val prefetched = CompletableDeferred<Unit>()
        val prefetchCalls = mutableListOf<String>()
        val engine = engine(transport, activeCalls, prefetchCalls, prefetched, reusable = { reusable })
        engine.play(listOf(a, b))
        withTimeout(3_000) { prefetched.await() }
        delay(80)
        reusable = false
        engine.next()
        assertTrue(b.id in activeCalls)
        assertEquals("active:${b.id}", transport.loads.last())
    }

    @Test fun invalidationDropsTheCachedPrefetch() = runBlocking {
        val transport = FakeTransport()
        val activeCalls = mutableListOf<String>()
        val prefetched = CompletableDeferred<Unit>()
        val prefetchCalls = mutableListOf<String>()
        val engine = engine(transport, activeCalls, prefetchCalls, prefetched)
        engine.play(listOf(a, b))
        withTimeout(3_000) { prefetched.await() }
        delay(80)
        engine.invalidatePrefetch()
        engine.next()
        assertTrue(b.id in activeCalls)
        assertEquals("active:${b.id}", transport.loads.last())
    }
    @Test fun prefetchEntryNeverOutlivesTheMediaDeadline() = runBlocking {
        val transport = FakeTransport()
        val activeCalls = mutableListOf<String>()
        val prefetched = CompletableDeferred<Unit>()
        val prefetchCalls = mutableListOf<String>()
        val engine = engine(transport, activeCalls, prefetchCalls, prefetched)
        engine.prefetchExpiryFor = { System.currentTimeMillis() + 20L }
        engine.play(listOf(a, b))
        withTimeout(3_000) { prefetched.await() }
        delay(80)
        engine.next()
        assertEquals("active:${b.id}", transport.loads.last())
        assertTrue(b.id in activeCalls)
    }

    @Test fun rejectedPrefetchedUriIsNotReusedForTheNextTrack() = runBlocking {
        val transport = FakeTransport()
        val activeCalls = mutableListOf<String>()
        val prefetched = CompletableDeferred<Unit>()
        val prefetchCalls = mutableListOf<String>()
        val engine = engine(transport, activeCalls, prefetchCalls, prefetched)
        engine.play(listOf(a, b))
        withTimeout(3_000) { prefetched.await() }
        delay(80)
        engine.invalidatePrefetchedUri("prefetch:${b.id}")
        engine.next()
        assertTrue(b.id in activeCalls)
        assertEquals("active:${b.id}", transport.loads.last())
    }

}
