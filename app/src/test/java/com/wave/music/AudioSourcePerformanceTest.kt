package com.wave.music

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Test

class AudioSourcePerformanceTest {
    @Test fun cachedSourceResolutionStaysBelowFiftyMilliseconds() = runBlocking {
        val track = Track(
            "ytm:perf",
            "Perf",
            Record("r", "Album", "Artist", "", ArtKey.Night),
            180,
            listOf("Artist")
        )
        val source = object : AudioSource {
            override val id = AudioSourceId.LocalFiles
            override val requiresNetwork = false
            override val capabilities = AudioSourceCapabilities(
                streaming = true, downloadAllowed = true, formats = setOf(AudioFileFormat.FLAC), supportsLossless = true
            )
            override suspend fun resolve(request: AudioSourceRequest): ResolvedAudioSource = ResolvedAudioSource(
                trackId = request.track.id,
                uri = "content://media/external/audio/media/1",
                provider = AudioSourceId.LocalFiles,
                format = AudioFileFormat.FLAC,
                isLocal = true
            )
        }
        val resolver = AudioSourceResolver(AudioSourceRegistry(listOf(source)), now = { 1_000_000L })
        val context = AudioSourceResolveContext(
            settings = AudioSourceSettings(
                order = listOf(AudioSourceId.LocalFiles),
                enabled = setOf(AudioSourceId.LocalFiles),
                quality = PlaybackQualityPreference.Automatic
            ),
            offlineOnly = false,
            onWifi = true,
            youtubeQuality = AudioQuality.High,
            cacheScope = "perf"
        )
        resolver.resolve(track, context)
        val iterations = 2_000
        val started = System.nanoTime()
        repeat(iterations) { resolver.resolve(track, context) }
        val elapsedMs = (System.nanoTime() - started) / 1_000_000.0
        val averageMs = elapsedMs / iterations
        println("audio_source_cache_hit_avg_ms=$averageMs elapsed_ms=$elapsedMs")
        assertTrue("average cached resolution must stay below 50 ms, was $averageMs", averageMs < 50.0)
    }
}
