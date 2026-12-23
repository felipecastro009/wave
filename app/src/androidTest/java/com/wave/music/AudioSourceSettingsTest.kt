package com.wave.music

import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AudioSourceSettingsTest {
    @Test fun sourcePreferencesPersistAndNeverLeaveZeroSources() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val prefsName = "audio_sources_test_${System.nanoTime()}"
        context.deleteSharedPreferences(prefsName)
        try {
            val store = AudioSourceSettingsStore(context, prefsName)
            // Qobuz is the only lossless source, so a fresh install seeds it above YouTube Music.
            assertEquals(
                listOf(
                    AudioSourceId.Downloads,
                    AudioSourceId.LocalFiles,
                    AudioSourceId.Qobuz,
                    AudioSourceId.YouTubeMusic,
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

    @Test fun aCustomLosslessAddonSurvivesOnRealPreferences() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val prefsName = "audio_sources_addon_test_${System.nanoTime()}"
        context.deleteSharedPreferences(prefsName)
        try {
            val store = AudioSourceSettingsStore(context, prefsName)
            // Typed the way a user types it: no scheme, trailing slash.
            assertTrue(store.setQobuzAddonUrl("addon.test/lossless/"))
            assertEquals("https://addon.test/lossless", store.settings.value.effectiveQobuzAddonUrl)

            val reopened = AudioSourceSettingsStore(context, prefsName).settings.value
            assertEquals("https://addon.test/lossless", reopened.qobuzAddonUrl)
            assertTrue(reopened.usesCustomQobuzAddon)

            assertTrue(store.setQobuzAddonUrl(DEFAULT_QOBUZ_ADDON_URL))
            val cleared = AudioSourceSettingsStore(context, prefsName).settings.value
            assertNull(cleared.qobuzAddonUrl)
            assertEquals(COMMUNITY_QOBUZ_ADDON_URL, cleared.effectiveQobuzAddonUrl)
        } finally {
            context.deleteSharedPreferences(prefsName)
        }
    }
}
