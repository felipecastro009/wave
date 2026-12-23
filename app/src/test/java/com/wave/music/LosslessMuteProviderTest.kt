package com.wave.music

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A source that never answers must not stretch the start budget.
 *
 * The previous implementation wrapped the attempt in `withTimeoutOrNull`, which only returns after
 * the block has unwound — and a blocking socket read ignores coroutine cancellation. That is why a
 * real device measured 5.6s and 9s starts under a "2 second" budget, and why one start never
 * returned at all.
 */
class LosslessMuteProviderTest {
    private val track = Track(
        id = "${YTM_PREFIX}mute1",
        title = "Starboy",
        record = Record("r1", "Starboy", "The Weeknd", "Pop", ArtKey.entries.first()),
        seconds = 230,
        artists = listOf("The Weeknd")
    )

    /**
     * Deliberately deaf to cancellation: [Thread.sleep] is not a suspension point, so a timed-out
     * coroutine cannot interrupt it. This is what a blocking OkHttp `execute()` looks like to the
     * resolver.
     *
     * The sleep happens on [Dispatchers.IO], not on the caller's dispatcher. The resolver starts
     * every attempt on `Dispatchers.Default`, and an abandoned attempt keeps its thread until the
     * sleep ends; a four-core runner has four of those threads, so three mutes in a row left the
     * pool with nothing to dispatch the *answering* source on and the next test measured starvation
     * rather than the budget. A blocking socket read does not own a Default thread either.
     */
    private class MuteSource(
        override val id: AudioSourceId,
        override val requiresNetwork: Boolean,
        override val capabilities: AudioSourceCapabilities,
        private val muteForMs: Long
    ) : AudioSource {
        @Volatile var calls = 0
        override suspend fun resolve(request: AudioSourceRequest): ResolvedAudioSource? {
            calls++
            withContext(Dispatchers.IO) { Thread.sleep(muteForMs) }
            return null
        }
    }

    private class AnsweringSource(
        override val id: AudioSourceId,
        override val requiresNetwork: Boolean,
        override val capabilities: AudioSourceCapabilities,
        private val format: AudioFileFormat
    ) : AudioSource {
        @Volatile var calls = 0
        override suspend fun resolve(request: AudioSourceRequest): ResolvedAudioSource? {
            calls++
            return ResolvedAudioSource(
                trackId = request.track.id,
                uri = "https://cdn.test/${id.key}/${request.track.id}",
                provider = id,
                format = format,
                codec = if (format == AudioFileFormat.FLAC) "FLAC" else "OPUS"
            )
        }
    }

    private fun caps(lossless: Boolean) = AudioSourceCapabilities(
        streaming = true,
        downloadAllowed = false,
        formats = if (lossless) setOf(AudioFileFormat.FLAC) else setOf(AudioFileFormat.OPUS),
        supportsLossless = lossless
    )

    private fun context(
        order: List<AudioSourceId> = listOf(AudioSourceId.Qobuz, AudioSourceId.YouTubeMusic),
        skipLossless: Boolean = false
    ) = AudioSourceResolveContext(
        settings = AudioSourceSettings(
            order = order,
            enabled = order.toSet(),
            quality = PlaybackQualityPreference.Lossless,
            allowFallback = true,
            losslessOnlyOnWifi = false,
            prioritizeFastStart = true
        ),
        offlineOnly = false,
        onWifi = true,
        youtubeQuality = AudioQuality.High,
        cacheScope = "test-account|BR|pt-BR",
        skipLossless = skipLossless
    )

    @Test
    fun aMuteProviderCannotHoldTheStartPastTheLadderDeadline() = runBlocking {
        val mute = MuteSource(AudioSourceId.Qobuz, true, caps(true), muteForMs = 3_000L)
        val youtube = AnsweringSource(AudioSourceId.YouTubeMusic, true, caps(false), AudioFileFormat.OPUS)
        val resolver = AudioSourceResolver(
            AudioSourceRegistry(listOf(mute, youtube)),
            now = { 1_000L },
            losslessBudgetMs = 120L
        )

        val started = System.nanoTime()
        val resolution = resolver.resolveDetailed(track, context())
        val elapsedMs = (System.nanoTime() - started) / 1_000_000L

        assertTrue(
            "resolution waited ${elapsedMs}ms for a 120ms budget: the budget is a floor, not a ceiling",
            elapsedMs < 1_000L
        )
        assertEquals(AudioSourceId.YouTubeMusic, resolution.source?.provider)
        assertTrue("the fallback must be marked as chosen under time pressure", resolution.losslessBudgetExpired)
    }

