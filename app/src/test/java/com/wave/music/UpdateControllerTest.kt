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
}
