package com.wave.music

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.TransferListener
import androidx.test.platform.app.InstrumentationRegistry
import java.io.IOException
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * QA transport matrix for the chunked YouTube source. No real network: the fake answers
 * Range requests with controlled 206, range-ignored 200, inconsistent headers, EOF and errors.
 */
class QaChunkedRangeTest {
    private enum class Mode { VALID_206, IGNORE_RANGE, BAD_RANGE, PREMATURE_EOF, STATUS, TIMEOUT }

    private class FakeSource(private val mode: Mode, private val status: Int = 403) : HttpDataSource {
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
            code = if (mode == Mode.IGNORE_RANGE) 200 else 206
            val range = dataSpec.uri.getQueryParameter("range").orEmpty()
            val start = range.substringBefore('-').toLongOrNull() ?: 0L
            val end = range.substringAfter('-', "").toLongOrNull() ?: 4095L
            if (mode == Mode.IGNORE_RANGE) {
                body = ByteArray(4096) { (it % 251).toByte() }
                headers = emptyMap()
                cursor = 0
                return body.size.toLong()
            }
            if (mode == Mode.PREMATURE_EOF) {
                body = ByteArray(0)
                headers = mapOf("Content-Range" to listOf("bytes $start-${start - 1}/4096"))
                cursor = 0
                return 0L
            }
            val actualStart = if (mode == Mode.BAD_RANGE) start + 1 else start
            val length = (end - start + 1).toInt().coerceAtLeast(0)
            body = ByteArray(length) { ((start + it) % 251).toByte() }
            headers = mapOf("Content-Range" to listOf("bytes $actualStart-$end/4096"))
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
        override fun createDataSource(): HttpDataSource = FakeSource(mode)
        override fun setDefaultRequestProperties(defaultRequestProperties: Map<String, String>): HttpDataSource.Factory = this
    }

    private fun source(mode: Mode) = ChunkedYouTubeDataSource(
        InstrumentationRegistry.getInstrumentation().targetContext,
        FakeFactory(mode)
    )

    private fun spec(position: Long = 0L, clen: Int = 4096) = DataSpec.Builder()
        .setUri(Uri.parse("https://rr1.googlevideo.com/videoplayback?c=VISIONOS&clen=$clen"))
        .setPosition(position)
        .setLength(C.LENGTH_UNSET.toLong())
        .build()

    @Test fun valid206DeliversTheRequestedBytes() {
        val source = source(Mode.VALID_206)
        val opened = source.open(spec())
        assertTrue(opened == 4096L)
        val buffer = ByteArray(64)
        assertTrue(source.read(buffer, 0, buffer.size) == buffer.size)
        assertArrayEquals(ByteArray(64) { (it % 251).toByte() }, buffer)
        source.close()
    }

    @Test fun rangeIgnoredAtNonZeroPositionFailsInsteadOfPlayingFromByteZero() {
        val source = source(Mode.IGNORE_RANGE)
        val error = runCatching { source.open(spec(position = 600_000L, clen = 2_000_000)) }.exceptionOrNull()
        assertTrue(error is IOException)
        assertTrue(error?.message?.contains("Range request was ignored") == true)
    }

    @Test fun inconsistentContentRangeAndPrematureEofAreFailures() {
        val bad = source(Mode.BAD_RANGE)
        val badError = runCatching { bad.open(spec()) }.exceptionOrNull()
        assertTrue(badError is IOException)
        assertTrue(badError?.message?.contains("Range response starts at") == true)

        val eof = source(Mode.PREMATURE_EOF)
        assertTrue(eof.open(spec()) == 4096L)
        val eofError = runCatching { eof.read(ByteArray(8), 0, 8) }.exceptionOrNull()
        assertTrue(eofError is IOException)
        assertTrue(eofError?.message?.contains("Empty range response") == true)
    }

    @Test fun httpStatusesAndTimeoutReachTheRecoveryLayerAsFailures() {
        for (status in listOf(403, 410, 416, 429)) {
            val source = source(Mode.STATUS)
            val error = runCatching { source.open(spec()) }.exceptionOrNull()
            assertTrue("status $status", error is HttpDataSource.InvalidResponseCodeException)
        }
        val timeout = source(Mode.TIMEOUT)
        assertTrue(runCatching { timeout.open(spec()) }.exceptionOrNull() is IOException)
    }
}
