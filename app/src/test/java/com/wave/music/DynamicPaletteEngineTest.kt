package com.wave.music

import androidx.compose.ui.graphics.Color
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.cos
import kotlin.math.sin

class DynamicPaletteEngineTest {
    private val seeds = buildList {
        for (i in 0 until 12) {
            val hue = i * 30f
            val rad = hue * Math.PI / 180.0
            val r = (0.5 + 0.42 * cos(rad)).toFloat().coerceIn(0f, 1f)
            val g = (0.5 + 0.42 * cos(rad - 2.094)).toFloat().coerceIn(0f, 1f)
            val b = (0.5 + 0.42 * cos(rad + 2.094)).toFloat().coerceIn(0f, 1f)
            add(Color(r, g, b, 1f))
        }
        addAll(listOf(Color.White, Color.Black, Color(0xFF808080), Color.Yellow, Color.Cyan, Color.Red))
    }

    private fun textTokens(t: Tones) = listOf("ink" to t.ink, "secondary" to t.inkSecondary, "muted" to t.inkMuted)
    private fun surfaces(t: Tones) = listOf("surface" to t.surface, "low" to t.container, "mid" to t.surfaceMid, "high" to t.surfaceHigh)

    @Test fun oklchRoundTripsPrimaryColors() {
        listOf(Color.Red, Color.Green, Color.Blue, Color.White, Color.Black, Color(0xFF0F52FF)).forEach { color ->
            val oklch = rgbToOklch(color)
            val back = oklchToColor(oklch.l, oklch.c, oklch.h)
            assertEquals(color.red, back.red, .02f)
            assertEquals(color.green, back.green, .02f)
            assertEquals(color.blue, back.blue, .02f)
        }
    }

    @Test fun neutralAndTransparentPixelsDoNotProduceASeed() {
        val transparent = IntArray(4) { 0x00000000 }
        assertNull(extractSeedColorPixels(transparent))
        val gray = IntArray(4) { 0xFF808080.toInt() }
        assertNull(extractSeedColorPixels(gray))
        val white = IntArray(4) { 0xFFFFFFFF.toInt() }
        assertNull(extractSeedColorPixels(white))
    }

    @Test fun saturatedPixelsProduceASeed() {
        val reds = IntArray(8) { 0xFFD02020.toInt() }
        val seed = extractSeedColorPixels(reds)
        assertNotNull(seed)
        val oklch = rgbToOklch(seed!!)
        assertTrue("chroma ${oklch.c}", oklch.c > 0.04f)
        assertTrue("hue ${oklch.h}", oklch.h < 40f || oklch.h > 340f)
    }

    @Test fun fallbackAndDerivedPalettesMeetWcagAa() {
        val palettes = seeds.flatMap { listOf(dynamicTones(it, true, false), dynamicTones(it, false, false)) } +
            listOf(NeutralLight, NeutralDark)
        palettes.forEach { tones ->
            surfaces(tones).forEach { (_, background) ->
                textTokens(tones).forEach { (name, fg) ->
                    val ratio = contrast(fg, background)
                    assertTrue("$name on background: $ratio", ratio >= 4.5f)
                }
                assertTrue("accent graphics", contrast(tones.accent, background) >= 3.0f)
            }
            assertTrue("onAccent", contrast(tones.onAccent, tones.accent) >= 4.6f)
            assertTrue("accentText", contrast(tones.accentText, tones.accentSoft) >= 6.0f)
        }
    }

    @Test fun highContrastPalettesMeetAaa() {
        val palettes = seeds.flatMap { listOf(dynamicTones(it, true, true), dynamicTones(it, false, true)) } +
            listOf(highContrastTones(NeutralLight), highContrastTones(NeutralDark))
        palettes.forEach { tones ->
            surfaces(tones).forEach { (_, background) ->
                textTokens(tones).forEach { (name, fg) ->
                    val ratio = contrast(fg, background)
                    assertTrue("$name on background: $ratio", ratio >= 7.0f)
                }
                assertTrue("accent graphics", contrast(tones.accent, background) >= 3.0f)
            }
            assertTrue("onAccent ${contrast(tones.onAccent, tones.accent)} $tones", contrast(tones.onAccent, tones.accent) >= 7.0f)
            assertTrue("accentText", contrast(tones.accentText, tones.accentSoft) >= 7.0f)
        }
    }

    @Test fun brandFallbackMatchesTheApprovedTokens() {
        assertEquals(Color(0xFFF6F4EF), NeutralLight.surface)
        assertEquals(Color(0xFF101114), NeutralDark.surface)
        assertEquals(Color(0xFF0F52FF), NeutralLight.accent)
        assertEquals(Color(0xFF74A2FF), NeutralDark.accent)
        assertEquals(Color(0xFF5E616A), NeutralLight.inkMuted)
        assertEquals(Color(0xFF9499A7), NeutralDark.inkMuted)
        assertEquals(NeutralDark, dynamicTones(null, light = false, highContrast = false))
    }
}
