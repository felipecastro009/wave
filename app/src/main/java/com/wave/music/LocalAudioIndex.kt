package com.wave.music

import android.Manifest
import android.content.ContentUris
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.provider.MediaStore
import androidx.core.content.ContextCompat
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

@Serializable
internal data class LocalAudioIndexEntry(
    val mediaId: Long,
    val uri: String,
    val title: String,
    val artist: String,
    val album: String,
    val durationMs: Long,
    val fileName: String,
    val trackNumber: Int = 0,
    val year: Int = 0,
    val mimeType: String? = null,
    val formatName: String? = null,
    val bitrateKbps: Int = 0,
    val sampleRateHz: Int = 0,
    val bitDepth: Int = 0,
    val isrc: String? = null,
    val dateModifiedMs: Long = 0L,
    val sizeBytes: Long = 0L
) {
    val format: AudioFileFormat
        get() = formatName?.let { name -> AudioFileFormat.entries.firstOrNull { it.name == name } }
            ?: AudioFileFormat.fromMimeAndName(mimeType, fileName)

    fun toTrack(): Track {
        val record = Record(
            id = "local-album:${album.hashCode()}",
            name = album,
            artist = artist,
            genre = "Local",
            art = ArtKey.entries.first()
        )
        return Track(
            id = "${LocalAudioScanner.LOCAL_PREFIX}$mediaId",
            title = title,
            record = record,
            seconds = (durationMs / 1_000L).toInt().coerceAtLeast(1),
            artists = listOfNotNull(artist.takeIf(String::isNotBlank))
        )
    }
}

@Serializable
internal data class LocalAudioIndexEnvelope(
    val version: Int = 1,
    val indexedAtMs: Long = 0L,
    val entries: List<LocalAudioIndexEntry> = emptyList()
)

internal data class LocalAudioScanResult(
    val entries: List<LocalAudioIndexEntry>,
    val permissionGranted: Boolean,
    val added: Int = 0,
    val updated: Int = 0,
    val removed: Int = 0
) {
    fun toTracks(): List<Track> = entries.map(LocalAudioIndexEntry::toTrack)
}

internal class LocalAudioIndexStore(private val file: File) {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    fun read(): LocalAudioIndexEnvelope {
        if (!file.isFile) return LocalAudioIndexEnvelope()
        return runCatching { json.decodeFromString<LocalAudioIndexEnvelope>(file.readText()) }
            .getOrDefault(LocalAudioIndexEnvelope())
    }

    fun write(envelope: LocalAudioIndexEnvelope) {
        runCatching {
            file.parentFile?.mkdirs()
            val temp = File(file.parentFile, "${file.name}.tmp")
            val payload = json.encodeToString(envelope)
            temp.writeText(payload)
            if (!temp.renameTo(file)) {
                file.writeText(payload)
                temp.delete()
            }
        }
    }
}

/** Persistent, incrementally refreshed MediaStore index. Reading the index never reads audio files. */
internal class LocalAudioIndexRepository(private val context: Context, private val file: File? = null) {
    private val store = LocalAudioIndexStore(file ?: File(context.filesDir, "local-audio-index.json"))
    private val mutex = Mutex()
    private var cached: LocalAudioIndexEnvelope? = null
    private val _entryCount = MutableStateFlow(0)
    val entryCount = _entryCount.asStateFlow()
    private val _lastIndexedAtMs = MutableStateFlow(0L)
    val lastIndexedAtMs = _lastIndexedAtMs.asStateFlow()
    private val _indexLoaded = MutableStateFlow(false)
    val indexLoaded = _indexLoaded.asStateFlow()

