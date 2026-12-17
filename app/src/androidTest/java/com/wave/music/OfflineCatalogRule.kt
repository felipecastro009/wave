package com.wave.music

import org.junit.rules.ExternalResource

// Turns the MusicBrainz pilot off before MainActivity starts, so Buscar uses the simulated catalog (DEC-RAES-012).
class OfflineCatalogRule : ExternalResource() {
    private val previous = musicBrainzPilot
    override fun before() { musicBrainzPilot = false }
    override fun after() { musicBrainzPilot = previous }
}
