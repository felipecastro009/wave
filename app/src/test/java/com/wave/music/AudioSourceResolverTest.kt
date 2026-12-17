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

class AudioSourceResolverTest {
    private val track = Track(
        id = "ytm:test",
        title = "Teu Toque",
        record = Record("rec:1", "Album", "Artist", "MPB", ArtKey.entries.first()),
        seconds = 210,
        artists = listOf("Artist")
    )

    private fun caps(lossless: Boolean, formats: Set<AudioFileFormat> = setOf(AudioFileFormat.AAC)) =
        AudioSourceCapabilities(
            streaming = true,
            downloadAllowed = true,
            formats = formats,
            supportsLossless = lossless
        )

    private fun result(id: AudioSourceId, uri: String, format: AudioFileFormat? = null, expiresAtMs: Long? = null) =
        ResolvedAudioSource(
            trackId = track.id,
            uri = uri,
            provider = id,
            format = format,
            isLocal = id != AudioSourceId.YouTubeMusic,
            expiresAtMs = expiresAtMs
        )

    private fun context(
        order: List<AudioSourceId> = listOf(AudioSourceId.Downloads, AudioSourceId.LocalFiles, AudioSourceId.YouTubeMusic),
        enabled: Set<AudioSourceId> = order.toSet(),
        quality: PlaybackQualityPreference = PlaybackQualityPreference.Automatic,
        offline: Boolean = false,
        onWifi: Boolean = true,
        allowFallback: Boolean = true,
        losslessOnlyOnWifi: Boolean = true,
        allowPaidSources: Boolean = false,
        allowPaidNetworkCalls: Boolean = allowPaidSources
    ) = AudioSourceResolveContext(
        settings = AudioSourceSettings(
            order = order,
            enabled = enabled,
            quality = quality,
            allowFallback = allowFallback,
            losslessOnlyOnWifi = losslessOnlyOnWifi,
            prioritizeFastStart = true
        ),
        offlineOnly = offline,
        onWifi = onWifi,
        youtubeQuality = AudioQuality.High,
        cacheScope = "test-account|BR|pt-BR",
        allowPaidSources = allowPaidSources,
        allowPaidNetworkCalls = allowPaidNetworkCalls
    )

    private class FakeSource(
        override val id: AudioSourceId,
        override val requiresNetwork: Boolean,
        override val capabilities: AudioSourceCapabilities,
        override val costsCredits: Boolean = false,
        private val block: suspend (AudioSourceRequest, Int) -> ResolvedAudioSource?
    ) : AudioSource {
        var calls = 0
        override suspend fun resolve(request: AudioSourceRequest): ResolvedAudioSource? {
            calls++
            return block(request, calls)
        }
    }

    @Test
    fun followsConfiguredOrderAndSkipsDisabledSources() = runBlocking {
        val downloads = FakeSource(AudioSourceId.Downloads, false, caps(false)) { _, _ -> null }
        val local = FakeSource(AudioSourceId.LocalFiles, false, caps(true)) { _, _ ->
            result(AudioSourceId.LocalFiles, "content://media/external/audio/media/1", AudioFileFormat.FLAC)
        }
        val youtube = FakeSource(AudioSourceId.YouTubeMusic, true, caps(false)) { _, _ ->
            result(AudioSourceId.YouTubeMusic, "https://example.test/audio", AudioFileFormat.AAC)
        }
        val resolver = AudioSourceResolver(AudioSourceRegistry(listOf(downloads, local, youtube)))
        val first = resolver.resolve(track, context())
        assertEquals(AudioSourceId.LocalFiles, first?.provider)
        assertEquals(1, downloads.calls)
        assertEquals(1, local.calls)
        assertEquals(0, youtube.calls)

        val disabled = resolver.resolve(track, context(enabled = setOf(AudioSourceId.YouTubeMusic)))
        assertEquals(AudioSourceId.YouTubeMusic, disabled?.provider)
    }

    @Test
    fun offlineModeNeverCallsNetworkSource() = runBlocking {
        val local = FakeSource(AudioSourceId.LocalFiles, false, caps(true)) { _, _ -> null }
        val youtube = FakeSource(AudioSourceId.YouTubeMusic, true, caps(false)) { _, _ ->
            result(AudioSourceId.YouTubeMusic, "https://example.test/audio")
        }
        val resolver = AudioSourceResolver(AudioSourceRegistry(listOf(local, youtube)))
        val resolved = resolver.resolve(track, context(offline = true))
        assertNull(resolved)
        assertEquals(0, youtube.calls)
        assertEquals(1, local.calls)
    }

