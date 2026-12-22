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
import kotlinx.coroutines.runBlocking
import java.util.concurrent.TimeUnit
import okhttp3.CookieJar
import okhttp3.OkHttpClient

/**
 * Routes audio fetches to isolated clients:
 * - Google Video URLs (native and NewPipe fallback) use the chunked YouTube source with the
 *   headers of the client that issued the URL.
 * - Muzo CDN URLs get only their own Authorization header and never Google cookies.
 * - Other local/remote sources use a cookie-free generic client.
 * Redirects are not followed for the authenticated Muzo CDN client, so credentials cannot be
 * forwarded to a different host.
 */
@OptIn(UnstableApi::class)
internal class ProviderAudioDataSource(
    context: Context,
    seekOpenGate: NativeSeekOpenGate? = null
) : DataSource {
    private val appContext = context.applicationContext
    private val youtubeSource = ChunkedYouTubeDataSource(appContext, seekOpenGate = seekOpenGate)
    private val newPipeHttp: HttpDataSource = OkHttpDataSource.Factory(NewPipeHttpClient.client).createDataSource()
    private val newPipeSource = DefaultDataSource(appContext, newPipeHttp)
    private val muzoHttp: HttpDataSource = OkHttpDataSource.Factory(MuzoHttpClient.client).createDataSource()
    private val muzoSource = DefaultDataSource(appContext, muzoHttp)
    private val genericHttp: HttpDataSource = OkHttpDataSource.Factory(GenericHttpClient.client).createDataSource().apply {
        setRequestProperty("User-Agent", "Wave/1.0")
    }
    private val genericSource = DefaultDataSource(appContext, genericHttp)
    private var active: DataSource? = null

    class Factory(private val context: Context, private val seekOpenGate: NativeSeekOpenGate? = null) : DataSource.Factory {
        override fun createDataSource(): DataSource = ProviderAudioDataSource(context, seekOpenGate)
    }

    override fun addTransferListener(transferListener: TransferListener) {
        youtubeSource.addTransferListener(transferListener)
        newPipeSource.addTransferListener(transferListener)
        muzoSource.addTransferListener(transferListener)
        genericSource.addTransferListener(transferListener)
    }

    private fun delegateFor(spec: DataSpec): DataSource {
        val uri = spec.uri
        val rawUri = uri.toString()
        return when {
            // All googlevideo URLs (native and NewPipe fallback) use the chunked source with the
            // headers of the client that issued the URL. NewPipe URLs only ever come from
            // googlevideo; non-Google redirected hosts keep the isolated generic client.
            isNativeGoogleVideoUri(uri) -> youtubeSource
            NewPipeUrlRegistry.contains(rawUri) -> {
                newPipeHttp.clearAllRequestProperties()
                YouTubePlayerClient.mediaHeadersFor(rawUri).forEach { (name, value) ->
                    newPipeHttp.setRequestProperty(name, value)
                }
                newPipeSource
            }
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
    }

    private fun httpStatusOf(error: Throwable): Int? =
        generateSequence(error) { it.cause?.takeIf { cause -> cause !== it } }.take(16)
            .filterIsInstance<HttpDataSource.InvalidResponseCodeException>().firstOrNull()?.responseCode

    override fun open(dataSpec: DataSpec): Long {
        runCatching { active?.close() }
        active = null
        val requested = dataSpec.uri.toString()
        val resolvedRaw = WaveStreamUriRegistry.resolve(requested)
            ?: throw IOException("unresolved virtual stream")
        var spec = if (resolvedRaw != requested) {
            dataSpec.buildUpon().setUri(Uri.parse(resolvedRaw)).build()
        } else dataSpec
        var delegate = delegateFor(spec)
        return try {
            active = delegate
            delegate.open(spec)
        } catch (first: IOException) {
            val status = httpStatusOf(first)
            val raw = spec.uri.toString()
            if ((status == 403 || status == 410) && isNativeGoogleVideoUri(spec.uri)) {
                val refreshed = runCatching {
                    runBlocking { WavePlaybackRefresh.refreshUrl(raw, status) }
                }.getOrNull()
                if (!refreshed.isNullOrBlank() && refreshed != raw) {
                    runCatching { delegate.close() }
                    spec = spec.buildUpon().setUri(Uri.parse(refreshed)).build()
                    delegate = delegateFor(spec)
                    active = delegate
                    return delegate.open(spec)
                }
            }
            throw first
        }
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
            .waveNetwork("stream")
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
            .waveNetwork("stream")
            .dns(YouTubeAddressFamily.dns)
            .addInterceptor(YouTubeAddressFamily.connectGuard)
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
            .waveNetwork("stream")
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .cookieJar(CookieJar.NO_COOKIES)
            .qaAudit()
            .build()
    }
}
