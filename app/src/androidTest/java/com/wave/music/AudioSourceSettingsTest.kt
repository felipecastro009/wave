package com.wave.music

import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AudioSourceSettingsTest {
    @Test fun sourcePreferencesPersistAndNeverLeaveZeroSources() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val prefsName = "audio_sources_test_${System.nanoTime()}"
        context.deleteSharedPreferences(prefsName)
        try {
            val store = AudioSourceSettingsStore(context, prefsName)
            assertEquals(
                listOf(
                    AudioSourceId.Downloads,
                    AudioSourceId.LocalFiles,
                    AudioSourceId.YouTubeMusic,
                    AudioSourceId.Qobuz,
                    AudioSourceId.MuzoData
                ),
                store.settings.value.order
            )
            store.setOrder(listOf(AudioSourceId.YouTubeMusic, AudioSourceId.LocalFiles, AudioSourceId.Downloads))
            store.setQuality(PlaybackQualityPreference.Lossless)
            store.setLosslessOnlyOnWifi(false)
            store.setAllowFallback(false)
            store.setPrioritizeFastStart(false)
            store.setShowQualityInfo(false)
            assertTrue(store.setEnabled(AudioSourceId.Downloads, false))
            assertTrue(store.setEnabled(AudioSourceId.LocalFiles, false))
            assertTrue(store.setEnabled(AudioSourceId.Qobuz, false))
            assertFalse(store.setEnabled(AudioSourceId.YouTubeMusic, false))

            val reopened = AudioSourceSettingsStore(context, prefsName)
            val persisted = reopened.settings.value
            assertEquals(
                listOf(
                    AudioSourceId.YouTubeMusic,
                    AudioSourceId.LocalFiles,
                    AudioSourceId.Downloads,
                    AudioSourceId.Qobuz,
                    AudioSourceId.MuzoData
                ),
                persisted.order
            )
            assertEquals(setOf(AudioSourceId.YouTubeMusic), persisted.enabled)
            assertEquals(PlaybackQualityPreference.Lossless, persisted.quality)
            assertFalse(persisted.losslessOnlyOnWifi)
            assertFalse(persisted.allowFallback)
            assertFalse(persisted.prioritizeFastStart)
            assertFalse(persisted.showQualityInfo)
        } finally {
            context.deleteSharedPreferences(prefsName)
        }
    }
}