    @Test
    fun fallsBackAfterFailureAndAppliesHealthCooldown() = runBlocking {
        var now = 1_000_000L
        val failing = FakeSource(AudioSourceId.Downloads, false, caps(false)) { _, _ -> error("engine unavailable") }
        val local = FakeSource(AudioSourceId.LocalFiles, false, caps(true)) { _, _ ->
            result(AudioSourceId.LocalFiles, "content://media/external/audio/media/2", AudioFileFormat.FLAC)
        }
        val resolver = AudioSourceResolver(AudioSourceRegistry(listOf(failing, local)), now = { now })
        assertEquals(AudioSourceId.LocalFiles, resolver.resolve(track, context())?.provider)
        assertEquals(1, failing.calls)

        resolver.resolve(track, context(quality = PlaybackQualityPreference.High))
        assertEquals(1, failing.calls)
        now += 31_000L
        resolver.resolve(track, context(quality = PlaybackQualityPreference.High, onWifi = false))
        assertEquals(2, failing.calls)
    }

    @Test
    fun cachesPositiveResultAndExpiresLocalMatch() = runBlocking {
        var now = 1_000_000L
        val local = FakeSource(AudioSourceId.LocalFiles, false, caps(true)) { _, _ ->
            result(AudioSourceId.LocalFiles, "content://media/external/audio/media/3", AudioFileFormat.FLAC)
        }
        val resolver = AudioSourceResolver(AudioSourceRegistry(listOf(local)), now = { now })
        val first = resolver.resolve(track, context())
        val second = resolver.resolve(track, context())
        assertNotNull(first)
        assertEquals(first, second)
        assertEquals(1, local.calls)

        now += 31 * 60_000L
        resolver.resolve(track, context())
        assertEquals(2, local.calls)
        val stats = resolver.cacheStats()
        assertTrue(stats.hits >= 1)
        assertTrue(stats.misses >= 2)
    }

    @Test
    fun negativeResultIsCachedBriefly() = runBlocking {
        var now = 1_000_000L
        val local = FakeSource(AudioSourceId.LocalFiles, false, caps(true)) { _, _ -> null }
        val resolver = AudioSourceResolver(AudioSourceRegistry(listOf(local)), now = { now })
        assertNull(resolver.resolve(track, context()))
        assertNull(resolver.resolve(track, context()))
        assertEquals(1, local.calls)
        now += 61_000L
        assertNull(resolver.resolve(track, context()))
        assertEquals(2, local.calls)
    }

    @Test
    fun singleFlightSharesOneResolution() = runBlocking {
        val gate = CompletableDeferred<Unit>()
        val started = CompletableDeferred<Unit>()
        val local = FakeSource(AudioSourceId.LocalFiles, false, caps(true)) { _, _ ->
            started.complete(Unit)
            gate.await()
            result(AudioSourceId.LocalFiles, "content://media/external/audio/media/4", AudioFileFormat.FLAC)
        }
        val resolver = AudioSourceResolver(AudioSourceRegistry(listOf(local)))
        val first = async { resolver.resolve(track, context()) }
        started.await()
        val second = async { resolver.resolve(track, context()) }
        yield()
        assertEquals(1, local.calls)
        gate.complete(Unit)
        assertEquals(first.await(), second.await())
    }

    @Test
    fun losslessFirstPassUsesLaterLosslessBeforeEarlierCompressedAlternative() = runBlocking {
        val downloads = FakeSource(AudioSourceId.Downloads, false, caps(false, setOf(AudioFileFormat.MP4))) { _, _ ->
            result(AudioSourceId.Downloads, "file:///audio/dl.mp4", AudioFileFormat.MP4)
        }
        val local = FakeSource(AudioSourceId.LocalFiles, false, caps(true, setOf(AudioFileFormat.FLAC))) { _, _ ->
            result(AudioSourceId.LocalFiles, "content://media/external/audio/media/5", AudioFileFormat.FLAC)
        }
        val resolver = AudioSourceResolver(AudioSourceRegistry(listOf(downloads, local)))
        val resolved = resolver.resolve(track, context(quality = PlaybackQualityPreference.Lossless, allowFallback = true))
        assertEquals(AudioSourceId.LocalFiles, resolved?.provider)
        assertEquals(0, downloads.calls)
        assertEquals(1, local.calls)
    }

