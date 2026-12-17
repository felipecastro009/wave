package com.wave.music

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AddonContractsTest {
    private fun manifest(
        baseUrl: String = "https://addon.example.com",
        schemaVersion: Int = 1,
        id: String = "example-addon",
        allowedHosts: String = """["addon.example.com"]""",
        formats: String = """["flac","aac"]""",
        capabilities: String = """["stream","isrc"]""",
        auth: String = "apiKey"
    ) = """
        {
          "schemaVersion": $schemaVersion,
          "id": "$id",
          "name": "Example Addon",
          "version": "1.2.3",
          "baseUrl": "$baseUrl",
          "allowedHosts": $allowedHosts,
          "formats": $formats,
          "capabilities": $capabilities,
          "downloadAllowed": false,
          "auth": "$auth"
        }
    """.trimIndent()

    @Test fun acceptsAValidDeclarativeManifest() {
        val result = AudioAddonManifestValidator.validate(manifest())
        assertTrue(result is AddonManifestValidation.Accepted)
        val accepted = (result as AddonManifestValidation.Accepted).manifest
        assertEquals("example-addon", accepted.id)
        assertFalse(accepted.downloadAllowed)
        assertEquals(listOf("flac", "aac"), accepted.formats)
    }

    @Test fun rejectsOversizedManifestAndInvalidSchema() {
        assertEquals(
            AddonManifestValidation.Rejected(AddonManifestRejection.TooLarge),
            AudioAddonManifestValidator.validate("x".repeat(AudioAddonManifestValidator.MAX_BYTES + 1))
        )
        assertEquals(
            AddonManifestValidation.Rejected(AddonManifestRejection.UnsupportedSchema),
            AudioAddonManifestValidator.validate(manifest(schemaVersion = 2))
        )
        assertEquals(
            AddonManifestValidation.Rejected(AddonManifestRejection.InvalidId),
            AudioAddonManifestValidator.validate(manifest(id = "Bad ID!"))
        )
    }

    @Test fun blocksInsecurePrivateAndLocalDestinations() {
        assertEquals(
            AddonManifestValidation.Rejected(AddonManifestRejection.InsecureUrl),
            AudioAddonManifestValidator.validate(manifest(baseUrl = "http://addon.example.com"))
        )
        assertEquals(
            AddonManifestValidation.Rejected(AddonManifestRejection.BlockedDestination),
            AudioAddonManifestValidator.validate(manifest(baseUrl = "https://127.0.0.1"))
        )
        assertEquals(
            AddonManifestValidation.Rejected(AddonManifestRejection.BlockedDestination),
            AudioAddonManifestValidator.validate(manifest(baseUrl = "https://192.168.1.10"))
        )
        assertEquals(
            AddonManifestValidation.Rejected(AddonManifestRejection.InvalidHosts),
            AudioAddonManifestValidator.validate(manifest(allowedHosts = """["other.example.com"]"""))
        )
        assertEquals(
            AddonManifestValidation.Rejected(AddonManifestRejection.InvalidHosts),
            AudioAddonManifestValidator.validate(manifest(allowedHosts = """["addon.example.com","localhost"]"""))
        )
    }

    @Test fun rejectsUnknownFormatsCapabilitiesAndAuth() {
        assertEquals(
            AddonManifestValidation.Rejected(AddonManifestRejection.UnsupportedFormat),
            AudioAddonManifestValidator.validate(manifest(formats = """["flac","exe"]"""))
        )
        assertEquals(
            AddonManifestValidation.Rejected(AddonManifestRejection.UnsupportedCapability),
            AudioAddonManifestValidator.validate(manifest(capabilities = """["stream","remoteCode"]"""))
        )
        assertEquals(
            AddonManifestValidation.Rejected(AddonManifestRejection.UnsupportedAuth),
            AudioAddonManifestValidator.validate(manifest(auth = "password"))
        )
    }

    @Test fun palvRemainsUnavailableWithoutOfficialClientAuthorization() {
        assertFalse(PalvProviderContract.INDEPENDENT_CLIENT_AUTHORIZED)
        assertEquals("https://addon.palv.org/docs", PalvProviderContract.DOCS_URL)
        assertEquals("2026-12-16", PalvProviderContract.CONSULTED_ON)
        assertTrue(PalvProviderContract.BLOCKER.contains("BitChord"))
        assertTrue(PalvProviderContract.unsupportedReason.contains("official"))
    }
}
