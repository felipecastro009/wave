// SPDX-License-Identifier: GPL-3.0-or-later
package com.wave.music

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class RelatedTabParserTest {
    private val json = Json { ignoreUnknownKeys = true }

    @Test
    fun parseRelatedTabExtractsSimilarSongsAndArtists() {
        val payload = """
            {
              "contents": {
                "sectionListRenderer": {
                  "contents": [
                    {
                      "musicShelfRenderer": {
                        "contents": [
                          {
                            "musicResponsiveListItemRenderer": {
                              "flexColumns": [
                                {
                                  "musicResponsiveListItemFlexColumnRenderer": {
                                    "text": {
                                      "runs": [
                                        {
                                          "text": "Horizonte Submerso",
                                          "navigationEndpoint": { "watchEndpoint": { "videoId": "abc12345678" } }
                                        }
                                      ]
                                    }
                                  }
                                },
                                {
                                  "musicResponsiveListItemFlexColumnRenderer": {
                                    "text": {
                                      "runs": [
                                        { "text": "Boogarins" },
                                        { "text": " • " },
                                        { "text": "3:42" }
                                      ]
                                    }
                                  }
                                }
                              ],
                              "thumbnail": {
                                "musicThumbnailRenderer": {
                                  "thumbnail": {
                                    "thumbnails": [{ "url": "https://lh3.googleusercontent.com/art1", "width": 226 }]
                                  }
                                }
                              }
                            }
                          }
                        ]
                      }
                    },
                    {
                      "musicCarouselShelfRenderer": {
                        "contents": [
                          {
                            "musicTwoRowItemRenderer": {
                              "title": { "runs": [{ "text": "Céu" }] },
                              "subtitle": { "runs": [{ "text": "Artist" }] },
                              "navigationEndpoint": {
                                "browseEndpoint": {
                                  "browseId": "UC1234567890abcdef",
                                  "browseEndpointContextSupportedConfigs": {
                                    "browseEndpointContextMusicConfig": {
                                      "pageType": "MUSIC_PAGE_TYPE_ARTIST"
                                    }
                                  }
                                }
                              },
                              "thumbnailRenderer": {
                                "musicThumbnailRenderer": {
                                  "thumbnail": {
                                    "thumbnails": [{ "url": "https://lh3.googleusercontent.com/artist1", "width": 226 }]
                                  }
                                }
                              }
                            }
                          }
                        ]
                      }
                    }
                  ]
                }
              }
            }
        """.trimIndent()

        val result = InnerTubeParser.parseRelatedTab(json.parseToJsonElement(payload).jsonObject)
        assertEquals(1, result.songs.size)
        assertEquals("abc12345678", result.songs.first().videoId)
        assertEquals("Horizonte Submerso", result.songs.first().title)
        assertEquals(1, result.artists.size)
        assertEquals("UC1234567890abcdef", result.artists.first().id)
        assertTrue(result.artists.first().artist.equals("Céu", ignoreCase = true))
    }
}
