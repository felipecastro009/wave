package com.wave.music

import android.content.SharedPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

internal class ScrobbleState(
    private val preferences: SharedPreferences,
    private val store: ScrobbleSecretsStore?
) {
    @Volatile private var secrets: ScrobbleSecrets? = null

    private val _listenBrainzConfigured = MutableStateFlow(false)
    val listenBrainzConfigured = _listenBrainzConfigured.asStateFlow()

    private val _lastFmConfigured = MutableStateFlow(false)
    val lastFmConfigured = _lastFmConfigured.asStateFlow()

    private val _listenBrainzEnabled = MutableStateFlow(preferences.getBoolean(KEY_LB_ENABLED, false))
    val listenBrainzEnabled = _listenBrainzEnabled.asStateFlow()

    private val _lastFmEnabled = MutableStateFlow(preferences.getBoolean(KEY_LASTFM_ENABLED, false))
    val lastFmEnabled = _lastFmEnabled.asStateFlow()

    fun loadSecrets() {
        val loaded = store?.read() ?: return
        secrets = loaded
        applyStatus(loaded)
    }

    fun currentSecrets(): ScrobbleSecrets? = secrets

    private fun applyStatus(value: ScrobbleSecrets?) {
        _listenBrainzConfigured.value = value?.hasListenBrainz == true
        _lastFmConfigured.value = value?.hasLastFm == true
    }

    fun setListenBrainzEnabled(enabled: Boolean) {
        if (enabled == _listenBrainzEnabled.value) return
        preferences.edit().putBoolean(KEY_LB_ENABLED, enabled).apply()
        _listenBrainzEnabled.value = enabled
    }

    fun setLastFmEnabled(enabled: Boolean) {
        if (enabled == _lastFmEnabled.value) return
        preferences.edit().putBoolean(KEY_LASTFM_ENABLED, enabled).apply()
        _lastFmEnabled.value = enabled
    }

    fun saveListenBrainzToken(token: String): Boolean {
        val updated = (secrets ?: ScrobbleSecrets()).copy(listenBrainzToken = token)
        val ok = store?.write(updated) == true
        if (ok) {
            secrets = updated
            applyStatus(updated)
        }
        return ok
    }

    fun clearListenBrainzToken() {
        val current = secrets ?: return
        val updated = current.copy(listenBrainzToken = "")
        val ok = store?.write(updated) == true
        if (ok) {
            secrets = updated
            applyStatus(updated)
            setListenBrainzEnabled(false)
        }
    }

    fun saveLastFmCredentials(apiKey: String, sharedSecret: String, sessionKey: String): Boolean {
        val updated = (secrets ?: ScrobbleSecrets()).copy(
            lastFmApiKey = apiKey,
            lastFmSharedSecret = sharedSecret,
            lastFmSessionKey = sessionKey
        )
        val ok = store?.write(updated) == true
        if (ok) {
            secrets = updated
            applyStatus(updated)
        }
        return ok
    }

    fun clearLastFmCredentials() {
        val current = secrets ?: return
        val updated = current.copy(lastFmApiKey = "", lastFmSharedSecret = "", lastFmSessionKey = "")
        val ok = store?.write(updated) == true
        if (ok) {
            secrets = updated
            applyStatus(updated)
            setLastFmEnabled(false)
        }
    }

    private companion object {
        const val KEY_LB_ENABLED = "listenbrainz_enabled"
        const val KEY_LASTFM_ENABLED = "lastfm_enabled"
    }
}
