package com.brian.musicrec.media

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/** Handles Previous (Undo) / Play-Pause / Next (Skip) buttons in the notification shade media player. */
class PreviewControlReceiver : BroadcastReceiver() {
    companion object {
        const val ACTION_PREV = "com.brian.musicrec.PREVIEW_PREV"
        const val ACTION_PLAY_PAUSE = "com.brian.musicrec.PREVIEW_PLAY_PAUSE"
        const val ACTION_NEXT = "com.brian.musicrec.PREVIEW_NEXT"

        @Volatile var activePlayer: PreviewPlayer? = null
    }

    override fun onReceive(context: Context, intent: Intent) {
        val player = activePlayer ?: return
        when (intent.action) {
            ACTION_PREV -> player.triggerPrevious()
            ACTION_PLAY_PAUSE -> player.triggerPlayPause()
            ACTION_NEXT -> player.triggerNext()
        }
    }
}
