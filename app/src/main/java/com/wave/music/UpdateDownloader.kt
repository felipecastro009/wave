package com.wave.music

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.StatFs
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit

internal enum class UpdateDownloadError {
    OFFLINE,
    METERED_BLOCKED,
    INSUFFICIENT_STORAGE,
    DISALLOWED_URL,
    MISSING_CHECKSUM,
    HTTP_ERROR,
    NETWORK_ERROR,
    SIZE_EXCEEDED,
    VERIFY_FAILED
}

internal sealed interface UpdateDownloadResult {
    data class Ready(
        val apkFile: File,
        val sha256: String,
        val versionName: String,
        val versionCode: Long
    ) : UpdateDownloadResult

    data class Failed(
        val error: UpdateDownloadError,
        val verifyError: UpdateVerifyError? = null,
        val httpCode: Int? = null
    ) : UpdateDownloadResult

    data object Cancelled : UpdateDownloadResult
}

internal object UpdateDownloader {
    internal const val UPDATES_DIR_NAME = "updates"
    internal const val PENDING_APK_NAME = "pending.apk"
    internal const val PART_APK_NAME = "pending.apk.part"
    internal const val MAX_APK_BYTES = 150L * 1024L * 1024L
    private const val MAX_SHA256_FILE_BYTES = 1024L
    private const val MAX_REDIRECTS = 5
    private const val COPY_BUFFER_BYTES = 16 * 1024
    private const val PROGRESS_STEP_BYTES = 128L * 1024L

    private val http = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .followRedirects(false)
        .followSslRedirects(false)
        .addInterceptor(WaveOfflineNetwork.interceptor("updates"))
        .qaAudit()
        .build()

    internal fun updatesDir(cacheDir: File): File = File(cacheDir, UPDATES_DIR_NAME)

    internal fun pendingApkFile(cacheDir: File): File = File(updatesDir(cacheDir), PENDING_APK_NAME)

    internal fun partApkFile(cacheDir: File): File = File(updatesDir(cacheDir), PART_APK_NAME)

    fun discardPendingUpdates(cacheDir: File) {
        val dir = updatesDir(cacheDir)
        if (!dir.exists()) return
        File(dir, PART_APK_NAME).delete()
        File(dir, PENDING_APK_NAME).delete()
    }

    fun isMeteredConnection(context: Context): Boolean {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            ?: return false
        val network = cm.activeNetwork ?: return false
        val caps = cm.getNetworkCapabilities(network) ?: return false
        return !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
    }

    internal fun resolveSafeRedirect(
        currentUrl: String,
        locationHeader: String?
    ): String? {
        if (locationHeader.isNullOrBlank()) return null
        val baseUrl = currentUrl.toHttpUrlOrNull() ?: return null
        val resolved = baseUrl.resolve(locationHeader)?.toString() ?: return null
        return UpdateChecker.safeAssetUrl(resolved)
    }

    private fun openWithAllowlistedRedirects(
        client: OkHttpClient,
        initialUrl: String,
        userAgent: String
    ): Pair<Response?, UpdateDownloadError?> {
        var current = UpdateChecker.safeAssetUrl(initialUrl)
            ?: return null to UpdateDownloadError.DISALLOWED_URL

        for (hop in 0..MAX_REDIRECTS) {
            val req = Request.Builder()
                .url(current)
                .header("User-Agent", userAgent)
                .build()
            val resp = try {
                client.newCall(req).execute()
            } catch (_: OfflineNetworkBlocked) {
                return null to UpdateDownloadError.OFFLINE
            } catch (_: IOException) {
                return null to UpdateDownloadError.NETWORK_ERROR
            }

            if (resp.code in listOf(301, 302, 303, 307, 308)) {
                val location = resp.header("Location")
                resp.close()
                if (hop == MAX_REDIRECTS) return null to UpdateDownloadError.DISALLOWED_URL
                current = resolveSafeRedirect(current, location)
                    ?: return null to UpdateDownloadError.DISALLOWED_URL
                continue
            }
            return resp to null
        }
        return null to UpdateDownloadError.DISALLOWED_URL
    }

    internal fun fetchExpectedSha256(
        asset: ReleaseAsset,
        userAgent: String,
        client: OkHttpClient = http
    ): Pair<String?, UpdateDownloadError?> {
        val inline = asset.sha256?.takeIf { it.length == 64 }
        if (inline != null) return inline.lowercase() to null
        val shaUrl = asset.sha256AssetUrl ?: return null to UpdateDownloadError.MISSING_CHECKSUM

        val (resp, err) = openWithAllowlistedRedirects(client, shaUrl, userAgent)
        if (resp == null) return null to (err ?: UpdateDownloadError.NETWORK_ERROR)
        resp.use {
            if (!it.isSuccessful) return null to UpdateDownloadError.HTTP_ERROR
            val source = it.body.source()
            if (source.request(MAX_SHA256_FILE_BYTES + 1L)) {
                return null to UpdateDownloadError.MISSING_CHECKSUM
            }
            val parsed = UpdateVerifier.parseSha256File(source.buffer.readUtf8())
                ?: return null to UpdateDownloadError.MISSING_CHECKSUM
            return parsed to null
        }
    }

