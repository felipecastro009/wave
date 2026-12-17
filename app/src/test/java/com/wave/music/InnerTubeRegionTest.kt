package com.wave.music

import java.util.Locale
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class InnerTubeRegionTest {
    private lateinit var saved: Locale
    private val seenGl = mutableListOf<String>()

    @Before fun setUp() { saved = Locale.getDefault() }
    @After fun tearDown() { Locale.setDefault(saved) }

    private fun client(rejected: Set<String>, region: () -> String = { "" }): InnerTubeClient {
        val interceptor = Interceptor { chain ->
            val buffer = Buffer().also { chain.request().body!!.writeTo(it) }
            val gl = Regex("\"gl\":\"([A-Z]{2})\"").find(buffer.readUtf8())!!.groupValues[1]
            seenGl += gl
            val code = if (gl in rejected) 400 else 200
            val body = if (code == 200) "{\"ok\":true}" else "{\"error\":{\"status\":\"INVALID_ARGUMENT\"}}"
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(code).message("x")
                .body(body.toResponseBody("application/json".toMediaType())).build()
        }
        return InnerTubeClient(OkHttpClient.Builder().addInterceptor(interceptor).build(), region = region)
    }

    @Test fun rejectedRegionFallsBackToBrazilAndSticks() = runBlocking {
        Locale.setDefault(Locale.Builder().setLanguage("pt").setRegion("PT").build())
        val client = client(rejected = setOf("PT"))
        client.post("browse", buildJsonObject { put("browseId", "FEmusic_home") })
        assertEquals(listOf("PT", "BR"), seenGl)
        client.post("browse", buildJsonObject { put("browseId", "FEmusic_home") })
        assertEquals("BR", seenGl.last())
        assertEquals(3, seenGl.size)
    }

    @Test fun acceptedRegionIsKept() = runBlocking {
        Locale.setDefault(Locale.Builder().setLanguage("pt").setRegion("PT").build())
        val client = client(rejected = setOf("US"))
        client.post("browse", buildJsonObject { put("browseId", "FEmusic_home") })
        assertEquals(listOf("PT"), seenGl)
    }

    @Test fun failureStillSurfacesWhenBrazilIsAlsoRejected() = runBlocking {
        Locale.setDefault(Locale.Builder().setLanguage("pt").setRegion("PT").build())
        val client = client(rejected = setOf("PT", "BR"))
        val failed = runCatching { client.post("browse", buildJsonObject { put("browseId", "x") }) }.isFailure
        assertTrue(failed)
    }

    private suspend fun InnerTubeClient.home() = post("browse", buildJsonObject { put("browseId", "FEmusic_home") })

    @Test fun unsupportedSystemRegionIsNeverSentToTheNetwork() = runBlocking {
        Locale.setDefault(Locale.Builder().setLanguage("pt").setRegion("MM").build())
        client(rejected = setOf("MM")).home()
        assertEquals(listOf("BR"), seenGl)
    }

    @Test fun catalogRegionDrivesGlAndWinsOverSystemCountry() = runBlocking {
        Locale.setDefault(Locale.Builder().setLanguage("pt").setRegion("MM").build())
        client(rejected = emptySet(), region = { "US" }).home()
        assertEquals(listOf("US"), seenGl)
    }

    @Test fun catalogRegionChangeAppliesToTheNextCall() = runBlocking {
        Locale.setDefault(Locale.Builder().setLanguage("pt").setRegion("MM").build())
        var chosen = "US"
        val client = client(rejected = emptySet(), region = { chosen })
        client.home()
        chosen = "DE"
        client.home()
        chosen = ""
        client.home()
        assertEquals(listOf("US", "DE", "BR"), seenGl)
    }

    @Test fun rejectedCatalogRegionFallsBackOnlyWhileThatRegionStaysSelected() = runBlocking {
        Locale.setDefault(Locale.Builder().setLanguage("pt").setRegion("MM").build())
        var chosen = "PT"
        val client = client(rejected = setOf("PT"), region = { chosen })
        client.home()
        client.home()
        assertEquals(listOf("PT", "BR", "BR"), seenGl)
        chosen = "US"
        client.home()
        assertEquals("US", seenGl.last())
    }
}
