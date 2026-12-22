package com.wave.music

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.TimeUnit

internal data class ReleaseAsset(
    val name: String,
    val downloadUrl: String,
    val sizeBytes: Long,
    val sha256: String?,
    val sha256AssetUrl: String?
)

internal sealed interface UpdateCheckResult {
    data class UpdateAvailable(
        val tag: String,
        val url: String,
        val name: String = tag,
        val notes: String = "",
        val prerelease: Boolean = false,
        val publishedAt: String? = null,
        val asset: ReleaseAsset? = null
    ) : UpdateCheckResult

    data class UpToDate(val currentVersion: String) : UpdateCheckResult
    data object Error : UpdateCheckResult
}

internal data class ReleasesHttpResponse(
    val code: Int,
    val etag: String? = null,
    val body: String? = null
)

internal object UpdateChecker {
    // `owner/name`; production by default, overridable per build with -PwaveUpdaterRepo for QA channels.
    internal val REPO: String = BuildConfig.UPDATER_REPO
    internal val RELEASES_URL: String
        get() = "https://api.github.com/repos/$REPO/releases?per_page=10"
    private val FALLBACK_WEB_URL: String
        get() = "https://github.com/$REPO/releases"
    private val REPO_DOWNLOAD_PREFIX: String
        get() = "/$REPO/releases/download/"
    internal const val MAX_BODY_BYTES = 256L * 1024L

    private val ALLOWED_ASSET_HOSTS = setOf(
        "github.com",
        "objects.githubusercontent.com",
        "release-assets.githubusercontent.com"
    )
    private val SHA256_DIGEST_REGEX = Regex("^sha256:([0-9a-fA-F]{64})$")
    private val ABI_SUFFIX_REGEX = Regex("(?i)(?:^|[-_.])(arm64-v8a|armeabi-v7a|x86_64|x86)(?:[-_.]|$)")

    private val json = Json { ignoreUnknownKeys = true }

    private val http = OkHttpClient.Builder()
        .waveNetwork("updates")
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(12, TimeUnit.SECONDS)
        .followRedirects(false)
        .followSslRedirects(false)
        .qaAudit()
        .build()

    private data class CachedCheck(
        val etag: String,
        val currentVersion: String,
        val result: UpdateCheckResult
    )

    private val cacheLock = Any()
    private val etagCache = mutableMapOf<Boolean, CachedCheck>()

    internal fun clearCache() {
        synchronized(cacheLock) { etagCache.clear() }
    }

    internal fun safeReleaseUrl(raw: String): String {
        val parsed = raw.trim().toHttpUrlOrNull() ?: return FALLBACK_WEB_URL
        val validHost = parsed.scheme == "https" &&
            parsed.host.equals("github.com", ignoreCase = true) &&
            parsed.username.isEmpty() && parsed.password.isEmpty() &&
            parsed.port == 443
        val validPath = parsed.encodedPath.startsWith("/$REPO/releases")
        return if (validHost && validPath) parsed.toString() else FALLBACK_WEB_URL
    }

    internal fun safeAssetUrl(raw: String): String? {
        val parsed = raw.trim().toHttpUrlOrNull() ?: return null
        if (parsed.scheme != "https") return null
        if (parsed.username.isNotEmpty() || parsed.password.isNotEmpty()) return null
        if (parsed.port != 443) return null
        val host = parsed.host.lowercase()
        if (host !in ALLOWED_ASSET_HOSTS) return null
        if (host == "github.com" && !parsed.encodedPath.startsWith(REPO_DOWNLOAD_PREFIX)) {
            return null
        }
        return parsed.toString()
    }

    internal fun parseSha256Digest(raw: String?): String? {
        if (raw.isNullOrBlank()) return null
        val match = SHA256_DIGEST_REGEX.matchEntire(raw.trim()) ?: return null
        return match.groupValues[1].lowercase()
    }

