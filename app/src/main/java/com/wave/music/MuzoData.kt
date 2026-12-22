package com.wave.music

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.io.File
import java.io.IOException
import java.security.KeyStore
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.TimeUnit
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext
import okhttp3.CookieJar
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

internal enum class MuzoFailureReason { InvalidInput, InvalidKey, PlanRequired, QuotaExhausted, RateLimited, ConsentRequired, Unavailable, ServiceUnavailable, Network, Unknown }

internal data class MuzoUsage(
    val usedToday: Int = 0,
    val dailyLimit: Int = 0,
    val remainingToday: Int = 0
)

internal data class MuzoAccountState(
    val configured: Boolean = false,
    val connected: Boolean = false,
    val testing: Boolean = false,
    /** Explicit permission for the next eligible paid stream lookup; never implied by the key or source switch. */
    val creditConsent: Boolean = false,
    /** Separate contextual permission to consult Muzo before an earlier free source in Lossless. */
    val usage: MuzoUsage? = null,
    val failure: MuzoFailureReason? = null
)

internal sealed interface MuzoResult<out T> {
    data class Success<T>(val value: T) : MuzoResult<T>
    data class Failure(val reason: MuzoFailureReason, val retryAfterMs: Long? = null) : MuzoResult<Nothing>
}

internal data class MuzoStreamSelection(
    val url: String,
    val urls: List<String>,
    val format: AudioFileFormat,
    val mimeType: String,
    val codec: String,
    val declaredQuality: String?,
    val allowedHosts: Set<String>
)

internal data class MuzoStreamVariants(
    val losslessUrls: List<String> = emptyList(),
    val compressedUrls: List<String> = emptyList(),
    val allowedHosts: Set<String> = emptySet(),
    val declaredQuality: String? = null
) {
    fun select(preferLossless: Boolean, allowFallback: Boolean): MuzoResult<MuzoStreamSelection> {
        val chosen = when {
            preferLossless && losslessUrls.isNotEmpty() -> losslessUrls to AudioFileFormat.FLAC
            !preferLossless && compressedUrls.isNotEmpty() -> compressedUrls to AudioFileFormat.AAC
            losslessUrls.isNotEmpty() -> losslessUrls to AudioFileFormat.FLAC
            allowFallback && compressedUrls.isNotEmpty() -> compressedUrls to AudioFileFormat.AAC
            else -> return MuzoResult.Failure(MuzoFailureReason.Unavailable)
        }
        val urls = chosen.first
        val format = chosen.second
        return MuzoResult.Success(
            MuzoStreamSelection(
                url = urls.first(),
                urls = urls,
                format = format,
                mimeType = if (format == AudioFileFormat.FLAC) "audio/flac" else "audio/mp4",
                codec = if (format == AudioFileFormat.FLAC) "FLAC" else "M4A",
                declaredQuality = declaredQuality,
                allowedHosts = allowedHosts
            )
        )
    }
}

internal class MuzoApiException(val reason: MuzoFailureReason, val retryAfterMs: Long? = null) : Exception(reason.name)

/**
 * Evaluation builds never contact Muzo. The production release compiles this guard away
 * (`QA_BLOCK_MUZO=false`); debug and Motion isolate QA runs from accidental credit use.
 */
internal object QaMuzoGuard {
    private val blocked = AtomicInteger()

    val blockedCount: Int get() = blocked.get()

    fun shouldBlock(channel: String): Boolean {
        if (!BuildConfig.QA_BLOCK_MUZO) return false
        val attempt = blocked.incrementAndGet()
        // No key, URL, query or identifier is logged; only the blocked channel and count.
        runCatching { android.util.Log.w("WaveQaMuzo", "blocked channel=$channel attempt=$attempt") }
        return true
    }
}

internal data class MuzoHttpResponse(val code: Int, val body: String, val retryAfterMs: Long? = null, val error: Throwable? = null)

internal interface MuzoTransport {
    suspend fun get(url: String, headers: Map<String, String>): MuzoHttpResponse
}

/** Separately owned HTTP client for the Muzo API. No Google cookies, no redirects, no logging of headers. */
internal class OkHttpMuzoTransport : MuzoTransport {
    private val client = OkHttpClient.Builder()
        .waveNetwork("muzo")
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .callTimeout(25, TimeUnit.SECONDS)
        .followRedirects(false)
        .followSslRedirects(false)
        .cookieJar(CookieJar.NO_COOKIES)
        .qaAudit()
        .build()