    @Test
    fun strictLosslessSkipsEarlierCompressedAndUsesLaterLossless() = runBlocking {
        val downloads = FakeSource(AudioSourceId.Downloads, false, caps(false, setOf(AudioFileFormat.MP4))) { _, _ ->
            result(AudioSourceId.Downloads, "file:///audio/dl.mp4", AudioFileFormat.MP4)
        }
        val local = FakeSource(AudioSourceId.LocalFiles, false, caps(true, setOf(AudioFileFormat.FLAC))) { _, _ ->
            result(AudioSourceId.LocalFiles, "content://media/external/audio/media/5", AudioFileFormat.FLAC)
        }
        val resolver = AudioSourceResolver(AudioSourceRegistry(listOf(downloads, local)))
        val resolved = resolver.resolve(
            track,
            context(quality = PlaybackQualityPreference.Lossless, allowFallback = false)
        )
        assertEquals(AudioSourceId.LocalFiles, resolved?.provider)
        assertEquals(0, downloads.calls)
        assertEquals(1, local.calls)
    }

    @Test
    fun losslessWithoutFallbackRejectsLossyOnlySource() = runBlocking {
        val youtube = FakeSource(AudioSourceId.YouTubeMusic, true, caps(false)) { _, _ ->
            result(AudioSourceId.YouTubeMusic, "https://example.test/audio")
        }
        val resolver = AudioSourceResolver(AudioSourceRegistry(listOf(youtube)))
        val resolved = resolver.resolve(
            track,
            context(
                order = listOf(AudioSourceId.YouTubeMusic),
                quality = PlaybackQualityPreference.Lossless,
                allowFallback = false
            )
        )
        assertNull(resolved)
        assertEquals(0, youtube.calls)
    }

    @Test
    fun recoveryCanSkipFailedUriWithoutReturningIt() = runBlocking {
        val source = FakeSource(AudioSourceId.YouTubeMusic, true, caps(false)) { _, call ->
            if (call == 1) result(AudioSourceId.YouTubeMusic, "https://example.test/first")
            else result(AudioSourceId.YouTubeMusic, "https://example.test/second")
        }
        val resolver = AudioSourceResolver(AudioSourceRegistry(listOf(source)))
        val ctx = context(order = listOf(AudioSourceId.YouTubeMusic))
        val first = resolver.resolve(track, ctx)
        val recovered = resolver.resolve(track, ctx, excludeUri = first!!.uri)
        assertEquals("https://example.test/second", recovered?.uri)
        assertEquals(2, source.calls)
    }

    @Test
    fun expiredUrlIsNotReused() = runBlocking {
        var now = 1_000_000L
        val youtube = FakeSource(AudioSourceId.YouTubeMusic, true, caps(false)) { _, _ ->
            result(AudioSourceId.YouTubeMusic, "https://example.test/audio", expiresAtMs = now + 5_000L)
        }
        val resolver = AudioSourceResolver(AudioSourceRegistry(listOf(youtube)), now = { now })
        val ctx = context(order = listOf(AudioSourceId.YouTubeMusic))
        assertNotNull(resolver.resolve(track, ctx))
        now += 6_000L
        assertNotNull(resolver.resolve(track, ctx))
        assertEquals(2, youtube.calls)
    }

    @Test
    fun cacheIsLruBounded() {
        val cache = AudioSourceCache(maxEntries = 2)
        val a = result(AudioSourceId.LocalFiles, "content://media/external/audio/media/10")
        val b = result(AudioSourceId.LocalFiles, "content://media/external/audio/media/11")
        val c = result(AudioSourceId.LocalFiles, "content://media/external/audio/media/12")
        val now = 1_000L
        cache.put("a", a, now + 10_000)
        cache.put("b", b, now + 10_000)
        cache.put("c", c, now + 10_000)
        assertTrue(!cache.lookup("a", now).hit)
        assertTrue(cache.lookup("b", now).hit)
        assertTrue(cache.lookup("c", now).hit)
    }

