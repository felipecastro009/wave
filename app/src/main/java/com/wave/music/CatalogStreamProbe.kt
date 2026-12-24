package com.wave.music

import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import okio.Buffer
import okio.BufferedSource

/**
 * The catalog addon resolves audio by *name*: it searches a title and an artist and returns whatever
 * it matched. Nothing in that answer proves the bytes are the requested recording, and a wrong match
 * is invisible because the artwork and title still come from the YouTube Music catalog.
 *
 * This inspects the stream itself before the player trusts it: real container, real duration.
 */
internal enum class CatalogProbeVerdict {
    /** Lossless container, duration agrees with the requested track. */
    Lossless,
    /** A lossy container, whatever the addon declared. */
    Lossy,
    /** Lossless bytes for a different recording (duration disagrees). */
    Mismatch,
    /** Not enough of the stream could be read to decide. */
    Unreachable
}

internal data class CatalogProbe(
    val verdict: CatalogProbeVerdict,
    val codec: String? = null,
    val durationMs: Long? = null,
    val sampleRateHz: Int = 0,
    val bitDepth: Int = 0
) {
    val lossless: Boolean get() = verdict == CatalogProbeVerdict.Lossless
}

internal interface CatalogStreamProbe {
    suspend fun probe(url: String, expectedDurationMs: Long?): CatalogProbe
}

/** Reads the container headers. Pure: no network, no clock, so the parsing is testable. */
internal object AudioHeaderInspector {
    /** A different recording drifts by more than this. */
    const val DURATION_TOLERANCE_MS = 3_000L

    private val losslessCodecs = setOf("FLAC", "ALAC", "PCM")

    fun inspect(head: ByteArray, tail: ByteArray? = null, expectedDurationMs: Long? = null): CatalogProbe {
        val measured = flac(head) ?: mp4(head, tail) ?: wave(head) ?: lossy(head)
        if (measured == null) return CatalogProbe(CatalogProbeVerdict.Unreachable)
        if (!measured.lossless) return measured
        val expected = expectedDurationMs?.takeIf { it > 0 }
        val actual = measured.durationMs
        if (expected != null && actual != null && kotlin.math.abs(expected - actual) > DURATION_TOLERANCE_MS) {
            return measured.copy(verdict = CatalogProbeVerdict.Mismatch)
        }
        return measured
    }

    fun isLosslessCodec(codec: String?): Boolean =
        codec?.uppercase(Locale.ROOT) in losslessCodecs

    /** "fLaC" + a STREAMINFO block, which carries sample rate, bit depth and total samples. */
    private fun flac(head: ByteArray): CatalogProbe? {
        if (head.size < 8 || ascii(head, 0, 4) != "fLaC") return null
        val blockType = head[4].toInt() and 0x7F
        if (blockType != 0) return CatalogProbe(CatalogProbeVerdict.Lossless, "FLAC")
        val body = 8
        if (head.size < body + 34) return null
        var packed = 0L
        for (i in body + 10 until body + 18) packed = (packed shl 8) or (head[i].toLong() and 0xFF)
        val sampleRateHz = ((packed ushr 44) and 0xFFFFF).toInt()
        val bitDepth = (((packed ushr 36) and 0x1F) + 1).toInt()
        val totalSamples = packed and 0xFFFFFFFFFL
        val durationMs = if (sampleRateHz > 0 && totalSamples > 0) {
            totalSamples * 1_000L / sampleRateHz
        } else {
            null
        }
        return CatalogProbe(
            verdict = CatalogProbeVerdict.Lossless,
            codec = "FLAC",
            durationMs = durationMs,
            sampleRateHz = sampleRateHz,
            bitDepth = bitDepth
        )
    }

    /** MP4/ALAC: needs the movie box, which may sit at the end of the file. */
    private fun mp4(head: ByteArray, tail: ByteArray?): CatalogProbe? {
        if (head.size < 12 || ascii(head, 4, 4) != "ftyp") return null
        val movie = tagIndex(head, "moov")?.let { head } ?: tail?.let { if (tagIndex(it, "moov") != null) it else null }
            ?: return CatalogProbe(CatalogProbeVerdict.Unreachable)
        val alac = tagIndex(movie, "alac") != null
        val aac = tagIndex(movie, "mp4a") != null
        if (!alac && !aac) return CatalogProbe(CatalogProbeVerdict.Unreachable)
        val durationMs = movieDurationMs(movie)
        return CatalogProbe(
            verdict = if (alac) CatalogProbeVerdict.Lossless else CatalogProbeVerdict.Lossy,
            codec = if (alac) "ALAC" else "AAC",
            durationMs = durationMs
        )
    }

