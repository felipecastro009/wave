package com.wave.music

import java.io.File
import java.net.ServerSocket
import java.util.concurrent.TimeUnit
import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * Offline mode is a promise made in the UI, so it has to be provable at the two points that matter:
 * the sweep that finds every client, and the interceptor itself.
 */
class OfflineGuardTest {
    /**
     * Files allowed to build an OkHttp client without `waveNetwork`. Keep this empty: the point of
     * the sweep is that no client can be built outside the gate. If a genuine exception appears it
     * has to be named here with the reason it cannot make a user-facing call.
     */
    private val allowedWithoutGuard = mapOf<String, String>()

    private val builderMarker = "OkHttpClient.Builder()"
    private val guardMarker = ".waveNetwork("

    private fun countOccurrences(text: String, marker: String): Int {
        var cursor = text.indexOf(marker)
        var count = 0
        while (cursor >= 0) {
            count++
            cursor = text.indexOf(marker, cursor + marker.length)
        }
        return count
    }

    @After fun restoreOnlineMode() {
        WaveOfflineNetwork.enabled = false
    }

    @Test fun everyOkHttpClientBuilderInstallsTheOfflineGate() {
        val sites = MainSource.files().filter { builderMarker in it.readText() }
        assertTrue("the sweep found no clients at all", sites.size >= 19)

        val offenders = sites
            .filter { it.name !in allowedWithoutGuard }
            .mapNotNull { file ->
                val text = file.readText()
                val builders = countOccurrences(text, builderMarker)
                val guards = countOccurrences(text, guardMarker)
                if (guards < builders) "${file.name} ($builders builders, $guards guarded)" else null
            }
        assertTrue(
            "offline mode cannot stop these clients from reaching the network: $offenders",
            offenders.isEmpty()
        )
    }

    @Test fun theAllowlistStaysJustifiedAndSmall() {
        val present = MainSource.files().map { it.name }.toSet()
        val stale = allowedWithoutGuard.keys.filter { it !in present }
        assertTrue("allowlist names files that no longer exist: $stale", stale.isEmpty())
    }

    @Test fun enabledOfflineModeBlocksBeforeAnySocketIsOpened() {
        // Port 1 is not listening. A guarded client must never get far enough to notice, so the
        // exception has to be the gate's own rather than a ConnectException.
        val client = OkHttpClient.Builder()
            .waveNetwork("test")
            .connectTimeout(2, TimeUnit.SECONDS)
            .build()
        WaveOfflineNetwork.enabled = true
        val request = Request.Builder().url("http://127.0.0.1:1/lyrics").build()
        try {
            client.newCall(request).execute().close()
            fail("offline mode let a request through")
        } catch (_: OfflineNetworkBlocked) {
        }
    }

    @Test fun onlineModePassesTheSameClientThrough() {
        ServerSocket(0).use { server ->
            val port = server.localPort
            val serving = Thread {
                runCatching {
                    server.accept().use { socket ->
                        socket.getInputStream().read(ByteArray(1024))
                        socket.getOutputStream().write(
                            "HTTP/1.1 200 OK\r\nContent-Length: 2\r\nConnection: close\r\n\r\nok"
                                .toByteArray()
                        )
                        socket.getOutputStream().flush()
                    }
                }
            }.apply {
                isDaemon = true
                start()
            }

            val client = OkHttpClient.Builder()
                .waveNetwork("test")
                .connectTimeout(5, TimeUnit.SECONDS)
                .readTimeout(5, TimeUnit.SECONDS)
                .build()
            WaveOfflineNetwork.enabled = false
            client.newCall(Request.Builder().url("http://127.0.0.1:$port/").build()).execute().use {
                assertEquals(200, it.code)
                assertEquals("ok", it.body?.string())
            }
            serving.join(5_000)
        }
    }

    @Test fun theGateDoesNotLiveInsideTheQaAuditExtension() {
        val source = File("src/main/java/com/wave/music/QaAudit.kt").readText()
        // The QA extension used to be the only thing installing the gate. If it comes back, a
        // build without QA would silently lose offline protection.
        assertFalse(
            "the offline gate must not live inside the QA audit extension",
            source.contains("addInterceptor(WaveOfflineNetwork.interceptor")
        )
    }
}
