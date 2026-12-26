package com.wave.music

import android.content.Context
import android.net.Uri
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

@Serializable
internal data class OfflineTrackRecord(
    val trackId: String,
    val fileName: String,
    val sizeBytes: Long,
    val snapshotJson: String,
    val downloadedAt: Long,
    val mimeType: String? = null,
    val formatName: String? = null,
    val qualityName: String? = null,
    val providerId: String? = null,
    /**
     * Who asked for this file: `likes_offline` when the collection batch produced it, null when the
     * person did. Persisted, because the decision it feeds — removing the file when the account
     * refuses the like — outlives the process that downloaded it. Held only in memory, the record
     * was empty after a restart, so a refused like kept its file, and a like the batch queued and
     * never downloaded could take a manual download with it.
     */
    val origin: String? = null,
    val recordingId: String? = null,
    val bitrateKbps: Int = 0,
    val downloadAllowed: Boolean = true,
    val status: String = "complete"
)

/**
 * What a stopped batch still owes its owner: the tracks from [from] that were not attempted and are
 * still worth attempting.
 *
 * A cancelled track is not work left over, and neither is one that already has a file. Handing them
 * back made a deliberately cancelled batch come back on its own at the next Wi-Fi — and by then the
 * queue was empty, so cancelling again cancelled nothing.
 *
 * Pure on purpose: the rule is the whole point, and it is testable without a network.
 */
internal fun leftoverAfterBatch(
    ordered: List<Track>,
    from: Int,
    isDownloaded: (String) -> Boolean,
    isCancelled: (String) -> Boolean
): List<Track> = ordered.drop(from).filter {
    it.available && !isDownloaded(it.id) && !isCancelled(it.id)
}

/**
 * Manages real offline audio downloads stored under `filesDir/audio/` (which is whitelisted by [Media3Transport]).
 * Downloads write atomically to a `.part` file before renaming so corrupt/partial files are never played.
 */
internal class OfflineDownloadManager(context: Context) {
    private val appContext = context.applicationContext
    private val storage = OfflineManifestStore(appContext.filesDir)
    private val audioDir = storage.audioDir.apply { mkdirs() }
    private val commitLock = Any()
    private val http = OkHttpClient.Builder()
        .waveNetwork("downloads")
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .followRedirects(true)
        .followSslRedirects(false)
        .qaAudit()
        .build()

    private val MAX_DOWNLOAD_BYTES = 250L * 1024L * 1024L

    private fun safeAudioFile(fileName: String): File? = storage.safeAudioFile(fileName)

    private fun isAllowedDownloadUrl(raw: String): Boolean {
        val parsed = raw.toHttpUrlOrNull() ?: return false
        if (parsed.scheme != "https") return false
        val host = parsed.host.lowercase(java.util.Locale.ROOT)
        return host == "googlevideo.com" || host.endsWith(".googlevideo.com")
    }

    @Volatile private var loaded = false
    private val _records = MutableStateFlow<Map<String, OfflineTrackRecord>>(emptyMap())
    private val _downloadedIds = MutableStateFlow<Set<String>>(emptySet())
    val downloadedIds = _downloadedIds.asStateFlow()

    /**
     * Loads the manifest and cleans orphaned parts off the construction path. The media browser
     * never constructs this owner; playback paths call ensureLoaded before resolving a local file.
     */
    suspend fun ensureLoaded() {
        if (loaded) return
        withContext(Dispatchers.IO) {
            synchronized(commitLock) {
                if (loaded) return@synchronized
                val records = storage.load().associateBy(OfflineTrackRecord::trackId)
                // The owner runs only at Activity/ViewModel startup; the media browser never constructs it.
                storage.cleanupParts()
                storage.reconcileOrphans(records.values.toList())
                applyRecords(records)
                loaded = true
            }
        }
    }

    fun isLoaded(): Boolean = loaded

    private val _downloading = MutableStateFlow<Map<String, Float>>(emptyMap())
    val downloading = _downloading.asStateFlow()

    private val _progress = MutableStateFlow<Map<String, DownloadProgress>>(emptyMap())
    /** Bytes written and expected total per track being downloaded. */
    val progress = _progress.asStateFlow()

