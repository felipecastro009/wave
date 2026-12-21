// SPDX-License-Identifier: GPL-3.0-or-later
package com.wave.music

import android.content.Context
import android.content.SharedPreferences
import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.TransferListener
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.CacheWriter
import androidx.media3.datasource.cache.LeastRecentlyUsedCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import java.io.File
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/**
 * On-disk media cache for YouTube audio (native and NewPipe). Lives in noBackupFilesDir so Android's
 * cache cleaner cannot evict it, keyed by logical track identity (never by expiring URL), and uses
 * Media3's thread-safe LRU evictor, not a custom one.
 */
@OptIn(UnstableApi::class)
internal object WaveAudioCache {
    private const val CACHE_DIR_NAME = "audio_cache"
    private const val MAX_BYTES = 512L * 1024L * 1024L

    @Volatile private var cache: SimpleCache? = null
    @Volatile private var appContext: Context? = null
    @Volatile private var formatPrefs: SharedPreferences? = null
    private val formatLock = Any()

    @Synchronized
    fun init(context: Context) {
        if (cache != null) return
        val app = context.applicationContext ?: return
        appContext = app
        formatPrefs = app.getSharedPreferences("wave_audio_cache_formats", Context.MODE_PRIVATE)
        val dir = File(app.noBackupFilesDir, CACHE_DIR_NAME)
        cache = runCatching {
            SimpleCache(dir, LeastRecentlyUsedCacheEvictor(MAX_BYTES), StandaloneDatabaseProvider(app))
        }.getOrNull()
    }

    fun dataSourceFactory(context: Context, seekOpenGate: NativeSeekOpenGate? = null): DataSource.Factory {
        init(context)
        return object : DataSource.Factory {
            override fun createDataSource(): DataSource = WaveCachingDataSource(context, seekOpenGate)
        }
    }

    internal fun cacheOrNull(): SimpleCache? = cache

    /** Stable cache key for a catalog track: the expiring signed URL is never the identity. */
    fun keyForTrack(trackId: String): String = "wave-audio:$trackId"

    internal fun isCacheable(spec: DataSpec): Boolean {
        val uri = spec.uri
        if (!uri.scheme.equals("https", ignoreCase = true)) return false
        return spec.key != null && isNativeGoogleVideoUri(uri) && formatTagFor(uri.toString()) != null
    }

    /**
     * Identity of the exact audio file behind a googlevideo URL. Signed URLs change on every resolve,
     * but the format/itag/length/last-modified tuple stays stable for the same rendition; joining bytes
     * from two different tuples under one cache key produces an unreadable container.
     */
    internal fun formatTagFor(rawUrl: String): String? {
        val url = rawUrl.toHttpUrlOrNull() ?: return null
        val parts = listOf("itag", "mime", "clen", "lmt", "source").mapNotNull { key ->
            url.queryParameter(key)?.takeIf { it.isNotBlank() }?.let { "$key=$it" }
        }
        return parts.takeIf { it.isNotEmpty() }?.joinToString("|")
    }

    /**
     * Ensures [cacheKey] holds, or may hold, bytes of [formatTag]. A cached part from another format
     * (or from an older build with no format recorded) is removed first. Returns false when the old
     * reader still holds the entry, in which case callers bypass the cache rather than stitching files.
     */
    internal fun prepareFormat(cacheKey: String, formatTag: String): Boolean {
        val current = cache ?: return false
        synchronized(formatLock) {
            val stored = formatPrefs?.getString(cacheKey, null)
            if (stored == formatTag) return true
            val existing = runCatching { current.getCachedBytes(cacheKey, 0, Long.MAX_VALUE) }.getOrDefault(0L)
            if (existing > 0L) {
                discard(cacheKey)
                val remaining = runCatching { current.getCachedBytes(cacheKey, 0, Long.MAX_VALUE) }.getOrDefault(0L)
                if (remaining > 0L) return false
            }
            formatPrefs?.edit()?.putString(cacheKey, formatTag)?.apply()
            return true
        }
    }

