package com.wave.music

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ActiveEntryTest {
    private val record = Record("r", "Álbum", "Artista", "", ArtKey.Night)
    private fun track(id: String, vararg artists: String) =
        Track(id, id, record, 200, artists.toList().ifEmpty { listOf("Artista") })

    private val entries = listOf(
        TrackEntry("MPREb_x:0", track("ytm:a", "A", "B")),
        TrackEntry("MPREb_x:1", track("ytm:b")),
        TrackEntry("MPREb_x:2", track("ytm:a", "A", "B"))
    )

    private fun playback(played: Track, entryId: String, phase: PlaybackPhase = PlaybackPhase.Playing) =
        Playback(listOf(played), 0, phase, entryIds = listOf(entryId))

    @Test fun findsTheOccurrenceByEntryId() {
        assertEquals("MPREb_x:2", activeEntryId(entries, playback(entries[2].track, "MPREb_x:2")))
    }

    @Test fun fallsBackToTrackIdWhenQueueCameFromAnotherSurface() {
        // Different artist order and a different entry id: whole-Track equality would fail, track.id still matches.
        val other = entries[1].track.copy(artists = listOf("Z", "Y"))
        assertEquals("MPREb_x:1", activeEntryId(entries, playback(other, "home:7")))
        assertEquals("MPREb_x:0", activeEntryId(entries, playback(entries[0].track, "home:7")))
    }

    @Test fun isNullBeforeStartAndForUnknownTracks() {
        assertNull(activeEntryId(entries, playback(entries[0].track, "MPREb_x:0", PlaybackPhase.Idle)))
        assertNull(activeEntryId(entries, playback(track("ytm:zzz"), "home:1")))
    }

    // Realistic InnerTube shapes: the duration lives in fixedColumns, the plays count in the second flex column.
    private fun row(videoId: String, title: String, fixed: String?) = """{"musicResponsiveListItemRenderer":{
      "playlistItemData":{"videoId":"$videoId"},
      "flexColumns":[
        {"musicResponsiveListItemFlexColumnRenderer":{"text":{"runs":[{"text":"$title","navigationEndpoint":{"watchEndpoint":{"videoId":"$videoId"}}}]}}},
        {"musicResponsiveListItemFlexColumnRenderer":{"text":{"runs":[{"text":"Artista","navigationEndpoint":{"browseEndpoint":{"browseId":"UCabc","browseEndpointContextSupportedConfigs":{"browseEndpointContextMusicConfig":{"pageType":"MUSIC_PAGE_TYPE_ARTIST"}}}}}]}}}
      ]${fixed?.let { ""","fixedColumns":[{"musicResponsiveListItemFixedColumnRenderer":{"text":$it}}]""" }.orEmpty()}
    }}"""

    private fun page(vararg rows: String) = Json.parseToJsonElement("""{
      "header":{"musicResponsiveHeaderRenderer":{"title":{"runs":[{"text":"Álbum"}]},"subtitle":{"runs":[{"text":"Album"},{"text":" • "},{"text":"2020"}]}}},
      "contents":{"musicShelfRenderer":{"contents":[${rows.joinToString(",")}]}}
    }""").jsonObject

    @Test fun albumAndPlaylistRowsParseDurationFromFixedColumns() {
        val res = page(
            row("v1", "Um", """{"runs":[{"text":"4:12"}]}"""),
            row("v2", "Dois", """{"simpleText":"1:02:03"}"""),
            row("v3", "Três", null)
        )
        for (id in listOf("MPREb_x", "VLPLabc")) {
            val seconds = InnerTubeParser.parseCollectionPage(id, res).entries.map { it.track.seconds }
            assertEquals(listOf(252, 3723, 0), seconds)
        }
    }
}
