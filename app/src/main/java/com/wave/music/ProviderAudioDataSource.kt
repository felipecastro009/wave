package com.wave.music

import android.content.Context
import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.TransferListener
import androidx.media3.datasource.okhttp.OkHttpDataSource
import java.io.IOException
import java.util.Locale
import java.util.concurrent.TimeUnit
import okhttp3.CookieJar
import okhttp3.OkHttpClient

/**
 * Routes audio fetches to isolated clients:
 * - Google Video URLs keep the existing chunked YouTube source.
 * - Muzo CDN URLs get only their own Authorization header and never Google cookies.
 * - Other local/remote sources use a cookie-free generic client.
 * Redirects are not followed for the authenticated Muzo CDN client, so credentials cannot be
 * forwarded to a different host.
 */
@OptIn(UnstableApi::class)
internal class ProviderAudioDataSource(context: Context) : DataSource {
    private val appContext = context.applicationContext
    private val youtubeSource = ChunkedYouTubeDataSource(appContext)
    private val newPipeHttp: HttpDataSource = OkHttpDataSource.Factory(NewPipeHttpClient.client).createDataSource().apply {
        setRequestProperty(
            "User-Agent",
            "Mozilla/5.0 (Linux; Android 12; Wave) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Mobile Safari/537.36"
        )
    }
    private val newPipeSource = DefaultDataSource(appContext, newPipeHttp)
    private val muzoHttp: HttpDataSource = OkHttpDataSource.Factory(MuzoHttpClient.client).createDataSource()
    private val muzoSource = DefaultDataSource(appContext, muzoHttp)
    private val genericHttp: HttpDataSource = OkHttpDataSource.Factory(GenericHttpClient.client).createDataSource().apply {
        setRequestProperty("User-Agent", "Wave/1.0")
    }
    private val genericSource = DefaultDataSource(appContext, genericHttp)
    private var active: DataSource? = null

    class Factory(private val context: Context) : DataSource.Factory {
        override fun createDataSource(): DataSource = ProviderAudioDataSource(context)
    }

    private fun isYouTubeMediaHost(uri: Uri): Boolean {
        if (!uri.scheme.equals("https", ignoreCase = true)) return false
        val host = uri.host?.lowercase(Locale.ROOT) ?: return false
        return host == "googlevideo.com" || host.endsWith(".googlevideo.com")
    }

    override fun addTransferListener(transferListener: TransferListener) {
        youtubeSource.addTransferListener(transferListener)
        newPipeSource.addTransferListener(transferListener)
        muzoSource.addTransferListener(transferListener)
        genericSource.addTransferListener(transferListener)
    }

    override fun open(dataSpec: DataSpec): Long {
        runCatching { active?.close() }
        val uri = dataSpec.uri
        val delegate = when {
            // NewPipe URLs use their own generic range-capable client and never enter the native
            // chunked YouTube source (whose UA ladder would send the wrong client identity).
            NewPipeUrlRegistry.contains(uri.toString()) -> newPipeSource
            isYouTubeMediaHost(uri) -> youtubeSource
            MuzoStreamAuth.isAllowedHost(uri) -> {
                if (QaMuzoGuard.shouldBlock("cdn")) throw IOException("Muzo blocked in QA build")
                val authorization = MuzoStreamAuth.authorizationFor(uri)
                if (authorization != null) {
                    muzoHttp.setRequestProperty("Authorization", authorization)
                    muzoSource
                } else {
                    genericSource
                }
            }
            else -> genericSource
        }
        active = delegate
        return delegate.open(dataSpec)
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int =
        active?.read(buffer, offset, length) ?: C.RESULT_END_OF_INPUT

    override fun close() {
        val current = active
        active = null
        runCatching { current?.close() }
    }

    override fun getUri(): Uri? = active?.uri

    override fun getResponseHeaders(): Map<String, List<String>> = active?.responseHeaders.orEmpty()

    private object MuzoHttpClient {
        val client: OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .callTimeout(60, TimeUnit.SECONDS)
            .followRedirects(false)
            .followSslRedirects(false)
            .cookieJar(CookieJar.NO_COOKIES)
            .qaAudit()
            .build()
    }

    private object NewPipeHttpClient {
        val client: OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .cookieJar(CookieJar.NO_COOKIES)
            .qaAudit()
            .build()
    }

    private object GenericHttpClient {
        val client: OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .cookieJar(CookieJar.NO_COOKIES)
            .qaAudit()
            .build()
    }
}
