package com.wave.music

import android.content.SharedPreferences
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

// Round trips PodcastStore through real kotlinx.serialization (needs the compiler plugin; without it every save was silently dropped).
class PodcastStoreTest {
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

    private fun episode(id: String, seconds: Int = 1800) = Track(
        id = id, title = "Episode $id", record = Record("show-1", "Show", "Creator", "Podcast", ArtKey.Focus, "https://img.example/a.jpg"),
        seconds = seconds, isPodcast = true
    )

    @Test fun progressSurvivesANewStoreOnTheSamePrefs() {
        val prefs = FakePrefs()
        PodcastStore(prefs).apply {
            saveProgress(episode("ytm:a"), .25f)
            saveProgress(episode("ytm:b"), .5f)
        }
        val reloaded = PodcastStore(prefs)
        assertEquals(listOf("ytm:b", "ytm:a"), reloaded.inProgress.value.map { it.trackId }.sortedByDescending { if (it == "ytm:b") 1 else 0 })
        assertEquals(.25f, reloaded.savedFraction("ytm:a")!!, .001f)
        assertEquals("https://img.example/a.jpg", reloaded.inProgress.value.first().artworkUrl)
        assertEquals(1800, reloaded.inProgress.value.first().durationSeconds)
    }

    @Test fun followedShowsSurviveANewStoreAndUnfollowPersists() {
        val prefs = FakePrefs()
        val show = Record("show-1", "Show", "Creator", "Podcast", ArtKey.Focus, null)
        val other = Record("show-2", "Other", "Someone", "Podcast", ArtKey.Focus, "https://img.example/b.jpg")
        PodcastStore(prefs).apply { toggleFollow(show); toggleFollow(other) }
        assertEquals(listOf("show-2", "show-1"), PodcastStore(prefs).followedShows.value.map { it.id })
        assertEquals("https://img.example/b.jpg", PodcastStore(prefs).followedShows.value.first().artworkUrl)
        PodcastStore(prefs).toggleFollow(show)
        assertEquals(listOf("show-2"), PodcastStore(prefs).followedShows.value.map { it.id })
    }

    @Test fun finishedEpisodesAreDroppedFromContinueListening() {
        val prefs = FakePrefs()
        PodcastStore(prefs).apply { saveProgress(episode("ytm:a"), .5f); saveProgress(episode("ytm:a"), .97f) }
        assertTrue(PodcastStore(prefs).inProgress.value.isEmpty())
    }

    @Test fun corruptOrOlderPayloadsDoNotCrashDecoding() {
        val prefs = FakePrefs()
        prefs.values["podcast_progress_v1"] = "not json"
        prefs.values["podcast_shows_v1"] = """[{"id":"s","name":"N","artist":"A","unknownField":1}]"""
        val store = PodcastStore(prefs)
        assertTrue(store.inProgress.value.isEmpty())
        assertEquals("s", store.followedShows.value.single().id)
        // Missing optional fields and unknown keys are tolerated.
        prefs.values["podcast_progress_v1"] = """[{"trackId":"t","title":"T","showId":"s","showName":"S","creator":"C","durationSeconds":60,"fraction":0.5,"updatedAtMs":1,"extra":true}]"""
        assertNotNull(PodcastStore(prefs).savedFraction("t"))
    }
}
