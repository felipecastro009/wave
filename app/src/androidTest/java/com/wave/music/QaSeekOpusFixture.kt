package com.wave.music

import android.media.MediaCodec
import android.media.MediaFormat
import android.os.SystemClock
import java.io.ByteArrayOutputStream
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.sin

/** Synthetic OPUS from Android's encoder; explicit WebM Cues make byte seeking testable. */
internal object QaSeekOpusFixture {
    private const val rate = 48_000
    private const val blockFrames = 960
    const val earlyHz = 440
    const val lateHz = 1_280
    private data class Packet(val ptsUs: Long, val data: ByteArray)
    private data class Cluster(val timeMs: Long, val data: ByteArray)
    data class Encoded(val bytes: ByteArray, val targetRange: IntRange)

    fun encode(seconds: Int, targetMs: Long): Encoded {
        val codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_OPUS)
        val packets = mutableListOf<Packet>()
        var header: ByteArray? = null
        try {
            val format = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_OPUS, rate, 1)
                .apply { setInteger(MediaFormat.KEY_BIT_RATE, 64_000) }
            codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            codec.start()
            val info = MediaCodec.BufferInfo()
            var frames = 0
            var inputEnded = false
            var outputEnded = false
            val limit = SystemClock.elapsedRealtime() + 60_000L
            while (!outputEnded) {
                check(SystemClock.elapsedRealtime() < limit) { "local OPUS encoder did not finish" }
                if (!inputEnded) {
                    val slot = codec.dequeueInputBuffer(2_000)
                    if (slot >= 0) {
                        val pts = frames * 1_000_000L / rate
                        val count = minOf(blockFrames, seconds * rate - frames)
                        if (count <= 0) {
                            codec.queueInputBuffer(slot, 0, 0, pts, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputEnded = true
                        } else {
                            val data = requireNotNull(codec.getInputBuffer(slot))
                            data.clear()
                            data.order(ByteOrder.LITTLE_ENDIAN)
                            repeat(count) { ix ->
                                val frame = frames + ix
                                val hertz = if (frame < 100 * rate) earlyHz else lateHz
                                data.putShort((sin(2.0 * PI * hertz * frame / rate) * 2_400).toInt().toShort())
                            }
                            codec.queueInputBuffer(slot, 0, count * 2, pts, 0)
                            frames += count
                        }
                    }
                }
                when (val slot = codec.dequeueOutputBuffer(info, if (inputEnded) 2_000 else 0)) {
                    MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        codec.outputFormat.getByteBuffer("csd-0")?.duplicate()?.let { data ->
                            val bytes = ByteArray(data.remaining())
                            data.get(bytes)
                            header = findOpusHeader(bytes)
                        }
                    }
                    MediaCodec.INFO_TRY_AGAIN_LATER -> Unit
                    else -> if (slot >= 0) {
                        if (info.size > 0) {
                            val data = requireNotNull(codec.getOutputBuffer(slot)).duplicate()
                            data.clear()
                            data.position(info.offset)
                            data.limit(info.offset + info.size)
                            val bytes = ByteArray(info.size).also(data::get)
                            if (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0) {
                                header = header ?: findOpusHeader(bytes)
                            } else packets += Packet(info.presentationTimeUs, bytes)
                        }
                        outputEnded = info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
                        codec.releaseOutputBuffer(slot, false)
                    }
                }
            }
        } finally {
            codec.release()
        }
        check(packets.size > seconds * 25)
        return mux(packets, requireNotNull(header) { "No OpusHead from the local encoder" }, seconds, targetMs)
    }

    private fun findOpusHeader(bytes: ByteArray): ByteArray? {
        val magic = "OpusHead".toByteArray()
        for (i in 0..bytes.size - 19) {
            if (magic.indices.all { bytes[i + it] == magic[it] }) return bytes.copyOfRange(i, i + 19)
        }
        return null
    }

    private fun mux(packets: List<Packet>, opus: ByteArray, seconds: Int, targetMs: Long): Encoded {
        val header = elem(0x1a45dfa3, uint(0x4286, 1), uint(0x42f7, 1), uint(0x42f2, 4),
            uint(0x42f3, 8), elem(0x4282, "webm".toByteArray()), uint(0x4287, 4), uint(0x4285, 2))
        val info = elem(0x1549a966, uint(0x2ad7b1, 1_000_000),
            elem(0x4489, number((seconds * 1_000.0).toBits())),
            elem(0x4d80, "Wave QA".toByteArray()), elem(0x5741, "Wave QA".toByteArray()))
        val preSkip = (opus[10].toInt() and 255) + ((opus[11].toInt() and 255) shl 8)
        val tracks = elem(0x1654ae6b, elem(0xae,
            uint(0xd7, 1), uint(0x73c5, 1), uint(0x83, 2), uint(0x9c, 0), elem(0x86, "A_OPUS".toByteArray()),
            elem(0x63a2, opus), uint(0x56aa, preSkip * 1_000_000_000L / rate), uint(0x56bb, 80_000_000),
            elem(0xe1, elem(0xb5, number(48_000.0.toBits())), uint(0x9f, 1), uint(0x6264, 16))))
        val origin = packets.first().ptsUs
        val clusters = packets.groupBy { (it.ptsUs - origin) / 1_000_000L * 1_000L }.map { (ms, chunk) ->
            val blocks = chunk.map { packet ->
                val offset = ((packet.ptsUs - origin) / 1_000L - ms).toInt()
                check(offset in 0..999)
                elem(0xa3, byteArrayOf(0x81.toByte(), (offset ushr 8).toByte(), offset.toByte(), 0x80.toByte()),
                    packet.data)
            }
            Cluster(ms, elem(0x1f43b675, uint(0xe7, ms), *blocks.toTypedArray()))
        }
        fun cue(index: Int, offset: Long) = elem(0xbb, uint(0xb3, clusters[index].timeMs),
            elem(0xb7, uint(0xf7, 1), elem(0xf1, number(offset, 8))))
        val template = elem(0x1c53bb6b, *clusters.indices.map { cue(it, 0L) }.toTypedArray())
        var offset = (info.size + tracks.size + template.size).toLong()
        val positions = clusters.map { cluster -> offset.also { offset += cluster.data.size } }
        val cues = elem(0x1c53bb6b, *positions.mapIndexed { i, at -> cue(i, at) }.toTypedArray())
        check(cues.size == template.size)
        val content = join(info, tracks, cues, *clusters.map { it.data }.toTypedArray())
        val segment = elem(0x18538067, content)
        val targetIndex = clusters.indexOfLast { it.timeMs <= targetMs }
        require(targetIndex >= 2)
        val segmentHeader = header.size + segment.size - content.size
        // Allow one cluster earlier for OPUS pre-roll, not an arbitrary region of the object.
        val floor = segmentHeader + positions[targetIndex - 1].toInt()
        val ceiling = segmentHeader + positions[targetIndex + 1].toInt() - 1
        return Encoded(join(header, segment), floor..ceiling)
    }

    private fun join(vararg pieces: ByteArray): ByteArray = ByteArrayOutputStream(pieces.sumOf { it.size }).also { out ->
        pieces.forEach { out.write(it) }
    }.toByteArray()

    private fun number(value: Long, width: Int = 8) =
        ByteArray(width) { index -> (value ushr ((width - index - 1) * 8)).toByte() }

    private fun uint(id: Int, value: Long): ByteArray {
        val width = (1..8).first { it == 8 || value < (1L shl (it * 8)) }
        return elem(id, number(value, width))
    }

    private fun elem(id: Int, vararg data: ByteArray): ByteArray {
        val bytes = data.sumOf { it.size }
        val width = (1..7).first { bytes < ((1L shl (7 * it)) - 1L) }
        val idWidth = (1..4).first { it == 4 || id < (1 shl (it * 8)) }
        return join(number(id.toLong(), idWidth), number((1L shl (7 * width)) or bytes.toLong(), width), *data)
    }
}