    /** Uncompressed PCM inside a RIFF container. */
    private fun wave(head: ByteArray): CatalogProbe? {
        if (head.size < 12 || ascii(head, 0, 4) != "RIFF" || ascii(head, 8, 4) != "WAVE") return null
        return CatalogProbe(CatalogProbeVerdict.Lossless, "PCM")
    }

    private fun lossy(head: ByteArray): CatalogProbe? {
        if (head.size < 4) return null
        if (ascii(head, 0, 4) == "OggS") {
            val opus = tagIndex(head, "OpusHead") != null
            return CatalogProbe(CatalogProbeVerdict.Lossy, if (opus) "OPUS" else "VORBIS")
        }
        if (ascii(head, 0, 3) == "ID3") return CatalogProbe(CatalogProbeVerdict.Lossy, "MP3")
        val b0 = head[0].toInt() and 0xFF
        val b1 = head[1].toInt() and 0xFF
        if (b0 == 0xFF && (b1 and 0xE0) == 0xE0) return CatalogProbe(CatalogProbeVerdict.Lossy, "MP3")
        return null
    }

    private fun movieDurationMs(movie: ByteArray): Long? {
        val at = tagIndex(movie, "mvhd") ?: return null
        val version = movie[at + 4].toInt()
        return if (version == 1) {
            if (at + 36 > movie.size) return null
            val timescale = beInt(movie, at + 24)
            val duration = beLong(movie, at + 28)
            if (timescale > 0 && duration > 0) duration * 1_000L / timescale else null
        } else {
            if (at + 24 > movie.size) return null
            val timescale = beInt(movie, at + 16)
            val duration = beInt(movie, at + 20).toLong() and 0xFFFFFFFFL
            if (timescale > 0 && duration > 0) duration * 1_000L / timescale else null
        }
    }

    private fun ascii(bytes: ByteArray, offset: Int, length: Int): String {
        if (offset + length > bytes.size) return ""
        return String(bytes, offset, length, Charsets.US_ASCII)
    }

    private fun tagIndex(bytes: ByteArray, tag: String): Int? {
        val needle = tag.toByteArray(Charsets.US_ASCII)
        var i = 0
        while (i <= bytes.size - needle.size) {
            var match = true
            for (j in needle.indices) {
                if (bytes[i + j] != needle[j]) {
                    match = false
                    break
                }
            }
            if (match) return i
            i++
        }
        return null
    }

    private fun beInt(bytes: ByteArray, offset: Int): Int {
        if (offset + 4 > bytes.size) return 0
        return ((bytes[offset].toInt() and 0xFF) shl 24) or
            ((bytes[offset + 1].toInt() and 0xFF) shl 16) or
            ((bytes[offset + 2].toInt() and 0xFF) shl 8) or
            (bytes[offset + 3].toInt() and 0xFF)
    }

    private fun beLong(bytes: ByteArray, offset: Int): Long {
        if (offset + 8 > bytes.size) return 0L
        var value = 0L
        for (i in offset until offset + 8) value = (value shl 8) or (bytes[i].toLong() and 0xFF)
        return value
    }
}

/**
 * Probes a direct stream URL with ranged reads only: a head window, plus a tail window when the
 * movie box of an MP4 sits at the end. Never reads a whole file.
 */
/** An ISO base media file: its `ftyp` box is the one signature that decides how much head it needs. */
internal fun isMp4Container(bytes: ByteArray): Boolean =
    bytes.size >= 8 && String(bytes, 4, 4, Charsets.US_ASCII) == "ftyp"

