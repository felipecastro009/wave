package com.wave.music

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * End-to-end behaviour of the FLAC -> Opus fallback: a source that answers 429 must drop out of the
 * rotation for the window it asked for, then come back, and its absence must not be cached as a
 * verdict about the track.
 */
class AudioSourceDeferralTest {
    private val baseTrack = Track(
        id = "${YTM_PREFIX}defer01",
        title = "Starboy",
        record = Record("r1", "Starboy", "The Weeknd", "Pop", ArtKey.entries.first()),
        seconds = 230,
        artists = listOf("The Weeknd")
    )

    private fun track(n: Int) = baseTrack.copy(id = "${YTM_PREFIX}defer$n")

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

    private fun context(
        order: List<AudioSourceId> = listOf(AudioSourceId.Qobuz, AudioSourceId.YouTubeMusic),
        allowPaidSources: Boolean = false
    ) = AudioSourceResolveContext(
        settings = AudioSourceSettings(
            order = order,
            enabled = order.toSet(),
            quality = PlaybackQualityPreference.Automatic,
            allowFallback = true,
            losslessOnlyOnWifi = true,
            prioritizeFastStart = true
        ),
        offlineOnly = false,
        onWifi = true,
        youtubeQuality = AudioQuality.High,
        cacheScope = "test-account|BR|pt-BR",
        allowPaidSources = allowPaidSources,
        allowPaidNetworkCalls = allowPaidSources,
        allowPaidCredits = allowPaidSources
    )

    private fun caps(lossless: Boolean) = AudioSourceCapabilities(
        streaming = true,
        downloadAllowed = false,
        formats = if (lossless) setOf(AudioFileFormat.FLAC, AudioFileFormat.AAC) else setOf(AudioFileFormat.OPUS),
        supportsLossless = lossless
    )

    private fun playable(id: AudioSourceId, artist: Track) = ResolvedAudioSource(
        trackId = artist.id,
        uri = "https://cdn.test/${id.key}",
        provider = id,
        format = if (id == AudioSourceId.Qobuz) AudioFileFormat.FLAC else AudioFileFormat.OPUS,
        codec = if (id == AudioSourceId.Qobuz) "FLAC" else "OPUS"
    )

    @Test
    fun rateLimitedSourceDropsOutForItsOwnWindowThenReturns() = runBlocking {
        var clock = 1_000L
        val qobuz = StubSource(AudioSourceId.Qobuz, capabilities = caps(true)) {
            throw QobuzAddonRateLimitedException("Qobuz rate limited (429)", retryAfterMs = 15_000L)
        }
        val youtube = StubSource(AudioSourceId.YouTubeMusic, capabilities = caps(false)) {
            playable(AudioSourceId.YouTubeMusic, baseTrack)
        }
        val resolver = AudioSourceResolver(
            AudioSourceRegistry(listOf(qobuz, youtube)),
            health = AudioSourceHealth(),
            now = { clock }
        )

        val first = resolver.resolve(baseTrack, context())
        assertEquals(AudioSourceId.YouTubeMusic, first?.provider)
        assertEquals(1, qobuz.calls)

        // Inside the requested window: skipped, without the 30s that a counted failure would add.
        clock += 5_000L
        resolver.resolve(track(2), context())
        assertEquals(1, qobuz.calls)

        // The window the addon asked for has elapsed: it is consulted again.
        clock += 10_000L
        resolver.resolve(track(3), context())
        assertEquals(2, qobuz.calls)
    }

    @Test
    fun aPaidSourceRateLimitDefersInsteadOfCountingAFailure() = runBlocking {
        var clock = 1_000L
        val muzo = StubSource(AudioSourceId.MuzoData, capabilities = caps(true)) {
            throw MuzoApiException(MuzoFailureReason.RateLimited, retryAfterMs = 20_000L)
        }
        val youtube = StubSource(AudioSourceId.YouTubeMusic, capabilities = caps(false)) {
            playable(AudioSourceId.YouTubeMusic, baseTrack)
        }
        val resolver = AudioSourceResolver(
            AudioSourceRegistry(listOf(muzo, youtube)),
            health = AudioSourceHealth(),
            now = { clock }
        )
        val paidContext = context(
            order = listOf(AudioSourceId.MuzoData, AudioSourceId.YouTubeMusic),
            allowPaidSources = true
        )

        val first = resolver.resolve(baseTrack, paidContext)
        assertEquals(AudioSourceId.YouTubeMusic, first?.provider)
        assertEquals(1, muzo.calls)

        // Parked for exactly the window Muzo asked for, not the 30s a counted failure would add.
        clock += 19_000L
        resolver.resolve(track(2), paidContext)
        assertEquals(1, muzo.calls)

        clock += 1_000L
        resolver.resolve(track(3), paidContext)
        assertEquals(2, muzo.calls)
    }

    @Test
    fun deferralIsNotCachedAsAVerdictAboutTheTrack() = runBlocking {
        var clock = 1_000L
        val qobuz = StubSource(AudioSourceId.Qobuz, capabilities = caps(true)) {
            throw QobuzAddonRateLimitedException("Qobuz addon quiet window", retryAfterMs = 8_000L)
        }
        val youtube = StubSource(AudioSourceId.YouTubeMusic, capabilities = caps(false)) { null }
        val resolver = AudioSourceResolver(
            AudioSourceRegistry(listOf(qobuz, youtube)),
            health = AudioSourceHealth(),
            now = { clock }
        )

        assertNull(resolver.resolve(baseTrack, context()))
        assertEquals(1, qobuz.calls)

        clock += 8_000L
        assertNull(resolver.resolve(baseTrack, context()))
        assertEquals(2, qobuz.calls)
    }

    @Test
    fun aRealFailureStillEscalatesTheSource() = runBlocking {
        var clock = 1_000L
        val qobuz = StubSource(AudioSourceId.Qobuz, capabilities = caps(true)) {
            throw QobuzAddonTransientException("Qobuz server error (503)")
        }
        val youtube = StubSource(AudioSourceId.YouTubeMusic, capabilities = caps(false)) {
            playable(AudioSourceId.YouTubeMusic, baseTrack)
        }
        val resolver = AudioSourceResolver(
            AudioSourceRegistry(listOf(qobuz, youtube)),
            health = AudioSourceHealth(),
            now = { clock }
        )

        resolver.resolve(baseTrack, context())
        assertEquals(1, qobuz.calls)

        // 30s base cooldown: still parked just before it.
        clock += 29_000L
        resolver.resolve(track(2), context())
        assertEquals(1, qobuz.calls)

        clock += 1_000L
        resolver.resolve(track(3), context())
        assertEquals(2, qobuz.calls)
    }
}
