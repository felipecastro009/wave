package com.wave.music

import androidx.compose.ui.graphics.Color
import org.junit.Assert.*
import org.junit.Test

/** P4: library row subtitle ("Type · detail") and genre tile legibility. */
class LibraryRowLabelTest {
    @Test fun subtitleJoinsTypeAndDetail() {
        assertEquals("Playlist · 54 tracks", collectionSubtitle("54 tracks", "Playlist · 54 tracks", "Playlists"))
    }

    @Test fun subtitleFallsBackToTypeWhenDetailIsBlank() {
        assertEquals("Artist", collectionSubtitle("", "Artist · ", "Artist"))
        assertEquals("Artist", collectionSubtitle("  ", "Artist ·   ", "Artist"))
    }

    @Test fun genreTileLabelReachesAaOnEveryGenreColorInBothThemes() {
        val colors = listOf(0xFF34D399, 0xFFF87171, 0xFFF472B6, 0xFF60A5FA, 0xFFFB923C, 0xFFA78BFA, 0xFF2DD4BF, 0xFFFBBF24,
            0xFF000000, 0xFFFFFFFF, 0xFF808080, 0xFFFF0000, 0xFF00FF00, 0xFF0000FF)
        for (light in listOf(true, false)) {
            val surface = if (light) NeutralLight.surface else NeutralDark.surface
            for (argb in colors) {
                val (bg, ink) = genreTileColors(argb, light, surface)
                assertTrue("$argb light=$light", contrast(ink, bg) >= 4.5f)
            }
        }
    }

    @Test fun genreTileKeepsTheGenreHueWhenAlreadyLegible() {
        val (bg, _) = genreTileColors(0xFF60A5FA, true, Color.White)
        assertNotEquals(Color.White, bg)
    }
}