    @Test
    fun aMuteSourceInTheFallbackPassIsAlsoBounded() = runBlocking {
        // YouTube Music is skipped by pass 1 (it cannot prove lossless), so it is only ever reached
        // in pass 2 — the pass that used to run with no bound at all.
        val youtube = MuteSource(AudioSourceId.YouTubeMusic, true, caps(false), muteForMs = 3_000L)
        val qobuz = MuteSource(AudioSourceId.Qobuz, true, caps(true), muteForMs = 3_000L)
        val resolver = AudioSourceResolver(
            AudioSourceRegistry(listOf(youtube, qobuz)),
            now = { 1_000L },
            losslessBudgetMs = 100L,
            fallbackBudgetMs = 150L
        )

        val started = System.nanoTime()
        val resolution = resolver.resolveDetailed(track, context(order = listOf(AudioSourceId.YouTubeMusic, AudioSourceId.Qobuz)))
        val elapsedMs = (System.nanoTime() - started) / 1_000_000L

        assertEquals(null, resolution.source)
        assertTrue(
            "pass 2 waited ${elapsedMs}ms with a 250ms total budget: an unbudgeted pass can freeze the player",
            elapsedMs < 1_500L
        )
    }

    @Test
    fun aStalledStartSkipsTheLosslessHuntOnTheNextResolve() = runBlocking {
        val mute = MuteSource(AudioSourceId.Qobuz, true, caps(true), muteForMs = 3_000L)
        val youtube = AnsweringSource(AudioSourceId.YouTubeMusic, true, caps(false), AudioFileFormat.OPUS)
        val resolver = AudioSourceResolver(
            AudioSourceRegistry(listOf(mute, youtube)),
            now = { 1_000L },
            // Enough for a full lossless hunt; the point is that it must not be spent again.
            losslessBudgetMs = 5_000L,
            // Generous for a source that answers without suspending: the bound below is about which
            // ladder ran, so the compressed pass must never be the thing that times out. At 150ms a
            // loaded runner could lose the answering source to dispatch delay, which measured the
            // machine instead of the bypass.
            compressedBudgetMs = 800L
        )

        val started = System.nanoTime()
        val resolution = resolver.resolveDetailed(track, context(skipLossless = true))
        val elapsedMs = (System.nanoTime() - started) / 1_000_000L

        assertEquals(AudioSourceId.YouTubeMusic, resolution.source?.provider)
        assertTrue(
            "a resolution that skips the lossless hunt waited ${elapsedMs}ms: one compressed budget " +
                "is bounded by the bypass, while the muted lossless pass alone costs the 5s budget",
            elapsedMs < 2_000L
        )
    }

    @Test
    fun aBypassOfTheLosslessHuntStillExplainsTheCompressedAnswer() = runBlocking {
        // The bypass fires precisely when the start already went wrong, so it is the one path that
        // must not be silent: the source still reports the Lossless the user asked for while the
        // bytes are OPUS, and before this the Audio Info dialog showed no reason at all.
        val qobuz = MuteSource(AudioSourceId.Qobuz, true, caps(true), muteForMs = 0L)
        val youtube = AnsweringSource(AudioSourceId.YouTubeMusic, true, caps(false), AudioFileFormat.OPUS)
        val resolver = AudioSourceResolver(AudioSourceRegistry(listOf(qobuz, youtube)), now = { 1_000L })

        val resolution = resolver.resolveDetailed(track, context(skipLossless = true))

        assertEquals(AudioSourceId.YouTubeMusic, resolution.source?.provider)
        assertEquals(PlaybackQualityPreference.Lossless, resolution.source?.qualityPreference)
        assertEquals(
            "the compressed answer must say why lossless was not used",
            AudioResolutionReason.ProviderError,
            resolution.source?.fallbackReason
        )
    }

    @Test
    fun aBypassThatStillLandsLosslessDoesNotClaimAFailure() = runBlocking {
        // The compressed ladder still asks the sources for the preferred quality, so a healthy
        // provider can answer lossless even on the bypass. Nothing went wrong there, so no reason.
        val qobuz = AnsweringSource(AudioSourceId.Qobuz, true, caps(true), AudioFileFormat.FLAC)
        val youtube = AnsweringSource(AudioSourceId.YouTubeMusic, true, caps(false), AudioFileFormat.OPUS)
        val resolver = AudioSourceResolver(AudioSourceRegistry(listOf(qobuz, youtube)), now = { 1_000L })

        val resolution = resolver.resolveDetailed(track, context(skipLossless = true))

        assertEquals(AudioSourceId.Qobuz, resolution.source?.provider)
        assertEquals(null, resolution.source?.fallbackReason)
    }
}
