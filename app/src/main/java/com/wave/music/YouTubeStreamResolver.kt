// SPDX-License-Identifier: GPL-3.0-or-later
// Adapted from Barr-Music (GPL-3.0), shared/.../data/innertube/StreamResolver.kt (audio playback path).
package com.wave.music

import java.io.IOException
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/**
 * Turns a YouTube videoId into a URL that has been proven to serve audio bytes.
 *
 * Ports Barr-Music's audio resolution walk rather than calling InnerTubeX once:
 *  - InnerTubeX is asked in bounded attempts (3), with a hedged visionOS/anonymous ask after
 *    1.5 s and a named visionOS ask no later than the second attempt.
 *  - A refused URL starts one IPv4-only trial for the current network, and a refused link is
 *    fed back to the profile that minted it.
 *  - A signed-in listener's own upload can be escalated only after the ordinary ask is refused.
 *  - Every minted URL is probed past googlevideo's 1 MiB authorization boundary before it reaches
 *    the player.
 *  - If InnerTubeX produces nothing, the existing native visionOS ladder is tried and its candidates
 *    are probed with the same rule.
 */
internal object YouTubeStreamResolver {
    /** A stream InnerTubeX or the visionOS ladder found, plus its identity and metadata. */
    data class Stream(
        val url: String,
        val kbps: Int,
        val mimeType: String,
        val loudnessDb: Double? = null,
        val profileId: String? = null,
        val headers: Map<String, String> = emptyMap(),
    )

    /** A track whose refusal cannot be fixed by another retry in the same short window. */
    class PermanentlyUnplayableException(reason: String) : IOException(reason)

    private val probe = StreamProbe()
    private val visionOs = VisionOsClient(AUTH_HTTP)

    private class Resolved(val stream: Stream, val atMs: Long)

    private val recent = ConcurrentHashMap<String, Resolved>()
    private val inFlight = ConcurrentHashMap<String, Deferred<Stream?>>()
    private val refusedUrls = ConcurrentHashMap<String, Long>()
    private val unplayable = ConcurrentHashMap<String, Pair<String, Long>>()
    private val urlHeaders = ConcurrentHashMap<String, Map<String, String>>()

    private val resolverScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /**
     * Resolves the native audio stream for [videoId]. Returns null when neither InnerTubeX nor
     * the visionOS ladder produced a probed URL; the caller then applies Wave's NewPipe policy.
     */
    suspend fun resolve(
        videoId: String,
        cookie: String?,
        maxKbps: Int,
        excludeUri: String? = null,
    ): Stream? {
        if (!SAFE_VIDEO_ID.matches(videoId)) return null
        unplayableReason(videoId)?.let { throw PermanentlyUnplayableException(it) }
        val scopeKey = if (!cookie.isNullOrBlank() && hasYtmSession(cookie)) "signed" else "anon"
        val cacheKey = "$videoId|$maxKbps|$scopeKey"
        val now = monotonicNowMs()
        recent[cacheKey]?.let { entry ->
            if (now - entry.atMs < URL_TTL_MS && entry.stream.url != excludeUri && !isRefused(entry.stream.url)) {
                return entry.stream
            }
            if (entry.stream.url == excludeUri || isRefused(entry.stream.url)) recent.remove(cacheKey)
        }
        val flightKey = "$cacheKey|${excludeUri?.hashCode() ?: 0}"
        val stream = coalescedResolve(flightKey, videoId, cookie, maxKbps, excludeUri)
        if (stream != null && stream.url != excludeUri && !isRefused(stream.url)) {
            remember(cacheKey, stream)
            stream.loudnessDb?.takeIf { it.isFinite() }?.let { db ->
                TrackLoudnessCache.put(videoId, db.toFloat())
            }
            return stream
        }
        return null
    }