    fun hasPermission(): Boolean {
        val permission = if (Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_AUDIO else Manifest.permission.READ_EXTERNAL_STORAGE
        return ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED
    }

    suspend fun loadEntries(): List<LocalAudioIndexEntry> = withContext(Dispatchers.IO) {
        mutex.withLock {
            val envelope = cached ?: store.read().also {
                cached = it
                _entryCount.value = it.entries.size
                _lastIndexedAtMs.value = it.indexedAtMs
                _indexLoaded.value = true
            }
            _indexLoaded.value = true
            envelope.entries
        }
    }

    suspend fun scanIncremental(minDurationMs: Long = 30_000L): LocalAudioScanResult = withContext(Dispatchers.IO) {
        mutex.withLock {
            val previous = cached ?: store.read().also { cached = it }
            _indexLoaded.value = true
            if (!hasPermission()) {
                _entryCount.value = previous.entries.size
                _lastIndexedAtMs.value = previous.indexedAtMs
                return@withContext LocalAudioScanResult(previous.entries, permissionGranted = false)
            }
            val previousById = previous.entries.associateBy(LocalAudioIndexEntry::mediaId)
            val fresh = ArrayList<LocalAudioIndexEntry>()
            var added = 0
            var updated = 0
            val projection = arrayOf(
                MediaStore.Audio.Media._ID,
                MediaStore.Audio.Media.TITLE,
                MediaStore.Audio.Media.ARTIST,
                MediaStore.Audio.Media.ALBUM,
                MediaStore.Audio.Media.DURATION,
                MediaStore.Audio.Media.DISPLAY_NAME,
                MediaStore.Audio.Media.TRACK,
                MediaStore.Audio.Media.YEAR,
                MediaStore.Audio.Media.MIME_TYPE,
                MediaStore.Audio.Media.DATE_MODIFIED,
                MediaStore.Audio.Media.SIZE
            )
            val selection = "${MediaStore.Audio.Media.IS_MUSIC} != 0 AND ${MediaStore.Audio.Media.DURATION} >= ?"
            val cursor = runCatching {
                context.contentResolver.query(
                    MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
                    projection,
                    selection,
                    arrayOf(minDurationMs.toString()),
                    "${MediaStore.Audio.Media.DATE_ADDED} DESC"
                )
            }.getOrNull()
            if (cursor == null) {
                _entryCount.value = previous.entries.size
                _lastIndexedAtMs.value = previous.indexedAtMs
                return@withContext LocalAudioScanResult(previous.entries, permissionGranted = hasPermission())
            }
            cursor.use { c ->
                val idCol = c.getColumnIndexOrThrow(MediaStore.Audio.Media._ID)
                val titleCol = c.getColumnIndexOrThrow(MediaStore.Audio.Media.TITLE)
                val artistCol = c.getColumnIndexOrThrow(MediaStore.Audio.Media.ARTIST)
                val albumCol = c.getColumnIndexOrThrow(MediaStore.Audio.Media.ALBUM)
                val durCol = c.getColumnIndexOrThrow(MediaStore.Audio.Media.DURATION)
                val nameCol = c.getColumnIndexOrThrow(MediaStore.Audio.Media.DISPLAY_NAME)
                val trackCol = c.getColumnIndex(MediaStore.Audio.Media.TRACK)
                val yearCol = c.getColumnIndex(MediaStore.Audio.Media.YEAR)
                val mimeCol = c.getColumnIndex(MediaStore.Audio.Media.MIME_TYPE)
                val modifiedCol = c.getColumnIndex(MediaStore.Audio.Media.DATE_MODIFIED)
                val sizeCol = c.getColumnIndex(MediaStore.Audio.Media.SIZE)
                while (c.moveToNext()) {
                    val fileName = c.getString(nameCol).orEmpty()
                    if (fileName.isBlank() || !LocalAudioScanner.isSupportedAudioFilename(fileName)) continue
                    val mediaId = c.getLong(idCol)
                    val modifiedMs = if (modifiedCol >= 0) c.getLong(modifiedCol) * 1_000L else 0L
                    val size = if (sizeCol >= 0) c.getLong(sizeCol) else 0L
                    val old = previousById[mediaId]
                    if (old != null && old.dateModifiedMs == modifiedMs && old.sizeBytes == size) {
                        fresh += old
                        continue
                    }
                    val durationMs = c.getLong(durCol).coerceAtLeast(1L)
                    val title = c.getString(titleCol)?.takeIf(String::isNotBlank) ?: fileName.substringBeforeLast('.')
                    val artist = c.getString(artistCol)?.takeIf { it.isNotBlank() && it != "<unknown>" } ?: ""
                    val album = c.getString(albumCol)?.takeIf { it.isNotBlank() && it != "<unknown>" } ?: "Local Audio"
                    val mime = if (mimeCol >= 0) c.getString(mimeCol)?.takeIf(String::isNotBlank) else null
                    val format = AudioFileFormat.fromMimeAndName(mime, fileName)
                    val bitrate = if (durationMs > 0 && size > 0) {
                        (size * 8L / durationMs).toInt().coerceIn(0, 10_000)
                    } else 0
                    val entry = LocalAudioIndexEntry(
                        mediaId = mediaId,
                        uri = ContentUris.withAppendedId(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, mediaId).toString(),
                        title = title,
                        artist = artist,
                        album = album,
                        durationMs = durationMs,
                        fileName = fileName,
                        trackNumber = if (trackCol >= 0) c.getInt(trackCol) else 0,
                        year = if (yearCol >= 0) c.getInt(yearCol) else 0,
                        mimeType = mime,
                        formatName = format.takeIf { it != AudioFileFormat.UNKNOWN }?.name,
                        bitrateKbps = bitrate,
                        dateModifiedMs = modifiedMs,
                        sizeBytes = size
                    )
                    fresh += entry
                    if (old == null) added++ else updated++
                }
            }
            val previousIds = previous.entries.mapTo(HashSet()) { it.mediaId }
            val freshIds = fresh.mapTo(HashSet()) { it.mediaId }
            val removed = previousIds.count { it !in freshIds }
            val envelope = LocalAudioIndexEnvelope(
                version = 1,
                indexedAtMs = System.currentTimeMillis(),
                entries = fresh.sortedByDescending { it.dateModifiedMs }
            )
            store.write(envelope)
            cached = envelope
            _entryCount.value = envelope.entries.size
            _lastIndexedAtMs.value = envelope.indexedAtMs
            LocalAudioScanResult(envelope.entries, permissionGranted = true, added = added, updated = updated, removed = removed)
        }
    }
}

internal enum class LocalMatchKind { RecordingIdentity, Metadata }

internal data class LocalAudioMatch(
    val entry: LocalAudioIndexEntry,
    val kind: LocalMatchKind,
    val confidence: Float
)

/**
 * Matches a catalog track to a local file only when title/artist/version identity is compatible and
 * duration does not contradict it. Remixes, live, acoustic, playback, covers and karaoke are not
 * interchangeable with the studio recording.
 */
internal object LocalAudioMatcher {
    private const val DURATION_TOLERANCE_SECONDS = 5
    private const val AMBIGUITY_MARGIN = 0.01f