    private val control = DownloadControl()
    private val activeCalls = java.util.concurrent.ConcurrentHashMap<String, okhttp3.Call>()
    @Volatile private var running = 0

    private val _paused = MutableStateFlow(false)
    /** True while downloads wait between range chunks; they resume with the next Range request, not from zero. */
    val paused = _paused.asStateFlow()

    fun isDownloading(trackId: String) = trackId in _downloading.value

    /** Cancels the downloads of [trackIds], running or queued; a running one drops its `.part` file. */
    fun cancel(trackIds: Collection<String>) {
        if (running == 0) return
        control.cancel(trackIds)
        trackIds.forEach { activeCalls[it]?.cancel() }
    }

    fun setPaused(paused: Boolean) {
        control.paused = paused
        _paused.value = paused
    }

    /** Ends one download run; a pause never outlives the last run, so the next download starts unpaused. */
    private fun endRun() {
        if (--running == 0) setPaused(false)
    }

    private fun report(trackId: String, bytes: Long, total: Long) {
        val state = DownloadProgress(bytes, total)
        _progress.update { it + (trackId to state) }
        _downloading.update { it + (trackId to (state.fraction ?: 0f).coerceIn(0.02f, 0.99f)) }
    }

    private val _totalBytes = MutableStateFlow(0L)
    val totalBytes = _totalBytes.asStateFlow()

    private val _tracks = MutableStateFlow(emptyList<Track>())
    val tracks = _tracks.asStateFlow()