    @Test
    fun qualityVerifierDoesNotClaimHiResWithoutMeasurements() {
        val unknownMeasurements = ResolvedAudioSource(
            trackId = track.id,
            uri = "content://media/external/audio/media/20",
            provider = AudioSourceId.LocalFiles,
            format = AudioFileFormat.FLAC,
            codec = "FLAC",
            isLocal = true
        )
        assertEquals(AudioQualityClass.Lossless, AudioQualityVerifier.classify(unknownMeasurements))

        val hiRes = unknownMeasurements.copy(sampleRateHz = 96_000, bitDepth = 24)
        assertEquals(AudioQualityClass.HiRes, AudioQualityVerifier.classify(hiRes))
        assertTrue(AudioQualityVerifier.acceptable(unknownMeasurements, PlaybackQualityPreference.Lossless, allowFallback = false))
        assertTrue(!AudioQualityVerifier.acceptable(
            unknownMeasurements.copy(format = AudioFileFormat.MP3, codec = "MP3"),
            PlaybackQualityPreference.Lossless,
            allowFallback = false
        ))
    }

    @Test
    fun paidSourceIsNeverCalledWhenPrefetchDisallowsCredits() = runBlocking {
        var calls = 0
        val paid = object : AudioSource {
            override val id = AudioSourceId.MuzoData
            override val requiresNetwork = true
            override val costsCredits = true
            override val capabilities = caps(true, setOf(AudioFileFormat.FLAC))
            override suspend fun resolve(request: AudioSourceRequest): ResolvedAudioSource? {
                calls++
                return result(AudioSourceId.MuzoData, "https://cdn.example.test/track.flac", AudioFileFormat.FLAC)
            }
        }
        val resolver = AudioSourceResolver(AudioSourceRegistry(listOf(paid)))
        val context = context(
            order = listOf(AudioSourceId.MuzoData),
            quality = PlaybackQualityPreference.Lossless,
            allowFallback = true
        ).copy(allowPaidSources = false)
        assertNull(resolver.resolve(track, context))
        assertEquals(0, calls)
        val allowed = resolver.resolve(track, context.copy(allowPaidSources = true, allowPaidNetworkCalls = true))
        assertNotNull(allowed)
        assertEquals(1, calls)
    }

    @Test
    fun losslessOnMobileStillUsesCompressedFallbackWhenAllowed() = runBlocking {
        val youtube = FakeSource(AudioSourceId.YouTubeMusic, true, caps(false)) { _, _ ->
            result(AudioSourceId.YouTubeMusic, "https://example.test/audio", AudioFileFormat.AAC)
        }
        val resolver = AudioSourceResolver(AudioSourceRegistry(listOf(youtube)))
        val context = context(
            order = listOf(AudioSourceId.YouTubeMusic),
            quality = PlaybackQualityPreference.Lossless,
            onWifi = false,
            allowFallback = true
        )
        assertEquals(AudioSourceId.YouTubeMusic, resolver.resolve(track, context)?.provider)
        assertEquals(1, youtube.calls)
    }

    @Test
    fun losslessOnMobileWithFallbackDisabledDoesNotRequestCompressedSource() = runBlocking {
        val youtube = FakeSource(AudioSourceId.YouTubeMusic, true, caps(false)) { _, _ ->
            result(AudioSourceId.YouTubeMusic, "https://example.test/audio", AudioFileFormat.AAC)
        }
        val resolver = AudioSourceResolver(AudioSourceRegistry(listOf(youtube)))
        val context = context(
            order = listOf(AudioSourceId.YouTubeMusic),
            quality = PlaybackQualityPreference.Lossless,
            onWifi = false,
            allowFallback = false
        )
        assertNull(resolver.resolve(track, context))
        assertEquals(0, youtube.calls)
    }

