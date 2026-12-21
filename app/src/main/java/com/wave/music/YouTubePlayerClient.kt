// SPDX-License-Identifier: GPL-3.0-or-later
// Adapted from Barr-Music (GPL-3.0), shared/.../data/innertube/PlayerClient.kt.
package com.wave.music

import java.util.Locale
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/**
 * Identity a googlevideo URL says minted it, as far as its media fetch has to repeat it.
 *
 * googlevideo compares the `c=`/`cver=` in the URL with the request headers of the media fetch;
 * a mismatch can throttle the response to a crawl or refuse it with 403.
 */
internal data class YouTubePlayerClient(
    val clientName: String,
    val clientVersion: String,
    val userAgent: String,
    val origin: String? = null,
) {
    val referer: String? get() = origin?.let { "$it/" }

    fun mediaHeaders(): Map<String, String> = buildMap {
        put("User-Agent", userAgent)
        origin?.let { put("Origin", it) }
        referer?.let { put("Referer", it) }
    }

    companion object {
        private const val MUSIC_ORIGIN = "https://music.youtube.com"
        private const val YOUTUBE_ORIGIN = "https://www.youtube.com"
        private const val WEB_USER_AGENT =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 " +
                "(KHTML, like Gecko) Chrome/141.0.0.0 Safari/537.36"

        private val IOS = YouTubePlayerClient(
            clientName = "IOS",
            clientVersion = YtClientIdentity.IOS_VERSION,
            userAgent = YtClientIdentity.IOS_UA,
        )
        private val IOS_MUSIC = YouTubePlayerClient(
            clientName = "IOS_MUSIC",
            clientVersion = YtClientIdentity.IOS_MUSIC_VERSION,
            userAgent = YtClientIdentity.IOS_MUSIC_UA,
        )
        private val ANDROID_VR = YouTubePlayerClient(
            clientName = "ANDROID_VR",
            clientVersion = YtClientIdentity.VR_VERSION,
            userAgent = YtClientIdentity.VR_UA,
        )
        private val ANDROID = YouTubePlayerClient(
            clientName = "ANDROID",
            clientVersion = "21.26.364",
            userAgent = "com.google.android.youtube/21.26.364 " +
                "(Linux; U; Android 15; en_US; Pixel 9 Pro; Build/AP4A.250205.002; Cronet/132.0.6834.79) gzip",
        )
        private val ANDROID_MUSIC = YouTubePlayerClient(
            clientName = "ANDROID_MUSIC",
            clientVersion = "8.39.42",
            userAgent = "com.google.android.apps.youtube.music/8.39.42 " +
                "(Linux; U; Android 15; en_US; Pixel 9 Pro; Build/AP4A.250205.002) gzip",
        )
        private val WEB_REMIX = YouTubePlayerClient(
            clientName = "WEB_REMIX",
            clientVersion = "1.20260707.12.00",
            userAgent = WEB_USER_AGENT,
            origin = MUSIC_ORIGIN,
        )
        private val WEB = YouTubePlayerClient(
            clientName = "WEB",
            clientVersion = "2.20260708.00.00",
            userAgent = WEB_USER_AGENT,
            origin = YOUTUBE_ORIGIN,
        )
        private val TVHTML5 = YouTubePlayerClient(
            clientName = "TVHTML5",
            clientVersion = "7.20260707.07.00",
            userAgent = "Mozilla/5.0(SMART-TV; Linux; Tizen 4.0.0.2) AppleWebkit/605.1.15 " +
                "(KHTML, like Gecko) SamsungBrowser/9.2 TV Safari/605.1.15",
            origin = YOUTUBE_ORIGIN,
        )

        fun forStreamUrl(url: String): YouTubePlayerClient {
            val parsed = url.toHttpUrlOrNull() ?: return IOS
            val name = parsed.queryParameter("c")?.uppercase(Locale.ROOT) ?: return IOS
            return when {
                name == "IOS_MUSIC" -> IOS_MUSIC
                name.startsWith("IOS") -> IOS
                name == "ANDROID_VR" -> ANDROID_VR
                name == "ANDROID_MUSIC" -> ANDROID_MUSIC
                name.startsWith("ANDROID") -> ANDROID
                name.startsWith("TVHTML5") -> TVHTML5
                name == "WEB_REMIX" -> WEB_REMIX
                name.startsWith("WEB") || name == "MWEB" -> WEB
                name == "VISIONOS" -> visionOs(parsed.queryParameter("cver"))
                else -> IOS
            }
        }

        private fun visionOs(version: String?): YouTubePlayerClient = YouTubePlayerClient(
            clientName = "VISIONOS",
            clientVersion = version ?: YtClientIdentity.VISIONOS_VERSION,
            userAgent = YtClientIdentity.visionOsUa(YtClientIdentity.currentGl()),
        )

        /** Largest single range googlevideo reliably serves for [url]'s issuing client. */
        fun rangeBytesFor(url: String): Long {
            val parsed = url.toHttpUrlOrNull() ?: return Long.MAX_VALUE
            if (!parsed.host.endsWith("googlevideo.com")) return Long.MAX_VALUE
            val name = parsed.queryParameter("c")?.uppercase(Locale.ROOT)
            return if (name == "ANDROID_VR" || name?.startsWith("TVHTML5_SIMPLY") == true) {
                NARROW_RANGE_BYTES
            } else {
                RANGE_BYTES
            }
        }

        private const val RANGE_BYTES = 1024L * 1024
        private const val NARROW_RANGE_BYTES = 512L * 1024

        /**
         * Headers the media fetch for [url] must carry. InnerTubeX-minted URLs keep the exact
         * headers of the client that issued them; other URLs are dressed from `c=`/`cver=`.
         */
        fun mediaHeadersFor(url: String): Map<String, String> =
            YouTubeStreamResolver.headersFor(url)
                ?: InnerTubeXResolver.headersFor(url)
                ?: forStreamUrl(url).mediaHeaders()
    }
}

/** Shared YouTube OkHttp transport: address-family aware DNS and connect guard for both API and media. */
internal val YOUTUBE_HTTP: okhttp3.OkHttpClient by lazy {
    okhttp3.OkHttpClient.Builder()
        .dns(YouTubeAddressFamily.dns)
        .addInterceptor(YouTubeAddressFamily.connectGuard)
        .addInterceptor(WaveOfflineNetwork.interceptor("youtube"))
        .connectTimeout(15, java.util.concurrent.TimeUnit.SECONDS)
        .readTimeout(30, java.util.concurrent.TimeUnit.SECONDS)
        .qaAudit()
        .build()
}
