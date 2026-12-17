package com.wave.music

import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

@Serializable
internal data class CachedLibraryRecord(
    val id: String,
    val name: String,
    val artist: String,
    val genre: String,
    val art: String,
    val artworkUrl: String? = null
)

@Serializable
internal data class CachedAccountLibrary(
    val savedAtMs: Long,
    val playlists: List<CachedLibraryRecord>? = null,
    val albums: List<CachedLibraryRecord>? = null,
    val artists: List<CachedLibraryRecord>? = null
)

@Serializable
private data class AccountLibraryCacheEnvelope(
    val version: Int = 1,
    val entries: Map<String, CachedAccountLibrary> = emptyMap()
)

internal fun Record.toCachedLibraryRecord(): CachedLibraryRecord =
    CachedLibraryRecord(id, name, artist, genre, art.name, artworkUrl)

internal fun CachedLibraryRecord.toRecord(): Record =
    Record(
        id = id,
        name = name,
        artist = artist,
        genre = genre,
        art = runCatching { ArtKey.valueOf(art) }.getOrDefault(ArtKey.Night),
        artworkUrl = artworkUrl
    )

/**
 * Small on-device cache for the account library sections that are expensive to rebuild on every
 * cold start. It stores only public catalog metadata already visible in the app, never cookies.
 */
internal class AccountLibraryCache(private val file: File) {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    suspend fun read(key: String): CachedAccountLibrary? = withContext(Dispatchers.IO) {
        runCatching { loadEnvelope().entries[key] }.getOrNull()
    }

    suspend fun write(key: String, entry: CachedAccountLibrary) = withContext(Dispatchers.IO) {
        runCatching {
            val envelope = loadEnvelope()
            val entries = LinkedHashMap(envelope.entries)
            entries[key] = entry
            val trimmed = entries.entries
                .sortedByDescending { it.value.savedAtMs }
                .take(MAX_ENTRIES)
                .associate { it.key to it.value }
            val payload = json.encodeToString(AccountLibraryCacheEnvelope(version = 1, entries = trimmed))
            file.parentFile?.mkdirs()
            val temp = File(file.parentFile, "${file.name}.tmp")
            temp.writeText(payload)
            if (!temp.renameTo(file)) {
                file.writeText(payload)
                temp.delete()
            }
        }
    }

    fun isFresh(entry: CachedAccountLibrary, nowMs: Long = System.currentTimeMillis()): Boolean =
        nowMs - entry.savedAtMs in 0..TTL_MS

    private fun loadEnvelope(): AccountLibraryCacheEnvelope {
        if (!file.isFile) return AccountLibraryCacheEnvelope()
        return runCatching {
            json.decodeFromString<AccountLibraryCacheEnvelope>(file.readText())
        }.getOrDefault(AccountLibraryCacheEnvelope())
    }

    companion object {
        const val TTL_MS = 30L * 60L * 1_000L
        private const val MAX_ENTRIES = 4
    }
}
