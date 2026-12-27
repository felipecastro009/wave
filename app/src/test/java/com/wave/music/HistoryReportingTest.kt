package com.wave.music

import kotlinx.coroutines.runBlocking
import okhttp3.HttpUrl
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * What a play registration is made of, measured against the live service on 2026-12-26:
 *
 *  - WEB_REMIX only offers `playbackTracking` to a browser that quotes the current player revision.
 *    Without one the answer is HTTP 200 with `playabilityStatus: UNPLAYABLE` and no tracking block
 *    at all, which is why history was silently never written;
 *  - one play is three pings sharing one client-playback-nonce: playback, atr, watchtime.
 */
class HistoryReportingTest {
    private val cookie = "SAPISID=abc123; __Secure-3PAPISID=abc123"

    private val watchPage = """
        <html><script>var cfg = {"jsUrl":"/s/player/e03ac44d/player_es6.vflset/pt_BR/base.js"};</script></html>
    """.trimIndent()

    private val playerScript = """
        var b=a;var c=20802;ytcfg.set({"STS":20802});
        var cfg={signatureTimestamp:20802,other:1};
    """.trimIndent()

    private fun trackingBlock(host: String = "https://s.youtube.com") = """
        {"playbackTracking":{
          "videostatsPlaybackUrl":{"baseUrl":"$host/api/stats/playback?cl=1&docid=vid&el=detailpage&len=210"},
          "videostatsWatchtimeUrl":{"baseUrl":"$host/api/stats/watchtime?cl=1&docid=vid&el=detailpage&len=210"},
          "atrUrl":{"baseUrl":"$host/api/stats/atr?c=WEB_REMIX&docid=vid&el=detailpage","elapsedMediaTimeSeconds":5}
        }}
    """.trimIndent()

    private class Seen(val url: HttpUrl, val body: String)

    private fun client(
        tracking: String? = null,
        onPlayer: () -> Unit = {},
        scriptReads: MutableList<Int> = mutableListOf()
    ): Pair<InnerTubeClient, MutableList<Seen>> {
        val seen = mutableListOf<Seen>()
        val interceptor = Interceptor { chain ->
            val request = chain.request()
            val body = request.body?.let { Buffer().also { buffer -> it.writeTo(buffer) }.readUtf8() }.orEmpty()
            seen += Seen(request.url, body)
            val path = request.url.encodedPath
            val (code, payload, type) = when {
                path.endsWith("/base.js") -> {
                    scriptReads += 1
                    Triple(200, playerScript, "application/javascript")
                }
                path == "/watch" -> Triple(200, watchPage, "text/html")
                path == "/youtubei/v1/player" -> {
                    onPlayer()
                    Triple(200, tracking ?: """{"playabilityStatus":{"status":"UNPLAYABLE","reason":"x"}}""", "application/json")
                }
                path.startsWith("/api/stats/") -> Triple(204, "", "text/plain")
                else -> Triple(404, "", "text/plain")
            }
            Response.Builder()
                .request(request).protocol(Protocol.HTTP_1_1).code(code).message("x")
                .body(payload.toResponseBody(type.toMediaType())).build()
        }
        val http = OkHttpClient.Builder().addInterceptor(interceptor).build()
        return InnerTubeClient(http) to seen
    }

    private fun statsCalls(seen: List<Seen>) = seen.filter { it.url.encodedPath.startsWith("/api/stats/") }

    @Test fun thePlayerRequestQuotesTheCurrentRevision() = runBlocking {
        val (client, seen) = client(trackingBlock())
        client.registerPlayback("vid", playedSeconds = 95, cookie = cookie)
        val player = seen.single { it.url.encodedPath == "/youtubei/v1/player" }
        assertTrue("player body must describe where playback happens", player.body.contains("\"playbackContext\""))
        assertTrue("the revision must be quoted", player.body.contains("\"signatureTimestamp\":20802"))
        assertTrue(player.body.contains("\"html5Preference\":\"HTML5_PREF_WANTS\""))
    }

