package com.wave.music

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Contract of the cold-start opening: the native symbol and the first Compose frame must be the
 * same drawing, and the timeline must stay monotonic, bounded and finite at every frame.
 */
class SplashTimelineTest {
    @Test fun timelineRunsForwardAndStaysInRange() {
        assertEquals(0f, WaveStartGeometry.openProgress(0f), .0001f)
        assertEquals(1f, WaveStartGeometry.openProgress(WaveStartGeometry.OpenEnd), .0001f)
        assertEquals(1f, WaveStartGeometry.openProgress(1f), .0001f)
        assertEquals(0f, WaveStartGeometry.openProgress(WaveStartGeometry.OpenStart), .0001f)
        assertEquals(0f, WaveStartGeometry.bandProgress(WaveStartGeometry.BandStart), .0001f)
        assertEquals(1f, WaveStartGeometry.bandProgress(WaveStartGeometry.BandEnd), .0001f)
        assertEquals(0f, WaveStartGeometry.deepProgress(WaveStartGeometry.DeepStart), .0001f)
        assertEquals(1f, WaveStartGeometry.deepProgress(WaveStartGeometry.DeepEnd), .0001f)
        assertEquals(0f, WaveStartGeometry.waveDescent(WaveStartGeometry.DescentStart), .0001f)
        assertEquals(1f, WaveStartGeometry.waveDescent(1f), .0001f)

        var previousOpen = -1f
        var previousBand = -1f
        var previousDescent = -1f
        for (step in 0..200) {
            val t = step / 200f
            val open = WaveStartGeometry.openProgress(t)
            val band = WaveStartGeometry.bandProgress(t)
            val descent = WaveStartGeometry.waveDescent(t)
            assertTrue(open in 0f..1f && band in 0f..1f && descent in 0f..1f)
            assertTrue("open must not go backwards", open >= previousOpen - .0001f)
            assertTrue("band must not go backwards", band >= previousBand - .0001f)
            assertTrue("descent must not go backwards", descent >= previousDescent - .0001f)
            previousOpen = open
            previousBand = band
            previousDescent = descent
            assertTrue(WaveStartGeometry.paperAlpha(t) in 0f..1f)
            assertTrue(WaveStartGeometry.breath(t) in 0f..1f)
        }
    }

    @Test fun firstFrameIsExactlyTheLauncherArtwork() {
        // Rest state: no breath, no opening, no fill, no fan, no descent, opaque paper.
        assertEquals(0f, WaveStartGeometry.breath(0f), .0001f)
        assertEquals(0f, WaveStartGeometry.openProgress(0f), .0001f)
        assertEquals(0f, WaveStartGeometry.bandProgress(0f), .0001f)
        assertEquals(0f, WaveStartGeometry.deepProgress(0f), .0001f)
        assertEquals(0f, WaveStartGeometry.fanOffset(0f), .0001f)
        assertEquals(0f, WaveStartGeometry.waveDescent(0f), .0001f)
        assertEquals(1f, WaveStartGeometry.paperAlpha(0f), .0001f)
    }

    @Test fun fanOpensAndClosesBeforeTheBandsSettle() {
        // The layers are still fat when they separate, so they must fan apart and come back
        // before the thickness settles; otherwise the later layer swallows the ones above it.
        assertEquals(0f, WaveStartGeometry.fanOffset(0f), .0001f)
        assertEquals(0f, WaveStartGeometry.fanOffset(WaveStartGeometry.FanEnd), .0001f)
        assertEquals(0f, WaveStartGeometry.fanOffset(1f), .0001f)
        assertTrue(WaveStartGeometry.fanOffset(WaveStartGeometry.FanEnd * .5f) > .9f)
        assertTrue(WaveStartGeometry.FanEnd < WaveStartGeometry.BandEnd)
    }

    @Test fun paperHoldsUntilTheWaveLeavesThenDissolves() {
        assertEquals(1f, WaveStartGeometry.paperAlpha(WaveStartGeometry.DescentStart), .0001f)
        assertTrue(WaveStartGeometry.paperAlpha(WaveStartGeometry.DescentStart + .02f) < 1f)
        assertEquals(0f, WaveStartGeometry.paperAlpha(WaveStartGeometry.RevealEnd), .0001f)
        assertEquals(0f, WaveStartGeometry.paperAlpha(1f), .0001f)
    }

    @Test fun bandsStackWithoutGapsOnceTheWaveExists() {
        val band = 40f
        val crest = WaveStartGeometry.bandCenter(0, band)
        val body = WaveStartGeometry.bandCenter(1, band)
        val deepRadius = 200f
        val deep = WaveStartGeometry.bandCenter(WaveStartGeometry.DeepLayer, band, deepRadius)
        assertTrue("crest must sit above the body", crest < body)
        assertTrue("the body must sit above the deep layer", body < deep - deepRadius)
        // The deep layer's top edge is pinned at two bands, whatever its radius.
        for (radius in listOf(20f, 90f, 200f, 400f)) {
            val top = WaveStartGeometry.bandCenter(WaveStartGeometry.DeepLayer, band, radius) - radius
            assertEquals(band * 2f, top, .0001f)
        }
    }

