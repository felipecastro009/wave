package com.wave.music

import java.io.IOException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A user-supplied addon address is the escape hatch from the shared community instance, so the
 * rules that decide "is this usable" have to be pinned: what canonical form means, what is refused
 * before any request is made, and how each probe outcome is classified.
 */
class QobuzAddonSetupTest {
    private class FakeHttp(private val handler: (String) -> QobuzHttpResponse) : QobuzAddonHttp {
        val calls = mutableListOf<String>()
        override suspend fun get(url: String): QobuzHttpResponse {
            calls += url
            return handler(url)
        }
    }

    private val manifestBody = """
        {
          "id": "echo-lossless",
          "name": "Echo Music",
          "resources": ["search", "stream"],
          "settings": [
            {"key": "quality", "default": "hi-res-24", "options": [
              {"value": "hi-res-24", "label": "Hi-Res 24-bit"},
              {"value": "lossless", "label": "Lossless"}
            ]}
          ]
        }
    """.trimIndent()

    private fun probe(handler: (String) -> QobuzHttpResponse): Pair<QobuzAddonProbe, FakeHttp> {
        val http = FakeHttp(handler)
        return QobuzAddonProbe(http) to http
    }

    // ---- normalization -------------------------------------------------------------------

    @Test fun bareHostGainsHttpsAndLosesTheTrailingSlash() {
        assertEquals("https://qbz-api.fly.dev", normalizeQobuzAddonUrl("qbz-api.fly.dev"))
        assertEquals("https://qbz-api.fly.dev", normalizeQobuzAddonUrl("  https://qbz-api.fly.dev/  "))
        assertEquals("https://qbz-api.fly.dev", normalizeQobuzAddonUrl("HTTPS://QBZ-API.FLY.DEV"))
    }

    @Test fun manifestSuffixAndQueryAreStripped() {
        assertEquals("https://addon.test/lossless", normalizeQobuzAddonUrl("https://addon.test/lossless/manifest.json"))
        assertEquals("https://addon.test", normalizeQobuzAddonUrl("https://addon.test/manifest.json"))
        assertEquals("https://addon.test", normalizeQobuzAddonUrl("https://addon.test?key=1#frag"))
    }

    @Test fun pathPrefixAndPortSurviveNormalization() {
        assertEquals("https://addon.test/s/s3cr3t", normalizeQobuzAddonUrl("addon.test/s/s3cr3t/"))
        assertEquals("https://addon.test:8443", normalizeQobuzAddonUrl("addon.test:8443"))
    }

    @Test fun theCommunityDefaultNormalizesToItself() {
        // The settings store compares a stored address against this value to decide "override or not".
        assertEquals(DEFAULT_QOBUZ_ADDON_URL, normalizeQobuzAddonUrl(DEFAULT_QOBUZ_ADDON_URL))
        assertEquals(DEFAULT_QOBUZ_ADDON_URL, COMMUNITY_QOBUZ_ADDON_URL)
    }

    @Test fun secretsThatAreNotHttpsAreRefused() {
        assertNull(normalizeQobuzAddonUrl("http://addon.test"))
        assertNull(normalizeQobuzAddonUrl("ftp://addon.test"))
        assertNull(normalizeQobuzAddonUrl("javascript:alert(1)"))
        assertNull(normalizeQobuzAddonUrl("mailto:someone@addon.test"))
        assertNull(normalizeQobuzAddonUrl("https://"))
    }

    @Test fun blankAndOversizedInputIsRefused() {
        assertNull(normalizeQobuzAddonUrl(null))
        assertNull(normalizeQobuzAddonUrl(""))
        assertNull(normalizeQobuzAddonUrl("   "))
        assertNull(normalizeQobuzAddonUrl("https://addon.test/" + "a".repeat(MAX_QOBUZ_ADDON_URL_CHARS)))
    }

    // ---- probe ---------------------------------------------------------------------------