    override suspend fun get(url: String, headers: Map<String, String>): MuzoHttpResponse = withContext(Dispatchers.IO) {
        if (QaMuzoGuard.shouldBlock("api")) {
            return@withContext MuzoHttpResponse(0, "", error = IOException("Muzo blocked in QA build"))
        }
        val request = try {
            Request.Builder().url(url).apply { headers.forEach { (name, value) -> header(name, value) } }.get().build()
        } catch (e: Exception) {
            return@withContext MuzoHttpResponse(0, "", error = e)
        }
        try {
            // Cancellable: the lossless ladder's deadline must be able to abort this paid lookup
            // instead of waiting out the 25s call timeout. A blocking execute() inside
            // withContext(IO) is invisible to coroutine cancellation.
            client.executeCancellable(request) { response ->
                val body = response.body?.string().orEmpty()
                val retryAfter = response.header("Retry-After")?.let(::parseRetryAfterMs)
                MuzoHttpResponse(response.code, body.take(400_000), retryAfter)
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            // A cancelled lookup is not a provider failure; let the deadline reach the caller.
            throw e
        } catch (e: Exception) {
            MuzoHttpResponse(0, "", error = e)
        }
    }

    private fun parseRetryAfterMs(raw: String): Long? {
        raw.trim().toLongOrNull()?.let { return (it * 1_000L).coerceAtLeast(0L) }
        return runCatching {
            val date = java.time.ZonedDateTime.parse(raw, java.time.format.DateTimeFormatter.RFC_1123_DATE_TIME)
            (date.toInstant().toEpochMilli() - System.currentTimeMillis()).coerceAtLeast(0L)
        }.getOrNull()
    }
}

internal class MuzoClient(
    private val baseUrl: HttpUrl = "https://data.kouzu.in".toHttpUrl(),
    private val transport: MuzoTransport = OkHttpMuzoTransport()
) {
    private val videoIdPattern = Regex("^[A-Za-z0-9_-]{11}$")
    private val json = Json { ignoreUnknownKeys = true }

    suspend fun fetchUsage(apiKey: String): MuzoResult<MuzoUsage> {
        val url = baseUrl.newBuilder().addPathSegments("api/v1/user/usage").build().toString()
        val response = transport.get(url, mapOf("X-API-Key" to apiKey))
        transportFailure(response)?.let { return it }
        if (response.code !in 200..299) return MuzoResult.Failure(failureReason(response.code))
        return try {
            val obj = json.parseToJsonElement(response.body).jsonObject
            if (obj.string("status") != "ok" && obj["error"] != null) {
                return MuzoResult.Failure(failureReason(response.code, obj))
            }
            MuzoResult.Success(
                MuzoUsage(
                    usedToday = obj.int("usageToday").coerceAtLeast(0),
                    dailyLimit = obj.int("dailyLimit").coerceAtLeast(0),
                    remainingToday = obj.int("remainingToday").coerceAtLeast(0)
                )
            )
        } catch (_: Exception) {
            MuzoResult.Failure(MuzoFailureReason.Unknown)
        }
    }

    suspend fun resolveStream(videoId: String, preferLossless: Boolean, allowFallback: Boolean): MuzoResult<MuzoStreamSelection> =
        when (val result = resolveStreamVariants(videoId)) {
            is MuzoResult.Success -> result.value.select(preferLossless, allowFallback)
            is MuzoResult.Failure -> result
        }

    /**
     * One paid call returns every playable variant. The manager caches this single payload so
     * changing from the lossless pass to the compressed fallback never becomes a second charge.
     */
    suspend fun resolveStreamVariants(videoId: String): MuzoResult<MuzoStreamVariants> {
        if (!videoIdPattern.matches(videoId)) return MuzoResult.Failure(MuzoFailureReason.InvalidInput)
        val url = baseUrl.newBuilder().addPathSegments("api/v1/stream").addQueryParameter("id", videoId).build().toString()
        val response = transport.get(url, mapOf("Authorization" to "Bearer ${MuzoStreamAuth.currentKey().orEmpty()}"))
        transportFailure(response)?.let { return it }
        if (response.code !in 200..299) return MuzoResult.Failure(failureReason(response.code))
        return try {
            val obj = json.parseToJsonElement(response.body).jsonObject
            val lossless = obj.stringList("losslessUrl", "losslessUrls", "url", "urls")
            val m4a = obj.stringList("m4aUrl", "m4aUrls")
            val allowedHosts = buildSet {
                obj.stringList("cdnInstances").forEach { raw -> httpsHost(raw)?.let(::add) }
                (lossless + m4a).forEach { raw -> httpsHost(raw)?.let(::add) }
            }
            val safeLossless = lossless.filter(::isSafeHttpsUrl)
            val safeCompressed = m4a.filter(::isSafeHttpsUrl)
            MuzoResult.Success(
                MuzoStreamVariants(
                    losslessUrls = safeLossless,
                    compressedUrls = safeCompressed,
                    allowedHosts = allowedHosts,
                    declaredQuality = obj.string("quality")
                )
            )
        } catch (_: Exception) {
            MuzoResult.Failure(MuzoFailureReason.Unknown)
        }
    }

    private fun transportFailure(response: MuzoHttpResponse): MuzoResult.Failure? = when {
        response.error != null || response.code == 0 -> MuzoResult.Failure(MuzoFailureReason.Network)
        response.code == 401 || response.code == 403 -> MuzoResult.Failure(MuzoFailureReason.InvalidKey)
        response.code == 402 -> MuzoResult.Failure(MuzoFailureReason.PlanRequired)
        response.code == 429 -> MuzoResult.Failure(MuzoFailureReason.RateLimited, response.retryAfterMs)
        response.code in 500..599 -> MuzoResult.Failure(MuzoFailureReason.ServiceUnavailable, response.retryAfterMs)
        else -> null
    }

    private fun failureReason(code: Int): MuzoFailureReason = when {
        code == 401 || code == 403 -> MuzoFailureReason.InvalidKey
        code == 402 -> MuzoFailureReason.PlanRequired
        code == 429 -> MuzoFailureReason.RateLimited
        code == 404 || code == 400 -> MuzoFailureReason.Unavailable
        code >= 500 -> MuzoFailureReason.ServiceUnavailable
        else -> MuzoFailureReason.Unknown
    }

    private fun failureReason(code: Int, obj: JsonObject): MuzoFailureReason =
        if (obj["upgrade"] != null) MuzoFailureReason.PlanRequired else failureReason(code)

    private fun JsonObject.string(key: String): String? =
        this[key]?.let { it as? JsonPrimitive }?.contentOrNull?.takeIf(String::isNotBlank)

    private fun JsonObject.int(key: String): Int =
        this[key]?.let { it as? JsonPrimitive }?.intOrNull ?: 0

    private fun JsonObject.stringList(vararg keys: String): List<String> {
        val out = ArrayList<String>()
        for (key in keys) {
            when (val value = this[key]) {
                is JsonPrimitive -> value.contentOrNull?.takeIf(String::isNotBlank)?.let(out::add)
                is JsonArray -> value.forEach { element ->
                    (element as? JsonPrimitive)?.contentOrNull?.takeIf(String::isNotBlank)?.let(out::add)
                }
                else -> Unit
            }
        }
        return out.distinct()
    }

    private fun httpsHost(raw: String): String? {
        val parsed = runCatching { raw.toHttpUrl() }.getOrNull() ?: return null
        return parsed.takeIf { it.isHttps }?.host?.lowercase()
    }

    private fun isSafeHttpsUrl(raw: String): Boolean = httpsHost(raw) != null
}

/** In-memory allowlist for the authenticated Muzo CDN. The API key is never placed in a URL or a cached object. */
internal object MuzoStreamAuth {
    /** A CDN rotates through a handful of hosts; keeping every host ever seen leaks memory for the process lifetime. */
    private const val MAX_ALLOWED_HOSTS = 32