    @Test
    fun losslessMobileRestrictionDoesNotCreateNewPaidCompressedLookup() = runBlocking {
        var sawRequest = false
        val muzo = FakeSource(AudioSourceId.MuzoData, true, caps(true), costsCredits = true) { _, _ ->
            sawRequest = true
            result(AudioSourceId.MuzoData, "https://cdn.example.test/a", AudioFileFormat.AAC)
        }
        val youtube = FakeSource(AudioSourceId.YouTubeMusic, true, caps(false)) { _, _ ->
            result(AudioSourceId.YouTubeMusic, "https://example.test/a", AudioFileFormat.AAC)
        }
        val resolver = AudioSourceResolver(AudioSourceRegistry(listOf(muzo, youtube)))
        val context = context(
            order = listOf(AudioSourceId.MuzoData, AudioSourceId.YouTubeMusic),
            quality = PlaybackQualityPreference.Lossless,
            onWifi = false,
            allowFallback = true,
            allowPaidSources = true
        )
        val resolved = resolver.resolve(track, context)
        assertTrue(!sawRequest)
        assertEquals(AudioSourceId.YouTubeMusic, resolved?.provider)
        assertEquals(AudioFileFormat.AAC, resolved?.format)
        assertEquals(0, muzo.calls)
        assertEquals(1, youtube.calls)
    }

    @Test
    fun losslessFallbackPrefersEarlierFreeSourceBeforeLowerPaidSource() = runBlocking {
        val youtube = FakeSource(AudioSourceId.YouTubeMusic, true, caps(false)) { _, _ ->
            result(AudioSourceId.YouTubeMusic, "https://example.test/a", AudioFileFormat.AAC)
        }
        val muzo = FakeSource(AudioSourceId.MuzoData, true, caps(true), costsCredits = true) { _, _ ->
            result(AudioSourceId.MuzoData, "https://cdn.example.test/a.flac", AudioFileFormat.FLAC)
        }
        val resolver = AudioSourceResolver(AudioSourceRegistry(listOf(youtube, muzo)))
        val context = context(
            order = listOf(AudioSourceId.YouTubeMusic, AudioSourceId.MuzoData),
            quality = PlaybackQualityPreference.Lossless,
            allowFallback = true,
            allowPaidSources = true
        )
        assertEquals(AudioSourceId.YouTubeMusic, resolver.resolve(track, context)?.provider)
        assertEquals(1, youtube.calls)
        assertEquals(0, muzo.calls)
    }

    @Test
    fun highKeepsManualOrderAndDoesNotPromoteLowerPaidLosslessSource() = runBlocking {
        val youtube = FakeSource(AudioSourceId.YouTubeMusic, true, caps(false)) { _, _ ->
            result(AudioSourceId.YouTubeMusic, "https://example.test/a", AudioFileFormat.AAC)
        }
        val muzo = FakeSource(AudioSourceId.MuzoData, true, caps(true), costsCredits = true) { _, _ ->
            result(AudioSourceId.MuzoData, "https://cdn.example.test/a.flac", AudioFileFormat.FLAC)
        }
        val resolver = AudioSourceResolver(AudioSourceRegistry(listOf(youtube, muzo)))
        val context = context(
            order = listOf(AudioSourceId.YouTubeMusic, AudioSourceId.MuzoData),
            quality = PlaybackQualityPreference.High,
            allowPaidSources = true
        )
        assertEquals(AudioSourceId.YouTubeMusic, resolver.resolve(track, context)?.provider)
        assertEquals(0, muzo.calls)
    }

    @Test
    fun strictLosslessSkipsFreeCompressedAndUsesEligiblePaidLosslessInManualOrder() = runBlocking {
        val youtube = FakeSource(AudioSourceId.YouTubeMusic, true, caps(false)) { _, _ ->
            result(AudioSourceId.YouTubeMusic, "https://example.test/a", AudioFileFormat.AAC)
        }
        val muzo = FakeSource(AudioSourceId.MuzoData, true, caps(true), costsCredits = true) { _, _ ->
            result(AudioSourceId.MuzoData, "https://cdn.example.test/a.flac", AudioFileFormat.FLAC)
        }
        val resolver = AudioSourceResolver(AudioSourceRegistry(listOf(youtube, muzo)))
        val context = context(
            order = listOf(AudioSourceId.YouTubeMusic, AudioSourceId.MuzoData),
            quality = PlaybackQualityPreference.Lossless,
            allowFallback = false,
            allowPaidSources = true
        )
        assertEquals(AudioSourceId.MuzoData, resolver.resolve(track, context)?.provider)
        assertEquals(0, youtube.calls)
        assertEquals(1, muzo.calls)
    }

