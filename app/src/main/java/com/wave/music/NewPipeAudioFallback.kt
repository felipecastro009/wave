package com.wave.music

import java.io.IOException
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.CookieJar
import okhttp3.ConnectionPool
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.schabi.newpipe.extractor.NewPipe
import org.schabi.newpipe.extractor.ServiceList
import org.schabi.newpipe.extractor.downloader.Downloader
import org.schabi.newpipe.extractor.downloader.Request as NewPipeRequest
import org.schabi.newpipe.extractor.downloader.Response as NewPipeResponse
import org.schabi.newpipe.extractor.exceptions.AccountTerminatedException
import org.schabi.newpipe.extractor.exceptions.AgeRestrictedContentException
import org.schabi.newpipe.extractor.exceptions.GeographicRestrictionException
import org.schabi.newpipe.extractor.exceptions.PaidContentException
import org.schabi.newpipe.extractor.exceptions.PrivateContentException
import org.schabi.newpipe.extractor.exceptions.ReCaptchaException
import org.schabi.newpipe.extractor.exceptions.SoundCloudGoPlusContentException
import org.schabi.newpipe.extractor.exceptions.UnsupportedContentInCountryException
import org.schabi.newpipe.extractor.exceptions.YoutubeMusicPremiumContentException
import org.schabi.newpipe.extractor.stream.DeliveryMethod
import org.schabi.newpipe.extractor.stream.StreamType

/** One progressive audio stream returned by NewPipeExtractor; never treated as lossless. */
internal data class NewPipeAudioStream(
    val url: String,
    val mimeType: String,
    val codec: String,
    /** Canonical bitrate in kbps (e.g. 128), not bits per second. */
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
        AudioQuality.Normal -> valid.filter { it.bitrateKbps <= NORMAL_MAX_KBPS }
            .maxByOrNull { it.bitrateKbps } ?: valid.minByOrNull { it.bitrateKbps }
        AudioQuality.DataSaver -> valid.filter { it.bitrateKbps >= DATASAVER_MIN_KBPS }
            .minByOrNull { it.bitrateKbps } ?: valid.minByOrNull { it.bitrateKbps }
    }
}

private const val NORMAL_MAX_KBPS = 135
private const val DATASAVER_MIN_KBPS = 40

/** Normalizes extractor bitrate units to kbps. NewPipe reports kbps; older payloads could be bps. */
internal fun normalizeAudioBitrateKbps(raw: Int): Int {
    val value = raw.coerceAtLeast(0)
    return if (value >= 10_000) value / 1_000 else value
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
    private val timeoutMs: Long = 20_000L,
    /** Real builds validate the selected URL past googlevideo's 1 MiB boundary before playing. */
    private val probe: (suspend (String) -> ProbeVerdict)? = null,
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
        val selected = selectWithProbe(candidates, quality, excludeUri)
        selected?.also {
            NewPipeUrlRegistry.register(it.url)
            if (BuildConfig.QA_FAULTS) runCatching { android.util.Log.i("WaveQa", "newpipe_selected") }
        }
    }

    private suspend fun selectWithProbe(
        candidates: List<NewPipeAudioStream>,
        quality: AudioQuality,
        excludeUri: String?
    ): NewPipeAudioStream? {
        val validator = probe ?: return selectNewPipeAudioStream(candidates, quality, excludeUri, now())
        var excluded = excludeUri
        var trialKey: String? = null
        try {
            repeat(MAX_PROBE_ROUNDS) {
                val candidate = selectNewPipeAudioStream(candidates, quality, excluded, now()) ?: return null
                val verdict = validator(candidate.url)
                if (trialKey != null) {
                    YouTubeAddressFamily.endTrial(trialKey, played = verdict == ProbeVerdict.OK)
                    trialKey = null
                }
                if (verdict == ProbeVerdict.OK) return candidate
                if (verdict == ProbeVerdict.REFUSED && trialKey == null) {
                    trialKey = YouTubeAddressFamily.beginTrial()
                }
                excluded = candidate.url
            }
        } finally {
            if (trialKey != null) YouTubeAddressFamily.endTrial(trialKey, played = false)
        }
        return null
    }

    private companion object {
        const val MAX_PROBE_ROUNDS = 3
    }
}

