// SPDX-License-Identifier: GPL-3.0-or-later
package com.wave.music

import android.content.Context
import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.TransferListener
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.LeastRecentlyUsedCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import java.io.File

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

    @Synchronized
    fun init(context: Context) {
        if (cache != null) return
        val app = context.applicationContext ?: return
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
        return spec.key != null && isNativeGoogleVideoUri(uri)
    }

    /**
     * Drops the cached bytes for [cacheKey]. Media3 refuses to remove an entry while a reader still
     * holds it; callers schedule this shortly after rejecting the failed source, like Barr-Music's
     * recovery path does, so a poisoned/partial entry cannot be served on the next retry.
     */
    fun discard(cacheKey: String) {
        val current = cache ?: return
        if (cacheKey.isBlank()) return
        runCatching { current.removeResource(cacheKey) }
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
        val useCache = cacheSource !== plain && WaveAudioCache.isCacheable(dataSpec)
        val delegate = if (useCache) cacheSource else plain
        active = delegate
        return delegate.open(dataSpec)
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