    @Test
    fun recoveryAndPrefetchPassNoPaidNetworkCallFlagToSources() = runBlocking {
        var seenFlag: Boolean? = null
        val paid = FakeSource(AudioSourceId.MuzoData, true, caps(true), costsCredits = true) { request, _ ->
            seenFlag = request.allowPaidNetworkCall
            if (request.allowPaidNetworkCall) result(AudioSourceId.MuzoData, "https://cdn.example.test/a.flac", AudioFileFormat.FLAC) else null
        }
        val resolver = AudioSourceResolver(AudioSourceRegistry(listOf(paid)))
        val context = context(
            order = listOf(AudioSourceId.MuzoData),
            quality = PlaybackQualityPreference.High,
            allowPaidSources = true,
            allowPaidNetworkCalls = false
        )
        assertNull(resolver.resolve(track, context))
        assertEquals(false, seenFlag)
        assertEquals(1, paid.calls)
    }

    @Test
    fun localLosslessRemainsEligibleOnMobileWithoutNetwork() = runBlocking {
        val local = FakeSource(AudioSourceId.LocalFiles, false, caps(true)) { _, _ ->
            result(AudioSourceId.LocalFiles, "content://media/external/audio/media/99", AudioFileFormat.FLAC)
        }
        val resolver = AudioSourceResolver(AudioSourceRegistry(listOf(local)))
        val context = context(
            order = listOf(AudioSourceId.LocalFiles),
            quality = PlaybackQualityPreference.Lossless,
            onWifi = false,
            allowFallback = false
        )
        assertEquals(AudioSourceId.LocalFiles, resolver.resolve(track, context)?.provider)
    }

    @Test
    fun fastStartDoesNotPromotePaidMuzoAboveEarlierYoutube() = runBlocking {
        val youtube = FakeSource(AudioSourceId.YouTubeMusic, true, caps(false)) { _, _ ->
            result(AudioSourceId.YouTubeMusic, "https://example.test/audio", AudioFileFormat.AAC)
        }
        val muzo = FakeSource(AudioSourceId.MuzoData, true, caps(true), costsCredits = true) { _, _ ->
            result(AudioSourceId.MuzoData, "https://cdn.example.test/a.flac", AudioFileFormat.FLAC)
        }
        val resolver = AudioSourceResolver(AudioSourceRegistry(listOf(muzo, youtube)))
        val context = context(
            order = listOf(AudioSourceId.YouTubeMusic, AudioSourceId.MuzoData),
            quality = PlaybackQualityPreference.Automatic,
            allowFallback = true,
            allowPaidSources = true
        )
        // Fast start may move local sources forward, but among network sources the user's
        // configured order is preserved; it must not promote paid Muzo over YouTube.
        assertEquals(AudioSourceId.YouTubeMusic, resolver.resolve(track, context)?.provider)
        assertEquals(0, muzo.calls)
    }

    @Test
    fun fastStartStillMovesFreeLocalSourceAheadOfNetworkSources() = runBlocking {
        val youtube = FakeSource(AudioSourceId.YouTubeMusic, true, caps(false)) { _, _ ->
            result(AudioSourceId.YouTubeMusic, "https://example.test/audio", AudioFileFormat.AAC)
        }
        val local = FakeSource(AudioSourceId.LocalFiles, false, caps(true)) { _, _ ->
            result(AudioSourceId.LocalFiles, "content://media/external/audio/media/7", AudioFileFormat.FLAC)
        }
        val resolver = AudioSourceResolver(AudioSourceRegistry(listOf(youtube, local)))
        val context = context(
            order = listOf(AudioSourceId.YouTubeMusic, AudioSourceId.LocalFiles),
            quality = PlaybackQualityPreference.Automatic,
            allowFallback = true
        )
        assertEquals(AudioSourceId.LocalFiles, resolver.resolve(track, context)?.provider)
    }

    @Test
    fun cacheScopeChangeInvalidatesCachedPaidResolution() = runBlocking {
        var allow = true
        val paid = FakeSource(AudioSourceId.MuzoData, true, caps(true), costsCredits = true) { _, _ ->
            if (allow) result(AudioSourceId.MuzoData, "https://cdn.example.test/a.flac", AudioFileFormat.FLAC) else null
        }
        val resolver = AudioSourceResolver(AudioSourceRegistry(listOf(paid)))
        val allowed = context(
            order = listOf(AudioSourceId.MuzoData),
            quality = PlaybackQualityPreference.High,
            allowPaidSources = true
        )
        assertNotNull(resolver.resolve(track, allowed))
        assertEquals(1, paid.calls)
        // Consent/credential generation changes the cache scope; a URL resolved under old
        // permission must not be returned after revocation.
        allow = false
        val revoked = allowed.copy(cacheScope = "test-account|BR|pt-BR|muzo:110:1")
        assertNull(resolver.resolve(track, revoked))
        assertEquals(2, paid.calls)
    }

