package com.wave.music

import java.io.ByteArrayOutputStream
import java.io.InputStream
import kotlinx.coroutines.flow.first
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray

internal data class BackupData(
    val playlists: List<Pair<String, List<String>>>,
    val favorites: List<LibraryFavorite>
)

internal object WaveBackup {
    const val MAX_BYTES = 8 * 1024 * 1024
    private const val VERSION = 1

    suspend fun export(dao: LibraryDao): ByteArray {
        val favorites = dao.favorites().first()
        val playlists = dao.playlists().first().map { playlist ->
            playlist.name to dao.entries(playlist.id).first().map { it.snapshot }
        }
        val root = buildJsonObject {
            put("v", VERSION)
            putJsonArray("favorites") {
                favorites.forEach { favorite ->
                    add(buildJsonObject {
                        put("id", favorite.id)
                        if (favorite.snapshot == null) put("snapshot", JsonNull) else put("snapshot", favorite.snapshot)
                    })
                }
            }
            putJsonArray("playlists") {
                playlists.forEach { (name, tracks) ->
                    add(buildJsonObject {
                        put("name", name)
                        putJsonArray("tracks") { tracks.forEach { add(kotlinx.serialization.json.JsonPrimitive(it)) } }
                    })
                }
            }
        }
        return root.toString().toByteArray(Charsets.UTF_8).also { require(it.size <= MAX_BYTES) }
    }

    fun preview(bytes: ByteArray): BackupData {
        require(bytes.size <= MAX_BYTES) { "backup too large" }
        val root = Json.parseToJsonElement(String(bytes, Charsets.UTF_8)).jsonObject
        require(root["v"]?.jsonPrimitive?.int == VERSION) { "unsupported version" }
        val favorites = root.getValue("favorites").jsonArray.map { el ->
            val o = el.jsonObject
            val id = o.getValue("id").jsonPrimitive.content
            val snapEl = o["snapshot"]
            val snapshot = if (snapEl == null || snapEl is JsonNull) null else snapEl.jsonPrimitive.content
            if (snapshot != null) validateSnapshot(snapshot)
            LibraryFavorite(id, snapshot)
        }
        val playlists = root.getValue("playlists").jsonArray.map { el ->
            val o = el.jsonObject
            val name = o.getValue("name").jsonPrimitive.content
            require(name.isNotBlank()) { "invalid playlist name" }
            val tracks = o.getValue("tracks").jsonArray.map { t ->
                val snapshot = t.jsonPrimitive.content
                validateSnapshot(snapshot)
                snapshot
            }
            name to tracks
        }
        return BackupData(playlists, favorites)
    }

    fun readLimited(input: InputStream): ByteArray {
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(16 * 1024)
        while (true) {
            val read = input.read(buffer)
            if (read < 0) break
            require(out.size() + read <= MAX_BYTES) { "backup too large" }
            out.write(buffer, 0, read)
        }
        return out.toByteArray()
    }

    private fun validateSnapshot(snapshot: String) {
        val track = libraryTrack(snapshot)
        val art = track.record.artworkUrl
        if (art != null) require(art.startsWith("https://")) { "artwork must be https" }
        require(track.id.isNotBlank() && !track.id.startsWith("/") && "://" !in track.id) { "invalid id" }
    }

    suspend fun restore(dao: LibraryDao, data: BackupData) {
        val existingFavorites = dao.favorites().first().map { it.id }.toSet()
        data.favorites.forEach { favorite ->
            if (favorite.id !in existingFavorites) dao.insertFavorite(favorite)
        }
        val existing = dao.playlists().first().map { playlist ->
            playlist.name to dao.entries(playlist.id).first().map { it.snapshot }
        }.toMutableList()
        for ((name, tracks) in data.playlists) {
            require(name.isNotBlank())
            if (name to tracks !in existing) {
                dao.createPlaylistWithTracks(name, tracks)
                existing.add(name to tracks)
            }
        }
    }
}
