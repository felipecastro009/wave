// SPDX-License-Identifier: GPL-3.0-or-later
// Adapted from Barr-Music (GPL-3.0), shared/.../data/innertube/InnerTubeXResolver.kt.
package com.wave.music

import android.content.Context
import android.webkit.CookieManager
import com.metrolist.innertubex.InnerTube
import com.metrolist.innertubex.InnerTubeLogLevel
import com.metrolist.innertubex.InnerTubeLogger
import com.metrolist.innertubex.cipher.PlayerConfigRepository
import com.metrolist.innertubex.cipher.RemotePlayerConfigStore
import com.metrolist.innertubex.cipher.YouTubeCipherService
import com.metrolist.innertubex.extraction.AudioQuality
import com.metrolist.innertubex.extraction.ContentHints
import com.metrolist.innertubex.extraction.ExtractedStream
import com.metrolist.innertubex.extraction.InnerTubeExtractor
import com.metrolist.innertubex.extraction.PoTokenResult
import com.metrolist.innertubex.extraction.TokenProvider
import com.metrolist.innertubex.extraction.TokenProviderCapabilities
import com.metrolist.innertubex.extraction.YtConfigParserImpl
import com.metrolist.innertubex.extraction.generateClientPlaybackNonce
import com.metrolist.innertubex.extraction.strategy.PoTokenProviderKind
import com.metrolist.innertubex.models.YouTubeLocale
import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.serialization.kotlinx.json.json
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.Json
import okhttp3.Interceptor
import okio.Buffer

/**
 * YouTube stream extraction through InnerTubeX's live client catalog and cipher tiers, with a
 * post-1 MiB probe before a URL reaches the player. Falls back to the existing native ladder in
 * callers when this returns null.
 */
internal object InnerTubeXResolver {
    private const val TAG = "InnerTubeX"

    class Extracted(
        val videoId: String,
        val url: String,
        val kbps: Int,
        val mimeType: String,
        val loudnessDb: Double?,
        val clientName: String,
        val profileId: String,
        val headers: Map<String, String>,
    )

    interface ConfigStore {
        fun getString(key: String): String?
        fun getLong(key: String): Long?
        fun putString(key: String, value: String)
        fun putLong(key: String, value: Long)
    }

    @Volatile var debugLogging: Boolean = BuildConfig.DEBUG

    private var prefs: ConfigStore? = null
    private var poTokens: TokenProvider? = null
    private var playerDir: File? = null
    private var warmup: Job? = null
    @Volatile private var initialized: Boolean = false

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val sessionLock = Mutex()
    @Volatile private var visitorData: String? = null
    @Volatile private var visitorCookie: String? = null
    private val probe = StreamProbe()

    /** Installs the Android platform hooks. Safe to call more than once. */
    fun init(context: Context) {
        if (initialized) return
        synchronized(this) {
            if (initialized) return
            val app = context.applicationContext
            val networkPrefs = app.getSharedPreferences("youtube_network", Context.MODE_PRIVATE)
            YouTubeAddressFamily.install(object : YouTubeAddressFamily.Store {
                override fun read(): String? = networkPrefs.getString("ipv4_networks", null)
                override fun write(value: String) = networkPrefs.edit().putString("ipv4_networks", value).apply()
            })
            AndroidNetworkKey.install(app)
            val prefsFile = app.getSharedPreferences("innertubex_player_config", Context.MODE_PRIVATE)
            prefs = object : ConfigStore {
                override fun getString(key: String): String? = prefsFile.getString(key, null)
                override fun getLong(key: String): Long? = if (prefsFile.contains(key)) prefsFile.getLong(key, 0L) else null
                override fun putString(key: String, value: String) {
                    prefsFile.edit().putString(key, value).apply()
                }
                override fun putLong(key: String, value: Long) {
                    prefsFile.edit().putLong(key, value).apply()
                }
            }
            val webViewSupported by lazy { runCatching { CookieManager.getInstance() }.isSuccess }
            val generator = PoTokenGenerator(
                createMinter = { PoTokenWebView.getNewPoTokenGenerator(app) },
                available = { webViewSupported },
            )
            poTokens = generator.asTokenProvider()
            playerDir = File(app.filesDir, "innertubex_players").apply { mkdirs() }
            initialized = true
            scope.launch {
                cipherService.setPreprocessedPlayerCache(::readPlayer, ::writePlayer)
                if (!BuildConfig.QA_AUDIT) warm(WARM_DELAY_MS)
            }
        }
    }