    @Test
    fun concurrentEquivalentPaidResolutionsShareOnePaidCall() = runBlocking {
        val gate = CompletableDeferred<Unit>()
        val started = CompletableDeferred<Unit>()
        val paid = FakeSource(AudioSourceId.MuzoData, true, caps(true), costsCredits = true) { _, _ ->
            started.complete(Unit)
            gate.await()
            result(AudioSourceId.MuzoData, "https://cdn.example.test/a.flac", AudioFileFormat.FLAC)
        }
        val resolver = AudioSourceResolver(AudioSourceRegistry(listOf(paid)))
        val ctx = context(
            order = listOf(AudioSourceId.MuzoData),
            quality = PlaybackQualityPreference.High,
            allowPaidSources = true
        )
        val first = async { resolver.resolve(track, ctx) }
        started.await()
        val second = async { resolver.resolve(track, ctx) }
        yield()
        assertEquals(1, paid.calls)
        gate.complete(Unit)
        assertEquals(first.await(), second.await())
        assertEquals(1, paid.calls)
    }

    @Test
    fun rejectedUriIsSkippedByBothCachedAndPrefetchedResolution() = runBlocking {
        var calls = 0
        val source = FakeSource(AudioSourceId.YouTubeMusic, true, caps(false)) { _, _ ->
            calls++
            result(AudioSourceId.YouTubeMusic, "https://example.test/url-$calls")
        }
        val resolver = AudioSourceResolver(AudioSourceRegistry(listOf(source)))
        val first = resolver.resolve(track, context())
        assertEquals("https://example.test/url-1", first?.uri)
        resolver.rejectUri(first!!.uri)
        val second = resolver.resolve(track, context())
        assertEquals("https://example.test/url-2", second?.uri)
        assertEquals(2, calls)

        // A prefetched seed carrying the rejected URL is also refused.
        val rejectedSeed = result(AudioSourceId.YouTubeMusic, "https://example.test/url-2")
        resolver.rejectUri(rejectedSeed.uri)
        val third = resolver.resolve(track, context(), prefetched = rejectedSeed)
        assertEquals("https://example.test/url-3", third?.uri)
        assertEquals(3, calls)
    }

    @Test
    fun failedRecoveryProbeDoesNotPoisonTheNormalResolutionCache() = runBlocking {
        var calls = 0
        val source = FakeSource(AudioSourceId.YouTubeMusic, true, caps(false)) { request, _ ->
            calls++
            if (request.excludeUri != null) null
            else result(AudioSourceId.YouTubeMusic, "https://example.test/healthy")
        }
        val resolver = AudioSourceResolver(AudioSourceRegistry(listOf(source)))
        assertNull(resolver.resolve(track, context(), excludeUri = "https://example.test/rejected"))
        val normal = resolver.resolve(track, context())
        assertEquals("https://example.test/healthy", normal?.uri)
        assertEquals(2, calls)
    }

    @Test
    fun recoveryContextNeverSetsThePaidNetworkFlag() = runBlocking {
        val paid = FakeSource(
            AudioSourceId.MuzoData,
            true,
            caps(true, setOf(AudioFileFormat.FLAC)),
            costsCredits = true
        ) { request, _ ->
            assertTrue("recovery must not allow paid network calls", !request.allowPaidNetworkCall)
            null
        }
        val resolver = AudioSourceResolver(AudioSourceRegistry(listOf(paid)))
        assertNull(resolver.resolve(
            track,
            context(
                order = listOf(AudioSourceId.MuzoData),
                enabled = setOf(AudioSourceId.MuzoData),
                quality = PlaybackQualityPreference.High,
                allowPaidSources = true,
                allowPaidNetworkCalls = false
            )
        ))
        assertEquals(1, paid.calls)
    }
}
