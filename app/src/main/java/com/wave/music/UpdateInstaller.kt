package com.wave.music

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.core.content.FileProvider
import java.io.File

internal object UpdateInstaller {
    private const val APK_MIME_TYPE = "application/vnd.android.package-archive"

    fun canRequestPackageInstalls(context: Context): Boolean =
        context.packageManager.canRequestPackageInstalls()

    fun createInstallPermissionIntent(context: Context): Intent =
        Intent(
            Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
            Uri.parse("package:${context.packageName}")
        ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    internal fun isInsideUpdatesDir(cacheDir: File, file: File): Boolean = runCatching {
        val allowedRoot = UpdateDownloader.updatesDir(cacheDir).canonicalFile.toPath()
        val candidate = file.canonicalFile.toPath()
        candidate.startsWith(allowedRoot) && candidate != allowedRoot
    }.getOrDefault(false)

    fun createInstallIntent(context: Context, apkFile: File): Intent? {
        if (!apkFile.isFile || !apkFile.exists()) return null
        if (!isInsideUpdatesDir(context.cacheDir, apkFile)) return null
        val uri = FileProvider.getUriForFile(
            context,
            "${context.packageName}.fileprovider",
            apkFile
        )
        return Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, APK_MIME_TYPE)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
    }

    fun launchInstaller(context: Context, apkFile: File): Boolean {
        if (!canRequestPackageInstalls(context)) return false
        val intent = createInstallIntent(context, apkFile) ?: return false
        return runCatching {
            context.startActivity(intent)
            true
        }.getOrDefault(false)
    }
}
