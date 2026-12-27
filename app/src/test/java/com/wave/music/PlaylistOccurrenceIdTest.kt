package com.wave.music

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * A playlist row has two names: the video, and the occurrence. The screen and the engine have to say
 * the same occurrence.
 *
 * The screen got this wrong and every test still passed: it read `playlistItemData.setVideoId`, while
 * the rows carry `playlistSetVideoId`. Nothing failed, because a null occurrence only means the
 * removal falls back to matching the video — which is the bug the occurrence was introduced to fix.
 * It took a removal on a real account, refusing to remove one track, to find it.
 *
 * This is the assertion that would have caught it: the two readers, fed the same page, must name the
 * same occurrences.
 */
class PlaylistOccurrenceIdTest {
    private fun row(videoId: String, setVideoId: String) = """
      {"musicResponsiveListItemRenderer":{
        "playlistItemData":{"videoId":"$videoId","playlistSetVideoId":"$setVideoId"},
        "flexColumns":[
          {"musicResponsiveListItemFlexColumnRenderer":{"text":{"runs":[{"text":"Faixa $videoId","navigationEndpoint":{"watchEndpoint":{"videoId":"$videoId"}}}]}}},
          {"musicResponsiveListItemFlexColumnRenderer":{"text":{"runs":[{"text":"Artista"}]}}}
        ]
      }}"""

    private val page = Json.parseToJsonElement(
        """{"contents":{"musicPlaylistShelfRenderer":{"contents":[
             ${row("vid00000001", "occ-a")},
             ${row("vid00000002", "occ-b")}
           ]}}}"""
    ).jsonObject

    @Test
    fun theScreenAndTheEngineNameTheSameOccurrence() {
        val screen = InnerTubeParser.parseCollectionPage("VLPLoccurrence", page).entries
        val engine = readPlaylistEntries(listOf(page))
        assertEquals(
            "a tela precisa carregar a ocorrência, não só o vídeo",
            listOf("occ-a", "occ-b"),
            screen.map { it.setVideoId }
        )
        assertEquals(
            "a tela e o motor têm de concordar sobre qual ocorrência é qual",
            engine.map { it.setVideoId },
            screen.map { it.setVideoId }
        )
        assertEquals(
            "e o vídeo continua sendo o vídeo",
            listOf(YTM_PREFIX + "vid00000001", YTM_PREFIX + "vid00000002"),
            screen.map { it.track.id }
        )
    }

    @Test
    fun aRowWithoutTheFieldHasNoOccurrenceRatherThanAnEmptyOne() {
        // A blank id would match every other blank one, and the removal would refuse every row on
        // the screen as ambiguous. No id is a different, and honest, state.
        val bare = Json.parseToJsonElement(
            """{"contents":{"musicPlaylistShelfRenderer":{"contents":[
                 {"musicResponsiveListItemRenderer":{
                   "playlistItemData":{"videoId":"vid00000003"},
                   "flexColumns":[
                     {"musicResponsiveListItemFlexColumnRenderer":{"text":{"runs":[{"text":"Faixa","navigationEndpoint":{"watchEndpoint":{"videoId":"vid00000003"}}}]}}},
                     {"musicResponsiveListItemFlexColumnRenderer":{"text":{"runs":[{"text":"Artista"}]}}}
                   ]}}
               ]}}}"""
        ).jsonObject
        assertEquals(null, InnerTubeParser.parseCollectionPage("VLPLbare", bare).entries.single().setVideoId)
    }
}
