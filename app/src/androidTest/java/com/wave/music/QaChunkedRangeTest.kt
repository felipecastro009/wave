package com.wave.music

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.TransferListener
import androidx.test.platform.app.InstrumentationRegistry
import java.io.IOException
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * QA transport matrix for the chunked YouTube source. No real network: the fake answers HTTP
 * Range requests (DataSpec position/length) with controlled 206, range-ignored 200, inconsistent
 * headers, EOF and errors.
 */
class QaChunkedRangeTest {
    private enum class Mode { VALID_206, IGNORE_RANGE, BAD_RANGE, PREMATURE_EOF, STATUS, TIMEOUT }

    private data class Opened(val position: Long, val length: Long)

    private class FakeSource(
        private val mode: Mode,
        private val status: Int = 403,
        private val opened: MutableList<Opened>,
    ) : HttpDataSource {
        private var body = ByteArray(0)
        private var cursor = 0
        private var headers: Map<String, List<String>> = emptyMap()
        private var uri: Uri? = null
        private var code = 200

        override fun addTransferListener(transferListener: TransferListener) = Unit
        override fun setRequestProperty(name: String, value: String) = Unit
        override fun clearRequestProperty(name: String) = Unit
        override fun clearAllRequestProperties() = Unit
        override fun getUri(): Uri? = uri
        override fun getResponseHeaders(): Map<String, List<String>> = headers
        override fun getResponseCode(): Int = code
        override fun close() = Unit

        override fun open(dataSpec: DataSpec): Long {
            if (mode == Mode.TIMEOUT) throw IOException("controlled timeout")
            if (mode == Mode.STATUS) {
                throw HttpDataSource.InvalidResponseCodeException(
                    status, "HTTP $status", null, emptyMap(), dataSpec, ByteArray(0)
                )
            }
            uri = dataSpec.uri
            opened += Opened(dataSpec.position, dataSpec.length)
            val total = dataSpec.uri.getQueryParameter("clen")?.toLongOrNull() ?: 4096L
            val start = dataSpec.position
            val end = if (dataSpec.length == C.LENGTH_UNSET.toLong()) {
                total - 1
            } else {
                minOf(start + dataSpec.length, total) - 1
            }
            code = if (mode == Mode.IGNORE_RANGE) 200 else 206
            if (mode == Mode.IGNORE_RANGE) {
                body = ByteArray(total.toInt()) { (it % 251).toByte() }
                headers = emptyMap()
                cursor = 0
                return body.size.toLong()
            }
            if (mode == Mode.PREMATURE_EOF) {
                body = ByteArray(0)
                headers = mapOf("Content-Range" to listOf("bytes $start-${start - 1}/$total"))
                cursor = 0
                return 0L
            }
            val actualStart = if (mode == Mode.BAD_RANGE) start + 1 else start
            val length = (end - start + 1).toInt().coerceAtLeast(0)
            body = ByteArray(length) { ((start + it) % 251).toByte() }
            headers = mapOf("Content-Range" to listOf("bytes $actualStart-$end/$total"))
            cursor = 0
            return body.size.toLong()
        }

        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
            if (cursor >= body.size) return C.RESULT_END_OF_INPUT
            val count = minOf(length, body.size - cursor)
            System.arraycopy(body, cursor, buffer, offset, count)
            cursor += count
            return count
        }
    }

    private class FakeFactory(private val mode: Mode) : HttpDataSource.Factory {
        val opened = mutableListOf<Opened>()
        override fun createDataSource(): HttpDataSource = FakeSource(mode, opened = opened)
        override fun setDefaultRequestProperties(defaultRequestProperties: Map<String, String>): HttpDataSource.Factory = this
    }

    private fun source(mode: Mode): Pair<ChunkedYouTubeDataSource, MutableList<Opened>> {
        val factory = FakeFactory(mode)
        val source = ChunkedYouTubeDataSource(
            InstrumentationRegistry.getInstrumentation().targetContext,
            factory,
        )
        return source to factory.opened
    }

    private fun spec(position: Long = 0L, clen: Int = 4096, client: String = "VISIONOS") = DataSpec.Builder()
        .setUri(Uri.parse("https://rr1.googlevideo.com/videoplayback?c=$client&clen=$clen"))
        .setPosition(position)
        .setLength(C.LENGTH_UNSET.toLong())
        .build()

    @Test fun valid206DeliversTheRequestedBytesThroughAnHttpRange() {
        val (source, opened) = source(Mode.VALID_206)
        val reported = source.open(spec())
        assertTrue(reported == 4096L)
        assertEquals(listOf(Opened(0L, 4096L)), opened)
        val buffer = ByteArray(64)
        assertTrue(source.read(buffer, 0, buffer.size) == buffer.size)
        assertArrayEquals(ByteArray(64) { (it % 251).toByte() }, buffer)
        source.close()
    }

    @Test fun narrowClientSplitsIntoBoundedRangeRequestsAcrossTheWholeStream() {
        val (source, opened) = source(Mode.VALID_206)
        assertTrue(source.open(spec(clen = 1_000_000, client = "ANDROID_VR")) == 1_000_000L)
        val all = ByteArray(1_000_000)
        var offset = 0
        while (offset < all.size) {
            val read = source.read(all, offset, all.size - offset)
            if (read == C.RESULT_END_OF_INPUT) break
            offset += read
        }
        assertEquals(all.size, offset)
        assertEquals(
            listOf(Opened(0L, 512 * 1024L), Opened(512 * 1024L, 1_000_000L - 512 * 1024L)),
            opened,
        )
        assertArrayEquals(ByteArray(all.size) { (it % 251).toByte() }, all)
        source.close()
    }

    @Test fun rangeIgnoredAtNonZeroPositionFailsInsteadOfPlayingFromByteZero() {
        val (source, _) = source(Mode.IGNORE_RANGE)
        val error = runCatching { source.open(spec(position = 600_000L, clen = 2_000_000)) }.exceptionOrNull()
        assertTrue(error is IOException)
        assertTrue(error?.message?.contains("Range request was ignored") == true)
    }

    @Test fun inconsistentContentRangeFailsAndPrematureEofIsBounded() {
        val (bad, _) = source(Mode.BAD_RANGE)
        val badError = runCatching { bad.open(spec(position = 10L)) }.exceptionOrNull()
        assertTrue(badError is IOException)
        assertTrue(badError?.message?.contains("Range response starts at") == true)

        val (eof, _) = source(Mode.PREMATURE_EOF)
        assertTrue(eof.open(spec()) == 4096L)
        val read = eof.read(ByteArray(8), 0, 8)
        assertEquals(C.RESULT_END_OF_INPUT, read)
    }

    @Test fun httpStatusesAndTimeoutReachTheRecoveryLayerAsFailures() {
        for (status in listOf(403, 410, 416, 429)) {
            val (source, _) = source(Mode.STATUS)
            val error = runCatching { source.open(spec()) }.exceptionOrNull()
            assertTrue("status $status", error is HttpDataSource.InvalidResponseCodeException)
        }
        val (timeout, _) = source(Mode.TIMEOUT)
        assertTrue(runCatching { timeout.open(spec()) }.exceptionOrNull() is IOException)
    }
}