    @Volatile private var key: String? = null
    @Volatile private var allowedHosts: Set<String> = emptySet()
    private val lock = Any()

    fun setKey(value: String?) { key = value?.takeIf(String::isNotBlank) }
    fun currentKey(): String? = key
    fun rememberHosts(hosts: Set<String>) {
        val clean = hosts.mapNotNull { it.lowercase().takeIf(MuzoHostPolicy::isPublicHost) }.toSet()
        if (clean.isEmpty()) return
        synchronized(lock) {
            val next = LinkedHashSet(allowedHosts)
            next.addAll(clean)
            val overflow = next.size - MAX_ALLOWED_HOSTS
            if (overflow > 0) {
                val iterator = next.iterator()
                repeat(overflow) {
                    if (iterator.hasNext()) {
                        iterator.next()
                        iterator.remove()
                    }
                }
            }
            allowedHosts = next
        }
    }
    fun isAllowedHost(host: String?, scheme: String?): Boolean {
        val clean = host?.lowercase() ?: return false
        return scheme.equals("https", ignoreCase = true) &&
            clean in allowedHosts &&
            MuzoHostPolicy.isPublicHost(clean)
    }
    fun isAllowedHost(uri: android.net.Uri): Boolean = isAllowedHost(uri.host, uri.scheme)
    fun authorizationFor(uri: android.net.Uri): String? {
        if (!isAllowedHost(uri)) return null
        return key?.let { "Bearer $it" }
    }
    fun clear() {
        key = null
        synchronized(lock) { allowedHosts = emptySet() }
    }
}

/**
 * Decides whether a host that came out of a Muzo API response is allowed to receive the account's
 * API key. The old check string-matched four prefixes, so `169.254.0.0/16` (cloud metadata),
 * `100.64.0.0/10` (CGNAT), `fc00::/7` (ULA) and every IPv4-mapped IPv6 form passed through.
 *
 * Classification is done on the parsed address bytes, not on the text, and it never resolves DNS: a
 * literal is parsed locally and a name is only checked for the shapes that cannot be public.
 */
internal object MuzoHostPolicy {
    private val DNS_NAME = Regex("^[a-z0-9]([a-z0-9-]{0,61}[a-z0-9])?(\\.[a-z0-9]([a-z0-9-]{0,61}[a-z0-9])?)+$")
    private val IPV4_LITERAL = Regex("^(25[0-5]|2[0-4]\\d|1\\d\\d|[1-9]?\\d)(\\.(25[0-5]|2[0-4]\\d|1\\d\\d|[1-9]?\\d)){3}$")
    private val IPV6_LITERAL = Regex("^[0-9a-f:.]+$")

