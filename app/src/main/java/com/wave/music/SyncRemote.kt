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
/**
 * What the sync engine needs from the account.
 *
 * It exists so the controller's sequences — a conflict raised, the account changing while the dialog
 * is open, a read that answers differently twice — can be exercised with a transport that answers on
 * purpose. Five review rounds found data-loss paths that no amount of reading had settled; the tests
 * that can settle them need a seam, and this is it. `SyncRemote` is the only production implementation.
 */
internal interface SyncApi {
    fun requireActive()
    suspend fun rate(videoId: String, liked: Boolean)
    suspend fun artist(channelId: String, follow: Boolean)
    suspend fun album(id: String, like: Boolean)
    suspend fun edit(id: String, action: String, video: String = "", setId: String = "", before: String = ""): String
    suspend fun addVideo(id: String, video: String): String
    suspend fun create(title: String): String
    suspend fun delete(id: String)
    suspend fun read(id: String): ManagedPlaylist
    suspend fun history(videoId: String, playedSeconds: Long)
}

internal class SyncRemote(
    private val client: InnerTubeClient,
    private val grant: SyncSessionGrant,
    private val lease: SyncRequestLease
) : SyncApi {
    private val cookie get() = grant.cookie
    override fun requireActive() = lease.check()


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

    override suspend fun rate(videoId: String, liked: Boolean): Unit = withContext(Dispatchers.IO) {
        val body = buildJsonObject { putJsonObject("target") { put("videoId", videoId) } }
        val res = client.post(if (liked) "like/like" else "like/removelike", body, anonymous = false, cookieOverride = cookie, syncLease = lease.mutation())
        checkSyncResponse(res)
    }

    override suspend fun artist(channelId: String, follow: Boolean): Unit = withContext(Dispatchers.IO) {
        val body = buildJsonObject {
            putJsonArray("channelIds") { add(kotlinx.serialization.json.JsonPrimitive(channelId)) }
        }
        val res = client.post(if (follow) "subscription/subscribe" else "subscription/unsubscribe", body,
            anonymous = false, cookieOverride = cookie, syncLease = lease.mutation())
        checkSyncResponse(res)
    }

    override suspend fun album(id: String, like: Boolean): Unit = withContext(Dispatchers.IO) {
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

    override suspend fun edit(id: String, action: String, video: String, setId: String, before: String): String = withContext(Dispatchers.IO) {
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
    override suspend fun addVideo(id: String, video: String): String = withContext(Dispatchers.IO) {
        val act = buildJsonObject {
            put("action", "ACTION_ADD_VIDEO")
            put("addedVideoId", video)
            put("dedupeOption", "DEDUPE_OPTION_SKIP")
        }
        val res = editPlaylist(id, listOf(act))
        if (res.str("status") != "STATUS_SUCCEEDED") throw IOException("Add video: ${res.str("status") ?: "unconfirmed"}")
        res.findAll("playlistEditVideoAddedResultData").firstOrNull { it.str("videoId") == video }?.str("setVideoId") ?: ""
    }

    override suspend fun create(title: String): String = withContext(Dispatchers.IO) {
        val body = buildJsonObject {
            put("title", title)
            put("privacyStatus", "PRIVATE")
        }
        val res = client.post("playlist/create", body, anonymous = false, cookieOverride = cookie, syncLease = lease.mutation())
        checkSyncResponse(res)
        res.str("playlistId")?.removePrefix("VL")?.takeIf(String::isNotBlank)
            ?: throw IOException("playlistId missing")
    }

    override suspend fun delete(id: String): Unit = withContext(Dispatchers.IO) {
        val body = buildJsonObject { put("playlistId", id) }
        val res = client.post("playlist/delete", body, anonymous = false, cookieOverride = cookie, syncLease = lease.mutation())
        checkSyncResponse(res)
    }

    override suspend fun read(id: String): ManagedPlaylist = withContext(Dispatchers.IO) {
        val pages = client.accountPages(if (id.startsWith("VL")) id else "VL$id", cookie, lease)
        val title = pages.firstNotNullOfOrNull { page ->
            InnerTubeParser.parseCollectionPage(id, page).record.name.takeIf(String::isNotBlank)
        }
        val entries = readPlaylistEntries(pages)
        ManagedPlaylist(title, entries)
    }

    override suspend fun history(videoId: String, playedSeconds: Long): Unit = withContext(Dispatchers.IO) {
        client.registerPlayback(videoId, playedSeconds, cookie, lease)
    }
}

/**
 * Turns the pages of a playlist browse into its membership.
 *
 * Pure on purpose: the shapes that go wrong here — a continuation whose rows arrive with no shelf,
 * a "Suggestions" shelf appended to the playlist, a member row that lost its occurrence id — are the
 * ones that decide whether the engine sees a full playlist or a truncated one, and a truncated one
 * gets applied over the local copy. Fixtures prove them; the network cannot.
 *
 * The browse decides the context, not one page and not a wrapping shelf: the whole answer carries
 * membership when any page does, and from then on a row without an occurrence id is an incomplete
 * answer and fails the read. A browse with no occurrence id anywhere is offered music and
 * contributes nothing.
 *
 * The context used to be decided per page, and a continuation whose rows lost their ids carried no
 * shelf of its own — so an eleven-track playlist read as ten, and the engine deleted the eleventh
 * from the local copy. Selecting the context by page is what let one page look like a short answer.
 */
internal fun readPlaylistEntries(pages: List<JsonObject>): List<ManagedPlaylistEntry> {
    fun occurrenceId(row: JsonObject): String? =
        row.str("playlistItemData", "playlistSetVideoId")?.takeIf { it.isNotBlank() }
            ?: row.findFirst("setVideoId")?.str()?.takeIf { it.isNotBlank() }
    // A titled shelf is offered music, and its rows are the only ones allowed to have no occurrence
    // id on a browse that also carries members. Only the shelf's own title counts: titles are
    // nested, and looking for one anywhere inside threw away shelves that were membership.
    fun offeredRows(page: JsonObject): Set<JsonObject> = page.findAll("musicShelfRenderer")
        .filter { shelf -> (shelf as? JsonObject)?.get("title") != null }
        .flatMap { it.findAll("musicResponsiveListItemRenderer") }
        .toHashSet()
    val browseHoldsMembership = pages.any { page ->
        page.findFirst("musicPlaylistShelfRenderer") != null ||
            page.findAll("musicResponsiveListItemRenderer")
                .filter { it !in offeredRows(page) }
                .any { occurrenceId(it) != null }
    }
    return pages.flatMap { page ->
        val rows = page.findAll("musicResponsiveListItemRenderer")
        val offered = offeredRows(page)
        rows.mapNotNull { row ->
            val sid = occurrenceId(row)
            if (sid == null) {
                if (row in offered) {
                    // Offered music appended to the playlist: never a member.
                    null
                } else if (browseHoldsMembership) {
                    // This browse is this playlist's membership and this row lost its occurrence id:
                    // an incomplete answer, not a shorter playlist. Failing keeps the local copy.
                    throw IOException("Missing playlist entry id")
                } else {
                    null
                }
            } else {
                // A member that cannot be parsed is not an absent track. Dropping it made the page
                // look like a shorter playlist, and the engine then deleted the local copy of a
                // track nobody removed. Failing the read keeps the local copy and retries.
                val song = InnerTubeParser.parseSong(row)
                    ?: throw IOException("Unreadable playlist entry")
                ManagedPlaylistEntry(song.videoId, sid, song)
            }
        }
    }
}