    private fun warm(delayMs: Long) {
        warmup?.cancel()
        warmup = scope.launch {
            delay(delayMs)
            runCatching {
                innerTube.locale = YouTubeLocale(gl = YtClientIdentity.currentGl(), hl = YtClientIdentity.currentHl())
                extractor.prewarm()
            }.onFailure { if (it is CancellationException) throw it }
                .onFailure { debugLog { "InnerTubeX warm-up failed ${it.javaClass.simpleName}" } }
        }
    }

    private fun readPlayer(key: String): String? =
        playerDir?.let { File(it, key) }?.takeIf { it.isFile }?.readText()

    private fun writePlayer(key: String, value: String?) {
        val dir = playerDir ?: return
        val file = File(dir, key)
        if (value == null) {
            file.delete()
            return
        }
        val tmp = File(dir, "$key.tmp")
        tmp.writeText(value)
        tmp.renameTo(file)
        dir.listFiles()?.filter { !it.name.endsWith(".tmp") }?.sortedByDescending { it.lastModified() }
            ?.drop(KEPT_PLAYERS)?.forEach { it.delete() }
    }

    private val tokenProvider = object : TokenProvider {
        override val capabilities: TokenProviderCapabilities
            get() = poTokens?.capabilities ?: TokenProviderCapabilities(providers = emptySet(), usesWebView = false)

        override suspend fun getPoToken(videoId: String, visitorData: String, cookie: String?): PoTokenResult? =
            poTokens?.getPoToken(videoId, visitorData, cookie)

        override suspend fun close() {
            poTokens?.close()
        }
    }

    private val playabilityInterceptor = Interceptor { chain ->
        val request = chain.request()
        val response = chain.proceed(request)
        if (request.url.encodedPath.endsWith("/player") && response.isSuccessful) {
            runCatching {
                val sent = request.body?.takeIf { !it.isOneShot() && it.contentLength() in 0..MAX_REQUEST_BYTES }
                    ?.let { body -> Buffer().also(body::writeTo).readUtf8() }.orEmpty()
                val head = response.peekBody(PEEK_BYTES).string()
                val status = PLAYABILITY.find(head) ?: return@runCatching
                val state = status.groupValues[1]
                if (state != "OK") {
                    val client = CLIENT_NAME.find(sent)?.groupValues?.get(1) ?: "?"
                    debugLog { "player $client: $state" }
                }
            }
        }
        response
    }

    private val http: HttpClient by lazy {
        val client = YOUTUBE_HTTP.newBuilder().addInterceptor(playabilityInterceptor).build()
        HttpClient(OkHttp) {
            engine { preconfigured = client }
            install(ContentNegotiation) {
                json(Json { ignoreUnknownKeys = true; explicitNulls = false; encodeDefaults = true })
            }
            install(HttpTimeout) {
                requestTimeoutMillis = 30_000
                connectTimeoutMillis = 15_000
                socketTimeoutMillis = 20_000
            }
            expectSuccess = false
        }
    }

    private val logger = InnerTubeLogger { event ->
        if (event.level == InnerTubeLogLevel.DEBUG && !debugLogging) return@InnerTubeLogger
        runCatching { PoTokenLog.d(TAG, "${event.tag}: ${event.message}") }
    }

