package com.wave.music

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.InputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

class Net004CancellationTest {
    private fun readHeaders(input: InputStream) {
        var state = 0
        while (true) {
            val b = input.read()
            if (b == -1) return
            state = when {
                b == '\r'.code && state == 0 -> 1
                b == '\n'.code && state == 1 -> 2
                b == '\r'.code && state == 2 -> 3
                b == '\n'.code && state == 3 -> return
                else -> if (b == '\r'.code) 1 else 0
            }
        }
    }

    private fun client() = OkHttpClient.Builder()
        .connectTimeout(2, TimeUnit.SECONDS)
        .readTimeout(5, TimeUnit.SECONDS)
        .writeTimeout(2, TimeUnit.SECONDS)
        .build()

    @Test fun cancellingBeforeHeadersCancelsTheTransportAndClosesTheSocket() = runBlocking {
        val server = ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).apply { soTimeout = 5_000 }
        val accepted = CountDownLatch(1)
        val clientClosed = CountDownLatch(1)
        val serverThread = thread(isDaemon = true) {
            try {
                server.accept().use { socket ->
                    accepted.countDown()
                    readHeaders(socket.getInputStream())
                    if (socket.getInputStream().read() == -1) clientClosed.countDown()
                }
            } catch (_: Exception) {
                clientClosed.countDown()
            }
        }
        try {
            val http = client()
            val request = Request.Builder().url("http://127.0.0.1:${server.localPort}/slow").build()
            var cancelled = false
            val job = launch(Dispatchers.Default) {
                try {
                    http.executeTextCancellable(request)
                } catch (e: CancellationException) {
                    cancelled = true
                    throw e
                }
            }
            assertTrue(accepted.await(2, TimeUnit.SECONDS))
            job.cancelAndJoin()
            assertTrue("the coroutine must observe cancellation", cancelled)
            assertTrue("the transport must close after cancellation", clientClosed.await(2, TimeUnit.SECONDS))
        } finally {
            server.close()
            serverThread.join(1_000)
        }
    }

    @Test fun cancellingWhileReadingTheBodyClosesTheSocketAndResponse() = runBlocking {
        val server = ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).apply { soTimeout = 5_000 }
        val headersSent = CountDownLatch(1)
        val clientClosed = CountDownLatch(1)
        val serverThread = thread(isDaemon = true) {
            try {
                server.accept().use { socket: Socket ->
                    readHeaders(socket.getInputStream())
                    socket.getOutputStream().apply {
                        write(
                            ("HTTP/1.1 200 OK\r\nContent-Length: 1000\r\n" +
                                "Content-Type: text/plain\r\nConnection: close\r\n\r\npartial").toByteArray()
                        )
                        flush()
                    }
                    headersSent.countDown()
                    if (socket.getInputStream().read() == -1) clientClosed.countDown()
                }
            } catch (_: Exception) {
                clientClosed.countDown()
            }
        }
        try {
            val http = client()
            val request = Request.Builder().url("http://127.0.0.1:${server.localPort}/slow-body").build()
            var cancelled = false
            val job = launch(Dispatchers.Default) {
                try {
                    http.executeTextCancellable(request)
                } catch (e: CancellationException) {
                    cancelled = true
                    throw e
                }
            }
            assertTrue(headersSent.await(2, TimeUnit.SECONDS))
            Thread.sleep(100)
            job.cancelAndJoin()
            assertTrue("the coroutine must observe cancellation during the body", cancelled)
            assertTrue("the transport must close while reading the body", clientClosed.await(2, TimeUnit.SECONDS))
        } finally {
            server.close()
            serverThread.join(1_000)
        }
    }
}
