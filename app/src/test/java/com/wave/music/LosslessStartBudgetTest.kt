package com.wave.music

import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The lossless ladder must never hold the playhead for the length of its own HTTP timeouts.
 * A network source that cannot prove lossless inside the start budget is abandoned, the caller gets
 * the compressed fallback, and that fallback is retried soon instead of being cached as a verdict.
 */
class LosslessStartBudgetTest {
    private val baseTrack = Track(
        id = "${YTM_PREFIX}budget1",
        title = "Starboy",
        record = Record("r1", "Starboy", "The Weeknd", "Pop", ArtKey.entries.first()),
        seconds = 230,
        artists = listOf("The Weeknd")
    )

    private fun track(n: Int) = baseTrack.copy(id = "${YTM_PREFIX}budget$n")

    private class StubSource(
        override val id: AudioSourceId,
        override val requiresNetwork: Boolean,
        override val capabilities: AudioSourceCapabilities,
        private val block: suspend (Track) -> ResolvedAudioSource?
    ) : AudioSource {
        var calls = 0
        override suspend fun resolve(request: AudioSourceRequest): ResolvedAudioSource? {
            calls++
            return block(request.track)
        }
    }

    private fun caps(lossless: Boolean) = AudioSourceCapabilities(
        streaming = true,
        downloadAllowed = false,
        formats = if (lossless) setOf(AudioFileFormat.FLAC) else setOf(AudioFileFormat.OPUS),
        supportsLossless = lossless
    )

    private fun playable(id: AudioSourceId, forTrack: Track, format: AudioFileFormat) = ResolvedAudioSource(
        trackId = forTrack.id,
        // Local sources are validated against their own schemes, so a local fixture must use one.
        uri = if (id == AudioSourceId.LocalFiles) {
            "file:///storage/emulated/0/Music/${forTrack.id}.flac"
        } else {
            "https://cdn.test/${id.key}/${forTrack.id}"
        },
        provider = id,
        format = format,
        codec = if (format == AudioFileFormat.FLAC) "FLAC" else "OPUS"
    )

    private fun context() = AudioSourceResolveContext(
        settings = AudioSourceSettings(
            order = listOf(AudioSourceId.Qobuz, AudioSourceId.YouTubeMusic),
            enabled = setOf(AudioSourceId.Qobuz, AudioSourceId.YouTubeMusic),
            quality = PlaybackQualityPreference.Lossless,
            allowFallback = true,
            losslessOnlyOnWifi = false,
            prioritizeFastStart = true
        ),
        offlineOnly = false,
        onWifi = true,
        youtubeQuality = AudioQuality.High,
        cacheScope = "test-account|BR|pt-BR"
    )

    @Test
    fun aSlowLosslessSourceIsAbandonedInsteadOfStallingTheStart() = runBlocking {
        var clock = 1_000L
        val qobuz = StubSource(AudioSourceId.Qobuz, requiresNetwork = true, capabilities = caps(true)) { t ->
            delay(5_000L)
            playable(AudioSourceId.Qobuz, t, AudioFileFormat.FLAC)
        }
        val youtube = StubSource(AudioSourceId.YouTubeMusic, requiresNetwork = true, capabilities = caps(false)) { t ->
            playable(AudioSourceId.YouTubeMusic, t, AudioFileFormat.OPUS)
        }
        val resolver = AudioSourceResolver(
            AudioSourceRegistry(listOf(qobuz, youtube)),
            health = AudioSourceHealth(),
            now = { clock },
            losslessBudgetMs = 80L
        )

        val started = System.currentTimeMillis()
        val resolution = resolver.resolveDetailed(baseTrack, context())
        val elapsed = System.currentTimeMillis() - started

        assertEquals(AudioSourceId.YouTubeMusic, resolution.source?.provider)
        assertTrue("the fallback must be used", resolution.losslessBudgetExpired)
        assertTrue("start waited $elapsed ms", elapsed < 1_500L)
        assertNotNull(resolution.source?.fallbackReason)
    }

    @Test
    fun aFastLosslessSourceStillWins() = runBlocking {
        var clock = 1_000L
        val qobuz = StubSource(AudioSourceId.Qobuz, requiresNetwork = true, capabilities = caps(true)) { t ->
            playable(AudioSourceId.Qobuz, t, AudioFileFormat.FLAC)
        }
        val youtube = StubSource(AudioSourceId.YouTubeMusic, requiresNetwork = true, capabilities = caps(false)) { t ->
            playable(AudioSourceId.YouTubeMusic, t, AudioFileFormat.OPUS)
        }
        val resolver = AudioSourceResolver(
            AudioSourceRegistry(listOf(qobuz, youtube)),
            health = AudioSourceHealth(),
            now = { clock },
            losslessBudgetMs = 2_000L
        )

        val resolution = resolver.resolveDetailed(baseTrack, context())

        assertEquals(AudioSourceId.Qobuz, resolution.source?.provider)
        assertFalse(resolution.losslessBudgetExpired)
        // The compressed arm starts with the hunt (see ParallelLosslessArmTest): it is asked once
        // and its answer is discarded because lossless won. No paid source is ever speculated.
        assertEquals(1, youtube.calls)
    }

