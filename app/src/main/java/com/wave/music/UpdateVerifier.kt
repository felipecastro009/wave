package com.wave.music

import android.content.Context
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.content.pm.Signature
import android.os.Build
import java.io.File
import java.io.InputStream
import java.security.MessageDigest

internal enum class UpdateVerifyError {
    MISSING_FILE,
    SIZE_MISMATCH,
    HASH_MISMATCH,
    INVALID_ARCHIVE,
    PACKAGE_MISMATCH,
    DOWNGRADE_BLOCKED,
    SIGNATURE_MISMATCH
}

internal sealed interface UpdateVerifyResult {
    data class Valid(
        val sha256: String,
        val versionName: String,
        val versionCode: Long
    ) : UpdateVerifyResult

    data class Invalid(val reason: UpdateVerifyError) : UpdateVerifyResult
}

internal object UpdateVerifier {
    private const val BUFFER_BYTES = 8 * 1024
    private val HEX_64_REGEX = Regex("^[0-9a-fA-F]{64}$")
    private val SHA256_LINE_REGEX = Regex("^([0-9a-fA-F]{64})(?:\\s+.+)?$")

    internal fun sha256Hex(file: File): String = file.inputStream().use { sha256Hex(it) }

    internal fun sha256Hex(input: InputStream): String {
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(BUFFER_BYTES)
        while (true) {
            val read = input.read(buffer)
            if (read <= 0) break
            digest.update(buffer, 0, read)
        }
        return digest.digest().toHexLower()
    }

    internal fun constantTimeEquals(a: String, b: String): Boolean {
        val left = a.trim().lowercase()
        val right = b.trim().lowercase()
        if (!HEX_64_REGEX.matches(left) || !HEX_64_REGEX.matches(right)) return false
        return MessageDigest.isEqual(left.toByteArray(Charsets.UTF_8), right.toByteArray(Charsets.UTF_8))
    }

    internal fun parseSha256File(content: String): String? {
        val firstLine = content.lineSequence()
            .map { it.trim() }
            .firstOrNull { it.isNotEmpty() }
            ?: return null
        val match = SHA256_LINE_REGEX.matchEntire(firstLine) ?: return null
        return match.groupValues[1].lowercase()
    }

    internal fun hasMinimumFreeSpace(availableBytes: Long, expectedApkBytes: Long): Boolean =
        expectedApkBytes > 0L && availableBytes >= expectedApkBytes * 2L

    internal fun verifyMetadata(
        expectedPackage: String,
        installedVersionCode: Long,
        archivePackage: String?,
        archiveVersionCode: Long?
    ): UpdateVerifyError? {
        if (archivePackage.isNullOrBlank() || archiveVersionCode == null) {
            return UpdateVerifyError.INVALID_ARCHIVE
        }
        if (archivePackage != expectedPackage) return UpdateVerifyError.PACKAGE_MISMATCH
        if (archiveVersionCode <= installedVersionCode) return UpdateVerifyError.DOWNGRADE_BLOCKED
        return null
    }

    internal fun verifySigningDigests(
        installedDigests: Set<String>,
        archiveDigests: Set<String>,
        installedMultipleSigners: Boolean = false,
        archiveMultipleSigners: Boolean = false
    ): Boolean {
        if (installedDigests.isEmpty() || archiveDigests.isEmpty()) return false
        val normInstalled = installedDigests.map { it.lowercase() }.toSet()
        val normArchive = archiveDigests.map { it.lowercase() }.toSet()
        return if (installedMultipleSigners || archiveMultipleSigners) {
            normInstalled == normArchive
        } else {
            normInstalled.intersect(normArchive).isNotEmpty()
        }
    }

