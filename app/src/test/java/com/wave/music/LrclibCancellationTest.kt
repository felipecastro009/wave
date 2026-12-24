package com.wave.music

import java.net.ServerSocket
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The lyrics provider is bounded by `withTimeoutOrNull(8s)` upstream, and a budget is only real if
 * the socket call can be cancelled. A blocking `execute()` inside `withContext(IO)` ignored it, so
 * the provider window stretched to the socket's own 10s readTimeout instead of the 8s budget.
 *
 * These tests point [LrclibApi] at a local server: one that answers, one that stays mute.
 */
class LrclibCancellationTest {
    private fun http(timeoutSeconds: Long = 10L) = OkHttpClient.Builder()
        .connectTimeout(2, TimeUnit.SECONDS)
        .readTimeout(timeoutSeconds, TimeUnit.SECONDS)
        .callTimeout(timeoutSeconds, TimeUnit.SECONDS)
        .build()

    @Test
    fun cancellingTheBudgetCancelsTheLyricsRequest() = runBlocking {
        val server = ServerSocket(0)
        val reached = CountDownLatch(1)
        val serverThread = thread(isDaemon = true) {
            runCatching {
                server.accept().use { socket ->
                    // Read the request head, then stay mute: the client must not answer this.
                    socket.getInputStream().read(ByteArray(4_096))
                    reached.countDown()
                    Thread.sleep(6_000L)
                }
            }
        }
        val api = LrclibApi(http(), baseUrl = "http://127.0.0.1:${server.localPort}")

        val started = System.nanoTime()
        val result = try {
            withTimeoutOrNull(200L) { api.lookup("Every Breath You Take", "The Police", 293) }
        } catch (_: java.io.IOException) {
            // An abandoned request may also surface as a socket error; the timing is what matters.
            null
        }
        val elapsedMs = (System.nanoTime() - started) / 1_000_000L
        val didReach = reached.await(1, TimeUnit.SECONDS)
        server.close()
        serverThread.interrupt()

        assertTrue("the request never reached the injected host", didReach)
        assertNull("the budget must stop waiting for a mute provider", result)
        assertTrue(
            "cancellation took ${elapsedMs}ms for a 200ms budget: the request ignores cancellation",
            elapsedMs < 1_500L
        )
    }

    @Test
    fun theInjectedHostServesTheLyricsPath() = runBlocking {
        val body = """
            {"id":1,"instrumental":false,"plainLyrics":"",
             "syncedLyrics":"[00:01.00]And every move you make\n[00:05.50]Every bond you break"}
        """.trimIndent()
        val server = ServerSocket(0)
        val serverThread = thread(isDaemon = true) {
            runCatching {
                server.accept().use { socket ->
                    socket.getInputStream().read(ByteArray(8_192))
                    val payload = body.toByteArray()
                    val head = "HTTP/1.1 200 OK\r\n" +
                        "Content-Type: application/json\r\n" +
                        "Content-Length: ${payload.size}\r\n" +
                        "Connection: close\r\n\r\n"
                    socket.getOutputStream().apply {
                        write(head.toByteArray())
                        write(payload)
                        flush()
                    }
                }
            }
        }
        val api = LrclibApi(http(), baseUrl = "http://127.0.0.1:${server.localPort}")

        val outcome = try {
            withTimeoutOrNull(5_000L) { api.lookup("Every Breath You Take", "The Police", 293) }
        } finally {
            server.close()
            serverThread.interrupt()
        }

        assertNotNull("the lookup must resolve against the injected host", outcome)
        val lyrics = outcome!!.lyrics
        assertTrue("expected synced lyrics, got $lyrics", lyrics is Lyrics.Synced)
        assertEquals(
            listOf("And every move you make", "Every bond you break"),
            (lyrics as Lyrics.Synced).lines.map(LyricLine::text)
        )
    }
}
