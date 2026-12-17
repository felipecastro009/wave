package com.wave.music

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class Net005LyricsCacheTest {
    private val track = Catalog.tracks.first().copy(id = YTM_PREFIX + "lyrics")
    private fun rich(provider: String = "Better") = MultiProviderLyricsResult(
        lyrics = Lyrics.Synced(listOf(LyricLine(0, "linha"))),
        richLines = listOf(RichLyricLine(0, 1_000, "linha", words = listOf(WordTiming(0, 1_000, "linha")))),
        provider = provider
    )

    @Before fun clear() = MultiProviderLyrics.clearCache()

    @Test fun richResultReturnsBeforeASlowProviderFinishes() = runBlocking {
        val releaseSlow = CompletableDeferred<Unit>()
        val started = System.nanoTime()
        val result = MultiProviderLyrics.fetchBestCached(
            key = "net005-key",
            providers = listOf(
                { rich() },
                { releaseSlow.await(); null }
            )
        ) { null }
        val elapsedMs = (System.nanoTime() - started) / 1_000_000L
        assertEquals("Better", result.provider)
        assertTrue("rich result waited for the slow provider: ${elapsedMs}ms", elapsedMs < 500L)
        releaseSlow.complete(Unit)
        delay(20)
    }

    @Test fun reopeningUsesTheSessionCacheWithoutCallingProvidersAgain() = runBlocking {
        var calls = 0
        val first = MultiProviderLyrics.fetchBestCached("net005-reopen", listOf({ calls++; rich() })) { null }
        var laterCalls = 0
        val second = MultiProviderLyrics.fetchBestCached("net005-reopen", listOf({
            laterCalls++
            error("a cache hit must not fetch")
        })) { null }
        assertEquals(first, second)
        assertEquals(1, calls)
        assertEquals(0, laterCalls)
    }

    @Test fun unavailableIsNotCachedSoTheNextAttemptCanRecover() = runBlocking {
        var firstCalls = 0
        val unavailable = MultiProviderLyrics.fetchBestCached(
            key = "net005-unavailable",
            providers = listOf({ firstCalls++; null })
        ) { null }
        assertEquals(Lyrics.Unavailable, unavailable.lyrics)
        assertEquals(TrackState.RECOVERED, recoverAfterUnavailable())
    }

    private enum class TrackState { RECOVERED }

    private suspend fun recoverAfterUnavailable(): TrackState {
        val result = MultiProviderLyrics.fetchBestCached("net005-unavailable", listOf({ rich("Recovered") })) { null }
        return if (result.provider == "Recovered") TrackState.RECOVERED else error("unexpected ${result.provider}")
    }

    @Test fun fallbackSuccessIsCachedButIsNotMistakenForUnavailable() = runBlocking {
        val first = MultiProviderLyrics.fetchBestCached("net005-fallback", listOf({ null })) { "Linha A\nLinha B" }
        assertEquals(Lyrics.Plain(listOf("Linha A", "Linha B")), first.lyrics)
        var calls = 0
        val second = MultiProviderLyrics.fetchBestCached("net005-fallback", listOf({ calls++; rich() })) { null }
        assertEquals("YouTube Music", second.provider)
        assertEquals(0, calls)
    }

    @Test fun concurrentCallersShareOneProviderRace() = runBlocking {
        val gate = CompletableDeferred<Unit>()
        var calls = 0
        val provider: suspend () -> MultiProviderLyricsResult? = {
            calls++
            gate.await()
            rich("Shared")
        }
        val first = async { MultiProviderLyrics.fetchBestCached("net005-shared", listOf(provider)) { null } }
        delay(80)
        val second = async { MultiProviderLyrics.fetchBestCached("net005-shared", listOf(provider)) { null } }
        delay(40)
        gate.complete(Unit)
        assertEquals("Shared", first.await().provider)
        assertEquals("Shared", second.await().provider)
        assertEquals(1, calls)
    }

    @Test fun cacheKeyIncludesDurationAndLanguage() {
        val base = MultiProviderLyrics.lyricsCacheKey(track, "pt-BR")
        assertNotEquals(base, MultiProviderLyrics.lyricsCacheKey(track.copy(seconds = track.seconds + 1), "pt-BR"))
        assertNotEquals(base, MultiProviderLyrics.lyricsCacheKey(track, "en"))
    }
}