    /** Suffixes that only exist on a local network; none of them can host a public CDN. */
    private val LOCAL_SUFFIXES = listOf(".localhost", ".local", ".internal", ".home.arpa", ".lan")

    fun isPublicHost(raw: String): Boolean {
        val host = raw.trim().trim('[', ']').lowercase().substringBefore('%')
        if (host.isEmpty()) return false
        if (IPV4_LITERAL.matches(host) || (':' in host && IPV6_LITERAL.matches(host))) {
            return isPublicLiteral(host)
        }
        if (!DNS_NAME.matches(host)) return false
        if (LOCAL_SUFFIXES.any { host.endsWith(it) }) return false
        return true
    }

    private fun isPublicLiteral(host: String): Boolean {
        // `getByName` performs no lookup for a textual IP literal, so this cannot touch the network.
        val address = runCatching { java.net.InetAddress.getByName(host) }.getOrNull() ?: return false
        val bytes = address.address
        return when (bytes.size) {
            4 -> isPublicIpv4(bytes)
            16 -> isPublicIpv6(bytes)
            else -> false
        }
    }

    private fun isPublicIpv4(bytes: ByteArray): Boolean {
        val a = bytes[0].toInt() and 0xFF
        val b = bytes[1].toInt() and 0xFF
        return when {
            a == 0 -> false                       // "this network"
            a == 10 -> false                      // RFC1918
            a == 127 -> false                     // loopback
            a == 100 && b in 64..127 -> false     // CGNAT 100.64.0.0/10
            a == 169 && b == 254 -> false         // link-local, incl. cloud metadata
            a == 172 && b in 16..31 -> false      // RFC1918
            a == 192 && b == 0 && (bytes[2].toInt() and 0xFF) == 0 -> false // IETF protocol assignments 192.0.0.0/24
            a == 192 && b == 168 -> false         // RFC1918
            a == 198 && b in 18..19 -> false      // benchmarking 198.18.0.0/15
            a == 198 && b == 51 && (bytes[2].toInt() and 0xFF) == 100 -> false // documentation
            a == 203 && b == 0 && (bytes[2].toInt() and 0xFF) == 113 -> false  // documentation
            a >= 224 -> false                     // multicast, reserved and broadcast
            else -> true
        }
    }

