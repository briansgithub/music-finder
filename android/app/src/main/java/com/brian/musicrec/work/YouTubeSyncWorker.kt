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
import com.brian.musicrec.core.engine.LocalEngine
import com.brian.musicrec.core.engine.normalizeKey
import com.brian.musicrec.sync.YouTubeAutoSync
import com.brian.musicrec.sync.YouTubeExporter
import java.io.IOException
import java.util.concurrent.TimeUnit

/**
 * Background YouTube auto-sync. Runs ~10 s after any rating/playlist change (debounced), whenever
 * connectivity comes back, and every 6 hours as a safety net (which also continues a first big
 * sync that hit the daily YouTube quota).
 */
class YouTubeSyncWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {
    override suspend fun doWork(): Result {
        val prefs = applicationContext.getSharedPreferences("musicfinder", Context.MODE_PRIVATE)
        if (!YouTubeSyncRunner.enabled(prefs)) return Result.success()
        return when (val auth = YouTubeExporter.authorize(applicationContext)) {
            is YouTubeExporter.AuthResult.Authorized -> try {
                val rep = YouTubeSyncRunner.runOnce(applicationContext, auth.accessToken)
                if (rep.authFailed) YouTubeSyncRunner.saveStatus(prefs, "YouTube needs permission again: open Settings → YouTube → Sync now")
                Result.success()
            } catch (e: IOException) {
                DebugLog.error("YouTubeSyncWorker network failure", e)
                Result.retry()
            } catch (e: Exception) {
                DebugLog.error("YouTubeSyncWorker failed", e)
                YouTubeSyncRunner.saveStatus(prefs, "YouTube sync failed: ${e.message}")
                Result.success()
            }
            else -> {
                // Needs interactive consent; the app will ask next time Settings → Sync now is used.
                YouTubeSyncRunner.saveStatus(prefs, "YouTube needs permission again: open Settings → YouTube → Sync now")
                Result.success()
            }
        }
    }

    companion object {
        private const val PERIODIC = "musicfinder_youtube_sync"
        private const val SOON = "musicfinder_youtube_sync_soon"

        private val netConstraint = Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()

        fun schedule(ctx: Context, enabled: Boolean) {
            val wm = WorkManager.getInstance(ctx.applicationContext)
            if (!enabled) {
                wm.cancelUniqueWork(PERIODIC)
                wm.cancelUniqueWork(SOON)
                return
            }
            val req = PeriodicWorkRequestBuilder<YouTubeSyncWorker>(6, TimeUnit.HOURS)
                .setConstraints(netConstraint)
                .build()
            wm.enqueueUniquePeriodicWork(PERIODIC, ExistingPeriodicWorkPolicy.KEEP, req)
        }

        /** Debounced: every call pushes the run back, so a burst of ratings becomes one sync. */
        fun enqueueSoon(ctx: Context, delaySec: Long = 10) {
            val prefs = ctx.getSharedPreferences("musicfinder", Context.MODE_PRIVATE)
            if (!YouTubeSyncRunner.enabled(prefs)) return
            val req = OneTimeWorkRequestBuilder<YouTubeSyncWorker>()
                .setConstraints(netConstraint)
                .setInitialDelay(delaySec, TimeUnit.SECONDS)
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
                .build()
            WorkManager.getInstance(ctx.applicationContext).enqueueUniqueWork(SOON, ExistingWorkPolicy.REPLACE, req)
        }
    }
}

/** Gathers what Music Finder currently says should be on YouTube and runs [YouTubeAutoSync]. */
object YouTubeSyncRunner {
    private const val RESOLVE_BUDGET = 15
    private val lock = Any()

    fun enabled(prefs: android.content.SharedPreferences): Boolean =
        prefs.getBoolean("yt_auto_sync", false) &&
            prefs.getBoolean("yt_export_connected", false) &&
            !prefs.getBoolean("use_remote", false)

    fun saveStatus(prefs: android.content.SharedPreferences, text: String) {
        prefs.edit()
            .putString("yt_sync_last_report", text)
            .putLong("yt_sync_last_at", System.currentTimeMillis())
            .apply()
    }

