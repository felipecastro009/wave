package com.wave.music

import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * In Lossless mode the compressed answer must not wait for the lossless hunt to fail: the hunt
 * costs its full budget and the compressed source its own resolve time, and the two used to run one
 * after the other (the measured 5.5s band on a real device).
 */
class ParallelLosslessArmTest {
    private val track = Track(
        id = "${YTM_PREFIX}parallel1",
        title = "Starboy",
        record = Record("r1", "Starboy", "The Weeknd", "Pop", ArtKey.entries.first()),
        seconds = 230,
        artists = listOf("The Weeknd")
    )

    private class StubSource(
        override val id: AudioSourceId,
        override val requiresNetwork: Boolean,
        override val capabilities: AudioSourceCapabilities,
        private val costs: Boolean = false,
        private val delayMs: Long = 0L,
        private val failure: Exception? = null,
        private val format: AudioFileFormat = AudioFileFormat.OPUS,
        private val local: Boolean = false
    ) : AudioSource {
        @Volatile var calls = 0
        override val costsCredits: Boolean get() = costs

        override suspend fun resolve(request: AudioSourceRequest): ResolvedAudioSource? {
            calls++
            if (delayMs > 0L) delay(delayMs)
            failure?.let { throw it }
            return ResolvedAudioSource(
                trackId = request.track.id,
                // A local source hands back a file, which is what the real DownloadsAudioSource
                // does: an https URI with isLocal = false is a shape the ladder rightly distrusts.
                uri = if (local) "file:///data/test/${id.key}" else "https://cdn.test/${id.key}/${request.track.id}",
                provider = id,
                isLocal = local,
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

    private fun context(order: List<AudioSourceId> = listOf(AudioSourceId.Qobuz, AudioSourceId.YouTubeMusic)) =
        AudioSourceResolveContext(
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
            allowPaidSources = true,
            allowPaidCredits = true
        )

    /**
     * A file on the device is the answer. Before this, local sources only went first in Automatic
     * quality with fast start on, so a person listening in Lossless mode waited for a network hunt
     * to fail before the file they already had started playing.
     */
    @Test
    fun aDownloadedTrackIsAnsweredByTheFileBeforeTheNetworkIsAsked() = runBlocking {
        val local = StubSource(AudioSourceId.Downloads, false, caps(true), format = AudioFileFormat.FLAC, local = true)
        val qobuz = StubSource(AudioSourceId.Qobuz, true, caps(true), format = AudioFileFormat.FLAC)
        val resolver = AudioSourceResolver(
            AudioSourceRegistry(listOf(qobuz, local)),
            now = { 1_000L },
            losslessBudgetMs = 2_800L,
            fallbackBudgetMs = 5_000L
        )
        val ordered = context(order = listOf(AudioSourceId.Qobuz, AudioSourceId.Downloads))

        val started = System.nanoTime()
        val resolution = resolver.resolveDetailed(track, ordered.copy(isDownloaded = true))
        val elapsedMs = (System.nanoTime() - started) / 1_000_000L

        assertEquals(AudioSourceId.Downloads, resolution.source?.provider)
        assertEquals("no network source may be asked for a track that is already here", 0, qobuz.calls)
        assertTrue("a local answer must be immediate, waited ${elapsedMs}ms", elapsedMs < 300L)
    }

    @Test
    fun aTrackWithoutAFileStillFollowsTheConfiguredOrder() = runBlocking {
        val local = StubSource(AudioSourceId.Downloads, false, caps(true), format = AudioFileFormat.FLAC)
        val qobuz = StubSource(AudioSourceId.Qobuz, true, caps(true), format = AudioFileFormat.FLAC)
        val resolver = AudioSourceResolver(
            AudioSourceRegistry(listOf(qobuz, local)),
            now = { 1_000L },
            losslessBudgetMs = 2_800L,
            fallbackBudgetMs = 5_000L
        )
        val ordered = context(order = listOf(AudioSourceId.Qobuz, AudioSourceId.Downloads))

        // Nothing on disk: the configured order still decides, so lossless is not skipped.
        val resolution = resolver.resolveDetailed(track, ordered.copy(isDownloaded = false))
        assertEquals(AudioSourceId.Qobuz, resolution.source?.provider)
    }


    @Test
    fun theCompressedArmRunsAlongsideTheLosslessHunt() = runBlocking {
        val qobuz = StubSource(AudioSourceId.Qobuz, true, caps(true), delayMs = 5_000L, format = AudioFileFormat.FLAC)
        val youtube = StubSource(AudioSourceId.YouTubeMusic, true, caps(false), delayMs = 900L)
        val resolver = AudioSourceResolver(
            AudioSourceRegistry(listOf(qobuz, youtube)),
            now = { 1_000L },
            losslessBudgetMs = 300L,
            fallbackBudgetMs = 5_000L
        )

        val started = System.nanoTime()
        val resolution = resolver.resolveDetailed(track, context())
        val elapsedMs = (System.nanoTime() - started) / 1_000_000L

        assertEquals(AudioSourceId.YouTubeMusic, resolution.source?.provider)
        assertTrue("the fallback must be marked as chosen under time pressure", resolution.losslessBudgetExpired)
        assertTrue(
            "resolve waited ${elapsedMs}ms: the compressed arm must start with the hunt, not after it",
            elapsedMs < 1_100L
        )
    }

    @Test
    fun aLosslessAnswerAbandonsTheCompressedArm() = runBlocking {
        val qobuz = StubSource(AudioSourceId.Qobuz, true, caps(true), format = AudioFileFormat.FLAC)
        val youtube = StubSource(AudioSourceId.YouTubeMusic, true, caps(false), delayMs = 3_000L)
        val resolver = AudioSourceResolver(
            AudioSourceRegistry(listOf(qobuz, youtube)),
            now = { 1_000L },
            losslessBudgetMs = 1_000L,
            fallbackBudgetMs = 5_000L
        )

        val started = System.nanoTime()
        val resolution = resolver.resolveDetailed(track, context())
        val elapsedMs = (System.nanoTime() - started) / 1_000_000L

        assertEquals(AudioSourceId.Qobuz, resolution.source?.provider)
        assertFalse(resolution.losslessBudgetExpired)
        assertEquals("the arm is started with the hunt, so the source is asked once", 1, youtube.calls)
        assertTrue("lossless must not wait for the abandoned arm, waited ${elapsedMs}ms", elapsedMs < 800L)
    }

    @Test
    fun anAbandonedArmIsNotCountedAsAProviderFailure() = runBlocking {
        val qobuz = StubSource(AudioSourceId.Qobuz, true, caps(true), format = AudioFileFormat.FLAC)
        // The arm fails loudly; nobody consumed it, so it says nothing about the source.
        val youtube = StubSource(
            AudioSourceId.YouTubeMusic, true, caps(false), delayMs = 50L,
            failure = java.io.IOException("speculative arm abandoned")
        )
        val health = AudioSourceHealth()
        val resolver = AudioSourceResolver(
            AudioSourceRegistry(listOf(qobuz, youtube)),
            health = health,
            now = { 1_000L },
            losslessBudgetMs = 1_000L
        )

        val resolution = resolver.resolveDetailed(track, context())

        assertEquals(AudioSourceId.Qobuz, resolution.source?.provider)
        assertTrue("an abandoned arm must not cool the source down", health.isAvailable(AudioSourceId.YouTubeMusic, 1_000L))
    }

    @Test
    fun theSpeculativeArmNeverSpendsCredits() = runBlocking {
        val muzo = StubSource(AudioSourceId.MuzoData, true, caps(false), costs = true)
        val qobuz = StubSource(AudioSourceId.Qobuz, true, caps(true), delayMs = 5_000L, format = AudioFileFormat.FLAC)
        val youtube = StubSource(AudioSourceId.YouTubeMusic, true, caps(false))
        val resolver = AudioSourceResolver(
            AudioSourceRegistry(listOf(muzo, qobuz, youtube)),
            now = { 1_000L },
            losslessBudgetMs = 200L,
            fallbackBudgetMs = 2_000L
        )

        val resolution = resolver.resolveDetailed(
            track,
            context(order = listOf(AudioSourceId.MuzoData, AudioSourceId.Qobuz, AudioSourceId.YouTubeMusic))
        )

        assertEquals(0, muzo.calls)
        assertEquals(AudioSourceId.YouTubeMusic, resolution.source?.provider)
    }

    /**
     * A local source ahead in the order used to suppress the arm entirely ("asking the network in
     * parallel would spend a request on an answer nobody wants"), and then every expired budget paid
     * the whole compressed round trip on top of the ceiling. Measured on the device: the arm never
     * ran, and each timeout cost an extra 0.7-3s.
     */
    @Test
    fun theArmStillRunsWhenALocalSourceSitsAheadInTheOrder() = runBlocking {
        val emptyLocal = object : AudioSource {
            override val id = AudioSourceId.LocalFiles
            override val requiresNetwork = false
            override val costsCredits = false
            override val capabilities = caps(true)
            @Volatile var calls = 0
            override suspend fun resolve(request: AudioSourceRequest): ResolvedAudioSource? {
                calls++
                return null // the library is empty: no local answer to wait for
            }
        }
        val qobuz = StubSource(AudioSourceId.Qobuz, true, caps(true), delayMs = 5_000L, format = AudioFileFormat.FLAC)
        val youtube = StubSource(AudioSourceId.YouTubeMusic, true, caps(false), delayMs = 800L)
        val resolver = AudioSourceResolver(
            AudioSourceRegistry(listOf(emptyLocal, qobuz, youtube)),
            now = { 1_000L },
            losslessBudgetMs = 300L,
            fallbackBudgetMs = 5_000L
        )

        val started = System.nanoTime()
        val resolution = resolver.resolveDetailed(
            track,
            context(order = listOf(AudioSourceId.LocalFiles, AudioSourceId.Qobuz, AudioSourceId.YouTubeMusic))
        )
        val elapsedMs = (System.nanoTime() - started) / 1_000_000L

        assertEquals(1, emptyLocal.calls)
        assertEquals(AudioSourceId.YouTubeMusic, resolution.source?.provider)
        assertEquals("the arm is this exact resolve: it must be asked once, not twice", 1, youtube.calls)
        assertTrue(
            "waited ${elapsedMs}ms: with the arm running from the start the compressed answer should " +
                "already exist when the 300ms budget expires (serial would be ~1100ms)",
            elapsedMs < 1_000L
        )
    }

    /**
     * Airplane mode, offline mode off: the ladder used to ask every network source anyway and pay
     * their failures one by one (measured on the OPPO: 1.4-3.0 s before giving up). With no
     * connection, a network source is not worth asking at all.
     */
    @Test
    fun withNoConnectionNoNetworkSourceIsAsked() = runBlocking {
        val qobuz = StubSource(AudioSourceId.Qobuz, true, caps(true), format = AudioFileFormat.FLAC)
        val youtube = StubSource(AudioSourceId.YouTubeMusic, true, caps(false))
        val resolver = AudioSourceResolver(
            AudioSourceRegistry(listOf(qobuz, youtube)),
            now = { 1_000L },
            losslessBudgetMs = 2_800L,
            fallbackBudgetMs = 5_000L
        )

        val started = System.nanoTime()
        val resolution = resolver.resolveDetailed(
            track,
            context(order = listOf(AudioSourceId.Qobuz, AudioSourceId.YouTubeMusic))
                .copy(networkAvailable = false, offlineOnly = false)
        )
        val elapsedMs = (System.nanoTime() - started) / 1_000_000L

        assertEquals(null, resolution.source)
        assertEquals("no source may be asked when there is nothing to ask", 0, qobuz.calls)
        assertEquals(0, youtube.calls)
        assertEquals(AudioResolutionReason.NoConnection, resolution.issue)
        assertTrue("giving up must be immediate, waited ${elapsedMs}ms", elapsedMs < 300L)
    }

    /** No connection and offline mode off must not be reported as offline mode being on. */
    @Test
    fun offlineModeStillHasItsOwnReason() = runBlocking {
        val qobuz = StubSource(AudioSourceId.Qobuz, true, caps(true), format = AudioFileFormat.FLAC)
        val resolver = AudioSourceResolver(AudioSourceRegistry(listOf(qobuz)), now = { 1_000L })

        // Offline mode on a connected phone: the mode is the reason, not the missing connection.
        val resolution = resolver.resolveDetailed(track, context(order = listOf(AudioSourceId.Qobuz)).copy(offlineOnly = true))

        assertEquals(AudioResolutionReason.Offline, resolution.issue)
        assertEquals(0, qobuz.calls)
    }

    /** The file on the device answers whatever the connection says. */
    @Test
    fun withNoConnectionAFileOnTheDeviceStillAnswers() = runBlocking {
        val local = StubSource(AudioSourceId.Downloads, false, caps(true), format = AudioFileFormat.FLAC, local = true)
        val qobuz = StubSource(AudioSourceId.Qobuz, true, caps(true), format = AudioFileFormat.FLAC)
        val resolver = AudioSourceResolver(AudioSourceRegistry(listOf(qobuz, local)), now = { 1_000L })

        val resolution = resolver.resolveDetailed(
            track,
            context(order = listOf(AudioSourceId.Qobuz, AudioSourceId.Downloads))
                .copy(networkAvailable = false, isDownloaded = true)
        )

        assertEquals(AudioSourceId.Downloads, resolution.source?.provider)
        assertEquals(0, qobuz.calls)
    }

    /**
     * The switch off is the default and the promise: a track that is already here plays from its
     * file, even in Lossless quality, even with a network to ask. A library downloaded in OPUS used
     * to spend the ladder's hunt before playing the file it already had.
     */
    @Test
    fun withDiscoveryOffADownloadedTrackNeverAsksTheNetwork() = runBlocking {
        val local = StubSource(AudioSourceId.Downloads, false, caps(true), local = true)
        val qobuz = StubSource(AudioSourceId.Qobuz, true, caps(true), format = AudioFileFormat.FLAC)
        val resolver = AudioSourceResolver(AudioSourceRegistry(listOf(local, qobuz)), now = { 1_000L })

        val resolution = resolver.resolveDetailed(
            track,
            context(order = listOf(AudioSourceId.Downloads, AudioSourceId.Qobuz))
                .copy(isDownloaded = true, networkAvailable = true)
        )

        assertEquals(AudioSourceId.Downloads, resolution.source?.provider)
        assertEquals("discovery off: the file is the answer, not a first draft", 0, qobuz.calls)
    }

    /** The switch on: the same file no longer ends the question, and lossless is hunted as usual. */
    @Test
    fun withDiscoveryOnADownloadedTrackStillGoesAfterLossless() = runBlocking {
        val local = StubSource(AudioSourceId.Downloads, false, caps(true), local = true)
        val qobuz = StubSource(AudioSourceId.Qobuz, true, caps(true), format = AudioFileFormat.FLAC)
        val resolver = AudioSourceResolver(AudioSourceRegistry(listOf(local, qobuz)), now = { 1_000L })

        val resolution = resolver.resolveDetailed(
            track,
            context(order = listOf(AudioSourceId.Downloads, AudioSourceId.Qobuz)).copy(
                settings = context().settings.copy(discoverLosslessOnDownloads = true),
                isDownloaded = true,
                networkAvailable = true
            )
        )

        assertEquals(AudioSourceId.Qobuz, resolution.source?.provider)
        assertTrue("discovery on must ask the network", qobuz.calls > 0)
    }

    @Test
    fun highQualityNeverStartsASpeculativeArm() = runBlocking {
        // Compressed quality has nothing to hunt for, so the single-pass path stays exactly as it was.
        val qobuz = StubSource(AudioSourceId.Qobuz, true, caps(true), format = AudioFileFormat.FLAC)
        val youtube = StubSource(AudioSourceId.YouTubeMusic, true, caps(false))
        val resolver = AudioSourceResolver(
            AudioSourceRegistry(listOf(qobuz, youtube)),
            now = { 1_000L },
            losslessBudgetMs = 1_000L
        )

        val high = context().copy(
            settings = context().settings.copy(quality = PlaybackQualityPreference.High)
        )
        val resolution = resolver.resolveDetailed(track, high)

        assertEquals(AudioSourceId.Qobuz, resolution.source?.provider)
        assertEquals("High must ask the first source only", 0, youtube.calls)
    }
}
