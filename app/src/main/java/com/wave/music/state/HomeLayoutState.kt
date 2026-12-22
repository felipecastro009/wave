package com.wave.music

import android.content.SharedPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

internal class HomeLayoutState(private val preferences: SharedPreferences) {
    private val _order = MutableStateFlow(loadInitialOrder(preferences))
    val order = _order.asStateFlow()

    private fun loadInitialOrder(preferences: SharedPreferences): List<HomeModule> {
        val saved = preferences.getString(KEY_ORDER, null)
            ?.split(",")
            ?.mapNotNull(HomeModule::fromKey)
            ?.let { list -> (list + HomeModule.defaultOrder).distinct() }
            ?: return HomeModule.defaultOrder
        if (!preferences.getBoolean(KEY_HERO_FIRST_V1, false)) {
            val heroIdx = saved.indexOf(HomeModule.EditorialHero)
            val quickIdx = saved.indexOf(HomeModule.QuickGrid)
            val migrated = if (heroIdx > quickIdx && quickIdx >= 0) {
                saved.toMutableList().apply {
                    removeAt(heroIdx)
                    add(quickIdx, HomeModule.EditorialHero)
                }
            } else saved
            preferences.edit()
                .putString(KEY_ORDER, migrated.joinToString(",") { it.key })
                .putBoolean(KEY_HERO_FIRST_V1, true)
                .apply()
            return migrated
        }
        return saved
    }

    private val _hidden = MutableStateFlow(
        preferences.getStringSet(KEY_HIDDEN, emptySet())
            .orEmpty()
            .mapNotNull(HomeModule::fromKey)
            .toSet()
    )
    val hidden = _hidden.asStateFlow()

    fun move(module: HomeModule, delta: Int) {
        val list = _order.value.toMutableList()
        val idx = list.indexOf(module)
        if (idx < 0) return
        val target = (idx + delta).coerceIn(0, list.lastIndex)
        if (target == idx) return
        list.removeAt(idx)
        list.add(target, module)
        _order.value = list
        preferences.edit()
            .putString(KEY_ORDER, list.joinToString(",") { it.key })
            .putBoolean(KEY_HERO_FIRST_V1, true)
            .apply()
    }

    fun toggle(module: HomeModule) {
        val current = _hidden.value
        val next = if (module in current) current - module else current + module
        if (next.size >= HomeModule.entries.size) return // Keep at least one module visible
        _hidden.value = next
        preferences.edit().putStringSet(KEY_HIDDEN, next.mapTo(mutableSetOf()) { it.key }).apply()
    }

    fun reset() {
        _order.value = HomeModule.defaultOrder
        _hidden.value = emptySet()
        preferences.edit()
            .remove(KEY_ORDER)
            .remove(KEY_HIDDEN)
            .putBoolean(KEY_HERO_FIRST_V1, true)
            .apply()
    }

    private companion object {
        const val KEY_ORDER = "home_module_order"
        const val KEY_HIDDEN = "home_hidden_modules"
        const val KEY_HERO_FIRST_V1 = "home_hero_first_v1"
    }
}