    private fun isPublicIpv6(bytes: ByteArray): Boolean {
        val first = bytes[0].toInt() and 0xFF
        val second = bytes[1].toInt() and 0xFF
        if ((first and 0xFE) == 0xFC) return false              // ULA fc00::/7
        if (first == 0xFE && (second and 0xC0) == 0x80) return false // link-local fe80::/10
        if (first == 0xFF) return false                         // multicast ff00::/8
        if (first == 0xFE && (second and 0xC0) == 0xC0) return false // site-local (deprecated) fec0::/10

        // An embedded IPv4 address is judged by the IPv4 rules: ::ffff:a.b.c.d and ::a.b.c.d
        var compatible = true
        var mapped = true
        for (index in 0 until 12) {
            if (bytes[index] != 0.toByte()) {
                compatible = false
                if (index < 10 || bytes[index] != 0xFF.toByte()) mapped = false
            }
        }
        if (compatible || mapped) {
            val v4 = bytes.copyOfRange(12, 16)
            if (v4.all { it == 0.toByte() }) return false // :: and ::ffff:0.0.0.0
            return isPublicIpv4(v4)
        }
        return true
    }
}


/** Encrypted Muzo credential store. The file lives in noBackupFilesDir and never contains plaintext keys. */
internal interface MuzoCredentialStore {
    suspend fun read(): String?
    suspend fun readCreditConsent(key: String): Boolean
    suspend fun readLosslessPromotionConsent(key: String): Boolean = false
    suspend fun write(
        key: String,
        creditConsent: Boolean = false,
        losslessPromotionConsent: Boolean = false
    ): Boolean
    suspend fun clear()
}

internal class AndroidMuzoCredentialStore(dir: File) : MuzoCredentialStore {
    private val file = File(dir, "muzo-key.bin")

    private fun key(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        val spec = KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setKeySize(256)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .build()
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
            .apply { init(spec) }.generateKey()
    }

    /** Encrypted payload is legacy raw key, "v2" or the current "v3\n<key>\n<credit>\n<promotion>". */
    private suspend fun readPayload(): String? = withContext(Dispatchers.IO) {
        if (!file.isFile) return@withContext null
        runCatching {
            val bytes = file.readBytes()
            if (bytes.size <= IV + TAG_BYTES) return@runCatching null
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, bytes, 0, IV))
            val clear = cipher.doFinal(bytes, IV, bytes.size - IV)
            try {
                String(clear)
            } finally {
                clear.fill(0)
            }
        }.getOrElse { file.delete(); null }
    }

    override suspend fun read(): String? {
        val payload = readPayload() ?: return null
        return if (payload.startsWith("v2\n") || payload.startsWith("v3\n")) {
            payload.split("\n").getOrNull(1)?.takeIf(::isValidKey)
        } else {
            payload.takeIf(::isValidKey)
        }
    }

    override suspend fun readCreditConsent(key: String): Boolean {
        val payload = readPayload() ?: return false
        if (!payload.startsWith("v2\n") && !payload.startsWith("v3\n")) return false
        val parts = payload.split("\n")
        return parts.getOrNull(1) == key && parts.getOrNull(2) == "1"
    }

    override suspend fun readLosslessPromotionConsent(key: String): Boolean {
        val payload = readPayload() ?: return false
        if (!payload.startsWith("v3\n")) return false
        val parts = payload.split("\n")
        return parts.getOrNull(1) == key && parts.getOrNull(2) == "1" && parts.getOrNull(3) == "1"
    }

    override suspend fun write(
        key: String,
        creditConsent: Boolean,
        losslessPromotionConsent: Boolean
    ): Boolean = withContext(Dispatchers.IO) {
        runCatching {
            if (!isValidKey(key)) return@runCatching false
            val cipher = Cipher.getInstance(TRANSFORMATION).apply { init(Cipher.ENCRYPT_MODE, key()) }
            val raw = ("v3\n$key\n${if (creditConsent) "1" else "0"}\n" +
                if (creditConsent && losslessPromotionConsent) "1" else "0").toByteArray()
            val payload = try {
                cipher.iv + cipher.doFinal(raw)
            } finally {
                raw.fill(0)
            }
            val temp = File(file.parentFile, "${file.name}.tmp")
            try {
                temp.writeBytes(payload)
                if (!temp.renameTo(file)) file.writeBytes(payload)
            } finally {
                temp.delete()
            }
            true
        }.getOrDefault(false)
    }

    override suspend fun clear() {
        withContext(Dispatchers.IO) { file.delete() }
    }

    internal companion object {
        private const val ALIAS = "wave-muzo-api-key"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
        private const val IV = 12
        private const val TAG_BYTES = 16
        private val SAFE_KEY = Regex("^[\\x21-\\x7E]{8,256}$")
        fun isValidKey(value: String): Boolean = SAFE_KEY.matches(value)
    }
}

