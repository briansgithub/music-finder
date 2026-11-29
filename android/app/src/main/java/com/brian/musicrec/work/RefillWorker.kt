package com.brian.musicrec.work

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.brian.musicrec.BuildConfig
import com.brian.musicrec.core.DebugLog
import com.brian.musicrec.core.LocalEngineHolder
import java.util.concurrent.TimeUnit

/**
 * Periodic polite background refill & tag/artwork enrichment via WorkManager.
 * Runs only when connected + battery not low, strictly behind RequestQueue rate limits.
 */
class RefillWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {
    override suspend fun doWork(): Result {
        val prefs = applicationContext.getSharedPreferences("musicfinder", Context.MODE_PRIVATE)
        if (!prefs.getBoolean("auto_refill", true) || prefs.getBoolean("use_remote", false)) {
            return Result.success()
        }
        return try {
            val engine = LocalEngineHolder.get(applicationContext)
            val key = prefs.getString("lastfm_api_key", "")?.takeIf { it.isNotBlank() } ?: BuildConfig.LASTFM_API_KEY
            engine.lastfmApiKey = key
            val rep = engine.refill(maxNew = 80, enableExtendedSources = true)
            val enriched = engine.enrichPoolBatch(limit = 20)
            DebugLog.info("RefillWorker: +${rep.added()} candidates, enriched=$enriched")
            Result.success()
        } catch (e: Exception) {
            DebugLog.error("RefillWorker failed", e)
            Result.retry()
        }
    }

    companion object {
        private const val WORK_NAME = "musicfinder_periodic_refill"

        fun schedule(ctx: Context, enabled: Boolean) {
            val wm = WorkManager.getInstance(ctx.applicationContext)
            if (!enabled) {
                wm.cancelUniqueWork(WORK_NAME)
                return
            }
            val constraints = Constraints.Builder()
                .setRequiredNetworkType(NetworkType.CONNECTED)
                .setRequiresBatteryNotLow(true)
                .build()
            val req = PeriodicWorkRequestBuilder<RefillWorker>(12, TimeUnit.HOURS)
                .setConstraints(constraints)
                .build()
            wm.enqueueUniquePeriodicWork(WORK_NAME, ExistingPeriodicWorkPolicy.KEEP, req)
        }
    }
}
