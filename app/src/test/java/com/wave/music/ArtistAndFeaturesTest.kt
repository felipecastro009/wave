package com.wave.music

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ArtistAndFeaturesTest {
    @Test
    fun parseArtistPageSeparatesSinglesComputesLatestAndPlayCounts() {
        val raw = """
            {
              "header": {
                "musicImmersiveHeaderRenderer": {
                  "title": {"runs": [{"text": "Ana Vilela"}]},
                  "monthlyListenerCount": {"runs": [{"text": "1,2 mi ouvintes mensais"}]}
                }
              },
              "contents": {
                "singleColumnBrowseResultsRenderer": {
                  "tabs": [{
                    "tabRenderer": {
                      "content": {
                        "sectionListRenderer": {
                          "contents": [
                            {
                              "musicShelfRenderer": {
                                "contents": [
                                  {
                                    "musicResponsiveListItemRenderer": {
                                      "flexColumns": [
                                        {"musicResponsiveListItemFlexColumnRenderer": {"text": {"runs": [{"text": "Trem-Bala", "navigationEndpoint": {"watchEndpoint": {"videoId": "vid12345678"}}}]}}},
                                        {"musicResponsiveListItemFlexColumnRenderer": {"text": {"runs": [{"text": "Ana Vilela"}]}}},
                                        {"musicResponsiveListItemFlexColumnRenderer": {"text": {"runs": [{"text": "42M plays"}]}}}
                                      ]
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
                                      "title": {"runs": [{"text": "Primeiro Álbum"}]},
                                      "subtitle": {"runs": [{"text": "Album • 2021"}]},
                                      "navigationEndpoint": {"browseEndpoint": {"browseId": "MPREb_old", "browseEndpointContextSupportedConfigs": {"browseEndpointContextMusicConfig": {"pageType": "MUSIC_PAGE_TYPE_ALBUM"}}}}
                                    }
                                  },
                                  {
                                    "musicTwoRowItemRenderer": {
                                      "title": {"runs": [{"text": "Novo Single"}]},
                                      "subtitle": {"runs": [{"text": "Single • 2025"}]},
                                      "navigationEndpoint": {"browseEndpoint": {"browseId": "MPREb_new", "browseEndpointContextSupportedConfigs": {"browseEndpointContextMusicConfig": {"pageType": "MUSIC_PAGE_TYPE_ALBUM"}}}}
                                    }
                                  }
                                ]
                              }
                            }
                          ]
                        }
                      }
                    }
                  }]
                }
              }
            }
        """.trimIndent()
        val parsed = InnerTubeParser.parseArtistPage("UCtest", Json.parseToJsonElement(raw).jsonObject)
        assertEquals("Ana Vilela", parsed.name)
        assertEquals(1, parsed.albums.size)
        assertEquals("MPREb_old", parsed.albums.single().id)
        assertEquals(1, parsed.singles.size)
        assertEquals("MPREb_new", parsed.singles.single().id)
        assertNotNull(parsed.latestRelease)
        assertEquals("MPREb_new", parsed.latestRelease?.id)
        assertEquals("42M plays", parsed.trackPlayCounts["${YTM_PREFIX}vid12345678"])
    }

    @Test
    fun diversityEngineSkipsExcludedArtists() {
        val blocked = Track("ytm:a", "Song A", Record("al1", "Album", "Blocked Artist", "", ArtKey.Night), 180, listOf("Blocked Artist"))
        val allowed = Track("ytm:b", "Song B", Record("al2", "Album", "Good Artist", "", ArtKey.Night), 180, listOf("Good Artist"))
        val result = DiversityEngine.selectBatch(
            candidates = listOf(blocked, allowed),
            existingQueue = emptyList(),
            excludedArtistKeys = setOf("blocked artist"),
            limit = 5
        )
        assertEquals(listOf("ytm:b"), result.map(Track::id))
    }

    @Test
    fun trackSelectionStateTogglesAndClearsCleanly() {
        val t1 = Track("1", "One", Record("r1", "A", "Artist", "", ArtKey.Night), 120, listOf("Artist"))
        val t2 = Track("2", "Two", Record("r2", "A", "Artist", "", ArtKey.Night), 120, listOf("Artist"))
        val state = TrackSelectionState()
        assertFalse(state.isActive)
        state.start(t1.id)
        state.toggle(t2.id)
        assertTrue(state.isActive)
        assertEquals(2, state.count)
        assertEquals(listOf("1", "2"), state.selectedTracks(listOf(t1, t2)).map(Track::id))
        state.toggle(t1.id)
        assertEquals(1, state.count)
        state.clear()
        assertFalse(state.isActive)
    }

    @Test
    fun downloadHealthReportFiltersBrokenItems() {
        val t1 = Track("1", "Ok", Record("r1", "A", "Artist", "", ArtKey.Night), 120, listOf("Artist"))
        val t2 = Track("2", "Bad", Record("r2", "A", "Artist", "", ArtKey.Night), 120, listOf("Artist"))
        val report = DownloadHealthReport(
            items = listOf(
                DownloadHealthItem(t1, "dl_1.m4a", 1000L, 1000L, DownloadHealthIssue.Healthy),
                DownloadHealthItem(t2, "dl_2.m4a", 1000L, 0L, DownloadHealthIssue.Missing)
            ),
            orphanFiles = listOf("dl_temp.part"),
            orphanBytes = 512L
        )
        assertEquals(2, report.totalCount)
        assertEquals(listOf("2"), report.broken.map { it.track.id })
    }
}
