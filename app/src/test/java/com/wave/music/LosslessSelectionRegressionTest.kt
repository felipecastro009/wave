package com.wave.music

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LosslessSelectionRegressionTest {
    private val track = Track(
        id = "ytm:test",
        title = "Teu Toque",
        record = Record("rec:1", "Album", "Artist", "MPB", ArtKey.entries.first()),
        seconds = 210,
        artists = listOf("Artist")
    )

    private fun caps(lossless: Boolean, formats: Set<AudioFileFormat>) = AudioSourceCapabilities(
        streaming = true,
        downloadAllowed = true,
        formats = formats,
        supportsLossless = lossless
    )

    private fun result(
        id: AudioSourceId,
        uri: String,
        format: AudioFileFormat,
        expiresAtMs: Long? = null
    ) = ResolvedAudioSource(
        trackId = track.id,
        uri = uri,
        provider = id,
        format = format,
        codec = format.label,
        isLocal = !uri.startsWith("https://"),
        expiresAtMs = expiresAtMs
    )

    private fun context(
        order: List<AudioSourceId> = listOf(
            AudioSourceId.Downloads,
            AudioSourceId.LocalFiles,
            AudioSourceId.YouTubeMusic,
            AudioSourceId.MuzoData
        ),
        quality: PlaybackQualityPreference = PlaybackQualityPreference.Lossless,
        offline: Boolean = false,
        onWifi: Boolean = true,
        allowFallback: Boolean = true,
        losslessOnlyOnWifi: Boolean = true,
        allowPaidSources: Boolean = true,
        allowPaidNetworkCalls: Boolean = allowPaidSources,
        allowPaidCredits: Boolean = true,
        allowPaidLosslessPromotion: Boolean = true,
        allowNewPipeFallback: Boolean = false
    ) = AudioSourceResolveContext(
        settings = AudioSourceSettings(
            order = order,
            enabled = order.toSet(),
            quality = quality,
            allowFallback = allowFallback,
            losslessOnlyOnWifi = losslessOnlyOnWifi,
            prioritizeFastStart = true
        ),
        offlineOnly = offline,
        onWifi = onWifi,
        youtubeQuality = AudioQuality.High,
        cacheScope = "account|BR|pt-BR",
        allowPaidSources = allowPaidSources,
        allowPaidNetworkCalls = allowPaidNetworkCalls,
        allowPaidCredits = allowPaidCredits,
        allowPaidLosslessPromotion = allowPaidLosslessPromotion,
        allowNewPipeFallback = allowNewPipeFallback
    )

    private class Fake(
        override val id: AudioSourceId,
        override val requiresNetwork: Boolean,
        override val capabilities: AudioSourceCapabilities,
        override val costsCredits: Boolean = false,
        private val block: suspend (AudioSourceRequest) -> ResolvedAudioSource?
    ) : AudioSource {
        var calls = 0
        override suspend fun resolve(request: AudioSourceRequest): ResolvedAudioSource? {
            calls++
            return block(request)
        }
    }

    private fun youtube(block: suspend (AudioSourceRequest) -> ResolvedAudioSource? = {
        result(AudioSourceId.YouTubeMusic, "https://example.test/opus", AudioFileFormat.OPUS)
    }) = Fake(
        AudioSourceId.YouTubeMusic, true, caps(false, setOf(AudioFileFormat.OPUS, AudioFileFormat.AAC)), block = block
    )

    private fun muzo(block: suspend (AudioSourceRequest) -> ResolvedAudioSource? = {
        result(AudioSourceId.MuzoData, "https://cdn.example.test/flac", AudioFileFormat.FLAC)
    }) = Fake(
        AudioSourceId.MuzoData, true, caps(true, setOf(AudioFileFormat.FLAC, AudioFileFormat.AAC)),
        costsCredits = true, block = block
    )

    private fun empty(id: AudioSourceId, lossless: Boolean = false) = Fake(
        id, id == AudioSourceId.YouTubeMusic || id == AudioSourceId.MuzoData,
        caps(lossless, setOf(AudioFileFormat.AAC))
    ) { null }

    @Test
    fun flacLocalWinsWithoutTouchingNetworkOrPaidSources() = runBlocking {
        val downloads = empty(AudioSourceId.Downloads, lossless = true)
        val local = Fake(AudioSourceId.LocalFiles, false, caps(true, setOf(AudioFileFormat.FLAC))) {
            result(AudioSourceId.LocalFiles, "content://media/external/audio/media/1", AudioFileFormat.FLAC)
        }
        val youtube = youtube()
        val muzo = muzo()
        val resolver = AudioSourceResolver(AudioSourceRegistry(listOf(downloads, local, youtube, muzo)))
        val resolved = resolver.resolve(track, context())
        assertEquals(AudioSourceId.LocalFiles, resolved?.provider)
        assertEquals(AudioFileFormat.FLAC, resolved?.format)
        assertEquals(1, local.calls)
        assertEquals(0, youtube.calls)
        assertEquals(0, muzo.calls)
    }

    @Test
    fun downloadAacIsReservedForSecondPassAndMuzoFlacWins() = runBlocking {
        val downloads = Fake(AudioSourceId.Downloads, false, caps(true, setOf(AudioFileFormat.MP4))) {
            result(AudioSourceId.Downloads, "file:///audio/dl.mp4", AudioFileFormat.MP4)
        }
        val local = empty(AudioSourceId.LocalFiles, lossless = true)
        val youtube = youtube()
        val muzo = muzo()
        val resolver = AudioSourceResolver(AudioSourceRegistry(listOf(downloads, local, youtube, muzo)))
        val resolved = resolver.resolve(track, context())
        assertEquals(AudioSourceId.MuzoData, resolved?.provider)
        assertEquals(AudioFileFormat.FLAC, resolved?.format)
        assertEquals(1, downloads.calls)
        assertEquals(0, youtube.calls)
        assertEquals(1, muzo.calls)
    }

    @Test
    fun downloadFlacIsEligibleEvenThoughDownloadsAreUsuallyCompressed() = runBlocking {
        val downloads = Fake(AudioSourceId.Downloads, false, caps(true, setOf(AudioFileFormat.FLAC))) {
            result(AudioSourceId.Downloads, "file:///audio/audio/dl_flac.flac", AudioFileFormat.FLAC)
        }
        val youtube = youtube()
        val muzo = muzo()
        val resolver = AudioSourceResolver(AudioSourceRegistry(listOf(downloads, youtube, muzo)))
        val resolved = resolver.resolve(track, context())
        assertEquals(AudioSourceId.Downloads, resolved?.provider)
        assertEquals(AudioFileFormat.FLAC, resolved?.format)
        assertEquals(0, youtube.calls)
        assertEquals(0, muzo.calls)
    }

    @Test
    fun youtubeOpusCannotEndLosslessSearchBeforeMuzoFlac() = runBlocking {
        val youtube = youtube()
        val muzo = muzo()
        val resolver = AudioSourceResolver(AudioSourceRegistry(listOf(youtube, muzo)))
        val resolved = resolver.resolve(track, context(order = listOf(AudioSourceId.YouTubeMusic, AudioSourceId.MuzoData)))
        assertEquals(AudioSourceId.MuzoData, resolved?.provider)
        assertEquals(AudioFileFormat.FLAC, resolved?.format)
        // YouTube is asked once by the speculative compressed arm that runs alongside the hunt; its
        // Opus answer still cannot end the lossless search, which is what this test is about.
        assertEquals(1, youtube.calls)
        assertEquals(1, muzo.calls)
    }

    @Test
    fun paidPromotionWithoutContextualConsentNeverQueriesMuzo() = runBlocking {
        val youtube = youtube()
        val muzo = muzo()
        val resolver = AudioSourceResolver(AudioSourceRegistry(listOf(youtube, muzo)))
        val resolved = resolver.resolve(
            track,
            context(
                order = listOf(AudioSourceId.YouTubeMusic, AudioSourceId.MuzoData),
                allowPaidLosslessPromotion = false
            )
        )
        assertEquals(AudioSourceId.YouTubeMusic, resolved?.provider)
        assertEquals(AudioFileFormat.OPUS, resolved?.format)
        assertEquals(1, youtube.calls)
        assertEquals(0, muzo.calls)
        assertEquals(AudioResolutionReason.CreditsNotAuthorized, resolved?.fallbackReason)
    }

    @Test
    fun prefetchedOpusIsProvisionalAndActivePlayPromotesMuzoFlac() = runBlocking {
        val youtube = youtube()
        val muzo = muzo()
        val resolver = AudioSourceResolver(AudioSourceRegistry(listOf(youtube, muzo)))
        val order = listOf(AudioSourceId.YouTubeMusic, AudioSourceId.MuzoData)
        val prefetched = resolver.resolve(
            track,
            context(order = order, allowPaidSources = false, allowPaidNetworkCalls = false)
        )
        assertEquals(AudioSourceId.YouTubeMusic, prefetched?.provider)
        assertEquals(AudioFileFormat.OPUS, prefetched?.format)
        assertEquals(0, muzo.calls)
        assertEquals(1, youtube.calls)

        val active = resolver.resolve(track, context(order = order), prefetched = prefetched)
        assertEquals(AudioSourceId.MuzoData, active?.provider)
        assertEquals(AudioFileFormat.FLAC, active?.format)
        assertEquals(1, muzo.calls)
        assertEquals(1, youtube.calls)
    }

    @Test
    fun muzoAacFallbackReusesPreparedYoutubeWithoutANewFreeLookup() = runBlocking {
        val youtube = youtube()
        val muzo = muzo { result(AudioSourceId.MuzoData, "https://cdn.example.test/aac", AudioFileFormat.AAC) }
        val resolver = AudioSourceResolver(AudioSourceRegistry(listOf(youtube, muzo)))
        val order = listOf(AudioSourceId.YouTubeMusic, AudioSourceId.MuzoData)
        val prefetched = resolver.resolve(
            track,
            context(order = order, allowPaidSources = false, allowPaidNetworkCalls = false)
        )!!
        val active = resolver.resolve(track, context(order = order), prefetched = prefetched)
        assertEquals(AudioSourceId.YouTubeMusic, active?.provider)
        assertEquals(AudioFileFormat.OPUS, active?.format)
        assertEquals(1, muzo.calls)
        assertEquals(1, youtube.calls)
    }

    @Test
    fun prefetchedLosslessDoesNotBypassAnEarlierLosslessSource() = runBlocking {
        val downloads = Fake(AudioSourceId.Downloads, false, caps(true, setOf(AudioFileFormat.FLAC))) {
            result(AudioSourceId.Downloads, "file:///audio/audio/dl_first.flac", AudioFileFormat.FLAC)
        }
        val localSeed = result(AudioSourceId.LocalFiles, "content://media/external/audio/media/2", AudioFileFormat.FLAC)
        val local = Fake(AudioSourceId.LocalFiles, false, caps(true, setOf(AudioFileFormat.FLAC))) { localSeed }
        val resolver = AudioSourceResolver(AudioSourceRegistry(listOf(downloads, local)))
        val resolved = resolver.resolve(
            track,
            context(order = listOf(AudioSourceId.Downloads, AudioSourceId.LocalFiles)),
            prefetched = localSeed
        )
        assertEquals(AudioSourceId.Downloads, resolved?.provider)
        assertEquals(1, downloads.calls)
        assertEquals(0, local.calls)
    }

    @Test
    fun fallbackDisabledNeverPlaysCompressedAndReportsNoLossless() = runBlocking {
        val youtube = youtube()
        val muzo = muzo { result(AudioSourceId.MuzoData, "https://cdn.example.test/aac", AudioFileFormat.AAC) }
        val resolver = AudioSourceResolver(AudioSourceRegistry(listOf(youtube, muzo)))
        val resolution = resolver.resolveDetailed(
            track,
            context(
                order = listOf(AudioSourceId.YouTubeMusic, AudioSourceId.MuzoData),
                allowFallback = false
            )
        )
        assertNull(resolution.source)
        assertEquals(AudioResolutionReason.NoLosslessSource, resolution.issue)
        assertEquals(0, youtube.calls)
        assertEquals(1, muzo.calls)
    }

    @Test
    fun fallbackDisabledWithoutCreditConsentExplainsUnavailableWithoutPaidCall() = runBlocking {
        val youtube = youtube()
        val muzo = muzo()
        val resolver = AudioSourceResolver(AudioSourceRegistry(listOf(youtube, muzo)))
        val resolution = resolver.resolveDetailed(
            track,
            context(
                order = listOf(AudioSourceId.YouTubeMusic, AudioSourceId.MuzoData),
                allowFallback = false,
                allowPaidCredits = false
            )
        )
        assertNull(resolution.source)
        assertEquals(AudioResolutionReason.CreditsNotAuthorized, resolution.issue)
        assertEquals(0, youtube.calls)
        assertEquals(0, muzo.calls)
    }

    @Test
    fun mobileRestrictionUsesYoutubeCompressedWithoutNewPaidCall() = runBlocking {
        val downloads = empty(AudioSourceId.Downloads, lossless = true)
        val local = empty(AudioSourceId.LocalFiles, lossless = true)
        val youtube = youtube()
        val muzo = muzo()
        val resolver = AudioSourceResolver(AudioSourceRegistry(listOf(downloads, local, youtube, muzo)))
        val resolved = resolver.resolve(track, context(onWifi = false, losslessOnlyOnWifi = true))
        assertEquals(AudioSourceId.YouTubeMusic, resolved?.provider)
        assertEquals(AudioFileFormat.OPUS, resolved?.format)
        assertEquals(0, muzo.calls)
        assertEquals(1, youtube.calls)
        assertEquals(AudioResolutionReason.NetworkRestriction, resolved?.fallbackReason)
    }

    @Test
    fun mobileRestrictionStillAllowsLocalFlac() = runBlocking {
        val local = Fake(AudioSourceId.LocalFiles, false, caps(true, setOf(AudioFileFormat.FLAC))) {
            result(AudioSourceId.LocalFiles, "content://media/external/audio/media/3", AudioFileFormat.FLAC)
        }
        val youtube = youtube()
        val muzo = muzo()
        val resolver = AudioSourceResolver(AudioSourceRegistry(listOf(local, youtube, muzo)))
        val resolved = resolver.resolve(track, context(onWifi = false, losslessOnlyOnWifi = true))
        assertEquals(AudioSourceId.LocalFiles, resolved?.provider)
        assertEquals(0, youtube.calls)
        assertEquals(0, muzo.calls)
    }

    @Test
    fun offlineLocalFlacMakesZeroNetworkCalls() = runBlocking {
        val local = Fake(AudioSourceId.LocalFiles, false, caps(true, setOf(AudioFileFormat.FLAC))) {
            result(AudioSourceId.LocalFiles, "content://media/external/audio/media/4", AudioFileFormat.FLAC)
        }
        val youtube = youtube()
        val muzo = muzo()
        val resolver = AudioSourceResolver(AudioSourceRegistry(listOf(local, youtube, muzo)))
        val resolved = resolver.resolve(track, context(offline = true))
        assertEquals(AudioSourceId.LocalFiles, resolved?.provider)
        assertEquals(0, youtube.calls)
        assertEquals(0, muzo.calls)
    }

    @Test
    fun ambiguousPaidTimeoutFallsBackToYoutubeWithoutRetry() = runBlocking {
        val youtube = youtube()
        val muzo = muzo { throw MuzoApiException(MuzoFailureReason.Network) }
        val resolver = AudioSourceResolver(AudioSourceRegistry(listOf(youtube, muzo)))
        val resolved = resolver.resolve(
            track,
            context(order = listOf(AudioSourceId.YouTubeMusic, AudioSourceId.MuzoData))
        )
        assertEquals(AudioSourceId.YouTubeMusic, resolved?.provider)
        assertEquals(1, muzo.calls)
        assertEquals(1, youtube.calls)
        assertEquals(AudioResolutionReason.ProviderError, resolved?.fallbackReason)
    }

    @Test
    fun simultaneousIdenticalLosslessResolutionsShareOnePaidLookup() = runBlocking {
        val gate = CompletableDeferred<Unit>()
        val started = CompletableDeferred<Unit>()
        val youtube = youtube()
        val muzo = muzo {
            started.complete(Unit)
            gate.await()
            result(AudioSourceId.MuzoData, "https://cdn.example.test/flac", AudioFileFormat.FLAC)
        }
        val resolver = AudioSourceResolver(AudioSourceRegistry(listOf(youtube, muzo)))
        val ctx = context(order = listOf(AudioSourceId.YouTubeMusic, AudioSourceId.MuzoData))
        val first = async { resolver.resolve(track, ctx) }
        started.await()
        val second = async { resolver.resolve(track, ctx) }
        yield()
        assertEquals(1, muzo.calls)
        gate.complete(Unit)
        assertEquals(AudioSourceId.MuzoData, first.await()?.provider)
        assertEquals(AudioSourceId.MuzoData, second.await()?.provider)
        assertEquals(1, muzo.calls)
        // One shared resolution, so one speculative compressed request — never two.
        assertEquals(1, youtube.calls)
    }

    @Test
    fun cachedPaidResolutionIsReusedAfterSeekWithoutAnotherPaidCall() = runBlocking {
        val youtube = youtube()
        val muzo = muzo()
        val resolver = AudioSourceResolver(AudioSourceRegistry(listOf(youtube, muzo)))
        val ctx = context(order = listOf(AudioSourceId.YouTubeMusic, AudioSourceId.MuzoData))
        val first = resolver.resolve(track, ctx)
        val second = resolver.resolve(track, ctx)
        assertEquals(AudioSourceId.MuzoData, first?.provider)
        assertEquals(first, second)
        assertEquals(1, muzo.calls)
        // The cached answer is served without resolving again: the speculative arm runs once, when
        // the first resolution happens, and never on a cache hit.
        assertEquals(1, youtube.calls)
    }

    @Test
    fun revocationBetweenPrefetchAndPlayBlocksMuzoAndKeepsPreparedYoutube() = runBlocking {
        val youtube = youtube()
        val muzo = muzo()
        val resolver = AudioSourceResolver(AudioSourceRegistry(listOf(youtube, muzo)))
        val order = listOf(AudioSourceId.YouTubeMusic, AudioSourceId.MuzoData)
        val prefetched = resolver.resolve(
            track,
            context(order = order, allowPaidSources = false, allowPaidNetworkCalls = false)
        )!!
        val active = resolver.resolve(
            track,
            context(order = order, allowPaidCredits = false),
            prefetched = prefetched
        )
        assertEquals(AudioSourceId.YouTubeMusic, active?.provider)
        assertEquals(0, muzo.calls)
        assertEquals(1, youtube.calls)
        assertEquals(AudioResolutionReason.CreditsNotAuthorized, active?.fallbackReason)
    }

    @Test
    fun disabledMuzoIsNotConsulted() = runBlocking {
        val youtube = youtube()
        val muzo = muzo()
        val resolver = AudioSourceResolver(AudioSourceRegistry(listOf(youtube, muzo)))
        val resolved = resolver.resolve(track, context(order = listOf(AudioSourceId.YouTubeMusic)))
        assertEquals(AudioSourceId.YouTubeMusic, resolved?.provider)
        assertEquals(0, muzo.calls)
        assertEquals(1, youtube.calls)
    }

    @Test
    fun wavAndMp4ContainersDoNotClaimLosslessButPcmCodecDoes() {
        val wav = ResolvedAudioSource(
            trackId = track.id,
            uri = "file:///audio/test.wav",
            provider = AudioSourceId.LocalFiles,
            format = AudioFileFormat.WAV,
            codec = "WAV",
            isLocal = true
        )
        assertTrue(AudioQualityVerifier.classify(wav) != AudioQualityClass.Lossless)
        assertTrue(AudioQualityVerifier.classify(wav.copy(codec = "PCM")) == AudioQualityClass.Lossless)

        val mp4 = wav.copy(uri = "file:///audio/test.mp4", format = AudioFileFormat.MP4, codec = "MP4", bitrateKbps = 900)
        assertTrue(AudioQualityVerifier.classify(mp4) != AudioQualityClass.Lossless)
        assertTrue(AudioQualityVerifier.classify(mp4.copy(codec = "FLAC")) == AudioQualityClass.Lossless)
    }

    @Test
    fun automaticAndHighKeepSinglePassOrder() = runBlocking {
        val youtube = youtube()
        val muzo = muzo()
        val resolver = AudioSourceResolver(AudioSourceRegistry(listOf(youtube, muzo)))
        val automatic = resolver.resolve(
            track,
            context(
                order = listOf(AudioSourceId.YouTubeMusic, AudioSourceId.MuzoData),
                quality = PlaybackQualityPreference.Automatic
            )
        )
        assertEquals(AudioSourceId.YouTubeMusic, automatic?.provider)
        assertEquals(0, muzo.calls)
        val high = resolver.resolve(
            track,
            context(
                order = listOf(AudioSourceId.YouTubeMusic, AudioSourceId.MuzoData),
                quality = PlaybackQualityPreference.High
            )
        )
        assertEquals(AudioSourceId.YouTubeMusic, high?.provider)
        assertEquals(0, muzo.calls)
    }
    @Test
    fun negativePrefetchDoesNotBlockAuthorizedActiveResolution() = runBlocking {
        val youtube = youtube { null }
        val muzo = muzo()
        val resolver = AudioSourceResolver(AudioSourceRegistry(listOf(youtube, muzo)))
        val order = listOf(AudioSourceId.YouTubeMusic, AudioSourceId.MuzoData)
        val prefetched = resolver.resolve(
            track,
            context(order = order, allowPaidSources = false, allowPaidNetworkCalls = false)
        )
        assertNull(prefetched)
        assertEquals(0, muzo.calls)
        assertEquals(1, youtube.calls)
        val active = resolver.resolve(track, context(order = order))
        assertEquals(AudioSourceId.MuzoData, active?.provider)
        assertEquals(1, muzo.calls)
        // The active resolution asks the compressed source once more, in parallel with the hunt.
        assertEquals(2, youtube.calls)
    }

    @Test
    fun manualPaidPriorityBeforeLocalIsAllowedOnlyWithCreditConsent() = runBlocking {
        val order = listOf(AudioSourceId.MuzoData, AudioSourceId.LocalFiles)
        val muzo = muzo()
        val local = Fake(AudioSourceId.LocalFiles, false, caps(true, setOf(AudioFileFormat.FLAC))) {
            result(AudioSourceId.LocalFiles, "content://media/external/audio/media/5", AudioFileFormat.FLAC)
        }
        val resolver = AudioSourceResolver(AudioSourceRegistry(listOf(muzo, local)))
        val authorized = resolver.resolve(track, context(order = order))
        assertEquals(AudioSourceId.MuzoData, authorized?.provider)
        assertEquals(1, muzo.calls)
        assertEquals(0, local.calls)

        val muzo2 = muzo()
        val local2 = Fake(AudioSourceId.LocalFiles, false, caps(true, setOf(AudioFileFormat.FLAC))) {
            result(AudioSourceId.LocalFiles, "content://media/external/audio/media/5", AudioFileFormat.FLAC)
        }
        val resolver2 = AudioSourceResolver(AudioSourceRegistry(listOf(muzo2, local2)))
        val blocked = resolver2.resolve(track, context(order = order, allowPaidCredits = false))
        assertEquals(AudioSourceId.LocalFiles, blocked?.provider)
        assertEquals(0, muzo2.calls)
        assertEquals(1, local2.calls)
    }

    @Test
    fun prefetchedOpusRespectsNetworkPolicyChangeBeforePlay() = runBlocking {
        val youtube = youtube()
        val muzo = muzo()
        val resolver = AudioSourceResolver(AudioSourceRegistry(listOf(youtube, muzo)))
        val order = listOf(AudioSourceId.YouTubeMusic, AudioSourceId.MuzoData)
        val prefetched = resolver.resolve(
            track,
            context(order = order, allowPaidSources = false, allowPaidNetworkCalls = false)
        )!!
        val active = resolver.resolve(
            track,
            context(order = order, onWifi = false, losslessOnlyOnWifi = true),
            prefetched = prefetched
        )
        assertEquals(AudioSourceId.YouTubeMusic, active?.provider)
        assertEquals(0, muzo.calls)
        assertEquals(1, youtube.calls)
        assertEquals(AudioResolutionReason.NetworkRestriction, active?.fallbackReason)
    }

    @Test
    fun recoveryResolutionDoesNotFallBackToCompressedInStrictLossless() = runBlocking {
        val youtube = youtube()
        val muzo = muzo { request ->
            if (request.allowPaidNetworkCall) result(
                AudioSourceId.MuzoData,
                "https://cdn.example.test/flac",
                AudioFileFormat.FLAC
            ) else null
        }
        val resolver = AudioSourceResolver(AudioSourceRegistry(listOf(youtube, muzo)))
        val resolved = resolver.resolve(
            track,
            context(
                order = listOf(AudioSourceId.YouTubeMusic, AudioSourceId.MuzoData),
                quality = PlaybackQualityPreference.Lossless,
                allowFallback = false,
                allowPaidSources = true,
                allowPaidNetworkCalls = false,
                allowNewPipeFallback = true
            ),
            excludeUri = "https://cdn.example.test/old"
        )
        assertNull(resolved)
        assertEquals(0, youtube.calls)
        assertEquals(1, muzo.calls)
    }

}
