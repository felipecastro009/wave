package com.wave.music

import java.nio.ByteBuffer
import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The inspector is the only part of the catalog path that cannot lie: it reads the bytes. These
 * tests build real container headers by hand so the parsing is pinned without network.
 */
class CatalogStreamProbeTest {

    @Test
    fun readsFlacSampleRateBitDepthAndTotalSamples() {
        val header = flacHeader(sampleRate = 96_000, bitDepth = 24, totalSamples = 22_080_000L)

        val probe = AudioHeaderInspector.inspect(header)

        assertEquals(CatalogProbeVerdict.Lossless, probe.verdict)
        assertEquals("FLAC", probe.codec)
        assertEquals(96_000, probe.sampleRateHz)
        assertEquals(24, probe.bitDepth)
        // 22_080_000 samples at 96 kHz is 230 s.
        assertEquals(230_000L, probe.durationMs)
    }

    @Test
    fun aFlacOfADifferentLengthIsNotTheRequestedRecording() {
        val header = flacHeader(sampleRate = 44_100, bitDepth = 16, totalSamples = 44_100L * 198L)

        val probe = AudioHeaderInspector.inspect(header, expectedDurationMs = 230_000L)

        assertEquals(CatalogProbeVerdict.Mismatch, probe.verdict)
        assertEquals(198_000L, probe.durationMs)
    }

    @Test
    fun aFlacInsideTheToleranceIsAccepted() {
        val header = flacHeader(sampleRate = 44_100, bitDepth = 16, totalSamples = 44_100L * 232L)

        val probe = AudioHeaderInspector.inspect(header, expectedDurationMs = 230_000L)

        assertEquals(CatalogProbeVerdict.Lossless, probe.verdict)
        assertTrue(abs((probe.durationMs ?: 0L) - 230_000L) <= AudioHeaderInspector.DURATION_TOLERANCE_MS)
    }

    @Test
    fun detectsMp3EvenWhenTheAddonCalledItFlac() {
        val id3 = ByteArray(64).also {
            it[0] = 'I'.code.toByte(); it[1] = 'D'.code.toByte(); it[2] = '3'.code.toByte()
        }
        val frameSync = ByteArray(64).also {
            it[0] = 0xFF.toByte(); it[1] = 0xFB.toByte()
        }

        assertEquals("MP3", AudioHeaderInspector.inspect(id3).codec)
        assertEquals(CatalogProbeVerdict.Lossy, AudioHeaderInspector.inspect(id3).verdict)
        assertEquals(CatalogProbeVerdict.Lossy, AudioHeaderInspector.inspect(frameSync).verdict)
    }

    @Test
    fun detectsOggAndOpusAsLossy() {
        val ogg = ByteArray(256).also {
            it[0] = 'O'.code.toByte(); it[1] = 'g'.code.toByte(); it[2] = 'g'.code.toByte(); it[3] = 'S'.code.toByte()
        }
        val opus = ogg.copyOf().also { bytes ->
            "OpusHead".toByteArray().copyInto(bytes, 28)
        }

        assertEquals("VORBIS", AudioHeaderInspector.inspect(ogg).codec)
        assertEquals("OPUS", AudioHeaderInspector.inspect(opus).codec)
        assertEquals(CatalogProbeVerdict.Lossy, AudioHeaderInspector.inspect(opus).verdict)
    }

    @Test
    fun readsAlacDurationFromTheMovieBox() {
        val mp4 = mp4Header(codecTag = "alac", timescale = 44_100, duration = 44_100L * 230L)

        val probe = AudioHeaderInspector.inspect(mp4, expectedDurationMs = 230_000L)

        assertEquals(CatalogProbeVerdict.Lossless, probe.verdict)
        assertEquals("ALAC", probe.codec)
        assertEquals(230_000L, probe.durationMs)
    }