    private val repository = object : PlayerConfigRepository {
        override val enabled: Boolean get() = prefs != null
        override val sourceUrl: String = PLAYER_CONFIG_URL
        override val defaultSourceUrl: String = PLAYER_CONFIG_URL
        override var cachedJson: String
            get() = prefs?.getString("json").orEmpty()
            set(value) { prefs?.putString("json", value) }
        override var cachedAtMs: Long
            get() = prefs?.getLong("cached_at_ms") ?: 0L
            set(value) { prefs?.putLong("cached_at_ms", value) }
        override var cachedSourceUrl: String
            get() = prefs?.getString("source_url").orEmpty()
            set(value) { prefs?.putString("source_url", value) }
        override var cachedEtag: String
            get() = prefs?.getString("etag").orEmpty()
            set(value) { prefs?.putString("etag", value) }
    }

    private val innerTube = InnerTube(http, logger = logger)
    private val remoteStore = RemotePlayerConfigStore(http, repository, logger)
    private val cipherService = YouTubeCipherService(http, remoteStore, logger)
    private val extractor = InnerTubeExtractor(
        configParser = YtConfigParserImpl(http, innerTube, remoteStore, logger),
        cipherService = cipherService,
        innerTube = innerTube,
        tokenProvider = tokenProvider,
        logger = logger,
    )

    private val minted = ConcurrentHashMap<String, Extracted>()
    private val excluded = ConcurrentHashMap<String, ConcurrentHashMap<String, Long>>()

    private suspend fun ensureVisitor(cookie: String?): String? {
        val cached = visitorData
        if (!cached.isNullOrBlank() && visitorCookie == cookie) return cached
        return sessionLock.withLock {
            val again = visitorData
            if (!again.isNullOrBlank() && visitorCookie == cookie) return@withLock again
            val fresh = runCatching { innerTube.fetchFreshVisitorData() }.getOrNull()?.takeIf { it.isNotBlank() }
            fresh?.let {
                visitorData = it
                visitorCookie = cookie
            }
            fresh
        }
    }

    /**
     * Extracts one playable audio stream for [videoId]. Refused URLs are discarded and the client
     * is excluded before another attempt; a 403 past the boundary may start one IPv4 trial.
     */
    suspend fun extract(
        videoId: String,
        maxKbps: Int = 256,
        cookie: String? = null,
        uploaded: Boolean = false,
        premium: Boolean = false,
    ): Extracted? {
        if (!initialized || !SAFE_VIDEO_ID.matches(videoId)) return null
        innerTube.locale = YouTubeLocale(gl = YtClientIdentity.currentGl(), hl = YtClientIdentity.currentHl())
        innerTube.cookie = cookie
        innerTube.visitorData = ensureVisitor(cookie)

        val hints = ContentHints(isUploaded = true.takeIf { uploaded })
            .withPremium(premium && maxKbps >= PREMIUM_OPUS_KBPS)
            .withStreamCapabilities(allowHls = false, allowSabr = false, allowBoundedRange = true)
        val audioQuality = if (maxKbps <= LOW_KBPS) AudioQuality.LOW else AudioQuality.AUTO
        var skip = excludedFor(videoId)
        var trialKey: String? = null
        try {
            repeat(MAX_PROBE_ROUNDS) {
                val stream: ExtractedStream = try {
                    extractor.extract(
                        videoId = videoId,
                        hints = hints,
                        excludedClients = skip,
                        audioQuality = audioQuality,
                        clientPlaybackNonce = generateClientPlaybackNonce(),
                    ) ?: return null
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    debugLog { "InnerTubeX extract failed ${e.javaClass.simpleName}" }
                    return null
                }
                if (stream.sabrBootstrap != null) {
                    exclude(videoId, stream.profileId)
                    skip += stream.profileId
                    return@repeat
                }
                val ext = remember(videoId, stream) ?: return null
                val verdict = probe.probe(ext.url)
                if (trialKey != null) {
                    YouTubeAddressFamily.endTrial(trialKey, played = verdict == ProbeVerdict.OK)
                    trialKey = null
                }
                if (verdict == ProbeVerdict.OK) return ext
                exclude(videoId, ext.profileId)
                if (verdict == ProbeVerdict.REFUSED) {
                    onRefusedInternal(ext)
                    if (trialKey == null) trialKey = YouTubeAddressFamily.beginTrial()
                }
                skip += ext.profileId
            }
        } finally {
            if (trialKey != null) YouTubeAddressFamily.endTrial(trialKey, played = false)
        }
        return null
    }

