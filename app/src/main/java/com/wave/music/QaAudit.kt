package com.wave.music

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import androidx.core.content.ContextCompat
import android.os.Build
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicLong
import okhttp3.Call
import okhttp3.EventListener
import okhttp3.OkHttpClient

/**
 * Debug-only counters for the cycle 11.1 network/cache audit. Release builds compile every call
 * through `BuildConfig.QA_AUDIT=false`; no host, URL, query, cookie or account identifier is logged.
 * Counters are cumulative until reset through the debug broadcast receiver.
 */
internal object QaAudit {
    const val TAG = "WaveQa"
    const val ACTION_SNAPSHOT = "com.wave.music.QA_SNAPSHOT"
    const val ACTION_RESET = "com.wave.music.QA_RESET"

    val enabled: Boolean get() = BuildConfig.QA_AUDIT

    private val startedAt = AtomicLong(System.currentTimeMillis())
    private val logical = ConcurrentHashMap<String, AtomicLong>()
    private val shared = ConcurrentHashMap<String, AtomicLong>()
    private val cacheHits = ConcurrentHashMap<String, AtomicLong>()
    private val cacheMisses = ConcurrentHashMap<String, AtomicLong>()
    private val httpAttempts = ConcurrentHashMap<String, AtomicLong>()
    private val httpFailures = ConcurrentHashMap<String, AtomicLong>()
    private val httpBytes = ConcurrentHashMap<String, AtomicLong>()
    private val httpLatencyMs = ConcurrentHashMap<String, AtomicLong>()
    private val latencySamples = CopyOnWriteArrayList<Long>()

    private fun inc(map: ConcurrentHashMap<String, AtomicLong>, key: String) {
        map.computeIfAbsent(key) { AtomicLong() }.incrementAndGet()
    }

    fun logical(kind: String) {
        if (enabled) inc(logical, kind)
    }

    fun shared(kind: String) {
        if (enabled) inc(shared, kind)
    }

    fun cache(layer: String, tier: String, hit: Boolean) {
        if (!enabled) return
        inc(if (hit) cacheHits else cacheMisses, "$layer:$tier")
    }

    fun revalidate(kind: String) {
        if (enabled) inc(logical, "$kind:revalidate")
    }

    fun httpStarted(category: String) {
        if (enabled) inc(httpAttempts, category)
    }

    fun httpFailed(category: String) {
        if (enabled) inc(httpFailures, category)
    }

    fun httpBytes(category: String, bytes: Long) {
        if (!enabled || bytes <= 0L) return
        httpBytes.computeIfAbsent(category) { AtomicLong() }.addAndGet(bytes)
    }

    fun httpLatency(category: String, milliseconds: Long) {
        if (!enabled) return
        val value = milliseconds.coerceAtLeast(0L)
        httpLatencyMs.computeIfAbsent(category) { AtomicLong() }.addAndGet(value)
        if (latencySamples.size < 5000) latencySamples.add(value)
    }

    fun reset() {
        if (!enabled) return
        logical.clear()
        shared.clear()
        cacheHits.clear()
        cacheMisses.clear()
        httpAttempts.clear()
        httpFailures.clear()
        httpBytes.clear()
        httpLatencyMs.clear()
        latencySamples.clear()
        startedAt.set(System.currentTimeMillis())
    }

    fun snapshot(label: String): String {
        val sorted = latencySamples.toList().sorted()
        fun percentile(percent: Int): Long = if (sorted.isEmpty()) 0L else
            sorted[((sorted.size - 1) * percent / 100).coerceIn(0, sorted.size - 1)]

        return buildString {
            append("label=").append(label.replace(' ', '_').take(80))
            append(" elapsedMs=").append(System.currentTimeMillis() - startedAt.get())
            append(" logical=").append(render(logical))
            append(" shared=").append(render(shared))
            append(" cacheHit=").append(render(cacheHits))
            append(" cacheMiss=").append(render(cacheMisses))
            append(" http=").append(render(httpAttempts))
            append(" httpFail=").append(render(httpFailures))
            append(" bytes=").append(render(httpBytes))
            append(" httpLatencyMs=").append(render(httpLatencyMs))
            append(" httpP50=").append(percentile(50))
            append(" httpP95=").append(percentile(95))
        }
    }

