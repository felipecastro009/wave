package com.wave.music

import java.io.IOException
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.CookieJar
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.schabi.newpipe.extractor.NewPipe
import org.schabi.newpipe.extractor.ServiceList
import org.schabi.newpipe.extractor.downloader.Downloader
import org.schabi.newpipe.extractor.downloader.Request as NewPipeRequest
import org.schabi.newpipe.extractor.downloader.Response as NewPipeResponse
import org.schabi.newpipe.extractor.stream.DeliveryMethod
import org.schabi.newpipe.extractor.stream.StreamType
import org.schabi.newpipe.extractor.stream.StreamInfo

/** One progressive audio stream returned by NewPipeExtractor; never treated as lossless. */
internal data class NewPipeAudioStream(
    val url: String,
    val mimeType: String,
    val codec: String,
    val bitrateKbps: Int,
    val expiresAtMs: Long? = null
)

internal interface NewPipeAudioProvider {
    suspend fun fetchAudioStreams(videoId: String): List<NewPipeAudioStream>
}

/** Bounded marker so NewPipe URLs never pass through the native YouTube chunked client or its UA ladder. */
internal object NewPipeUrlRegistry {
    private val uris = object : LinkedHashMap<String, Unit>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Unit>?) = size > 32
    }

    @Synchronized fun register(uri: String) { uris[uri] = Unit }
    @Synchronized fun contains(uri: String): Boolean = uris.containsKey(uri)
    @Synchronized fun clear() = uris.clear()
}

internal fun selectNewPipeAudioStream(
    candidates: List<NewPipeAudioStream>,
    quality: AudioQuality,
    excludeUri: String?,
    nowMs: Long
): NewPipeAudioStream? {
    val valid = candidates.filter { candidate ->
        candidate.url.startsWith("https://", ignoreCase = true) &&
            candidate.url != excludeUri &&
            candidate.mimeType.startsWith("audio/", ignoreCase = true) &&
            candidate.codec.isNotBlank() &&
            (candidate.expiresAtMs == null || candidate.expiresAtMs > nowMs)
    }
    return when (quality) {
        AudioQuality.High -> valid.maxByOrNull { it.bitrateKbps }
        AudioQuality.Normal -> valid.filter { it.bitrateKbps <= 135_000 }
            .maxByOrNull { it.bitrateKbps } ?: valid.minByOrNull { it.bitrateKbps }
        AudioQuality.DataSaver -> valid.filter { it.bitrateKbps >= 40_000 }
            .minByOrNull { it.bitrateKbps } ?: valid.minByOrNull { it.bitrateKbps }
    }
}

private fun expireAtMs(url: String): Long? =
    url.toHttpUrlOrNull()?.queryParameter("expire")?.toLongOrNull()?.times(1_000L)

/**
 * Last-resort YouTube audio extraction. It is only called by the YouTube source after the native
 * resolver returned no usable URL or by the engine's recovery path. It is not a new source and
 * never applies to local/downloads/Muzo URLs.
 */
internal class NewPipeAudioFallback(
    private val provider: NewPipeAudioProvider,
    private val timeoutMs: Long = 8_000L,
    private val now: () -> Long = { System.currentTimeMillis() }
) {
    private val inFlight = ConcurrentHashMap<String, CompletableDeferred<List<NewPipeAudioStream>>>()

    suspend fun resolve(videoId: String, quality: AudioQuality, excludeUri: String?): NewPipeAudioStream? = coroutineScope {
        val deferred = CompletableDeferred<List<NewPipeAudioStream>>()
        val existing = inFlight.putIfAbsent(videoId, deferred)
        val candidates = if (existing != null) {
            withTimeoutOrNull(timeoutMs) { existing.await() }.orEmpty()
        } else {
            try {
                val fetched = try {
                    withTimeoutOrNull(timeoutMs) { provider.fetchAudioStreams(videoId) }.orEmpty()
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    emptyList()
                }
                deferred.complete(fetched)
                fetched
            } catch (e: CancellationException) {
                deferred.completeExceptionally(e)
                throw e
            } finally {
                inFlight.remove(videoId, deferred)
            }
        }
        selectNewPipeAudioStream(candidates, quality, excludeUri, now())?.also {
            NewPipeUrlRegistry.register(it.url)
            if (BuildConfig.QA_FAULTS) runCatching { android.util.Log.i("WaveQa", "newpipe_selected") }
        }
    }
}

