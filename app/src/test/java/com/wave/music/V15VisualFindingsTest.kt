package com.wave.music

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class V15VisualFindingsTest {
    private val browse = File("src/main/java/com/wave/music/Browse.kt").readText()

    /** V14-07-F06: a capa do Álbum mantém os quatro cantos e o título não encosta nela. */
    @Test
    fun albumCoverKeepsFourCornersAndTitleGap() {
        assertFalse("if (!playlist) Box(Modifier.fillMaxSize().background(Brush.verticalGradient(" in browse)
        assertTrue("Cover(record, Modifier.fillMaxSize(), if (artist) 0 else 20," in browse)
        assertEquals(DetailTokens.editorialLabelGap, heroTitleGap(false))
        assertEquals(0.dp, heroTitleGap(true))
        assertTrue("header.heroAnchor().padding(top = heroTitleGap(playlist))" in browse)
    }

    /** V9-04-F08: toda chamada de SearchTrackItem com faixa ativa usa a paleta da faixa sobre fundo discreto. */
    @Test
    fun activeSearchTrackUsesTrackPalette() {
        val sources = listOf("Browse.kt", "DataReadiness.kt").map { File("src/main/java/com/wave/music/$it").readText() }
        sources.forEach { source ->
            Regex("SearchTrackItem\\(([^,]+), ([^,]+),").findAll(source).forEach { call ->
                val active = call.groupValues[2].trim()
                if (active != "false") assertTrue("faixa ativa sem paleta: ${call.value}",
                    "activeTrackTones(Neutral, tones(" in source.substring(maxOf(0, call.range.first - 200), minOf(source.length, call.range.last + 200)))
            }
        }
        val warm = Tones(Color(0xFF1A1208), Color(0xFF3A2A12), Color(0xFFF5E6CC), Color(0xFFEABA59), Color(0xFF2A1A00))
        val active = activeTrackTones(Neutral, warm)
        assertTrue(contrast(active.selected, Neutral.surface) < contrast(Neutral.selected, Neutral.surface))
    }

    /** V9-07-F01: capas clicáveis que repetem o alvo da legenda saem da árvore de acessibilidade. */
    @Test
    fun clickableCoversDoNotDuplicateCaptionTarget() {
        assertFalse("Column(Modifier.width(126.dp).clickable" in browse)
        val covers = Regex("\\.clickable \\{ open\\(\"record/\\$\\{").findAll(browse).toList()
        assertEquals(3, covers.size)
        covers.forEach { click ->
            val context = browse.substring(browse.lastIndexOf('\n', browse.lastIndexOf('\n', click.range.first) - 1) + 1, click.range.first)
            assertTrue("capa clicável sem clearAndSetSemantics: $context", "clearAndSetSemantics {}" in context)
        }
    }

    /** V9-07-F03: versos clicáveis anunciam papel de botão e rótulo de ação vindo de string resource. */
    @Test
    fun lyricVersesExposeButtonRoleAndLabel() {
        val player = File("src/main/java/com/wave/music/NowPlaying.kt").readText()
        assertTrue("onClickLabel = stringResource(R.string.seek_to_verse), role = Role.Button" in player)
        assertTrue("name=\"seek_to_verse\"" in File("src/main/res/values/strings.xml").readText())
    }
}
