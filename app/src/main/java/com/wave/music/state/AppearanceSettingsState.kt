package com.wave.music

import android.content.SharedPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

internal class AppearanceSettingsState(private val preferences: SharedPreferences) {
    private val _themeMode = MutableStateFlow(
        runCatching { ThemeMode.valueOf(preferences.getString(KEY_THEME_MODE, ThemeMode.Dark.name).orEmpty()) }
            .getOrDefault(ThemeMode.Dark)
    )
    val themeMode = _themeMode.asStateFlow()

    private val _dynamicColorsEnabled = MutableStateFlow(preferences.getBoolean(KEY_DYNAMIC_COLORS, true))
    val dynamicColorsEnabled = _dynamicColorsEnabled.asStateFlow()

    fun setThemeMode(mode: ThemeMode) {
        if (mode == _themeMode.value) return
        preferences.edit().putString(KEY_THEME_MODE, mode.name).apply()
        _themeMode.value = mode
    }

    fun setDynamicColorsEnabled(enabled: Boolean) {
        if (enabled == _dynamicColorsEnabled.value) return
        preferences.edit().putBoolean(KEY_DYNAMIC_COLORS, enabled).apply()
        _dynamicColorsEnabled.value = enabled
    }

    private companion object {
        const val KEY_THEME_MODE = "theme_mode"
        const val KEY_DYNAMIC_COLORS = "dynamic_colors"
    }
}