    @Test
    fun aBudgetFallbackIsRetriedSoonInsteadOfBeingCachedAsFinal() = runBlocking {
        var clock = 1_000L
        var slow = true
        val qobuz = StubSource(AudioSourceId.Qobuz, requiresNetwork = true, capabilities = caps(true)) { t ->
            if (slow) {
                delay(5_000L)
                null
            } else {
                playable(AudioSourceId.Qobuz, t, AudioFileFormat.FLAC)
            }
        }
        val youtube = StubSource(AudioSourceId.YouTubeMusic, requiresNetwork = true, capabilities = caps(false)) { t ->
            playable(AudioSourceId.YouTubeMusic, t, AudioFileFormat.OPUS)
        }
        val resolver = AudioSourceResolver(
            AudioSourceRegistry(listOf(qobuz, youtube)),
            health = AudioSourceHealth(),
            now = { clock },
            losslessBudgetMs = 60L
        )

        val first = resolver.resolveDetailed(baseTrack, context())
        assertEquals(AudioSourceId.YouTubeMusic, first.source?.provider)

        // Inside the short grace window the compressed answer is served from cache: no new work.
        clock += 30_000L
        resolver.resolveDetailed(baseTrack, context())
        assertEquals(1, qobuz.calls)

        // Past it, lossless is asked again — and this time it answers.
        slow = false
        clock += 40_000L
        val third = resolver.resolveDetailed(baseTrack, context())
        assertEquals(AudioSourceId.Qobuz, third.source?.provider)
        assertEquals(2, qobuz.calls)
    }

    @Test
    fun backgroundPrefetchMayWaitOutASlowProvider() = runBlocking {
        var clock = 1_000L
        val qobuz = StubSource(AudioSourceId.Qobuz, requiresNetwork = true, capabilities = caps(true)) { t ->
            // Slower than the start budget, faster than a user would notice in the background.
            delay(200L)
            playable(AudioSourceId.Qobuz, t, AudioFileFormat.FLAC)
        }
        val youtube = StubSource(AudioSourceId.YouTubeMusic, requiresNetwork = true, capabilities = caps(false)) { t ->
            playable(AudioSourceId.YouTubeMusic, t, AudioFileFormat.OPUS)
        }
        val resolver = AudioSourceResolver(
            AudioSourceRegistry(listOf(qobuz, youtube)),
            health = AudioSourceHealth(),
            now = { clock },
            losslessBudgetMs = 50L
        )

        val resolution = resolver.resolveDetailed(
            baseTrack,
            context().copy(allowSlowLossless = true)
        )

        assertEquals(AudioSourceId.Qobuz, resolution.source?.provider)
        assertFalse(resolution.losslessBudgetExpired)
    }

    @Test
    fun localSourcesAreNeverBoundedByTheStartBudget() = runBlocking {
        var clock = 1_000L
        val local = StubSource(AudioSourceId.LocalFiles, requiresNetwork = false, capabilities = caps(true)) { t ->
            // Slower than the network budget on purpose: a local FLAC must still win.
            delay(200L)
            playable(AudioSourceId.LocalFiles, t, AudioFileFormat.FLAC)
        }
        val youtube = StubSource(AudioSourceId.YouTubeMusic, requiresNetwork = true, capabilities = caps(false)) { t ->
            playable(AudioSourceId.YouTubeMusic, t, AudioFileFormat.OPUS)
        }
        val resolver = AudioSourceResolver(
            AudioSourceRegistry(listOf(local, youtube)),
            health = AudioSourceHealth(),
            now = { clock },
            losslessBudgetMs = 50L
        )

        val resolution = resolver.resolveDetailed(
            baseTrack,
            context().copy(
                settings = AudioSourceSettings(
                    order = listOf(AudioSourceId.LocalFiles, AudioSourceId.YouTubeMusic),
                    enabled = setOf(AudioSourceId.LocalFiles, AudioSourceId.YouTubeMusic),
                    quality = PlaybackQualityPreference.Lossless,
                    allowFallback = true,
                    losslessOnlyOnWifi = false,
                    prioritizeFastStart = true
                )
            )
        )

        assertEquals(AudioSourceId.LocalFiles, resolution.source?.provider)
        assertFalse(resolution.losslessBudgetExpired)
    }
}
