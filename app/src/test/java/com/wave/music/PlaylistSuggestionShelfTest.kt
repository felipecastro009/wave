package com.wave.music

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * A YouTube Music playlist page carries the playlist's own rows inside musicPlaylistShelfRenderer
 * and, below it, a separate shelf of suggestions. Suggestions are offered tracks, not members, and
 * they carry no playlistItemData. Reading every row in the response appends them to the list, which
 * is what made a two-track playlist look like a nine-track one and made removal impossible.
 */
class PlaylistSuggestionShelfTest {
    private fun row(videoId: String, title: String, member: Boolean) = """{"musicResponsiveListItemRenderer":{
      ${if (member) """"playlistItemData":{"videoId":"$videoId"},""" else ""}
      "flexColumns":[
        {"musicResponsiveListItemFlexColumnRenderer":{"text":{"runs":[{"text":"$title","navigationEndpoint":{"watchEndpoint":{"videoId":"$videoId"}}}]}}},
        {"musicResponsiveListItemFlexColumnRenderer":{"text":{"runs":[{"text":"Artista"}]}}}
      ]${if (member) ""","fixedColumns":[{"musicResponsiveListItemFixedColumnRenderer":{"text":{"runs":[{"text":"3:21"}]}}}]""" else ""}
    }}"""

    private fun page(members: Int, suggestions: Int) = Json.parseToJsonElement("""{
      "header":{"musicEditablePlaylistDetailHeaderRenderer":{"header":{"musicResponsiveHeaderRenderer":{"title":{"runs":[{"text":"Chamaaaa Samuel! Chamaaa"}]},"subtitle":{"runs":[{"text":"Playlist"},{"text":" • "},{"text":"Samuel"}]}}}}},
      "contents":{
        "musicPlaylistShelfRenderer":{"contents":[${(1..members).joinToString(",") { row("m$it", "Membro $it", true) }}]},
        "musicShelfRenderer":{
          "title":{"runs":[{"text":"Sugestões"}]},
          "contents":[${(1..suggestions).joinToString(",") { row("s$it", "Sugestão $it", false) }}]
        }
      }
    }""").jsonObject

    @Test fun suggestionsAreNotPlaylistMembers() {
        val page = InnerTubeParser.parseCollectionPage("VLPLsamuel", page(members = 2, suggestions = 7))
        assertEquals(listOf("ytm:m1", "ytm:m2"), page.entries.map { it.track.id })
        assertEquals(true, page.editable)
    }

    @Test fun anEmptyPlaylistStaysEmptyInsteadOfShowingSuggestions() {
        val page = InnerTubeParser.parseCollectionPage("VLPLsamuel", page(members = 0, suggestions = 5))
        assertEquals(emptyList<String>(), page.entries.map { it.track.id })
    }

    @Test fun aPageWithoutPlaylistItemDataStillReadsItsRows() {
        // Defensive shape: no membership marker anywhere, so the rows are kept rather than dropped.
        val res = Json.parseToJsonElement("""{
          "header":{"musicResponsiveHeaderRenderer":{"title":{"runs":[{"text":"Álbum"}]}}},
          "contents":{"musicShelfRenderer":{"contents":[${row("v1", "Um", false)},${row("v2", "Dois", false)}]}}
        }""").jsonObject
        assertEquals(listOf("ytm:v1", "ytm:v2"), InnerTubeParser.parseCollectionPage("MPREb_x", res).entries.map { it.track.id })
    }

    /**
     * The playlist's continuation is where the suggestions actually arrive: after the member rows
     * YouTube Music answers the next page with the titled Suggestions shelf alone. Read for
     * membership, that page has to come back empty so pagination stops there.
     */
    private fun titledShelfPage(count: Int) = Json.parseToJsonElement("""{
      "continuationContents":{"musicShelfRenderer":{
        "title":{"runs":[{"text":"Suggestions"}]},
        "contents":[${(1..count).joinToString(",") { row("s$it", "Sugestão $it", true) }}]
      }}
    }""").jsonObject

    @Test fun theSuggestionsContinuationIsNotMembership() {
        assertEquals(
            emptyList<String>(),
            InnerTubeParser.parseCollectionPage("PLU9nLMpvFMiE", titledShelfPage(7), membershipOnly = true).entries.map { it.track.id }
        )
    }

    @Test fun aTitledShelfStillServesTheArtistSongsPathThatAskedForIt() {
        // The artist page follows a "Songs" shelf browseId and calls without membershipOnly.
        assertEquals(
            listOf("ytm:s1", "ytm:s2"),
            InnerTubeParser.parseCollectionPage("UCabc", titledShelfPage(2)).entries.map { it.track.id }
        )
    }

    @Test fun anUnnamedShelfStaysMembershipForAutoPlaylists() {
        val res = Json.parseToJsonElement("""{
          "contents":{"musicShelfRenderer":{"contents":[${row("a1", "Um", true)},${row("a2", "Dois", true)}]}}
        }""").jsonObject
        assertEquals(
            listOf("ytm:a1", "ytm:a2"),
            InnerTubeParser.parseCollectionPage("LM", res, membershipOnly = true).entries.map { it.track.id }
        )
    }

    /**
     * Every playlist page after the first comes with no shelf around it: WEB_REMIX answers a
     * playlist continuation with appendContinuationItemsAction.continuationItems holding the member
     * rows bare. Reading only shelves ended a playlist on its first page — 100 rows, measured
     * against the live service — while the playlist kept going.
     */
    private fun bareContinuationPage(rows: String, trailing: String = "") = Json.parseToJsonElement("""{
      "onResponseReceivedActions":[{"appendContinuationItemsAction":{"continuationItems":[$rows$trailing]}}]
    }""").jsonObject

    @Test fun aPlaylistContinuationWithoutAShelfIsStillMembership() {
        val res = bareContinuationPage(
            rows = listOf(row("p101", "Centésima primeira", true), row("p102", "Centésima segunda", true)).joinToString(","),
            trailing = """,{"continuationItemRenderer":{"continuationEndpoint":{"continuationCommand":{"token":"next"}}}}"""
        )
        assertEquals(
            listOf("ytm:p101", "ytm:p102"),
            InnerTubeParser.parseCollectionPage("PLU9nLMpvFMiE", res, offset = 100, membershipOnly = true).entries.map { it.track.id }
        )
    }

    @Test fun bareRowsThatAreNotMembersAreRefused() {
        // A suggestion offered bare (no playlistItemData) is still an offer, not a member.
        val res = bareContinuationPage(listOf(row("s1", "Sugestão 1", false), row("s2", "Sugestão 2", false)).joinToString(","))
        assertEquals(
            emptyList<String>(),
            InnerTubeParser.parseCollectionPage("PLU9nLMpvFMiE", res, membershipOnly = true).entries.map { it.track.id }
        )
    }

    @Test fun aTitledShelfBesideTheBareRowsIsNotRead() {
        // The action is read row by row, so a suggestions shelf carried alongside never gets in.
        val res = bareContinuationPage(
            rows = row("p101", "Membro", true) + ",",
            trailing = """{"musicShelfRenderer":{"title":{"runs":[{"text":"Sugestões"}]},"contents":[${row("x1", "Sugestão", false)}]}}"""
        )
        assertEquals(
            listOf("ytm:p101"),
            InnerTubeParser.parseCollectionPage("PLU9nLMpvFMiE", res, offset = 100, membershipOnly = true).entries.map { it.track.id }
        )
    }
}