    private fun safeFileName(trackId: String, source: ResolvedAudioSource? = null): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(trackId.toByteArray())
        val hex = digest.joinToString("") { "%02x".format(it) }.take(24)
        val mime = source?.mimeType.orEmpty().lowercase()
        val extension = when {
            "flac" in mime || source?.format == AudioFileFormat.FLAC -> "flac"
            "webm" in mime || "opus" in mime || source?.format == AudioFileFormat.OPUS -> "webm"
            "wav" in mime || source?.format == AudioFileFormat.WAV -> "wav"
            "mpeg" in mime || "mp3" in mime || source?.format == AudioFileFormat.MP3 -> "mp3"
            "ogg" in mime || source?.format == AudioFileFormat.VORBIS -> "ogg"
            else -> "m4a"
        }
        return "dl_$hex.$extension"
    }

    private fun parseTracks(map: Map<String, OfflineTrackRecord>): List<Track> =
        map.values.sortedByDescending(OfflineTrackRecord::downloadedAt).mapNotNull { rec ->
            runCatching { libraryTrack(rec.snapshotJson) }.getOrNull()
        }

    private fun applyRecords(map: Map<String, OfflineTrackRecord>) {
        _records.value = map
        _downloadedIds.value = map.keys
        _totalBytes.value = map.values.sumOf(OfflineTrackRecord::sizeBytes)
        _tracks.value = parseTracks(map)
    }

    private fun publish(map: Map<String, OfflineTrackRecord>): Boolean {
        if (!storage.persist(map.values.toList())) return false
        applyRecords(map)
        return true
    }

    fun record(trackId: String): OfflineTrackRecord? = _records.value[trackId]

    fun localUri(trackId: String): String? {
        val rec = _records.value[trackId] ?: return null
        val file = safeAudioFile(rec.fileName) ?: return null
        return if (file.isFile && file.length() > 0L) Uri.fromFile(file).toString() else null
    }

    fun isDownloaded(trackId: String): Boolean = localUri(trackId) != null

    suspend fun download(track: Track, resolveStreamUrl: suspend (Track) -> String?): Boolean =
        downloadInternal(track, { true }, null) { candidate ->
            urlOnlySource(candidate, resolveStreamUrl(candidate))
        }

    /** A bare URL from a resolver, shaped into the source a download needs. */
    private fun urlOnlySource(track: Track, url: String?): ResolvedAudioSource? =
        url?.takeIf(String::isNotBlank)?.let {
            ResolvedAudioSource(
                trackId = track.id,
                uri = it,
                provider = AudioSourceId.YouTubeMusic,
                isLocal = false,
                downloadAllowed = true
            )
        }

    suspend fun downloadResolved(
        track: Track,
        gate: () -> Boolean = { true },
        origin: String? = null,
        resolveSource: suspend (Track) -> ResolvedAudioSource?
    ): Boolean = downloadInternal(track, gate, origin, resolveSource = resolveSource)

    /**
     * [gate] is checked between chunks, not only between tracks: a 512 KB chunk is small enough to
     * stop at, and the whole track used to be fetched over whatever connection replaced the Wi-Fi
     * mid-flight. It travels with the call — one download, one connection policy. Held as a field of
     * the singleton instead, two calls running at once overwrote each other's rule: a liked-collection
     * batch on Wi-Fi switched to mobile data the moment a manual download started, and a manual
     * download was aborted by a rule that was never about it.
     */
    private suspend fun downloadInternal(
        track: Track,
        gate: () -> Boolean,
        origin: String?,
        /**
         * Whether leaving the download clears its cancellation mark.
         *
         * A single download answers for itself, so it takes its own mark with it. A batch must not:
         * the mark is what [leftoverAfterBatch] reads a moment later to decide that a track the
         * person cancelled is not work left over. Cleared here, the track came back in the deferred
         * list and was downloaded at the next Wi-Fi — the whole point of the filter.
         */
        clearCancellationOnExit: Boolean = true,
        resolveSource: suspend (Track) -> ResolvedAudioSource?
    ): Boolean {
        ensureLoaded()
        if (isDownloaded(track.id)) return true
        if (track.id in _downloading.value) return false
        _downloading.update { it + (track.id to 0f) }
        _progress.update { it + (track.id to DownloadProgress(0L, 0L)) }
        running++
        return try {
            withContext(Dispatchers.IO) {
                val startedAtMs = System.currentTimeMillis()
                val source = resolveSource(track)
                val url = source?.uri
                if (source == null || url.isNullOrBlank() || !source.downloadAllowed ||
                    source.provider != AudioSourceId.YouTubeMusic || !isAllowedDownloadUrl(url)
                ) {
                    // One line per refusal, with the reason: a download that fails in silence is the
                    // only state the card cannot describe, and the device is where it happens.
                    debugLog {
                        "download rejected id=${track.id.hashCode()} reason=" + when {
                            source == null -> "no_source"
                            url.isNullOrBlank() -> "no_url"
                            !source.downloadAllowed -> "download_disallowed"
                            source.provider != AudioSourceId.YouTubeMusic -> "provider=${source.provider.key}"
                            else -> "url_host"
                        }
                    }
                    return@withContext false
                }
                val targetName = safeFileName(track.id, source)
                val partFile = File(audioDir, "$targetName.part")
                val finalFile = safeAudioFile(targetName) ?: return@withContext false
                if (partFile.exists()) partFile.delete()
                var promoted = false
                try {
                    val chunkBytes = 512L * 1024L
                    var offset = 0L
                    var totalBytesExpected = -1L
                    var success = false

                    FileOutputStream(partFile).use { output ->
                        val buf = ByteArray(16 * 1024)
                        while (offset < MAX_DOWNLOAD_BYTES) {
                            // Pause waits here, between chunks: the next chunk continues with a Range from [offset].
                            // The coroutine's own cancellation, not only the manager's flag: when the
                            // model is destroyed its scope is cancelled and nobody calls `cancel`,
                            // so a track went on being downloaded and written after the owner was
                            // gone. Checked between chunks, which is where it can still stop.
                            kotlinx.coroutines.currentCoroutineContext().ensureActive()
                            while (control.paused && !control.isCancelled(track.id)) delay(200L)
                            if (control.isCancelled(track.id)) break
                            // The connection this download was allowed to spend has changed. Stop
                            // here and let the caller tell an interrupted track from a refused one.
                            if (!gate()) { break }
                            val rangeEnd = if (totalBytesExpected > 0L) {
                                minOf(offset + chunkBytes - 1L, totalBytesExpected - 1L)
                            } else {
                                offset + chunkBytes - 1L
                            }
                            val req = Request.Builder()
                                .url(url)
                                .header("Range", "bytes=$offset-$rangeEnd")
                                .build()
                            val call = http.newCall(req).also { activeCalls[track.id] = it }
                            val status = call.execute().use { resp ->
                                if (!isAllowedDownloadUrl(resp.request.url.toString())) {
                                    debugLog { "download redirected_out id=${track.id.hashCode()}" }
                                    return@use -1
                                }
                                if (!resp.isSuccessful && resp.code != 206) {
                                    debugLog { "download http=${resp.code} id=${track.id.hashCode()}" }
                                    return@use -1
                                }
                                if (resp.code == 206 && totalBytesExpected <= 0L) {
                                    val cr = resp.header("Content-Range").orEmpty()
                                    totalBytesExpected = cr.substringAfter('/', "").toLongOrNull() ?: -1L
                                    if (totalBytesExpected > MAX_DOWNLOAD_BYTES) return@use -1
                                } else if (resp.code == 200) {
                                    totalBytesExpected = resp.body.contentLength()
                                    if (totalBytesExpected > MAX_DOWNLOAD_BYTES) return@use -1
                                }
                                var chunkWritten = 0L
                                var lastProgressEmitMs = 0L
                                resp.body.byteStream().use { input ->
                                    var read = input.read(buf)
                                    while (read >= 0) {
                                        if (offset + read > MAX_DOWNLOAD_BYTES) return@use -1
                                        output.write(buf, 0, read)
                                        chunkWritten += read
                                        offset += read
                                        val nowMs = System.currentTimeMillis()
                                        if (nowMs - lastProgressEmitMs >= 120L || (totalBytesExpected > 0L && offset >= totalBytesExpected)) {
                                            lastProgressEmitMs = nowMs
                                            report(track.id, offset, totalBytesExpected)
                                        }
                                        read = input.read(buf)
                                    }
                                }
                                if (resp.code == 200 || chunkWritten == 0L) 1 else 0
                            }
                            if (status < 0) break
                            if (status == 1 || (totalBytesExpected > 0L && offset >= totalBytesExpected)) {
                                success = offset > 0L
                                break
                            }
                        }
                        output.flush()
                    }

                    if (!success || offset <= 0L || control.isCancelled(track.id)) {
                        debugLog {
                            "download incomplete id=${track.id.hashCode()} bytes=$offset " +
                                "expected=$totalBytesExpected cancelled=${control.isCancelled(track.id)}"
                        }
                        return@withContext false
                    }
                    // Last point before the file becomes real. Cancelled in the window above, the
                    // transfer would still have promoted and published it.
                    kotlinx.coroutines.currentCoroutineContext().ensureActive()
                    if (finalFile.exists()) finalFile.delete()
                    if (!partFile.renameTo(finalFile)) {
                        debugLog { "download rename_failed id=${track.id.hashCode()}" }
                        return@withContext false
                    }
                    debugLog { "download ok id=${track.id.hashCode()} bytes=$offset ms=${System.currentTimeMillis() - startedAtMs}" }
                    promoted = true
                    val record = OfflineTrackRecord(
                        trackId = track.id,
                        fileName = targetName,
                        sizeBytes = finalFile.length(),
                        snapshotJson = track.librarySnapshot(),
                        downloadedAt = System.currentTimeMillis(),
                        mimeType = source.mimeType,
                        formatName = source.format?.name,
                        qualityName = AudioQualityVerifier.classify(source).name,
                        providerId = source.provider.key,
                    origin = origin,
                        recordingId = source.recordingId ?: runCatching {
                            "${recordingTitleKey(track)}|${recordingArtistKey(track)}|${recordingVersionKey(track)}"
                        }.getOrNull(),
                        bitrateKbps = source.bitrateKbps,
                        downloadAllowed = source.downloadAllowed,
                        status = "complete"
                    )
                    val committed = synchronized(commitLock) {
                        publish(_records.value + (track.id to record))
                    }
                    if (!committed) {
                        finalFile.delete()
                        return@withContext false
                    }
                    true
                } finally {
                    if (!promoted) partFile.delete()
                }
            }
        } catch (e: CancellationException) {
            // Cancelling is not failing. Swallowed here — and it was, because `CancellationException`
            // is an `Exception` — the coroutine kept going after its own cancellation: it returned a
            // plain `false`, the batch took it for a refused track and went on to the next one, and
            // the drain loop resumed with no idea it had been cancelled. Nothing downstream can
            // trust `isActive` while this catch exists.
            throw e
        } catch (e: Exception) {
            // Class name only: an OkHttp message carries the URL, and the log must never hold one.
            debugLog { "download failed id=${track.id.hashCode()} ${e.javaClass.simpleName}" }
            false
        } finally {
            activeCalls.remove(track.id)
            if (clearCancellationOnExit) control.clear(listOf(track.id))
            endRun()
            _downloading.update { it - track.id }
            _progress.update { it - track.id }
        }
    }

    /**
     * Downloads all missing tracks in [tracks] sequentially, returning the number of newly downloaded tracks.
     */
    suspend fun downloadAll(tracks: List<Track>, resolveStreamUrl: suspend (Track) -> String?): Int =
        downloadAllInternal(tracks, { true }, {}) { candidate, gate ->
            // The batch keeps the cancellation marks until it has decided what it still owes; its
            // own `finally` clears them for every track, after `onDeferred` has read them.
            downloadInternal(candidate, gate, null, clearCancellationOnExit = false) { track ->
                urlOnlySource(track, resolveStreamUrl(track))
            }
        }

    suspend fun downloadAllResolved(
        tracks: List<Track>,
        canContinue: () -> Boolean = { true },
        onDeferred: (List<Track>) -> Unit = {},
        origin: String? = null,
        resolveSource: suspend (Track) -> ResolvedAudioSource?
    ): Int = downloadAllInternal(tracks, canContinue, onDeferred) { candidate, gate ->
        // The batch owns the cancellation marks until it has decided what it still owes; its own
        // `finally` clears them for every track, after `onDeferred` has read them.
        downloadInternal(candidate, gate, origin, clearCancellationOnExit = false, resolveSource = resolveSource)
    }

    private suspend fun downloadAllInternal(
        tracks: List<Track>,
        canContinue: () -> Boolean,
        onDeferred: (List<Track>) -> Unit,
        downloadOne: suspend (Track, () -> Boolean) -> Boolean
    ): Int {
        ensureLoaded()
        var count = 0
        var skipped = 0
        var refused = 0
        running++
        try {
            val ordered = tracks.distinctBy(Track::id)
            for ((index, track) in ordered.withIndex()) {
                // Cancelled between tracks, not only inside one. The loop had no point of its own
                // where cancellation was noticed, so a cancelled batch went on asking the next
                // track for a source and reporting it refused.
                kotlinx.coroutines.currentCoroutineContext().ensureActive()
                // Checked per track, not once when the batch was decided. Wi-Fi that turns into
                // mobile data half way through used to leave the rest of the collection downloading
                // over it — a whole liked collection is gigabytes of somebody's data plan.
                if (!canContinue()) {
                    onDeferred(remaining(ordered, index))
                    debugLog { "download batch stopped network changed remaining=${ordered.size - index}" }
                    break
                }
                if (!track.available) {
                    // The batch never even tries these, so without this line a like the catalog
                    // marks unavailable is indistinguishable from one whose stream failed.
                    debugLog { "download skipped id=${track.id.hashCode()} reason=unavailable" }
                    skipped++
                    continue
                }
                if (isDownloaded(track.id)) continue
                if (control.consumeCancel(track.id)) continue
                if (downloadOne(track, canContinue)) {
                    count++
                } else if (!canContinue()) {
                    // The connection changed in the middle of this track: it was interrupted, not
                    // refused. Reporting only the rest of the queue dropped it — and for the last
                    // one there was no rest, so nobody ever came back for it and the batch looked
                    // finished while a track was missing.
                    onDeferred(remaining(ordered, index))
                    debugLog { "download batch interrupted network changed at=${track.id.hashCode()}" }
                    break
                } else {
                    refused++
                    // Refused while the connection is fine: this track is not coming back in the
                    // deferred list, so its cancellation mark is spent. Left behind, it survived
                    // until the end of the whole batch and silently aborted a manual download of
                    // the same track minutes later.
                    control.clear(listOf(track.id))
                }
            }
        } finally {
            control.clear(tracks.map(Track::id))
            endRun()
        }
        debugLog { "download batch total=${tracks.size} ok=$count refused=$refused skipped=$skipped" }
        return count
    }

    private fun remaining(ordered: List<Track>, from: Int): List<Track> =
        leftoverAfterBatch(
            ordered,
            from,
            isDownloaded = ::isDownloaded,
            isCancelled = { control.isCancelled(it) }
        )

    fun remove(trackId: String) {
        synchronized(commitLock) {
            val rec = _records.value[trackId] ?: return
            if (publish(_records.value - trackId)) {
                safeAudioFile(rec.fileName)?.delete()
            }
        }
    }

    fun clearAll() {
        synchronized(commitLock) {
            if (publish(emptyMap())) {
                audioDir.listFiles()?.filter { it.name.startsWith("dl_") }?.forEach { it.delete() }
            }
        }
    }

    suspend fun auditHealth(): DownloadHealthReport = withContext(Dispatchers.IO) {
        ensureLoaded()
        val records = synchronized(commitLock) { _records.value.values.toList() }
        val referenced = mutableSetOf<String>()
        val items = records.sortedByDescending(OfflineTrackRecord::downloadedAt).mapNotNull { rec ->
            val track = runCatching { libraryTrack(rec.snapshotJson) }.getOrNull() ?: return@mapNotNull null
            val file = safeAudioFile(rec.fileName)
            referenced += rec.fileName
            val issue = when {
                file == null || !file.isFile -> DownloadHealthIssue.Missing
                file.length() <= 0L || !file.canRead() -> DownloadHealthIssue.Corrupt
                rec.sizeBytes > 0L && kotlin.math.abs(file.length() - rec.sizeBytes) > 4096L -> DownloadHealthIssue.SizeMismatch
                else -> DownloadHealthIssue.Healthy
            }
            DownloadHealthItem(
                track = track,
                fileName = rec.fileName,
                expectedBytes = rec.sizeBytes,
                actualBytes = file?.takeIf(File::isFile)?.length() ?: 0L,
                issue = issue
            )
        }
        val orphanFiles = audioDir.listFiles().orEmpty()
            .filter { f -> f.isFile && (f.name.endsWith(".part") || (f.name.startsWith("dl_") && f.name !in referenced)) }
        DownloadHealthReport(
            items = items,
            orphanFiles = orphanFiles.map(File::getName),
            orphanBytes = orphanFiles.sumOf(File::length)
        )
    }

    suspend fun cleanOrphanParts(): Int = withContext(Dispatchers.IO) {
        ensureLoaded()
        val referenced = synchronized(commitLock) { _records.value.values.mapTo(mutableSetOf(), OfflineTrackRecord::fileName) }
        var deleted = 0
        audioDir.listFiles().orEmpty()
            .filter { f -> f.isFile && (f.name.endsWith(".part") || (f.name.startsWith("dl_") && f.name !in referenced)) }
            .forEach { f -> if (f.delete()) deleted++ }
        deleted
    }

    internal companion object {
        /** The origin recorded for a file that the liked-collection batch produced. */
        const val ORIGIN_LIKES_OFFLINE = "likes_offline"
        // Same safe name contract as the owner; read-only callers never clean .part files.
        private val SAFE_FILE_NAME = Regex("^dl_[0-9a-f]{24}\\.(m4a|webm|flac|mp3|ogg|wav|mp4)$")
        private val manifestJson = Json { ignoreUnknownKeys = true }

        /**
         * Read-only catalog used by the media browser. It never constructs the download owner,
         * so opening Android Auto / the system media picker cannot delete an active .part file.
         */
        fun readOnlyRecords(filesDir: File): List<OfflineTrackRecord> {
            val audioDir = File(filesDir, "audio")
            val manifest = File(filesDir, "offline_tracks.json")
            if (!manifest.isFile) return emptyList()
            val records = runCatching {
                manifestJson.decodeFromString<List<OfflineTrackRecord>>(manifest.readText())
            }.getOrDefault(emptyList())
            return records
                .filter { SAFE_FILE_NAME.matches(it.fileName) && File(audioDir, it.fileName).isFile }
                .sortedByDescending(OfflineTrackRecord::downloadedAt)
        }

        fun readOnlyTracks(filesDir: File): List<Track> =
            readOnlyRecords(filesDir).mapNotNull { rec ->
                runCatching { libraryTrack(rec.snapshotJson) }.getOrNull()
            }
    }
}
