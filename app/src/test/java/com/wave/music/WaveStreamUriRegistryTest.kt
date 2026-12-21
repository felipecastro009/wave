package com.wave.music

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WaveStreamUriRegistryTest {
    @Test fun virtualUriRoundTripsTrackIdentity() {
        val virtual = WaveStreamUriRegistry.virtualForTrack("ytm:abc_123")
        assertTrue(WaveStreamUriRegistry.isVirtual(virtual))
        assertEquals("ytm:abc_123", WaveStreamUriRegistry.trackIdOf(virtual))
    }

    @Test fun registryResolvesLatestUrlAndLeavesLocalUrisUntouched() {
        WaveStreamUriRegistry.clear()
        val virtual = WaveStreamUriRegistry.virtualForTrack("track-1")
        assertNull(WaveStreamUriRegistry.resolve(virtual))
        WaveStreamUriRegistry.remember("track-1", "https://example.invalid/first")
        assertEquals("https://example.invalid/first", WaveStreamUriRegistry.resolve(virtual))
        WaveStreamUriRegistry.remember("track-1", "https://example.invalid/second")
        assertEquals("https://example.invalid/second", WaveStreamUriRegistry.resolve(virtual))
        assertEquals("file:///audio/local.wav", WaveStreamUriRegistry.resolve("file:///audio/local.wav"))
        assertFalse(WaveStreamUriRegistry.isVirtual("file:///audio/local.wav"))
        WaveStreamUriRegistry.remember("track-2", "file:///not-remote")
        assertNull(WaveStreamUriRegistry.resolve(WaveStreamUriRegistry.virtualForTrack("track-2")))
    }

    @Test fun rememberIfAbsentKeepsExistingConcreteUrl() {
        WaveStreamUriRegistry.clear()
        val virtual = WaveStreamUriRegistry.virtualForTrack("track-3")
        WaveStreamUriRegistry.rememberIfAbsent("track-3", "https://example.invalid/first")
        WaveStreamUriRegistry.rememberIfAbsent("track-3", "https://example.invalid/second")
        assertEquals("https://example.invalid/first", WaveStreamUriRegistry.resolve(virtual))
    }
}
