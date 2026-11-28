package com.brian.musicrec.work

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
import com.brian.musicrec.core.DebugLog
import com.brian.musicrec.core.LocalEngineHolder
import com.brian.musicrec.sync.GoogleDriveSync
import java.util.concurrent.TimeUnit

/**
 * Background two-way Google Drive `appDataFolder` sync (plus optional visible Drive backup).
 * Runs both as an immediate one-shot flush when changes are pending on app background/offline
 * recovery, and as a periodic safety net every 6 hours.
 */
class SyncWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {
    override suspend fun doWork(): Result {
        val prefs = applicationContext.getSharedPreferences("musicfinder", Context.MODE_PRIVATE)
        if (!prefs.getBoolean("google_sync_enabled", false) || prefs.getBoolean("use_remote", false)) {
            return Result.success()
        }
        val visibleEnabled = prefs.getBoolean("visible_drive_backup", false)
        return when (val auth = GoogleDriveSync.authorize(applicationContext, includeVisibleDrive = visibleEnabled)) {
            is GoogleDriveSync.AuthResult.Authorized -> try {
                val engine = LocalEngineHolder.get(applicationContext)
                val settings = mapOf(
                    "discovery_bias" to prefs.getFloat("discovery_bias", 0.5f).toString(),
                    "fresh_min_confidence" to prefs.getFloat("fresh_min_confidence", 0.70f).toString(),
                    "fresh_expand_90" to prefs.getBoolean("fresh_expand_90", false).toString(),
                    "previews_enabled" to prefs.getBoolean("previews_enabled", true).toString(),
                    "auto_play_preview" to prefs.getBoolean("auto_play_preview", false).toString(),
                    "quick_rate_notif" to prefs.getBoolean("quick_rate_notif", true).toString(),
                    "auto_refill" to prefs.getBoolean("auto_refill", true).toString(),
                )
                val ts = prefs.getLong("settings_updated_at", 0L) / 1000.0
                val out = GoogleDriveSync.syncNow(auth.accessToken, engine, settings, ts)
                val nowMs = System.currentTimeMillis()
                val lastVis = prefs.getLong("visible_drive_last_at", 0L)
                if (visibleEnabled && nowMs - lastVis >= 5 * 60 * 1000L) {
                    runCatching {
                        GoogleDriveSync.backupVisiblePosterityFolder(auth.accessToken, engine, settings, ts)
                        prefs.edit().putLong("visible_drive_last_at", nowMs).apply()
                    }.onFailure { DebugLog.error("SyncWorker visible backup failed", it) }
                }
                prefs.edit()
                    .putLong("google_sync_last_at", out.syncedAtMs)
                    .putBoolean("google_sync_dirty", false)
                    .apply { if (out.email.isNotBlank()) putString("google_sync_email", out.email) }
                    .apply()
                DebugLog.info("SyncWorker: synced cleanly (${out.uploadedBytes} B)")
                Result.success()
            } catch (e: Exception) {
                DebugLog.error("SyncWorker failed", e)
                Result.retry()
            }
            else -> Result.success() // Needs interactive consent — wait for app foreground
        }
    }

    companion object {
        private const val PERIODIC_WORK_NAME = "musicfinder_google_sync"
        private const val FLUSH_WORK_NAME = "musicfinder_google_sync_flush"

        fun schedule(ctx: Context, enabled: Boolean) {
            val wm = WorkManager.getInstance(ctx.applicationContext)
            if (!enabled) {
                wm.cancelUniqueWork(PERIODIC_WORK_NAME)
                wm.cancelUniqueWork(FLUSH_WORK_NAME)
                return
            }
            val constraints = Constraints.Builder()
                .setRequiredNetworkType(NetworkType.CONNECTED)
                .build()
            val req = PeriodicWorkRequestBuilder<SyncWorker>(6, TimeUnit.HOURS)
                .setConstraints(constraints)
                .build()
            wm.enqueueUniquePeriodicWork(PERIODIC_WORK_NAME, ExistingPeriodicWorkPolicy.KEEP, req)
        }

        /** Enqueue an immediate background sync that runs as soon as network connectivity is available. */
        fun enqueueImmediateFlush(ctx: Context) {
            val wm = WorkManager.getInstance(ctx.applicationContext)
            val constraints = Constraints.Builder()
                .setRequiredNetworkType(NetworkType.CONNECTED)
                .build()
            val req = OneTimeWorkRequestBuilder<SyncWorker>()
                .setConstraints(constraints)
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
                .build()
            wm.enqueueUniqueWork(FLUSH_WORK_NAME, ExistingWorkPolicy.REPLACE, req)
        }
    }
}
