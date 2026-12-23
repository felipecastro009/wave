package com.wave.music

import androidx.room.Dao
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Transaction
import kotlinx.coroutines.flow.Flow

internal const val FOLDER_KEY_LOCAL_PREFIX = "local:"
internal const val FOLDER_KEY_YTM_PREFIX = "ytm:"

internal fun localPlaylistFolderKey(id: Long): String = "$FOLDER_KEY_LOCAL_PREFIX$id"

internal fun ytmPlaylistFolderKey(rawId: String): String =
    "$FOLDER_KEY_YTM_PREFIX${rawId.trim().removePrefix("VL")}"

/** Canonicalises any stored or incoming playlist reference so VL-prefix drift can never happen. */
internal fun normalizeFolderPlaylistKey(raw: String): String {
    val trimmed = raw.trim()
    return when {
        trimmed.startsWith(FOLDER_KEY_LOCAL_PREFIX) -> trimmed
        trimmed.startsWith(FOLDER_KEY_YTM_PREFIX) ->
            ytmPlaylistFolderKey(trimmed.removePrefix(FOLDER_KEY_YTM_PREFIX))
        trimmed.all { it.isDigit() } && trimmed.isNotEmpty() ->
            "$FOLDER_KEY_LOCAL_PREFIX$trimmed"
        else -> ytmPlaylistFolderKey(trimmed)
    }
}

internal fun extractLocalPlaylistId(key: String): Long? =
    key.takeIf { it.startsWith(FOLDER_KEY_LOCAL_PREFIX) }
        ?.removePrefix(FOLDER_KEY_LOCAL_PREFIX)
        ?.toLongOrNull()

internal fun extractYtmPlaylistId(key: String): String? =
    key.takeIf { it.startsWith(FOLDER_KEY_YTM_PREFIX) }
        ?.removePrefix(FOLDER_KEY_YTM_PREFIX)
        ?.removePrefix("VL")
        ?.takeIf(String::isNotBlank)

/** Local folder metadata scoped to the active account; never mutates YouTube Music. */
@Entity(
    tableName = "playlist_folders",
    indices = [Index(value = ["accountScope", "position"])]
)
internal data class PlaylistFolderRow(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val accountScope: String,
    val name: String,
    val position: Int = 0,
    val createdAtMs: Long = 0
)

/** Folder membership row; deleting the folder cascades here without touching playlists. */
@Entity(
    tableName = "playlist_folder_items",
    primaryKeys = ["folderId", "playlistKey"],
    foreignKeys = [
        ForeignKey(
            entity = PlaylistFolderRow::class,
            parentColumns = ["id"],
            childColumns = ["folderId"],
            onDelete = ForeignKey.CASCADE
        )
    ],
    indices = [Index("folderId")]
)
internal data class PlaylistFolderItemRow(
    val folderId: Long,
    val playlistKey: String,
    val position: Int = 0
)

internal sealed interface FolderMember {
    val key: String

    data class Local(override val key: String, val playlist: LocalPlaylist) : FolderMember
    data class Remote(override val key: String, val record: Record) : FolderMember
    data class Missing(override val key: String) : FolderMember
}

internal data class PlaylistFolderView(
    val id: Long,
    val name: String,
    val position: Int,
    val memberKeys: List<String>
)

internal fun resolveFolderMembers(
    memberKeys: List<String>,
    localPlaylists: List<LocalPlaylist>,
    ytmPlaylists: List<Record>
): List<FolderMember> {
    val localByKey = localPlaylists.associateBy { localPlaylistFolderKey(it.id) }
    val ytmByKey = ytmPlaylists.associateBy { ytmPlaylistFolderKey(it.id) }
    return memberKeys.map { raw ->
        val key = normalizeFolderPlaylistKey(raw)
        localByKey[key]?.let { FolderMember.Local(key, it) }
            ?: ytmByKey[key]?.let { FolderMember.Remote(key, it) }
            ?: FolderMember.Missing(key)
    }
}

