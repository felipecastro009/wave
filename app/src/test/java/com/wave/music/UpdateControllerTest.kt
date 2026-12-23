package com.wave.music

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UpdateControllerTest {
    @Test
    fun homeBadgeHidesWhenDismissedForSameTagAndReturnsForNewerTag() {
        val beta12 = UpdateCheckResult.UpdateAvailable("v1.0.0-beta.12", "https://github.com/felipecastro009/wave/releases/tag/v1.0.0-beta.12")
        val beta13 = UpdateCheckResult.UpdateAvailable("v1.0.0-beta.13", "https://github.com/felipecastro009/wave/releases/tag/v1.0.0-beta.13")
        assertFalse(UpdateController.shouldShowHomeBadge(null, null))
        assertTrue(UpdateController.shouldShowHomeBadge(beta12, null))
        assertFalse(UpdateController.shouldShowHomeBadge(beta12, "v1.0.0-beta.12"))
        assertTrue(UpdateController.shouldShowHomeBadge(beta13, "v1.0.0-beta.12"))
    }

    @Test
    fun formatShortHashAbbreviatesSafely() {
        val full = "58855A3BEBD065F06F43757FBF563B95E3A96D8F44A0894830BFF07533F903E7"
        assertEquals("58855a…f903e7", UpdateController.formatShortHash(full))
        assertNull(UpdateController.formatShortHash(null))
        assertEquals("abc", UpdateController.formatShortHash("abc"))
    }

    @Test
    fun errorMappingCoversSecurityAndNetworkCases() {
        assertEquals(UpdateUiErrorKind.OFFLINE, UpdateController.mapError(UpdateDownloadError.OFFLINE, null))
        assertEquals(UpdateUiErrorKind.METERED_BLOCKED, UpdateController.mapError(UpdateDownloadError.METERED_BLOCKED, null))
        assertEquals(
            UpdateUiErrorKind.SIGNATURE_MISMATCH,
            UpdateController.mapError(UpdateDownloadError.VERIFY_FAILED, UpdateVerifyError.SIGNATURE_MISMATCH)
        )
        assertEquals(
            UpdateUiErrorKind.DOWNGRADE_BLOCKED,
            UpdateController.mapError(UpdateDownloadError.VERIFY_FAILED, UpdateVerifyError.DOWNGRADE_BLOCKED)
        )
        assertEquals(
            UpdateUiErrorKind.PACKAGE_MISMATCH,
            UpdateController.mapError(UpdateDownloadError.VERIFY_FAILED, UpdateVerifyError.PACKAGE_MISMATCH)
        )
        assertEquals(
            UpdateUiErrorKind.HASH_MISMATCH,
            UpdateController.mapError(UpdateDownloadError.VERIFY_FAILED, UpdateVerifyError.HASH_MISMATCH)
        )
        assertEquals(
            UpdateUiErrorKind.DOWNLOAD_FAILED,
            UpdateController.mapError(UpdateDownloadError.HTTP_ERROR, null)
        )
    }

    @Test
    fun theChannelComesFromTheInstalledBuild() {
        // A prerelease build follows prereleases; a stable one follows stables. This is the whole
        // of the channel decision now that the "include beta versions" switch is gone: every
        // published tag has been a prerelease, so a beta install that switched it off could never
        // be offered anything, and the app said "you are on the latest version" every time.
        assertTrue(UpdateController.followsPrereleases("1.0.0-beta.12"))
        assertTrue(UpdateController.followsPrereleases("1.0.0-rc.1"))
        // The build number suffix the CI appends is not a prerelease marker.
        assertFalse(UpdateController.followsPrereleases("1.0.0+27"))
        assertFalse(UpdateController.followsPrereleases("1.0.0"))
    }

    @Test
    fun updatesAreOfferedWithoutAStoredChannelFlag() {
        // UpdatePrefs has no channel field left: nothing in the updater preferences can turn the
        // prerelease filter off for a build that follows prereleases.
        val fields = UpdatePrefs::class.java.declaredFields.map { it.name }.filterNot { it.startsWith("$") }
        assertFalse(fields.contains("includeBeta"))
        assertEquals(
            listOf("autoCheckEnabled", "wifiOnly", "lastCheckedAtMillis", "dismissedTag"),
            fields
        )
    }
}
