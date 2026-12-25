package com.wave.music

import java.io.IOException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * What the ladder says and does around a failed start. Measured on the OPPO (2026-12-25): with
 * YouTube Music connected, every track without a file ended in "Indisponível" and the dialog blamed
 * the quality preference ("nenhuma versão sem perdas foi encontrada") because the source was resting
 * from a failure and its silence was counted as an empty search. The retry that followed was
 * answered by the same state and could not recover.
 */
class AudioSourceRetryTest {
    private val baseTrack = Track(
        id = "${YTM_PREFIX}retry01",
        title = "So Far Away",
        record = Record("r1", "Brothers in Arms", "Dire Straits", "Rock", ArtKey.entries.first()),
        seconds = 305,
        artists = listOf("Dire Straits")
    )

    private fun track(n: Int) = baseTrack.copy(id = "${YTM_PREFIX}retry$n")

    private class StubSource(
        override val id: AudioSourceId,
        override val requiresNetwork: Boolean = true,
        override val capabilities: AudioSourceCapabilities,
        private val block: suspend () -> ResolvedAudioSource?
    ) : AudioSource {
        var calls = 0
        override suspend fun resolve(request: AudioSourceRequest): ResolvedAudioSource? {
            calls++
            return block()
        }
    }

    private fun context() = AudioSourceResolveContext(
        settings = AudioSourceSettings(
            order = listOf(AudioSourceId.YouTubeMusic),
            enabled = setOf(AudioSourceId.YouTubeMusic),
            quality = PlaybackQualityPreference.Automatic,
            allowFallback = true,
            losslessOnlyOnWifi = true,
            prioritizeFastStart = true
        ),
        offlineOnly = false,
        onWifi = true,
        youtubeQuality = AudioQuality.High,
        cacheScope = "test-account|BR|pt-BR"
    )

    private fun compressed() = AudioSourceCapabilities(
        streaming = true,
        downloadAllowed = false,
        formats = setOf(AudioFileFormat.OPUS),
        supportsLossless = false
    )

    private fun answer(track: Track) = ResolvedAudioSource(
        trackId = track.id,
        uri = "https://cdn.test/opus",
        provider = AudioSourceId.YouTubeMusic,
        format = AudioFileFormat.OPUS,
        codec = "OPUS"
    )

    @Test
    fun aSourceRestingFromAFailureIsReportedAsAProviderError() = runBlocking {
        var clock = 1_000L
        val youtube = StubSource(AudioSourceId.YouTubeMusic, capabilities = compressed()) {
            throw IOException("stream request failed")
        }
        val resolver = AudioSourceResolver(
            AudioSourceRegistry(listOf(youtube)),
            health = AudioSourceHealth(),
            now = { clock }
        )

        val first = resolver.resolveDetailed(track(1), context())
        assertNull(first.source)
        assertEquals(AudioResolutionReason.ProviderError, first.issue)
        assertEquals(1, youtube.calls)

        // Inside the cooldown the source is not asked at all, and that absence is still evidence:
        // it must not be reported as "no compatible source was found".
        clock += 5_000L
        val second = resolver.resolveDetailed(track(2), context())
        assertNull(second.source)
        assertEquals(AudioResolutionReason.ProviderError, second.issue)
        assertEquals(1, youtube.calls)

        // An explicit retry is a new attempt: the cooldown is gone and the source is asked again.
        clock += 1_000L
        resolver.forgetFailures()
        val third = resolver.resolveDetailed(track(3), context())
        assertNull(third.source)
        assertEquals(2, youtube.calls)
    }

    @Test
    fun anExplicitRetryIsNotAnsweredByTheCachedMiss() = runBlocking {
        var clock = 1_000L
        var ready = false
        val youtube = StubSource(AudioSourceId.YouTubeMusic, capabilities = compressed()) {
            if (ready) answer(baseTrack) else null
        }
        val resolver = AudioSourceResolver(
            AudioSourceRegistry(listOf(youtube)),
            health = AudioSourceHealth(),
            now = { clock }
        )

        assertNull(resolver.resolve(baseTrack, context()))
        assertEquals(1, youtube.calls)

        // The miss is cached for the negative TTL: pressing play again would be answered by it.
        ready = true
        clock += 2_000L
        assertNull(resolver.resolve(baseTrack, context()))
        assertEquals(1, youtube.calls)

        resolver.forgetFailures()
        assertEquals(AudioSourceId.YouTubeMusic, resolver.resolve(baseTrack, context())?.provider)
        assertEquals(2, youtube.calls)
    }
}
