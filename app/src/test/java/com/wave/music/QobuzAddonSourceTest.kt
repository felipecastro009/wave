package com.wave.music

import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class QobuzAddonSourceTest {
    private val track = Track(
        id = "${YTM_PREFIX}abc12345678",
        title = "Starboy",
        record = Record("r1", "Starboy", "The Weeknd", "Pop", ArtKey.entries.first()),
        seconds = 230,
        artists = listOf("The Weeknd", "Daft Punk")
    )

    @Before fun resetRegistries() {
        StreamManifestRegistry.clear()
    }

    private class FakeHttp(
        private val handler: (String) -> QobuzHttpResponse
    ) : QobuzAddonHttp {
        val calls = mutableListOf<String>()
        override suspend fun get(url: String): QobuzHttpResponse {
            calls += url
            return handler(url)
        }
    }

    /** Stands in for the ranged header read; tests choose what the "bytes" turn out to be. */
    private class FakeProbe(
        private val result: CatalogProbe = CatalogProbe(
            verdict = CatalogProbeVerdict.Lossless,
            codec = "FLAC",
            durationMs = 230_000L,
            sampleRateHz = 96_000,
            bitDepth = 24
        )
    ) : CatalogStreamProbe {
        var calls = 0
        override suspend fun probe(url: String, expectedDurationMs: Long?): CatalogProbe {
            calls++
            return result
        }
    }

    private class StubSource(
        override val id: AudioSourceId,
        override val requiresNetwork: Boolean = true,
        override val costsCredits: Boolean = false,
        lossless: Boolean = false,
        private val block: suspend (AudioSourceRequest) -> ResolvedAudioSource?
    ) : AudioSource {
        val calls = AtomicInteger()
        override val capabilities = AudioSourceCapabilities(
            streaming = true,
            downloadAllowed = false,
            formats = if (lossless) setOf(AudioFileFormat.FLAC, AudioFileFormat.AAC) else setOf(AudioFileFormat.OPUS),
            supportsLossless = lossless
        )

        override suspend fun resolve(request: AudioSourceRequest): ResolvedAudioSource? {
            calls.incrementAndGet()
            return block(request)
        }
    }

    private fun healthyQobuzHttp(
        streamUrl: String = "https://cdn.qobuz.test/tracks/101.flac",
        manifest: String = """{"id":"qbz","name":"Qobuz","resources":["search","stream"],"settings":[{"key":"quality","default":"hires","options":[{"value":"hires","label":"Hi-Res"},{"value":"lossless","label":"FLAC"},{"value":"high","label":"320kbps"}]}]}""",
        searchJson: String = """{"tracks":[
            {"id":"999","title":"Starboy (Karaoke Version)","artist":"Karaoke Band","album":"Hits","duration":230,"audioQuality":"LOSSLESS","format":"flac"},
            {"id":"100","title":"Starboy","artist":"The Weeknd","album":"Starboy","duration":230,"audioQuality":"HIGH","format":"mp3"},
            {"id":"101","title":"Starboy","artist":"The Weeknd","album":"Starboy","duration":230,"audioQuality":"HI_RES_LOSSLESS","format":"flac"}
        ]}""",
        streamJson: String = """{"url":"$streamUrl","codec":"flac","sampleRate":96000,"bitDepth":24,"bitrate":3200}"""
    ) = FakeHttp { url ->
        when {
            url.endsWith("/manifest.json") -> QobuzHttpResponse(200, manifest)
            "/search?" in url -> QobuzHttpResponse(200, searchJson)
            "/stream/101" in url -> QobuzHttpResponse(200, streamJson)
            "/stream/100" in url -> QobuzHttpResponse(200, """{"url":"https://cdn.qobuz.test/tracks/100.mp3","codec":"mp3","bitrate":320}""")
            else -> QobuzHttpResponse(404, "")
        }
    }

    private fun resolveContext(
        order: List<AudioSourceId>,
        quality: PlaybackQualityPreference = PlaybackQualityPreference.Lossless,
        onWifi: Boolean = true,
        allowFallback: Boolean = true,
        allowPaidNetworkCalls: Boolean = true
    ) = AudioSourceResolveContext(
        settings = AudioSourceSettings(
            order = order,
            enabled = order.toSet(),
            quality = quality,
            losslessOnlyOnWifi = true,
            allowFallback = allowFallback,
            prioritizeFastStart = true
        ),
        offlineOnly = false,
        onWifi = onWifi,
        youtubeQuality = AudioQuality.High,
        cacheScope = "test",
        allowPaidSources = true,
        allowPaidNetworkCalls = allowPaidNetworkCalls,
        allowPaidCredits = true,
        allowPaidLosslessPromotion = true
    )

    @Test fun qobuzPicksBestHiResMatchAndSkipsKaraokeAndPodcasts() = runBlocking {
        val http = healthyQobuzHttp()
        val qobuz = QobuzAddonAudioSource(http = http, streamProbe = FakeProbe())
        val req = AudioSourceRequest(
            track = track,
            qualityPreference = PlaybackQualityPreference.Lossless,
            youtubeQuality = AudioQuality.High,
            allowNetwork = true,
            onWifi = true,
            allowFallback = true,
            losslessOnlyOnWifi = true
        )
        val resolved = qobuz.resolve(req)
        assertNotNull(resolved)
        assertEquals(AudioSourceId.Qobuz, resolved?.provider)
        assertEquals("https://cdn.qobuz.test/tracks/101.flac", resolved?.uri)
        assertEquals(AudioFileFormat.FLAC, resolved?.format)
        assertEquals("FLAC", resolved?.codec)
        assertEquals(96_000, resolved?.sampleRateHz)
        assertEquals(24, resolved?.bitDepth)

        // Podcasts never query Qobuz.
        val podcast = track.copy(isPodcast = true)
        assertNull(qobuz.resolve(req.copy(track = podcast)))
    }

    /** A single-artist label, because the window the engine allows depends on how well it matches. */
    private val exactMetadataTrack = track.copy(seconds = 229, artists = listOf("The Weeknd"))

    private fun searchWithDuration(seconds: Int) = healthyQobuzHttp(
        searchJson = """{"tracks":[
            {"id":"101","title":"Starboy","artist":"The Weeknd","album":"Starboy","duration":$seconds,"audioQuality":"HI_RES_LOSSLESS","format":"flac"}
        ]}"""
    )

    /**
     * The case measured on the device: the source upload is a shorter edit (229s) and the catalogue
     * only carries the album cut (247s). Title and artist are exact, so it is the right recording —
     * a fixed 3s gate rejected it and the app fell back to Opus with the track in the catalog.
     */
    @Test fun aShorterSourceUploadStillResolvesTheCatalogRecording() = runBlocking {
        val qobuz = QobuzAddonAudioSource(http = searchWithDuration(247), streamProbe = FakeProbe())
        val resolved = qobuz.resolve(losslessRequest().copy(track = exactMetadataTrack))
        assertNotNull("an 18s shorter source upload must still resolve", resolved)
        assertEquals("https://cdn.qobuz.test/tracks/101.flac", resolved?.uri)
    }

    /**
     * The other side of the same rule: past 20s the score's duration penalty drops a perfect match
     * under the Exact floor, so the engine itself refuses — there is no second gate doing it.
     */
    @Test fun aRecordingWellOutsideTheWindowIsStillRefused() = runBlocking {
        val qobuz = QobuzAddonAudioSource(http = searchWithDuration(260), streamProbe = FakeProbe())
        val resolved = qobuz.resolve(losslessRequest().copy(track = exactMetadataTrack))
        assertNull("31s of divergence is another cut, not the same recording", resolved)
    }

    /**
     * The window is not a constant: a featured-artist label ("The Weeknd, Daft Punk") against a
     * catalogue entry that names only one of them scores 0.88 of artist similarity, and the same
     * 18s divergence that passes above now falls to High. This is the self-tightening that a fixed
     * tolerance could not express — and the reason not to reintroduce one.
     */
    @Test fun theWindowTightensWhenTheArtistLabelCarriesAFeaturedArtist() = runBlocking {
        val qobuz = QobuzAddonAudioSource(http = searchWithDuration(247), streamProbe = FakeProbe())
        val resolved = qobuz.resolve(losslessRequest().copy(track = track.copy(seconds = 229)))
        assertNull("imperfect artist metadata must not buy the same 18s of slack", resolved)
    }

    /**
     * An add-on whose manifest answers only after the search has gone out. A resolution that asks
     * for the manifest first can never finish against this fake, so the test fails by timeout
     * instead of by a timing assertion.
     */
    private class ManifestGatedHttp(
        private val manifest: String,
        private val searchJson: String,
        private val streamJson: String
    ) : QobuzAddonHttp {
        val events = mutableListOf<String>()
        val calls = mutableListOf<String>()
        private val searchArrived = CompletableDeferred<Unit>()

        override suspend fun get(url: String): QobuzHttpResponse {
            calls += url
            return when {
                url.endsWith("/manifest.json") -> {
                    events += "manifest asked"
                    searchArrived.await()
                    events += "manifest answered"
                    QobuzHttpResponse(200, manifest)
                }
                "/search?" in url -> {
                    events += "search asked"
                    searchArrived.complete(Unit)
                    QobuzHttpResponse(200, searchJson)
                }
                "/stream/101" in url -> QobuzHttpResponse(200, streamJson)
                else -> QobuzHttpResponse(404, "")
            }
        }
    }

    private val gatedManifest =
        """{"id":"qbz","name":"Qobuz","resources":["search","stream"],"settings":[{"key":"quality","default":"hires","options":[{"value":"hires","label":"Hi-Res"},{"value":"lossless","label":"FLAC"},{"value":"high","label":"320kbps"}]}]}"""
    private val gatedSearch =
        """{"tracks":[{"id":"101","title":"Starboy","artist":"The Weeknd","album":"Starboy","duration":230,"audioQuality":"HI_RES_LOSSLESS","format":"flac"}]}"""
    private val gatedStream =
        """{"url":"https://cdn.qobuz.test/tracks/101.flac","codec":"flac","sampleRate":96000,"bitDepth":24}"""

    private fun losslessRequest() = AudioSourceRequest(
        track = track,
        qualityPreference = PlaybackQualityPreference.Lossless,
        youtubeQuality = AudioQuality.High,
        allowNetwork = true,
        onWifi = true,
        allowFallback = true,
        losslessOnlyOnWifi = true
    )

    @Test fun theSearchLeavesWithoutWaitingForTheManifest() = runBlocking {
        // The manifest is a round trip that decides nothing the search needs, so it must not sit in
        // front of it: on the device it was 220-750 ms of the lossless budget spent before the
        // request that actually finds the track had even left.
        val http = ManifestGatedHttp(gatedManifest, gatedSearch, gatedStream)
        val qobuz = QobuzAddonAudioSource(http = http, streamProbe = FakeProbe())

        val resolved = withTimeout(2_000) { qobuz.resolve(losslessRequest()) }

        assertNotNull("the resolution deadlocked waiting for the manifest", resolved)
        assertEquals(AudioSourceId.Qobuz, resolved?.provider)
        val searchAsked = http.events.indexOf("search asked")
        val manifestAnswered = http.events.indexOf("manifest answered")
        assertTrue(
            "the search must leave before the manifest answers: ${http.events}",
            searchAsked >= 0 && manifestAnswered >= 0 && searchAsked < manifestAnswered
        )
    }

    @Test fun theStreamStillAsksForTheQualityTheManifestTaughtIt() = runBlocking {
        // The search may leave without the manifest, but the /stream request must not: the quality
        // the add-on understands comes from its own options list, never from our tier name.
        val http = ManifestGatedHttp(gatedManifest, gatedSearch, gatedStream)
        val qobuz = QobuzAddonAudioSource(http = http, streamProbe = FakeProbe())

        assertNotNull(withTimeout(2_000) { qobuz.resolve(losslessRequest()) })

        val searchUrl = http.calls.first { "/search?" in it }
        val streamUrl = http.calls.first { "/stream/101" in it }
        assertTrue("the search left with the tier, not the manifest: $searchUrl", searchUrl.contains("quality=LOSSLESS"))
        assertTrue("the stream ignored the manifest options: $streamUrl", streamUrl.contains("quality=hires"))
    }

    @Test fun userPrioritySelectsQobuzFirstOrMuzoFirstWithoutWastingTheOther() = runBlocking {
        val qobuzHttp = healthyQobuzHttp()
        val qobuz = QobuzAddonAudioSource(http = qobuzHttp, streamProbe = FakeProbe())
        val muzo = StubSource(AudioSourceId.MuzoData, costsCredits = true, lossless = true) {
            ResolvedAudioSource(track.id, "https://muzo.test/flac", AudioSourceId.MuzoData, AudioFileFormat.FLAC, "audio/flac", "FLAC")
        }
        val yt = StubSource(AudioSourceId.YouTubeMusic, lossless = false) {
            ResolvedAudioSource(track.id, "https://yt.test/opus", AudioSourceId.YouTubeMusic, AudioFileFormat.OPUS, "audio/webm", "OPUS")
        }
        val resolver = AudioSourceResolver(AudioSourceRegistry(listOf(qobuz, muzo, yt)))

        // User chooses Qobuz > Muzo > YouTube: Qobuz wins and Muzo spends zero credits.
        val qobuzFirst = resolver.resolve(track, resolveContext(listOf(AudioSourceId.Qobuz, AudioSourceId.MuzoData, AudioSourceId.YouTubeMusic)))
        assertEquals(AudioSourceId.Qobuz, qobuzFirst?.provider)
        assertEquals(0, muzo.calls.get())
        // The free compressed source is asked once by the speculative arm that runs alongside the
        // lossless hunt; the paid one still spends nothing.
        assertEquals(1, yt.calls.get())

        // User drags Muzo > Qobuz > YouTube: Muzo wins.
        resolver.invalidate()
        val muzoFirst = resolver.resolve(track, resolveContext(listOf(AudioSourceId.MuzoData, AudioSourceId.Qobuz, AudioSourceId.YouTubeMusic)))
        assertEquals(AudioSourceId.MuzoData, muzoFirst?.provider)
        assertEquals(1, muzo.calls.get())
    }

    @Test fun measuredBytesDecideNotTheAddonsClaim() = runBlocking {
        // The addon says FLAC; the ranged read says the bytes are MP3. That is the exact lie behind
        // "a different song played", so the source must refuse instead of trusting the metadata.
        val http = healthyQobuzHttp()
        val lossyProbe = FakeProbe(
            CatalogProbe(CatalogProbeVerdict.Lossy, codec = "MP3", durationMs = 230_000L)
        )
        val qobuz = QobuzAddonAudioSource(http = http, streamProbe = lossyProbe)
        val req = AudioSourceRequest(
            track = track,
            qualityPreference = PlaybackQualityPreference.Lossless,
            youtubeQuality = AudioQuality.High,
            allowNetwork = true,
            onWifi = true,
            allowFallback = true,
            losslessOnlyOnWifi = true
        )
        assertNull(qobuz.resolve(req))
        assertTrue("the probe must have run", lossyProbe.calls > 0)
    }

    @Test fun aDifferentRecordingWithTheSameNameIsRejected() = runBlocking {
        val http = healthyQobuzHttp()
        val mismatch = FakeProbe(
            CatalogProbe(CatalogProbeVerdict.Mismatch, codec = "FLAC", durationMs = 198_000L)
        )
        val qobuz = QobuzAddonAudioSource(http = http, streamProbe = mismatch)
        val req = AudioSourceRequest(
            track = track,
            qualityPreference = PlaybackQualityPreference.Lossless,
            youtubeQuality = AudioQuality.High,
            allowNetwork = true,
            onWifi = true,
            allowFallback = true,
            losslessOnlyOnWifi = true
        )
        assertNull(qobuz.resolve(req))
    }

    @Test fun aCompressedCatalogStreamIsNeverProbedAndNeverPlayed() = runBlocking {
        // A compressed answer has no upside over YouTube, which resolves by id. Reject it without
        // even spending a ranged read.
        val http = FakeHttp { url ->
            when {
                url.endsWith("/manifest.json") -> QobuzHttpResponse(404, "")
                "/search?" in url -> QobuzHttpResponse(
                    200,
                    """{"tracks":[{"id":"101","title":"Starboy","artist":"The Weeknd","duration":230,"audioQuality":"HIGH","format":"mp3"}]}"""
                )
                "/stream/101" in url -> QobuzHttpResponse(
                    200,
                    """{"url":"https://cdn.qobuz.test/tracks/101.mp3","codec":"mp3","bitrate":320}"""
                )
                else -> QobuzHttpResponse(404, "")
            }
        }
        val probe = FakeProbe()
        val qobuz = QobuzAddonAudioSource(http = http, streamProbe = probe)
        val req = AudioSourceRequest(
            track = track,
            qualityPreference = PlaybackQualityPreference.Automatic,
            youtubeQuality = AudioQuality.High,
            allowNetwork = true,
            onWifi = true,
            allowFallback = true,
            losslessOnlyOnWifi = true
        )
        assertNull(qobuz.resolve(req))
        assertEquals(0, probe.calls)
    }

    @Test fun fallbackWorksBetweenQobuzMuzoAndYouTubeSoPlaybackNeverStops() = runBlocking {
        val failingQobuz = QobuzAddonAudioSource(http = FakeHttp { QobuzHttpResponse(503, "down") }, streamProbe = FakeProbe())
        val healthyMuzo = StubSource(AudioSourceId.MuzoData, costsCredits = true, lossless = true) {
            ResolvedAudioSource(track.id, "https://muzo.test/flac", AudioSourceId.MuzoData, AudioFileFormat.FLAC, "audio/flac", "FLAC")
        }
        val yt = StubSource(AudioSourceId.YouTubeMusic, lossless = false) {
            ResolvedAudioSource(track.id, "https://yt.test/opus", AudioSourceId.YouTubeMusic, AudioFileFormat.OPUS, "audio/webm", "OPUS")
        }

        // 1) Qobuz fails (503) -> falls back to Muzo FLAC.
        val resolver1 = AudioSourceResolver(AudioSourceRegistry(listOf(failingQobuz, healthyMuzo, yt)))
        val r1 = resolver1.resolve(track, resolveContext(listOf(AudioSourceId.Qobuz, AudioSourceId.MuzoData, AudioSourceId.YouTubeMusic)))
        assertEquals(AudioSourceId.MuzoData, r1?.provider)

        // 2) Muzo fails/misses -> falls back to Qobuz FLAC.
        val failingMuzo = StubSource(AudioSourceId.MuzoData, costsCredits = true, lossless = true) { null }
        val healthyQobuz = QobuzAddonAudioSource(http = healthyQobuzHttp(), streamProbe = FakeProbe())
        val resolver2 = AudioSourceResolver(AudioSourceRegistry(listOf(failingMuzo, healthyQobuz, yt)))
        val r2 = resolver2.resolve(track, resolveContext(listOf(AudioSourceId.MuzoData, AudioSourceId.Qobuz, AudioSourceId.YouTubeMusic)))
        assertEquals(AudioSourceId.Qobuz, r2?.provider)

        // 3) Both Qobuz (network error) and Muzo (unavailable) fail -> falls back to YouTube Music.
        val networkErrQobuz = QobuzAddonAudioSource(http = FakeHttp { throw IOException("timeout") }, streamProbe = FakeProbe())
        val resolver3 = AudioSourceResolver(AudioSourceRegistry(listOf(networkErrQobuz, failingMuzo, yt)))
        val r3 = resolver3.resolve(track, resolveContext(listOf(AudioSourceId.Qobuz, AudioSourceId.MuzoData, AudioSourceId.YouTubeMusic)))
        assertEquals(AudioSourceId.YouTubeMusic, r3?.provider)
        assertEquals("https://yt.test/opus", r3?.uri)
    }

    @Test fun midPlaybackFailureOnQobuzRejectsBrokenUrlAndFallsBackToYouTube() = runBlocking {
        val http = FakeHttp { url ->
            when {
                url.endsWith("/manifest.json") -> QobuzHttpResponse(404, "")
                "/search?" in url -> QobuzHttpResponse(
                    200,
                    """{"tracks":[{"id":"101","title":"Starboy","artist":"The Weeknd","duration":230,"audioQuality":"LOSSLESS","format":"flac"}]}"""
                )
                "/stream/101" in url -> QobuzHttpResponse(
                    200,
                    """{"url":"https://cdn.qobuz.test/broken.flac","codec":"flac","sampleRate":44100,"bitDepth":16}"""
                )
                else -> QobuzHttpResponse(404, "")
            }
        }
        val qobuz = QobuzAddonAudioSource(http = http, streamProbe = FakeProbe())
        val yt = StubSource(AudioSourceId.YouTubeMusic, lossless = false) {
            ResolvedAudioSource(track.id, "https://yt.test/opus", AudioSourceId.YouTubeMusic, AudioFileFormat.OPUS, "audio/webm", "OPUS")
        }
        val resolver = AudioSourceResolver(AudioSourceRegistry(listOf(qobuz, yt)))
        val ctx = resolveContext(listOf(AudioSourceId.Qobuz, AudioSourceId.YouTubeMusic))

        val initial = resolver.resolve(track, ctx)
        assertEquals("https://cdn.qobuz.test/broken.flac", initial?.uri)

        // Simulate playback failure on Qobuz stream URL.
        qobuz.rejectUri("https://cdn.qobuz.test/broken.flac")
        resolver.rejectUri("https://cdn.qobuz.test/broken.flac")
        val recovered = resolver.resolve(track, ctx, excludeUri = "https://cdn.qobuz.test/broken.flac")
        assertEquals(AudioSourceId.YouTubeMusic, recovered?.provider)
        assertEquals("https://yt.test/opus", recovered?.uri)
    }

    @Test fun rejectsEncryptedMalformedUrlsRegistersDashManifestAndClassifiesParsingFailuresRecoverable() = runBlocking {
        assertTrue(isMalformedAddonStreamUrl("http://insecure.example/a.flac"))
        assertTrue(isMalformedAddonStreamUrl("https://cdn.example/a/https://cdn.example/a/0.mp4"))
        assertFalse(isMalformedAddonStreamUrl("https://cdn.example/tracks/101.flac?token=abc"))

        val dashHttp = healthyQobuzHttp(
            streamUrl = "https://im.manifest.test/1/dash/101",
            streamJson = """{"url":"https://im.manifest.test/1/dash/101","format":"dash","quality":"Hi-Res FLAC 24-bit 96 kHz"}"""
        )
        val qobuz = QobuzAddonAudioSource(http = dashHttp, streamProbe = FakeProbe())
        val resolved = qobuz.resolve(
            AudioSourceRequest(
                track = track,
                qualityPreference = PlaybackQualityPreference.Lossless,
                youtubeQuality = AudioQuality.High,
                allowNetwork = true,
                onWifi = true,
                allowFallback = true,
                losslessOnlyOnWifi = true
            )
        )
        assertNotNull(resolved)
        assertEquals("application/dash+xml", StreamManifestRegistry.mimeTypeFor("https://im.manifest.test/1/dash/101"))
        assertEquals(PlaybackFailureStage.MediaTransport, playbackFailureStage(3003, http = false, rangeOrEof = false))
    }

    // ---- B.3: a user-supplied addon address -------------------------------------------------

    private fun request(quality: PlaybackQualityPreference) = AudioSourceRequest(
        track = track,
        qualityPreference = quality,
        youtubeQuality = AudioQuality.High,
        allowNetwork = true,
        onWifi = true,
        allowFallback = true,
        losslessOnlyOnWifi = true
    )

    @Test fun theAddonAddressIsReadOnEveryRequest() = runBlocking {
        var host = "https://first.test"
        val http = healthyQobuzHttp()
        val qobuz = QobuzAddonAudioSource(baseUrl = { host }, http = http, streamProbe = FakeProbe())

        assertNotNull(qobuz.resolve(request(PlaybackQualityPreference.Lossless)))
        assertTrue(http.calls.isNotEmpty())
        assertTrue(http.calls.all { it.startsWith("https://first.test/") })

        // A different tier is a cache miss, so the next requests read the current address immediately.
        host = "https://second.test"
        http.calls.clear()
        assertNotNull(qobuz.resolve(request(PlaybackQualityPreference.High)))
        assertTrue(http.calls.isNotEmpty())
        assertTrue(http.calls.all { it.startsWith("https://second.test/") })
    }

    @Test fun cachesAreKeyedByTrackSoAChangedAddressNeedsClearCache() = runBlocking {
        var host = "https://first.test"
        val http = healthyQobuzHttp()
        val qobuz = QobuzAddonAudioSource(baseUrl = { host }, http = http, streamProbe = FakeProbe())
        assertNotNull(qobuz.resolve(request(PlaybackQualityPreference.Lossless)))

        // Nothing is requested from the new addon while the previous one's answers are still cached:
        // this is exactly why the settings change path calls clearCache().
        host = "https://third.test"
        http.calls.clear()
        assertNotNull(qobuz.resolve(request(PlaybackQualityPreference.Lossless)))
        assertTrue(http.calls.isEmpty())

        qobuz.clearCache()
        assertNotNull(qobuz.resolve(request(PlaybackQualityPreference.Lossless)))
        assertTrue(http.calls.isNotEmpty())
        assertTrue(http.calls.all { it.startsWith("https://third.test/") })
    }

    @Test fun anAddonPathSecretIsPreservedInEveryEndpoint() = runBlocking {
        val http = healthyQobuzHttp()
        // Self-hosted addons keep their access secret in the path (confih `/s/<id>`).
        val qobuz = QobuzAddonAudioSource(
            baseUrl = { "https://addon.test/s/s3cr3t/" },
            http = http,
            streamProbe = FakeProbe()
        )
        assertNotNull(qobuz.resolve(request(PlaybackQualityPreference.Lossless)))
        assertTrue(http.calls.isNotEmpty())
        assertTrue(http.calls.all { it.startsWith("https://addon.test/s/s3cr3t/") })
    }
}