    fun logSnapshot(label: String) {
        if (!enabled) return
        runCatching { android.util.Log.i(TAG, snapshot(label)) }
    }

    fun markScreen(route: String?) {
        if (!enabled) return
        logSnapshot("screen:" + (route ?: "unknown"))
    }

    fun registerReceiver(activity: android.app.Activity): BroadcastReceiver? {
        if (!enabled) return null
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context?, intent: Intent?) {
                when (intent?.action) {
                    ACTION_SNAPSHOT -> logSnapshot(intent.getStringExtra("label") ?: "snapshot")
                    ACTION_RESET -> reset()
                }
            }
        }
        val filter = IntentFilter().apply {
            addAction(ACTION_SNAPSHOT)
            addAction(ACTION_RESET)
        }
        ContextCompat.registerReceiver(activity, receiver, filter, ContextCompat.RECEIVER_EXPORTED)
        return receiver
    }

    private fun render(values: Map<String, AtomicLong>): String =
        values.entries.sortedBy { it.key }.filter { it.value.get() > 0L }
            .joinToString(",") { "${it.key}=${it.value.get()}" }
            .ifEmpty { "-" }

    internal fun category(host: String): String {
        val normalized = host.lowercase()
        return when {
            normalized.endsWith("googlevideo.com") -> "audio"
            normalized.contains("kouzu") -> "muzo"
            normalized.contains("googleusercontent") || normalized.contains("ggpht") ||
                normalized.contains("ytimg") -> "images"
            normalized.contains("lrclib") || normalized.contains("lyrics") -> "lyrics"
            normalized.contains("generativelanguage") || normalized.contains("gemini") -> "ai"
            normalized.contains("youtube") || normalized.contains("google") ||
                normalized.contains("musicbrainz") || normalized.contains("listenbrainz") ||
                normalized.contains("last.fm") || normalized.contains("spotify") -> "metadata"
            else -> "other"
        }
    }

    private class Listener(private val categoryOverride: String? = null) : EventListener() {
        private var startNanos = 0L
        private var category = "other"
        private var sent = false

        override fun callStart(call: Call) {
            if (!QaAudit.enabled) return
            startNanos = System.nanoTime()
            category = categoryOverride ?: QaAudit.category(call.request().url.host)
        }

        override fun requestHeadersStart(call: Call) {
            if (!QaAudit.enabled || sent) return
            sent = true
            QaAudit.httpStarted(category)
        }

        override fun responseBodyEnd(call: Call, byteCount: Long) {
            if (QaAudit.enabled) QaAudit.httpBytes(category, byteCount)
        }

        override fun callEnd(call: Call) {
            if (QaAudit.enabled) QaAudit.httpLatency(category, (System.nanoTime() - startNanos) / 1_000_000L)
        }

        override fun callFailed(call: Call, ioe: IOException) {
            if (!QaAudit.enabled || !sent) return
            QaAudit.httpFailed(category)
            QaAudit.httpLatency(category, (System.nanoTime() - startNanos) / 1_000_000L)
        }
    }

    internal fun listener(categoryOverride: String? = null): EventListener = Listener(categoryOverride)
}

/** Audit instrumentation only. The offline gate is separate — see [waveNetwork]. */
internal fun OkHttpClient.Builder.qaAudit(): OkHttpClient.Builder = apply {
    if (BuildConfig.QA_AUDIT) eventListenerFactory { QaAudit.listener() }
}

/**
 * Controlled QA faults, enabled only in debug/Motion and only through the launch intent extra
 * `wave.qa` (`native-youtube-fail`, `newpipe-fail`). Production builds ignore the extra.
 */
internal object QaFaults {
    @Volatile private var nativeYoutubeFails = false
    @Volatile private var newPipeFails = false

    fun configure(spec: String?) {
        if (!BuildConfig.QA_FAULTS) {
            nativeYoutubeFails = false
            newPipeFails = false
            return
        }
        val tokens = spec.orEmpty().split(',').map { it.trim() }
        nativeYoutubeFails = "native-youtube-fail" in tokens
        newPipeFails = "newpipe-fail" in tokens
    }

    fun failNativeYoutube(): Boolean = BuildConfig.QA_FAULTS && nativeYoutubeFails

    fun failNewPipe(): Boolean = BuildConfig.QA_FAULTS && newPipeFails
}
