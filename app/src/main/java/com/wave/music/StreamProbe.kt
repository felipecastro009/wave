// SPDX-License-Identifier: GPL-3.0-or-later
// Adapted from Barr-Music (GPL-3.0), shared/.../data/innertube/StreamResolver.kt probe().
package com.wave.music

import java.util.concurrent.TimeUnit
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request

internal enum class ProbeVerdict { OK, REFUSED, UNREACHABLE }

/**
 * Reads the URL before trusting it, past googlevideo's 1 MiB authorization boundary when the
 * file is long enough. Catches the common "serves the opening then 403s every real read" URLs
 * before handing them to the player. Requires an audio Content-Type and 16 KiB of actual body.
 */
internal class StreamProbe(
    private val client: OkHttpClient = defaultClient,
    private val headersFor: (String) -> Map<String, String> = { YouTubePlayerClient.mediaHeadersFor(it) },
) {
    suspend fun probe(url: String): ProbeVerdict {
        val length = url.toHttpUrlOrNull()?.queryParameter("clen")?.toLongOrNull()
        val start = if (length != null && length > AUTH_BOUNDARY_BYTES + PROBE_READ_BYTES) AUTH_BOUNDARY_BYTES else 0L
        val window = YouTubePlayerClient.rangeBytesFor(url)
        val range = when {
            window != Long.MAX_VALUE -> "bytes=$start-${minOf(start + window, length ?: Long.MAX_VALUE) - 1}"
            length != null -> "bytes=$start-${length - 1}"
            else -> "bytes=$start-"
        }
        val builder = Request.Builder().url(url).header("Range", range)
        headersFor(url).forEach { (name, value) -> builder.header(name, value) }
        return try {
            // Async + cancellation: this probe runs inside the lossless start budget, so a dead
            // connection must be abandonable instead of pinning the playhead to its own timeout.
            client.executeCancellable(builder.build()) { response ->
                val contentType = response.header("Content-Type")
                when {
                    response.code in REFUSAL_CODES -> ProbeVerdict.REFUSED
                    response.code !in 200..299 && response.code != 416 -> ProbeVerdict.UNREACHABLE
                    contentType?.startsWith("audio/") != true -> ProbeVerdict.REFUSED
                    response.body?.source()?.request(PROBE_READ_BYTES) != true -> ProbeVerdict.UNREACHABLE
                    else -> ProbeVerdict.OK
                }
            }
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            ProbeVerdict.UNREACHABLE
        }
    }

    companion object {
        private val REFUSAL_CODES = setOf(403, 404, 410)
        private const val AUTH_BOUNDARY_BYTES = 1024L * 1024
        private const val PROBE_READ_BYTES = 16L * 1024
        private const val PROBE_TIMEOUT_SECONDS = 6L
        private val defaultClient: OkHttpClient by lazy {
            YOUTUBE_HTTP.newBuilder().callTimeout(PROBE_TIMEOUT_SECONDS, TimeUnit.SECONDS).build()
        }
    }
}
