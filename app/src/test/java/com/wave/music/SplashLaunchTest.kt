package com.wave.music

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

    @Test fun reducedEntranceFadesTheLauncherMark() {
        assertEquals(1f, splashReducedPaperAlpha(0f), .001f)
        assertEquals(0f, splashReducedPaperAlpha(1f), .001f)
        assertEquals(1f, splashReducedSymbolAlpha(0f), .001f)
        assertEquals(0f, splashReducedSymbolAlpha(1f), .001f)
        assertTrue(SplashWindowMs == 900)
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
}
