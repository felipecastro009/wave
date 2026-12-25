package com.wave.music

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The picker has one field for filtering and for naming the playlist to create. These cases are the
 * ones a keyboard actually produces: lowercase typing, a missing accent, an accent on the wrong
 * side, and a query that matches nothing.
 */
class PlaylistFilterTest {
    @Test fun anUntouchedFieldKeepsEveryPlaylist() {
        assertTrue(playlistMatchesQuery("Lofi Nordestino", ""))
        assertTrue(playlistMatchesQuery("Lofi Nordestino", "   "))
    }

    @Test fun caseDoesNotMatter() {
        assertTrue(playlistMatchesQuery("Lofi Nordestino", "lOfI"))
        assertTrue(playlistMatchesQuery("jesus my lover", "JESUS"))
    }

    @Test fun aMissingAccentStillFindsThePlaylist() {
        assertTrue(playlistMatchesQuery("Cajá", "caja"))
        assertTrue(playlistMatchesQuery("Coração de Aço", "coracao"))
    }

    @Test fun anAccentTypedOnTheQuerySideStillFindsIt() {
        assertTrue(playlistMatchesQuery("Caja", "cajá"))
        assertTrue(playlistMatchesQuery("Sao Paulo", "São"))
    }

    @Test fun theMatchIsAnywhereInTheName() {
        assertTrue(playlistMatchesQuery("Melhores do Lofi 2026", "lofi"))
        assertTrue(playlistMatchesQuery("TikTok 2026 Atualizado ⚡ Melhores do TikTok 2026", "2026"))
    }

    @Test fun aQueryThatMatchesNothingMatchesNothing() {
        assertFalse(playlistMatchesQuery("Lofi Nordestino", "rock 2027"))
        assertFalse(playlistMatchesQuery("cavalo manco", "lofi"))
    }

    @Test fun normalizationLeavesTheAlphabetItCannotChangeAlone() {
        // Nothing to fold: the letters are already simple, and no rule should invent a match here.
        assertEquals("lofi nordestino", normalizeForSearch("  Lofi Nordestino  "))
        assertEquals("lofi", normalizeForSearch("Lófi"))
        assertFalse(playlistMatchesQuery("ローファイ", "lofi"))
    }
}