internal class MuzoDataManager(
    private val store: MuzoCredentialStore,
    private val client: MuzoClient = MuzoClient(),
    private val now: () -> Long = { System.currentTimeMillis() }
) {
    private val _state = MutableStateFlow(MuzoAccountState())
    val state = _state.asStateFlow()
    @Volatile private var key: String? = null
    private val generation = java.util.concurrent.atomic.AtomicLong(0)
    private data class CachedStream(
        val variants: MuzoStreamVariants,
        val expiresAtMs: Long,
        var losslessUrls: List<String>,
        var compressedUrls: List<String>
    )
    private val streamCache = object : LinkedHashMap<String, CachedStream>(8, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, CachedStream>?): Boolean = size > 16
    }
    private val inFlightStreams = java.util.concurrent.ConcurrentHashMap<String, CompletableDeferred<MuzoResult<MuzoStreamVariants>>>()

    /** Reads the encrypted key/consent only; it never performs a network request. */
    suspend fun initialize() {
        val stored = runCatching { store.read() }.getOrNull()
        val consent = stored?.let { runCatching { store.readCreditConsent(it) }.getOrDefault(false) } == true
        key = stored
        generation.incrementAndGet()
        MuzoStreamAuth.setKey(stored)
        synchronized(streamCache) { streamCache.clear() }
        inFlightStreams.clear()
        _state.value = MuzoAccountState(
            configured = stored != null,
            connected = stored != null,
            creditConsent = stored != null && consent
        )
    }

    fun isConfigured(): Boolean = !key.isNullOrBlank()
    fun isConnected(): Boolean = _state.value.connected
    fun isCreditConsentGranted(): Boolean = _state.value.creditConsent
    /**
     * Safe to render anywhere: the stored key never leaves this manager as a plain string through the
     * display accessor. Settings can show what account is configured without handing every UI caller a
     * credential; the reveal toggle uses [currentKeyForReveal] instead.
     */
    fun currentKeyForDisplay(): String? = key?.let(::maskKey)

    /**
     * The raw stored key. Narrow on purpose: only the settings screen's explicit reveal toggle may use
     * it, and only while the toggle is on.
     */
    fun currentKeyForReveal(): String? = key

    /** Non-secret identity for resolver caches; includes credential/consent generation. */
    fun cacheTag(): String = "muzo:${if (isConfigured()) 1 else 0}${if (isConnected()) 1 else 0}" +
        "${if (isCreditConsentGranted()) 1 else 0}:${generation.get()}"

    suspend fun validateAndSave(candidate: String): MuzoResult<MuzoUsage> {
        val clean = candidate.trim()
        if (!AndroidMuzoCredentialStore.isValidKey(clean)) {
            _state.update { it.copy(failure = MuzoFailureReason.InvalidInput) }
            return MuzoResult.Failure(MuzoFailureReason.InvalidInput)
        }
        _state.update { it.copy(testing = true, failure = null) }
        return when (val result = client.fetchUsage(clean)) {
            is MuzoResult.Success -> {
                // Replacing the credential revokes any prior spending permission. Re-saving
                // the same key keeps an explicit consent only; a new key always starts off.
                val sameKey = clean == key
                val keepConsent = sameKey && _state.value.creditConsent
                val saved = store.write(clean, keepConsent)
                if (!saved) {
                    _state.update { it.copy(testing = false, failure = MuzoFailureReason.Unknown) }
                    MuzoResult.Failure(MuzoFailureReason.Unknown)
                } else {
                    key = clean
                    generation.incrementAndGet()
                    MuzoStreamAuth.setKey(clean)
                    synchronized(streamCache) { streamCache.clear() }
                    inFlightStreams.clear()
                    _state.value = MuzoAccountState(
                        configured = true,
                        connected = true,
                        creditConsent = keepConsent,
                        usage = result.value
                    )
                    result
                }
            }
            is MuzoResult.Failure -> {
                _state.update { it.copy(testing = false, failure = result.reason) }
                result
            }
        }
    }

    suspend fun refreshUsage(): MuzoResult<MuzoUsage> {
        val current = key ?: return MuzoResult.Failure(MuzoFailureReason.InvalidKey)
        _state.update { it.copy(testing = true, failure = null) }
        return when (val result = client.fetchUsage(current)) {
            is MuzoResult.Success -> {
                _state.update { it.copy(testing = false, connected = true, usage = result.value, failure = null) }
                result
            }
            is MuzoResult.Failure -> {
                if (result.reason == MuzoFailureReason.InvalidKey) {
                    generation.incrementAndGet()
                    synchronized(streamCache) { streamCache.clear() }
                }
                _state.update {
                    it.copy(testing = false, failure = result.reason, connected = if (result.reason == MuzoFailureReason.InvalidKey) false else it.connected)
                }
                result
            }
        }
    }

    suspend fun testConnection(): MuzoResult<MuzoUsage> = refreshUsage()

    suspend fun setCreditConsent(granted: Boolean): Boolean {
        val apiKey = key ?: return false
        if (!_state.value.connected) return false
        if (_state.value.creditConsent == granted) return true
        val saved = runCatching { store.write(apiKey, granted) }.getOrDefault(false)
        if (!saved) {
            _state.update { it.copy(failure = MuzoFailureReason.Unknown) }
            return false
        }
        generation.incrementAndGet()
        _state.update { it.copy(creditConsent = granted) }
        return true
    }

    suspend fun disconnect() {
        runCatching { store.clear() }
        key = null
        generation.incrementAndGet()
        MuzoStreamAuth.clear()
        synchronized(streamCache) { streamCache.clear() }
        inFlightStreams.clear()
        _state.value = MuzoAccountState()
    }

    /**
     * @param allowNetwork false is used by prefetch and transport recovery; it may only rotate
     * an already-resolved cached URL and can never send a paid API request.
     */
    suspend fun resolveStream(
        trackId: String,
        preferLossless: Boolean,
        allowFallback: Boolean,
        excludeUri: String?,
        allowNetwork: Boolean = false,
        requireLosslessPromotionConsent: Boolean = false
    ): MuzoResult<MuzoStreamSelection> {
        val apiKey = key ?: return MuzoResult.Failure(MuzoFailureReason.InvalidKey)
        if (!_state.value.connected) return MuzoResult.Failure(MuzoFailureReason.Unavailable)
        if (!_state.value.creditConsent) return MuzoResult.Failure(MuzoFailureReason.ConsentRequired)
        if (requireLosslessPromotionConsent && !isCreditConsentGranted()) {
            return MuzoResult.Failure(MuzoFailureReason.ConsentRequired)
        }
        val videoId = trackId.removePrefix(YTM_PREFIX)
        val startGeneration = generation.get()
        val nowMs = now()
        val cachedResult = synchronized(streamCache) {
            val cached = streamCache[videoId]
            if (cached != null && cached.expiresAtMs > nowMs) {
                if (generation.get() != startGeneration) return MuzoResult.Failure(MuzoFailureReason.ConsentRequired)
                if (requireLosslessPromotionConsent && !isCreditConsentGranted()) {
                    return MuzoResult.Failure(MuzoFailureReason.ConsentRequired)
                }
                MuzoStreamAuth.setKey(apiKey)
                MuzoStreamAuth.rememberHosts(cached.variants.allowedHosts)
                selectCached(cached, preferLossless, allowFallback, excludeUri)
            } else {
                null
            }
        }
        if (cachedResult != null) return cachedResult
        if (!allowNetwork) return MuzoResult.Failure(MuzoFailureReason.Unavailable)
        MuzoStreamAuth.setKey(apiKey)
        return when (val result = fetchVariants(videoId, startGeneration)) {
            is MuzoResult.Success -> {
                if (generation.get() != startGeneration || key != apiKey || !_state.value.connected ||
                    !_state.value.creditConsent ||
                    (requireLosslessPromotionConsent && !_state.value.creditConsent)
                ) {
                    return MuzoResult.Failure(MuzoFailureReason.ConsentRequired)
                }
                MuzoStreamAuth.setKey(apiKey)
                MuzoStreamAuth.rememberHosts(result.value.allowedHosts)
                val cached = synchronized(streamCache) {
                    CachedStream(
                        variants = result.value,
                        expiresAtMs = nowMs + STREAM_CACHE_MS,
                        losslessUrls = result.value.losslessUrls,
                        compressedUrls = result.value.compressedUrls
                    ).also { streamCache[videoId] = it }
                }
                selectCached(cached, preferLossless, allowFallback, excludeUri)
            }
            is MuzoResult.Failure -> {
                if (result.reason == MuzoFailureReason.InvalidKey) {
                    generation.incrementAndGet()
                    synchronized(streamCache) { streamCache.clear() }
                    inFlightStreams.clear()
                    _state.update { it.copy(connected = false, failure = result.reason) }
                }
                result
            }
        }
    }

    private suspend fun fetchVariants(
        videoId: String,
        startGeneration: Long
    ): MuzoResult<MuzoStreamVariants> {
        val flightKey = "$videoId|$startGeneration"
        val existing = inFlightStreams[flightKey]
        if (existing != null) return existing.await()
        val deferred = CompletableDeferred<MuzoResult<MuzoStreamVariants>>()
        val previous = inFlightStreams.putIfAbsent(flightKey, deferred)
        if (previous != null) return previous.await()
        return try {
            val result = client.resolveStreamVariants(videoId)
            deferred.complete(result)
            result
        } catch (e: Exception) {
            deferred.completeExceptionally(e)
            throw e
        } finally {
            inFlightStreams.remove(flightKey, deferred)
        }
    }

    private fun selectCached(
        cached: CachedStream,
        preferLossless: Boolean,
        allowFallback: Boolean,
        excludeUri: String?
    ): MuzoResult<MuzoStreamSelection> {
        val chosen = when {
            preferLossless && cached.losslessUrls.isNotEmpty() -> cached.losslessUrls to AudioFileFormat.FLAC
            !preferLossless && cached.compressedUrls.isNotEmpty() -> cached.compressedUrls to AudioFileFormat.AAC
            cached.losslessUrls.isNotEmpty() -> cached.losslessUrls to AudioFileFormat.FLAC
            allowFallback && cached.compressedUrls.isNotEmpty() -> cached.compressedUrls to AudioFileFormat.AAC
            else -> return MuzoResult.Failure(MuzoFailureReason.Unavailable)
        }
        val remaining = if (excludeUri == null) chosen.first else chosen.first.filter { it != excludeUri }
        if (remaining.isEmpty()) return MuzoResult.Failure(MuzoFailureReason.Unavailable)
        if (excludeUri != null) {
            if (chosen.second == AudioFileFormat.FLAC) cached.losslessUrls = remaining
            else cached.compressedUrls = remaining
        }
        val format = chosen.second
        return MuzoResult.Success(
            MuzoStreamSelection(
                url = remaining.first(),
                urls = remaining,
                format = format,
                mimeType = if (format == AudioFileFormat.FLAC) "audio/flac" else "audio/mp4",
                codec = if (format == AudioFileFormat.FLAC) "FLAC" else "M4A",
                declaredQuality = cached.variants.declaredQuality,
                allowedHosts = cached.variants.allowedHosts
            )
        )
    }

    private companion object {
        const val STREAM_CACHE_MS = 30L * 60L * 1_000L
    }
}

/**
 * Renders a credential without giving it away: enough to tell two keys apart, never enough to use one.
 * Short values are masked entirely so a truncated key cannot become a guessable prefix.
 */
internal fun maskKey(value: String): String =
    if (value.length <= 12) "•".repeat(8) else value.take(3) + "…" + value.takeLast(4)