    private fun remember(videoId: String, stream: ExtractedStream): Extracted? {
        val url = stream.audioUrl.takeIf { it.startsWith("https://", ignoreCase = true) } ?: return null
        val mime = stream.mimeType.orEmpty()
        val extracted = Extracted(
            videoId = videoId,
            url = url,
            kbps = ((stream.bitrate ?: 0) / 1000).coerceAtLeast(0),
            mimeType = if (stream.codecs.isNullOrBlank()) mime else "$mime; codecs=\"${stream.codecs}\"",
            loudnessDb = stream.loudnessDb ?: stream.perceptualLoudnessDb,
            clientName = stream.clientName,
            profileId = stream.profileId,
            headers = stream.headers,
        )
        extracted.loudnessDb?.takeIf { it.isFinite() }?.let { db ->
            TrackLoudnessCache.put(videoId, db.toFloat())
        }
        if (minted.size >= MAX_REMEMBERED) minted.clear()
        minted[extracted.url] = extracted
        return extracted
    }

    /** Headers the media fetch for [url] must carry when InnerTubeX minted it. */
    fun headersFor(url: String): Map<String, String>? = minted[url]?.headers?.takeIf { it.isNotEmpty() }

    /** Records that googlevideo refused [url] mid-playback. Returns its videoId, or null if unknown. */
    fun onRefused(url: String): String? {
        val refused = minted.remove(url) ?: return null
        onRefusedInternal(refused)
        return refused.videoId
    }

    private fun onRefusedInternal(refused: Extracted) {
        exclude(refused.videoId, refused.profileId)
        scope.launch { runCatching { cipherService.refreshAfterStreamRejection() } }
    }

    fun exclude(videoId: String, profileId: String) {
        excluded.getOrPut(videoId) { ConcurrentHashMap() }[profileId] = monotonicNowMs() + EXCLUDE_MS
    }

    private fun excludedFor(videoId: String): Set<String> {
        val entries = excluded[videoId] ?: return emptySet()
        val now = monotonicNowMs()
        entries.entries.removeAll { it.value <= now }
        return entries.keys.toSet()
    }

    private fun monotonicNowMs(): Long = System.nanoTime() / 1_000_000L

    fun onSessionChanged() {
        excluded.clear()
        minted.clear()
        visitorData = null
        visitorCookie = null
        if (initialized) warm(0)
    }

    private const val PLAYER_CONFIG_URL =
        "https://raw.githubusercontent.com/ZemerTeam/zemer-cipher/master/library/src/main/assets/player_configs.json"
    private const val LOW_KBPS = 64
    private const val PREMIUM_OPUS_KBPS = 256
    private const val EXCLUDE_MS = 10 * 60 * 1000L
    private const val MAX_REMEMBERED = 64
    private const val WARM_DELAY_MS = 2_000L
    private const val KEPT_PLAYERS = 3
    private const val MAX_PROBE_ROUNDS = 3
    private const val PEEK_BYTES = 64L * 1024
    private const val MAX_REQUEST_BYTES = 64L * 1024
    private val SAFE_VIDEO_ID = Regex("^[A-Za-z0-9_-]{6,32}$")
    private val PLAYABILITY =
        Regex(""""playabilityStatus"\s*:\s*\{\s*"status"\s*:\s*"([A-Z_]+)"""")
    private val CLIENT_NAME = Regex(""""clientName"\s*:\s*"([A-Z0-9_]+)"""")

    @Suppress("unused")
    private val poTokenKinds = PoTokenProviderKind.entries
}