    fun runOnce(ctx: Context, token: String): YouTubeAutoSync.Report = synchronized(lock) {
        val prefs = ctx.getSharedPreferences("musicfinder", Context.MODE_PRIVATE)
        val includeLikes = prefs.getBoolean("yt_sync_include_likes", true)
        val syncPlaylists = prefs.getBoolean("yt_sync_playlists", true)
        val engine = LocalEngineHolder.get(ctx)
        val local = collect(engine, if (includeLikes) setOf("love", "like") else setOf("love"), syncPlaylists)
        val rep = YouTubeAutoSync.run(
            api = YouTubeExporter.HttpApi(token),
            store = engine.store,
            desiredLiked = local.liked,
            playlists = local.playlists,
            linkPlaylist = { bid, yt -> engine.linkBucketYouTubePlaylist(bid, yt) },
            unresolved = local.unresolved,
        )
        DebugLog.info("YouTube auto-sync: $rep")
        saveStatus(prefs, rep.toString())
        rep
    }

    data class LocalState(val liked: Set<String>, val playlists: List<YouTubeAutoSync.LocalPlaylist>, val unresolved: Int)

    fun collect(engine: LocalEngine, likeRatings: Set<String>, syncPlaylists: Boolean): LocalState {
        var budget = RESOLVE_BUDGET
        var unresolved = 0
        fun vidFor(artist: String, title: String, known: String, deezerId: String = ""): String {
            if (known.length == 11) return known
            val offline = engine.resolver.resolve(artist, title, "", allowNetworkLookup = false)
            if (offline.ok && offline.videoId.length == 11) return offline.videoId
            if (budget > 0) {
                budget--
                val online = runCatching {
                    engine.resolver.resolve(artist, title, "", allowNetworkLookup = true, deezerTrackId = deezerId)
                }.getOrNull()
                if (online != null && online.ok && online.videoId.length == 11) return online.videoId
            }
            return ""
        }

        // Latest decisive judgment per song (Skip / Not now don't change whether it's liked).
        val decisive = HashMap<String, Pair<String, Double>>()
        for (r in engine.store.ratings(100_000)) {
            if (r.rating !in setOf("love", "like", "meh", "dislike")) continue
            val prev = decisive[r.key]
            if (prev == null || r.createdAt > prev.second) decisive[r.key] = r.rating to r.createdAt
        }
        val positiveKeys = decisive.filterValues { it.first in likeRatings }.keys
        val recByKey = engine.ratedHistory(null, 100_000).associateBy { normalizeKey(it.rec.artist, it.rec.title) }
        val liked = LinkedHashSet<String>()
        for (k in positiveKeys) {
            val rec = recByKey[k]?.rec ?: continue
            val vid = vidFor(rec.artist, rec.title, rec.videoId, rec.deezerTrackId)
            if (vid.isEmpty()) unresolved++ else liked += vid
        }

        val playlists = ArrayList<YouTubeAutoSync.LocalPlaylist>()
        if (syncPlaylists) {
            for (b in engine.listBuckets(includeSocial = false)) {
                val row = b.bucket
                if (row.kind != "friends" && row.kind != "playlist") continue
                val vids = LinkedHashSet<String>()
                for (t in engine.bucketTracks(row.id)) {
                    val vid = vidFor(t.rec.artist, t.rec.title, t.rec.videoId, t.rec.deezerTrackId)
                    if (vid.isEmpty()) unresolved++ else vids += vid
                }
                val history = HashSet<String>(vids)
                for (e in engine.store.bucketEntries(row.id)) {
                    val v = e.videoId.takeIf { it.length == 11 }
                        ?: engine.resolver.resolve(e.artist, e.title, "", allowNetworkLookup = false).videoId
                    if (v.length == 11) history += v
                }
                val title = if (row.kind == "friends") "Friends · Music Finder" else row.name
                playlists += YouTubeAutoSync.LocalPlaylist(row.id, title, row.ytPlaylistId, vids, history)
            }
        }
        return LocalState(liked, playlists, unresolved)
    }
}
