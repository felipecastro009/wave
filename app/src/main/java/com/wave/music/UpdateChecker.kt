package com.wave.music

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import java.util.concurrent.TimeUnit

internal sealed interface UpdateCheckResult {
    data class UpdateAvailable(val tag: String, val url: String) : UpdateCheckResult
    data class UpToDate(val currentVersion: String) : UpdateCheckResult
    data object Error : UpdateCheckResult
}

internal object UpdateChecker {
    private const val RELEASES_URL = "https://api.github.com/repos/felipecastro009/wave/releases?per_page=1"
    private const val FALLBACK_WEB_URL = "https://github.com/felipecastro009/wave/releases"
    private const val MAX_BODY_BYTES = 256L * 1024L
    private val http = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(12, TimeUnit.SECONDS)
        .followRedirects(false)
        .followSslRedirects(false)
        .qaAudit()
        .build()

    internal fun safeReleaseUrl(raw: String): String {
        val parsed = raw.trim().toHttpUrlOrNull() ?: return FALLBACK_WEB_URL
        val validHost = parsed.scheme == "https" && parsed.host.equals("github.com", ignoreCase = true)
        val validPath = parsed.encodedPath.startsWith("/felipecastro009/wave/releases")
        return if (validHost && validPath) parsed.toString() else FALLBACK_WEB_URL
    }

    suspend fun checkLatest(currentVersion: String = BuildConfig.VERSION_NAME): UpdateCheckResult =
        withContext(Dispatchers.IO) {
            runCatching {
                val req = Request.Builder()
                    .url(RELEASES_URL)
                    .header("Accept", "application/vnd.github+json")
                    .header("User-Agent", "WaveMusic/$currentVersion")
                    .build()
                http.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) return@runCatching UpdateCheckResult.Error
                    val source = resp.body.source()
                    if (source.request(MAX_BODY_BYTES + 1L)) return@runCatching UpdateCheckResult.Error
                    val body = source.buffer.readUtf8()
                    val arr = JSONArray(body)
                    if (arr.length() == 0) return@runCatching UpdateCheckResult.UpToDate(currentVersion)
                    val latest = arr.getJSONObject(0)
                    val tagName = latest.optString("tag_name", "").trim()
                    val htmlUrl = safeReleaseUrl(latest.optString("html_url", FALLBACK_WEB_URL))
                    val cleanTag = tagName.removePrefix("v").trim()
                    val cleanCurrent = currentVersion.removePrefix("v").trim()
                    if (cleanTag.isNotBlank() && isNewerVersion(cleanTag, cleanCurrent)) {
                        UpdateCheckResult.UpdateAvailable(tagName, htmlUrl)
                    } else {
                        UpdateCheckResult.UpToDate(currentVersion)
                    }
                }
            }.getOrDefault(UpdateCheckResult.Error)
        }

    internal fun isNewerVersion(candidate: String, current: String): Boolean {
        if (candidate == current) return false
        val a = candidate.substringBefore('-').split('.').map { it.toIntOrNull() ?: 0 }
        val b = current.substringBefore('-').split('.').map { it.toIntOrNull() ?: 0 }
        val max = maxOf(a.size, b.size)
        for (i in 0 until max) {
            val av = a.getOrElse(i) { 0 }
            val bv = b.getOrElse(i) { 0 }
            if (av != bv) return av > bv
        }
        return candidate > current
    }
}