    suspend fun checkLatest(
        currentVersion: String = BuildConfig.VERSION_NAME,
        includePrerelease: Boolean = currentVersion.substringBefore('+').contains('-')
    ): UpdateCheckResult = withContext(Dispatchers.IO) {
        checkLatestWithTransport(currentVersion, includePrerelease) { url, ifNoneMatch ->
            val builder = Request.Builder()
                .url(url)
                .header("Accept", "application/vnd.github+json")
                .header("User-Agent", "WaveMusic/$currentVersion")
            if (!ifNoneMatch.isNullOrBlank()) {
                builder.header("If-None-Match", ifNoneMatch)
            }
            http.newCall(builder.build()).execute().use { resp ->
                if (resp.code == 304) {
                    return@checkLatestWithTransport ReleasesHttpResponse(
                        code = 304,
                        etag = resp.header("ETag") ?: ifNoneMatch,
                        body = null
                    )
                }
                if (!resp.isSuccessful) {
                    return@checkLatestWithTransport ReleasesHttpResponse(code = resp.code)
                }
                val source = resp.body.source()
                if (source.request(MAX_BODY_BYTES + 1L)) {
                    return@checkLatestWithTransport ReleasesHttpResponse(code = 413)
                }
                ReleasesHttpResponse(
                    code = resp.code,
                    etag = resp.header("ETag"),
                    body = source.buffer.readUtf8()
                )
            }
        }
    }

    internal fun checkLatestWithTransport(
        currentVersion: String,
        includePrerelease: Boolean,
        transport: (url: String, ifNoneMatch: String?) -> ReleasesHttpResponse
    ): UpdateCheckResult = runCatching {
        val cached = synchronized(cacheLock) {
            etagCache[includePrerelease]?.takeIf { it.currentVersion == currentVersion }
        }
        val resp = transport(RELEASES_URL, cached?.etag)
        when {
            resp.code == 304 && cached != null -> cached.result
            resp.code in 200..299 && resp.body != null -> {
                val parsed = parseReleases(resp.body, currentVersion, includePrerelease)
                val newEtag = resp.etag?.trim().takeUnless { it.isNullOrEmpty() }
                if (newEtag != null && parsed !is UpdateCheckResult.Error) {
                    synchronized(cacheLock) {
                        etagCache[includePrerelease] = CachedCheck(
                            etag = newEtag,
                            currentVersion = currentVersion,
                            result = parsed
                        )
                    }
                }
                parsed
            }
            else -> UpdateCheckResult.Error
        }
    }.getOrDefault(UpdateCheckResult.Error)

    internal fun parseReleases(
        body: String,
        currentVersion: String,
        includePrerelease: Boolean
    ): UpdateCheckResult {
        val array = runCatching { json.parseToJsonElement(body).jsonArray }.getOrNull()
            ?: return UpdateCheckResult.Error
        val cleanCurrent = normalizeVersion(currentVersion)
        var best: UpdateCheckResult.UpdateAvailable? = null
        var bestVersion = cleanCurrent

        for (element in array) {
            val obj = element as? JsonObject ?: continue
            val isDraft = obj.boolean("draft") ?: false
            if (isDraft) continue
            val isPrerelease = obj.boolean("prerelease") ?: false
            if (isPrerelease && !includePrerelease) continue

            val tagName = obj.string("tag_name").orEmpty().trim()
            val candidateVersion = normalizeVersion(tagName)
            if (candidateVersion.isBlank() || parseVersion(candidateVersion) == null) continue

            if (compareVersions(candidateVersion, bestVersion) > 0) {
                bestVersion = candidateVersion
                best = UpdateCheckResult.UpdateAvailable(
                    tag = tagName,
                    url = safeReleaseUrl(obj.string("html_url").orEmpty()),
                    name = obj.string("name")?.trim().takeUnless { it.isNullOrEmpty() } ?: tagName,
                    notes = obj.string("body").orEmpty().trim(),
                    prerelease = isPrerelease,
                    publishedAt = obj.string("published_at")?.trim().takeUnless { it.isNullOrEmpty() },
                    asset = selectApkAsset(obj["assets"] as? JsonArray)
                )
            }
        }
        return best ?: UpdateCheckResult.UpToDate(currentVersion)
    }

