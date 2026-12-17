package com.wave.music

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class V13VisualFindingsTest {
    @Test
    fun partialHeroScrollAlreadyProtectsTheTopBar() {
        assertEquals(0f, collapsingProtection(0f, 0f), 0f)
        assertEquals(PartialHeroProtection * .5f, collapsingProtection(0f, .5f), 1e-6f)
        assertEquals(PartialHeroProtection, collapsingProtection(0f, 1f), 1e-6f)
        assertEquals(1f, collapsingProtection(1f, 1f), 0f)
        assertEquals(.95f, collapsingProtection(.95f, 1f), 1e-6f)
    }

    @Test
    fun editorialLabelKeepsTokenGapFromCover() {
        assertEquals(DetailTokens.editorialLabelGap, heroLabelGap(true))
        assertEquals(0.dp, heroLabelGap(false))
        assertTrue(DetailTokens.editorialLabelGap >= 8.dp)
    }

    @Test
    fun activeTrackUsesQuietFillAndReadableTrackAccent() {
        val warm = Tones(Color(0xFF1A1208), Color(0xFF3A2A12), Color(0xFFF5E6CC), Color(0xFFEABA59), Color(0xFF2A1A00))
        val active = activeTrackTones(Neutral, warm)
        assertEquals(warm.accent, active.accent)
        assertTrue(contrast(active.accent, active.selected) >= 4.5f)
        assertTrue(contrast(active.selected, Neutral.surface) < contrast(Neutral.selected, Neutral.surface))

        val dark = warm.copy(accent = Color(0xFF2A2A30))
        val fallback = activeTrackTones(Neutral, dark)
        assertEquals(Neutral.accent, fallback.accent)
        assertTrue(contrast(fallback.accent, fallback.selected) >= 4.5f)
    }

    @Test
    fun simulatedLabelsComeFromEveryLocale() {
        val values = File("src/main/res").listFiles { file -> file.name.startsWith("values") }.orEmpty()
            .map { File(it, "strings.xml") }.filter { it.exists() }
        assertTrue(values.size >= 2)
        values.forEach { file ->
            val xml = file.readText()
            listOf("simulation", "lyrics_simulation", "seek_to_verse").forEach { key ->
                assertTrue("$key ausente em ${file.parentFile.name}", "name=\"$key\"" in xml)
            }
        }
        val player = File("src/main/java/com/wave/music/NowPlaying.kt").readText()
        assertFalse("Letra fictícia · reprodução simulada" in player)
        assertTrue("onClickLabel = stringResource(R.string.seek_to_verse), role = Role.Button" in player)
    }
}
