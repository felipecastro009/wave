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

class WaveApplication : Application(), SingletonImageLoader.Factory {
    override fun onCreate() {
        super.onCreate()
        WaveOfflineNetwork.enabled = getSharedPreferences("home_preferences", MODE_PRIVATE)
            .getBoolean("offline_only_mode", false)
        WaveAudioCache.init(this)
        InnerTubeXResolver.init(this)
    }

    override fun newImageLoader(context: Context): ImageLoader {
        val client = OkHttpClient.Builder()
            .addInterceptor(WaveOfflineNetwork.interceptor("images"))
            .apply { if (BuildConfig.QA_AUDIT) eventListenerFactory { QaAudit.listener("images") } }
            .build()
        // Coil checks its memory/disk caches first. The dedicated HTTP guard covers misses only.
        return ImageLoader.Builder(context).components {
            add(OkHttpNetworkFetcherFactory(callFactory = { client }))
        }.build()
    }
}
