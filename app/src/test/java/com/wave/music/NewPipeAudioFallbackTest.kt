package com.wave.music

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NewPipeAudioFallbackTest {
    private val track = Track(
        id = "ytm:abcdefghijk",
        title = "Test",
        record = Record("r", "Album", "Artist", "Pop", ArtKey.entries.first()),
        seconds = 180,
        artists = listOf("Artist")
    )

    private class FakeBackend(private val formats: List<YtmFormat>) : YouTubeMusicBackend {
        var formatCalls = 0
        override suspend fun search(query: String): List<YtmSong> = emptyList()
        override suspend fun audioFormats(videoId: String, cookie: String?): List<YtmFormat> {
            formatCalls++
            return formats
        }
    }

    private class FakeNewPipe(private var list: List<NewPipeAudioStream>) : NewPipeAudioProvider {
        var calls = 0
        override suspend fun fetchAudioStreams(videoId: String): List<NewPipeAudioStream> {
            calls++
            return list
        }
    }

    private fun request(allowNewPipe: Boolean, forceNewPipe: Boolean = false) = AudioSourceRequest(
        track = track,
        qualityPreference = PlaybackQualityPreference.High,
        youtubeQuality = AudioQuality.High,
        allowNetwork = true,
        onWifi = true,
        allowFallback = true,
        losslessOnlyOnWifi = false,
        allowNewPipeFallback = allowNewPipe,
        forceNewPipeFallback = forceNewPipe
    )

    private val newPipeStream = NewPipeAudioStream("https://np.example/audio", "audio/webm", "opus", 128)

    @Test fun probeRejectsARefusedFallbackAndSelectsTheNextCandidate() = runBlocking {
        val backend = FakeBackend(emptyList())
        val first = NewPipeAudioStream("https://np.example/first", "audio/webm", "opus", 128)
        val second = NewPipeAudioStream("https://np.example/second", "audio/webm", "opus", 128)
        val fallback = FakeNewPipe(listOf(first, second))
        val probed = mutableListOf<String>()
        val source = YouTubeMusicAudioSource(
            YouTubeMusicProvider(backend),
            NewPipeAudioFallback(fallback, probe = { url ->
                probed += url
                if (url == first.url) ProbeVerdict.REFUSED else ProbeVerdict.OK
            })
        )
        val resolved = source.resolve(request(allowNewPipe = true))
        assertEquals(second.url, resolved?.uri)
        assertEquals(listOf(first.url, second.url), probed)
    }

    @Test fun healthyNativeStreamNeverCallsNewPipe() = runBlocking {
        val backend = FakeBackend(listOf(YtmFormat("https://native.example/audio", "audio/webm", 128_000, drm = false)))
        val fallback = FakeNewPipe(listOf(newPipeStream))
        val source = YouTubeMusicAudioSource(YouTubeMusicProvider(backend), NewPipeAudioFallback(fallback))
        val resolved = source.resolve(request(allowNewPipe = true))
        assertNotNull(resolved)
        assertEquals("https://native.example/audio", resolved?.uri)
        assertEquals(AudioStreamOrigin.Native, resolved?.streamOrigin)
        assertEquals(0, fallback.calls)
    }

    @Test fun missingNativeCandidateUsesNewPipeOnlyWhenAllowed() = runBlocking {
        val backend = FakeBackend(emptyList())
        val fallback = FakeNewPipe(listOf(newPipeStream))
        val source = YouTubeMusicAudioSource(YouTubeMusicProvider(backend), NewPipeAudioFallback(fallback))
        assertNull(source.resolve(request(allowNewPipe = false)))
        assertEquals(0, fallback.calls)
        val resolved = source.resolve(request(allowNewPipe = true))
        assertEquals("https://np.example/audio", resolved?.uri)
        assertEquals(AudioStreamOrigin.NewPipe, resolved?.streamOrigin)
        assertEquals(AudioFileFormat.OPUS, resolved?.format)
        assertEquals(1, fallback.calls)
    }

    @Test fun prefetchResolutionDoesNotUseNewPipe() = runBlocking {
        val backend = FakeBackend(emptyList())
        val fallback = FakeNewPipe(listOf(newPipeStream))
        val source = YouTubeMusicAudioSource(YouTubeMusicProvider(backend), NewPipeAudioFallback(fallback))
        // prefetch maps to allowNewPipeFallback=false; the native path is the only one consulted.
        assertNull(source.resolve(request(allowNewPipe = false)))
        assertEquals(0, fallback.calls)
    }

    @Test fun finalRecoveryAttemptCanForceNewPipeOverAHealthyNativeCandidate() = runBlocking {
        val backend = FakeBackend(listOf(YtmFormat("https://native.example/audio", "audio/webm", 128_000, drm = false)))
        val fallback = FakeNewPipe(listOf(newPipeStream))
        val source = YouTubeMusicAudioSource(YouTubeMusicProvider(backend), NewPipeAudioFallback(fallback))
        assertNull(source.resolve(request(allowNewPipe = false, forceNewPipe = true)))
        assertEquals(0, fallback.calls)
        val resolved = source.resolve(request(allowNewPipe = true, forceNewPipe = true))
        assertEquals("https://np.example/audio", resolved?.uri)
        assertEquals(AudioStreamOrigin.NewPipe, resolved?.streamOrigin)
        assertEquals(0, backend.formatCalls)
        assertEquals(1, fallback.calls)
    }

    @Test fun resolverPropagatesForcedNewPipeFromTheRecoveryContext() = runBlocking {
        val backend = FakeBackend(listOf(YtmFormat("https://native.example/audio", "audio/webm", 128_000, drm = false)))
        val fallback = FakeNewPipe(listOf(newPipeStream))
        val resolver = AudioSourceResolver(AudioSourceRegistry(listOf(
            YouTubeMusicAudioSource(YouTubeMusicProvider(backend), NewPipeAudioFallback(fallback))
        )))
        val settings = AudioSourceSettings(
            order = listOf(AudioSourceId.YouTubeMusic),
            enabled = setOf(AudioSourceId.YouTubeMusic),
            quality = PlaybackQualityPreference.High
        )
        val resolved = resolver.resolve(
            track,
            AudioSourceResolveContext(
                settings = settings,
                offlineOnly = false,
                onWifi = true,
                youtubeQuality = AudioQuality.High,
                cacheScope = "anonymous|BR|pt-BR",
                allowPaidSources = true,
                allowPaidNetworkCalls = false,
                allowNewPipeFallback = true,
                forceNewPipeFallback = true
            )
        )
        assertEquals(AudioStreamOrigin.NewPipe, resolved?.streamOrigin)
        assertEquals("https://np.example/audio", resolved?.uri)
        assertEquals(0, backend.formatCalls)
        assertEquals(1, fallback.calls)
    }

    @Test fun secondRecoveryAttemptCanResolveThroughNewPipeAfterNativeMiss() = runBlocking {
        val backend = FakeBackend(emptyList())
        val fallback = FakeNewPipe(listOf(newPipeStream))
        val resolver = AudioSourceResolver(AudioSourceRegistry(listOf(
            YouTubeMusicAudioSource(YouTubeMusicProvider(backend), NewPipeAudioFallback(fallback))
        )))
        val settings = AudioSourceSettings(
            order = listOf(AudioSourceId.YouTubeMusic),
            enabled = setOf(AudioSourceId.YouTubeMusic),
            quality = PlaybackQualityPreference.High
        )
        fun context(allowNewPipe: Boolean) = AudioSourceResolveContext(
            settings = settings,
            offlineOnly = false,
            onWifi = true,
            youtubeQuality = AudioQuality.High,
            cacheScope = "anonymous|BR|pt-BR",
            allowPaidSources = true,
            allowPaidNetworkCalls = false,
            allowNewPipeFallback = allowNewPipe
        )
        assertNull(resolver.resolve(track, context(allowNewPipe = false), excludeUri = "https://old.example/audio"))
        val resolved = resolver.resolve(track, context(allowNewPipe = true), excludeUri = "https://old.example/audio")
        assertEquals(AudioStreamOrigin.NewPipe, resolved?.streamOrigin)
        assertEquals("https://np.example/audio", resolved?.uri)
        assertEquals(1, fallback.calls)
        assertTrue(backend.formatCalls >= 2)
    }
}
