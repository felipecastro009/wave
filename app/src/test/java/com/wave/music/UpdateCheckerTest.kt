package com.wave.music

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class UpdateCheckerTest {
    @Before
    fun resetCache() {
        UpdateChecker.clearCache()
    }

    @Test
    fun semverComparesPrereleaseNumerically() {
        assertTrue(UpdateChecker.isNewerVersion("1.0.0-beta.11", "1.0.0-beta.2"))
        assertFalse(UpdateChecker.isNewerVersion("1.0.0-beta.2", "1.0.0-beta.11"))
        assertTrue(UpdateChecker.isNewerVersion("v1.0.0-beta.12", "1.0.0-beta.11"))
        assertTrue(UpdateChecker.isNewerVersion("1.0.0-rc.1", "1.0.0-beta.99"))
        assertTrue(UpdateChecker.isNewerVersion("1.0.0-alpha.1", "1.0.0-alpha"))
        assertTrue(UpdateChecker.isNewerVersion("1.0.0-beta", "1.0.0-1"))
    }

    @Test
    fun semverPrefersStableOverPrerelease() {
        assertTrue(UpdateChecker.isNewerVersion("1.0.0", "1.0.0-beta.11"))
        assertFalse(UpdateChecker.isNewerVersion("1.0.0-beta.11", "1.0.0"))
        assertFalse(UpdateChecker.isNewerVersion("1.0.0", "v1.0.0"))
        assertFalse(UpdateChecker.isNewerVersion("1.0", "1.0.0"))
        assertTrue(UpdateChecker.isNewerVersion("1.0.1", "1.0.0"))
        assertTrue(UpdateChecker.isNewerVersion("1.1.0", "1.0.99"))
        assertTrue(UpdateChecker.isNewerVersion("2.0.0", "1.99.99"))
    }

    @Test
    fun semverIgnoresBuildMetadataAndRejectsMalformed() {
        assertFalse(UpdateChecker.isNewerVersion("1.0.0+build.99", "1.0.0+build.1"))
        assertFalse(UpdateChecker.isNewerVersion("not-a-version", "1.0.0"))
        assertFalse(UpdateChecker.isNewerVersion("", "1.0.0"))
    }

    @Test
    fun parseReleasesSkipsDraftsAndRespectsPrereleaseFlag() {
        val sample = """
            [
              {
                "tag_name": "v1.0.0-beta.13",
                "draft": true,
                "prerelease": true,
                "html_url": "https://github.com/felipecastro009/wave/releases/tag/v1.0.0-beta.13",
                "assets": []
              },
              {
                "tag_name": "v1.0.0-beta.12",
                "name": "Wave 1.0.0-beta.12",
                "draft": false,
                "prerelease": true,
                "published_at": "2026-12-22T15:00:00Z",
                "body": "Notas da versao",
                "html_url": "https://github.com/felipecastro009/wave/releases/tag/v1.0.0-beta.12",
                "assets": [
                  {
                    "name": "wave-1.0.0-beta.12.apk",
                    "size": 9779829,
                    "digest": "sha256:58855A3BEBD065F06F43757FBF563B95E3A96D8F44A0894830BFF07533F903E7",
                    "browser_download_url": "https://github.com/felipecastro009/wave/releases/download/v1.0.0-beta.12/wave-1.0.0-beta.12.apk"
                  },
                  {
                    "name": "wave-1.0.0-beta.12.apk.sha256",
                    "size": 89,
                    "browser_download_url": "https://github.com/felipecastro009/wave/releases/download/v1.0.0-beta.12/wave-1.0.0-beta.12.apk.sha256"
                  }
                ]
              },
              {
                "tag_name": "v1.0.0-beta.2",
                "draft": false,
                "prerelease": true,
                "html_url": "https://github.com/felipecastro009/wave/releases/tag/v1.0.0-beta.2",
                "assets": []
              }
            ]
        """.trimIndent()

        // Stable users do not see beta releases when includePrerelease = false.
        val stableResult = UpdateChecker.parseReleases(sample, "1.0.0-beta.11", includePrerelease = false)
        assertEquals(UpdateCheckResult.UpToDate("1.0.0-beta.11"), stableResult)

        // Beta users get v1.0.0-beta.12 (not draft beta.13, not older beta.2) with parsed APK & SHA-256.
        val betaResult = UpdateChecker.parseReleases(sample, "1.0.0-beta.11", includePrerelease = true)
        assertTrue(betaResult is UpdateCheckResult.UpdateAvailable)
        val avail = betaResult as UpdateCheckResult.UpdateAvailable
        assertEquals("v1.0.0-beta.12", avail.tag)
        assertEquals("Wave 1.0.0-beta.12", avail.name)
        assertEquals("Notas da versao", avail.notes)
        assertTrue(avail.prerelease)
        assertEquals("2026-12-22T15:00:00Z", avail.publishedAt)
        val asset = requireNotNull(avail.asset)
        assertEquals("wave-1.0.0-beta.12.apk", asset.name)
        assertEquals(9779829L, asset.sizeBytes)
        assertEquals(
            "58855a3bebd065f06f43757fbf563b95e3a96d8f44a0894830bff07533f903e7",
            asset.sha256
        )
        assertEquals(
            "https://github.com/felipecastro009/wave/releases/download/v1.0.0-beta.12/wave-1.0.0-beta.12.apk.sha256",
            asset.sha256AssetUrl
        )
    }

    @Test
    fun safeUrlsEnforceHttpsAndAllowlist() {
        assertEquals(
            "https://github.com/felipecastro009/wave/releases",
            UpdateChecker.safeReleaseUrl("https://evil.example/felipecastro009/wave/releases/tag/v2")
        )
        assertEquals(
            "https://github.com/felipecastro009/wave/releases",
            UpdateChecker.safeReleaseUrl("http://github.com/felipecastro009/wave/releases/tag/v2")
        )
        assertNull(UpdateChecker.safeAssetUrl("http://github.com/felipecastro009/wave/releases/download/v1/wave.apk"))
        assertNull(UpdateChecker.safeAssetUrl("https://evil.example/wave.apk"))
        assertNull(UpdateChecker.safeAssetUrl("https://github.com/other/repo/releases/download/v1/wave.apk"))
        assertNull(UpdateChecker.safeAssetUrl("https://user:pass@github.com/felipecastro009/wave/releases/download/v1/wave.apk"))
        assertNotNull(UpdateChecker.safeAssetUrl("https://objects.githubusercontent.com/github-production-release-asset/123"))
        assertNotNull(UpdateChecker.safeAssetUrl("https://release-assets.githubusercontent.com/github-production-release-asset/123"))
    }

    @Test
    fun assetSelectionPrefersUniversalAndIgnoresDisallowedHosts() {
        val sample = """
            [
              {
                "tag_name": "v2.0.0",
                "draft": false,
                "prerelease": false,
                "html_url": "https://github.com/felipecastro009/wave/releases/tag/v2.0.0",
                "assets": [
                  {
                    "name": "wave-evil.apk",
                    "size": 1000,
                    "browser_download_url": "https://evil.example/wave-evil.apk"
                  },
                  {
                    "name": "wave-2.0.0-arm64-v8a.apk",
                    "size": 5000,
                    "browser_download_url": "https://github.com/felipecastro009/wave/releases/download/v2.0.0/wave-2.0.0-arm64-v8a.apk"
                  },
                  {
                    "name": "wave-2.0.0-universal.apk",
                    "size": 9000,
                    "digest": "sha256:not-valid-hex",
                    "browser_download_url": "https://github.com/felipecastro009/wave/releases/download/v2.0.0/wave-2.0.0-universal.apk"
                  }
                ]
              }
            ]
        """.trimIndent()

        val result = UpdateChecker.parseReleases(sample, "1.0.0", includePrerelease = false)
            as UpdateCheckResult.UpdateAvailable
        assertEquals("wave-2.0.0-universal.apk", result.asset?.name)
        assertNull(result.asset?.sha256)
    }

    @Test
    fun etagConditionalRequestReturnsCachedResultOn304() {
        val seenUrls = mutableListOf<String>()
        val seenIfNoneMatch = mutableListOf<String?>()
        val body = """
            [
              {
                "tag_name": "v1.0.0-beta.12",
                "draft": false,
                "prerelease": true,
                "html_url": "https://github.com/felipecastro009/wave/releases/tag/v1.0.0-beta.12",
                "assets": []
              }
            ]
        """.trimIndent()

        val first = UpdateChecker.checkLatestWithTransport("1.0.0-beta.11", true) { url, inm ->
            seenUrls.add(url)
            seenIfNoneMatch.add(inm)
            ReleasesHttpResponse(code = 200, etag = "\"abc123\"", body = body)
        }
        val second = UpdateChecker.checkLatestWithTransport("1.0.0-beta.11", true) { url, inm ->
            seenUrls.add(url)
            seenIfNoneMatch.add(inm)
            ReleasesHttpResponse(code = 304, etag = "\"abc123\"", body = null)
        }

        assertEquals(listOf(UpdateChecker.RELEASES_URL, UpdateChecker.RELEASES_URL), seenUrls)
        assertTrue(seenUrls.first().contains("per_page=10"))
        assertEquals(listOf(null, "\"abc123\""), seenIfNoneMatch)
        assertEquals(first, second)
        assertTrue(second is UpdateCheckResult.UpdateAvailable)
    }

    @Test
    fun invalidJsonAndHttpErrorsReturnErrorResult() {
        assertEquals(
            UpdateCheckResult.Error,
            UpdateChecker.parseReleases("{not-json", "1.0.0", includePrerelease = true)
        )
        assertEquals(
            UpdateCheckResult.Error,
            UpdateChecker.checkLatestWithTransport("1.0.0", true) { _, _ ->
                ReleasesHttpResponse(code = 503)
            }
        )
    }

    @Test
    fun debugBuildKeepsInAppUpdaterDisabled() {
        assertFalse(BuildConfig.IN_APP_UPDATER_ENABLED)
    }

    @Test
    fun releaseUrlsAndAllowlistFollowTheConfiguredRepository() {
        assertTrue(
            "UPDATER_REPO must be owner/name, got '${UpdateChecker.REPO}'",
            UpdateChecker.REPO.matches(Regex("[A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+"))
        )
        assertEquals(
            "https://api.github.com/repos/${UpdateChecker.REPO}/releases?per_page=10",
            UpdateChecker.RELEASES_URL
        )
        assertEquals(
            "https://github.com/${UpdateChecker.REPO}/releases/tag/v9.9.9",
            UpdateChecker.safeReleaseUrl("https://github.com/${UpdateChecker.REPO}/releases/tag/v9.9.9")
        )
        assertEquals(
            "https://github.com/${UpdateChecker.REPO}/releases/download/v9/wave.apk",
            UpdateChecker.safeAssetUrl("https://github.com/${UpdateChecker.REPO}/releases/download/v9/wave.apk")
        )
        assertEquals(
            "https://github.com/${UpdateChecker.REPO}/releases/download/v9/wave.apk.sha256",
            UpdateChecker.safeAssetUrl("https://github.com/${UpdateChecker.REPO}/releases/download/v9/wave.apk.sha256")
        )
    }
}
