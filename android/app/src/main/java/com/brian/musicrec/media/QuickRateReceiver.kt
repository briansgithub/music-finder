package com.brian.musicrec.media

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.brian.musicrec.core.DebugLog
import com.brian.musicrec.core.LocalEngineHolder
import com.brian.musicrec.core.YtmHandoff
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/** Handles Love / Like / Dislike / Skip→Next taps from the YTM Quick-Rate notification. */
class QuickRateReceiver : BroadcastReceiver() {
    companion object {
        const val ACTION_LOVE = "com.brian.musicrec.QUICK_LOVE"
        const val ACTION_LIKE = "com.brian.musicrec.QUICK_LIKE"
        const val ACTION_DISLIKE = "com.brian.musicrec.QUICK_DISLIKE"
        const val ACTION_SKIP_NEXT = "com.brian.musicrec.QUICK_SKIP_NEXT"

        const val EXTRA_ARTIST = "artist"
        const val EXTRA_TITLE = "title"
        const val EXTRA_LANE = "lane"
        const val EXTRA_CLUSTER = "cluster"
        const val EXTRA_CONFIDENCE = "confidence"
        const val EXTRA_AUTO_ADVANCE = "auto_advance"

        /** Notified when the notification rates a track so the open ViewModel can refresh. */
        @Volatile var onRatedFromNotification: (() -> Unit)? = null
    }

    override fun onReceive(context: Context, intent: Intent) {
        val rating = when (intent.action) {
            ACTION_LOVE -> "love"
            ACTION_LIKE -> "like"
            ACTION_DISLIKE -> "dislike"
            ACTION_SKIP_NEXT -> "skip"
            else -> return
        }
        val artist = intent.getStringExtra(EXTRA_ARTIST).orEmpty()
        val title = intent.getStringExtra(EXTRA_TITLE).orEmpty()
        if (artist.isBlank() || title.isBlank()) return
        val lane = intent.getStringExtra(EXTRA_LANE).orEmpty()
        val cluster = intent.getStringExtra(EXTRA_CLUSTER).orEmpty()
        val conf = intent.getDoubleExtra(EXTRA_CONFIDENCE, 0.0)
        val autoAdvance = intent.getBooleanExtra(EXTRA_AUTO_ADVANCE, true)

        val pending = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                val engine = LocalEngineHolder.get(context)
                engine.rate(artist, title, rating, lane, cluster, conf)
                DebugLog.info("quick-rate notification: $rating $artist – $title")
                com.brian.musicrec.work.YouTubeSyncWorker.enqueueSoon(context)
                val shouldOpenNext = intent.action == ACTION_SKIP_NEXT || autoAdvance
                if (shouldOpenNext) {
                    val prefs = context.getSharedPreferences("musicfinder", Context.MODE_PRIVATE)
                    val prefLane = prefs.getString("lane", "auto") ?: "auto"
                    val next = engine.next(prefLane, engine.dials().enabledGenres)
                    if (next != null) {
                        HandoffNotifier.show(context, next, autoAdvance)
                        if (intent.action == ACTION_SKIP_NEXT) {
                            YtmHandoff.open(context, next)
                        }
                    } else {
                        HandoffNotifier.cancel(context)
                    }
                } else {
                    HandoffNotifier.cancel(context)
                }
                onRatedFromNotification?.invoke()
            } catch (e: Exception) {
                DebugLog.error("quick-rate failed", e)
            } finally {
                pending.finish()
            }
        }
    }
}
