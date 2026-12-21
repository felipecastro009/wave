package com.wave.music

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class WavePlaybackRefreshTest {
    private val track = Catalog.tracks.first { it.available }

    @Test fun refreshReturnsReplacementOnlyForCurrentTrackAndDifferentUrl() = runBlocking {
        WavePlaybackRefresh.clear()
        try {
            assertNull(WavePlaybackRefresh.refreshUrl("https://old.example/a", 403))
            WavePlaybackRefresh.install(track) { _, failed, _ ->
                if (failed.endsWith("/a")) "https://new.example/b" else failed
            }
            assertEquals("https://new.example/b", WavePlaybackRefresh.refreshUrl("https://old.example/a", 403))
            assertNull(WavePlaybackRefresh.refreshUrl("https://old.example/a", 410).takeIf { it == "https://old.example/a" })
            WavePlaybackRefresh.install(track) { _, _, _ -> null }
            assertNull(WavePlaybackRefresh.refreshUrl("https://old.example/a", 403))
        } finally {
            WavePlaybackRefresh.clear()
        }
    }
}
