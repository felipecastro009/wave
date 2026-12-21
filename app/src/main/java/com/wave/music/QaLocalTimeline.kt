package com.wave.music

import android.content.Context
import java.io.DataInputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** A two-file experiment installed only by isolated instrumentation, never by settings or intent. */
internal data class QaLocalPairSpec(val firstId: String, val firstUri: String, val secondId: String, val secondUri: String)

internal object QaLocalTimeline {
    @Volatile private var current: QaLocalPairSpec? = null
    @Volatile var decision: String? = null
        private set
    @Volatile var diagnostics: List<String> = emptyList()
        private set

    fun mark(result: String) {
        if (current != null) {
            decision = result
            diagnostics = (diagnostics + result).takeLast(32)
        }
    }

    fun install(context: Context, spec: QaLocalPairSpec?) {
        check((BuildConfig.DEBUG && BuildConfig.QA_AUDIT && context.packageName == "com.wave.music.synctest") ||
            (BuildConfig.RC_PRIVATE && context.packageName == "com.wave.music.rcintegrated"))
        if (spec != null) require(spec.firstId != spec.secondId && spec.firstUri != spec.secondUri)
        current = spec
        decision = null
        diagnostics = emptyList()
    }

    fun forFirst(trackId: String, upcomingId: String): QaLocalPairSpec? {
        if (!BuildConfig.RC_PRIVATE && !(BuildConfig.DEBUG && BuildConfig.QA_AUDIT)) return null
        val pair = current ?: return null
        if (pair.firstId != trackId || pair.secondId != upcomingId) {
            if (pair.secondId != trackId) mark("fixture_track_order_mismatch")
            return null
        }
        return pair
    }

}

internal data class QaTimelineItem(val track: Track, val uri: String, val operation: Long)

internal interface QaLocalTimelineTransport {
    fun stageLocalQaPair(first: QaTimelineItem, second: QaTimelineItem, adoptSecond: () -> Boolean): Boolean
    fun discardLocalQaPair()
}

internal data class QaWaveShape(val sampleRate: Int, val channels: Int)

/** Accept only the bounded, canonical 16-bit PCM WAV fixture format; unsupported media fall back. */
internal fun qaWaveShape(file: File): QaWaveShape? {
    val length = file.length()
    if (length !in 46L..1_048_576L || !file.extension.equals("wav", true)) return null
    return runCatching {
        val head = ByteArray(44)
        DataInputStream(file.inputStream()).use { it.readFully(head) }
        fun label(offset: Int, size: Int) = String(head, offset, size, Charsets.US_ASCII)
        val fields = ByteBuffer.wrap(head).order(ByteOrder.LITTLE_ENDIAN)
        if (label(0, 4) != "RIFF" || label(8, 8) != "WAVEfmt " || label(36, 4) != "data") return null
        if (fields.getInt(4).toLong() != length - 8 || fields.getInt(16) != 16 ||
            fields.getShort(20).toInt() != 1 || fields.getShort(34).toInt() != 16) return null
        val channels = fields.getShort(22).toInt()
        val rate = fields.getInt(24)
        val pcm = fields.getInt(40)
        if (channels !in 1..2 || rate !in setOf(44_100, 48_000) ||
            fields.getShort(32).toInt() != channels * 2 || fields.getInt(28) != rate * channels * 2 ||
            pcm.toLong() != length - 44 || pcm % (channels * 2) != 0) return null
        QaWaveShape(rate, channels)
    }.getOrNull()
}