    private suspend fun coalescedResolve(
        flightKey: String,
        videoId: String,
        cookie: String?,
        maxKbps: Int,
        excludeUri: String?,
    ): Stream? {
        inFlight[flightKey]?.let { return it.await() }
        val walk = resolverScope.async(start = CoroutineStart.LAZY) {
            resolveUncached(videoId, cookie, maxKbps, excludeUri)
        }
        val running = inFlight.putIfAbsent(flightKey, walk)
        if (running != null) {
            walk.cancel()
            return running.await()
        }
        walk.invokeOnCompletion { inFlight.remove(flightKey, walk) }
        walk.start()
        return walk.await()
    }

    private suspend fun resolveUncached(
        videoId: String,
        cookie: String?,
        maxKbps: Int,
        excludeUri: String?,
    ): Stream? {
        val innerTube = try {
            innerTubeXStreamAllowingUploads(videoId, cookie, maxKbps, excludeUri)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            debugLog { "stream resolve InnerTubeX failed video=${videoId.hashCode()} ${e.javaClass.simpleName}" }
            null
        }
        if (innerTube != null) return innerTube
        return try {
            visionOsStream(videoId, maxKbps, excludeUri)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            debugLog { "stream resolve visionOS failed video=${videoId.hashCode()} ${e.javaClass.simpleName}" }
            null
        }
    }

    // ---- InnerTubeX walk ----------------------------------------------------

    private class Probed(
        val found: InnerTubeXResolver.Extracted,
        val verdict: ProbeVerdict,
        val alsoFailed: Set<String> = emptySet(),
    )

    private suspend fun innerTubeXStreamAllowingUploads(
        videoId: String,
        cookie: String?,
        maxKbps: Int,
        excludeUri: String?,
    ): Stream? = innerTubeXStream(
        videoId = videoId,
        cookie = cookie,
        maxKbps = maxKbps,
        excludeUri = excludeUri,
        uploaded = false,
        escalateToUpload = true,
    )

    private suspend fun innerTubeXStream(
        videoId: String,
        cookie: String?,
        maxKbps: Int,
        excludeUri: String?,
        uploaded: Boolean,
        escalateToUpload: Boolean,
        playRefusedUpload: Boolean = false,
    ): Stream? {
        val skip = mutableSetOf<String>()
        val named = mutableSetOf<String>()
        fun visionOsDue() = !uploaded && VISIONOS !in named && skip.none(::isVisionOs)
        var ipv4Trial: String? = null
        var trialClient: String? = null
        try {
            var attempt = 0
            while (attempt < INNERTUBEX_ATTEMPTS) {
                val probed = when {
                    attempt == 0 && ipv4Trial == null && !uploaded ->
                        hedgedAsk(videoId, cookie, maxKbps, excludeUri, skip, named)
                    attempt >= 1 && ipv4Trial == null && visionOsDue() -> {
                        named += VISIONOS
                        askAndProbe(
                            videoId, cookie, maxKbps, excludeUri, skip,
                            uploaded = false, client = VISIONOS
                        )
                    }
                    else -> askAndProbe(
                        videoId, cookie, maxKbps, excludeUri, skip,
                        uploaded = uploaded, client = trialClient
                    )
                } ?: break
                val found = probed.found
                val verdict = probed.verdict
                skip += probed.alsoFailed
                val trialEnded = ipv4Trial != null
                ipv4Trial?.let { YouTubeAddressFamily.endTrial(it, played = verdict == ProbeVerdict.OK) }
                ipv4Trial = null
                trialClient = null
                if (verdict == ProbeVerdict.OK) {
                    debugLog {
                        "stream resolved via InnerTubeX profile=${found.profileId} kbps=${found.kbps}"
                    }
                    return found.toStream()
                }
                // The player request and the probe may have left by different address families;
                // one more ask of the same client with YouTube pinned to IPv4 tells the two apart.
                if (verdict == ProbeVerdict.REFUSED && !trialEnded) {
                    ipv4Trial = YouTubeAddressFamily.beginTrial()
                    trialClient = VISIONOS.takeIf { isVisionOs(found.profileId) }
                    if (ipv4Trial != null) continue
                }
                if (playRefusedUpload && uploaded && verdict == ProbeVerdict.REFUSED) {
                    return found.toStream()
                }
                skip += found.profileId
                if (escalateToUpload && attempt == 0 && !uploaded &&
                    verdict == ProbeVerdict.REFUSED && !cookie.isNullOrBlank()
                ) {
                    askAsUpload(videoId, cookie, maxKbps, excludeUri)?.let { return it }
                }
                attempt++
            }
        } finally {
            ipv4Trial?.let { YouTubeAddressFamily.endTrial(it, played = false) }
        }
        if (visionOsDue()) {
            val last = askAndProbe(
                videoId, cookie, maxKbps, excludeUri, skip,
                uploaded = false, client = VISIONOS
            )
            if (last?.verdict == ProbeVerdict.OK) return last.found.toStream()
        }
        return null
    }

