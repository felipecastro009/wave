package com.wave.music

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.unit.dp
import org.junit.Assert.*
import org.junit.Test

/** V9-04-F01: floating labels keep 4.5:1 over the lightest and darkest content behind them. */
class FloatingLabelContrastTest {
    private val backdrops = listOf(Color.White, Color.Black)
    private val edge = SurfaceContinuity(ContinuityMode.Hybrid, 0.dp, 0.dp, 0.dp, Color.Black, Color.Black)

    @Test fun compositionFollowsAlphaBlending() {
        assertEquals(Color.White, Color.Black.copy(alpha = 0f).over(Color.White))
        assertEquals(Color.Black, Color.Black.over(Color.White))
        assertEquals(21f, translucentContrast(Color.Black, Color.White, 1f, Color.Black), .01f)
        assertEquals(1f, translucentContrast(Color.Black, Color.White, 0f, Color.Black), .01f)
    }

    @Test fun optionFKeepsTheMiniPlayerMoreOpaqueThanTheNavigation() {
        assertTrue(edge.navigationOpacity < edge.miniOpacity)
        assertTrue(edge.miniOpacity < 1f)
    }

    // Saturated primaries and secondaries, the mustard seed and white, in light and dark contextual palettes.
    private val seeds = listOf(0xFFFF0000, 0xFF00FF00, 0xFF0000FF, 0xFFFFFF00, 0xFF00FFFF, 0xFFFF00FF,
        0xFFE0A020, 0xFFFFFFFF, 0xFF808080).map { Color(it) }
    private val palettes = seeds.flatMap { listOf(contextual(it, true), contextual(it, false)) }

    @Test fun navigationLabelsKeepAaContrastOverAnyContent() {
        // Graphite capsule for dark pages, cream capsule for light pages, without, during and with full music pigment.
        val pages = listOf(Neutral, Neutral.copy(surface = Color.White)) + palettes.map(::rendered)
        val music = listOf(null, Neutral) + palettes.map(::rendered)
        pages.forEach { page ->
            music.forEach { pigment ->
                listOf(0f, .5f, 1f).forEach { presence ->
                    val colors = FloatingTokens.navigationColors(page, pigment, presence)
                    // Idle labels: ink at 74% alpha over the vertical tonal gradient of the translucent capsule.
                    val label = colors.ink.copy(alpha = .74f)
                    listOf(lerp(colors.surface, colors.ink, .045f), colors.surface).forEach { stop ->
                        backdrops.forEach { backdrop ->
                            val ratio = translucentContrast(label, stop, edge.navigationOpacity, backdrop)
                            assertTrue("navegação ${colors.surface} sobre $backdrop: $ratio", ratio >= 4.5f)
                        }
                    }
                    // Active label sits on the opaque selection pill.
                    val active = contrast(colors.selectedInk, colors.selection)
                    assertTrue("aba ativa ${colors.selection}: $active", active >= 4.5f)
                }
            }
        }
    }

    @Test fun miniPlayerLabelsKeepAaContrastOverAnyContent() {
        (listOf(Neutral, FloatingTokens.missingArtwork) + palettes).forEach { palette ->
            assertTrue("mini player $palette", miniLabelsLegible(palette, edge.miniOpacity))
        }
    }

    @Test fun contentTextIsNotLegibleThroughFloatingSurfacesInHybridAndOff() {
        // V9-04-F01/V14-07-F05/V15-07-F01: black and white content text behind any capsule stays below 1.08:1.
        val surfaces = (listOf(Neutral, Neutral.copy(surface = Color.White), FloatingTokens.missingArtwork) + palettes)
            .map(::rendered).flatMap { listOf(it.surface, it.container, FloatingTokens.miniTop(it), miniPlayerBase(it)) }
        // Both the glass path (Android 12+) and the fallback path stay opaque enough.
        listOf(ContinuityMode.Hybrid to true, ContinuityMode.Hybrid to false, ContinuityMode.Off to false).forEach { (mode, glass) ->
            val continuity = edge.copy(mode = mode, glassSupported = glass)
            surfaces.forEach { surface ->
                listOf(continuity.navigationOpacity, continuity.miniOpacity).forEach { opacity ->
                    val ghost = ghostContrast(surface, opacity)
                    assertTrue("$mode glass=$glass $surface a $opacity: $ghost", ghost < 1.08f)
                }
            }
        }
    }

    @Test fun tonalProtectionOnlyMovesFailingPalettes() {
        // A palette that already passes keeps the approved .64/.65 anchor mix.
        val seed = Color(0xFF808080)
        assertEquals(lerp(seed, Color(0xFF080C10), .65f).luminance(), contextual(seed, false).surface.luminance(), .002f)
    }
}
