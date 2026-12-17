package com.wave.music

import android.content.Context
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Self-generated quiet WAV fixtures. No media permission, external file or network. */
internal fun rcLocalAudioFixtures(context: Context): Pair<QaLocalPairSpec, List<Track>> {
    check(BuildConfig.RC_PRIVATE && context.packageName == "com.wave.music.rcintegrated")
    val localized = AppLanguages.wrap(context)
    val dir = File(context.filesDir, "audio").apply { check(isDirectory || mkdirs()) }
    val rate = 48_000
    val frames = rate * 3
    val contentBytes = frames * 2
    val record = Record("rc1-local-fixtures", localized.getString(R.string.rc_lab_album), "Wave Lab", "", ArtKey.Night)
    val tracks = (0..1).map { n ->
        val file = File(dir, "wave-rc1-sample-$n.wav")
        val data = ByteBuffer.allocate(44 + contentBytes).order(ByteOrder.LITTLE_ENDIAN)
        data.put("RIFF".toByteArray()).putInt(36 + contentBytes).put("WAVEfmt ".toByteArray())
        data.putInt(16).putShort(1).putShort(1).putInt(rate).putInt(rate * 2).putShort(2).putShort(16)
        data.put("data".toByteArray()).putInt(contentBytes)
        for (i in 0 until frames) {
            val envelope = minOf(i, frames - 1 - i, 160).toDouble() / 160
            val value = (kotlin.math.sin(2 * Math.PI * (if (n == 0) 330 else 440) * i / rate) * 1024 * envelope).toInt()
            data.putShort(value.toShort())
        }
        val tmp = File.createTempFile(".rc1-sample-", ".tmp", dir)
        try { tmp.writeBytes(data.array()); check(tmp.renameTo(file)); check(qaWaveShape(file) != null) }
        finally { tmp.delete() }
        Track(file.name, if (n == 0) localized.getString(R.string.rc_lab_a) else localized.getString(R.string.rc_lab_b), record, 3)
    }
    fun uri(track: Track) = checkNotNull(resolveLocalAudioUri(context.filesDir, track.id))
    return QaLocalPairSpec(tracks[0].id, uri(tracks[0]), tracks[1].id, uri(tracks[1])) to tracks
}