    private fun InnerTubeXResolver.Extracted.toStream() = Stream(
        url = url,
        kbps = kbps,
        mimeType = mimeType,
        loudnessDb = loudnessDb,
        profileId = profileId,
        headers = headers,
    )

    private fun isVisionOs(profileId: String) = profileId.startsWith(VISIONOS)

    private suspend fun askAndProbe(
        videoId: String,
        cookie: String?,
        maxKbps: Int,
        excludeUri: String?,
        skip: Set<String>,
        uploaded: Boolean,
        anonymousOnly: Boolean = false,
        client: String? = null,
    ): Probed? {
        val found = try {
            InnerTubeXResolver.extract(
                videoId = videoId,
                maxKbps = maxKbps,
                cookie = cookie,
                skipClients = skip,
                uploaded = uploaded,
                anonymousOnly = anonymousOnly,
                client = client,
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            debugLog { "InnerTubeX failed for video=${videoId.hashCode()} ${e.javaClass.simpleName}" }
            return null
        } ?: return null
        if (found.url == excludeUri || isRefused(found.url)) {
            InnerTubeXResolver.exclude(videoId, found.profileId)
            return Probed(found, ProbeVerdict.REFUSED)
        }
        val verdict = if (QaFaults.failNativeYoutube()) ProbeVerdict.REFUSED else probe.probe(found.url)
        InnerTubeXResolver.onProbed(found.profileId, playable = verdict == ProbeVerdict.OK)
        if (verdict == ProbeVerdict.REFUSED) {
            googleVideoClient(found.url)?.let { RejectedStreamClients.reject(videoId, it) }
        }
        return Probed(found, verdict)
    }

    /**
     * The first ask is hedged: when it has no playable link after [HEDGE_DELAY_MS], a second ask
     * starts beside it and whichever link passes its probe first is played.
     */
    private suspend fun hedgedAsk(
        videoId: String,
        cookie: String?,
        maxKbps: Int,
        excludeUri: String?,
        skip: Set<String>,
        named: MutableSet<String>,
    ): Probed? {
        val primary = resolverScope.async {
            askAndProbe(videoId, cookie, maxKbps, excludeUri, skip, uploaded = false)
        }
        var hedge: Deferred<Probed?>? = null
        try {
            if (withTimeoutOrNull(HEDGE_DELAY_MS) { primary.join() } != null) return primary.await()
            val visionOs = skip.none(::isVisionOs)
            if (visionOs) named += VISIONOS
            hedge = resolverScope.async {
                if (visionOs) {
                    askAndProbe(
                        videoId, cookie, maxKbps, excludeUri, skip,
                        uploaded = false, client = VISIONOS
                    )
                } else {
                    askAndProbe(
                        videoId, cookie, maxKbps, excludeUri, skip,
                        uploaded = false, anonymousOnly = true
                    )
                }
            }
            val pending = mutableListOf(primary, hedge)
            val failed = mutableListOf<Pair<Deferred<Probed?>, Probed>>()
            while (pending.isNotEmpty()) {
                val (done, result) = select {
                    pending.forEach { d -> d.onAwait { d to it } }
                }
                pending.remove(done)
                if (result?.verdict == ProbeVerdict.OK) return result
                if (result != null) failed += done to result
            }
            val lead = failed.firstOrNull { it.first === primary } ?: failed.firstOrNull() ?: return null
            val others = failed.filter { it !== lead }.mapTo(HashSet()) { it.second.found.profileId }
            return Probed(lead.second.found, lead.second.verdict, others)
        } finally {
            primary.cancel()
            hedge?.cancel()
        }
    }

    private suspend fun askAsUpload(
        videoId: String,
        cookie: String?,
        maxKbps: Int,
        excludeUri: String?,
    ): Stream? {
        val found = try {
            InnerTubeXResolver.extract(
                videoId = videoId,
                maxKbps = maxKbps,
                cookie = cookie,
                uploaded = true,
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            debugLog { "asking upload stream failed video=${videoId.hashCode()} ${e.javaClass.simpleName}" }
            return null
        } ?: return null
        if (found.url == excludeUri || isRefused(found.url)) return null
        val verdict = if (QaFaults.failNativeYoutube()) ProbeVerdict.REFUSED else probe.probe(found.url)
        if (verdict != ProbeVerdict.OK) return null
        return found.toStream()
    }

    // ---- visionOS native fallback ladder ----------------------------------

    private suspend fun visionOsStream(videoId: String, maxKbps: Int, excludeUri: String?): Stream? {
        val formats = visionOsAudio(visionOs.player(videoId))
            .filterNot { it.isProtected() }
            .filter { it.url.startsWith("https://", ignoreCase = true) && !it.url.contains("\\n") }
            .filter { it.url != excludeUri && !isRefused(it.url) }
            .sortedWith(compareBy<YtmFormat> { if (it.bitrate <= maxKbps * 1_000) 0 else 1 }.thenByDescending { it.bitrate })
        for (format in formats.take(MAX_VISIONOS_PROBES)) {
            val verdict = if (QaFaults.failNativeYoutube()) ProbeVerdict.REFUSED else probe.probe(format.url)
            if (verdict == ProbeVerdict.OK) {
                return Stream(
                    url = format.url,
                    kbps = (format.bitrate / 1_000).coerceAtLeast(0),
                    mimeType = format.mimeType,
                    profileId = format.profileId,
                    headers = YouTubePlayerClient.mediaHeadersFor(format.url),
                )
            }
            if (verdict == ProbeVerdict.REFUSED) {
                googleVideoClient(format.url)?.let { RejectedStreamClients.reject(videoId, it) }
            }
        }
        return null
    }

    // ---- Refusal feedback ---------------------------------------------------

    /**
     * Called by [ChunkedDataSource] when the media server refuses a URL that had already passed
     * resolution/probing. Forgets that URL, excludes the InnerTubeX profile that minted it and
     * records it so the next recovery cannot resolve the same dead URL.
     */
    fun onPlaybackRefused(url: String, responseCode: Int) {
        if (responseCode !in REFUSAL_CODES) return
        val host = url.toHttpUrlOrNull()?.host?.lowercase(Locale.ROOT) ?: return
        if (host != "googlevideo.com" && !host.endsWith(".googlevideo.com")) return
        val videoId = InnerTubeXResolver.onRefused(url)
            ?: recent.entries.firstOrNull { it.value.stream.url == url }?.key?.substringBefore('|')
        googleVideoClient(url)?.let { client -> videoId?.let { RejectedStreamClients.reject(it, client) } }
        if (refusedUrls.size >= MAX_REFUSED_URLS) refusedUrls.clear()
        refusedUrls[url] = monotonicNowMs() + REFUSED_URL_TTL_MS
        recent.entries.removeAll { it.value.stream.url == url }
        urlHeaders.remove(url)
    }

    private fun isRefused(url: String): Boolean {
        val until = refusedUrls[url] ?: return false
        if (until > monotonicNowMs()) return true
        refusedUrls.remove(url)
        return false
    }

    fun forgetResolved() {
        recent.clear()
        urlHeaders.clear()
    }

    /**
     * Forgets what the network said about tracks: refused URLs and "permanently unplayable"
     * verdicts. An explicit retry by the person is entitled to ask YouTube again instead of being
     * answered by a ten-minute-old refusal.
     *
     * [videoId] scopes the cancellation to the track being retried. Cancelling every lookup in
     * flight took the downloads and prefetches of other tracks with it: their `await()` threw where
     * the download manager reads an exception as a refusal, so a retry on one track silently dropped
     * unrelated ones from a batch. Without a track — a session change, for instance — cancelling
     * everything is still the right answer.
     */
    fun forgetVerdicts(videoId: String? = null) {
        forgetResolved()
        refusedUrls.clear()
        unplayable.clear()
        // A resolution that outlived its caller — the player gave up on the watchdog while the
        // lookup kept running in resolverScope — was still the answer a new attempt received. The
        // person asks again precisely because the last one failed; handing them the hung lookup
        // makes "try again" a second timeout. Cancelled, not just forgotten: left running, the old
        // lookup can still write a refusal into the caches the new attempt is about to read.
        // Flight keys start with the video id (`"$videoId|$maxKbps|$scopeKey|…"`).
        val scope = videoId?.let { "$it|" }
        val doomed = inFlight.keys.filter { scope == null || it.startsWith(scope) }
        doomed.forEach { key -> inFlight.remove(key)?.cancel() }
    }

    fun onSessionChanged() {
        recent.clear()
        inFlight.clear()
        refusedUrls.clear()
        unplayable.clear()
        urlHeaders.clear()
        InnerTubeXResolver.onSessionChanged()
    }

    // ---- Permanent verdicts -------------------------------------------------

    private fun unplayableReason(videoId: String): String? {
        val entry = unplayable[videoId] ?: return null
        if (monotonicNowMs() - entry.second < UNPLAYABLE_TTL_MS) return entry.first
        unplayable.remove(videoId)
        return null
    }

    fun rememberUnplayable(videoId: String, reason: String) {
        if (unplayable.size >= MAX_REMEMBERED) unplayable.clear()
        unplayable[videoId] = reason to monotonicNowMs()
    }

    fun isKnownUnplayable(videoId: String): Boolean = unplayableReason(videoId) != null

    private fun remember(cacheKey: String, stream: Stream) {
        if (recent.size >= MAX_REMEMBERED) {
            val cutoff = monotonicNowMs() - URL_TTL_MS
            recent.entries.removeAll { it.value.atMs < cutoff }
            if (recent.size >= MAX_REMEMBERED) recent.clear()
        }
        recent[cacheKey] = Resolved(stream, monotonicNowMs())
        if (stream.headers.isNotEmpty()) {
            if (urlHeaders.size >= MAX_REMEMBERED) urlHeaders.clear()
            urlHeaders[stream.url] = stream.headers
        }
    }

    /** Exact headers for a URL this resolver already minted, if any. */
    fun headersFor(url: String): Map<String, String>? = urlHeaders[url]?.takeIf { it.isNotEmpty() }

    private fun monotonicNowMs(): Long = System.nanoTime() / 1_000_000L

    private const val VISIONOS = InnerTubeXResolver.VISIONOS_CLIENT
    private const val INNERTUBEX_ATTEMPTS = 3
    private const val HEDGE_DELAY_MS = 1_500L
    private const val MAX_VISIONOS_PROBES = 3
    private const val URL_TTL_MS = 20 * 60 * 1000L
    private const val MAX_REMEMBERED = 32
    private const val REFUSED_URL_TTL_MS = 10 * 60 * 1000L
    private const val MAX_REFUSED_URLS = 64
    private const val UNPLAYABLE_TTL_MS = 10 * 60 * 1000L
    private val REFUSAL_CODES = setOf(403, 404, 410)
    private val SAFE_VIDEO_ID = Regex("^[A-Za-z0-9_-]{6,32}$")
}
