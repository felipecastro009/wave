package com.wave.music

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import org.junit.After
import org.junit.Assert.*
import org.junit.Test

/** P2: main screens inherit the playing track's accent, always at 4.5:1 against the page surfaces. */
class ScreenAccentTest {
    private val seeds = listOf(0xFFFF0000, 0xFF00FF00, 0xFF0000FF, 0xFFFFFF00, 0xFF00FFFF, 0xFFFF00FF,
        0xFFE0A020, 0xFFFFFFFF, 0xFF808080).map { Color(it) }
    private val palettes = seeds.flatMap { listOf(contextual(it, true), contextual(it, false)) }
    private val music = palettes + Neutral + FloatingTokens.missingArtwork
    private val pages = listOf(NeutralLight, NeutralDark)

    @After fun restoreTheme() { isAppLightTheme = false }

    @Test fun contrastMatchesWcagReferenceValues() {
        assertEquals(21f, contrast(Color.Black, Color.White), .01f)
        assertEquals(1f, contrast(Color.White, Color.White), .001f)
    }

    @Test fun screenAccentKeepsAaAgainstSurfaceAndContainerInBothThemes() {
        for (page in pages) for (tones in music) {
            val accent = screenAccent(tones, true, page)
            assertTrue(contrast(accent, page.surface) >= 4.5f)
            assertTrue(contrast(accent, page.container) >= 4.5f)
        }
    }

    @Test fun passingTrackAccentIsKeptUntouched() {
        val page = NeutralLight
        val accent = Color(0xFF8A1010)
        assertEquals(accent, screenAccent(Tones(page.surface, page.container, page.ink, accent, Color.White), true, page))
    }

    @Test fun withoutMediaTheNeutralAccentIsUsed() {
        isAppLightTheme = false
        assertEquals(Neutral.accent, screenAccent(null, false))
        assertEquals(NeutralDark.accent, screenAccent(contextual(Color.Red, false), false))
        isAppLightTheme = true
        assertEquals(NeutralLight.accent, screenAccent(null, false))
        assertEquals(NeutralLight.accent, screenAccent(null, true))
    }

    @Test fun accentTextReachesAaOnTonalBackgrounds() {
        for (tones in music) {
            val background = lerp(tones.container, tones.accent, .3f)
            val ink = tones.ink
            val text = accentText(tones.accent, background, ink)
            assertTrue("$tones -> ${contrast(text, background)}", contrast(text, background) >= 4.5f)
        }
    }
}


/** High contrast: the accent guard rises from 4.5:1 to 7:1, ink goes to pure black or white. */
class HighContrastAccentTest {
    private val seeds = listOf(0xFFFF0000, 0xFF00FF00, 0xFF0000FF, 0xFFFFFF00, 0xFF00FFFF, 0xFFFF00FF,
        0xFFE0A020, 0xFFFFFFFF, 0xFF808080).map { Color(it) }
    private val music = seeds.flatMap { listOf(contextual(it, true), contextual(it, false)) } + NeutralLight + NeutralDark
    private val pages = listOf(NeutralLight, NeutralDark)

    @After fun restore() { isAppLightTheme = false; isHighContrast = false }

    @Test fun guardIsFourPointFiveNormallyAndSevenInHighContrast() {
        assertEquals(4.5f, accentGuard(false), 0f)
        assertEquals(7f, accentGuard(true), 0f)
        assertEquals(4.5f, accentGuard(), 0f)
        isHighContrast = true
        assertEquals(7f, accentGuard(), 0f)
    }

    @Test fun screenAccentReachesSevenToOneOnBothPages() {
        for (page in pages) for (tones in music) {
            val accent = screenAccent(tones, true, page, 7f)
            assertTrue(contrast(accent, page.surface) >= 7f)
            assertTrue(contrast(accent, page.container) >= 7f)
        }
    }

    @Test fun screenAccentWithoutMediaIsRaisedInHighContrast() {
        for (page in pages) {
            val accent = screenAccent(null, false, page, 7f)
            assertTrue(contrast(accent, page.surface) >= 7f)
            assertTrue(contrast(accent, page.container) >= 7f)
        }
    }

    @Test fun screenAccentUsesTheLiveGuard() {
        isHighContrast = true
        val accent = screenAccent(contextual(Color(0xFFE0A020), false), true, NeutralDark)
        assertTrue(contrast(accent, NeutralDark.surface) >= 7f)
    }

    @Test fun accentTextReachesSevenToOneOnTonalBackgrounds() {
        for (tones in music) {
            val background = lerp(tones.container, tones.accent, .3f)
            val text = accentText(tones.accent, background, tones.ink, 7f)
            // On mid-tones neither black nor white reaches 7:1; then the best of the two is the ceiling.
            val reachable = minOf(7f, maxOf(contrast(Color.Black, background), contrast(Color.White, background)))
            assertTrue("$tones -> ${contrast(text, background)}", contrast(text, background) >= reachable - .001f)
        }
    }

    @Test fun passingAccentIsKeptAtSevenToOne() {
        val accent = Color(0xFF3A0A0A)
        assertEquals(accent, accentText(accent, Color.White, Color.Black, 7f))
    }

    @Test fun defaultsAreUnchangedWhenHighContrastIsOff() {
        isHighContrast = false
        for (page in pages) assertEquals(page.accent, screenAccent(null, false, page))
        assertEquals(NeutralDark, Neutral)
        assertEquals(NeutralMutedDark, NeutralMuted)
        val passing = Color(0xFF3A0A0A)
        assertEquals(passing, accentText(passing, Color.White, Color.Black))
    }

    @Test fun highContrastNeutralsUsePureInkAndSevenToOneAccent() {
        isHighContrast = true
        isAppLightTheme = false
        assertEquals(Color.White, Neutral.ink)
        assertTrue(contrast(Neutral.accent, Neutral.container) >= 7f)
        isAppLightTheme = true
        assertEquals(Color.Black, Neutral.ink)
        assertTrue(contrast(Neutral.accent, Neutral.container) >= 7f)
        assertEquals(Neutral.ink, NeutralMuted)
        isHighContrast = false
        assertEquals(NeutralLight, Neutral)
    }

    @Test fun navigationSelectedInkKeepsSevenToOneOnItsPill() {
        isHighContrast = true
        for (ctx in listOf(NeutralDark, NeutralLight)) for (t in music) {
            val c = FloatingTokens.navigationColors(ctx, t, 1f)
            assertTrue(contrast(c.selectedInk, c.selection) >= 7f || c.selectedInk == c.ink)
        }
    }
}
