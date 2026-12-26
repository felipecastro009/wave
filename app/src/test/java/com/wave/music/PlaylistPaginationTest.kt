package com.wave.music

import java.io.IOException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * What a page of a playlist browse means.
 *
 * These shapes decide whether the engine sees the whole playlist or a truncated one, and a truncated
 * one is applied over the local copy. Every case here has either caused or nearly caused a track to
 * disappear, and none of them can be produced by asking the real service politely.
 */
class PlaylistPaginationTest {
    private fun row(videoId: String, title: String, setVideoId: String?, inShelf: Boolean = true) = """
      {"musicResponsiveListItemRenderer":{
        "playlistItemData":{"videoId":"$videoId"${if (setVideoId != null) ""","playlistSetVideoId":"$setVideoId"""" else ""}},
        "flexColumns":[
          {"musicResponsiveListItemFlexColumnRenderer":{"text":{"runs":[{"text":"$title","navigationEndpoint":{"watchEndpoint":{"videoId":"$videoId"}}}]}}},
          {"musicResponsiveListItemFlexColumnRenderer":{"text":{"runs":[{"text":"Artista"}]}}}
        ]
      }}""".let { if (inShelf) it else it }

    private fun page(json: String): JsonObject = Json.parseToJsonElement(json).jsonObject

    private fun memberPage(vararg entries: String) = page("""{
      "contents":{"musicPlaylistShelfRenderer":{"contents":[${entries.joinToString(",")}]}},
      "continuationContents":{"musicPlaylistShelfRenderer":{"continuationItemRenderer":{}}}
    }""")

    private fun continuationPage(vararg entries: String) = page("""{
      "continuationContents":{"appendContinuationItemsAction":{"contents":[${entries.joinToString(",")}]}}
    }""")

    @Test
    fun aContinuationWithoutAShelfIsStillMembership() {
        // The page after the first has no shelf wrapper: its rows come straight from the
        // continuation. Reading only the shelf made a long playlist read as its first page, and the
        // engine deleted the rest of the local copy.
        val entries = readPlaylistEntries(
            listOf(
                memberPage(row("a", "A", "set-a")),
                continuationPage(row("b", "B", "set-b"), row("c", "C", "set-c"))
            )
        )
        assertEquals(listOf("a", "b", "c"), entries.map { it.videoId })
    }

    @Test
    fun aMemberThatLostItsOccurrenceIdFailsTheWholeRead() {
        // A shorter answer is not a shorter playlist. Ten of eleven rows must not read as ten.
        val broken = runCatching {
            readPlaylistEntries(
                listOf(
                    memberPage(row("a", "A", "set-a"), row("b", "B", null)),
                    continuationPage(row("c", "C", null))
                )
            )
        }
        assertTrue("a leitura precisa falhar", broken.exceptionOrNull() is IOException)
    }

    @Test
    fun anOfferedTrackPageContributesNothing() {
        // A playlist whose continuation is the "Suggestions" shelf alone: no occurrence ids, no
        // membership. Selecting this page by title used to throw; selecting it at all used to make
        // the sync fail with "Missing playlist entry id".
        val entries = readPlaylistEntries(
            listOf(
                memberPage(row("a", "A", "set-a")),
                page("""{"continuationContents":{"musicShelfRenderer":{
                  "title":{"runs":[{"text":"Sugestões"}]},
                  "contents":[${row("s1", "Sugestão 1", null)},${row("s2", "Sugestão 2", null)}]
                }}}""")
            )
        )
        assertEquals(listOf("a"), entries.map { it.videoId })
    }

    @Test
    fun membersBesideATitledShelfSurvive() {
        // Members delivered next to a titled shelf were dropped whole, which is how twenty entries
        // of a long playlist went missing in a single read.
        val entries = readPlaylistEntries(
            listOf(
                page("""{
                  "continuationContents":{"appendContinuationItemsAction":{"contents":[
                    ${row("a", "A", "set-a")},${row("b", "B", "set-b")},
                    {"musicShelfRenderer":{"title":{"runs":[{"text":"Sugestões"}]},
                      "contents":[${row("s1", "Sugestão", null)}]}}
                  ]}}
                }""")
            )
        )
        assertEquals(listOf("a", "b"), entries.map { it.videoId })
    }

    @Test
    fun anUnreadableMemberRowIsNotAnAbsentTrack() {
        // No title to parse: the row exists in the playlist and dropping it deleted its local copy.
        val broken = runCatching {
            readPlaylistEntries(
                listOf(
                    page("""{"contents":{"musicPlaylistShelfRenderer":{"contents":[
                      {"musicResponsiveListItemRenderer":{"playlistItemData":{"videoId":"a","playlistSetVideoId":"set-a"}}}
                    ]}}}""")
                )
            )
        }
        assertTrue(broken.exceptionOrNull() is IOException)
    }
}
