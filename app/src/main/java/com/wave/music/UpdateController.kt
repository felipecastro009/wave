package com.wave.music

import android.content.Context
import android.content.Intent
import android.net.Uri
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.io.File
import java.text.DateFormat
import java.util.Date

internal enum class UpdateUiErrorKind {
    OFFLINE,
    METERED_BLOCKED,
    HASH_MISMATCH,
    SIGNATURE_MISMATCH,
    INSUFFICIENT_STORAGE,
    MISSING_CHECKSUM,
    DOWNGRADE_BLOCKED,
    PACKAGE_MISMATCH,
    CHECK_FAILED,
    DOWNLOAD_FAILED
}

internal sealed interface UpdateUiState {
    data object Idle : UpdateUiState
    data object Checking : UpdateUiState
    data object UpToDate : UpdateUiState
    data class Available(val release: UpdateCheckResult.UpdateAvailable) : UpdateUiState
    data class NeedsInstallPermission(val release: UpdateCheckResult.UpdateAvailable) : UpdateUiState
    data class Downloading(
        val release: UpdateCheckResult.UpdateAvailable,
        val bytesDownloaded: Long,
        val totalBytes: Long,
        val isMetered: Boolean
    ) : UpdateUiState

    data class Verifying(
        val release: UpdateCheckResult.UpdateAvailable,
        val sha256Prefix: String?
    ) : UpdateUiState

    data class ReadyToInstall(
        val release: UpdateCheckResult.UpdateAvailable,
        val apkFile: File,
        val sha256: String,
        val versionName: String,
        val versionCode: Long
    ) : UpdateUiState

    data class Error(
        val release: UpdateCheckResult.UpdateAvailable?,
        val kind: UpdateUiErrorKind
    ) : UpdateUiState
}

internal data class UpdatePrefs(
    val autoCheckEnabled: Boolean = true,
    val wifiOnly: Boolean = false,
    val lastCheckedAtMillis: Long = 0L,
    val dismissedTag: String? = null
)

internal object UpdateController {
    private const val PREFS_NAME = "wave_updater_prefs"
    private const val KEY_AUTO_CHECK = "auto_check_enabled"
    private const val KEY_WIFI_ONLY = "wifi_only"
    private const val KEY_LAST_CHECKED = "last_checked_at_ms"
    private const val KEY_DISMISSED_TAG = "dismissed_tag"
    internal const val AUTO_CHECK_INTERVAL_MS = 24L * 60L * 60L * 1000L

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var downloadJob: Job? = null
    private var initialized = false

    private val _prefs = MutableStateFlow(UpdatePrefs())
    val prefs = _prefs.asStateFlow()

    private val _state = MutableStateFlow<UpdateUiState>(UpdateUiState.Idle)
    val state = _state.asStateFlow()

    private val _availableRelease = MutableStateFlow<UpdateCheckResult.UpdateAvailable?>(null)
    val availableRelease = _availableRelease.asStateFlow()

    private val _sheetVisible = MutableStateFlow(false)
    val sheetVisible = _sheetVisible.asStateFlow()

    internal fun shouldShowHomeBadge(
        release: UpdateCheckResult.UpdateAvailable?,
        dismissedTag: String?
    ): Boolean = release != null && release.tag != dismissedTag

    internal fun formatShortHash(sha256: String?): String? {
        val clean = sha256?.trim()?.lowercase() ?: return null
        if (clean.length < 12) return clean
        return "${clean.take(6)}…${clean.takeLast(6)}"
    }

    internal fun formatMegabytes(bytes: Long): String {
        if (bytes <= 0L) return "0 MB"
        val mb = bytes / (1024.0 * 1024.0)
        // A no-break space holds the number to its unit: wrapped onto its own line, a bare
        // "MB" reads as a stray label, and in Arabic the unit is what tells the size apart.
        return String.format(java.util.Locale.getDefault(), "%.1f\u00A0MB", mb)
    }

    /**
     * The channel belongs to the build, not to a switch: a prerelease install (its version name
     * carries a `-suffix`) follows prereleases, and a stable install follows stables. The setting
     * this replaces could be switched off on a beta build, and then the app reported "you are on
     * the latest version" forever — every published tag has been a prerelease, so nothing older
     * than the installed build was ever offered.
     */
    internal fun followsPrereleases(versionName: String = BuildConfig.VERSION_NAME): Boolean =
        versionName.substringBefore('+').contains('-')

