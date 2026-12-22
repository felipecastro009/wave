package com.wave.music

import java.io.File
import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SplashTimelineTest {
    @Test fun expansionThenFusionIsContinuous() {
        val eps = .0005f
        val expansionEnd = WaveStartGeometry.ExpansionEnd
        val fusionEnd = WaveStartGeometry.FusionEnd
        assertEquals(1f, WaveStartGeometry.expansionProgress(expansionEnd - eps), .01f)
        assertEquals(0f, WaveStartGeometry.fusionProgress(expansionEnd + eps), .01f)
        assertTrue(abs(WaveStartGeometry.expansionProgress(expansionEnd) -
            WaveStartGeometry.expansionProgress(expansionEnd - eps)) < .02f)
        assertTrue(abs(WaveStartGeometry.fusionProgress(fusionEnd) -
            WaveStartGeometry.fusionProgress(fusionEnd - eps)) < .02f)
        for (i in 0..100) {
            val t = i / 100f
            assertTrue(WaveStartGeometry.expansionProgress(t) in 0f..1f)
            assertTrue(WaveStartGeometry.fusionProgress(t) in 0f..1f)
            assertTrue(WaveStartGeometry.waveDescent(t) in 0f..1f)
            assertTrue(WaveStartGeometry.paperAlpha(t) in 0f..1f)
        }
    }

    @Test fun paperHoldsThroughFusionThenDissolvesAndWaveExits() {
        assertEquals(1f, WaveStartGeometry.paperAlpha(WaveStartGeometry.FusionEnd), .001f)
        assertTrue(WaveStartGeometry.paperAlpha(WaveStartGeometry.FusionEnd + .02f) < 1f)
        assertEquals(0f, WaveStartGeometry.paperAlpha(WaveStartGeometry.RevealEnd), .001f)
        assertEquals(0f, WaveStartGeometry.paperAlpha(1f), .001f)
        assertTrue(WaveStartGeometry.finalWaveIsClear(2400f, 1080f))
    }

    @Test fun foldLayersDissolveIntoTheFinalColorBands() {
        assertEquals(0f, WaveStartGeometry.overlayBlend(WaveStartGeometry.ExpansionEnd), .001f)
        assertEquals(1f, WaveStartGeometry.overlayBlend(WaveStartGeometry.FusionEnd), .001f)
        val mid = WaveStartGeometry.overlayBlend(
            WaveStartGeometry.ExpansionEnd +
                (WaveStartGeometry.FusionEnd - WaveStartGeometry.ExpansionEnd) * .6f
        )
        assertTrue(mid in 0f..1f)
        for (i in 0..100) {
            val t = i / 100f
            assertTrue(WaveStartGeometry.overlayBlend(t) in 0f..1f)
        }
    }

    @Test fun waveIsFiniteMonotonicAndSmooth() {
        val height = 2400f
        val width = 1080f
        var previousBase = Float.NEGATIVE_INFINITY
        for (i in 0..100) {
            val t = i / 100f
            val base = WaveStartGeometry.waveBase(height, t)
            assertTrue(base.isFinite())
            assertTrue(base >= previousBase - .001f)
            previousBase = base
            for (x in listOf(0f, width * .25f, width * .5f, width * .75f, width)) {
                assertTrue(WaveStartGeometry.waveTop(height, width, x, t).isFinite())
            }
        }
        val before = WaveStartGeometry.waveBase(height, .999f)
        val end = WaveStartGeometry.waveBase(height, 1f)
        assertTrue(end - before >= 0f)
        assertTrue(end - before < 2f)
    }

    @Test fun geometryHasThreeRibbonsWithFourColoredLayersEach() {
        val shapes = WaveRibbonGeometry.shapes
        assertEquals(12, shapes.size)
        assertEquals(3, shapes.count { it.layer == WaveRibbonLayer.Base })
        assertEquals(3, shapes.count { it.layer == WaveRibbonLayer.Crest })
        assertEquals(6, shapes.count { it.layer == WaveRibbonLayer.Fold })
        shapes.forEach { shape ->
            assertEquals(WaveRibbonGeometry.SegmentCount * 6, shape.controls.size)
            assertTrue(shape.startX.isFinite() && shape.startY.isFinite())
            assertTrue(shape.controls.all(Float::isFinite))
            val last = shape.controls.size - 6
            assertEquals(shape.startX, shape.controls[last + 4], .001f)
            assertEquals(shape.startY, shape.controls[last + 5], .001f)
        }
        assertEquals(3, shapes.map { it.ribbon }.toSet().size)
    }

    @Test fun splashCarriesNoWordmarkAndUsesTheSharedGeometry() {
        val overlay = File("src/main/java/com/wave/music/WaveSplashOverlay.kt").readText()
        assertFalse(overlay.contains("Text("))
        assertFalse(overlay.contains("stringResource"))
        assertTrue(overlay.contains("WaveStartRenderer"))
        val startSymbol = File("src/main/res/drawable/ic_wave_start_symbol.xml").readText()
        val foreground = File("src/main/res/drawable/ic_wave_foreground.xml").readText()
        val monochrome = File("src/main/res/drawable/ic_wave_monochrome.xml").readText()
        val launchBackground = File("src/main/res/drawable/ic_wave_launch_background.xml").readText()
        val adaptive = File("src/main/res/mipmap-anydpi-v26/ic_launcher.xml").readText()
        val adaptiveRound = File("src/main/res/mipmap-anydpi-v26/ic_launcher_round.xml").readText()
        assertTrue(startSymbol.contains("scaleX=\"150\""))
        assertTrue(startSymbol.contains("translateX=\"144\""))
        assertTrue(startSymbol.contains("@color/wave_ribbon_cyan"))
        assertTrue(startSymbol.contains("@color/wave_ribbon_blue"))
        assertTrue(startSymbol.contains("@color/wave_ribbon_navy"))
        assertTrue(foreground.contains("scaleX=\"52\""))
        assertTrue(foreground.contains("#00B4FF"))
        assertTrue(foreground.contains("#0055FF"))
        assertTrue(foreground.contains("#1842C8"))
        assertTrue(monochrome.contains("scaleX=\"52\""))
        assertEquals(3, Regex("""<path""").findAll(monochrome).count())
        assertTrue(launchBackground.contains("ic_wave_start_symbol"))
        assertTrue(adaptive.contains("@drawable/ic_wave_launcher_background"))
        assertTrue(adaptive.contains("@drawable/ic_wave_foreground"))
        assertTrue(adaptiveRound.contains("@drawable/ic_wave_launcher_background"))
        assertTrue(adaptiveRound.contains("@drawable/ic_wave_foreground"))
        assertFalse(overlay.contains("WaveSplashMode.Full -> stringResource"))
    }

    @Test fun processGateClaimsOnlyTheFirstColdOpening() {
        // The JVM test process is fresh; no other test consumes this gate.
        assertTrue(WaveSplashGate.claim())
        assertFalse(WaveSplashGate.claim())
    }
}
