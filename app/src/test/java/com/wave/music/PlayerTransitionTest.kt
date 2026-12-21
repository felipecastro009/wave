package com.wave.music

import androidx.compose.ui.geometry.Rect
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PlayerTransitionTest {
    @Test fun compactAndFullControlsNeverPaintTogether() {
        for (step in 0..100) {
            val progress = step / 100f
            if (playerMiniChromeAlpha(progress) > 0f) {
                assertEquals(0f, playerFullChromeAlpha(progress), 0f)
            }
        }
        assertEquals(1f, playerMiniChromeAlpha(0f), 0f)
        assertEquals(0f, playerMiniChromeAlpha(.24f), 0f)
        assertEquals(1f, playerFullChromeAlpha(.94f), 0f)
        assertEquals(1f, playerFullChromeAlpha(1f), 0f)
    }

    @Test fun fullControlsEnterDuringTheFinalPartOfTheOpening() {
        assertEquals(0f, playerFullChromeAlpha(.5f), 0f)
        val entering = playerFullChromeAlpha(.75f)
        assertTrue(entering > 0f && entering < 1f)
    }

    @Test fun backdropRecedesUnlessReducedMotionIsEnabled() {
        assertEquals(1f, playerBackdropScale(0f, reducedMotion = false), 0f)
        assertEquals(.975f, playerBackdropScale(1f, reducedMotion = false), 0f)
        assertEquals(.9875f, playerBackdropScale(.5f, reducedMotion = false), 0f)
        assertEquals(1f, playerBackdropScale(.5f, reducedMotion = true), 0f)
    }

    @Test fun artworkHasOneOwnerIncludingTheFirstOpeningFrame() {
        assertEquals(PlayerArtworkOwner.Mini, playerArtworkOwner(0f, hasMiniCover = true))
        assertEquals(PlayerArtworkOwner.Shared, playerArtworkOwner(.001f, hasMiniCover = true))
        assertEquals(PlayerArtworkOwner.Shared, playerArtworkOwner(.999f, hasMiniCover = true))
        assertEquals(PlayerArtworkOwner.Full, playerArtworkOwner(1f, hasMiniCover = true))
        assertEquals(PlayerArtworkOwner.Full, playerArtworkOwner(.5f, hasMiniCover = false))
    }

    @Test fun coverInterpolationUsesPhysicalBoundsInBothLayoutDirections() {
        val destination = Rect(40f, 100f, 340f, 400f)
        val fromLeft = interpolateBounds(Rect(10f, 20f, 60f, 70f), destination, .5f)
        val fromRight = interpolateBounds(Rect(300f, 20f, 350f, 70f), destination, .5f)

        assertEquals(Rect(25f, 60f, 200f, 235f), fromLeft)
        assertEquals(Rect(170f, 60f, 345f, 235f), fromRight)
        assertEquals(fromLeft.width, fromRight.width, 0f)
        assertEquals(fromLeft.height, fromRight.height, 0f)
    }
}
