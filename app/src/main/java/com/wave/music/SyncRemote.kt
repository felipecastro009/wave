package com.wave.music

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import java.io.IOException

internal data class ManagedPlaylistEntry(
    val videoId: String,
    val setVideoId: String,
    val song: YtmSong
)

internal data class ManagedPlaylist(
    val title: String?,
    val entries: List<ManagedPlaylistEntry>
)

/**
 * Authenticated remote mutations used by the persistent sync outbox. Unlike the read-oriented
 * catalog helpers, every method here throws on a failed or ambiguous response so the outbox can
 * retry or report a real failure instead of treating HTTP 200 as confirmation.
 */
internal class SyncRemote(
    private val client: InnerTubeClient,
    private val grant: SyncSessionGrant,
    private val lease: SyncRequestLease
) {
    private val cookie get() = grant.cookie
    internal fun requireActive() = lease.check()


    private suspend fun browse(id: String, params: String? = null): JsonObject {
        val body = buildJsonObject {
            put("browseId", id)
            if (params != null) put("params", params)
        }
        val res = client.post("browse", body, anonymous = false, cookieOverride = cookie, syncLease = lease)
        checkSyncResponse(res)
        return res
    }

    private suspend fun editPlaylist(playlistId: String, actions: List<JsonObject>): JsonObject {
        val body = buildJsonObject {
            put("playlistId", playlistId)
            putJsonArray("actions") { actions.forEach { add(it) } }
        }
        val actionNames = actions.joinToString(",") { it.str("action") ?: "?" }
        val res = try {
            client.post("browse/edit_playlist", body, anonymous = false, cookieOverride = cookie, validate = false, syncLease = lease.mutation())
        } catch (e: SyncExpired) {
            throw e
        } catch (e: IOException) {
            throw IOException("Playlist edit $actionNames: ${e.message}", e)
        }
        checkSyncResponse(res)
        return res
    }

    suspend fun rate(videoId: String, liked: Boolean): Unit = withContext(Dispatchers.IO) {
        val body = buildJsonObject { putJsonObject("target") { put("videoId", videoId) } }
        val res = client.post(if (liked) "like/like" else "like/removelike", body, anonymous = false, cookieOverride = cookie, syncLease = lease.mutation())
        checkSyncResponse(res)
    }

    suspend fun artist(channelId: String, follow: Boolean): Unit = withContext(Dispatchers.IO) {
        val body = buildJsonObject {
            putJsonArray("channelIds") { add(kotlinx.serialization.json.JsonPrimitive(channelId)) }
        }
        val res = client.post(if (follow) "subscription/subscribe" else "subscription/unsubscribe", body,
            anonymous = false, cookieOverride = cookie, syncLease = lease.mutation())
        checkSyncResponse(res)
    }

    suspend fun album(id: String, like: Boolean): Unit = withContext(Dispatchers.IO) {
        val playlistId = if (id.startsWith("OLAK5uy_")) id else {
            val res = browse(id)
            val header = res.findFirst("musicResponsiveHeaderRenderer") ?: res.findFirst("musicDetailHeaderRenderer")
            (header?.findAll("watchPlaylistEndpoint").orEmpty() +
                res.findFirst("musicShelfRenderer").findAll("watchEndpoint"))
                .mapNotNull { it.str("playlistId") }.firstOrNull { it.startsWith("OLAK5uy_") }
                ?: throw IOException("Album playlist missing")
        }
        val body = buildJsonObject { putJsonObject("target") { put("playlistId", playlistId) } }
        val r = client.post(if (like) "like/like" else "like/removelike", body, anonymous = false, cookieOverride = cookie, syncLease = lease.mutation())
        checkSyncResponse(r)
    }

    suspend fun edit(id: String, action: String, video: String = "", setId: String = "", before: String = ""): String = withContext(Dispatchers.IO) {
        val act = buildJsonObject {
            when (action) {
                "add" -> {
                    put("action", "ACTION_ADD_VIDEO")
                    put("addedVideoId", video)
                    // Existing occurrences must not turn a deliberate duplicate into STATUS_FAILED.
                    put("dedupeOption", "DEDUPE_OPTION_SKIP")
                }
                "remove" -> {
                    put("action", "ACTION_REMOVE_VIDEO")
                    put("removedVideoId", video)
                    put("setVideoId", setId)
                }
                "move" -> {
                    put("action", "ACTION_MOVE_VIDEO_BEFORE")
                    put("setVideoId", setId)
                    if (before.isBlank()) put("movedSetVideoIdSuccessor", JsonNull)
                    else put("movedSetVideoIdSuccessor", before)
                }
                "rename" -> {
                    put("action", "ACTION_SET_PLAYLIST_NAME")
                    put("playlistName", video)
                }
                else -> throw IOException("unknown action $action")
            }
        }
        val res = editPlaylist(id, listOf(act))
        if (res.str("status") != "STATUS_SUCCEEDED") {
            throw IOException("Edit $action: ${res.str("status") ?: "unconfirmed"}")
        }
        if (action == "add") {
            res.findAll("playlistEditVideoAddedResultData").firstOrNull { it.str("videoId") == video }?.str("setVideoId")
                ?: res.findAll("playlistEditVideoAddedResultData").firstOrNull()?.str("setVideoId")
                ?: ""
        } else ""
    }

    /**
     * Adds one video and returns its new setVideoId, or a blank string when the playlist already
     * held it and the server skipped the duplicate. Only an added-video result naming this very
     * video confirms the write: a bare STATUS_SUCCEEDED — the duplicate path, or a response that
     * edits something else — is not proof that this track now belongs to the playlist.
     */
    suspend fun addVideo(id: String, video: String): String = withContext(Dispatchers.IO) {
        val act = buildJsonObject {
            put("action", "ACTION_ADD_VIDEO")
            put("addedVideoId", video)
            put("dedupeOption", "DEDUPE_OPTION_SKIP")
        }
        val res = editPlaylist(id, listOf(act))
        if (res.str("status") != "STATUS_SUCCEEDED") throw IOException("Add video: ${res.str("status") ?: "unconfirmed"}")
        res.findAll("playlistEditVideoAddedResultData").firstOrNull { it.str("videoId") == video }?.str("setVideoId") ?: ""
    }

    suspend fun create(title: String): String = withContext(Dispatchers.IO) {
        val body = buildJsonObject {
            put("title", title)
            put("privacyStatus", "PRIVATE")
        }
        val res = client.post("playlist/create", body, anonymous = false, cookieOverride = cookie, syncLease = lease.mutation())
        checkSyncResponse(res)
        res.str("playlistId")?.removePrefix("VL")?.takeIf(String::isNotBlank)
            ?: throw IOException("playlistId missing")
    }

    suspend fun delete(id: String): Unit = withContext(Dispatchers.IO) {
        val body = buildJsonObject { put("playlistId", id) }
        val res = client.post("playlist/delete", body, anonymous = false, cookieOverride = cookie, syncLease = lease.mutation())
        checkSyncResponse(res)
    }

    suspend fun read(id: String): ManagedPlaylist = withContext(Dispatchers.IO) {
        val pages = client.accountPages(if (id.startsWith("VL")) id else "VL$id", cookie, lease)
        val title = pages.firstNotNullOfOrNull { page ->
            InnerTubeParser.parseCollectionPage(id, page).record.name.takeIf(String::isNotBlank)
        }
        val entries = pages.flatMap { page ->
            // Members live in the playlist shelf; every other shelf in the response is offered
            // music, and a suggestion has no occurrence id of its own. Reading every row appended
            // the suggestions to the membership and then failed on them.
            //
            // A continuation page has no shelf wrapper at all — its rows come straight from
            // `continuationContents`/`appendContinuationItemsAction`. Reading only the shelf made
            // every page after the first look empty, so a long playlist read as its first page and
            // the engine deleted the rest of the local copy. Without a shelf, the page is the
            // playlist: read every row of it.
            //
            // A *titled* shelf is not membership. YouTube Music answers a playlist's continuation
            // with the titled "Suggestions" shelf alone, and those rows carry no occurrence id of
            // their own, so reading them failed the whole sync with "Missing playlist entry id".
            // The catalog parser already draws this line; this reader has to draw it too.
            //
            // Only the shelf's own title counts: looking for a title anywhere inside it found one
            // nested in a descendant and threw away a shelf that was membership. And a page that
            // carries its rows beside a titled shelf keeps them — dropping the whole page because a
            // suggestion shelf shares it is how 20 entries of a long playlist went missing.
            val owned = page.findFirst("musicPlaylistShelfRenderer")
                ?: page.findAll("musicShelfRenderer").firstOrNull { shelf -> (shelf as? JsonObject)?.get("title") == null }
            val suggestions = page.findAll("musicShelfRenderer")
                .filter { shelf -> (shelf as? JsonObject)?.get("title") != null }
                .flatMap { it.findAll("musicResponsiveListItemRenderer") }
            val rows = if (owned != null) {
                owned.findAll("musicResponsiveListItemRenderer")
            } else if (suggestions.isEmpty()) {
                page.findAll("musicResponsiveListItemRenderer")
            } else {
                page.findAll("musicResponsiveListItemRenderer").filter { it !in suggestions }
            }
            rows
                .filter { it.obj("playlistItemData") != null }
                .map { row ->
                    // A row that cannot be parsed is not an absent track. Dropping it made the page
                    // look like a shorter playlist, and the engine then deleted the local copy of a
                    // track nobody removed. Failing the read keeps the local copy and retries.
                    val song = InnerTubeParser.parseSong(row)
                        ?: throw IOException("Unreadable playlist entry")
                    val sid = row.str("playlistItemData", "playlistSetVideoId")
                        ?: row.findFirst("setVideoId")?.str()?.takeIf { it.isNotBlank() }
                        ?: throw IOException("Missing playlist entry id")
                    ManagedPlaylistEntry(song.videoId, sid, song)
                }
        }
        ManagedPlaylist(title, entries)
    }

    suspend fun history(videoId: String): Unit = withContext(Dispatchers.IO) {
        client.registerPlayback(videoId, cookie, lease)
    }
}
