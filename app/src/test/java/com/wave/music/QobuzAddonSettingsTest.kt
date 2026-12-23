package com.wave.music

import android.content.SharedPreferences
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * B.3: each user may point the only lossless source at their own addon. The store is the single
 * place that decides what is stored, so these tests pin the rules: canonical form, refusal of
 * unusable addresses, the default clearing the override, and the cache identity following the host.
 */
class QobuzAddonSettingsTest {
    private class FakePrefs : SharedPreferences {
        val values = mutableMapOf<String, Any?>()
        override fun getAll(): MutableMap<String, *> = values
        override fun getString(key: String, defValue: String?) = values[key] as? String ?: defValue
        override fun getStringSet(key: String, defValues: MutableSet<String>?): MutableSet<String>? = defValues
        override fun getInt(key: String, defValue: Int) = defValue
        override fun getLong(key: String, defValue: Long) = defValue
        override fun getFloat(key: String, defValue: Float) = defValue
        override fun getBoolean(key: String, defValue: Boolean) = defValue
        override fun contains(key: String) = key in values
        override fun registerOnSharedPreferenceChangeListener(l: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit
        override fun unregisterOnSharedPreferenceChangeListener(l: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit
        override fun edit(): SharedPreferences.Editor = object : SharedPreferences.Editor {
            private val pending = mutableMapOf<String, Any?>()
            override fun putString(key: String, value: String?) = apply { pending[key] = value }
            override fun putStringSet(key: String, value: MutableSet<String>?) = apply { pending[key] = value }
            override fun putInt(key: String, value: Int) = apply { pending[key] = value }
            override fun putLong(key: String, value: Long) = apply { pending[key] = value }
            override fun putFloat(key: String, value: Float) = apply { pending[key] = value }
            override fun putBoolean(key: String, value: Boolean) = apply { pending[key] = value }
            override fun remove(key: String) = apply { pending[key] = null }
            override fun clear() = apply { values.clear() }
            override fun commit(): Boolean { apply(); return true }
            override fun apply() { values.putAll(pending) }
        }
    }

    @Test fun aCustomAddonSurvivesANewStoreOnTheSamePrefs() {
        val prefs = FakePrefs()
        assertTrue(AudioSourceSettingsStore(prefs).setQobuzAddonUrl("addon.test/lossless/"))
        val reopened = AudioSourceSettingsStore(prefs).settings.value
        assertEquals("https://addon.test/lossless", reopened.qobuzAddonUrl)
        assertTrue(reopened.usesCustomQobuzAddon)
        assertEquals("https://addon.test/lossless", reopened.effectiveQobuzAddonUrl)
    }

    @Test fun theCommunityAddressClearsTheOverride() {
        val store = AudioSourceSettingsStore(FakePrefs())
        store.setQobuzAddonUrl("addon.test")
        assertTrue(store.setQobuzAddonUrl(DEFAULT_QOBUZ_ADDON_URL))
        assertNull(store.settings.value.qobuzAddonUrl)
        assertFalse(store.settings.value.usesCustomQobuzAddon)
        assertEquals(COMMUNITY_QOBUZ_ADDON_URL, store.settings.value.effectiveQobuzAddonUrl)
    }

    @Test fun blankAndNullClearTheOverride() {
        val store = AudioSourceSettingsStore(FakePrefs())
        store.setQobuzAddonUrl("addon.test")
        assertTrue(store.setQobuzAddonUrl("   "))
        assertNull(store.settings.value.qobuzAddonUrl)

        store.setQobuzAddonUrl("addon.test")
        assertTrue(store.setQobuzAddonUrl(null))
        assertNull(store.settings.value.qobuzAddonUrl)
    }

    @Test fun anUnusableAddressIsRefusedInsteadOfBreakingLossless() {
        val store = AudioSourceSettingsStore(FakePrefs())
        assertFalse(store.setQobuzAddonUrl("http://addon.test"))
        assertFalse(store.setQobuzAddonUrl("not a url"))
        assertNull(store.settings.value.qobuzAddonUrl)

        // An already-working address must survive a bad edit.
        store.setQobuzAddonUrl("addon.test")
        assertFalse(store.setQobuzAddonUrl("http://addon.test"))
        assertEquals("https://addon.test", store.settings.value.qobuzAddonUrl)
    }

    @Test fun anUnreadableStoredAddressFallsBackToTheCommunityAddon() {
        val prefs = FakePrefs()
        prefs.edit().putString("qobuz_addon_url", "http://broken.test").apply()
        val loaded = AudioSourceSettingsStore(prefs).settings.value
        assertNull(loaded.qobuzAddonUrl)
        assertEquals(COMMUNITY_QOBUZ_ADDON_URL, loaded.effectiveQobuzAddonUrl)
    }

    @Test fun writingTheSameAddressTwiceReportsNoChange() {
        val store = AudioSourceSettingsStore(FakePrefs())
        assertTrue(store.setQobuzAddonUrl("addon.test/lossless"))
        // Same addon, different spelling: host case and the trailing slash are canonicalized away.
        assertFalse(store.setQobuzAddonUrl("https://ADDON.test/lossless/"))
        assertEquals("https://addon.test/lossless", store.settings.value.qobuzAddonUrl)
    }

    @Test fun theCacheIdentityFollowsTheAddonHost() {
        val community = AudioSourceSettings()
        val custom = AudioSourceSettings(qobuzAddonUrl = "https://addon.test/lossless")
        assertNotEquals(community.cacheIdentity(), custom.cacheIdentity())
        assertEquals(custom.cacheIdentity(), AudioSourceSettings(qobuzAddonUrl = "https://addon.test/lossless").cacheIdentity())
        // Storing the community address explicitly is the same source, so it must not fork the cache.
        assertEquals(community.cacheIdentity(), AudioSourceSettings(qobuzAddonUrl = COMMUNITY_QOBUZ_ADDON_URL).cacheIdentity())
    }

    @Test fun theSaveButtonOnlyFiresOnARealChange() {
        val community = AudioSourceSettings()
        val custom = AudioSourceSettings(qobuzAddonUrl = "https://addon.test/lossless")

        assertFalse(canSaveQobuzAddon(community.effectiveQobuzAddonUrl, community))
        assertTrue(canSaveQobuzAddon("addon.test/lossless", community))
        // Re-typing the active address in another spelling is not a change.
        assertFalse(canSaveQobuzAddon("https://ADDON.test/lossless/", custom))
        // Blank means "back to the community addon", which is a change only when an override exists.
        assertTrue(canSaveQobuzAddon("", custom))
        assertFalse(canSaveQobuzAddon("", community))
        // An unusable address is never saveable, not even to clear an override.
        assertFalse(canSaveQobuzAddon("http://addon.test", custom))
    }

    @Test fun theCacheIdentityNeverCarriesTheAddonSecret() {
        // Self-hosted addons can carry their secret in the path (confih `/s/<id>`); identity strings
        // travel into resolver cache keys and prefetch seeds, which must stay secret-free.
        val identity = AudioSourceSettings(qobuzAddonUrl = "https://addon.test/s/s3cr3tpath").cacheIdentity()
        assertFalse(identity.contains("s3cr3tpath"))
        assertFalse(identity.contains("addon.test"))
    }
}