    internal fun streamResponseToFile(
        response: Response,
        targetPart: File,
        expectedBytes: Long,
        maxBytes: Long = MAX_APK_BYTES,
        isCancelled: () -> Boolean = { false },
        onProgress: (downloadedBytes: Long, totalBytes: Long) -> Unit = { _, _ -> }
    ): UpdateDownloadError? {
        val ceiling = if (expectedBytes > 0L) minOf(expectedBytes, maxBytes) else maxBytes
        val totalHeader = response.body.contentLength().takeIf { it > 0L } ?: expectedBytes
        if (totalHeader > maxBytes) return UpdateDownloadError.SIZE_EXCEEDED

        targetPart.parentFile?.mkdirs()
        var written = 0L
        var lastReported = 0L
        val buffer = ByteArray(COPY_BUFFER_BYTES)

        try {
            response.body.byteStream().use { input ->
                targetPart.outputStream().use { output ->
                    while (true) {
                        if (isCancelled()) return UpdateDownloadError.NETWORK_ERROR
                        val read = input.read(buffer)
                        if (read <= 0) break
                        written += read
                        if (written > ceiling) return UpdateDownloadError.SIZE_EXCEEDED
                        output.write(buffer, 0, read)
                        if (written - lastReported >= PROGRESS_STEP_BYTES || written == totalHeader) {
                            lastReported = written
                            onProgress(written, totalHeader)
                        }
                    }
                    output.flush()
                }
            }
            if (expectedBytes > 0L && written != expectedBytes) {
                return UpdateDownloadError.SIZE_EXCEEDED
            }
            return null
        } catch (_: IOException) {
            return UpdateDownloadError.NETWORK_ERROR
        }
    }

    suspend fun downloadAndVerify(
        context: Context,
        asset: ReleaseAsset,
        wifiOnly: Boolean,
        isCancelled: () -> Boolean = { false },
        onProgress: (downloadedBytes: Long, totalBytes: Long) -> Unit = { _, _ -> }
    ): UpdateDownloadResult = withContext(Dispatchers.IO) {
        if (WaveOfflineNetwork.enabled) {
            return@withContext UpdateDownloadResult.Failed(UpdateDownloadError.OFFLINE)
        }
        if (wifiOnly && isMeteredConnection(context)) {
            return@withContext UpdateDownloadResult.Failed(UpdateDownloadError.METERED_BLOCKED)
        }
        if (asset.sizeBytes <= 0L || asset.sizeBytes > MAX_APK_BYTES) {
            return@withContext UpdateDownloadResult.Failed(UpdateDownloadError.SIZE_EXCEEDED)
        }

        val dir = updatesDir(context.cacheDir)
        dir.mkdirs()
        val freeBytes = runCatching { StatFs(dir.absolutePath).availableBytes }.getOrDefault(0L)
        if (!UpdateVerifier.hasMinimumFreeSpace(freeBytes, asset.sizeBytes)) {
            return@withContext UpdateDownloadResult.Failed(UpdateDownloadError.INSUFFICIENT_STORAGE)
        }

        val userAgent = "WaveMusic/${BuildConfig.VERSION_NAME}"
        val (expectedSha, shaError) = fetchExpectedSha256(asset, userAgent)
        if (expectedSha == null) {
            return@withContext UpdateDownloadResult.Failed(shaError ?: UpdateDownloadError.MISSING_CHECKSUM)
        }

        discardPendingUpdates(context.cacheDir)
        val partFile = partApkFile(context.cacheDir)
        val finalFile = pendingApkFile(context.cacheDir)

        val (resp, openError) = openWithAllowlistedRedirects(http, asset.downloadUrl, userAgent)
        if (resp == null) {
            return@withContext UpdateDownloadResult.Failed(openError ?: UpdateDownloadError.NETWORK_ERROR)
        }

        val streamError = resp.use {
            if (!it.isSuccessful) {
                return@withContext UpdateDownloadResult.Failed(
                    UpdateDownloadError.HTTP_ERROR,
                    httpCode = it.code
                )
            }
            streamResponseToFile(
                response = it,
                targetPart = partFile,
                expectedBytes = asset.sizeBytes,
                isCancelled = isCancelled,
                onProgress = onProgress
            )
        }

        currentCoroutineContext().ensureActive()
        if (isCancelled()) {
            discardPendingUpdates(context.cacheDir)
            return@withContext UpdateDownloadResult.Cancelled
        }
        if (streamError != null) {
            discardPendingUpdates(context.cacheDir)
            return@withContext UpdateDownloadResult.Failed(streamError)
        }

        val verify = UpdateVerifier.verifyApk(
            context = context,
            apkFile = partFile,
            expectedSha256 = expectedSha,
            expectedSizeBytes = asset.sizeBytes
        )
        when (verify) {
            is UpdateVerifyResult.Invalid -> {
                discardPendingUpdates(context.cacheDir)
                UpdateDownloadResult.Failed(UpdateDownloadError.VERIFY_FAILED, verifyError = verify.reason)
            }
            is UpdateVerifyResult.Valid -> {
                if (!partFile.renameTo(finalFile)) {
                    discardPendingUpdates(context.cacheDir)
                    return@withContext UpdateDownloadResult.Failed(UpdateDownloadError.INSUFFICIENT_STORAGE)
                }
                UpdateDownloadResult.Ready(
                    apkFile = finalFile,
                    sha256 = verify.sha256,
                    versionName = verify.versionName,
                    versionCode = verify.versionCode
                )
            }
        }
    }
}