    fun findBest(
        track: Track,
        entries: List<LocalAudioIndexEntry>,
        qualityPreference: PlaybackQualityPreference = PlaybackQualityPreference.Automatic
    ): LocalAudioMatch? {
        if (entries.isEmpty() || !track.id.startsWith(YTM_PREFIX)) return null
        val queryKeys = recordingKeys(track)
        if (queryKeys.title.isBlank()) return null
        val queryCredits = recordingCredits(track).map { it.lowercase() }.toSet()
        val matches = ArrayList<Pair<LocalAudioIndexEntry, Float>>()
        for (entry in entries) {
            val localTrack = entry.toTrack()
            val keys = recordingKeys(localTrack)
            if (keys.title != queryKeys.title || keys.version != queryKeys.version) continue
            val localCredits = recordingCredits(localTrack).map { it.lowercase() }.toSet()
            if (queryCredits.isNotEmpty() && localCredits.isNotEmpty() &&
                queryCredits.intersect(localCredits).isEmpty()) continue
            val durationDiff = if (track.seconds > 0 && localTrack.seconds > 0) {
                kotlin.math.abs(track.seconds - localTrack.seconds)
            } else 0
            if (durationDiff > DURATION_TOLERANCE_SECONDS) continue
            val confidence = if (durationDiff == 0) 1f else (1f - durationDiff * 0.02f).coerceAtLeast(0.8f)
            matches += entry to confidence
        }
        if (matches.isEmpty()) return null
        val ordered = matches.sortedWith(
            compareByDescending<Pair<LocalAudioIndexEntry, Float>> { it.second }
                .thenByDescending { qualityRank(it.first.format, qualityPreference) }
                .thenByDescending { it.first.bitrateKbps }
        )
        val top = ordered.first()
        if (ordered.size > 1) {
            val second = ordered[1]
            val topRank = qualityRank(top.first.format, qualityPreference)
            val secondRank = qualityRank(second.first.format, qualityPreference)
            if (kotlin.math.abs(top.second - second.second) <= AMBIGUITY_MARGIN && topRank == secondRank) {
                return null
            }
        }
        val kind = if (queryKeys.artist == recordingKeys(top.first.toTrack()).artist) {
            LocalMatchKind.RecordingIdentity
        } else {
            LocalMatchKind.Metadata
        }
        return LocalAudioMatch(top.first, kind, top.second)
    }

    private fun qualityRank(format: AudioFileFormat, preference: PlaybackQualityPreference): Int {
        val base = when {
            format == AudioFileFormat.FLAC || format == AudioFileFormat.WAV || format == AudioFileFormat.ALAC -> 3
            format == AudioFileFormat.AAC || format == AudioFileFormat.OPUS -> 2
            format == AudioFileFormat.MP3 || format == AudioFileFormat.VORBIS -> 1
            else -> 0
        }
        return if (preference == PlaybackQualityPreference.Lossless && base == 3) base + 1 else base
    }
}