internal fun reorderFolderKeys(keys: List<String>, fromKey: String, toKey: String): List<String> {
    val normalized = keys.map(::normalizeFolderPlaylistKey)
    val from = normalizeFolderPlaylistKey(fromKey)
    val to = normalizeFolderPlaylistKey(toKey)
    val fromIdx = normalized.indexOf(from)
    val toIdx = normalized.indexOf(to)
    if (fromIdx < 0 || toIdx < 0 || fromIdx == toIdx) return normalized
    return normalized.toMutableList().apply {
        add(toIdx, removeAt(fromIdx))
    }
}

internal fun moveFolderKeyByOffset(keys: List<String>, key: String, delta: Int): List<String> {
    val normalized = keys.map(::normalizeFolderPlaylistKey)
    val idx = normalized.indexOf(normalizeFolderPlaylistKey(key))
    if (idx < 0) return normalized
    val target = (idx + delta).coerceIn(0, normalized.lastIndex)
    if (target == idx) return normalized
    return normalized.toMutableList().apply {
        add(target, removeAt(idx))
    }
}

@Dao
internal abstract class PlaylistFolderDao {
    @Query("SELECT * FROM playlist_folders WHERE accountScope = :accountScope ORDER BY position, id")
    abstract fun observeFolders(accountScope: String): Flow<List<PlaylistFolderRow>>

    @Query(
        "SELECT i.* FROM playlist_folder_items i " +
            "INNER JOIN playlist_folders f ON f.id = i.folderId " +
            "WHERE f.accountScope = :accountScope " +
            "ORDER BY i.folderId, i.position, i.playlistKey"
    )
    abstract fun observeFolderItems(accountScope: String): Flow<List<PlaylistFolderItemRow>>

    @Query("SELECT COALESCE(MAX(position), -1) + 1 FROM playlist_folders WHERE accountScope = :accountScope")
    abstract suspend fun nextFolderPosition(accountScope: String): Int

    @Insert
    abstract suspend fun insertFolder(folder: PlaylistFolderRow): Long

    @Query("UPDATE playlist_folders SET name = :name WHERE id = :folderId")
    abstract suspend fun renameFolder(folderId: Long, name: String)

    @Query("DELETE FROM playlist_folders WHERE id = :folderId")
    abstract suspend fun deleteFolder(folderId: Long)

    @Query("SELECT playlistKey FROM playlist_folder_items WHERE folderId = :folderId ORDER BY position, playlistKey")
    abstract suspend fun readFolderKeys(folderId: Long): List<String>

    @Query("DELETE FROM playlist_folder_items WHERE folderId = :folderId")
    abstract suspend fun clearFolderItems(folderId: Long)

    @Query("DELETE FROM playlist_folder_items WHERE folderId = :folderId AND playlistKey = :playlistKey")
    abstract suspend fun deleteFolderItem(folderId: Long, playlistKey: String)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    abstract suspend fun insertFolderItem(item: PlaylistFolderItemRow)

    @Transaction
    open suspend fun createFolder(accountScope: String, name: String, createdAtMs: Long): Long {
        val clean = name.trim()
        require(clean.isNotEmpty())
        val position = nextFolderPosition(accountScope)
        return insertFolder(
            PlaylistFolderRow(
                accountScope = accountScope,
                name = clean,
                position = position,
                createdAtMs = createdAtMs
            )
        )
    }

    @Transaction
    open suspend fun replaceFolderMembers(folderId: Long, keys: List<String>) {
        val normalized = keys.map(::normalizeFolderPlaylistKey).distinct()
        clearFolderItems(folderId)
        normalized.forEachIndexed { index, key ->
            insertFolderItem(PlaylistFolderItemRow(folderId = folderId, playlistKey = key, position = index))
        }
    }

    @Transaction
    open suspend fun reorderMembers(folderId: Long, fromKey: String, toKey: String) {
        val current = readFolderKeys(folderId)
        val reordered = reorderFolderKeys(current, fromKey, toKey)
        if (reordered != current) replaceFolderMembers(folderId, reordered)
    }

    @Transaction
    open suspend fun moveMember(folderId: Long, key: String, delta: Int) {
        val current = readFolderKeys(folderId)
        val reordered = moveFolderKeyByOffset(current, key, delta)
        if (reordered != current) replaceFolderMembers(folderId, reordered)
    }
}
