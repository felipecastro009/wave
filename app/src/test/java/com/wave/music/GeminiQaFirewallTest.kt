package com.wave.music

import java.io.IOException
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class GeminiQaFirewallTest {
    @Test fun evaluationTransportRejectsDiscoveryAndGenerationBeforeTheFixtureTransport() {
        var dispatched = 0
        val blocked = fakeClient(true) { dispatched++ }
        val allowedControl = fakeClient(false) { dispatched++ }
        val headers = Request.Builder().header("x-goog-api-key", "synthetic-local-not-a-key")
        val list = headers.url("https://fixtures.invalid/models").get().build()
        val run = headers.url("https://fixtures.invalid/models/test:generateContent").post("{}".toRequestBody()).build()
        for (request in listOf(list, run)) {
            assertThrows(IOException::class.java) { blocked.newCall(request).execute().close() }
        }
        assertEquals(0, dispatched)
        for (request in listOf(list, run)) {
            allowedControl.newCall(request).execute().use { assertEquals(200, it.code) }
        }
        assertEquals(2, dispatched)
    }

    private fun fakeClient(blocked: Boolean, dispatch: () -> Unit): OkHttpClient =
        OkHttpClient.Builder().blockQaGemini(blocked).addInterceptor { chain ->
            dispatch()
            Response.Builder().request(chain.request()).code(200).protocol(Protocol.HTTP_1_1)
                .message("Fixture").body("{}".toResponseBody()).build()
        }.build()
}
