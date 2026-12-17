package com.wave.music

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AudioSourceSummaryTest {
    private class Source(
        override val id: AudioSourceId,
        override val requiresNetwork: Boolean
    ) : AudioSource {
        override val capabilities = AudioSourceCapabilities(
            streaming = true,
            downloadAllowed = true,
            formats = setOf(AudioFileFormat.AAC),
            supportsLossless = false
        )
        override suspend fun resolve(request: AudioSourceRequest): ResolvedAudioSource? = null
    }

    private val registry = AudioSourceRegistry(
        listOf(
            Source(AudioSourceId.Downloads, false),
            Source(AudioSourceId.LocalFiles, false),
            Source(AudioSourceId.YouTubeMusic, true),
            Source(AudioSourceId.MuzoData, true)
        )
    )

    private val settings = AudioSourceSettings(
        order = listOf(
            AudioSourceId.Downloads,
            AudioSourceId.LocalFiles,
            AudioSourceId.YouTubeMusic,
            AudioSourceId.MuzoData
        ),
        enabled = setOf(
            AudioSourceId.Downloads,
            AudioSourceId.LocalFiles,
            AudioSourceId.YouTubeMusic,
            AudioSourceId.MuzoData
        )
    )

    @Test fun usableSourcesRespectAvailabilityAndOfflineMode() {
        assertEquals(
            listOf(AudioSourceId.Downloads, AudioSourceId.LocalFiles, AudioSourceId.YouTubeMusic, AudioSourceId.MuzoData),
            settings.usableSourceIds(registry, offlineOnly = false, downloadsUsable = true, localFilesUsable = true, youtubeUsable = true, muzoConnected = true)
        )
        assertEquals(
            listOf(AudioSourceId.Downloads, AudioSourceId.LocalFiles),
            settings.usableSourceIds(registry, offlineOnly = true, downloadsUsable = true, localFilesUsable = true, youtubeUsable = true, muzoConnected = true)
        )
        assertEquals(
            listOf(AudioSourceId.YouTubeMusic),
            settings.copy(enabled = setOf(AudioSourceId.YouTubeMusic, AudioSourceId.MuzoData))
                .usableSourceIds(registry, offlineOnly = false, downloadsUsable = false, localFilesUsable = false, youtubeUsable = true, muzoConnected = false)
        )
        assertEquals(
            emptyList<AudioSourceId>(),
            settings.usableSourceIds(registry, offlineOnly = false, downloadsUsable = false, localFilesUsable = false, youtubeUsable = false, muzoConnected = false)
        )
    }

    @Test fun enabledCountFollowsSwitchesAndSoundSummaryNeedsAnActiveEffect() {
        assertEquals(4, settings.enabledSourceCount(registry))
        assertEquals(2, settings.copy(enabled = setOf(AudioSourceId.YouTubeMusic, AudioSourceId.MuzoData)).enabledSourceCount(registry))
        assertEquals(0, settings.copy(enabled = emptySet()).enabledSourceCount(registry))
        assertFalse(hasActiveSoundEffects(equalizerIsOff = true, normalizeLoudness = false, crossfadeSeconds = 0, skipSilence = false))
        assertTrue(hasActiveSoundEffects(equalizerIsOff = false, normalizeLoudness = false, crossfadeSeconds = 0, skipSilence = false))
        assertTrue(hasActiveSoundEffects(equalizerIsOff = true, normalizeLoudness = true, crossfadeSeconds = 0, skipSilence = false))
        assertTrue(hasActiveSoundEffects(equalizerIsOff = true, normalizeLoudness = false, crossfadeSeconds = 3, skipSilence = false))
        assertTrue(hasActiveSoundEffects(equalizerIsOff = true, normalizeLoudness = false, crossfadeSeconds = 0, skipSilence = true))
    }
}