    @Test fun aRealManifestIsAcceptedWithItsQualityOptions() {
        val (probe, http) = probe { QobuzHttpResponse(200, manifestBody) }
        val result = runBlocking { probe.probe("echo.test") }
        assertEquals(QobuzAddonProbeResult.Ok("Echo Music"), result)
        assertEquals(listOf("https://echo.test/manifest.json"), http.calls)
    }

    @Test fun anInsecureAddressMakesNoRequestAtAll() {
        val (probe, http) = probe { QobuzHttpResponse(200, manifestBody) }
        assertEquals(QobuzAddonProbeResult.InsecureUrl, runBlocking { probe.probe("http://echo.test") })
        assertEquals(QobuzAddonProbeResult.InsecureUrl, runBlocking { probe.probe("ftp://echo.test") })
        assertTrue(http.calls.isEmpty())
    }

    @Test fun jsonThatIsNotAnAddonManifestIsRejected() {
        val (notJson, _) = probe { QobuzHttpResponse(200, "{\"tracks\":[]}") }
        assertTrue(runBlocking { notJson.probe("echo.test") } is QobuzAddonProbeResult.NotAnAddon)

        // An empty object parses into a manifest with every field defaulted; it still proves nothing.
        val (emptyObject, _) = probe { QobuzHttpResponse(200, "{}") }
        assertTrue(runBlocking { emptyObject.probe("echo.test") } is QobuzAddonProbeResult.NotAnAddon)

        val (emptyBody, _) = probe { QobuzHttpResponse(200, "") }
        assertTrue(runBlocking { emptyBody.probe("echo.test") } is QobuzAddonProbeResult.NotAnAddon)

        val (html, _) = probe { QobuzHttpResponse(200, "<html>nope</html>") }
        assertTrue(runBlocking { html.probe("echo.test") } is QobuzAddonProbeResult.NotAnAddon)
    }

    @Test fun aManifestWithOnlyAnIdStillCounts() {
        val (probe, _) = probe { QobuzHttpResponse(200, "{\"id\":\"bare-addon\",\"name\":\"\"}") }
        assertEquals(
            QobuzAddonProbeResult.Ok("bare-addon"),
            runBlocking { probe.probe("echo.test") }
        )
    }

    @Test fun rateLimitingIsFlowControlNotABrokenAddon() {
        val (probe, _) = probe { QobuzHttpResponse(429, "", retryAfterHeader = "12") }
        assertEquals(
            QobuzAddonProbeResult.RateLimited(12_000L),
            runBlocking { probe.probe("echo.test") }
        )
    }

    @Test fun aRateLimitWithoutHeaderUsesTheDefaultWindow() {
        val (probe, _) = probe { QobuzHttpResponse(429, "") }
        assertEquals(
            QobuzAddonProbeResult.RateLimited(ADDON_DEFAULT_RETRY_AFTER_MS),
            runBlocking { probe.probe("echo.test") }
        )
    }

    @Test fun serverFaultsAndNetworkFaultsAreUnreachable() {
        val (serverError, _) = probe { QobuzHttpResponse(503, "down") }
        assertTrue(runBlocking { serverError.probe("echo.test") } is QobuzAddonProbeResult.Unreachable)

        val (networkError, _) = probe { throw IOException("timeout") }
        assertTrue(runBlocking { networkError.probe("echo.test") } is QobuzAddonProbeResult.Unreachable)
    }

    @Test fun aClientErrorMeansTheAddressIsNotAnAddon() {
        val (probe, _) = probe { QobuzHttpResponse(404, "") }
        assertTrue(runBlocking { probe.probe("echo.test") } is QobuzAddonProbeResult.NotAnAddon)
    }

    @Test fun anEmptyAddressIsInvalidBeforeAnyRequest() {
        val (probe, http) = probe { QobuzHttpResponse(200, manifestBody) }
        assertTrue(runBlocking { probe.probe("   ") } is QobuzAddonProbeResult.InvalidUrl)
        assertTrue(http.calls.isEmpty())
    }
}