    internal fun formatLastChecked(millis: Long): String? {
        if (millis <= 0L) return null
        return runCatching {
            DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(millis))
        }.getOrNull()
    }

    fun init(context: Context) {
        if (initialized) return
        initialized = true
        val sp = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        _prefs.value = UpdatePrefs(
            autoCheckEnabled = sp.getBoolean(KEY_AUTO_CHECK, true),
            wifiOnly = sp.getBoolean(KEY_WIFI_ONLY, false),
            lastCheckedAtMillis = sp.getLong(KEY_LAST_CHECKED, 0L),
            dismissedTag = sp.getString(KEY_DISMISSED_TAG, null)
        )
    }

    private fun savePrefs(context: Context, updated: UpdatePrefs) {
        _prefs.value = updated
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_AUTO_CHECK, updated.autoCheckEnabled)
            .putBoolean(KEY_WIFI_ONLY, updated.wifiOnly)
            .putLong(KEY_LAST_CHECKED, updated.lastCheckedAtMillis)
            .putString(KEY_DISMISSED_TAG, updated.dismissedTag)
            .apply()
    }

    fun setAutoCheckEnabled(context: Context, enabled: Boolean) {
        init(context)
        savePrefs(context, _prefs.value.copy(autoCheckEnabled = enabled))
    }

    fun setWifiOnly(context: Context, enabled: Boolean) {
        init(context)
        savePrefs(context, _prefs.value.copy(wifiOnly = enabled))
    }

    fun maybeAutoCheck(context: Context) {
        init(context)
        val current = _prefs.value
        if (!current.autoCheckEnabled) return
        if (WaveOfflineNetwork.enabled) return
        val elapsed = System.currentTimeMillis() - current.lastCheckedAtMillis
        if (current.lastCheckedAtMillis > 0L && elapsed < AUTO_CHECK_INTERVAL_MS) return
        checkNow(context, openSheetOnAvailable = false)
    }

    fun checkNow(context: Context, openSheetOnAvailable: Boolean = true) {
        init(context)
        if (_state.value is UpdateUiState.Checking) return
        if (WaveOfflineNetwork.enabled) {
            if (openSheetOnAvailable) {
                _state.value = UpdateUiState.Error(_availableRelease.value, UpdateUiErrorKind.OFFLINE)
                _sheetVisible.value = true
            }
            return
        }
        val appContext = context.applicationContext
        val stagedReady = _state.value is UpdateUiState.ReadyToInstall
        _state.value = UpdateUiState.Checking
        scope.launch {
            val result = UpdateChecker.checkLatest(
                currentVersion = BuildConfig.VERSION_NAME,
                includePrerelease = followsPrereleases()
            )
            savePrefs(appContext, _prefs.value.copy(lastCheckedAtMillis = System.currentTimeMillis()))
            when (result) {
                is UpdateCheckResult.UpdateAvailable -> {
                    _availableRelease.value = result
                    _state.value = UpdateUiState.Available(result)
                    if (openSheetOnAvailable) _sheetVisible.value = true
                }
                is UpdateCheckResult.UpToDate -> {
                    _availableRelease.value = null
                    // Nothing newer exists, so any staged APK is stale: reclaim the cache.
                    if (!stagedReady) {
                        UpdateDownloader.discardPendingUpdates(appContext.cacheDir)
                    }
                    _state.value = UpdateUiState.UpToDate
                }
                UpdateCheckResult.Error -> {
                    _state.value = UpdateUiState.Error(_availableRelease.value, UpdateUiErrorKind.CHECK_FAILED)
                    if (openSheetOnAvailable) _sheetVisible.value = true
                }
            }
        }
    }

    fun openAvailableSheet() {
        val release = _availableRelease.value ?: return
        val current = _state.value
        if (current !is UpdateUiState.Downloading &&
            current !is UpdateUiState.Verifying &&
            current !is UpdateUiState.ReadyToInstall &&
            current !is UpdateUiState.NeedsInstallPermission
        ) {
            _state.value = UpdateUiState.Available(release)
        }
        _sheetVisible.value = true
    }

    fun dismissSheet(markBadgeDismissed: Boolean = false) {
        _sheetVisible.value = false
        if (markBadgeDismissed) {
            val tag = _availableRelease.value?.tag ?: return
            _prefs.value = _prefs.value.copy(dismissedTag = tag)
        }
    }

    fun dismissBadge(context: Context) {
        init(context)
        val tag = _availableRelease.value?.tag ?: return
        savePrefs(context, _prefs.value.copy(dismissedTag = tag))
        _sheetVisible.value = false
    }

    /**
     * Leaves a finished flow back at rest for hosts that draw the state inline, where closing the
     * card must not hide a sheet that is not there. A download, a verification or an APK waiting to
     * install stays put: those are in-flight work, not a message to dismiss.
     */
    fun clearTransientState() {
        val current = _state.value
        if (current is UpdateUiState.Downloading ||
            current is UpdateUiState.Verifying ||
            current is UpdateUiState.ReadyToInstall
        ) {
            return
        }
        val release = _availableRelease.value
        _state.value = if (release != null) UpdateUiState.Available(release) else UpdateUiState.Idle
    }

    fun startUpdateFlow(
        context: Context,
        release: UpdateCheckResult.UpdateAvailable,
        inAppEnabled: Boolean = BuildConfig.IN_APP_UPDATER_ENABLED
    ) {
        init(context)
        val asset = release.asset
        if (!inAppEnabled || asset == null) {
            openGitHub(context, release.url)
            return
        }
        if (WaveOfflineNetwork.enabled) {
            _state.value = UpdateUiState.Error(release, UpdateUiErrorKind.OFFLINE)
            _sheetVisible.value = true
            return
        }
        if (!UpdateInstaller.canRequestPackageInstalls(context)) {
            _state.value = UpdateUiState.NeedsInstallPermission(release)
            _sheetVisible.value = true
            return
        }
        startDownload(context.applicationContext, release, asset)
    }

    fun openInstallPermissionSettings(context: Context) {
        try {
            context.startActivity(UpdateInstaller.createInstallPermissionIntent(context))
        } catch (_: Exception) {
        }
    }

    fun onAppResumed(context: Context) {
        init(context)
        val waiting = _state.value as? UpdateUiState.NeedsInstallPermission ?: return
        if (UpdateInstaller.canRequestPackageInstalls(context)) {
            val asset = waiting.release.asset ?: return
            startDownload(context.applicationContext, waiting.release, asset)
        }
    }

    private fun startDownload(
        appContext: Context,
        release: UpdateCheckResult.UpdateAvailable,
        asset: ReleaseAsset
    ) {
        downloadJob?.cancel()
        val metered = UpdateDownloader.isMeteredConnection(appContext)
        _state.value = UpdateUiState.Downloading(
            release = release,
            bytesDownloaded = 0L,
            totalBytes = asset.sizeBytes,
            isMetered = metered
        )
        _sheetVisible.value = true
        downloadJob = scope.launch {
            val outcome = UpdateDownloader.downloadAndVerify(
                context = appContext,
                asset = asset,
                wifiOnly = _prefs.value.wifiOnly,
                onProgress = { done, total ->
                    val current = _state.value
                    if (current is UpdateUiState.Downloading) {
                        _state.value = current.copy(
                            bytesDownloaded = done,
                            totalBytes = total.coerceAtLeast(1L)
                        )
                        if (total > 0L && done >= total) {
                            _state.value = UpdateUiState.Verifying(
                                release = release,
                                sha256Prefix = formatShortHash(asset.sha256)
                            )
                        }
                    }
                }
            )
            when (outcome) {
                is UpdateDownloadResult.Ready -> {
                    _state.value = UpdateUiState.ReadyToInstall(
                        release = release,
                        apkFile = outcome.apkFile,
                        sha256 = outcome.sha256,
                        versionName = outcome.versionName.ifBlank { release.tag.removePrefix("v") },
                        versionCode = outcome.versionCode
                    )
                }
                UpdateDownloadResult.Cancelled -> {
                    _state.value = UpdateUiState.Available(release)
                }
                is UpdateDownloadResult.Failed -> {
                    _state.value = UpdateUiState.Error(
                        release = release,
                        kind = mapError(outcome.error, outcome.verifyError)
                    )
                }
            }
        }
    }

    internal fun mapError(
        error: UpdateDownloadError,
        verifyError: UpdateVerifyError?
    ): UpdateUiErrorKind = when (error) {
        UpdateDownloadError.OFFLINE -> UpdateUiErrorKind.OFFLINE
        UpdateDownloadError.METERED_BLOCKED -> UpdateUiErrorKind.METERED_BLOCKED
        UpdateDownloadError.INSUFFICIENT_STORAGE -> UpdateUiErrorKind.INSUFFICIENT_STORAGE
        UpdateDownloadError.MISSING_CHECKSUM -> UpdateUiErrorKind.MISSING_CHECKSUM
        UpdateDownloadError.VERIFY_FAILED -> when (verifyError) {
            UpdateVerifyError.SIGNATURE_MISMATCH -> UpdateUiErrorKind.SIGNATURE_MISMATCH
            UpdateVerifyError.DOWNGRADE_BLOCKED -> UpdateUiErrorKind.DOWNGRADE_BLOCKED
            UpdateVerifyError.PACKAGE_MISMATCH -> UpdateUiErrorKind.PACKAGE_MISMATCH
            else -> UpdateUiErrorKind.HASH_MISMATCH
        }
        else -> UpdateUiErrorKind.DOWNLOAD_FAILED
    }

    fun cancelDownload(context: Context) {
        downloadJob?.cancel()
        downloadJob = null
        UpdateDownloader.discardPendingUpdates(context.applicationContext.cacheDir)
        val release = _availableRelease.value
        _state.value = if (release != null) UpdateUiState.Available(release) else UpdateUiState.Idle
    }

    fun discardPending(context: Context) {
        downloadJob?.cancel()
        downloadJob = null
        UpdateDownloader.discardPendingUpdates(context.applicationContext.cacheDir)
        val release = _availableRelease.value
        _state.value = if (release != null) UpdateUiState.Available(release) else UpdateUiState.Idle
        _sheetVisible.value = false
    }

    /**
     * The installer is the one place where a file we verified becomes an app, and
     * `UpdateInstaller.createInstallIntent` only checks that the file sits inside the updates
     * directory. That left the verified hash unenforced at the boundary that actually matters, so the
     * APK is checked again here against the hash held by `ReadyToInstall` immediately before launch.
     * On any mismatch the staged file is wiped and the existing failure state is shown.
     */
    fun installNow(context: Context, apkFile: File) {
        if (!UpdateInstaller.canRequestPackageInstalls(context)) {
            val release = _availableRelease.value ?: return
            _state.value = UpdateUiState.NeedsInstallPermission(release)
            return
        }
        val ready = _state.value as? UpdateUiState.ReadyToInstall ?: return
        val staged = runCatching { ready.apkFile.canonicalFile }.getOrNull()
        val candidate = runCatching { apkFile.canonicalFile }.getOrNull()
        if (staged == null || candidate == null || staged != candidate) {
            rejectStagedInstall(context, ready, UpdateVerifyError.HASH_MISMATCH)
            return
        }
        // `expectedSizeBytes` is 0 because the UI state does not keep the asset size; the SHA-256
        // comparison below covers the content and the signature/version checks follow it.
        val verified = UpdateVerifier.verifyApk(
            context = context,
            apkFile = apkFile,
            expectedSha256 = ready.sha256,
            expectedSizeBytes = 0L
        )
        if (verified !is UpdateVerifyResult.Valid) {
            rejectStagedInstall(context, ready, (verified as UpdateVerifyResult.Invalid).reason)
            return
        }
        if (verified.versionCode != ready.versionCode) {
            rejectStagedInstall(context, ready, UpdateVerifyError.INVALID_ARCHIVE)
            return
        }
        val launched = UpdateInstaller.launchInstaller(context, apkFile)
        if (!launched) {
            _state.value = UpdateUiState.Error(ready.release, UpdateUiErrorKind.DOWNLOAD_FAILED)
        }
    }

    private fun rejectStagedInstall(
        context: Context,
        ready: UpdateUiState.ReadyToInstall,
        reason: UpdateVerifyError
    ) {
        UpdateDownloader.discardPendingUpdates(context.applicationContext.cacheDir)
        _state.value = UpdateUiState.Error(
            ready.release,
            mapError(UpdateDownloadError.VERIFY_FAILED, reason)
        )
    }

    fun openGitHub(context: Context, rawUrl: String) {
        val safe = UpdateChecker.safeReleaseUrl(rawUrl)
        try {
            context.startActivity(
                Intent(Intent.ACTION_VIEW, Uri.parse(safe)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
        } catch (_: Exception) {
        }
    }
}
