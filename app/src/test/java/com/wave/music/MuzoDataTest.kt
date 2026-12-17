package com.wave.music

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MuzoDataTest {
    private class FakeTransport(private val handler: suspend (String, Map<String, String>) -> MuzoHttpResponse) : MuzoTransport {
        val requests = mutableListOf<Pair<String, Map<String, String>>>()
        override suspend fun get(url: String, headers: Map<String, String>): MuzoHttpResponse {
            requests += url to headers
            return handler(url, headers)
        }
    }

    private class MemoryCredentialStore(
        var value: String? = null,
        var consent: Boolean = false,
        var promotion: Boolean = false
    ) : MuzoCredentialStore {
        var writes = 0
        override suspend fun read(): String? = value
        override suspend fun readCreditConsent(key: String): Boolean = value == key && consent
        override suspend fun readLosslessPromotionConsent(key: String): Boolean =
            value == key && consent && promotion
        override suspend fun write(
            key: String,
            creditConsent: Boolean,
            losslessPromotionConsent: Boolean
        ): Boolean {
            writes++; value = key; consent = creditConsent
            promotion = creditConsent && losslessPromotionConsent
            return true
        }
        override suspend fun clear() { value = null; consent = false; promotion = false }
    }

    private val key = "test-api-key-123456"
    private val usageBody = """{"status":"ok","usageToday":12,"dailyLimit":100,"remainingToday":88}"""
    private val streamBody = """{"id":"dQw4w9WgXcQ","format":"flac","url":"https://cdn-a.example.test/muzo/cdn/flac/lossless/dQw4w9WgXcQ","urls":["https://cdn-a.example.test/muzo/cdn/flac/lossless/dQw4w9WgXcQ","https://cdn-b.example.test/muzo/cdn/flac/lossless/dQw4w9WgXcQ","https://cdn-c.example.test/muzo/cdn/flac/lossless/dQw4w9WgXcQ"],"cdnInstances":["https://cdn-a.example.test","https://cdn-b.example.test","https://cdn-c.example.test"],"quality":"lossless_24bit"}"""

    @After fun clearAuth() = MuzoStreamAuth.clear()

    @Test fun usageUsesApiKeyHeaderAndParsesRealFields() = runBlocking {
        val transport = FakeTransport { _, _ -> MuzoHttpResponse(200, usageBody) }
        val client = MuzoClient(transport = transport)
        val result = client.fetchUsage(key)
        assertTrue(result is MuzoResult.Success)
        val usage = (result as MuzoResult.Success).value
        assertEquals(12, usage.usedToday)
        assertEquals(100, usage.dailyLimit)
        assertEquals(88, usage.remainingToday)
        val (url, headers) = transport.requests.single()
        assertTrue(url.endsWith("/api/v1/user/usage"))
        assertEquals(key, headers["X-API-Key"])
        assertFalse(headers.containsKey("Authorization"))
        assertFalse(url.contains(key))
    }

    @Test fun streamSelectsLosslessAndParsesAllowedCdnHosts() = runBlocking {
        MuzoStreamAuth.setKey(key)
        val transport = FakeTransport { _, _ -> MuzoHttpResponse(200, streamBody) }
        val client = MuzoClient(transport = transport)
        val result = client.resolveStream("dQw4w9WgXcQ", preferLossless = true, allowFallback = true)
        assertTrue(result is MuzoResult.Success)
        val selection = (result as MuzoResult.Success).value
        assertEquals(AudioFileFormat.FLAC, selection.format)
        assertEquals("audio/flac", selection.mimeType)
        assertEquals(listOf("cdn-a.example.test", "cdn-b.example.test", "cdn-c.example.test"), selection.allowedHosts.sorted())
        assertTrue(selection.url.startsWith("https://cdn-a.example.test/"))
        val headers = transport.requests.single().second
        assertEquals("Bearer $key", headers["Authorization"])
        MuzoStreamAuth.rememberHosts(selection.allowedHosts)
        assertTrue(MuzoStreamAuth.isAllowedHost("cdn-a.example.test", "https"))
        assertFalse(MuzoStreamAuth.isAllowedHost("cdn-other.example.test", "https"))
        assertFalse(MuzoStreamAuth.isAllowedHost("cdn-a.example.test", "http"))
    }

    @Test fun losslessWithoutFallbackRejectsLossyOnlyResponse() = runBlocking {
        MuzoStreamAuth.setKey(key)
        val body = """{"m4aUrl":"https://cdn-a.example.test/muzo/cdn/m4a/stream/dQw4w9WgXcQ","cdnInstances":["https://cdn-a.example.test"]}"""
        val client = MuzoClient(transport = FakeTransport { _, _ -> MuzoHttpResponse(200, body) })
        val noFallback = client.resolveStream("dQw4w9WgXcQ", preferLossless = true, allowFallback = false)
        assertEquals(MuzoResult.Failure(MuzoFailureReason.Unavailable), noFallback)
        val fallback = client.resolveStream("dQw4w9WgXcQ", preferLossless = true, allowFallback = true)
        assertEquals(AudioFileFormat.AAC, (fallback as MuzoResult.Success).value.format)
    }

    @Test fun rateLimitPreservesRetryAfterAndInvalidKeyDoesNotLeakBody() = runBlocking {
        val rate = MuzoClient(transport = FakeTransport { _, _ -> MuzoHttpResponse(429, "secret-ish-body", retryAfterMs = 42_000) })
        assertEquals(MuzoResult.Failure(MuzoFailureReason.RateLimited, 42_000), rate.fetchUsage(key))
        val invalid = MuzoClient(transport = FakeTransport { _, _ -> MuzoHttpResponse(401, key) })
        val result = invalid.fetchUsage(key)
        assertEquals(MuzoFailureReason.InvalidKey, (result as MuzoResult.Failure).reason)
        assertFalse(result.toString().contains(key))
    }

    @Test fun managerStartsWithoutNetworkAndOnlyPersistsValidatedKey() = runBlocking {
        val store = MemoryCredentialStore()
        val transport = FakeTransport { _, _ -> MuzoHttpResponse(200, usageBody) }
        val manager = MuzoDataManager(store, MuzoClient(transport = transport))
        manager.initialize()
        assertEquals(0, transport.requests.size)
        assertFalse(manager.state.value.configured)

        val failure = manager.validateAndSave("bad key with spaces")
        assertTrue(failure is MuzoResult.Failure)
        assertNull(store.value)
        assertEquals(0, transport.requests.size)

        val ok = manager.validateAndSave(key)
        assertTrue(ok is MuzoResult.Success)
        assertEquals(key, store.value)
        assertTrue(manager.state.value.connected)
        assertFalse(manager.state.value.creditConsent)
        assertEquals(100, manager.state.value.usage?.dailyLimit)
        manager.disconnect()
        assertNull(store.value)
        assertFalse(manager.state.value.configured)
        assertNull(MuzoStreamAuth.currentKey())
    }

    @Test fun paidLookupRotatesAlternateCdnUrlsWithoutRepeatingCreditCall() = runBlocking {
        val store = MemoryCredentialStore(key)
        val transport = FakeTransport { _, _ -> MuzoHttpResponse(200, streamBody) }
        var now = 1_000_000L
        val manager = MuzoDataManager(store, MuzoClient(transport = transport), now = { now })
        manager.initialize()
        assertEquals(0, transport.requests.size)
        assertFalse(manager.state.value.creditConsent)
        assertTrue(manager.setCreditConsent(true))
        assertTrue(manager.state.value.creditConsent)

        val first = manager.resolveStream("ytm:dQw4w9WgXcQ", true, true, null, allowNetwork = true) as MuzoResult.Success
        assertEquals(1, transport.requests.size)
        val second = manager.resolveStream("ytm:dQw4w9WgXcQ", true, true, first.value.url, allowNetwork = false) as MuzoResult.Success
        assertEquals(1, transport.requests.size)
        assertTrue(second.value.url != first.value.url)
        val third = manager.resolveStream("ytm:dQw4w9WgXcQ", true, true, second.value.url, allowNetwork = false) as MuzoResult.Success
        assertEquals(1, transport.requests.size)
        assertTrue(third.value.url != first.value.url && third.value.url != second.value.url)
        val exhausted = manager.resolveStream("ytm:dQw4w9WgXcQ", true, true, third.value.url, allowNetwork = false)
        assertEquals(MuzoResult.Failure(MuzoFailureReason.Unavailable), exhausted)
        assertEquals(1, transport.requests.size)

        now += 31 * 60_000L
        manager.resolveStream("ytm:dQw4w9WgXcQ", true, true, null, allowNetwork = true)
        assertEquals(2, transport.requests.size)
    }

    @Test fun consentIsOffByDefaultAndIsNotImpliedByKeyOrRefresh() = runBlocking {
        val store = MemoryCredentialStore()
        val transport = FakeTransport { url, _ ->
            if (url.contains("/api/v1/stream")) MuzoHttpResponse(200, streamBody) else MuzoHttpResponse(200, usageBody)
        }
        val manager = MuzoDataManager(store, MuzoClient(transport = transport))
        manager.initialize()
        assertTrue(manager.validateAndSave(key) is MuzoResult.Success)
        assertFalse(manager.state.value.creditConsent)
        assertEquals(1, transport.requests.size)
        val blocked = manager.resolveStream("ytm:dQw4w9WgXcQ", true, true, null, allowNetwork = true)
        assertEquals(MuzoResult.Failure(MuzoFailureReason.ConsentRequired), blocked)
        assertEquals(1, transport.requests.size)
        assertTrue(manager.setCreditConsent(true))
        assertEquals(1, transport.requests.size) // no request while toggling consent
        val allowed = manager.resolveStream("ytm:dQw4w9WgXcQ", true, true, null, allowNetwork = true)
        assertTrue(allowed is MuzoResult.Success)
        assertEquals(2, transport.requests.size)
    }

    @Test fun legacyStoredKeyMigratesWithSpendingBlocked() = runBlocking {
        val store = MemoryCredentialStore(key, consent = false)
        val transport = FakeTransport { _, _ -> MuzoHttpResponse(200, streamBody) }
        val manager = MuzoDataManager(store, MuzoClient(transport = transport))
        manager.initialize()
        assertTrue(manager.isConfigured())
        assertTrue(manager.isConnected())
        assertFalse(manager.isCreditConsentGranted())
        assertEquals(
            MuzoResult.Failure(MuzoFailureReason.ConsentRequired),
            manager.resolveStream("ytm:dQw4w9WgXcQ", true, true, null, allowNetwork = true)
        )
        assertEquals(0, transport.requests.size)
    }

    @Test fun replacingTheKeyRevokesConsentAndPersistsBlockedState() = runBlocking {
        val store = MemoryCredentialStore(key, consent = true, promotion = true)
        val transport = FakeTransport { url, _ ->
            if (url.contains("/api/v1/stream")) MuzoHttpResponse(200, streamBody) else MuzoHttpResponse(200, usageBody)
        }
        val manager = MuzoDataManager(store, MuzoClient(transport = transport))
        manager.initialize()
        assertTrue(manager.isCreditConsentGranted())
        val replacement = "replacement-api-key-456789"
        assertTrue(manager.validateAndSave(replacement) is MuzoResult.Success)
        assertEquals(replacement, store.value)
        assertFalse(manager.state.value.creditConsent)
        assertFalse(manager.state.value.losslessPromotionConsent)
        assertFalse(store.consent)
        assertFalse(store.promotion)
        assertTrue(manager.isConfigured())
        assertEquals(
            MuzoResult.Failure(MuzoFailureReason.ConsentRequired),
            manager.resolveStream("ytm:dQw4w9WgXcQ", true, true, null, allowNetwork = true)
        )
        assertEquals(1, transport.requests.size) // only the usage validation request
    }

    @Test fun revokingConsentBlocksCachedSelectionWithoutAnotherApiCall() = runBlocking {
        val store = MemoryCredentialStore(key, consent = true)
        val transport = FakeTransport { _, _ -> MuzoHttpResponse(200, streamBody) }
        val manager = MuzoDataManager(store, MuzoClient(transport = transport))
        manager.initialize()
        assertTrue(manager.resolveStream("ytm:dQw4w9WgXcQ", true, true, null, allowNetwork = true) is MuzoResult.Success)
        assertEquals(1, transport.requests.size)
        assertTrue(manager.setCreditConsent(false))
        assertEquals(
            MuzoResult.Failure(MuzoFailureReason.ConsentRequired),
            manager.resolveStream("ytm:dQw4w9WgXcQ", true, true, null, allowNetwork = true)
        )
        assertEquals(1, transport.requests.size)
        assertTrue(manager.setCreditConsent(true))
        assertTrue(manager.resolveStream("ytm:dQw4w9WgXcQ", true, true, null, allowNetwork = true) is MuzoResult.Success)
        assertEquals(1, transport.requests.size)
    }

    @Test fun staleInFlightResponseAfterRevocationIsDiscarded() = runBlocking {
        val store = MemoryCredentialStore(key, consent = true)
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val transport = FakeTransport { _, _ ->
            started.complete(Unit)
            release.await()
            MuzoHttpResponse(200, streamBody)
        }
        val manager = MuzoDataManager(store, MuzoClient(transport = transport))
        manager.initialize()
        val job = async(Dispatchers.Default) {
            manager.resolveStream("ytm:dQw4w9WgXcQ", true, true, null, allowNetwork = true)
        }
        started.await()
        assertTrue(manager.setCreditConsent(false))
        release.complete(Unit)
        assertEquals(MuzoResult.Failure(MuzoFailureReason.ConsentRequired), job.await())
        assertTrue(manager.setCreditConsent(true))
        val after = manager.resolveStream("ytm:dQw4w9WgXcQ", true, true, null, allowNetwork = true)
        assertTrue(after is MuzoResult.Success)
        assertEquals(2, transport.requests.size)
    }

    @Test fun streamCacheReusesOnePaidResponseAcrossQualityPreferencePasses() = runBlocking {
        val store = MemoryCredentialStore(key, consent = true)
        val both = """{"id":"dQw4w9WgXcQ","losslessUrl":"https://cdn-a.example.test/muzo/cdn/flac/lossless/dQw4w9WgXcQ","m4aUrl":"https://cdn-a.example.test/muzo/cdn/m4a/stream/dQw4w9WgXcQ","cdnInstances":["https://cdn-a.example.test"]}"""
        val transport = FakeTransport { _, _ -> MuzoHttpResponse(200, both) }
        val manager = MuzoDataManager(store, MuzoClient(transport = transport))
        manager.initialize()
        val lossless = manager.resolveStream("ytm:dQw4w9WgXcQ", true, true, null, allowNetwork = true) as MuzoResult.Success
        assertEquals(AudioFileFormat.FLAC, lossless.value.format)
        val compressed = manager.resolveStream("ytm:dQw4w9WgXcQ", false, true, null, allowNetwork = true) as MuzoResult.Success
        assertEquals(AudioFileFormat.AAC, compressed.value.format)
        assertEquals(1, transport.requests.size)
        assertTrue(manager.resolveStream("ytm:dQw4w9WgXcQ", true, true, null, allowNetwork = true) is MuzoResult.Success)
        assertTrue(manager.resolveStream("ytm:dQw4w9WgXcQ", false, true, null, allowNetwork = true) is MuzoResult.Success)
        assertEquals(1, transport.requests.size)
    }

    @Test fun recoveryAndPrefetchCannotCreatePaidNetworkCall() = runBlocking {
        val store = MemoryCredentialStore(key, consent = true)
        val transport = FakeTransport { _, _ -> MuzoHttpResponse(200, streamBody) }
        val manager = MuzoDataManager(store, MuzoClient(transport = transport))
        manager.initialize()
        assertEquals(
            MuzoResult.Failure(MuzoFailureReason.Unavailable),
            manager.resolveStream("ytm:dQw4w9WgXcQ", true, true, null, allowNetwork = false)
        )
        assertEquals(0, transport.requests.size)
        val success = manager.resolveStream("ytm:dQw4w9WgXcQ", true, true, null, allowNetwork = true)
        assertTrue(success is MuzoResult.Success)
        assertEquals(1, transport.requests.size)
        val rotated = manager.resolveStream("ytm:dQw4w9WgXcQ", true, true, (success as MuzoResult.Success).value.url, allowNetwork = false)
        assertTrue(rotated is MuzoResult.Success)
        assertEquals(1, transport.requests.size)
    }

    @Test fun timeoutIsClassifiedAsNetworkAndDoesNotRetryPaidRequest() = runBlocking {
        val store = MemoryCredentialStore(key, consent = true)
        val transport = FakeTransport { _, _ -> MuzoHttpResponse(0, "", error = java.io.IOException("timeout")) }
        val manager = MuzoDataManager(store, MuzoClient(transport = transport))
        manager.initialize()
        assertEquals(
            MuzoResult.Failure(MuzoFailureReason.Network),
            manager.resolveStream("ytm:dQw4w9WgXcQ", true, true, null, allowNetwork = true)
        )
        assertEquals(1, transport.requests.size)
    }

    @Test fun muzoSourceRequiresConsentAndNeverUsesPaidCallForPrefetchOrRecovery() = runBlocking {
        val store = MemoryCredentialStore(key, consent = true)
        val both = """{"id":"dQw4w9WgXcQ","losslessUrl":"https://cdn-a.example.test/muzo/cdn/flac/lossless/dQw4w9WgXcQ","m4aUrl":"https://cdn-a.example.test/muzo/cdn/m4a/stream/dQw4w9WgXcQ","cdnInstances":["https://cdn-a.example.test"]}"""
        val transport = FakeTransport { _, _ -> MuzoHttpResponse(200, both) }
        val manager = MuzoDataManager(store, MuzoClient(transport = transport))
        manager.initialize()
        val source = MuzoDataAudioSource(manager)
        val track = Track(
            id = "ytm:dQw4w9WgXcQ",
            title = "Test",
            record = Record("r", "Album", "Artist", "Pop", ArtKey.Night),
            seconds = 180,
            artists = listOf("Artist")
        )
        fun request(quality: PlaybackQualityPreference, wifi: Boolean, paidNetwork: Boolean) = AudioSourceRequest(
            track = track,
            qualityPreference = quality,
            youtubeQuality = AudioQuality.High,
            allowNetwork = true,
            onWifi = wifi,
            allowFallback = true,
            losslessOnlyOnWifi = true,
            allowPaidNetworkCall = paidNetwork
        )
        assertNull(source.resolve(request(PlaybackQualityPreference.High, true, paidNetwork = false)))
        assertEquals(0, transport.requests.size)
        val mobile = source.resolve(request(PlaybackQualityPreference.High, wifi = false, paidNetwork = true))
        assertEquals(AudioFileFormat.AAC, mobile?.format)
        assertEquals(1, transport.requests.size)
        val wifi = source.resolve(request(PlaybackQualityPreference.High, wifi = true, paidNetwork = true))
        assertEquals(AudioFileFormat.FLAC, wifi?.format)
        assertEquals(1, transport.requests.size)
        manager.setCreditConsent(false)
        assertNull(source.resolve(request(PlaybackQualityPreference.High, wifi = true, paidNetwork = true)))
        assertEquals(1, transport.requests.size)
    }
    private class CountingYoutube : AudioSource {
        override val id = AudioSourceId.YouTubeMusic
        override val requiresNetwork = true
        override val capabilities = AudioSourceCapabilities(
            streaming = true,
            downloadAllowed = true,
            formats = setOf(AudioFileFormat.OPUS),
            supportsLossless = false
        )
        var calls = 0
        override suspend fun resolve(request: AudioSourceRequest): ResolvedAudioSource? {
            calls++
            return ResolvedAudioSource(
                trackId = request.track.id,
                uri = "https://example.test/opus",
                provider = AudioSourceId.YouTubeMusic,
                format = AudioFileFormat.OPUS,
                codec = "OPUS",
                isLocal = false
            )
        }
    }

    private fun losslessContext(
        allowPaidSources: Boolean = true,
        allowPaidNetworkCalls: Boolean = allowPaidSources
    ) = AudioSourceResolveContext(
        settings = AudioSourceSettings(
            order = listOf(AudioSourceId.YouTubeMusic, AudioSourceId.MuzoData),
            enabled = setOf(AudioSourceId.YouTubeMusic, AudioSourceId.MuzoData),
            quality = PlaybackQualityPreference.Lossless,
            allowFallback = true,
            losslessOnlyOnWifi = true
        ),
        offlineOnly = false,
        onWifi = true,
        youtubeQuality = AudioQuality.High,
        cacheScope = "account|BR|pt-BR|muzo:1111",
        allowPaidSources = allowPaidSources,
        allowPaidNetworkCalls = allowPaidNetworkCalls,
        allowPaidCredits = true,
        allowPaidLosslessPromotion = true
    )

    @Test fun losslessPromotionConsentIsSeparateAndLegacyConsentDoesNotCoverIt() = runBlocking {
        val store = MemoryCredentialStore(key, consent = true, promotion = false)
        val both = """{"id":"dQw4w9WgXcQ","losslessUrl":"https://cdn-a.example.test/muzo/cdn/flac/lossless/dQw4w9WgXcQ","m4aUrl":"https://cdn-a.example.test/muzo/cdn/m4a/stream/dQw4w9WgXcQ","cdnInstances":["https://cdn-a.example.test"]}"""
        val transport = FakeTransport { _, _ -> MuzoHttpResponse(200, both) }
        val manager = MuzoDataManager(store, MuzoClient(transport = transport))
        manager.initialize()
        assertTrue(manager.isCreditConsentGranted())
        assertFalse(manager.isLosslessPromotionConsentGranted())
        assertEquals(
            MuzoResult.Failure(MuzoFailureReason.ConsentRequired),
            manager.resolveStream(
                "ytm:dQw4w9WgXcQ", true, true, null,
                allowNetwork = true, requireLosslessPromotionConsent = true
            )
        )
        assertEquals(0, transport.requests.size)

        assertTrue(manager.setLosslessPromotionConsent(true))
        assertTrue(manager.isLosslessPromotionConsentGranted())
        val saved = MuzoDataManager(store, MuzoClient(transport = transport))
        saved.initialize()
        assertTrue(saved.isLosslessPromotionConsentGranted())
        val first = manager.resolveStream(
            "ytm:dQw4w9WgXcQ", true, true, null,
            allowNetwork = true, requireLosslessPromotionConsent = true
        )
        assertTrue(first is MuzoResult.Success)
        assertEquals(1, transport.requests.size)

        // Revoking the general permission invalidates the contextual promotion permission.
        assertTrue(manager.setCreditConsent(false))
        assertFalse(manager.isLosslessPromotionConsentGranted())
        assertTrue(manager.setCreditConsent(true))
        assertFalse(manager.isLosslessPromotionConsentGranted())
        assertEquals(
            MuzoResult.Failure(MuzoFailureReason.ConsentRequired),
            manager.resolveStream(
                "ytm:dQw4w9WgXcQ", true, true, null,
                allowNetwork = true, requireLosslessPromotionConsent = true
            )
        )
        assertEquals(1, transport.requests.size)
    }

    @Test fun promotionConsentRevokedMidFlightIsDiscardedBeforeCaching() = runBlocking {
        val store = MemoryCredentialStore(key, consent = true, promotion = true)
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val transport = FakeTransport { url, _ ->
            if (url.contains("/api/v1/stream")) {
                started.complete(Unit)
                release.await()
                MuzoHttpResponse(200, streamBody)
            } else {
                MuzoHttpResponse(200, usageBody)
            }
        }
        val manager = MuzoDataManager(store, MuzoClient(transport = transport))
        manager.initialize()
        val job = async(Dispatchers.Default) {
            manager.resolveStream(
                "ytm:dQw4w9WgXcQ", true, true, null,
                allowNetwork = true, requireLosslessPromotionConsent = true
            )
        }
        started.await()
        assertTrue(manager.setLosslessPromotionConsent(false))
        release.complete(Unit)
        assertEquals(MuzoResult.Failure(MuzoFailureReason.ConsentRequired), job.await())
        assertEquals(1, transport.requests.size)
    }

    @Test fun concurrentPaidVariantsShareOneHttpRequest() = runBlocking {
        val store = MemoryCredentialStore(key, consent = true, promotion = true)
        val both = """{"id":"dQw4w9WgXcQ","losslessUrl":"https://cdn-a.example.test/muzo/cdn/flac/lossless/dQw4w9WgXcQ","m4aUrl":"https://cdn-a.example.test/muzo/cdn/m4a/stream/dQw4w9WgXcQ","cdnInstances":["https://cdn-a.example.test"]}"""
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val transport = FakeTransport { _, _ ->
            started.complete(Unit)
            release.await()
            MuzoHttpResponse(200, both)
        }
        val manager = MuzoDataManager(store, MuzoClient(transport = transport))
        manager.initialize()
        val first = async(Dispatchers.Default) {
            manager.resolveStream(
                "ytm:dQw4w9WgXcQ", true, true, null,
                allowNetwork = true, requireLosslessPromotionConsent = true
            )
        }
        started.await()
        val second = async(Dispatchers.Default) {
            manager.resolveStream(
                "ytm:dQw4w9WgXcQ", false, true, null,
                allowNetwork = true, requireLosslessPromotionConsent = true
            )
        }
        yield()
        release.complete(Unit)
        assertTrue(first.await() is MuzoResult.Success)
        assertTrue(second.await() is MuzoResult.Success)
        assertEquals(1, transport.requests.size)
    }

    @Test fun serverFailureIsClassifiedAsTechnicalAndNotAsMissingFlac() = runBlocking {
        val store = MemoryCredentialStore(key, consent = true, promotion = true)
        val transport = FakeTransport { _, _ -> MuzoHttpResponse(503, "unavailable") }
        val manager = MuzoDataManager(store, MuzoClient(transport = transport))
        manager.initialize()
        assertEquals(
            MuzoResult.Failure(MuzoFailureReason.ServiceUnavailable),
            manager.resolveStream(
                "ytm:dQw4w9WgXcQ", true, true, null,
                allowNetwork = true, requireLosslessPromotionConsent = true
            )
        )
        assertEquals(1, transport.requests.size)
    }

    @Test fun effectiveHttpClientIsChargedOnceAcrossPrefetchAndActiveLossless() = runBlocking {
        val store = MemoryCredentialStore(key, consent = true, promotion = true)
        val both = """{"id":"dQw4w9WgXcQ","losslessUrl":"https://cdn-a.example.test/muzo/cdn/flac/lossless/dQw4w9WgXcQ","m4aUrl":"https://cdn-a.example.test/muzo/cdn/m4a/stream/dQw4w9WgXcQ","cdnInstances":["https://cdn-a.example.test"]}"""
        var streamRequests = 0
        val transport = FakeTransport { url, _ ->
            if (url.contains("/api/v1/stream")) {
                streamRequests++
                MuzoHttpResponse(200, both)
            } else {
                MuzoHttpResponse(200, usageBody)
            }
        }
        val manager = MuzoDataManager(store, MuzoClient(transport = transport))
        manager.initialize()
        assertTrue(manager.setCreditConsent(true))
        assertTrue(manager.setLosslessPromotionConsent(true))
        val youtube = CountingYoutube()
        val resolver = AudioSourceResolver(
            AudioSourceRegistry(listOf(youtube, MuzoDataAudioSource(manager)))
        )
        val track = Track(
            id = "ytm:dQw4w9WgXcQ",
            title = "Test",
            record = Record("r", "Album", "Artist", "Pop", ArtKey.Night),
            seconds = 180,
            artists = listOf("Artist")
        )
        val prefetched = resolver.resolve(track, losslessContext(allowPaidSources = false))
        assertEquals(AudioSourceId.YouTubeMusic, prefetched?.provider)
        assertEquals(0, streamRequests)
        assertEquals(1, youtube.calls)

        val active = resolver.resolve(track, losslessContext(), prefetched = prefetched)
        assertEquals(AudioSourceId.MuzoData, active?.provider)
        assertEquals(AudioFileFormat.FLAC, active?.format)
        assertEquals(1, streamRequests)
        assertEquals(1, youtube.calls)

        val cached = resolver.resolve(track, losslessContext())
        assertEquals(AudioSourceId.MuzoData, cached?.provider)
        assertEquals(1, streamRequests)
    }

    @Test fun effectiveHttpTimeoutDoesNotRetryPaidAndFallsBackToYoutube() = runBlocking {
        val store = MemoryCredentialStore(key, consent = true, promotion = true)
        var streamRequests = 0
        val transport = FakeTransport { url, _ ->
            if (url.contains("/api/v1/stream")) {
                streamRequests++
                MuzoHttpResponse(0, "", error = java.io.IOException("timeout"))
            } else {
                MuzoHttpResponse(200, usageBody)
            }
        }
        val manager = MuzoDataManager(store, MuzoClient(transport = transport))
        manager.initialize()
        val youtube = CountingYoutube()
        val resolver = AudioSourceResolver(
            AudioSourceRegistry(listOf(youtube, MuzoDataAudioSource(manager)))
        )
        val track = Track(
            id = "ytm:dQw4w9WgXcQ",
            title = "Test",
            record = Record("r", "Album", "Artist", "Pop", ArtKey.Night),
            seconds = 180,
            artists = listOf("Artist")
        )
        val context = losslessContext().copy(
            settings = losslessContext().settings.copy(enabled = setOf(AudioSourceId.YouTubeMusic, AudioSourceId.MuzoData))
        )
        val first = resolver.resolve(track, context)
        assertEquals(AudioSourceId.YouTubeMusic, first?.provider)
        assertEquals(AudioResolutionReason.ProviderError, first?.fallbackReason)
        assertEquals(1, streamRequests)
        val second = resolver.resolve(track, context)
        assertEquals(AudioSourceId.YouTubeMusic, second?.provider)
        assertEquals(1, streamRequests)
    }

    @Test fun disconnectedMuzoMakesNoStreamRequestAndYoutubeWins() = runBlocking {
        val store = MemoryCredentialStore()
        var streamRequests = 0
        val transport = FakeTransport { url, _ ->
            if (url.contains("/api/v1/stream")) {
                streamRequests++
                MuzoHttpResponse(200, streamBody)
            } else {
                MuzoHttpResponse(200, usageBody)
            }
        }
        val manager = MuzoDataManager(store, MuzoClient(transport = transport))
        manager.initialize()
        assertFalse(manager.isConnected())
        val youtube = CountingYoutube()
        val resolver = AudioSourceResolver(
            AudioSourceRegistry(listOf(youtube, MuzoDataAudioSource(manager)))
        )
        val track = Track(
            id = "ytm:dQw4w9WgXcQ",
            title = "Test",
            record = Record("r", "Album", "Artist", "Pop", ArtKey.Night),
            seconds = 180,
            artists = listOf("Artist")
        )
        val resolved = resolver.resolve(track, losslessContext())
        assertEquals(AudioSourceId.YouTubeMusic, resolved?.provider)
        assertEquals(1, youtube.calls)
        assertEquals(0, streamRequests)
        assertEquals(0, transport.requests.size)
    }

    @Test fun httpErrorsAreClassifiedWithoutAutomaticRetry() = runBlocking {
        for ((code, expected) in listOf(
            401 to MuzoFailureReason.InvalidKey,
            402 to MuzoFailureReason.PlanRequired,
            429 to MuzoFailureReason.RateLimited,
            500 to MuzoFailureReason.ServiceUnavailable
        )) {
            val transport = FakeTransport { _, _ -> MuzoHttpResponse(code, "synthetic-error", retryAfterMs = 1_000) }
            val client = MuzoClient(transport = transport)
            val result = client.resolveStream("dQw4w9WgXcQ", true, true)
            assertTrue("HTTP $code -> $result", result is MuzoResult.Failure && result.reason == expected)
            assertEquals(1, transport.requests.size)
        }
    }

    @Test fun recoveryAfterAmbiguousTimeoutCannotCreateAnotherPaidLookup() = runBlocking {
        val store = MemoryCredentialStore(key, consent = true)
        val transport = FakeTransport { _, _ -> MuzoHttpResponse(0, "", error = java.io.IOException("timeout")) }
        val manager = MuzoDataManager(store, MuzoClient(transport = transport))
        manager.initialize()
        assertTrue(manager.resolveStream("ytm:dQw4w9WgXcQ", true, true, null, allowNetwork = true) is MuzoResult.Failure)
        assertEquals(1, transport.requests.size)
        val recovery = manager.resolveStream("ytm:dQw4w9WgXcQ", true, true, null, allowNetwork = false)
        assertTrue(recovery is MuzoResult.Failure)
        assertEquals(1, transport.requests.size)
    }

    @Test fun qaBuildBlocksMuzoTransportBeforeAnyNetworkCall() = runBlocking {
        if (!BuildConfig.QA_BLOCK_MUZO) return@runBlocking
        val before = QaMuzoGuard.blockedCount
        val response = OkHttpMuzoTransport().get("https://data.kouzu.in/api/v1/stream?id=qa", emptyMap())
        assertEquals(0, response.code)
        assertTrue(response.error is java.io.IOException)
        assertEquals(before + 1, QaMuzoGuard.blockedCount)
    }

}
