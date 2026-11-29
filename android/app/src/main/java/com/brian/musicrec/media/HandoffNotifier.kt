package com.brian.musicrec.media

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.brian.musicrec.MainActivity
import com.brian.musicrec.R
import com.brian.musicrec.core.Recommendation

/**
 * Posts a compact Quick-Rate notification whenever playback hands off to YouTube Music,
 * so the user can Love / Like / Dislike / Skip→Next right from the notification shade
 * without constantly task-switching back to Music Finder.
 */
object HandoffNotifier {
    const val CHANNEL_ID = "ytm_handoff"
    const val NOTIF_ID = 4102

    fun ensureChannel(ctx: Context) {
        val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (nm.getNotificationChannel(CHANNEL_ID) != null) return
        val ch = NotificationChannel(
            CHANNEL_ID,
            "YouTube Music Quick Rate",
            NotificationManager.IMPORTANCE_LOW,
        ).apply {
            description = "Quickly rate tracks you hand off to YouTube Music"
            setShowBadge(false)
        }
        nm.createNotificationChannel(ch)
    }

    fun canPost(ctx: Context): Boolean {
        if (Build.VERSION.SDK_INT >= 33) {
            return ContextCompat.checkSelfPermission(ctx, Manifest.permission.POST_NOTIFICATIONS) ==
                PackageManager.PERMISSION_GRANTED
        }
        return true
    }

    fun show(ctx: Context, rec: Recommendation, autoAdvanceYtm: Boolean = true) {
        if (!canPost(ctx)) return
        ensureChannel(ctx)

        fun actionPending(action: String, reqCode: Int): PendingIntent {
            val intent = Intent(ctx, QuickRateReceiver::class.java).apply {
                this.action = action
                putExtra(QuickRateReceiver.EXTRA_ARTIST, rec.artist)
                putExtra(QuickRateReceiver.EXTRA_TITLE, rec.title)
                putExtra(QuickRateReceiver.EXTRA_LANE, rec.lane)
                putExtra(QuickRateReceiver.EXTRA_CLUSTER, rec.cluster)
                putExtra(QuickRateReceiver.EXTRA_CONFIDENCE, rec.confidence)
                putExtra(QuickRateReceiver.EXTRA_AUTO_ADVANCE, autoAdvanceYtm)
            }
            return PendingIntent.getBroadcast(
                ctx, reqCode, intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
        }

        val openApp = PendingIntent.getActivity(
            ctx, 100,
            Intent(ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        val subtitle = buildString {
            append(rec.artist)
            if (rec.matchLabel.isNotEmpty()) append(" · ").append(rec.matchLabel)
        }

        val notif = NotificationCompat.Builder(ctx, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_launcher_monochrome)
            .setContentTitle(rec.title)
            .setContentText(subtitle)
            .setContentIntent(openApp)
            .setOngoing(false)
            .setAutoCancel(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .addAction(0, "Love", actionPending(QuickRateReceiver.ACTION_LOVE, 101))
            .addAction(0, "Like", actionPending(QuickRateReceiver.ACTION_LIKE, 102))
            .addAction(0, "Dislike", actionPending(QuickRateReceiver.ACTION_DISLIKE, 103))
            .addAction(0, "Skip → Next", actionPending(QuickRateReceiver.ACTION_SKIP_NEXT, 104))
            .build()

        runCatching { NotificationManagerCompat.from(ctx).notify(NOTIF_ID, notif) }
    }

    fun cancel(ctx: Context) {
        runCatching { NotificationManagerCompat.from(ctx).cancel(NOTIF_ID) }
    }
}