/** Official extractor adapter. No Wave cookies, Muzo credentials or provider Authorization headers go in. */
internal class NewPipeExtractorProvider(
    private val client: OkHttpClient = defaultClient()
) : NewPipeAudioProvider {
    private val initialized = Any()
    @Volatile private var ready = false
    // Rhino extraction is not re-entrant: concurrent calls degrade from ~1.8s to ~30s.
    private val extractionGate = Mutex()

    private fun ensureInitialized() {
        if (ready) return
        synchronized(initialized) {
            if (!ready) {
                NewPipe.init(NewPipeOkHttpDownloader(client))
                ready = true
            }
        }
    }

    override suspend fun fetchAudioStreams(videoId: String): List<NewPipeAudioStream> {
        if (QaFaults.failNewPipe()) return emptyList()
        if (!SAFE_VIDEO_ID.matches(videoId)) return emptyList()
        if (YouTubeStreamResolver.isKnownUnplayable(videoId)) return emptyList()
        ensureInitialized()
        repeat(EXTRACTION_ATTEMPTS) { attempt ->
            if (attempt > 0) kotlinx.coroutines.delay(EXTRACTION_RETRY_MS * attempt)
            try {
                return extractOnce(videoId)
            } catch (e: CancellationException) {
                throw e
            } catch (e: LinkageError) {
                return emptyList()
            } catch (e: Exception) {
                permanentReason(e)?.let { reason ->
                    YouTubeStreamResolver.rememberUnplayable(videoId, reason)
                    return emptyList()
                }
                debugLog { "NewPipe extraction attempt ${attempt + 1} failed ${e.javaClass.simpleName}" }
            }
        }
        return emptyList()
    }

    private suspend fun extractOnce(videoId: String): List<NewPipeAudioStream> = withContext(Dispatchers.IO) {
        extractionGate.withLock {
            val extractor = ServiceList.YouTube.getStreamExtractor("https://www.youtube.com/watch?v=$videoId")
            extractor.fetchPage()
            if (extractor.streamType == StreamType.LIVE_STREAM || extractor.streamType == StreamType.AUDIO_LIVE_STREAM) {
                return@withLock emptyList()
            }
            extractor.audioStreams.mapNotNull { stream ->
                if (stream.deliveryMethod != DeliveryMethod.PROGRESSIVE_HTTP || !stream.isUrl) return@mapNotNull null
                val format = stream.format ?: return@mapNotNull null
                val mime = format.mimeType.lowercase(Locale.ROOT)
                if (!mime.startsWith("audio/")) return@mapNotNull null
                val url = stream.content
                if (!url.startsWith("https://", ignoreCase = true)) return@mapNotNull null
                val raw = stream.averageBitrate.takeIf { it > 0 } ?: stream.bitrate
                NewPipeAudioStream(
                    url = url,
                    mimeType = mime,
                    codec = stream.codec?.takeIf { it.isNotBlank() } ?: format.name,
                    bitrateKbps = normalizeAudioBitrateKbps(raw),
                    expiresAtMs = expireAtMs(url)
                )
            }
        }
    }

    /** Barr-Music's permanent-content classification: retrying the watch page cannot change it. */
    private fun permanentReason(e: Throwable): String? = when (e) {
        is AgeRestrictedContentException -> "This track is age-restricted"
        is GeographicRestrictionException, is UnsupportedContentInCountryException ->
            "This track isn't available in your country"
        is PaidContentException -> "This track is paid content"
        is YoutubeMusicPremiumContentException -> "This track needs YouTube Music Premium"
        is PrivateContentException -> "This track is private"
        is AccountTerminatedException -> "The channel behind this track was terminated"
        is SoundCloudGoPlusContentException -> "This track needs SoundCloud Go+"
        is ReCaptchaException -> "YouTube asked for a captcha"
        else -> e.cause?.takeIf { it !== e }?.let(::permanentReason)
    }

    private class NewPipeOkHttpDownloader(private val client: OkHttpClient) : Downloader() {
        override fun execute(request: NewPipeRequest): NewPipeResponse {
            // `next` asks what plays after this. fetchPage() requests it unconditionally, but this
            // path never reads related videos and the endpoint can hang for 7-12s on a miss.
            if (NEXT_ENDPOINT in request.url()) {
                return NewPipeResponse(200, "OK", emptyMap(), EMPTY_NEXT_RESPONSE, request.url())
            }
            val builder = Request.Builder().url(request.url())
            var hasUserAgent = false
            request.headers().forEach { (name, values) ->
                if (name.equals("Cookie", true) || name.equals("Authorization", true) ||
                    name.equals("Proxy-Authorization", true)
                ) return@forEach
                if (name.equals("User-Agent", true) && values.isNotEmpty()) hasUserAgent = true
                values.forEach { builder.addHeader(name, it) }
            }
            if (!hasUserAgent) builder.header("User-Agent", CHROME_UA)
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

    internal companion object {
        private const val NEXT_ENDPOINT = "/youtubei/v1/next"
        private const val EXTRACTION_ATTEMPTS = 3
        private const val EXTRACTION_RETRY_MS = 1_000L
        private val SAFE_VIDEO_ID = Regex("^[A-Za-z0-9_-]{6,32}$")
        // Must stay over NewPipe's 50-char minimum JSON response length.
        private const val EMPTY_NEXT_RESPONSE =
            """{"responseContext":{},"contents":{},"currentVideoEndpoint":{},"trackingParams":""}"""
        private const val CHROME_UA =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 " +
                "(KHTML, like Gecko) Chrome/141.0.0.0 Safari/537.36"

        fun defaultClient(): OkHttpClient = OkHttpClient.Builder()
            .dns(YouTubeAddressFamily.dns)
            .addInterceptor(YouTubeAddressFamily.connectGuard)
            .addInterceptor(WaveOfflineNetwork.interceptor("youtube"))
            // owning the pool and pinging HTTP/2 keeps a silently dropped socket from being handed
            // to the next extraction as though it were alive (Barr-Music StreamResolver).
            .connectionPool(ConnectionPool(4, 30, TimeUnit.SECONDS))
            .pingInterval(5, TimeUnit.SECONDS)
            .connectTimeout(8, TimeUnit.SECONDS)
            .readTimeout(12, TimeUnit.SECONDS)
            .callTimeout(5, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .cookieJar(CookieJar.NO_COOKIES)
            .qaAudit()
            .build()
    }
}