    @Test fun waveIsFiniteMonotonicAndSmooth() {
        val height = 2400f
        val width = 1080f
        var previousBase = Float.NEGATIVE_INFINITY
        for (step in 0..100) {
            val t = step / 100f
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

    @Test fun finalWaveLeavesTheScreenCompletely() {
        assertTrue(WaveStartGeometry.finalWaveIsClear(2400f, 1080f))
        assertTrue(WaveStartGeometry.finalWaveIsClear(800f, 1280f))
        assertTrue(WaveStartGeometry.finalWaveIsClear(1920f, 1080f))
        assertEquals(0f, WaveStartGeometry.paperAlpha(1f), .0001f)
    }

    @Test fun waveTopFollowsTheCosineAndMovesDown() {
        val height = 2400f
        val width = 1080f
        val start = WaveStartGeometry.waveTop(height, width, width * .5f, WaveStartGeometry.DescentStart)
        val end = WaveStartGeometry.waveTop(height, width, width * .5f, 1f)
        assertTrue(end > start)
        assertTrue(WaveStartGeometry.waveBase(height, 1f) > height)
        val amplitude = WaveStartGeometry.waveAmplitude(height, width)
        val base = WaveStartGeometry.waveBase(height, WaveStartGeometry.DescentStart)
        // At t = DescentStart the phase is WavePhaseStart, so x = width/2 is a crest.
        assertEquals(base - amplitude, start, .01f)
        // A crest and a trough are one half period apart.
        val trough = WaveStartGeometry.waveTop(height, width, 0f, WaveStartGeometry.DescentStart)
        assertEquals(base + amplitude, trough, .01f)
    }

    @Test fun launcherLayersAreThreePairsOfEllipses() {
        val layers = WaveStartGeometry.layers
        assertEquals(3, layers.size)
        layers.forEach { layer ->
            assertTrue(layer.rxFactor > 0f && layer.ryFactor > 0f && layer.offsetFactor > 0f)
            listOf(layer.ellipseA, layer.ellipseB).forEach { ellipse ->
                assertTrue(ellipse.rx > 0f && ellipse.ry > 0f)
                assertTrue(ellipse.cx.isFinite() && ellipse.cy.isFinite())
            }
        }
        assertTrue(WaveStartGeometry.EllipsesPerRow >= 8)
    }

    /**
     * The native splash vector and [WaveStartGeometry.layers] must describe the same ellipses.
     *
     * If they drift apart, the system-held frame and the first Compose frame stop matching and the
     * opening starts with a jump, which no screenshot review would reliably catch.
     */
    @Test fun nativeSymbolCarriesTheSameEllipsesAsTheComposeOpening() {
        val symbol = File("src/main/res/drawable/ic_wave_start_symbol.xml").readText()
        assertTrue(symbol.contains("android:scaleX=\"126\""))
        assertTrue(symbol.contains("android:translateX=\"144\""))
        assertTrue(symbol.contains("#00B4FF"))
        assertTrue(symbol.contains("#0055FF"))
        assertTrue(symbol.contains("#1842C8"))
        assertEquals(3, Regex("""<path""").findAll(symbol).count())

        val arcs = Regex("""M (-?[\d.]+),(-?[\d.]+) a ([-\d.]+),([-\d.]+) 0 1,0 ([-\d.]+),0""")
            .findAll(symbol).map { match ->
                val (x, y, rx, ry, dx) = match.destructured
                val startX = x.toFloat()
                val deltaX = dx.toFloat()
                WaveIconEllipse(
                    cx = startX + deltaX / 2f,
                    cy = y.toFloat(),
                    rx = rx.toFloat(),
                    ry = ry.toFloat()
                )
            }.toList()
        assertEquals("six ellipses: two per layer", 6, arcs.size)

        val expected = WaveStartGeometry.layers.flatMap { listOf(it.ellipseA, it.ellipseB) }
        expected.forEachIndexed { index, ellipse ->
            val actual = arcs[index]
            assertEquals("ellipse $index cx", ellipse.cx, actual.cx, .0001f)
            assertEquals("ellipse $index cy", ellipse.cy, actual.cy, .0001f)
            assertEquals("ellipse $index rx", ellipse.rx, actual.rx, .0001f)
            assertEquals("ellipse $index ry", ellipse.ry, actual.ry, .0001f)
        }
    }

    @Test fun nativeSymbolFitsTheSplashMask() {
        assertTrue(
            "The visible artwork must fit inside the 192 dp splash mask",
            WaveStartGeometry.symbolMaxRadiusDp() <= WaveStartGeometry.SafeCircleDp / 2f
        )
        // 150 dp wide, 75 dp from the centre: the artwork is centred on the mask, not cropped.
        assertEquals(75f, WaveStartGeometry.symbolMaxRadiusDp(), .5f)
    }

    @Test fun geometryHasThreeRibbonsWithFourColoredLayersEach() {
        // The in-app marks (WaveMark, notification, widget) still use the ribbon identity.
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

    @Test fun splashCarriesNoWordmarkAndDrawsFromTheLauncherGeometry() {
        val overlay = MainSource.read("WaveSplashOverlay.kt")
        assertFalse(overlay.contains("Text("))
        assertFalse(overlay.contains("stringResource"))
        assertTrue(overlay.contains("WaveStartRenderer"))
        assertTrue(overlay.contains("R.color.wave_start_crest"))
        assertTrue(overlay.contains("R.color.wave_start_body"))
        assertTrue(overlay.contains("R.color.wave_start_deep"))
        val monochrome = File("src/main/res/drawable/ic_wave_monochrome.xml").readText()
        val launchBackground = File("src/main/res/drawable/ic_wave_launch_background.xml").readText()
        val adaptive = File("src/main/res/mipmap-anydpi-v26/ic_launcher.xml").readText()
        val adaptiveRound = File("src/main/res/mipmap-anydpi-v26/ic_launcher_round.xml").readText()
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
