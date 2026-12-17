package com.wave.music

import kotlinx.serialization.json.Json
import java.io.File
import java.io.FileOutputStream

/**
 * Short, serialized filesystem commit owner for the offline manifest.
 *
 * Streaming and network never hold this lock. A commit writes a durable temp file, validates the
 * rename, and publishes to memory only after the manifest is durable. A failed write/rename leaves
 * the previous manifest intact and returns false to the caller.
 */
internal class OfflineManifestStore(
    private val dir: File,
    private val json: Json = Json { ignoreUnknownKeys = true },
    private val writeText: (File, String) -> Unit = ::writeDurably,
    private val rename: (File, File) -> Boolean = { from, to -> from.renameTo(to) }
) {
    val audioDir: File = File(dir, "audio")
    val manifestFile: File = File(dir, "offline_tracks.json")
    private val tempFile: File = File(dir, "offline_tracks.json.tmp")
    private val safeName = Regex("^dl_[0-9a-f]{24}\\.(m4a|webm|flac|mp3|ogg|wav|mp4)$")

    fun safeAudioFile(fileName: String): File? {
        if (!safeName.matches(fileName)) return null
        val candidate = File(audioDir, fileName).canonicalFile
        return candidate.takeIf { it.parentFile == audioDir.canonicalFile }
    }

    fun load(): List<OfflineTrackRecord> {
        if (!manifestFile.isFile) return emptyList()
        val parsed = runCatching {
            json.decodeFromString<List<OfflineTrackRecord>>(manifestFile.readText())
        }.getOrDefault(emptyList())
        return parsed.filter { rec -> safeAudioFile(rec.fileName)?.isFile == true }
    }

    fun persist(records: List<OfflineTrackRecord>): Boolean {
        val tempDeleted = try {
            writeText(tempFile, json.encodeToString(records))
            if (!rename(tempFile, manifestFile)) {
                tempFile.delete()
                false
            } else true
        } catch (_: Exception) {
            tempFile.delete()
            false
        }
        return tempDeleted
    }

    /** Owner-only startup cleanup; the media browser uses OfflineDownloadManager.readOnlyRecords. */
    fun cleanupParts() {
        audioDir.listFiles()?.filter { it.name.endsWith(".part") }?.forEach { it.delete() }
    }

    /** Files without a manifest record are garbage; keep active downloads' .part files out of this. */
    fun reconcileOrphans(records: List<OfflineTrackRecord>) {
        val referenced = records.mapTo(mutableSetOf(), OfflineTrackRecord::fileName)
        audioDir.listFiles()
            ?.filter { it.name.startsWith("dl_") && !it.name.endsWith(".part") && it.name !in referenced }
            ?.forEach { it.delete() }
    }

    private companion object {
        fun writeDurably(file: File, text: String) {
            val bytes = text.toByteArray()
            FileOutputStream(file).use { stream ->
                stream.write(bytes)
                stream.flush()
                stream.fd.sync()
            }
        }
    }
}
