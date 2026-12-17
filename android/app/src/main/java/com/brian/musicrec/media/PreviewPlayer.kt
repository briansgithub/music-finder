package com.brian.musicrec.media

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.drawable.Icon
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaMetadata
import android.media.MediaPlayer
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.os.Build
import androidx.core.content.ContextCompat
import com.brian.musicrec.MainActivity
import com.brian.musicrec.R
import com.brian.musicrec.core.DebugLog
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * Legal 30-second preview player (Deezer / iTunes official preview URLs ONLY) with:
 *  - Preloaded disk cache + standby pre-prepared MediaPlayer for instant skip/meh/undo playback.
 *  - Android MediaSession + AudioFocus + Bluetooth AVRCP controls:
 *      Play/Pause → toggle preview
 *      Next       → Meh + advance to preloaded next preview
 *      Previous   → Undo + replay previous cached preview
 *  - Hard-blocks any YouTube / googlevideo URL so YouTube audio is NEVER streamed in-app.
 */
class PreviewPlayer(
    private val context: Context,
    private val scope: CoroutineScope,
) {
    enum class StandbySlot { PERSONAL, RANDOM }

    private data class StandbyEntry(val key: String, val player: MediaPlayer)

    data class TrackInfo(
        val key: String,
        val artist: String,
        val title: String,
        val album: String = "",
        val artworkUrl: String = "",
    )

    data class State(
        val playingKey: String = "",
        val activeTrack: TrackInfo? = null,
        val isPlaying: Boolean = false,
        val isLoading: Boolean = false,
        val progress: Float = 0f,
        val positionMs: Int = 0,
        val durationMs: Int = 30_000,
        val error: String = "",
        val preloadedKeys: Set<String> = emptySet(),
    )

    companion object {
        private const val PREVIEW_CHANNEL_ID = "preview_playback"
        private const val PREVIEW_NOTIF_ID = 4103
        private const val SUPPORTED_ACTIONS: Long =
            PlaybackState.ACTION_PLAY or
                PlaybackState.ACTION_PAUSE or
                PlaybackState.ACTION_PLAY_PAUSE or
                PlaybackState.ACTION_SKIP_TO_NEXT or
                PlaybackState.ACTION_SKIP_TO_PREVIOUS or
                PlaybackState.ACTION_SEEK_TO or
                PlaybackState.ACTION_STOP

        fun clampSeekMs(fraction: Float, durationMs: Int): Int {
            val dur = durationMs.coerceAtLeast(1)
            return (fraction.coerceIn(0f, 1f) * dur).toInt().coerceIn(0, dur)
        }

        fun formatTimeMs(ms: Int): String {
            val totalSec = (ms.coerceAtLeast(0) + 500) / 1000
            val m = totalSec / 60
            val s = totalSec % 60
            return "$m:${"%02d".format(s)}"
        }

        private val BLOCKED_HOST_SUBSTRINGS = listOf(
            "youtube.com", "youtu.be", "googlevideo.com", "ytimg.com",
        )

        /** Strictly guards against ever playing or caching YouTube audio in-app. */
        fun isAllowedPreviewUrl(url: String): Boolean {
            val u = url.trim().lowercase()
            if (!u.startsWith("https://") && !u.startsWith("http://")) return false
            val host = u.substringAfter("://").substringBefore('/').substringBefore('?')
            return BLOCKED_HOST_SUBSTRINGS.none { it in host }
        }
    }

    /** Wired by RecViewModel for Bluetooth / lock-screen transport actions. */
    var onBluetoothPlayPause: ((shouldPlay: Boolean) -> Unit)? = null
    var onBluetoothNext: (() -> Unit)? = null
    var onBluetoothPrevious: (() -> Unit)? = null

    val cache = PreviewCache(File(context.cacheDir, "previews"))

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state.asStateFlow()

    private val playerLock = Any()
    private var player: MediaPlayer? = null
    private var activeTrack: TrackInfo? = null
    private val standbyPlayers = java.util.EnumMap<StandbySlot, StandbyEntry>(StandbySlot::class.java)
    private var progressJob: Job? = null
    private var playJob: Job? = null
    private var artJob: Job? = null
    private val artCache = LinkedHashMap<String, Bitmap>()
    private val artHttp = OkHttpClient.Builder().connectTimeout(5, TimeUnit.SECONDS).readTimeout(8, TimeUnit.SECONDS).build()

    internal fun triggerPlayPause() {
        val cur = _state.value
        if (cur.isPlaying) {
            pause(keepSessionActive = true)
            onBluetoothPlayPause?.invoke(false)
        } else if (cur.playingKey.isNotEmpty() && player != null) {
            resumeCurrent()
        } else {
            onBluetoothPlayPause?.invoke(true)
        }
    }

    internal fun triggerNext() {
        DebugLog.info("media control: NEXT → skip")
        onBluetoothNext?.invoke()
    }

    internal fun triggerPrevious() {
        DebugLog.info("media control: PREVIOUS → undo")
        onBluetoothPrevious?.invoke()
    }

    private val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private var hasAudioFocus = false
    private var noisyRegistered = false
    private var mediaSession: MediaSession? = null

    private val audioAttrs = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_MEDIA)
        .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
        .build()

    private val focusListener = AudioManager.OnAudioFocusChangeListener { change ->
        when (change) {
            AudioManager.AUDIOFOCUS_LOSS -> pause(keepSessionActive = false)
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> pause(keepSessionActive = true)
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> synchronized(playerLock) {
                runCatching { player?.setVolume(0.25f, 0.25f) }
            }
            AudioManager.AUDIOFOCUS_GAIN -> synchronized(playerLock) {
                runCatching { player?.setVolume(1.0f, 1.0f) }
            }
        }
    }

    private val focusRequest = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
        .setAudioAttributes(audioAttrs)
        .setOnAudioFocusChangeListener(focusListener)
        .build()

    private val noisyReceiver = object : BroadcastReceiver() {
        override fun onReceive(ctx: Context?, intent: Intent?) {
            if (intent?.action == AudioManager.ACTION_AUDIO_BECOMING_NOISY) {
                pause(keepSessionActive = true)
            }
        }
    }

    private fun ensureSession(): MediaSession {
        mediaSession?.let { return it }
        val session = MediaSession(context.applicationContext, "MusicFinderPreview").apply {
            setCallback(object : MediaSession.Callback() {
                override fun onPlay() {
                    DebugLog.info("BT media control: PLAY")
                    val cur = _state.value
                    if (cur.playingKey.isNotEmpty() && !cur.isPlaying && player != null) {
                        resumeCurrent()
                    } else {
                        onBluetoothPlayPause?.invoke(true)
                    }
                }

                override fun onPause() {
                    DebugLog.info("BT media control: PAUSE")
                    pause(keepSessionActive = true)
                    onBluetoothPlayPause?.invoke(false)
                }

                override fun onSkipToNext() {
                    DebugLog.info("BT media control: NEXT → skip")
                    onBluetoothNext?.invoke()
                }

                override fun onSkipToPrevious() {
                    DebugLog.info("BT media control: PREVIOUS → undo")
                    onBluetoothPrevious?.invoke()
                }

                override fun onSeekTo(pos: Long) {
                    seekToMs(pos)
                }

                override fun onStop() {
                    DebugLog.info("BT media control: STOP")
                    stop(releaseSession = true)
                }
            })
        }
        mediaSession = session
        return session
    }

    /** Seek within the active 30-second preview (supports in-card slider & notification shade scrub bar). */
    fun seekToFraction(fraction: Float) {
        val dur = _state.value.durationMs.coerceAtLeast(1_000)
        seekToMs(clampSeekMs(fraction, dur).toLong())
    }

    fun seekToMs(posMs: Long) {
        val (clamped, dur, playing) = synchronized(playerLock) {
            val mp = player ?: return
            val d = runCatching { mp.duration }.getOrDefault(_state.value.durationMs).coerceAtLeast(1_000)
            val target = posMs.toInt().coerceIn(0, d)
            runCatching { mp.seekTo(target) }
            val p = runCatching { mp.isPlaying }.getOrDefault(false)
            Triple(target, d, p)
        }
        _state.value = _state.value.copy(
            positionMs = clamped,
            durationMs = dur,
            progress = clamped.toFloat() / dur.toFloat(),
        )
        updatePlaybackState(
            if (playing) PlaybackState.STATE_PLAYING else PlaybackState.STATE_PAUSED,
            clamped.toLong(),
        )
    }

    /** True while a preview is actively playing or loading (used for seamless continuous auditioning). */
    fun isActivelyPlaying(): Boolean = _state.value.let { it.isPlaying || it.isLoading }

    /** True if the preview audio for [key] is already cached on local disk or pre-prepared in standby. */
    fun isPreloaded(key: String): Boolean = synchronized(playerLock) {
        standbyPlayers.values.any { it.key == key }
    } || cache.get(key) != null

    /**
     * Prepare a standby [MediaPlayer] for [slot] directly from the local disk cache (zero network;
     * call on IO thread) so switching to [key] starts playback immediately (< 5 ms).
     */
    fun prepareStandbyFromCache(key: String, slot: StandbySlot): Boolean {
        synchronized(playerLock) {
            if (standbyPlayers[slot]?.key == key) return true
        }
        val file = cache.get(key) ?: return false
        val mp = runCatching {
            MediaPlayer().apply {
                setAudioAttributes(audioAttrs)
                setDataSource(file.absolutePath)
                prepare()
            }
        }.onFailure { DebugLog.error("standby prepare failed for $key ($slot)", it) }.getOrNull() ?: return false
        synchronized(playerLock) {
            releasePlayerLocked(standbyPlayers.remove(slot)?.player)
            standbyPlayers[slot] = StandbyEntry(key, mp)
        }
        _state.value = _state.value.copy(preloadedKeys = _state.value.preloadedKeys + key)
        DebugLog.info("preview standby ready [$slot]: $key (${file.length() / 1024} KB)")
        return true
    }

    /**
     * Preload a track's 30s preview onto local disk (call on IO thread).
     * When [prepareStandby] is true, also pre-prepares a standby MediaPlayer in [standbySlot] so
     * switching to [key] starts playback immediately (< 5 ms).
     */
    fun preload(
        key: String,
        url: String,
        prepareStandby: Boolean = false,
        standbySlot: StandbySlot = StandbySlot.PERSONAL,
    ): Boolean {
        if (!isAllowedPreviewUrl(url)) return false
        cache.getOrFetch(key, url) ?: return false
        _state.value = _state.value.copy(preloadedKeys = _state.value.preloadedKeys + key)
        if (!prepareStandby) return true
        return prepareStandbyFromCache(key, standbySlot)
    }

    /** Preload using the first downloadable URL from [urls] (fallback cascade). */
    fun preloadAny(
        key: String,
        urls: List<String>,
        prepareStandby: Boolean = false,
        standbySlot: StandbySlot = StandbySlot.PERSONAL,
    ): Boolean {
        for (url in urls) {
            if (url.isNotBlank() && preload(key, url, prepareStandby, standbySlot)) return true
        }
        return false
    }

    /**
     * Play (or toggle) a track's 30s preview. Uses pre-prepared standby MediaPlayer first,
     * then local disk cache, then tries [url] and every fallback URL from [resolveUrls] / [resolveUrl].
     */
    fun play(
        track: TrackInfo,
        url: String = "",
        resolveUrl: (suspend () -> String?)? = null,
        resolveUrls: (suspend () -> List<String>)? = null,
        toggleIfSame: Boolean = true,
    ) {
        val cur = _state.value
        if (toggleIfSame && cur.playingKey == track.key && player != null) {
            if (cur.isPlaying) {
                pause(keepSessionActive = true)
            } else {
                resumeCurrent()
            }
            return
        }

        // Fast path: promote pre-prepared standby MediaPlayer (from either Personal or Random slot) with zero buffering!
        val promoted: MediaPlayer? = synchronized(playerLock) {
            val match = standbyPlayers.entries.firstOrNull { it.value.key == track.key }
            if (match != null) {
                standbyPlayers.remove(match.key)
                match.value.player
            } else null
        }

        playJob?.cancel()
        if (promoted != null) {
            DebugLog.info("preview instant start (standby hit): ${track.artist} – ${track.title}")
            activatePlayer(track, promoted)
            return
        }

        // Stop previous audio immediately while keeping MediaSession alive so Bluetooth stays bound.
        stopCurrentOnly()
        activeTrack = track
        ensureSession()
        _state.value = _state.value.copy(
            playingKey = track.key,
            activeTrack = track,
            isPlaying = false,
            isLoading = true,
            progress = 0f,
            positionMs = 0,
            error = "",
        )
        updateSessionMetadata(track, 30_000, artCache[track.artworkUrl])
        updatePlaybackState(PlaybackState.STATE_BUFFERING, 0L)

        playJob = scope.launch {
            val localFile: File? = withContext(Dispatchers.IO) {
                cache.get(track.key)?.let { return@withContext it }
                val tried = LinkedHashSet<String>()
                if (url.isNotBlank() && isAllowedPreviewUrl(url) && tried.add(url)) {
                    cache.getOrFetch(track.key, url)?.let { return@withContext it }
                }
                val candidates = buildList {
                    resolveUrls?.invoke()?.let { addAll(it) }
                    resolveUrl?.invoke()?.takeIf { it.isNotBlank() }?.let { add(it) }
                }
                for (cand in candidates) {
                    if (cand.isBlank() || !tried.add(cand) || !isAllowedPreviewUrl(cand)) continue
                    cache.getOrFetch(track.key, cand)?.let { return@withContext it }
                }
                null
            }
            if (!isActive || activeTrack?.key != track.key) return@launch
            if (localFile == null) {
                val blocked = url.isNotBlank() && !isAllowedPreviewUrl(url)
                _state.value = _state.value.copy(
                    playingKey = "",
                    activeTrack = track,
                    isPlaying = false,
                    isLoading = false,
                    error = if (blocked) "Preview URL blocked (YouTube audio is never streamed in-app)" else "No 30s preview available",
                )
                updatePlaybackState(PlaybackState.STATE_PAUSED, 0L)
                return@launch
            }
            val mp = withContext(Dispatchers.IO) {
                runCatching {
                    MediaPlayer().apply {
                        setAudioAttributes(audioAttrs)
                        setDataSource(localFile.absolutePath)
                        prepare()
                    }
                }.getOrNull()
            }
            if (!isActive || activeTrack?.key != track.key) {
                mp?.let { runCatching { it.release() } }
                return@launch
            }
            if (mp == null) {
                _state.value = _state.value.copy(
                    playingKey = "",
                    activeTrack = track,
                    isPlaying = false,
                    isLoading = false,
                    error = "Preview decode failed",
                )
                updatePlaybackState(PlaybackState.STATE_PAUSED, 0L)
                return@launch
            }
            activatePlayer(track, mp)
        }
    }

    private fun activatePlayer(track: TrackInfo, mp: MediaPlayer) {
        requestAudioFocus()
        registerNoisy()
        val dur = runCatching { mp.duration }.getOrDefault(30_000).coerceAtLeast(1_000)
        mp.setOnCompletionListener {
            progressJob?.cancel()
            runCatching { it.seekTo(0) }
            _state.value = _state.value.copy(playingKey = track.key, activeTrack = track, isPlaying = false, isLoading = false, progress = 0f, positionMs = 0)
            // Keep MediaSession active in PAUSED so BT Next (meh) / Prev (undo) / Play (replay) still work!
            updatePlaybackState(PlaybackState.STATE_PAUSED, 0L)
            postMediaNotification(track, isPlaying = false, art = artCache[track.artworkUrl])
        }
        mp.setOnErrorListener { _, what, extra ->
            progressJob?.cancel()
            _state.value = _state.value.copy(playingKey = "", activeTrack = track, isPlaying = false, isLoading = false, error = "Preview error ($what/$extra)")
            updatePlaybackState(PlaybackState.STATE_PAUSED, 0L)
            true
        }
        synchronized(playerLock) {
            releasePlayerLocked(player)
            player = mp
            activeTrack = track
        }
        runCatching { mp.start() }
        _state.value = _state.value.copy(
            playingKey = track.key,
            activeTrack = track,
            isPlaying = true,
            isLoading = false,
            progress = 0f,
            positionMs = 0,
            durationMs = dur,
            error = "",
            preloadedKeys = _state.value.preloadedKeys + track.key,
        )
        val session = ensureSession()
        PreviewControlReceiver.activePlayer = this
        session.isActive = true
        val cachedArt = artCache[track.artworkUrl]
        updateSessionMetadata(track, dur, cachedArt)
        updatePlaybackState(PlaybackState.STATE_PLAYING, 0L)
        postMediaNotification(track, isPlaying = true, art = cachedArt)
        if (cachedArt == null && track.artworkUrl.isNotBlank()) {
            loadArtworkForMediaControls(track, dur)
        }
        startProgressLoop(track.key)
    }

    private fun loadArtworkForMediaControls(track: TrackInfo, dur: Int) {
        artJob?.cancel()
        artJob = scope.launch(Dispatchers.IO) {
            val bmp = runCatching {
                val req = Request.Builder().url(track.artworkUrl).get().build()
                artHttp.newCall(req).execute().use { res ->
                    if (!res.isSuccessful) null
                    else res.body?.bytes()?.let { bytes -> BitmapFactory.decodeByteArray(bytes, 0, bytes.size) }
                }
            }.getOrNull() ?: return@launch
            withContext(Dispatchers.Main) {
                artCache[track.artworkUrl] = bmp
                while (artCache.size > 8) artCache.remove(artCache.keys.first())
                if (activeTrack?.key == track.key && mediaSession?.isActive == true) {
                    updateSessionMetadata(track, dur, bmp)
                    postMediaNotification(track, isPlaying = _state.value.isPlaying, art = bmp)
                }
            }
        }
    }

    private fun resumeCurrent() {
        val track = activeTrack ?: return
        val pos = synchronized(playerLock) {
            val mp = player ?: return
            requestAudioFocus()
            registerNoisy()
            runCatching { mp.start() }
            runCatching { mp.currentPosition }.getOrDefault(0).toLong()
        }
        _state.value = _state.value.copy(playingKey = track.key, activeTrack = track, isPlaying = true, isLoading = false)
        PreviewControlReceiver.activePlayer = this
        ensureSession().isActive = true
        updatePlaybackState(PlaybackState.STATE_PLAYING, pos)
        postMediaNotification(track, isPlaying = true, art = artCache[track.artworkUrl])
        startProgressLoop(track.key)
    }

    fun pause(keepSessionActive: Boolean = true) {
        progressJob?.cancel()
        val pos = synchronized(playerLock) {
            val mp = player
            if (mp != null) {
                runCatching { if (mp.isPlaying) mp.pause() }
                runCatching { mp.currentPosition }.getOrDefault(0).toLong()
            } else 0L
        }
        _state.value = _state.value.copy(isPlaying = false, isLoading = false)
        if (keepSessionActive && mediaSession != null) {
            updatePlaybackState(PlaybackState.STATE_PAUSED, pos)
            activeTrack?.let { postMediaNotification(it, isPlaying = false, art = artCache[it.artworkUrl]) }
        } else {
            deactivateSession()
        }
    }

    private fun stopCurrentOnly() {
        progressJob?.cancel()
        progressJob = null
        synchronized(playerLock) {
            releasePlayerLocked(player)
            player = null
        }
    }

    fun stop(releaseSession: Boolean = false) {
        playJob?.cancel()
        playJob = null
        stopCurrentOnly()
        activeTrack = null
        _state.value = _state.value.copy(
            playingKey = "",
            activeTrack = null,
            isPlaying = false,
            isLoading = false,
            progress = 0f,
            positionMs = 0,
            error = "",
        )
        if (releaseSession) {
            deactivateSession()
        } else if (mediaSession?.isActive == true) {
            updatePlaybackState(PlaybackState.STATE_PAUSED, 0L)
        }
    }

    fun clearStandby(slot: StandbySlot? = null) {
        synchronized(playerLock) {
            if (slot == null) {
                standbyPlayers.values.forEach { releasePlayerLocked(it.player) }
                standbyPlayers.clear()
            } else {
                releasePlayerLocked(standbyPlayers.remove(slot)?.player)
            }
        }
    }

    fun release() {
        artJob?.cancel()
        if (PreviewControlReceiver.activePlayer === this) PreviewControlReceiver.activePlayer = null
        stop(releaseSession = true)
        clearStandby()
        unregisterNoisy()
        mediaSession?.release()
        mediaSession = null
    }

    private fun deactivateSession() {
        artJob?.cancel()
        abandonAudioFocus()
        unregisterNoisy()
        mediaSession?.let {
            updatePlaybackState(PlaybackState.STATE_STOPPED, 0L)
            it.isActive = false
        }
        cancelMediaNotification()
    }

    private fun requestAudioFocus() {
        if (hasAudioFocus) return
        val res = runCatching { audioManager.requestAudioFocus(focusRequest) }.getOrDefault(AudioManager.AUDIOFOCUS_REQUEST_FAILED)
        hasAudioFocus = res == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
    }

    private fun abandonAudioFocus() {
        if (!hasAudioFocus) return
        runCatching { audioManager.abandonAudioFocusRequest(focusRequest) }
        hasAudioFocus = false
    }

    private fun registerNoisy() {
        if (noisyRegistered) return
        runCatching {
            val filter = IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY)
            if (Build.VERSION.SDK_INT >= 33) {
                context.registerReceiver(noisyReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
            } else {
                context.registerReceiver(noisyReceiver, filter)
            }
            noisyRegistered = true
        }
    }

    private fun unregisterNoisy() {
        if (!noisyRegistered) return
        runCatching { context.unregisterReceiver(noisyReceiver) }
        noisyRegistered = false
    }

    private fun updateSessionMetadata(track: TrackInfo, durationMs: Int, art: Bitmap? = null) {
        val s = mediaSession ?: return
        val builder = MediaMetadata.Builder()
            .putString(MediaMetadata.METADATA_KEY_TITLE, track.title)
            .putString(MediaMetadata.METADATA_KEY_ARTIST, track.artist)
            .putString(MediaMetadata.METADATA_KEY_ALBUM, track.album.ifEmpty { "Music Finder 30s Preview" })
            .putLong(MediaMetadata.METADATA_KEY_DURATION, durationMs.toLong())
        if (art != null) {
            builder.putBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART, art)
            builder.putBitmap(MediaMetadata.METADATA_KEY_ART, art)
        }
        s.setMetadata(builder.build())
    }

    private fun updatePlaybackState(state: Int, positionMs: Long) {
        val s = mediaSession ?: return
        val speed = if (state == PlaybackState.STATE_PLAYING) 1.0f else 0.0f
        val pb = PlaybackState.Builder()
            .setActions(SUPPORTED_ACTIONS)
            .setState(state, positionMs, speed)
            .build()
        s.setPlaybackState(pb)
    }

    private fun postMediaNotification(track: TrackInfo, isPlaying: Boolean, art: Bitmap? = null) {
        val session = mediaSession ?: return
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) return
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (nm.getNotificationChannel(PREVIEW_CHANNEL_ID) == null) {
            nm.createNotificationChannel(
                NotificationChannel(PREVIEW_CHANNEL_ID, "Now Playing (30s Preview)", NotificationManager.IMPORTANCE_LOW).apply {
                    description = "Notification shade media player and Bluetooth controls"
                    setShowBadge(false)
                },
            )
        }
        fun mediaAction(actionName: String, reqCode: Int, iconRes: Int, label: String): Notification.Action {
            val pi = PendingIntent.getBroadcast(
                context,
                reqCode,
                Intent(context, PreviewControlReceiver::class.java).setAction(actionName),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
            return Notification.Action.Builder(Icon.createWithResource(context, iconRes), label, pi).build()
        }
        val openApp = PendingIntent.getActivity(
            context, 200,
            Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val builder = Notification.Builder(context, PREVIEW_CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_launcher_monochrome)
            .setContentTitle(track.title)
            .setContentText(track.artist)
            .setSubText(track.album.ifEmpty { "30s Preview" })
            .setContentIntent(openApp)
            .setOngoing(isPlaying)
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .setCategory(Notification.CATEGORY_TRANSPORT)
            .addAction(mediaAction(PreviewControlReceiver.ACTION_PREV, 201, android.R.drawable.ic_media_previous, "Undo"))
            .addAction(
                mediaAction(
                    PreviewControlReceiver.ACTION_PLAY_PAUSE,
                    202,
                    if (isPlaying) android.R.drawable.ic_media_pause else android.R.drawable.ic_media_play,
                    if (isPlaying) "Pause" else "Play",
                ),
            )
            .addAction(mediaAction(PreviewControlReceiver.ACTION_NEXT, 203, android.R.drawable.ic_media_next, "Skip"))
            .setStyle(
                Notification.MediaStyle()
                    .setMediaSession(session.sessionToken)
                    .setShowActionsInCompactView(0, 1, 2),
            )
        if (art != null) builder.setLargeIcon(art)
        runCatching { nm.notify(PREVIEW_NOTIF_ID, builder.build()) }
    }

    private fun cancelMediaNotification() {
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        runCatching { nm.cancel(PREVIEW_NOTIF_ID) }
    }

    private fun startProgressLoop(key: String) {
        progressJob?.cancel()
        progressJob = scope.launch(Dispatchers.Main) {
            while (isActive) {
                val (playing, pos, dur) = synchronized(playerLock) {
                    val mp = player ?: return@launch
                    val p = runCatching { mp.isPlaying }.getOrDefault(false)
                    val d = runCatching { mp.duration }.getOrDefault(30_000).coerceAtLeast(1)
                    val cur = runCatching { mp.currentPosition }.getOrDefault(0).coerceIn(0, d)
                    Triple(p, cur, d)
                }
                if (!playing) break
                _state.value = _state.value.copy(
                    playingKey = key,
                    isPlaying = true,
                    isLoading = false,
                    progress = pos.toFloat() / dur.toFloat(),
                    positionMs = pos,
                    durationMs = dur,
                )
                delay(200)
            }
        }
    }

    private fun releasePlayerLocked(mp: MediaPlayer?) {
        if (mp == null) return
        runCatching { if (mp.isPlaying) mp.stop() }
        runCatching { mp.release() }
    }
}
