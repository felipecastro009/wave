package com.wave.music

import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PlayerLayoutTest {
    @Test
    fun spareRoomKeepsFixedBottomAndCapsCoverTitleGap() {
        val gaps = playerGaps(viewport = 800.dp, content = 600.dp)
        assertTrue(gaps.coverTitle <= 48.dp && gaps.coverTitle >= 14.dp)
        assertEquals(800f, (gaps.top + (gaps.coverTitle - 14.dp) + 600.dp + 24.dp).value, .01f)
        assertEquals(48f, playerGaps(1200.dp, 600.dp).coverTitle.value, .01f)
    }

    @Test
    fun noSpareRoomReturnsMinimums() {
        val gaps = playerGaps(viewport = 600.dp, content = 700.dp)
        assertEquals(14f, gaps.coverTitle.value, .01f)
        assertEquals(0f, gaps.top.value, .01f)
    }

    @Test
    fun coverIsCappedWhenThereIsRoomToSpare() {
        assertEquals(PlayerCoverMaxSide, playerCoverSide(slotWidth = 430.dp, slotHeight = 700.dp))
    }

    @Test
    fun coverYieldsToAShortSlotInsteadOfOverflowing() {
        // The case that used to push Lyrics/Queue/Sound off-screen.
        assertEquals(240.dp, playerCoverSide(slotWidth = 430.dp, slotHeight = 240.dp))
        assertEquals(PlayerCoverMinHeight, playerCoverSide(slotWidth = 430.dp, slotHeight = 120.dp))
    }

    @Test
    fun coverKeepsTheHorizontalGutterOnNarrowScreens() {
        assertEquals(320.dp, playerCoverSide(slotWidth = 360.dp, slotHeight = 700.dp))
    }

    @Test
    fun coverNeverBecomesNegativeOnATinyWindow() {
        assertEquals(0.dp, playerCoverSide(slotWidth = 20.dp, slotHeight = 100.dp))
    }

    @Test
    fun scrollFallbackOnlyKicksInBelowItsThreshold() {
        assertTrue(PlayerScrollFallbackHeight > PlayerCoverMinHeight * 4)
        assertEquals(520.dp, PlayerScrollFallbackHeight)
        assertEquals(120.dp, PlayerCoverMinHeight)
        assertEquals(390.dp, PlayerCoverMaxSide)
    }
}
