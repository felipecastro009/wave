package com.wave.music

import android.app.Application
import android.content.Context
import coil3.ImageLoader
import coil3.SingletonImageLoader
import coil3.network.okhttp.OkHttpNetworkFetcherFactory
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import java.io.IOException

internal class OfflineNetworkBlocked : IOException("Wave offline mode")

/** In-process gate before DNS/socket. Cached data and content/file playback stay available. */
internal object WaveOfflineNetwork {
    @Volatile var enabled: Boolean = false

    fun requireOnline(category: String, audit: Boolean = BuildConfig.QA_AUDIT) {
        if (!enabled) return
        if (audit) QaAudit.logical("offline_blocked:$category")
        throw OfflineNetworkBlocked()
    }

    fun interceptor(category: String? = null): Interceptor = Interceptor { chain ->
        requireOnline(category ?: QaAudit.category(chain.request().url.host))
        chain.proceed(chain.request())
    }
}

/**
 * The only sanctioned way to build an outbound OkHttp client.
 *
 * Offline mode promises that nothing leaves the device, so the gate has to be a property of the
 * client, not of the caller: it must run before DNS, before a socket and before any credential is
 * attached. A client built with a bare `OkHttpClient.Builder` skips it silently, which is how
 * lyrics lookups and scrobble POSTs used to escape while the UI said "offline". `OfflineGuardTest`
 * fails the build when a new builder site appears without this call.
 */
internal fun OkHttpClient.Builder.waveNetwork(category: String): OkHttpClient.Builder =
    addInterceptor(WaveOfflineNetwork.interceptor(category))

class WaveApplication : Application(), SingletonImageLoader.Factory {
    override fun onCreate() {
        super.onCreate()
        WaveOfflineNetwork.enabled = getSharedPreferences("home_preferences", MODE_PRIVATE)
            .getBoolean("offline_only_mode", false)
        WaveAudioCache.init(this)
        InnerTubeXResolver.init(this)
        // The crash is the last thing the trail has to hold: without it the file ends at the last
        // line before the process died and says nothing about why.
        WaveDiagnostics.restoreFromDisk(this)
        WaveDiagnostics.installCrashHandler(this, Thread.getDefaultUncaughtExceptionHandler())
    }

    override fun newImageLoader(context: Context): ImageLoader {
        val client = OkHttpClient.Builder()
            .waveNetwork("images")
            .apply { if (BuildConfig.QA_AUDIT) eventListenerFactory { QaAudit.listener("images") } }
            .build()
        // Coil checks its memory/disk caches first. The dedicated HTTP guard covers misses only.
        return ImageLoader.Builder(context).components {
            add(OkHttpNetworkFetcherFactory(callFactory = { client }))
        }.build()
    }
}