    @Test fun onePlayRunsTheThreePingsWithOneNonce() = runBlocking {
        val (client, seen) = client(trackingBlock())
        client.registerPlayback("vid", playedSeconds = 95, cookie = cookie)
        val pings = statsCalls(seen)
        assertEquals(listOf("/api/stats/playback", "/api/stats/atr", "/api/stats/watchtime"), pings.map { it.url.encodedPath })
        val nonces = pings.mapNotNull { it.url.queryParameter("cpn") }.toSet()
        assertEquals("every ping of one play carries the same nonce", 1, nonces.size)
        assertEquals(16, nonces.single().length)
    }

    @Test fun thePlaybackPingIdentifiesTheWebClient() = runBlocking {
        val (client, seen) = client(trackingBlock())
        client.registerPlayback("vid", playedSeconds = 95, cookie = cookie)
        val playback = statsCalls(seen).first()
        assertEquals("2", playback.url.queryParameter("ver"))
        assertEquals("WEB_REMIX", playback.url.queryParameter("c"))
        assertNull("the atr URL carries its own client params", statsCalls(seen)[1].url.queryParameter("ver"))
    }

    @Test fun theWatchtimePingClosesThePlay() = runBlocking {
        val (client, seen) = client(trackingBlock())
        client.registerPlayback("vid", playedSeconds = 95, cookie = cookie)
        val watchtime = statsCalls(seen).last().url
        assertEquals("0", watchtime.queryParameter("st"))
        assertEquals("95", watchtime.queryParameter("et"))
        assertEquals("95", watchtime.queryParameter("cmt"))
        assertEquals("paused", watchtime.queryParameter("state"))
        assertEquals("1", watchtime.queryParameter("final"))
    }

    @Test fun aPlayWithNoTrackingIsAVerdictAndRereadsTheRevisionOnce() = runBlocking {
        val scriptReads = mutableListOf<Int>()
        val (client, seen) = client(tracking = null, scriptReads = scriptReads)
        val failure = runCatching { client.registerPlayback("vid", playedSeconds = 95, cookie = cookie) }.exceptionOrNull()
        assertTrue("a play the service will not register must be permanent, not retried: $failure",
            failure is HistoryUnavailable)
        assertEquals("a stale revision is the one thing worth re-reading", 2, scriptReads.size)
        assertEquals("nothing may be pinged without a tracking block", 0, statsCalls(seen).size)
    }

    @Test fun aTrackingUrlOutsideYouTubeIsNeverPinged() = runBlocking {
        val (client, seen) = client(trackingBlock(host = "https://tracker.example"))
        val failure = runCatching { client.registerPlayback("vid", playedSeconds = 95, cookie = cookie) }.exceptionOrNull()
        assertTrue(failure is HistoryUnavailable)
        assertTrue(seen.none { it.url.host == "tracker.example" })
    }

    @Test fun theRevisionIsReadOnceAndReused() = runBlocking {
        val scriptReads = mutableListOf<Int>()
        val (client, _) = client(trackingBlock(), scriptReads = scriptReads)
        client.registerPlayback("vid", playedSeconds = 30, cookie = cookie)
        client.registerPlayback("vid2", playedSeconds = 30, cookie = cookie)
        assertEquals("the 2.9 MB read is paid once per cache window", 1, scriptReads.size)
    }

    @Test fun aSignedOutSessionWritesNothing() = runBlocking {
        val (client, seen) = client(trackingBlock())
        val failure = runCatching { client.registerPlayback("vid", playedSeconds = 30, cookie = "PREF=1") }.exceptionOrNull()
        assertTrue(failure is SyncExpired)
        assertTrue(seen.isEmpty())
    }

    @Test fun theOutboxRowCarriesTheSecondsAndReadsBack() {
        assertEquals("vid|95", historyValue("vid", 95_400))
        assertEquals("vid|0", historyValue("vid", 400))
        assertEquals("vid" to 95L, parseHistoryValue("vid|95"))
        // A row written before the seconds rode along still names its video.
        assertEquals("vid" to 0L, parseHistoryValue("vid"))
        assertNotNull(parseHistoryValue("vid|").first.ifEmpty { null })
    }

    @Test fun thePlayerRevisionIsFoundInBothShapes() {
        assertEquals(20802, parseSignatureTimestamp("x=1;signatureTimestamp:20802;y=2"))
        assertEquals(20802, parseSignatureTimestamp("""{"signatureTimestamp"=20802}"""))
        assertNull(parseSignatureTimestamp("nothing here"))
        assertNull(parseSignatureTimestamp("signatureTimestamp:12"))
    }
}
