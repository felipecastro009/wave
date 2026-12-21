package com.wave.music

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel

/** Drains the persistent outbox after the app process is gone. Room remains the source of truth. */
internal class SyncDrainWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {
    override suspend fun doWork(): Result {
        val context = applicationContext
        if (WaveOfflineNetwork.enabled || context.getSharedPreferences("home_preferences", 0)
                .getBoolean("offline_only_mode", false)
        ) return Result.retry()
        val legacyFavorites = context.getSharedPreferences("library", 0)
            .getStringSet(
                "saved",
                if (BuildConfig.YTM_PILOT) emptySet() else setOf("horizonte", "mostarda", "artist-acustico", "neon-0")
            ).orEmpty().map { typedLibraryKey(it, Catalog.records) }.toSet()
        val db = LocalLibrary.get(context, legacyFavorites)
        val session = WaveYtmSessions.get(context.noBackupFilesDir)
        session.loadDeferred()
        if (session.syncAuthorization() == null) return Result.success()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val controller = SyncController(
            scope = scope,
            dao = db.syncDao(),
            accountScope = session.cacheScopeFlow,
            signedIn = session.signedIn,
            autoSyncEnabled = { account ->
                SyncPreferences.autoDecision(context.getSharedPreferences("home_preferences", 0), account) == true
            },
            session = session,
            historyEnabled = { account ->
                SyncPreferences.historyEnabled(context.getSharedPreferences("home_preferences", 0), account)
            }
        )
        return try {
            controller.reconcileLocalPlaylists()
            controller.drainDue()
            Result.success()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            Result.retry()
        } finally {
            scope.cancel()
        }
    }

    companion object {
        private const val PERIODIC_WORK = "wave-sync-drain-periodic"
        private const val ONE_SHOT_WORK = "wave-sync-drain-once"
        private val networkConstraint = Constraints.Builder()
            .setRequiredNetworkType(NetworkType.CONNECTED)
            .build()

        fun ensureScheduled(context: Context) {
            runCatching {
                val request = PeriodicWorkRequestBuilder<SyncDrainWorker>(15, TimeUnit.MINUTES)
                    .setConstraints(networkConstraint)
                    .build()
                WorkManager.getInstance(context).enqueueUniquePeriodicWork(
                    PERIODIC_WORK,
                    ExistingPeriodicWorkPolicy.KEEP,
                    request
                )
            }
        }

        fun cancel(context: Context) {
            runCatching {
                val manager = WorkManager.getInstance(context)
                manager.cancelUniqueWork(ONE_SHOT_WORK)
                manager.cancelUniqueWork(PERIODIC_WORK)
            }
        }

        fun requestOneShot(context: Context) {
            runCatching {
                val request = OneTimeWorkRequestBuilder<SyncDrainWorker>()
                    .setConstraints(networkConstraint)
                    .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
                    .build()
                WorkManager.getInstance(context).enqueueUniqueWork(
                    ONE_SHOT_WORK,
                    ExistingWorkPolicy.KEEP,
                    request
                )
            }
        }
    }
}
