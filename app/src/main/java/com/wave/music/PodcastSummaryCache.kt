package com.wave.music

import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json

internal class PodcastSummaryCache(private val cacheDir: File) {
    private class Inflight(val epoch: Long, val result: CompletableDeferred<AiPodcastSummary?>)

    private class DirectoryState {
        val publishLock = Mutex()
        val epoch = AtomicLong(0L)
        val inflight = ConcurrentHashMap<String, Inflight>()
    }

    suspend fun read(episodeId: String, languageTag: String): AiPodcastSummary? =
        withContext(Dispatchers.IO) { readFile(entry(episodeId, languageTag)) }

    suspend fun getOrGenerate(
        episodeId: String,
        languageTag: String,
        force: Boolean = false,
        generate: suspend () -> AiPodcastSummary?
    ): AiPodcastSummary? {
        val file = entry(episodeId, languageTag)
        if (!force) {
            withContext(Dispatchers.IO) { readFile(file) }?.let {
                QaAudit.cache("podcast_summary", "disk", true)
                return it
            }
            QaAudit.cache("podcast_summary", "disk", false)
        } else {
            QaAudit.revalidate("podcast_summary")
        }
        val directory = state
        val fileKey = file.absolutePath
        while (true) {
            val epoch = directory.epoch.get()
            val current = directory.inflight[fileKey]
            if (current != null) {
                if (current.epoch == epoch) {
                    QaAudit.shared("podcast_summary")
                    return current.result.await()
                }
                continue
            }
            val result = CompletableDeferred<AiPodcastSummary?>()
            val candidate = Inflight(epoch, result)
            if (directory.inflight.putIfAbsent(fileKey, candidate) != null) continue
            try {
                QaAudit.logical("podcast_summary")
                // Paid generations are bounded globally, but different episodes no longer wait
                // behind an unrelated episode's generation. File publication is the only lock.
                val summary = generationGate.withPermit { generate() }
                if (summary != null && directory.epoch.get() == epoch) {
                    directory.publishLock.withLock {
                        withContext(Dispatchers.IO) { writeFile(file, summary) }
                    }
                }
                result.complete(summary)
                return summary
            } catch (e: CancellationException) {
                result.completeExceptionally(e)
                throw e
            } catch (e: Throwable) {
                result.completeExceptionally(e)
                throw e
            } finally {
                directory.inflight.remove(fileKey, candidate)
            }
        }
    }

    suspend fun clear() {
        val directory = state
        // Invalidate before deleting: an in-flight generation must not publish after this point.
        directory.epoch.incrementAndGet()
        directory.inflight.clear()
        directory.publishLock.withLock {
            withContext(Dispatchers.IO) {
                cacheDir.listFiles().orEmpty().filter { cacheFileName.matches(it.name) }.forEach { it.delete() }
            }
        }
    }

    private val state: DirectoryState
        get() = states.computeIfAbsent(cacheDir.canonicalPath) { DirectoryState() }

    private fun entry(episodeId: String, languageTag: String): File {
        val key = "${episodeId.length}:$episodeId${languageTag.lowercase(Locale.ROOT)}"
        val hash = MessageDigest.getInstance("SHA-256").digest(key.toByteArray())
            .joinToString("") { "%02x".format(it) }
        return File(cacheDir, "summary-v1-$hash.json")
    }

    private fun readFile(file: File): AiPodcastSummary? {
        if (file.length() !in 1L..MAX_ENTRY_BYTES.toLong()) return null
        return try {
            Json.decodeFromString<AiPodcastSummary>(file.readText())
        } catch (_: IOException) {
            null
        } catch (_: SerializationException) {
            null
        }
    }

    private fun writeFile(file: File, summary: AiPodcastSummary) {
        val bytes = Json.encodeToString(AiPodcastSummary.serializer(), summary).toByteArray()
        if (bytes.size > MAX_ENTRY_BYTES) return
        if (!cacheDir.mkdirs() && !cacheDir.isDirectory) return

        val temporary = File(cacheDir, "${file.name}.tmp")
        try {
            cacheDir.listFiles().orEmpty()
                .filter { it.name.endsWith(".tmp") && cacheFileName.matches(it.name) }
                .forEach { it.delete() }
            temporary.writeBytes(bytes)
            Files.move(temporary.toPath(), file.toPath(), ATOMIC_MOVE, REPLACE_EXISTING)
            cacheDir.listFiles().orEmpty()
                .filter { cacheFileName.matches(it.name) && it != file }
                .sortedByDescending { it.lastModified() }
                .drop(MAX_ENTRIES - 1)
                .forEach { it.delete() }
        } catch (_: IOException) {
            // The current summary remains available if the cache cannot be written.
        } finally {
            temporary.delete()
        }
    }

    private companion object {
        const val MAX_ENTRIES = 128
        const val MAX_ENTRY_BYTES = 64 * 1024
        val cacheFileName = Regex("""summary-v\d+-[a-f0-9]{64}\.json(?:\.tmp)?""")
        val states = ConcurrentHashMap<String, DirectoryState>()
        val generationGate = Semaphore(2)
    }
}
