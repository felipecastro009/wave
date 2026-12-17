package com.wave.music

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AlbumHeaderMetadataTest {
    @Test fun albumUsesHeaderMetadataAndPlaylistDoesNot() {
        val page = Json.parseToJsonElement(
            """
            {
              "musicResponsiveHeaderRenderer": {
                "title": {"simpleText": "Example release"},
                "straplineTextOne": {"simpleText": "Example artist"},
                "subtitle": {"simpleText": "Album • 2024"},
                "description": {"musicDescriptionShelfRenderer": {
                  "description": {"simpleText": "Notes about the release."}
                }}
              }
            }
            """.trimIndent()
        ).jsonObject

        val album = InnerTubeParser.parseCollectionPage("MPREb_test", page)
        assertEquals("Example artist", album.record.artist)
        assertEquals("2024", album.releaseYear)
        assertEquals("Notes about the release.", album.description)

        val playlist = InnerTubeParser.parseCollectionPage("PLtest", page)
        assertNull(playlist.releaseYear)
        assertNull(playlist.description)

        val continuation = InnerTubeParser.parseCollectionPage("MPREb_test", Json.parseToJsonElement("{}").jsonObject)
        assertNull(continuation.releaseYear)
        assertNull(continuation.description)
    }
}
