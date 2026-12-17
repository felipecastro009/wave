package com.wave.music

import android.content.ContentUris
import android.content.Context
import android.provider.MediaStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Clean, zero-dependency local audio scanner using Android's [MediaStore].
 * Enables legitimate lossless playback (FLAC, WAV, ALAC, OGG, MP3, M4A) decoded natively by Media3.
 */
internal object LocalAudioScanner {
    const val LOCAL_PREFIX = "local:"
    private const val MIN_DURATION_MS = 30_000L

    private val supportedExtensions = setOf("flac", "wav", "alac", "m4a", "mp3", "ogg", "opus", "aac")

    internal fun isSupportedAudioFilename(name: String): Boolean {
        val ext = name.substringAfterLast('.', "").lowercase()
        return ext in supportedExtensions
    }

    internal fun isAllowedLocalMediaUri(uri: String): Boolean =
        uri.startsWith("content://media/external/audio/media/", ignoreCase = true)

    internal fun contentUriForTrackId(trackId: String): String? {
        if (!trackId.startsWith(LOCAL_PREFIX)) return null
        val id = trackId.removePrefix(LOCAL_PREFIX).toLongOrNull() ?: return null
        return ContentUris.withAppendedId(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, id).toString()
    }

    suspend fun scan(context: Context, minDurationMs: Long = MIN_DURATION_MS): List<Track> = withContext(Dispatchers.IO) {
        val out = ArrayList<Track>()
        val projection = arrayOf(
            MediaStore.Audio.Media._ID,
            MediaStore.Audio.Media.TITLE,
            MediaStore.Audio.Media.ARTIST,
            MediaStore.Audio.Media.ALBUM,
            MediaStore.Audio.Media.DURATION,
            MediaStore.Audio.Media.DISPLAY_NAME
        )
        val selection = "${MediaStore.Audio.Media.IS_MUSIC} != 0 AND ${MediaStore.Audio.Media.DURATION} >= ?"
        val selectionArgs = arrayOf(minDurationMs.toString())
        val sortOrder = "${MediaStore.Audio.Media.DATE_ADDED} DESC"

        runCatching {
            context.contentResolver.query(
                MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
                projection,
                selection,
                selectionArgs,
                sortOrder
            )?.use { cursor ->
                val idCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media._ID)
                val titleCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.TITLE)
                val artistCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.ARTIST)
                val albumCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.ALBUM)
                val durCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.DURATION)
                val nameCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.DISPLAY_NAME)

                while (cursor.moveToNext()) {
                    val fileName = cursor.getString(nameCol).orEmpty()
                    if (fileName.isNotBlank() && !isSupportedAudioFilename(fileName)) continue
                    val mediaId = cursor.getLong(idCol)
                    val title = cursor.getString(titleCol)?.takeIf(String::isNotBlank)
                        ?: fileName.substringBeforeLast('.')
                    val artist = cursor.getString(artistCol)?.takeIf { it.isNotBlank() && it != "<unknown>" } ?: ""
                    val album = cursor.getString(albumCol)?.takeIf { it.isNotBlank() && it != "<unknown>" } ?: "Local Audio"
                    val durationSec = (cursor.getLong(durCol) / 1000L).toInt().coerceAtLeast(1)
                    val contentUri = ContentUris.withAppendedId(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, mediaId).toString()
                    val rec = Record(
                        id = "local-album:${album.hashCode()}",
                        name = album,
                        artist = artist,
                        genre = "Local",
                        art = ArtKey.entries.first()
                    )
                    out += Track(
                        id = "$LOCAL_PREFIX$mediaId",
                        title = title,
                        record = rec,
                        seconds = durationSec,
                        artists = listOfNotNull(artist.takeIf(String::isNotBlank))
                    )
                }
            }
        }
        out
    }
}