    internal fun selectApkAsset(assets: JsonArray?): ReleaseAsset? {
        if (assets == null || assets.isEmpty()) return null
        val sha256Urls = mutableMapOf<String, String>()
        val candidates = mutableListOf<JsonObject>()

        for (element in assets) {
            val obj = element as? JsonObject ?: continue
            val name = obj.string("name")?.trim().orEmpty()
            val url = safeAssetUrl(obj.string("browser_download_url").orEmpty()) ?: continue
            if (name.endsWith(".apk.sha256", ignoreCase = true)) {
                sha256Urls[name.removeSuffix(".sha256").lowercase()] = url
            } else if (name.endsWith(".apk", ignoreCase = true)) {
                val size = obj.long("size") ?: 0L
                if (size > 0L) candidates.add(obj)
            }
        }

        if (candidates.isEmpty()) return null
        val chosen = candidates.firstOrNull { obj ->
            val name = obj.string("name").orEmpty()
            name.contains("universal", ignoreCase = true)
        } ?: candidates.firstOrNull { obj ->
            val name = obj.string("name").orEmpty()
            !ABI_SUFFIX_REGEX.containsMatchIn(name)
        } ?: candidates.first()

        val name = chosen.string("name")!!.trim()
        val downloadUrl = safeAssetUrl(chosen.string("browser_download_url").orEmpty()) ?: return null
        val size = chosen.long("size") ?: return null
        val digest = parseSha256Digest(chosen.string("digest"))
        val companionShaUrl = sha256Urls[name.lowercase()]

        return ReleaseAsset(
            name = name,
            downloadUrl = downloadUrl,
            sizeBytes = size,
            sha256 = digest,
            sha256AssetUrl = companionShaUrl
        )
    }

    private data class ParsedVersion(
        val core: List<Long>,
        val prerelease: List<String>
    )

    private fun normalizeVersion(raw: String): String =
        raw.trim().removePrefix("v").removePrefix("V").substringBefore('+').trim()

    private fun parseVersion(raw: String): ParsedVersion? {
        val normalized = normalizeVersion(raw)
        if (normalized.isEmpty()) return null
        val corePart = normalized.substringBefore('-')
        val prePart = if ('-' in normalized) normalized.substringAfter('-') else ""
        val coreTokens = corePart.split('.')
        if (coreTokens.isEmpty() || coreTokens.any { it.isEmpty() || !it.all(Char::isDigit) }) {
            return null
        }
        val core = coreTokens.map { it.toLongOrNull() ?: return null }
        val pre = if (prePart.isEmpty()) emptyList() else prePart.split('.').filter { it.isNotEmpty() }
        return ParsedVersion(core, pre)
    }

    internal fun compareVersions(candidate: String, current: String): Int {
        val a = parseVersion(candidate)
        val b = parseVersion(current)
        if (a == null && b == null) return 0
        if (a == null) return -1
        if (b == null) return 1

        val maxCore = maxOf(a.core.size, b.core.size)
        for (i in 0 until maxCore) {
            val av = a.core.getOrElse(i) { 0L }
            val bv = b.core.getOrElse(i) { 0L }
            if (av != bv) return av.compareTo(bv)
        }

        // SemVer 2.0: stable release has higher precedence than any prerelease.
        if (a.prerelease.isEmpty() && b.prerelease.isEmpty()) return 0
        if (a.prerelease.isEmpty()) return 1
        if (b.prerelease.isEmpty()) return -1

        val maxPre = maxOf(a.prerelease.size, b.prerelease.size)
        for (i in 0 until maxPre) {
            val ai = a.prerelease.getOrNull(i) ?: return -1
            val bi = b.prerelease.getOrNull(i) ?: return 1
            if (ai == bi) continue
            val aNum = ai.toLongOrNull()
            val bNum = bi.toLongOrNull()
            return when {
                aNum != null && bNum != null -> aNum.compareTo(bNum)
                aNum != null -> -1 // Numeric identifiers have lower precedence than non-numeric.
                bNum != null -> 1
                else -> ai.compareTo(bi)
            }
        }
        return 0
    }

    internal fun isNewerVersion(candidate: String, current: String): Boolean =
        compareVersions(candidate, current) > 0

    private fun JsonObject.string(key: String): String? =
        (this[key])?.jsonPrimitive?.contentOrNull

    private fun JsonObject.boolean(key: String): Boolean? =
        (this[key])?.jsonPrimitive?.booleanOrNull

    private fun JsonObject.long(key: String): Long? =
        (this[key])?.jsonPrimitive?.longOrNull
}
