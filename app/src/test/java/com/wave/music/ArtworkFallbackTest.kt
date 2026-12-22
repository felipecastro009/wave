// SPDX-License-Identifier: GPL-3.0-or-later
package com.wave.music

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ArtworkFallbackTest {
    private val json = Json { ignoreUnknownKeys = true }

    private fun songJson(videoId: String, thumbnail: String? = null): kotlinx.serialization.json.JsonObject {
        val thumbField = thumbnail?.let {
            """"thumbnail": { "musicThumbnailRenderer": { "thumbnail": { "thumbnails": [ { "url": "$it" } ] } } },"""
        }.orEmpty()
        return json.parseToJsonElement(
            """
            {
              "musicResponsiveListItemRenderer": {
                $thumbField
                "playlistItemData": { "videoId": "$videoId" },
                "flexColumns": [
                  { "musicResponsiveListItemFlexColumnRenderer": { "text": { "runs": [ { "text": "Mamihlapinatapai" } ] } } },
                  { "musicResponsiveListItemFlexColumnRenderer": { "text": { "runs": [ { "text": "ILLIT" } ] } } },
                  { "musicResponsiveListItemFlexColumnRenderer": { "text": { "runs": [ { "text": "3:21" } ] } } }
                ]
              }
            }
            """.trimIndent()
        ).jsonObject["musicResponsiveListItemRenderer"]!!.jsonObject
    }

    @Test
    fun videoIdGivesDeterministicStillWhenTheShelfHasNoThumbnail() {
        val song = InnerTubeParser.parseSong(songJson("abcDEF12345"))
        assertEquals("https://i.ytimg.com/vi/abcDEF12345/hqdefault.jpg", song?.thumbnail)
    }

    @Test
    fun providedThumbnailWins() {
        val provided = "https://lh3.googleusercontent.com/cover=w120-h120-l90-rj"
        val song = InnerTubeParser.parseSong(songJson("abcDEF12345", provided))
        assertEquals(provided, song?.thumbnail)
    }

    @Test
    fun onlyRealVideoIdsProduceAStill() {
        assertEquals(
            "https://i.ytimg.com/vi/dQw4w9WgXcQ/hqdefault.jpg",
            youtubeVideoThumbnail("dQw4w9WgXcQ")
        )
        assertEquals(
            "https://i.ytimg.com/vi/dQw4w9WgXcQ/hqdefault.jpg",
            youtubeVideoThumbnail("  dQw4w9WgXcQ  ")
        )
        assertNull(youtubeVideoThumbnail(null))
        assertNull(youtubeVideoThumbnail(""))
        assertNull(youtubeVideoThumbnail("MPREb_kQ1sV9rPq"))
        assertNull(youtubeVideoThumbnail("ytm-album:dQw4w9WgXcQ"))
        assertNull(youtubeVideoThumbnail("../etc/passwd"))
    }

    @Test
    fun retriesWalkEveryCandidateThenEveryRoundThenStop() {
        // Two candidates: optimised URL, then the original one.
        assertEquals(ArtworkAttempt(1, 0), nextArtworkAttempt(2, ArtworkAttempt(0, 0)))
        assertEquals(ArtworkAttempt(0, 1), nextArtworkAttempt(2, ArtworkAttempt(1, 0)))
        // The last round still visits the remaining candidate before giving up.
        assertEquals(ArtworkAttempt(1, ArtworkRetryRounds), nextArtworkAttempt(2, ArtworkAttempt(0, ArtworkRetryRounds)))
        assertNull(nextArtworkAttempt(2, ArtworkAttempt(1, ArtworkRetryRounds)))

        // A single candidate retries itself once per round instead of stalling.
        assertEquals(ArtworkAttempt(0, 1), nextArtworkAttempt(1, ArtworkAttempt(0, 0)))
        assertNull(nextArtworkAttempt(0, ArtworkAttempt(0, 0)))
    }

    @Test
    fun backoffGrowsAndStaysCapped() {
        assertEquals(1_000L, artworkRetryDelayMs(0))
        assertEquals(2_000L, artworkRetryDelayMs(1))
        assertEquals(4_000L, artworkRetryDelayMs(2))
        assertEquals(8_000L, artworkRetryDelayMs(3))
        assertEquals(8_000L, artworkRetryDelayMs(9))
        assertEquals(1_000L, artworkRetryDelayMs(-1))
    }
}
