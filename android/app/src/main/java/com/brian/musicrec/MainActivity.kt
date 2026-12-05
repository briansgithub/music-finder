package com.brian.musicrec

import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.runtime.mutableStateOf
import com.brian.musicrec.ui.MusicrecApp
import com.brian.musicrec.ui.RecViewModel

class MainActivity : ComponentActivity() {
    private val viewModel: RecViewModel by viewModels()
    private val incomingShare = mutableStateOf<Pair<String, String>?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
        )
        captureShareIntent(intent)
        setContent {
            MusicrecApp(
                vm = viewModel,
                incomingShare = incomingShare.value,
                onShareConsumed = { incomingShare.value = null },
            )
        }
    }

    override fun onStop() {
        super.onStop()
        viewModel.flushSyncOnBackground()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        captureShareIntent(intent)
    }

    private fun captureShareIntent(intent: Intent?) {
        if (intent?.action != Intent.ACTION_SEND || intent.type != "text/plain") return
        val text = intent.getStringExtra(Intent.EXTRA_TEXT).orEmpty().trim()
        val subject = intent.getStringExtra(Intent.EXTRA_SUBJECT).orEmpty().trim()
        if (text.isNotEmpty()) {
            incomingShare.value = text to subject
        }
    }
}
