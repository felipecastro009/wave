package com.wave.music

import kotlinx.coroutines.runBlocking
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.ArrayDeque

class Cache004SponsorBlockTest {
    private data class Spec(val code: Int, val body: String = "", val retryAfter: String? = null)

    private val videoId = "abcdefgh"
    private val segmentsJson = """[{"videoID":"$videoId","segments":[{"category":"sponsor","segment":[1.0,5.0]}]}]"""
    private lateinit var original: OkHttpClient
    private val queue = ArrayDeque<Spec>()
    private var calls = 0

    private val client = OkHttpClient.Builder().addInterceptor { chain ->
        calls++
        val spec = queue.removeFirst()
        Response.Builder()
            .request(chain.request())
            .protocol(Protocol.HTTP_1_1)
            .code(spec.code)
            .message("test")
            .body(spec.body.toResponseBody("application/json".toMediaType()))
            .apply { spec.retryAfter?.let { header("Retry-After", it) } }
            .build()
    }.build()

    @Before fun setUp() {
        original = SponsorBlockClient.http
        SponsorBlockClient.http = client
        SponsorBlockClient.clearCache()
    }

    @After fun tearDown() {
        SponsorBlockClient.clearCache()
        SponsorBlockClient.http = original
    }

    @Test fun retryAfterIsHonouredAndFailuresAreNotCached() = runBlocking {
        queue.add(Spec(429, retryAfter = "2"))
        queue.add(Spec(200, segmentsJson))
        assertTrue(SponsorBlockClient.fetchSegments(videoId, listOf("sponsor"), nowMs = 1_000L).isEmpty())
        assertTrue(SponsorBlockClient.fetchSegments(videoId, listOf("sponsor"), nowMs = 2_000L).isEmpty())
        assertEquals("a retry-after must not issue a second request", 1, calls)
        val loaded = SponsorBlockClient.fetchSegments(videoId, listOf("sponsor"), nowMs = 3_100L)
        assertEquals(1, loaded.size)
        assertEquals(2, calls)
    }

    @Test fun categoriesArePartOfTheKeyAndValidEmptyIsCached() = runBlocking {
        queue.add(Spec(200, "[]"))
        queue.add(Spec(200, segmentsJson))
        assertTrue(SponsorBlockClient.fetchSegments(videoId, listOf("sponsor"), nowMs = 1_000L).isEmpty())
        assertTrue(SponsorBlockClient.fetchSegments(videoId, listOf("sponsor"), nowMs = 2_000L).isEmpty())
        assertEquals(1, calls)
        val withIntro = SponsorBlockClient.fetchSegments(videoId, listOf("sponsor", "intro"), nowMs = 3_000L)
        assertEquals(1, withIntro.size)
        assertEquals(2, calls)
        SponsorBlockClient.fetchSegments(videoId, listOf("intro", "sponsor"), nowMs = 4_000L)
        assertEquals("category order must not create another key", 2, calls)
    }

    @Test fun contractual404UsesAShortNegativeCache() = runBlocking {
        queue.add(Spec(404))
        queue.add(Spec(200, "[]"))
        assertTrue(SponsorBlockClient.fetchSegments(videoId, listOf("sponsor"), nowMs = 1_000L).isEmpty())
        assertTrue(SponsorBlockClient.fetchSegments(videoId, listOf("sponsor"), nowMs = 2_000L).isEmpty())
        assertEquals(1, calls)
        assertTrue(SponsorBlockClient.fetchSegments(videoId, listOf("sponsor"), nowMs = 302_000L).isEmpty())
        assertEquals(2, calls)
    }

    @Test fun retryAfterDateAndSecondsAreParsed() {
        assertEquals(120_000L, SponsorBlockClient.retryAfterMs("120", 0L))
        assertTrue(SponsorBlockClient.retryAfterMs("Wed, 21 Oct 2015 07:28:00 GMT", 0L)!! > 0L)
    }
}
