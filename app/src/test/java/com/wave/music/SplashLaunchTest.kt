package com.wave.music

import kotlin.math.PI
import kotlin.math.cos
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SplashLaunchTest {
    private fun kind(
        firstActivity: Boolean = true,
        recreating: Boolean = false,
        launcher: Boolean = true,
        history: Boolean = false,
        onboarding: Boolean = true,
        reducedMotion: Boolean = false,
        fixture: Boolean = false,
        probe: Boolean = false
    ) = splashLaunchKind(
        firstActivityInProcess = firstActivity,
        recreating = recreating,
        launcherStart = launcher,
        launchedFromHistory = history,
        onboardingCompleted = onboarding,
        reducedMotion = reducedMotion,
        fixture = fixture,
        probe = probe
    )

    @Test fun coldLauncherIsTheOnlyFullOpening() {
        assertEquals(SplashLaunchKind.Full, kind())
        assertEquals(SplashLaunchKind.Reduced, kind(launcher = false))
        assertEquals(SplashLaunchKind.Reduced, kind(history = true))
        assertEquals(SplashLaunchKind.Reduced, kind(firstActivity = false))
        assertEquals(SplashLaunchKind.Reduced, kind(firstActivity = false, launcher = false))
    }

    @Test fun configurationAndGuardsNeverReplayTheOpening() {
        assertEquals(SplashLaunchKind.None, kind(recreating = true))
        assertEquals(SplashLaunchKind.None, kind(onboarding = false))
        assertEquals(SplashLaunchKind.None, kind(reducedMotion = true))
        assertEquals(SplashLaunchKind.None, kind(fixture = true))
        assertEquals(SplashLaunchKind.None, kind(probe = true))
    }

    @Test fun timelineMatchesTheRibbonOpening() {
        assertEquals(0f, WaveStartGeometry.expansionProgress(0f), .001f)
        assertEquals(1f, WaveStartGeometry.expansionProgress(WaveStartGeometry.ExpansionEnd), .001f)
        assertEquals(1f, WaveStartGeometry.expansionProgress(1f), .001f)
        assertEquals(0f, WaveStartGeometry.fusionProgress(WaveStartGeometry.ExpansionEnd), .001f)
        assertEquals(1f, WaveStartGeometry.fusionProgress(WaveStartGeometry.FusionEnd), .001f)
        assertEquals(0f, WaveStartGeometry.waveDescent(WaveStartGeometry.FusionEnd), .001f)
        assertEquals(1f, WaveStartGeometry.waveDescent(1f), .001f)
        assertEquals(1f, WaveStartGeometry.paperAlpha(0f), .001f)
        assertEquals(1f, WaveStartGeometry.paperAlpha(WaveStartGeometry.FusionEnd), .001f)
        assertEquals(0f, WaveStartGeometry.paperAlpha(WaveStartGeometry.RevealEnd), .001f)
        assertEquals(0f, WaveStartGeometry.paperAlpha(1f), .001f)
        assertEquals(1f, splashReducedPaperAlpha(0f), .001f)
        assertEquals(0f, splashReducedPaperAlpha(1f), .001f)
        assertEquals(1f, splashReducedSymbolAlpha(0f), .001f)
        assertEquals(0f, splashReducedSymbolAlpha(1f), .001f)
        assertTrue(SplashWindowMs == 900)
    }

    @Test fun isolatedSymbolFitsTheNativeSafeCircle() {
        assertTrue(
            "The visible three-ribbon symbol must fit inside the 192 dp splash mask",
            WaveStartGeometry.symbolMaxRadiusDp <= WaveStartGeometry.SafeCircleDp / 2f
        )
    }

    @Test fun completionGateDeliversOneFinishOnly() {
        val gate = SplashCompletionGate()
        assertTrue(gate.finish())
        assertFalse(gate.finish())
        assertTrue(gate.isFinished)
    }

    @Test fun lateNativeSignalUsesBoundedGrace() {
        assertTrue(splashGraceMs(waitForNativeSplash = true) == 500L)
        assertTrue(splashGraceMs(waitForNativeSplash = false) == 64L)
    }

    @Test fun finalWaveLeavesTheScreenCompletely() {
        assertTrue(WaveStartGeometry.finalWaveIsClear(2400f, 1080f))
        assertTrue(WaveStartGeometry.finalWaveIsClear(800f, 1280f))
        assertEquals(0f, WaveStartGeometry.paperAlpha(1f), .001f)
    }

    @Test fun waveTopKeepsTheReferenceProportionsAndMovesDown() {
        val height = 2400f
        val width = 1080f
        val start = WaveStartGeometry.waveTop(height, width, width * .5f, WaveStartGeometry.FusionEnd)
        val end = WaveStartGeometry.waveTop(height, width, width * .5f, 1f)
        assertTrue(end > start)
        assertTrue(WaveStartGeometry.waveBase(height, 1f) > height)
        val amplitude = WaveStartGeometry.waveAmplitude(height, width)
        val base = WaveStartGeometry.waveBase(height, WaveStartGeometry.FusionEnd)
        val top = WaveStartGeometry.waveTop(height, width, width * .5f, WaveStartGeometry.FusionEnd)
        assertEquals(base - amplitude * cos(2f * PI.toFloat() * (.5f - .5f)), top, .01f)
    }
}
