package com.wave.music

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PlayingFromTest {
    @Test fun blankOrMissingNamesMeanUnknownSource() {
        assertNull(PlayingFrom.of(null))
        assertNull(PlayingFrom.of("   ", "ytm-album/x"))
    }

    @Test fun namesAreTrimmedAndKeepTheirRoute() {
        assertEquals(PlayingFrom("In Concert", "ytm-album/MPREb_x"), PlayingFrom.of("  In Concert ", "ytm-album/MPREb_x"))
        assertNull(PlayingFrom.of("Busca: samba")?.route)
    }
}
