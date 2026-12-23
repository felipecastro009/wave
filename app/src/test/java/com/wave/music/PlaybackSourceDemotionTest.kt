package com.wave.music

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test

/**
 * What happens when the source that is playing is the source that dies.
 *
 * Users reported that playback got interrupted mid-track and then stopped, and that turning the
 * community addon off made everything work again. The addon was the source that died, but the
 * stop was ours: a stream lost during playback never reached the health map, so both recoveries
 * asked that same source for a fresh URL, spent the budget without asking anyone else, and the
 * track ended in Failed with YouTube Music available the whole time.
 */
class PlaybackSourceDemotionTest {
    private val baseTrack = Track(
        id = "${YTM_PREFIX}demote01",
        title = "Naina",
        record = Record("r1", "Naina", "Diljit Dosanjh", "Pop", ArtKey.entries.first()),
        seconds = 210,
        artists = listOf("Diljit Dosanjh")
    )

    private fun track(n: Int) = baseTrack.copy(id = "${YTM_PREFIX}demote$n")

    private class StubSource(
        override val id: AudioSourceId,
        override val requiresNetwork: Boolean = true,
        override val capabilities: AudioSourceCapabilities,
        private val block: suspend (AudioSourceRequest) -> ResolvedAudioSource?
    ) : AudioSource {
        var calls = 0
        override suspend fun resolve(request: AudioSourceRequest): ResolvedAudioSource? {
            calls++
            return block(request)
        }
    }

    private fun caps(lossless: Boolean) = AudioSourceCapabilities(
        streaming = true,
        downloadAllowed = false,
        formats = if (lossless) setOf(AudioFileFormat.FLAC, AudioFileFormat.AAC) else setOf(AudioFileFormat.OPUS),
        supportsLossless = lossless
    )

    private fun context() = AudioSourceResolveContext(
        settings = AudioSourceSettings(
            order = listOf(AudioSourceId.Qobuz, AudioSourceId.YouTubeMusic),
            enabled = setOf(AudioSourceId.Qobuz, AudioSourceId.YouTubeMusic),
            quality = PlaybackQualityPreference.Automatic,
            allowFallback = true,
            losslessOnlyOnWifi = true,
            prioritizeFastStart = true
        ),
        offlineOnly = false,
        onWifi = true,
        youtubeQuality = AudioQuality.High,
        cacheScope = "test-account|BR|pt-BR",
        allowPaidSources = false,
        allowPaidNetworkCalls = false,
        allowPaidCredits = false
    )

    private fun playable(id: AudioSourceId, track: Track) = ResolvedAudioSource(
        trackId = track.id,
        uri = "https://cdn.test/${id.key}/${track.id}",
        provider = id,
        format = if (id == AudioSourceId.Qobuz) AudioFileFormat.FLAC else AudioFileFormat.OPUS,
        codec = if (id == AudioSourceId.Qobuz) "FLAC" else "OPUS"
    )

    private class Rig(val qobuz: StubSource, val youtube: StubSource, val resolver: AudioSourceResolver)

    private fun rig(clock: () -> Long): Rig {
        val qobuz = StubSource(AudioSourceId.Qobuz, capabilities = caps(true)) { request ->
            playable(AudioSourceId.Qobuz, request.track)
        }
        val youtube = StubSource(AudioSourceId.YouTubeMusic, capabilities = caps(false)) { request ->
            playable(AudioSourceId.YouTubeMusic, request.track)
        }
        val resolver = AudioSourceResolver(
            AudioSourceRegistry(listOf(qobuz, youtube)),
            health = AudioSourceHealth(),
            now = clock
        )
        return Rig(qobuz, youtube, resolver)
    }

    @Test
    fun aSourceThatLostItsStreamIsSkippedForItsCooldownAndThenReturns() = runBlocking {
        var clock = 1_000L
        val rig = rig { clock }

        // The addon served a stream that died mid-track: the source, not only that URL, is suspect.
        rig.resolver.recordPlaybackFailure(AudioSourceId.Qobuz)

        // Recovery re-resolves with the failed URI excluded, exactly as the runtime does.
        val first = rig.resolver.resolve(track(1), context(), excludeUri = "https://cdn.test/qobuz/dead")
        assertEquals("inside the window the answer must come from YouTube", AudioSourceId.YouTubeMusic, first?.provider)
        assertEquals("the addon must not be asked again inside its window", 0, rig.qobuz.calls)

        // The window is the ordinary per-source cooldown, so the addon is not banned for good.
        clock += 30_000L
        val back = rig.resolver.resolve(track(2), context(), excludeUri = "https://cdn.test/qobuz/dead")
        assertEquals("after the cooldown the addon answers again", AudioSourceId.Qobuz, back?.provider)
        assertEquals(1, rig.qobuz.calls)
    }

    @Test
    fun theFirstRecoveryStillAsksTheAddonSoAnExpiredUrlCanComeBack() = runBlocking {
        var clock = 1_000L
        val rig = rig { clock }

        // No demotion on the first attempt: re-resolving a healthy provider is how a URL that
        // merely expired is replaced without the listener ever hearing compressed audio.
        val answer = rig.resolver.resolve(baseTrack, context(), excludeUri = "https://cdn.test/qobuz/expired")
        assertEquals(AudioSourceId.Qobuz, answer?.provider)
        assertEquals(1, rig.qobuz.calls)
    }

    @Test
    fun theFinalRecoveryNeverRepeatsTheSourceThatJustFailed() = runBlocking {
        var clock = 1_000L
        val rig = rig { clock }

        // Attempt 1: the addon keeps its place and mints a fresh URL.
        val attempt1 = requireNotNull(
            rig.resolver.resolve(baseTrack, context(), excludeUri = "https://cdn.test/qobuz/old")
        )
        assertEquals(AudioSourceId.Qobuz, attempt1.provider)

        // That fresh URL dies too, so the policy demotes the addon for the last attempt.
        val demoted = demoteOnFinalAttempt(MaxAppRecoveries, attempt1.provider)
        assertEquals(AudioSourceId.Qobuz, demoted)
        rig.resolver.recordPlaybackFailure(requireNotNull(demoted))

        // The track keeps playing — the answer is not null — and it is not the dead source again.
        val attempt2 = rig.resolver.resolve(baseTrack, context(), excludeUri = attempt1.uri)
        assertNotNull("playback must not end while another source can answer", attempt2)
        assertEquals(AudioSourceId.YouTubeMusic, attempt2?.provider)
        assertEquals(1, rig.qobuz.calls)
    }
}
