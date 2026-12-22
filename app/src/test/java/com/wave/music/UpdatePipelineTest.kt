package com.wave.music

import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class UpdatePipelineTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun sha256HexMatchesKnownVector() {
        val file = tempFolder.newFile("sample.bin")
        file.writeBytes("abc".toByteArray(Charsets.UTF_8))
        val expected = "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad"
        assertEquals(expected, UpdateVerifier.sha256Hex(file))
        assertTrue(UpdateVerifier.constantTimeEquals(expected.uppercase(), expected))
        assertFalse(UpdateVerifier.constantTimeEquals(expected, expected.replaceFirst('b', 'c')))
        assertFalse(UpdateVerifier.constantTimeEquals("short", "short"))
    }

    @Test
    fun parseSha256FileHandlesStandardAndBareFormats() {
        val hash = "58855a3bebd065f06f43757fbf563b95e3a96d8f44a0894830bff07533f903e7"
        assertEquals(hash, UpdateVerifier.parseSha256File("${hash.uppercase()}  wave-1.0.0-beta.11.apk\n"))
        assertEquals(hash, UpdateVerifier.parseSha256File("\n  $hash  \n"))
        assertNull(UpdateVerifier.parseSha256File("not-a-hash wave.apk"))
        assertNull(UpdateVerifier.parseSha256File(""))
    }

    @Test
    fun storageCheckRequiresDoubleApkSize() {
        assertTrue(UpdateVerifier.hasMinimumFreeSpace(2000L, 1000L))
        assertFalse(UpdateVerifier.hasMinimumFreeSpace(1999L, 1000L))
        assertFalse(UpdateVerifier.hasMinimumFreeSpace(10000L, 0L))
    }

    @Test
    fun metadataVerificationBlocksSpoofingAndDowngrade() {
        assertNull(UpdateVerifier.verifyMetadata("com.wave.music", 28L, "com.wave.music", 29L))
        assertEquals(
            UpdateVerifyError.PACKAGE_MISMATCH,
            UpdateVerifier.verifyMetadata("com.wave.music", 28L, "com.evil.wave", 99L)
        )
        assertEquals(
            UpdateVerifyError.DOWNGRADE_BLOCKED,
            UpdateVerifier.verifyMetadata("com.wave.music", 28L, "com.wave.music", 28L)
        )
        assertEquals(
            UpdateVerifyError.DOWNGRADE_BLOCKED,
            UpdateVerifier.verifyMetadata("com.wave.music", 28L, "com.wave.music", 27L)
        )
        assertEquals(
            UpdateVerifyError.INVALID_ARCHIVE,
            UpdateVerifier.verifyMetadata("com.wave.music", 28L, null, 29L)
        )
    }

    @Test
    fun signingDigestVerificationHandlesRotationAndMultiSigner() {
        val official = "d3923fb27b74a31087dc45cc452ec20b562464f25d1e83b1b056a3596f32932d"
        val rotated = "1111111111111111111111111111111111111111111111111111111111111111"
        val attacker = "bbc557a000000000000000000000000000000000000000000000000000000000"

        assertTrue(UpdateVerifier.verifySigningDigests(setOf(official), setOf(official.uppercase())))
        assertTrue(UpdateVerifier.verifySigningDigests(setOf(official, rotated), setOf(rotated)))
        assertFalse(UpdateVerifier.verifySigningDigests(setOf(official), setOf(attacker)))
        assertFalse(UpdateVerifier.verifySigningDigests(emptySet(), setOf(official)))
        assertTrue(
            UpdateVerifier.verifySigningDigests(
                setOf(official, rotated),
                setOf(rotated, official),
                installedMultipleSigners = true,
                archiveMultipleSigners = true
            )
        )
        assertFalse(
            UpdateVerifier.verifySigningDigests(
                setOf(official, rotated),
                setOf(official),
                installedMultipleSigners = true,
                archiveMultipleSigners = false
            )
        )
    }

    @Test
    fun redirectResolutionEnforcesHttpsAllowlist() {
        val base = "https://github.com/felipecastro009/wave/releases/download/v1.0.0-beta.12/wave.apk"
        assertEquals(
            "https://objects.githubusercontent.com/github-production-release-asset/42",
            UpdateDownloader.resolveSafeRedirect(
                base,
                "https://objects.githubusercontent.com/github-production-release-asset/42"
            )
        )
        assertEquals(
            "https://release-assets.githubusercontent.com/github-production-release-asset/42",
            UpdateDownloader.resolveSafeRedirect(
                base,
                "https://release-assets.githubusercontent.com/github-production-release-asset/42"
            )
        )
        assertNull(UpdateDownloader.resolveSafeRedirect(base, "http://objects.githubusercontent.com/file"))
        assertNull(UpdateDownloader.resolveSafeRedirect(base, "https://evil.example/wave.apk"))
        assertNull(UpdateDownloader.resolveSafeRedirect(base, null))
    }

    @Test
    fun fetchExpectedSha256FollowsAllowlistedRedirectAndRejectsUnsafeHop() {
        val hash = "58855a3bebd065f06f43757fbf563b95e3a96d8f44a0894830bff07533f903e7"
        val shaUrl = "https://github.com/felipecastro009/wave/releases/download/v1/wave.apk.sha256"

        val safeClient = OkHttpClient.Builder()
            .followRedirects(false)
            .addInterceptor { chain ->
                val req = chain.request()
                if (req.url.host == "github.com") {
                    Response.Builder()
                        .request(req)
                        .protocol(Protocol.HTTP_1_1)
                        .code(302)
                        .message("Found")
                        .header("Location", "https://objects.githubusercontent.com/sha256")
                        .body("".toResponseBody("text/plain".toMediaType()))
                        .build()
                } else {
                    Response.Builder()
                        .request(req)
                        .protocol(Protocol.HTTP_1_1)
                        .code(200)
                        .message("OK")
                        .body("$hash  wave.apk\n".toResponseBody("text/plain".toMediaType()))
                        .build()
                }
            }
            .build()

        val asset = ReleaseAsset("wave.apk", "https://github.com/felipecastro009/wave/releases/download/v1/wave.apk", 10L, null, shaUrl)
        val (resolved, err) = UpdateDownloader.fetchExpectedSha256(asset, "WaveTest", safeClient)
        assertNull(err)
        assertEquals(hash, resolved)

        val evilRedirectClient = OkHttpClient.Builder()
            .followRedirects(false)
            .addInterceptor { chain ->
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(302)
                    .message("Found")
                    .header("Location", "https://evil.example/fake.sha256")
                    .body("".toResponseBody("text/plain".toMediaType()))
                    .build()
            }
            .build()

        val (badResolved, badErr) = UpdateDownloader.fetchExpectedSha256(asset, "WaveTest", evilRedirectClient)
        assertNull(badResolved)
        assertEquals(UpdateDownloadError.DISALLOWED_URL, badErr)
    }

    @Test
    fun streamResponseToFileWritesExactBytesAndBlocksOverflow() {
        val payload = ByteArray(1024) { (it % 127).toByte() }
        val req = Request.Builder().url("https://objects.githubusercontent.com/a.apk").build()
        val okResp = Response.Builder()
            .request(req)
            .protocol(Protocol.HTTP_1_1)
            .code(200)
            .message("OK")
            .body(payload.toResponseBody("application/octet-stream".toMediaType()))
            .build()

        val part = File(tempFolder.root, "updates/pending.apk.part")
        var lastBytes = 0L
        val err = UpdateDownloader.streamResponseToFile(okResp, part, expectedBytes = 1024L) { done, _ ->
            lastBytes = done
        }
        assertNull(err)
        assertEquals(1024L, part.length())
        assertEquals(1024L, lastBytes)

        val overflowResp = Response.Builder()
            .request(req)
            .protocol(Protocol.HTTP_1_1)
            .code(200)
            .message("OK")
            .body(ByteArray(2048).toResponseBody("application/octet-stream".toMediaType()))
            .build()
        val overflowErr = UpdateDownloader.streamResponseToFile(overflowResp, part, expectedBytes = 1024L)
        assertEquals(UpdateDownloadError.SIZE_EXCEEDED, overflowErr)
    }

    @Test
    fun discardAndPathTraversalGuardProtectCacheDir() {
        val cache = tempFolder.newFolder("cache")
        val updates = UpdateDownloader.updatesDir(cache).apply { mkdirs() }
        val pending = UpdateDownloader.pendingApkFile(cache).apply { writeText("apk") }
        val part = UpdateDownloader.partApkFile(cache).apply { writeText("part") }
        val outside = File(cache, "other.txt").apply { writeText("keep") }

        assertTrue(UpdateInstaller.isInsideUpdatesDir(cache, pending))
        assertFalse(UpdateInstaller.isInsideUpdatesDir(cache, outside))
        assertFalse(UpdateInstaller.isInsideUpdatesDir(cache, File(updates, "../other.txt")))
        assertFalse(UpdateInstaller.isInsideUpdatesDir(cache, updates))

        UpdateDownloader.discardPendingUpdates(cache)
        assertFalse(pending.exists())
        assertFalse(part.exists())
        assertTrue(outside.exists())
        assertNotNull(UpdateDownloader.updatesDir(cache))
    }
}