internal class HttpCatalogStreamProbe(
    private val client: OkHttpClient = defaultClient(),
    private val now: () -> Long = { System.currentTimeMillis() }
) : CatalogStreamProbe {
    private data class Entry(val probe: CatalogProbe, val expiresAtMs: Long)

    private val cache = object : LinkedHashMap<String, Entry>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Entry>?) = size > 32
    }

    override suspend fun probe(url: String, expectedDurationMs: Long?): CatalogProbe {
        val key = "$url|${expectedDurationMs ?: 0L}"
        synchronized(cache) {
            cache[key]?.takeIf { it.expiresAtMs > now() }?.let { return it.probe }
        }
        val measured = runCatching { read(url, expectedDurationMs) }
            .getOrElse { if (it is CancellationException) throw it else CatalogProbe(CatalogProbeVerdict.Unreachable) }
        synchronized(cache) { cache[key] = Entry(measured, now() + CACHE_TTL_MS) }
        return measured
    }

    private suspend fun read(url: String, expectedDurationMs: Long?): CatalogProbe =
        withContext(Dispatchers.IO) {
            val head = fetch(url, 0L, HEAD_BYTES)
            if (head.bytes.isEmpty()) return@withContext CatalogProbe(CatalogProbeVerdict.Unreachable)
            var headBytes = head.bytes
            var probe = AudioHeaderInspector.inspect(headBytes, expectedDurationMs = expectedDurationMs)
            // An MP4/ALAC is decided by its movie box, and only a faststart file keeps that inside
            // the first 8 KB. Widening to the size the probe used to read costs 256 KB for a
            // faststart file and saves it the 512 KB tail; a non-faststart file pays the head and
            // then the tail on top (up to 8 KB + 256 KB + 512 KB). The trade is deliberate: without
            // the wide head, every MP4 whose movie box was outside the first 8 KB paid the tail.
            if (probe.verdict == CatalogProbeVerdict.Unreachable && isMp4Container(headBytes) &&
                head.totalBytes > headBytes.size
            ) {
                val wide = fetch(url, 0L, MP4_HEAD_BYTES)
                if (wide.bytes.size > headBytes.size) {
                    headBytes = wide.bytes
                    probe = AudioHeaderInspector.inspect(headBytes, expectedDurationMs = expectedDurationMs)
                }
            }
            // A plain MP4 keeps its movie box at the end; one extra ranged read settles it.
            if (probe.verdict == CatalogProbeVerdict.Unreachable && head.totalBytes > headBytes.size) {
                val tailStart = (head.totalBytes - TAIL_BYTES).coerceAtLeast(0L)
                val tail = fetch(url, tailStart, TAIL_BYTES)
                if (tail.bytes.isNotEmpty()) {
                    probe = AudioHeaderInspector.inspect(
                        headBytes,
                        tail = tail.bytes,
                        expectedDurationMs = expectedDurationMs
                    )
                }
            }
            probe
        }

    private data class Window(val bytes: ByteArray, val totalBytes: Long)

    /**
     * Async, cancellable read. The ranged read runs inside the lossless ladder's budget, so it must
     * be abandonable: a blocking execute() would keep the caller waiting for the socket instead of
     * for its own deadline.
     */
    private suspend fun fetch(url: String, start: Long, length: Long): Window {
        val end = if (start > 0L) start + length - 1 else length - 1
        val request = Request.Builder()
            .url(url)
            .header("Range", "bytes=$start-$end")
            .get()
            .build()
        return client.executeCancellable(request) { response ->
            if (response.code !in 200..299) {
                Window(ByteArray(0), 0L)
            } else {
                val body = response.body
                if (body == null) {
                    Window(ByteArray(0), 0L)
                } else {
                    val total = parseTotalBytes(response.header("Content-Range")) ?: body.contentLength()
                    Window(readAtMost(body.source(), length), total.coerceAtLeast(0L))
                }
            }
        }
    }

    private fun parseTotalBytes(contentRange: String?): Long? {
        val total = contentRange?.substringAfterLast('/', "")?.trim()?.toLongOrNull() ?: return null
        return total.takeIf { it > 0L }
    }

    private fun readAtMost(source: BufferedSource, limit: Long): ByteArray {
        val buffer = Buffer()
        var remaining = limit
        while (remaining > 0L) {
            val read = source.read(buffer, minOf(remaining, 8_192L))
            if (read == -1L) break
            remaining -= read
        }
        return buffer.readByteArray()
    }

    private companion object {
        // FLAC STREAMINFO and the lossy signatures live in the first few hundred bytes; the whole
        // probe runs inside the lossless ladder's 2s budget, and reading a quarter of a megabyte
        // from a CDN edge cost more than everything else in the ladder together.
        const val HEAD_BYTES = 8_192L
        /** What the head has to cover when the file is an MP4: its movie box can sit well past 8 KB. */
        const val MP4_HEAD_BYTES = 262_144L
        const val TAIL_BYTES = 524_288L
        const val CACHE_TTL_MS = 10L * 60L * 1_000L

        fun defaultClient(): OkHttpClient = OkHttpClient.Builder()
            .waveNetwork("catalog_probe")
            .connectTimeout(5, TimeUnit.SECONDS)
            .readTimeout(6, TimeUnit.SECONDS)
            .callTimeout(8, TimeUnit.SECONDS)
            // A ranged read is the whole point; following a redirect would drop the Range on some hosts.
            .followRedirects(false)
            .followSslRedirects(false)
            .qaAudit()
            .build()
    }
}
