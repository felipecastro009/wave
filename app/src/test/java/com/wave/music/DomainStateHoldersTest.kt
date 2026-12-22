package com.wave.music

import android.content.SharedPreferences
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DomainStateHoldersTest {
    private class MemoryPrefs : SharedPreferences {
        private val map = linkedMapOf<String, Any?>()
        override fun getAll(): MutableMap<String, *> = map.toMutableMap()
        override fun getString(key: String?, defValue: String?): String? = map[key] as? String ?: defValue
        @Suppress("UNCHECKED_CAST")
        override fun getStringSet(key: String?, defValues: MutableSet<String>?): MutableSet<String>? =
            (map[key] as? Set<String>)?.toMutableSet() ?: defValues
        override fun getInt(key: String?, defValue: Int): Int = map[key] as? Int ?: defValue
        override fun getLong(key: String?, defValue: Long): Long = map[key] as? Long ?: defValue
        override fun getFloat(key: String?, defValue: Float): Float = map[key] as? Float ?: defValue
        override fun getBoolean(key: String?, defValue: Boolean): Boolean = map[key] as? Boolean ?: defValue
        override fun contains(key: String?): Boolean = map.containsKey(key)
        override fun registerOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) {}
        override fun unregisterOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) {}
        override fun edit(): SharedPreferences.Editor = object : SharedPreferences.Editor {
            private val pending = linkedMapOf<String, Any?>()
            private val removed = mutableSetOf<String>()
            private var clear = false
            override fun putString(key: String?, value: String?) = apply { if (key != null) pending[key] = value }
            override fun putStringSet(key: String?, values: MutableSet<String>?) = apply { if (key != null) pending[key] = values?.toSet() }
            override fun putInt(key: String?, value: Int) = apply { if (key != null) pending[key] = value }
            override fun putLong(key: String?, value: Long) = apply { if (key != null) pending[key] = value }
            override fun putFloat(key: String?, value: Float) = apply { if (key != null) pending[key] = value }
            override fun putBoolean(key: String?, value: Boolean) = apply { if (key != null) pending[key] = value }
            override fun remove(key: String?) = apply { if (key != null) removed.add(key) }
            override fun clear() = apply { clear = true }
            override fun commit(): Boolean { apply(); return true }
            override fun apply() {
                if (clear) map.clear()
                removed.forEach(map::remove)
                pending.forEach { (k, v) -> if (v == null) map.remove(k) else map[k] = v }
            }
        }
    }

    @Test fun homeLayoutMovesTogglesNeverHidesAllAndResets() {
        val prefs = MemoryPrefs()
        val state = HomeLayoutState(prefs)
        val first = state.order.value.first()
        val second = state.order.value[1]
        state.move(first, 1)
        assertEquals(listOf(second, first), state.order.value.take(2))

        // Hiding all but one succeeds; hiding the last visible module is rejected.
        HomeModule.entries.dropLast(1).forEach(state::toggle)
        assertEquals(HomeModule.entries.size - 1, state.hidden.value.size)
        state.toggle(HomeModule.entries.last())
        assertEquals(HomeModule.entries.size - 1, state.hidden.value.size)

        // Persisted order survives recreation.
        val reloaded = HomeLayoutState(prefs)
        assertEquals(state.order.value, reloaded.order.value)
        assertEquals(state.hidden.value, reloaded.hidden.value)

        state.reset()
        assertEquals(HomeModule.defaultOrder, state.order.value)
        assertTrue(state.hidden.value.isEmpty())
    }

    @Test fun homeLayoutDefaultsAndMigratesEditorialHeroAboveQuickGrid() {
        assertEquals(HomeModule.EditorialHero, HomeModule.defaultOrder[0])
        assertEquals(HomeModule.QuickGrid, HomeModule.defaultOrder[1])

        val prefs = MemoryPrefs()
        prefs.edit().putString("home_module_order", "quick_grid,editorial_hero,stations").apply()
        val migrated = HomeLayoutState(prefs)
        assertEquals(HomeModule.EditorialHero, migrated.order.value[0])
        assertEquals(HomeModule.QuickGrid, migrated.order.value[1])
    }

    @Test fun qobuzIsAlwaysOrderedAboveYouTube() {
        val defaults = AudioSourceSettings().order
        assertTrue(defaults.indexOf(AudioSourceId.Qobuz) < defaults.indexOf(AudioSourceId.YouTubeMusic))

        val reversed = listOf(
            AudioSourceId.Downloads,
            AudioSourceId.YouTubeMusic,
            AudioSourceId.LocalFiles,
            AudioSourceId.Qobuz,
            AudioSourceId.MuzoData
        )
        val enforced = ensureQobuzBeforeYouTube(reversed)
        assertEquals(
            listOf(
                AudioSourceId.Downloads,
                AudioSourceId.Qobuz,
                AudioSourceId.YouTubeMusic,
                AudioSourceId.LocalFiles,
                AudioSourceId.MuzoData
            ),
            enforced
        )
    }

    @Test fun appearanceSettingsPersistThemeModeAndDynamicColors() {
        val prefs = MemoryPrefs()
        val state = AppearanceSettingsState(prefs)
        assertEquals(ThemeMode.Dark, state.themeMode.value)
        assertTrue(state.dynamicColorsEnabled.value)

        state.setThemeMode(ThemeMode.Light)
        state.setDynamicColorsEnabled(false)
        val reloaded = AppearanceSettingsState(prefs)
        assertEquals(ThemeMode.Light, reloaded.themeMode.value)
        assertFalse(reloaded.dynamicColorsEnabled.value)
    }

    @Test fun soundSettingsClampCrossfadeAndNotifyHooks() {
        val prefs = MemoryPrefs()
        var lastSkip: Boolean? = null
        var lastEffects: Pair<EqualizerPreset, Boolean>? = null
        var lastCrossfade: Int? = null
        val state = SoundSettingsState(
            preferences = prefs,
            onSkipSilenceChanged = { lastSkip = it },
            onAudioEffectsChanged = { preset, normalize -> lastEffects = preset to normalize },
            onCrossfadeChanged = { lastCrossfade = it }
        )

        state.setSkipSilence(true)
        assertEquals(true, lastSkip)
        state.setEqualizerPreset(EqualizerPreset.Vocal)
        assertEquals(EqualizerPreset.Vocal to false, lastEffects)
        state.setNormalizeLoudness(true)
        assertEquals(EqualizerPreset.Vocal to true, lastEffects)
        state.setCrossfadeSeconds(99)
        assertEquals(12, state.crossfadeSeconds.value)
        assertEquals(12, lastCrossfade)
        state.setCrossfadeSeconds(-5)
        assertEquals(0, state.crossfadeSeconds.value)
        assertEquals(0, lastCrossfade)
    }
}
