package com.wave.music

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AdversarialCatalogTest {
    @Test fun extremeMetadataIsAvailableThroughTheNormalCatalogContract() = runBlocking {
        val catalog = AdversarialCatalog
        val track = catalog.tracks.first()
        assertEquals(200, track.title.length)
        assertEquals(null, track.artwork)
        assertEquals(track, (catalog.searchTracks("Maré") as CatalogResult.Success).items.first())
        assertEquals(track, catalog.entriesFor(catalog.records.first()).first().track)
        assertTrue(catalog.tracks.any {
            it.seconds == 0 && it.artistLabel.isEmpty() && it.record.name.isEmpty() && it.artwork == null
        })
        assertTrue(catalog.tracks.any { it.title.length > 200 && it.title.none(Char::isWhitespace) })
        assertTrue(catalog.tracks.any { it.title.contains("🎶") })
        assertTrue(catalog.tracks.any { it.title.contains("夜") })
        assertTrue(catalog.tracks.any { it.title.contains("رحلة") })
    }
}
