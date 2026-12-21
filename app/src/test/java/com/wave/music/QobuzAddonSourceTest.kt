package com.wave.music

import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.runBlocking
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
        val qobuz = QobuzAddonAudioSource(http = http)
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

    @Test fun userPrioritySelectsQobuzFirstOrMuzoFirstWithoutWastingTheOther() = runBlocking {
        val qobuzHttp = healthyQobuzHttp()
        val qobuz = QobuzAddonAudioSource(http = qobuzHttp)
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
        assertEquals(0, yt.calls.get())

        // User drags Muzo > Qobuz > YouTube: Muzo wins.
        resolver.invalidate()
        val muzoFirst = resolver.resolve(track, resolveContext(listOf(AudioSourceId.MuzoData, AudioSourceId.Qobuz, AudioSourceId.YouTubeMusic)))
        assertEquals(AudioSourceId.MuzoData, muzoFirst?.provider)
        assertEquals(1, muzo.calls.get())
    }

    @Test fun fallbackWorksBetweenQobuzMuzoAndYouTubeSoPlaybackNeverStops() = runBlocking {
        val failingQobuz = QobuzAddonAudioSource(http = FakeHttp { QobuzHttpResponse(503, "down") })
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
        val healthyQobuz = QobuzAddonAudioSource(http = healthyQobuzHttp())
        val resolver2 = AudioSourceResolver(AudioSourceRegistry(listOf(failingMuzo, healthyQobuz, yt)))
        val r2 = resolver2.resolve(track, resolveContext(listOf(AudioSourceId.MuzoData, AudioSourceId.Qobuz, AudioSourceId.YouTubeMusic)))
        assertEquals(AudioSourceId.Qobuz, r2?.provider)

        // 3) Both Qobuz (network error) and Muzo (unavailable) fail -> falls back to YouTube Music.
        val networkErrQobuz = QobuzAddonAudioSource(http = FakeHttp { throw IOException("timeout") })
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
        val qobuz = QobuzAddonAudioSource(http = http)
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
        val qobuz = QobuzAddonAudioSource(http = dashHttp)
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
}