    /**
     * Drops the cached bytes and recorded format for [cacheKey]. Media3 refuses to remove an entry
     * while a reader still holds it; callers schedule this shortly after rejecting the failed source,
     * like Barr-Music's recovery path does, so a poisoned/partial entry cannot be served on retry.
     */
    fun discard(cacheKey: String) {
        if (cacheKey.isBlank()) return
        synchronized(formatLock) {
            formatPrefs?.edit()?.remove(cacheKey)?.apply()
            val current = cache ?: return
            runCatching { current.removeResource(cacheKey) }
        }
    }

    /**
     * Warms the opening of the next track into the same cache the player reads, so a skip or a
     * transition opens on bytes already on disk. Blocking I/O: call from an IO dispatcher.
     */
    fun warmStart(uri: String, cacheKey: String, maxBytes: Long = 1L * 1024 * 1024) {
        val current = cache ?: return
        val app = appContext ?: return
        val tag = formatTagFor(uri) ?: return
        if (!prepareFormat(cacheKey, tag)) return
        val already = runCatching { current.getCachedBytes(cacheKey, 0, Long.MAX_VALUE) }.getOrDefault(0L)
        if (already >= maxBytes) return
        val clen = Uri.parse(uri).getQueryParameter("clen")?.toLongOrNull()
        val length = if (clen != null && clen > 0L) minOf(maxBytes, clen) else maxBytes
        val source = CacheDataSource.Factory()
            .setCache(current)
            .setUpstreamDataSourceFactory(ProviderAudioDataSource.Factory(app, null))
            .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)
            .createDataSource()
        val spec = DataSpec.Builder()
            .setUri(Uri.parse(uri))
            .setKey(cacheKey)
            .setPosition(0L)
            .setLength(length)
            .build()
        runCatching { CacheWriter(source, spec, null, null).cache() }
            .onFailure { debugLog { "cache warmStart stopped ${it.javaClass.simpleName}" } }
    }
}

@OptIn(UnstableApi::class)
internal class WaveCachingDataSource(
    context: Context,
    seekOpenGate: NativeSeekOpenGate? = null,
) : DataSource {
    private val appContext = context.applicationContext
    private val plain = ProviderAudioDataSource(appContext, seekOpenGate)
    private val cacheSource: DataSource = WaveAudioCache.cacheOrNull()?.let { cache ->
        CacheDataSource.Factory()
            .setCache(cache)
            .setUpstreamDataSourceFactory(ProviderAudioDataSource.Factory(appContext, seekOpenGate))
            .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)
            .createDataSource()
    } ?: plain

    private var active: DataSource? = null

    override fun addTransferListener(transferListener: TransferListener) {
        plain.addTransferListener(transferListener)
        if (cacheSource !== plain) cacheSource.addTransferListener(transferListener)
    }

    override fun open(dataSpec: DataSpec): Long {
        runCatching { active?.close() }
        val requested = dataSpec.uri.toString()
        val resolvedRaw = WaveStreamUriRegistry.resolve(requested)
            ?: throw java.io.IOException("unresolved virtual stream")
        val spec = if (resolvedRaw != requested) {
            dataSpec.buildUpon().setUri(Uri.parse(resolvedRaw)).build()
        } else dataSpec
        var useCache = cacheSource !== plain && WaveAudioCache.isCacheable(spec)
        if (useCache) {
            val key = spec.key
            val tag = WaveAudioCache.formatTagFor(spec.uri.toString())
            useCache = key != null && tag != null && WaveAudioCache.prepareFormat(key, tag)
            if (!useCache) debugLog { "audio cache bypassed: format mismatch/locked entry" }
        }
        val delegate = if (useCache) cacheSource else plain
        active = delegate
        return delegate.open(spec)
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int =
        active?.read(buffer, offset, length) ?: androidx.media3.common.C.RESULT_END_OF_INPUT

    override fun getUri(): Uri? = active?.uri

    override fun getResponseHeaders(): Map<String, List<String>> = active?.responseHeaders.orEmpty()

    override fun close() {
        val current = active
        active = null
        runCatching { current?.close() }
    }
}