    fun verifyApk(
        context: Context,
        apkFile: File,
        expectedSha256: String,
        expectedSizeBytes: Long
    ): UpdateVerifyResult {
        if (!apkFile.isFile || !apkFile.exists()) {
            return UpdateVerifyResult.Invalid(UpdateVerifyError.MISSING_FILE)
        }
        if (expectedSizeBytes > 0L && apkFile.length() != expectedSizeBytes) {
            return UpdateVerifyResult.Invalid(UpdateVerifyError.SIZE_MISMATCH)
        }
        val actualHash = runCatching { sha256Hex(apkFile) }.getOrNull()
            ?: return UpdateVerifyResult.Invalid(UpdateVerifyError.HASH_MISMATCH)
        if (!constantTimeEquals(actualHash, expectedSha256)) {
            return UpdateVerifyResult.Invalid(UpdateVerifyError.HASH_MISMATCH)
        }

        val pm = context.packageManager
        val installedInfo = getInstalledPackageInfo(pm, context.packageName)
            ?: return UpdateVerifyResult.Invalid(UpdateVerifyError.INVALID_ARCHIVE)
        val archiveInfo = getArchivePackageInfo(pm, apkFile.absolutePath)
            ?: return UpdateVerifyResult.Invalid(UpdateVerifyError.INVALID_ARCHIVE)

        val metaError = verifyMetadata(
            expectedPackage = context.packageName,
            installedVersionCode = packageVersionCode(installedInfo),
            archivePackage = archiveInfo.packageName,
            archiveVersionCode = packageVersionCode(archiveInfo)
        )
        if (metaError != null) return UpdateVerifyResult.Invalid(metaError)

        val (installedDigests, installedMulti) = extractSignerDigests(installedInfo, useHistory = true)
        val (archiveDigests, archiveMulti) = extractSignerDigests(archiveInfo, useHistory = false)
        if (!verifySigningDigests(installedDigests, archiveDigests, installedMulti, archiveMulti)) {
            return UpdateVerifyResult.Invalid(UpdateVerifyError.SIGNATURE_MISMATCH)
        }

        return UpdateVerifyResult.Valid(
            sha256 = actualHash,
            versionName = archiveInfo.versionName ?: "",
            versionCode = packageVersionCode(archiveInfo)
        )
    }

    @Suppress("DEPRECATION")
    private fun getInstalledPackageInfo(pm: PackageManager, packageName: String): PackageInfo? {
        val flag = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            PackageManager.GET_SIGNING_CERTIFICATES
        } else {
            PackageManager.GET_SIGNATURES
        }
        return runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.getPackageInfo(packageName, PackageManager.PackageInfoFlags.of(flag.toLong()))
            } else {
                pm.getPackageInfo(packageName, flag)
            }
        }.getOrNull()
    }

    @Suppress("DEPRECATION")
    private fun getArchivePackageInfo(pm: PackageManager, archivePath: String): PackageInfo? {
        val flag = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            PackageManager.GET_SIGNING_CERTIFICATES
        } else {
            PackageManager.GET_SIGNATURES
        }
        return runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.getPackageArchiveInfo(archivePath, PackageManager.PackageInfoFlags.of(flag.toLong()))
            } else {
                pm.getPackageArchiveInfo(archivePath, flag)
            }
        }.getOrNull()
    }

    @Suppress("DEPRECATION")
    private fun packageVersionCode(info: PackageInfo): Long =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) info.longVersionCode
        else info.versionCode.toLong()

    @Suppress("DEPRECATION")
    private fun extractSignerDigests(info: PackageInfo, useHistory: Boolean): Pair<Set<String>, Boolean> {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val signing = info.signingInfo ?: return emptySet<String>() to false
            val isMulti = signing.hasMultipleSigners()
            val signatures: Array<Signature>? = when {
                isMulti -> signing.apkContentsSigners
                useHistory -> signing.signingCertificateHistory ?: signing.apkContentsSigners
                else -> signing.apkContentsSigners
            }
            return digestSignatures(signatures) to isMulti
        }
        val legacy = info.signatures
        return digestSignatures(legacy) to ((legacy?.size ?: 0) > 1)
    }

    private fun digestSignatures(signatures: Array<Signature>?): Set<String> {
        if (signatures.isNullOrEmpty()) return emptySet()
        return signatures.map { sig ->
            MessageDigest.getInstance("SHA-256").digest(sig.toByteArray()).toHexLower()
        }.toSet()
    }

    private fun ByteArray.toHexLower(): String {
        val chars = CharArray(size * 2)
        val hex = "0123456789abcdef"
        for (i in indices) {
            val v = this[i].toInt() and 0xFF
            chars[i * 2] = hex[v ushr 4]
            chars[i * 2 + 1] = hex[v and 0x0F]
        }
        return String(chars)
    }
}