    @Test
    fun readsAacAsLossySoItNeverStandsInForLossless() {
        val mp4 = mp4Header(codecTag = "mp4a", timescale = 44_100, duration = 44_100L * 230L)

        val probe = AudioHeaderInspector.inspect(mp4)

        assertEquals(CatalogProbeVerdict.Lossy, probe.verdict)
        assertEquals("AAC", probe.codec)
    }

    @Test
    fun anMp4WithoutItsMovieBoxIsUnreachableRatherThanGuessed() {
        val head = ByteArray(64)
        "....ftypM4A ".toByteArray().copyInto(head, 0)

        val probe = AudioHeaderInspector.inspect(head)

        assertEquals(CatalogProbeVerdict.Unreachable, probe.verdict)
    }

    @Test
    fun garbageIsUnreachable() {
        val probe = AudioHeaderInspector.inspect(ByteArray(64) { 0x7F })

        assertEquals(CatalogProbeVerdict.Unreachable, probe.verdict)
        assertNull(probe.durationMs)
    }

    /**
     * An MP4 is decided by its movie box, which only a faststart file keeps inside the 8 KB head the
     * probe reads for FLAC. This is the signal that makes the probe widen instead of falling through
     * to the 512 KB tail — the difference between 8 KB and 520 KB inside the lossless budget.
     */
    @Test
    fun onlyAnMp4AsksForTheWiderHead() {
        assertTrue(isMp4Container(mp4Header("alac", timescale = 44_100, duration = 44_100L * 200)))
        assertFalse(isMp4Container(flacHeader(sampleRate = 44_100, bitDepth = 16, totalSamples = 44_100L * 200)))
        assertFalse(isMp4Container(ByteArray(0)))
        assertFalse(isMp4Container(byteArrayOf(0x66, 0x74, 0x79, 0x70))) // "ftyp" but no box header
    }

    @Test
    fun recognisesLosslessCodecNames() {
        assertTrue(AudioHeaderInspector.isLosslessCodec("flac"))
        assertTrue(AudioHeaderInspector.isLosslessCodec("ALAC"))
        assertTrue(AudioHeaderInspector.isLosslessCodec("PCM"))
        assertEquals(false, AudioHeaderInspector.isLosslessCodec("MP3"))
        assertEquals(false, AudioHeaderInspector.isLosslessCodec(null))
    }

    /** "fLaC" + STREAMINFO block header + the 34-byte body with the packed fields. */
    private fun flacHeader(sampleRate: Int, bitDepth: Int, totalSamples: Long): ByteArray {
        val body = ByteArray(34)
        var packed = 0L
        packed = packed or (sampleRate.toLong() shl 44)
        packed = packed or (1L shl 41) // 2 channels
        packed = packed or ((bitDepth - 1).toLong() shl 36)
        packed = packed or (totalSamples and 0xFFFFFFFFFL)
        ByteBuffer.wrap(body, 10, 8).putLong(packed)
        return ByteArray(4).also {
            it[0] = 'f'.code.toByte(); it[1] = 'L'.code.toByte(); it[2] = 'a'.code.toByte(); it[3] = 'C'.code.toByte()
        } + byteArrayOf(0x80.toByte(), 0x00, 0x00, 0x22) + body
    }

    /** "ftyp" box followed by a minimal movie box with mvhd and the given sample entry tag. */
    private fun mp4Header(codecTag: String, timescale: Int, duration: Long): ByteArray {
        // Box layout: 4-byte size, then the "ftyp" tag, then the brand.
        val ftyp = ByteArray(4) + "ftypM4A ".toByteArray()
        val mvhd = ByteArray(32)
        mvhd[0] = 0 // version 0
        ByteBuffer.wrap(mvhd, 12, 4).putInt(timescale)
        ByteBuffer.wrap(mvhd, 16, 4).putInt(duration.toInt())
        val movie = "moovmvhd".toByteArray() + mvhd + codecTag.toByteArray()
        return ftyp + movie
    }
}
