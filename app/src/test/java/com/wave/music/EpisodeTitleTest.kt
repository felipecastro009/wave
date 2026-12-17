package com.wave.music

import org.junit.Assert.assertEquals
import org.junit.Test

class EpisodeTitleTest {
    @Test fun stripsShowAndNumberSuffix() {
        assertEquals("JEAN LORD SILVA", cleanEpisodeTitle("JEAN LORD SILVA - Podpah #1117", "Podpah"))
        assertEquals("Jean Lord", cleanEpisodeTitle("Jean Lord | Podpah #1117", "PODPAH TV"))
        assertEquals("Jean Lord", cleanEpisodeTitle("Jean Lord – Podpah Podcast #12", "Podpah"))
        assertEquals("Convidado", cleanEpisodeTitle("Convidado - #45", "Outro Show"))
    }

    @Test fun keepsTitlesWithoutSuffix() {
        assertEquals("Um papo - sobre tudo", cleanEpisodeTitle("Um papo - sobre tudo", "Podpah"))
        assertEquals("Podpah #1117", cleanEpisodeTitle("Podpah #1117", "Podpah"))
        assertEquals("- Podpah #1", cleanEpisodeTitle("- Podpah #1", "Podpah"))
    }

    @Test fun cleanedTitleGetsDisplayCase() {
        assertEquals("Jean Lord Silva", cleanEpisodeTitle("JEAN LORD SILVA - Podpah #1117", "Podpah").displayCase())
    }
}
