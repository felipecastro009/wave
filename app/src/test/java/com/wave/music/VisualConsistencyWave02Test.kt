package com.wave.music

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VisualConsistencyWave02Test {
    @Test fun artistBarUsesThePhotoRuleOnlyBeforeThePlayerTransition() {
        val surface = NeutralLight.surface
        assertTrue(artistBarTopColor(photoVisible = true, editorialSurface = surface, playerMix = 0f, light = false) == Color.Black)
        assertTrue(artistBarTopColor(photoVisible = true, editorialSurface = surface, playerMix = 0f, light = true) == surface)
        assertTrue(artistBarTopColor(photoVisible = false, editorialSurface = surface, playerMix = 0f, light = false) == surface)
        assertTrue(
            artistBarTopColor(photoVisible = true, editorialSurface = surface, playerMix = .2f, light = false) ==
                lerp(surface, NeutralDark.surface, .2f)
        )
    }

    @Test fun statusBarScrimKeepsWhiteIndicatorsReadableOnWorstCaseBackdrops() {
        val backdrops = listOf(Color.White, Color.Black, Color(0xFF808080), Color(0xFF7C95DF), Color(0xFFE8DED1))
        for (alpha in listOf(.73f, .56f)) {
            for (backdrop in backdrops) {
                assertTrue(
                    "alpha=$alpha backdrop=$backdrop",
                    translucentContrast(Color.White, Color.Black, alpha, backdrop) >= 4.5f
                )
            }
        }
    }

    @Test fun photoRuleReturnsWhenTheHeaderLeavesOrIsNotLoaded() {
        assertTrue(editorialPhotoUnderBars(artist = true, photoLoaded = true, firstVisibleItemIndex = 0))
        assertFalse(editorialPhotoUnderBars(artist = true, photoLoaded = false, firstVisibleItemIndex = 0))
        assertFalse(editorialPhotoUnderBars(artist = true, photoLoaded = true, firstVisibleItemIndex = 1))
        assertFalse(editorialPhotoUnderBars(artist = false, photoLoaded = true, firstVisibleItemIndex = 0))
    }

    @Test fun likedHeartUsesTheInkThatSurvivesTheGradientBehindIt() {
        val light = likedCoverStyle(NeutralLight.accent)
        val dark = likedCoverStyle(NeutralDark.accent)
        assertTrue(light.ink == Color.White)
        assertTrue(dark.ink == Color.Black)
        assertTrue(light.end == lerp(NeutralLight.accent, Color.White, .42f))
        assertTrue(dark.end == lerp(NeutralDark.accent, Color.White, .42f))

        listOf(light, dark, likedCoverStyle(Color.Black), likedCoverStyle(Color.White), likedCoverStyle(Color(0xFF808080)))
            .forEach { style ->
                val minimum = listOf(.25f, .5f, .75f).minOf { fraction ->
                    contrast(style.ink, lerp(style.start, style.end, fraction))
                }
                assertTrue("liked cover min=$minimum ink=${style.ink}", minimum >= 3f)
            }
    }

    @Test fun activeQuickGridTextPreservesAccentAndReachesBodyContrast() {
        val backgrounds = listOf(Color(0xFFE9DDD0), NeutralLight.surface, NeutralDark.surface, Color(0xFFE8DED1))
        val accents = listOf(Color(0xFFB14527), NeutralLight.accent, NeutralDark.accent, Color.White, Color.Black)
        accents.forEach { accent ->
            backgrounds.forEach { background ->
                val ink = readableAccentText(accent, background)
                assertTrue("accent=$accent background=$background ink=$ink", contrast(ink, background) >= 4.5f)
            }
        }
    }

    @Test fun titleLinesMatchTrackLabelThreshold() {
        assertTrue(titleLinesForFontScale(1.0f) == 1)
        assertTrue(titleLinesForFontScale(1.29f) == 1)
        assertTrue(titleLinesForFontScale(1.3f) == 2)
        assertTrue(titleLinesForFontScale(1.5f) == 2)
        assertTrue(titleLinesForFontScale(1.0f, baseLines = 2) == 2)
        assertTrue(titleLinesForFontScale(1.5f, baseLines = 2) == 2)
    }
}
