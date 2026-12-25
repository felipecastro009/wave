package com.wave.music

import java.util.Locale
import org.junit.Assert.*
import org.junit.Test

class DownloadProgressTest {
    @Test fun progressFractionAndPercent() {
        assertNull(DownloadProgress(10, 0).fraction)
        assertEquals(0, DownloadProgress(10, 0).percent)
        assertEquals(.25f, DownloadProgress(250, 1000).fraction!!, 1e-6f)
        assertEquals(25, DownloadProgress(250, 1000).percent)
        assertEquals(1f, DownloadProgress(2000, 1000).fraction!!, 0f)
    }

    @Test fun percentLabelFollowsTheLocale() {
        assertEquals("50%", percentLabel(.5f, Locale.US))
        assertTrue(percentLabel(.5f, Locale.GERMANY).startsWith("50"))
        assertEquals("100%", percentLabel(1f, Locale.US))
        assertEquals("100%", percentLabel(3f, Locale.US))
    }

    @Test fun percentNeverRoundsUpToAHundred() {
        // 1628 of 1629 on the OPPO read "100%" with a track still missing.
        assertEquals("99%", percentLabel(1628f / 1629f, Locale.US))
        assertEquals("99%", percentLabel(.995f, Locale.US))
        assertEquals("99%", percentLabel(.9999f, Locale.US))
        assertEquals("0%", percentLabel(.004f, Locale.US))
        assertEquals("100%", percentLabel(1f, Locale.US))
    }

    @Test fun cancelIsConsumedOnceAndClearable() {
        val control = DownloadControl()
        control.cancel(listOf("a", "b"))
        assertTrue(control.isCancelled("a"))
        assertTrue(control.consumeCancel("a"))
        assertFalse(control.consumeCancel("a"))
        control.clear(listOf("b"))
        assertFalse(control.isCancelled("b"))
    }

    @Test fun pauseFlagToggles() {
        val control = DownloadControl()
        assertFalse(control.paused)
        control.paused = true
        assertTrue(control.paused)
    }
}
