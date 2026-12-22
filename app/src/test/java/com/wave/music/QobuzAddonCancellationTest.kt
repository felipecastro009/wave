package com.wave.music

import java.net.ServerSocket
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.OkHttpClient
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The lossless ladder's budget is only real if the HTTP call can be cancelled.
 *
 * A blocking `execute()` inside `withContext(Dispatchers.IO)` ignores coroutine cancellation, so a
 * `withTimeoutOrNull` around it waited for the socket instead of for its own deadline — the reason a
 * real device measured 5.6s and 9s starts under a 2s budget.
 */
class QobuzAddonCancellationTest {
    @Test
    fun cancellingTheBudgetCancelsTheAddonRequest() = runBlocking {
        val server = ServerSocket(0)
        val serverThread = thread(isDaemon = true) {
            runCatching {
                server.accept().use { socket ->
                    // Read the request head, then stay mute: the client must not answer this.
                    socket.getInputStream().read(ByteArray(4_096))
                    Thread.sleep(6_000L)
                }
            }
        }
        val http = OkHttpQobuzAddonHttp(
            OkHttpClient.Builder()
                .connectTimeout(2, TimeUnit.SECONDS)
                .readTimeout(10, TimeUnit.SECONDS)
                .callTimeout(10, TimeUnit.SECONDS)
                .build()
        )

        val started = System.nanoTime()
        val result = try {
            withTimeoutOrNull(200L) { http.get("http://127.0.0.1:${server.localPort}/manifest") }
        } catch (_: java.io.IOException) {
            // An abandoned request may also surface as a socket error; the timing is what matters.
            null
        }
        val elapsedMs = (System.nanoTime() - started) / 1_000_000L
        server.close()
        serverThread.interrupt()

        assertNull("the budget must stop waiting for a mute provider", result)
        assertTrue(
            "cancellation took ${elapsedMs}ms for a 200ms budget: the request ignores cancellation",
            elapsedMs < 1_500L
        )
    }
}
