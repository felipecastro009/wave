package com.wave.music

import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LyricsTransientTest {
    @Test fun transientUnavailableIsRetriedInsteadOfBeingCachedAsAbsence() = runBlocking {
        MultiProviderLyrics.clearCache()
        val first = MultiProviderLyrics.fetchBestCached(
            "ux07-transient",
            listOf({ MultiProviderLyricsResult(Lyrics.Unavailable, transient = true) })
        ) { null }
        assertTrue(first.transient)
        var calls = 0
        val second = MultiProviderLyrics.fetchBestCached(
            "ux07-transient",
            listOf({
                calls++
                MultiProviderLyricsResult(Lyrics.Plain(listOf("ok")))
            })
        ) { null }
        assertEquals(Lyrics.Plain(listOf("ok")), second.lyrics)
        assertEquals(1, calls)
    }

    @Test fun aSlowProviderIsMarkedTransientAndNotCachedAsAbsence() = runBlocking {
        val slow = MultiProviderLyrics.timedLyricsResult(30L) {
            delay(100L)
            MultiProviderLyricsResult(Lyrics.Plain(listOf("too late")))
        }
        assertTrue(slow?.transient == true)
        assertEquals(Lyrics.Unavailable, slow?.lyrics)
        val empty = MultiProviderLyrics.timedLyricsResult(100L) { null }
        assertNull(empty)
        val ready = MultiProviderLyrics.timedLyricsResult(100L) {
            MultiProviderLyricsResult(Lyrics.Plain(listOf("ok")))
        }
        assertFalse(ready?.transient == true)
    }
}
