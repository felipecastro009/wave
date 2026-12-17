package com.wave.music

import android.content.SharedPreferences

/** Per-account synchronization decisions. Absence of an auto key means "not decided yet". */
internal object SyncPreferences {
    private const val AUTO_PREFIX = "sync_auto_"
    private const val HISTORY_PREFIX = "sync_history_"
    private const val PREVIEW_SEEN_PREFIX = "sync_preview_seen_"
    private const val LEGACY_HISTORY = "sync_history_enabled"

    fun autoDecision(prefs: SharedPreferences, scope: String): Boolean? =
        prefs.getString(AUTO_PREFIX + scope, null)?.toBooleanStrictOrNull()

    fun setAuto(prefs: SharedPreferences, scope: String, enabled: Boolean) {
        prefs.edit().putString(AUTO_PREFIX + scope, enabled.toString()).apply()
    }

    fun historyEnabled(prefs: SharedPreferences, scope: String): Boolean =
        if (prefs.contains(HISTORY_PREFIX + scope)) prefs.getBoolean(HISTORY_PREFIX + scope, false)
        else prefs.getBoolean(LEGACY_HISTORY, false)

    fun setHistory(prefs: SharedPreferences, scope: String, enabled: Boolean) {
        prefs.edit().putBoolean(HISTORY_PREFIX + scope, enabled).apply()
    }

    fun previewSeen(prefs: SharedPreferences, scope: String): Boolean =
        prefs.getBoolean(PREVIEW_SEEN_PREFIX + scope, false)

    fun markPreviewSeen(prefs: SharedPreferences, scope: String) {
        prefs.edit().putBoolean(PREVIEW_SEEN_PREFIX + scope, true).apply()
    }
}