internal class UpdateDownloadWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val name = inputData.getString(KEY_NAME) ?: return Result.failure()
        val downloadUrl = inputData.getString(KEY_URL) ?: return Result.failure()
        val sizeBytes = inputData.getLong(KEY_SIZE_BYTES, 0L)
        val sha256 = inputData.getString(KEY_SHA256)
        val sha256Url = inputData.getString(KEY_SHA256_URL)
        val wifiOnly = inputData.getBoolean(KEY_WIFI_ONLY, false)

        val asset = ReleaseAsset(
            name = name,
            downloadUrl = downloadUrl,
            sizeBytes = sizeBytes,
            sha256 = sha256,
            sha256AssetUrl = sha256Url
        )

        return when (
            val outcome = UpdateDownloader.downloadAndVerify(
                context = applicationContext,
                asset = asset,
                wifiOnly = wifiOnly,
                isCancelled = { isStopped },
                onProgress = { done, total ->
                    setProgressAsync(
                        workDataOf(
                            KEY_PROGRESS_BYTES to done,
                            KEY_TOTAL_BYTES to total
                        )
                    )
                }
            )
        ) {
            is UpdateDownloadResult.Ready -> Result.success(
                workDataOf(
                    KEY_RESULT_SHA256 to outcome.sha256,
                    KEY_RESULT_VERSION_NAME to outcome.versionName,
                    KEY_RESULT_VERSION_CODE to outcome.versionCode
                )
            )
            UpdateDownloadResult.Cancelled -> Result.failure(
                workDataOf(KEY_RESULT_ERROR to "CANCELLED")
            )
            is UpdateDownloadResult.Failed -> Result.failure(
                workDataOf(
                    KEY_RESULT_ERROR to outcome.error.name,
                    KEY_RESULT_VERIFY_ERROR to outcome.verifyError?.name
                )
            )
        }
    }

    companion object {
        const val UNIQUE_WORK_NAME = "wave_in_app_update_download"
        const val KEY_NAME = "name"
        const val KEY_URL = "url"
        const val KEY_SIZE_BYTES = "size_bytes"
        const val KEY_SHA256 = "sha256"
        const val KEY_SHA256_URL = "sha256_url"
        const val KEY_WIFI_ONLY = "wifi_only"
        const val KEY_PROGRESS_BYTES = "progress_bytes"
        const val KEY_TOTAL_BYTES = "total_bytes"
        const val KEY_RESULT_SHA256 = "result_sha256"
        const val KEY_RESULT_VERSION_NAME = "result_version_name"
        const val KEY_RESULT_VERSION_CODE = "result_version_code"
        const val KEY_RESULT_ERROR = "result_error"
        const val KEY_RESULT_VERIFY_ERROR = "result_verify_error"

        fun enqueue(context: Context, asset: ReleaseAsset, wifiOnly: Boolean) {
            val request = OneTimeWorkRequestBuilder<UpdateDownloadWorker>()
                .setInputData(
                    workDataOf(
                        KEY_NAME to asset.name,
                        KEY_URL to asset.downloadUrl,
                        KEY_SIZE_BYTES to asset.sizeBytes,
                        KEY_SHA256 to asset.sha256,
                        KEY_SHA256_URL to asset.sha256AssetUrl,
                        KEY_WIFI_ONLY to wifiOnly
                    )
                )
                .build()
            WorkManager.getInstance(context)
                .enqueueUniqueWork(UNIQUE_WORK_NAME, ExistingWorkPolicy.REPLACE, request)
        }
    }
}