/** Official extractor adapter. No Wave cookies, Muzo credentials or provider Authorization headers go in. */
internal class NewPipeExtractorProvider(
    private val client: OkHttpClient = defaultClient()
) : NewPipeAudioProvider {
    private val initialized = Any()
    @Volatile private var ready = false

    private fun ensureInitialized() {
        if (ready) return
        synchronized(initialized) {
            if (!ready) {
                NewPipe.init(NewPipeOkHttpDownloader(client))
                ready = true
            }
        }
    }

    override suspend fun fetchAudioStreams(videoId: String): List<NewPipeAudioStream> = withContext(Dispatchers.IO) {
        if (QaFaults.failNewPipe()) return@withContext emptyList()
        if (!Regex("^[A-Za-z0-9_-]{6,32}$").matches(videoId)) return@withContext emptyList()
        ensureInitialized()
        val info = try {
            StreamInfo.getInfo(ServiceList.YouTube, "https://www.youtube.com/watch?v=$videoId")
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            return@withContext emptyList()
        }
        if (info.streamType == StreamType.LIVE_STREAM || info.streamType == StreamType.AUDIO_LIVE_STREAM) {
            return@withContext emptyList()
        }
        info.audioStreams.mapNotNull { stream ->
            if (stream.deliveryMethod != DeliveryMethod.PROGRESSIVE_HTTP || !stream.isUrl) return@mapNotNull null
            val format = stream.format ?: return@mapNotNull null
            val mime = format.mimeType.lowercase(Locale.ROOT)
            if (!mime.startsWith("audio/")) return@mapNotNull null
            val url = stream.content
            if (!url.startsWith("https://", ignoreCase = true)) return@mapNotNull null
            val bitrate = (stream.averageBitrate.takeIf { it > 0 } ?: stream.bitrate).coerceAtLeast(0)
            NewPipeAudioStream(
                url = url,
                mimeType = mime,
                codec = stream.codec?.takeIf { it.isNotBlank() } ?: format.name,
                bitrateKbps = bitrate,
                expiresAtMs = expireAtMs(url)
            )
        }
    }

    private class NewPipeOkHttpDownloader(private val client: OkHttpClient) : Downloader() {
        override fun execute(request: NewPipeRequest): NewPipeResponse {
            val builder = Request.Builder().url(request.url())
            request.headers().forEach { (name, values) ->
                if (name.equals("Cookie", true) || name.equals("Authorization", true) ||
                    name.equals("Proxy-Authorization", true)
                ) return@forEach
                values.forEach { builder.addHeader(name, it) }
            }
            val method = request.httpMethod().uppercase(Locale.ROOT)
            val data = request.dataToSend()
            when (method) {
                "GET" -> builder.get()
                "HEAD" -> builder.head()
                "POST" -> builder.post(data?.toRequestBody(null) ?: ByteArray(0).toRequestBody(null))
                else -> throw IOException("Unsupported NewPipe downloader method $method")
            }
            client.newCall(builder.build()).execute().use { response ->
                return NewPipeResponse(
                    response.code,
                    response.message,
                    response.headers.toMultimap(),
                    response.body?.string().orEmpty(),
                    response.request.url.toString()
                )
            }
        }
    }

    private companion object {
        fun defaultClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(8, TimeUnit.SECONDS)
            .readTimeout(12, TimeUnit.SECONDS)
            .callTimeout(20, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .cookieJar(CookieJar.NO_COOKIES)
            .qaAudit()
            .build()
    }
}
