// SPDX-License-Identifier: GPL-3.0-or-later
// Adapted from Barr-Music (GPL-3.0), app/.../playback/ChunkedDataSource.kt.
package com.wave.music

import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.TransferListener
import java.io.InterruptedIOException

/**
 * Fetches a stream as a run of bounded ranges instead of one open-ended read.
 *
 * googlevideo paces a continuous response down to roughly playback speed; asking for bounded
 * ranges serves each one at line rate. The range is sent as a normal HTTP range through
 * [DataSpec.position] / [DataSpec.length], never as a query parameter, and the public total comes
 * from `clen`.
 *
 * Transparent to everything above it: [androidx.media3.datasource.cache.CacheDataSource] sees one
 * continuous stream of the length it asked for, and a range that ends early is reopened for the
 * part that did not arrive.
 */
@OptIn(UnstableApi::class)
internal class ChunkedDataSource(
    private val upstream: DataSource,
    private val chunkBytes: Long,
    private val onRefused: (url: String, responseCode: Int) -> Unit = { _, _ -> },
) : DataSource {

    private var baseSpec: DataSpec? = null
    private var position = 0L
    private var bytesRemaining = 0L
    private var chunkRemaining = 0L
    private var chunkOpen = false
    private var rangeBytes = chunkBytes

    /** Set when the request cannot be improved on, and is simply forwarded. */
    private var passthrough = false

    override fun addTransferListener(transferListener: TransferListener) {
        upstream.addTransferListener(transferListener)
    }

    /**
     * The total size has to be known up front, or there is no way to say where the last range ends.
     * Every progressive googlevideo URL carries it as `clen`; anything else is forwarded as-is.
     */
    override fun open(dataSpec: DataSpec): Long {
        close()
        baseSpec = dataSpec
        position = dataSpec.position

        val total = dataSpec.uri.getQueryParameter("clen")?.toLongOrNull()
        if (total == null) {
            passthrough = true
            chunkOpen = true
            try {
                return upstream.open(dataSpec)
            } catch (e: Exception) {
                report(dataSpec.uri.toString(), e)
                throw e
            }
        }

        passthrough = false
        val end = if (dataSpec.length == C.LENGTH_UNSET.toLong()) {
            total
        } else {
            minOf(total, position + dataSpec.length)
        }
        bytesRemaining = (end - position).coerceAtLeast(0L)
        rangeBytes = minOf(chunkBytes, YouTubePlayerClient.rangeBytesFor(dataSpec.uri.toString()))
        if (bytesRemaining > 0) openChunk()
        return bytesRemaining
    }

    private fun openChunk() {
        val length = minOf(rangeBytes, bytesRemaining)
        val spec = requireNotNull(baseSpec).buildUpon()
            .setPosition(position)
            .setLength(length)
            .build()
        try {
            upstream.open(spec)
            validateRangeResponse(position)
        } catch (e: Exception) {
            runCatching { upstream.close() }
            chunkOpen = false
            report(spec.uri.toString(), e)
            throw e
        }
        chunkRemaining = length
        chunkOpen = true
    }

    /**
     * Wave's existing seek-safety rail, kept on top of Barr's Range-based chunks: a ranged
     * response must start exactly at the requested byte. A server that ignores Range and answers
     * byte zero as 200 must fail instead of feeding earlier audio as if it were the seek target.
     */
    private fun validateRangeResponse(expectedStart: Long) {
        if (expectedStart <= 0L) return
        val header = upstream.responseHeaders.entries
            .firstOrNull { it.key.equals("Content-Range", ignoreCase = true) }
            ?.value?.firstOrNull()
        val range = parseContentRange(header)
        if (range == null) {
            throw MediaRangeException("Range request was ignored at position $expectedStart")
        }
        if (range.start != null && range.start != expectedStart) {
            throw MediaRangeException("Range response starts at ${range.start}, expected $expectedStart")
        }
    }

    private fun report(url: String, e: Throwable) {
        if (e is InterruptedIOException) return
        val invalid = generateSequence(e) { current ->
            current.cause?.takeIf { it !== current }
        }.take(16).filterIsInstance<HttpDataSource.InvalidResponseCodeException>().firstOrNull()
        if (invalid != null) {
            onRefused(url, invalid.responseCode)
        }
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (passthrough) return upstream.read(buffer, offset, length)
        if (bytesRemaining == 0L) return C.RESULT_END_OF_INPUT
        if (length == 0) return 0

        repeat(MAX_EMPTY_RANGES) {
            if (chunkRemaining == 0L) {
                closeChunk()
                openChunk()
            }
            val read = try {
                upstream.read(buffer, offset, minOf(length.toLong(), chunkRemaining).toInt())
            } catch (e: Exception) {
                closeChunk()
                report(upstream.uri?.toString() ?: baseSpec?.uri?.toString().orEmpty(), e)
                throw e
            }
            if (read != C.RESULT_END_OF_INPUT) {
                if (read > 0) {
                    position += read
                    chunkRemaining -= read
                    bytesRemaining -= read
                } else {
                    chunkRemaining = 0L
                }
                return read
            }
            chunkRemaining = 0L
        }
        return C.RESULT_END_OF_INPUT
    }

    private fun closeChunk() {
        if (chunkOpen) {
            chunkOpen = false
            runCatching { upstream.close() }
        }
    }

    override fun getUri(): Uri? = upstream.uri ?: baseSpec?.uri

    override fun getResponseHeaders(): Map<String, List<String>> = upstream.responseHeaders

    override fun close() {
        closeChunk()
        baseSpec = null
        bytesRemaining = 0L
        chunkRemaining = 0L
        passthrough = false
    }

    /** Wraps [upstream]'s sources so everything opened through it is ranged. */
    class Factory(
        private val upstream: DataSource.Factory,
        private val chunkBytes: Long,
        private val onRefused: (url: String, responseCode: Int) -> Unit = { _, _ -> },
    ) : DataSource.Factory {
        override fun createDataSource(): DataSource =
            ChunkedDataSource(upstream.createDataSource(), chunkBytes, onRefused)
    }

    private companion object {
        /** Enough to ride out a truncated range, not enough to hang on a dead one. */
        const val MAX_EMPTY_RANGES = 3
    }
}

/**
 * Dresses each real media fetch with the headers of the client that minted its URL. The shared
 * OkHttp factory intentionally carries no default User-Agent, because OkHttpDataSource appends
 * factory properties after request ones and two contradictory agents would go out together.
 */
@OptIn(UnstableApi::class)
internal class YouTubeHeaderDataSource(
    private val upstream: HttpDataSource,
) : HttpDataSource by upstream {
    override fun open(dataSpec: DataSpec): Long {
        upstream.clearAllRequestProperties()
        YouTubePlayerClient.mediaHeadersFor(dataSpec.uri.toString()).forEach { (name, value) ->
            upstream.setRequestProperty(name, value)
        }
        return upstream.open(dataSpec)
    }
}

/**
 * Preserves the explicit native-seek OPEN failure contract around a normal data source: the first
 * failed OPEN for an armed seek reaches Wave's load-error policy wrapped with the exact target.
 */
@OptIn(UnstableApi::class)
internal class NativeSeekOpenGuardedDataSource(
    private val delegate: DataSource,
    private val seekOpenGate: NativeSeekOpenGate?,
) : DataSource {
    override fun addTransferListener(transferListener: TransferListener) {
        delegate.addTransferListener(transferListener)
    }

    override fun open(dataSpec: DataSpec): Long {
        val seek = seekOpenGate?.atOpen(dataSpec)
        try {
            return delegate.open(dataSpec)
        } catch (error: java.io.IOException) {
            if (seek != null) throw NativeSeekOpenFailure(seek, error)
            throw error
        }
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int = delegate.read(buffer, offset, length)
    override fun getUri(): Uri? = delegate.uri
    override fun getResponseHeaders(): Map<String, List<String>> = delegate.responseHeaders
    override fun close() = delegate.close()
}
