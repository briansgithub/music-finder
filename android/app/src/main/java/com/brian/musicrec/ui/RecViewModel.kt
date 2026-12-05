package com.brian.musicrec.ui

import android.app.Application
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.FileProvider
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.brian.musicrec.BuildConfig
import com.brian.musicrec.core.DebugLog
import com.brian.musicrec.core.DialState
import com.brian.musicrec.core.LocalEngineHolder
import com.brian.musicrec.core.MusicEngine
import com.brian.musicrec.core.OnDeviceMusicEngine
import com.brian.musicrec.core.Recommendation
import com.brian.musicrec.core.RemoteMusicEngine
import com.brian.musicrec.core.YtmHandoff
import com.brian.musicrec.core.engine.Affinity
import com.brian.musicrec.core.engine.ArchiveExporter
import com.brian.musicrec.core.engine.CriteriaPreview
import com.brian.musicrec.core.engine.CriterionStrength
import com.brian.musicrec.core.engine.RecommendationCriteria
import com.brian.musicrec.core.engine.DiscoveryMix
import com.brian.musicrec.core.engine.DiscoveryPick
import com.brian.musicrec.core.engine.DiscoveryTrait
import com.brian.musicrec.core.engine.GenreTaxonomy
import com.brian.musicrec.core.engine.LocalEngine
import com.brian.musicrec.core.engine.SocialPeerRow
import com.brian.musicrec.core.engine.YouTubeLikedClassifier
import com.brian.musicrec.core.engine.normalizeKey
import com.brian.musicrec.media.HandoffNotifier
import com.brian.musicrec.media.PreviewPlayer
import com.brian.musicrec.media.QuickRateReceiver
import com.brian.musicrec.media.ShareParser
import com.brian.musicrec.sync.GoogleDriveSync
import com.brian.musicrec.sync.YouTubeExporter
import com.brian.musicrec.work.RefillWorker
import com.brian.musicrec.work.SyncWorker
import com.brian.musicrec.work.YouTubeSyncRunner
import com.brian.musicrec.work.YouTubeSyncWorker
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.time.LocalDate

private val DEFAULT_CHIPS = listOf(
    "classical", "ragtime", "soundtrack", "game", "electronic",
    "metal", "pop", "jazz", "piano", "ambient", "folk", "vocal",
    "trance", "instrumental",
)

class RecViewModel(app: Application) : AndroidViewModel(app) {
    private val prefs = app.getSharedPreferences("musicfinder", Context.MODE_PRIVATE)
    val previewPlayer = PreviewPlayer(app, viewModelScope)

    var useRemote by mutableStateOf(prefs.getBoolean("use_remote", false))
        private set
    var baseUrl by mutableStateOf(prefs.getString("remote_url", "http://127.0.0.1:8765") ?: "http://127.0.0.1:8765")
    var allowOnlineLookup by mutableStateOf(prefs.getBoolean("online_video_lookup", true))
        private set
    var previewsEnabled by mutableStateOf(prefs.getBoolean("previews_enabled", true))
        private set
    var autoPlayPreview by mutableStateOf(prefs.getBoolean("auto_play_preview", false))
        private set
    var quickRateNotif by mutableStateOf(prefs.getBoolean("quick_rate_notif", true))
        private set
    var autoRefill by mutableStateOf(prefs.getBoolean("auto_refill", true))
        private set
    var discoveryBias by mutableFloatStateOf(prefs.getFloat("discovery_bias", 0.5f))
        private set
    var freshMinConfidence by mutableFloatStateOf(prefs.getFloat("fresh_min_confidence", 0.70f))
        private set
    private var freshExpand90 by mutableStateOf(prefs.getBoolean("fresh_expand_90", false))
        private set
    var lastfmKey by mutableStateOf(
        prefs.getString("lastfm_api_key", "")?.takeIf { it.isNotBlank() } ?: BuildConfig.LASTFM_API_KEY,
    )

    var rec by mutableStateOf<Recommendation?>(null)
    var dials by mutableStateOf(DialState())
    var status by mutableStateOf("Ready")
    var recommendationCriteria by mutableStateOf<RecommendationCriteria?>(null)
        private set
    var releaseRelaxation by mutableStateOf<ReleaseRelaxation?>(null)
        private set

    data class ReleaseRelaxation(val criteria: RecommendationCriteria, val count: Int)

    var discoveryMix by mutableStateOf(DiscoveryMix.OFF)
        private set
    var mixPosition by mutableIntStateOf(0)
        private set

    data class DiscoveryDetour(val anchor: Recommendation, val trait: DiscoveryTrait?, val remaining: Int = 3)

    var discoveryDetour by mutableStateOf<DiscoveryDetour?>(null)
        private set

    var discoveryNotice by mutableStateOf<String?>(null)
        private set

    private data class DiscoveryTurn(val position: Int, val detour: DiscoveryDetour?)
    private val discoveryUndo = LinkedHashMap<String, DiscoveryTurn>()

    var whyOpen by mutableStateOf(false)
    var busy by mutableStateOf(false)
    var engineReachable by mutableStateOf(true)
    var engineInfo by mutableStateOf("")
    var undoDepth by mutableIntStateOf(0)
    var freshExhausted by mutableStateOf<String?>(null)
    var funnelInfo by mutableStateOf("")
    var radioLabel by mutableStateOf("")
    var radioLoading by mutableStateOf(false)

    // Daily Picks, Library, Friends, Share sheet
    var dailyPicks by mutableStateOf<List<Recommendation>>(emptyList())
    var dailyLoading by mutableStateOf(false)
    var historyItems by mutableStateOf<List<LocalEngine.HistoryItem>>(emptyList())
    var historyFilter by mutableStateOf<String?>(null)
    var friendsQueue by mutableStateOf<List<LocalEngine.FriendsCard>>(emptyList())
    var friendsAudition by mutableStateOf<List<LocalEngine.FriendsCard>>(emptyList())
    var friendsStatus by mutableStateOf("")
    var pendingShare by mutableStateOf<ShareParser.ParsedShare?>(null)
    var wildcardLoading by mutableStateOf(false)

    // Google Profile Sync (Drive appDataFolder + optional visible My Drive/Music Finder/ posterity folder)
    var googleSyncEnabled by mutableStateOf(prefs.getBoolean("google_sync_enabled", false))
        private set
    var googleSyncEmail by mutableStateOf(prefs.getString("google_sync_email", "") ?: "")
        private set
    var googleSyncLastAt by mutableStateOf(prefs.getLong("google_sync_last_at", 0L))
        private set
    var googleSyncStatus by mutableStateOf("")
        private set
    var googleSyncBusy by mutableStateOf(false)
        private set
    var googleSyncDirty by mutableStateOf(prefs.getBoolean("google_sync_dirty", false))
        private set
    var googleSyncNeedsCloudSetup by mutableStateOf(false)
        private set
    var visibleDriveBackupEnabled by mutableStateOf(prefs.getBoolean("visible_drive_backup", false))
        private set
    private var lastVisibleDriveBackupMs: Long = prefs.getLong("visible_drive_last_at", 0L)

    // Playlist track removal undo token
    data class PendingRemovalUndo(
        val track: Recommendation,
        val bucketId: String,
        val bucketName: String,
        val previousRating: String,
    )

    // YouTube Liked Songs Importer & Editable Skip List state
    var ytLikedReviewItems by mutableStateOf<List<YouTubeLikedClassifier.ClassifiedVideo>>(emptyList())
        private set
    var ytLikedReviewOpen by mutableStateOf(false)
        private set
    var ytLikedLoading by mutableStateOf(false)
        private set
    var ytLikedProgress by mutableStateOf("")
        private set
    var autoSkippedArtists by mutableStateOf<List<String>>(emptyList())
        private set
    var skipList by mutableStateOf<List<String>>(emptyList())
        private set

    // Taste Buckets (Custom Vibe Playlists, Friends, Social Peers & Blends)
    var activeScope by mutableStateOf<LocalEngine.FeedScope>(LocalEngine.FeedScope.Global)
        private set
    var activeScopeLabel by mutableStateOf("Global")
        private set
    var buckets by mutableStateOf<List<LocalEngine.BucketSummary>>(emptyList())
        private set
    var currentTrackBuckets by mutableStateOf<Map<String, String>>(emptyMap())
        private set
    var socialPeers by mutableStateOf<List<SocialPeerRow>>(emptyList())
        private set
    var socialPeerBuckets by mutableStateOf<Map<String, List<LocalEngine.BucketSummary>>>(emptyMap())
        private set
    var socialDisplayName by mutableStateOf(prefs.getString("social_display_name", "Brian") ?: "Brian")
    var selectedBucketTracks by mutableStateOf<List<LocalEngine.BucketTrack>>(emptyList())
        private set
    var genreCounts by mutableStateOf<Map<String, Int>>(emptyMap())
        private set
    var genreRefilling by mutableStateOf(false)
        private set

    // Instant Random & Radio preloading state
    var randomQueueReadyCount by mutableIntStateOf(0)
        private set
    var radioWarmedForCurrent by mutableStateOf(false)
        private set

    // Official YouTube Data API v3 Export
    var ytConnected by mutableStateOf(prefs.getBoolean("yt_export_connected", false))
        private set
    // Auto-sync replaces the older Love-only auto-push; anyone who had that on is carried over.
    var ytAutoSync by mutableStateOf(prefs.getBoolean("yt_auto_sync", prefs.getBoolean("yt_auto_push_love", false)))
        private set
    var ytSyncIncludeLikes by mutableStateOf(prefs.getBoolean("yt_sync_include_likes", true))
        private set
    var ytSyncPlaylists by mutableStateOf(prefs.getBoolean("yt_sync_playlists", true))
        private set
    var ytSyncLastReport by mutableStateOf(prefs.getString("yt_sync_last_report", "") ?: "")
        private set
    var ytSyncLastAt by mutableStateOf(prefs.getLong("yt_sync_last_at", 0L))
        private set
    var ytPlaylists by mutableStateOf<List<YouTubeExporter.YtPlaylist>>(emptyList())
        private set
    var ytBusy by mutableStateOf(false)
        private set
    var ytStatus by mutableStateOf("")
        private set
    var ytProgressText by mutableStateOf("")
        private set
    private var pendingYtAction: ((String) -> Unit)? = null
    private var pendingVisibleDriveBackup: Boolean = false

    // ---- next-card, Radio, & Random preload pipelines + debounced sync ----
    @Volatile private var prefetched: LocalEngine.Prefetched? = null
    private var prefetchJob: Job? = null
    @Volatile private var prefetchToken = 0L
    private var settleJob: Job? = null
    private var debouncedSyncJob: Job? = null
    private var autoRefillRunning = false
    private val randomQueueLock = Any()
    private val randomQueue = ArrayDeque<LocalEngine.PreparedWildcard>()
    private var randomTopUpJob: Job? = null
    @Volatile private var radioWarmupKey: String = ""
    @Volatile private var radioWarmupRecs: List<Recommendation> = emptyList()
    private var radioWarmupJob: Job? = null

    init {
        LocalEngineHolder.allowNetworkResolve = allowOnlineLookup
        val saved = prefs.getString("enabled_genres", null)
        if (saved != null) dials = dials.copy(enabledGenres = if (saved.isEmpty()) emptyList() else saved.split('\u0001'))
        dials = dials.copy(lane = prefs.getString("lane", "auto") ?: "auto", discoveryBias = discoveryBias.toDouble())
        RefillWorker.schedule(app, autoRefill && !useRemote)
        SyncWorker.schedule(app, googleSyncEnabled && !useRemote)
        if (!prefs.contains("yt_auto_sync") && ytAutoSync) prefs.edit().putBoolean("yt_auto_sync", true).apply()
        YouTubeSyncWorker.schedule(app, ytAutoSync && ytConnected && !useRemote)
        if (googleSyncEnabled && !useRemote) {
            syncNowWithGoogle(silent = true)
        }
        // Bluetooth AVRCP / MediaSession controls while previewing:
        // Play/Pause → toggle current 30s preview, Next → Skip, Previous → Undo.
        previewPlayer.onBluetoothPlayPause = { shouldPlay ->
            viewModelScope.launch {
                val cur = rec ?: return@launch
                if (shouldPlay) startPreview(cur, toggleIfSame = false)
                else previewPlayer.pause(keepSessionActive = true)
            }
        }
        previewPlayer.onBluetoothNext = {
            viewModelScope.launch { rate("skip", forceContinuePreview = true) }
        }
        previewPlayer.onBluetoothPrevious = {
            viewModelScope.launch { undo(forceContinuePreview = true) }
        }
        refreshBucketsAndSocial()
        viewModelScope.launch { restoreSavedScope() }
        refreshSkipList()
        QuickRateReceiver.onRatedFromNotification = { scope, advanced, next ->
            viewModelScope.launch {
                invalidatePrefetch("notification quick-rate")
                markDataDirtyAndSync()
                if (!useRemote && scope == activeScope && advanced && !busy) {
                    previewPlayer.stop(releaseSession = true)
                    discoveryDetour = null
                    discoveryNotice = null
                    rec = next
                    whyOpen = false
                    refreshCurrentTrackBuckets(next)
                    if (next == null) findReleaseRelaxation() else schedulePrefetch()
                } else {
                    schedulePrefetch()
                }
                loadHistory()
            }
        }
    }

    override fun onCleared() {
        previewPlayer.release()
        QuickRateReceiver.onRatedFromNotification = null
        super.onCleared()
    }

    private fun engine(): MusicEngine =
        if (useRemote) RemoteMusicEngine(baseUrl)
        else OnDeviceMusicEngine(localEngine())

    private fun localEngine(): LocalEngine = LocalEngineHolder.get(getApplication()).also {
        it.freshMinConfidence = freshMinConfidence.toDouble()
        it.freshExpandDays = if (freshExpand90) 90 else null
        it.lastfmApiKey = lastfmKey
    }

    private fun persistDials() {
        prefs.edit()
            .putString("lane", dials.lane)
            .apply {
                val e = dials.enabledGenres
                if (e == null) remove("enabled_genres") else putString("enabled_genres", e.joinToString("\u0001"))
            }
            .apply()
    }

    private fun invalidatePrefetch(why: String) {
        if (prefetched != null) DebugLog.info("prefetch dropped: $why")
        prefetched = null
        prefetchToken++
        prefetchJob?.cancel()
        prefetchJob = null
        previewPlayer.clearStandby()
    }

    private fun trackInfoOf(r: Recommendation) = PreviewPlayer.TrackInfo(
        key = normalizeKey(r.artist, r.title),
        artist = r.artist,
        title = r.title,
        album = r.album,
        artworkUrl = r.artworkUrl,
    )

    private fun schedulePrefetch() {
        val current = rec ?: return
        if (useRemote) return
        if (discoveryDetour != null || (discoveryMix != DiscoveryMix.OFF && radioLabel.isEmpty())) {
            scheduleRandomQueueTopUp()
            if (discoveryDetour == null) scheduleRadioWarmup(current)
            return
        }
        prefetchJob?.cancel()
        val lane = dials.lane.ifBlank { "auto" }
        val genres = dials.enabledGenres
        val token = ++prefetchToken
        val forCard = rec
        prefetchJob = viewModelScope.launch(Dispatchers.IO) {
            val e = localEngine()
            val p0 = runCatching { engine().prefetchNext(lane, genres) }
                .onFailure { DebugLog.error("prefetch failed", it) }.getOrNull()
            // Enrich card #1 (artwork, tags, fresh 30s preview URL) before storing it as ready.
            val p = if (p0 != null && allowOnlineLookup) {
                val enriched = runCatching { e.enrichRecommendation(p0.rec) }.getOrNull()
                if (enriched != null) p0.copy(rec = enriched) else p0
            } else p0
            if (token == prefetchToken && rec?.artist == forCard?.artist && rec?.title == forCard?.title) {
                prefetched = p
            }
            // Preload the next 2 upcoming 30-second previews (card #1 pre-prepared in standby,
            // card #2 cached on local disk) so skipping/meh has zero buffering delay.
            if (previewsEnabled && token == prefetchToken) {
                val upcoming = buildList {
                    if (p != null) add(p.rec)
                    val peeked = runCatching { e.peekUpcoming(2, lane, genres) }.getOrDefault(emptyList())
                    for (cand in peeked) {
                        val ck = normalizeKey(cand.artist, cand.title)
                        if (none { normalizeKey(it.artist, it.title) == ck }) add(cand)
                        if (size >= 2) break
                    }
                }
                upcoming.forEachIndexed { idx, up ->
                    if (token != prefetchToken) return@launch
                    val key = normalizeKey(up.artist, up.title)
                    val urls = runCatching { e.freshPreviewUrls(up) }.getOrDefault(emptyList())
                    if (urls.isNotEmpty()) {
                        previewPlayer.preloadAny(key, urls, prepareStandby = (idx == 0))
                    }
                }
            }
            // Priority 2: Warm up top 2 Radio tracks for the currently displayed card.
            if (token == prefetchToken && forCard != null) {
                scheduleRadioWarmup(forCard)
            }
            // Priority 3: Keep 3 Random unexplored wildcards pre-queued + audio-cached.
            if (token == prefetchToken) {
                scheduleRandomQueueTopUp()
            }
        }
    }

    /** Background Priority 2: pre-select & cache 30s audio for the top 2 Radio tracks of [target]. */
    private fun scheduleRadioWarmup(target: Recommendation) {
        if (useRemote) return
        val targetKey = normalizeKey(target.artist, target.title)
        if (radioWarmupKey == targetKey && radioWarmupRecs.isNotEmpty()) {
            radioWarmedForCurrent = true
            return
        }
        radioWarmedForCurrent = false
        radioWarmupJob?.cancel()
        radioWarmupJob = viewModelScope.launch(Dispatchers.IO) {
            val e = localEngine()
            if (allowOnlineLookup && LocalEngineHolder.isOnline(getApplication())) {
                runCatching { e.warmRadioFor(target.artist, target.title, target.tags, target.relatedToArtists, minLocalMatches = 3) }
            }
            val raw = runCatching {
                e.peekRadioFor(target.artist, target.title, target.tags, target.relatedToArtists, count = 2)
            }.getOrDefault(emptyList())
            val enriched = raw.map { r ->
                if (allowOnlineLookup) runCatching { e.enrichRecommendation(r) }.getOrNull() ?: r else r
            }
            if (previewsEnabled) {
                for (r in enriched) {
                    val key = normalizeKey(r.artist, r.title)
                    val urls = runCatching { e.freshPreviewUrls(r) }.getOrDefault(emptyList())
                    if (urls.isNotEmpty()) previewPlayer.preloadAny(key, urls, prepareStandby = false)
                }
            }
            radioWarmupKey = targetKey
            radioWarmupRecs = enriched
            if (rec?.let { normalizeKey(it.artist, it.title) } == targetKey) {
                withContext(Dispatchers.Main) { radioWarmedForCurrent = enriched.isNotEmpty() }
            }
        }
    }

    /** Background Priority 3: keep 3 distinct unexplored Random wildcards fetched, enriched, & audio-cached. */
    private fun scheduleRandomQueueTopUp(targetSize: Int = 3) {
        if (useRemote) return
        if (randomTopUpJob?.isActive == true) return
        randomTopUpJob = viewModelScope.launch(Dispatchers.IO) {
            val e = localEngine()
            while (true) {
                val (sizeNow, exclKeys, exclStyles) = synchronized(randomQueueLock) {
                    Triple(
                        randomQueue.size,
                        randomQueue.map { it.key }.toSet(),
                        randomQueue.map { it.styleLabel }.toSet(),
                    )
                }
                if (sizeNow >= targetSize) break
                val prepared = runCatching { e.prepareWildcard(exclKeys, exclStyles) }.getOrNull() ?: break
                if (previewsEnabled) {
                    val urls = runCatching { e.freshPreviewUrls(prepared.rec) }.getOrDefault(emptyList())
                    if (urls.isNotEmpty()) previewPlayer.preloadAny(prepared.key, urls, prepareStandby = false)
                }
                val newCount = synchronized(randomQueueLock) {
                    if (randomQueue.none { it.key == prepared.key }) randomQueue.addLast(prepared)
                    randomQueue.size
                }
                withContext(Dispatchers.Main) { randomQueueReadyCount = newCount }
                DebugLog.info("random queue topped up ($newCount/$targetSize): ${prepared.rec.artist} – ${prepared.rec.title} (${prepared.styleLabel})")
            }
        }
    }

    private fun refreshCurrentTrackBuckets(target: Recommendation? = rec) {
        if (useRemote || target == null) { currentTrackBuckets = emptyMap(); return }
        val key = normalizeKey(target.artist, target.title)
        viewModelScope.launch(Dispatchers.IO) {
            val m = runCatching { localEngine().bucketsContainingTrack(key) }.getOrDefault(emptyMap())
            withContext(Dispatchers.Main) {
                if (rec?.let { normalizeKey(it.artist, it.title) } == key) currentTrackBuckets = m
            }
        }
    }

    /** Enrich the currently displayed card on-demand (artwork, tags, album, year, 30s preview). */
    private fun enrichCurrentLater(r: Recommendation) {
        if (useRemote || !allowOnlineLookup) return
        if (r.artworkUrl.isNotEmpty() && r.tags.isNotEmpty() && r.previewUrl.isNotEmpty()) return
        viewModelScope.launch {
            val enriched = withContext(Dispatchers.IO) {
                runCatching { localEngine().enrichRecommendation(r) }.getOrNull()
            } ?: return@launch
            if (rec?.artist == r.artist && rec?.title == r.title) {
                rec = enriched
                if (previewsEnabled && autoPlayPreview && previewPlayer.state.value.playingKey.isEmpty() && enriched.previewUrl.isNotEmpty()) {
                    startPreview(enriched, toggleIfSame = false)
                }
            }
        }
    }

    private fun maybeTriggerLowWaterRefill() {
        if (useRemote || !autoRefill || !allowOnlineLookup || autoRefillRunning) return
        if (!LocalEngineHolder.isOnline(getApplication())) return
        autoRefillRunning = true
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val e = localEngine()
                if (e.needsAutoRefill(120)) {
                    val rep = e.refill(maxNew = 60, enableExtendedSources = true)
                    val en = e.enrichPoolBatch(limit = 15)
                    DebugLog.info("auto-refill: +${rep.added()} candidates, enriched=$en")
                } else {
                    // Gently backfill metadata on existing untagged seed candidates in the background.
                    e.enrichPoolBatch(limit = 8)
                }
            } catch (ex: Exception) {
                DebugLog.error("auto-refill failed", ex)
            } finally {
                autoRefillRunning = false
            }
        }
    }

    // ---- Playback (YouTube Music Handoff + Legal 30s Previews + Bluetooth Controls) ----

    fun openInYtm(ctx: Context, target: Recommendation) {
        // Release MediaSession + audio focus immediately so YouTube Music owns Bluetooth controls cleanly.
        previewPlayer.stop(releaseSession = true)
        YtmHandoff.open(ctx, target)
        if (quickRateNotif && !useRemote) {
            HandoffNotifier.show(ctx, target, autoAdvanceYtm = true)
        }
    }

    fun togglePreview(target: Recommendation) {
        if (!previewsEnabled) return
        startPreview(target, toggleIfSame = true)
    }

    private fun startPreview(target: Recommendation, toggleIfSame: Boolean) {
        if (!previewsEnabled) return
        val info = trackInfoOf(target)
        val cachedAlready = previewPlayer.isPreloaded(info.key)
        previewPlayer.play(
            track = info,
            url = if (cachedAlready) "" else target.previewUrl,
            resolveUrls = {
                if (useRemote) listOfNotNull(target.previewUrl.takeIf { it.isNotEmpty() })
                else localEngine().freshPreviewUrls(target)
            },
            toggleIfSame = toggleIfSame,
        )
    }

    fun stopPreview() = previewPlayer.stop(releaseSession = true)

    fun seekPreview(fraction: Float) = previewPlayer.seekToFraction(fraction)

    private suspend fun serveWildcard(): Recommendation? {
        val queued = synchronized(randomQueueLock) {
            randomQueue.removeFirstOrNull().also { randomQueueReadyCount = randomQueue.size }
        }
        return withContext(Dispatchers.IO) {
            val engine = localEngine()
            queued?.let { engine.servePreparedWildcard(it) }
                ?: engine.prepareWildcard()?.let { engine.servePreparedWildcard(it) }
        }
    }

    fun tossRandomSong() = viewModelScope.launch {
        if (useRemote || busy || wildcardLoading) return@launch
        busy = true
        wildcardLoading = true
        try {
            settleJob?.join()
            discoveryDetour = null
            discoveryUndo.clear()
            if (radioLabel.isNotEmpty()) {
                withContext(Dispatchers.IO) { localEngine().clearRadio() }
                radioLabel = ""
                dials = dials.copy(radioSeedLabel = "")
            }
            discoveryNotice = null
            status = "Finding a random track…"
            val r = serveWildcard()
            if (r == null) {
                discoveryNotice = "Couldn't find a new random track right now."
                return@launch
            }
            rec = r
            whyOpen = false
            freshExhausted = null
            refreshCurrentTrackBuckets(r)
            if (previewsEnabled) startPreview(r, toggleIfSame = false)
            if (r.ytmHandoff != "watch") upgradeVideoLater(r)
            status = "Random · ${r.artist} – ${r.title}"
        } catch (e: Exception) {
            DebugLog.error("tossRandomSong failed", e)
            discoveryNotice = "Couldn't find a random track right now."
        } finally {
            wildcardLoading = false
            busy = false
            invalidatePrefetch("random wildcard")
            schedulePrefetch()
        }
    }

    fun startDiscoveryDetour(anchor: Recommendation, trait: DiscoveryTrait? = null) = viewModelScope.launch {
        if (useRemote || busy) return@launch
        settleJob?.join()
        if (busy) return@launch
        discoveryDetour = DiscoveryDetour(anchor, trait)
        discoveryUndo.clear()
        invalidatePrefetch("discovery detour")
        loadNext(forceContinuePreview = previewsEnabled).join()
    }

    fun endDiscoveryDetour() {
        if (busy) return
        discoveryDetour = null
        discoveryUndo.clear()
        invalidatePrefetch("end discovery detour")
        loadNext()
    }

    private fun rememberDiscoveryTurn(r: Recommendation, turn: DiscoveryTurn) {
        discoveryUndo[normalizeKey(r.artist, r.title)] = turn
        while (discoveryUndo.size > LocalEngine.MAX_UNDO) discoveryUndo.remove(discoveryUndo.keys.first())
    }

    private suspend fun nextDiscoverCard(): Pair<Recommendation?, String?> {
        val lane = if (useRemote) dials.lane.ifBlank { "auto" } else "auto"
        val genres = if (useRemote) dials.enabledGenres else null
        var message: String? = null
        val turn = DiscoveryTurn(mixPosition, discoveryDetour)
        val detour = discoveryDetour
        if (detour != null && detour.remaining > 0) {
            val pick = withContext(Dispatchers.IO) {
                val engine = localEngine()
                val anchor = detour.anchor
                val local = engine.nextDiscoveryPick(lane, genres, anchor = anchor, trait = detour.trait)
                if (local != null || detour.trait != null || detour.remaining < 3 || !allowOnlineLookup) local
                else {
                    engine.warmRadioFor(anchor.artist, anchor.title, anchor.tags, anchor.relatedToArtists)
                    engine.nextDiscoveryPick(lane, genres, anchor = anchor)
                }
            }
            if (pick != null) {
                discoveryDetour = detour.copy(remaining = detour.remaining - 1)
                rememberDiscoveryTurn(pick, turn)
                return pick to null
            }
            message = "No more matching tracks for this detour. Back to your feed."
        }
        discoveryDetour = null
        val kind = if (!useRemote && radioLabel.isEmpty()) discoveryMix.picks.getOrNull(mixPosition) else null
        val pick = when {
            kind == null -> null
            kind == DiscoveryPick.WILDCARD -> serveWildcard()
            else -> withContext(Dispatchers.IO) { localEngine().nextDiscoveryPick(lane, genres, kind) }
        }
        val next = pick ?: withContext(Dispatchers.IO) { engine().next(lane, genres) }
        if (next != null && (kind != null || detour != null)) {
            if (kind != null) mixPosition = (mixPosition + 1) % discoveryMix.picks.size
            rememberDiscoveryTurn(next, turn)
            if (pick == null && message == null) {
                message = when (kind) {
                    DiscoveryPick.BRIDGE -> "No shared-trait match in this feed. Showing a regular pick."
                    DiscoveryPick.WILDCARD -> "No wildcard for this feed. Showing a regular pick."
                    else -> null
                }
            }
        }
        return next to message
    }

    // ---- Google Profile Sync (Drive appDataFolder) ----

    private fun collectSyncSettings(): Pair<Map<String, String>, Double> {
        val m = mapOf(
            "discovery_bias" to discoveryBias.toString(),
            "fresh_min_confidence" to freshMinConfidence.toString(),
            "fresh_expand_90" to freshExpand90.toString(),
            "previews_enabled" to previewsEnabled.toString(),
            "auto_play_preview" to autoPlayPreview.toString(),
            "quick_rate_notif" to quickRateNotif.toString(),
            "auto_refill" to autoRefill.toString(),
        )
        val ts = prefs.getLong("settings_updated_at", 0L) / 1000.0
        return m to ts
    }

    private fun markSettingsUpdated() {
        prefs.edit().putLong("settings_updated_at", System.currentTimeMillis()).apply()
        scheduleDebouncedSync()
    }

    private fun applySyncedSettings(ms: com.brian.musicrec.core.engine.SyncSnapshot.MergeSummary) {
        val localTs = prefs.getLong("settings_updated_at", 0L) / 1000.0
        if (ms.remoteSettingsUpdatedAt <= localTs) return
        val s = ms.remoteSettings
        val ed = prefs.edit().putLong("settings_updated_at", (ms.remoteSettingsUpdatedAt * 1000.0).toLong())
        s["discovery_bias"]?.toFloatOrNull()?.let { discoveryBias = it; ed.putFloat("discovery_bias", it) }
        s["fresh_min_confidence"]?.toFloatOrNull()?.let { freshMinConfidence = it; ed.putFloat("fresh_min_confidence", it) }
        s["fresh_expand_90"]?.toBooleanStrictOrNull()?.let { freshExpand90 = it; ed.putBoolean("fresh_expand_90", it) }
        s["previews_enabled"]?.toBooleanStrictOrNull()?.let { previewsEnabled = it; ed.putBoolean("previews_enabled", it) }
        s["auto_play_preview"]?.toBooleanStrictOrNull()?.let { autoPlayPreview = it; ed.putBoolean("auto_play_preview", it) }
        s["quick_rate_notif"]?.toBooleanStrictOrNull()?.let { quickRateNotif = it; ed.putBoolean("quick_rate_notif", it) }
        s["auto_refill"]?.toBooleanStrictOrNull()?.let { autoRefill = it; ed.putBoolean("auto_refill", it) }
        ms.remoteLane?.let { dials = dials.copy(lane = it); ed.putString("lane", it) }
        if (ms.remoteEnabledGenresPresent) {
            dials = dials.copy(enabledGenres = ms.remoteEnabledGenres)
            val eg = ms.remoteEnabledGenres
            if (eg == null) ed.remove("enabled_genres") else ed.putString("enabled_genres", eg.joinToString("\u0001"))
        }
        ed.apply()
    }

    /**
     * Mark training/playlist data dirty and schedule an effectively real-time Google Drive sync
     * (~2.5s debounce in foreground, coalesced if a sync is already in flight, and flushed via
     * WorkManager if the app goes to background or is briefly offline).
     */
    fun markDataDirtyAndSync() {
        if (ytAutoSync && ytConnected && !useRemote) YouTubeSyncWorker.enqueueSoon(getApplication())
        if (!googleSyncEnabled || useRemote) return
        googleSyncDirty = true
        prefs.edit().putBoolean("google_sync_dirty", true).apply()
        debouncedSyncJob?.cancel()
        debouncedSyncJob = viewModelScope.launch {
            delay(2_500)
            syncNowWithGoogle(silent = true)
        }
    }

    fun scheduleDebouncedSync() = markDataDirtyAndSync()

    /** Called from MainActivity.onStop() so pending edits never wait 6 hours or get lost on app kill. */
    fun flushSyncOnBackground() {
        if (!googleSyncEnabled || useRemote) return
        if (googleSyncDirty || debouncedSyncJob?.isActive == true) {
            debouncedSyncJob?.cancel()
            googleSyncDirty = true
            prefs.edit().putBoolean("google_sync_dirty", true).apply()
            SyncWorker.enqueueImmediateFlush(getApplication())
        }
    }

    fun connectGoogleSync(onNeedConsent: (PendingIntent) -> Unit) = viewModelScope.launch {
        if (useRemote) { googleSyncStatus = "Google Sync runs with the on-device engine"; return@launch }
        googleSyncBusy = true
        googleSyncNeedsCloudSetup = false
        googleSyncStatus = "Connecting to Google…"
        val res = GoogleDriveSync.authorize(getApplication(), includeVisibleDrive = visibleDriveBackupEnabled)
        when (res) {
            is GoogleDriveSync.AuthResult.Authorized -> {
                googleSyncEnabled = true
                prefs.edit().putBoolean("google_sync_enabled", true).apply()
                SyncWorker.schedule(getApplication(), true)
                runDriveSyncWithToken(res.accessToken, silent = false)
            }
            is GoogleDriveSync.AuthResult.NeedsResolution -> {
                googleSyncBusy = false
                googleSyncStatus = "Waiting for Google permission…"
                onNeedConsent(res.pendingIntent)
            }
            is GoogleDriveSync.AuthResult.Failed -> {
                googleSyncBusy = false
                googleSyncNeedsCloudSetup = res.needsCloudSetup
                googleSyncStatus = res.message
            }
        }
    }

    fun onGoogleConsentResult(data: Intent?) = viewModelScope.launch {
        googleSyncBusy = true
        when (val res = GoogleDriveSync.parseResolutionIntent(getApplication(), data)) {
            is GoogleDriveSync.AuthResult.Authorized -> {
                googleSyncEnabled = true
                prefs.edit().putBoolean("google_sync_enabled", true).apply()
                SyncWorker.schedule(getApplication(), true)
                if (pendingVisibleDriveBackup) {
                    pendingVisibleDriveBackup = false
                    visibleDriveBackupEnabled = true
                    prefs.edit().putBoolean("visible_drive_backup", true).apply()
                    runDriveSyncWithToken(res.accessToken, silent = false, alsoVisibleBackup = true)
                } else {
                    runDriveSyncWithToken(res.accessToken, silent = false)
                }
            }
            is GoogleDriveSync.AuthResult.Failed -> {
                pendingVisibleDriveBackup = false
                googleSyncBusy = false
                googleSyncStatus = res.message
            }
            is GoogleDriveSync.AuthResult.NeedsResolution -> {
                pendingVisibleDriveBackup = false
                googleSyncBusy = false
                googleSyncStatus = "Additional consent required."
            }
        }
    }

    fun syncNowWithGoogle(silent: Boolean = false, onNeedConsent: ((PendingIntent) -> Unit)? = null) = viewModelScope.launch {
        if (useRemote) return@launch
        if (googleSyncBusy) {
            // Coalesce: remember dirty state so the in-flight sync triggers one follow-up when done.
            googleSyncDirty = true
            prefs.edit().putBoolean("google_sync_dirty", true).apply()
            return@launch
        }
        if (!LocalEngineHolder.isOnline(getApplication())) {
            if (googleSyncEnabled && googleSyncDirty) SyncWorker.enqueueImmediateFlush(getApplication())
            if (!silent) googleSyncStatus = "Offline — queued to sync automatically when connected"
            return@launch
        }
        googleSyncBusy = true
        val dirtySnapshot = googleSyncDirty
        googleSyncDirty = false
        if (!silent) googleSyncStatus = "Syncing with Google Drive…"
        val includeVisible = visibleDriveBackupEnabled &&
            (!silent || System.currentTimeMillis() - lastVisibleDriveBackupMs >= 5 * 60 * 1000L)
        when (val res = GoogleDriveSync.authorize(getApplication(), includeVisibleDrive = includeVisible)) {
            is GoogleDriveSync.AuthResult.Authorized -> runDriveSyncWithToken(res.accessToken, silent, alsoVisibleBackup = includeVisible)
            is GoogleDriveSync.AuthResult.NeedsResolution -> {
                if (dirtySnapshot) googleSyncDirty = true
                googleSyncBusy = false
                if (!silent && onNeedConsent != null) onNeedConsent(res.pendingIntent)
                else if (!silent) googleSyncStatus = "Tap Connect Google Account to grant sync access."
            }
            is GoogleDriveSync.AuthResult.Failed -> {
                if (dirtySnapshot) googleSyncDirty = true
                googleSyncBusy = false
                googleSyncNeedsCloudSetup = res.needsCloudSetup
                if (!silent) googleSyncStatus = res.message
            }
        }
    }

    private suspend fun runDriveSyncWithToken(token: String, silent: Boolean, alsoVisibleBackup: Boolean = visibleDriveBackupEnabled) {
        var succeeded = false
        try {
            val (settings, ts) = collectSyncSettings()
            val out = withContext(Dispatchers.IO) {
                GoogleDriveSync.syncNow(token, localEngine(), settings, ts)
            }
            out.merged?.let { applySyncedSettings(it) }
            val visNote = if (alsoVisibleBackup) {
                withContext(Dispatchers.IO) {
                    runCatching { GoogleDriveSync.backupVisiblePosterityFolder(token, localEngine(), settings, ts) }
                        .onFailure { DebugLog.error("Visible Drive backup failed", it) }
                        .getOrNull()
                }
            } else null
            if (visNote != null) {
                lastVisibleDriveBackupMs = out.syncedAtMs
                prefs.edit().putLong("visible_drive_last_at", out.syncedAtMs).apply()
            }
            googleSyncLastAt = out.syncedAtMs
            if (out.email.isNotBlank()) googleSyncEmail = out.email
            prefs.edit()
                .putLong("google_sync_last_at", out.syncedAtMs)
                .putBoolean("google_sync_dirty", googleSyncDirty)
                .apply { if (out.email.isNotBlank()) putString("google_sync_email", out.email) }
                .apply()
            val mergedNote = out.merged?.takeIf { it.totalChanges() > 0 }?.toString() ?: "up to date"
            googleSyncStatus = "Synced (${out.uploadedBytes / 1024} KB) · $mergedNote" + (visNote?.let { " · My Drive updated" } ?: "")
            if ((out.merged?.totalChanges() ?: 0) > 0) {
                refreshDials()
                refreshBucketsAndSocial()
                refreshSkipList()
                loadHistory()
                schedulePrefetch()
            }
            succeeded = true
        } catch (e: Exception) {
            googleSyncDirty = true
            prefs.edit().putBoolean("google_sync_dirty", true).apply()
            DebugLog.error("Google Drive sync failed", e)
            if (!silent) googleSyncStatus = "Sync failed: ${e.message}"
        } finally {
            googleSyncBusy = false
            // If new mutations arrived while this sync was in flight, immediately coalesce into one follow-up sync.
            if (succeeded && googleSyncDirty && googleSyncEnabled && !useRemote) {
                markDataDirtyAndSync()
            }
        }
    }

    fun toggleVisibleDriveBackup(on: Boolean, onNeedConsent: (PendingIntent) -> Unit) = viewModelScope.launch {
        if (!on) {
            visibleDriveBackupEnabled = false
            prefs.edit().putBoolean("visible_drive_backup", false).apply()
            googleSyncStatus = "Visible My Drive backups paused (existing Drive files kept)."
            return@launch
        }
        googleSyncBusy = true
        googleSyncStatus = "Enabling My Drive/Music Finder backups…"
        when (val res = GoogleDriveSync.authorize(getApplication(), includeVisibleDrive = true)) {
            is GoogleDriveSync.AuthResult.Authorized -> {
                visibleDriveBackupEnabled = true
                googleSyncEnabled = true
                prefs.edit().putBoolean("visible_drive_backup", true).putBoolean("google_sync_enabled", true).apply()
                SyncWorker.schedule(getApplication(), true)
                runDriveSyncWithToken(res.accessToken, silent = false, alsoVisibleBackup = true)
            }
            is GoogleDriveSync.AuthResult.NeedsResolution -> {
                pendingVisibleDriveBackup = true
                googleSyncBusy = false
                googleSyncStatus = "Waiting for Drive file permission…"
                onNeedConsent(res.pendingIntent)
            }
            is GoogleDriveSync.AuthResult.Failed -> {
                googleSyncBusy = false
                googleSyncStatus = res.message
            }
        }
    }

    fun disconnectGoogleSync() {
        googleSyncEnabled = false
        googleSyncEmail = ""
        googleSyncStatus = "Google Profile Sync disconnected (local data kept)."
        prefs.edit().putBoolean("google_sync_enabled", false).remove("google_sync_email").apply()
        SyncWorker.schedule(getApplication(), false)
    }

    // ---- Discover loop ----

    fun loadNext(forceContinuePreview: Boolean = false) = viewModelScope.launch {
        val keepPlaying = forceContinuePreview || previewPlayer.isActivelyPlaying() || autoPlayPreview
        previewPlayer.stop(releaseSession = !keepPlaying)
        busy = true
        status = "Loading…"
        discoveryNotice = null
        releaseRelaxation = null
        try {
            val (r, discoveryMessage) = nextDiscoverCard()
            discoveryNotice = discoveryMessage
            rec = r
            whyOpen = false
            engineReachable = true
            refreshCurrentTrackBuckets(r)
            if (r != null && r.ytmHandoff != "watch" && !useRemote) upgradeVideoLater(r)
            if (r != null) {
                enrichCurrentLater(r)
                if (previewsEnabled && keepPlaying) {
                    startPreview(r, toggleIfSame = false)
                }
            }
            val ex = if (r == null && !useRemote) withContext(Dispatchers.IO) { localEngine().lastExhaustion } else null
            freshExhausted = ex?.let {
                "No fresh releases left in the ${it["fresh_days"]}-day window (after filters)." +
                    if (it["can_expand"] == true) " You can widen it to 90 days — those cards are labeled “fresh (90-day)”." else ""
            }
            if (r == null && !useRemote) findReleaseRelaxation()
            invalidatePrefetch("new card loaded")
            schedulePrefetch()
            maybeTriggerLowWaterRefill()
            status = when {
                freshExhausted != null -> "Fresh lane exhausted"
                r == null -> "No recommendation — enable more genres or run Refill in Settings."
                discoveryMessage != null -> discoveryMessage
                else -> "OK · ${if (useRemote) "remote" else "on-device"}"
            }
        } catch (e: Exception) {
            engineReachable = false
            status = "Engine error: ${e.message}"
        } finally {
            busy = false
        }
    }

    private fun rateWithPrefetch(
        r: Recommendation,
        rating: String,
        p: LocalEngine.Prefetched,
        t0: Long,
        continuePreview: Boolean,
    ) {
        prefetched = null
        rec = p.rec
        whyOpen = false
        // Start the pre-prepared standby 30s preview IMMEDIATELY (zero buffering gap!).
        if (previewsEnabled && continuePreview) {
            startPreview(p.rec, toggleIfSame = false)
        } else {
            previewPlayer.stop(releaseSession = false)
        }
        DebugLog.info("tap→card ${(System.nanoTime() - t0) / 1_000_000} ms ($rating, prefetched ${p.rec.artist} – ${p.rec.title}, computed in ${p.computeMs} ms)")
        val lane = dials.lane.ifBlank { "auto" }
        val genres = dials.enabledGenres
        settleJob = viewModelScope.launch {
            try {
                val (depth, s, artistSkipped) = withContext(Dispatchers.IO) {
                    val e = localEngine()
                    val depth = e.rateInActiveScope(r, rating)
                    Triple(depth, e.showPrefetched(p, lane, genres), rating == "skip" && e.isAutoSkippedArtist(r.artist))
                }
                undoDepth = maxOf(0, depth)
                if (artistSkipped) showArtistSkipped(r.artist) else discoveryNotice = null
                if (!s.usedPrefetch) {
                    val swapped = s.rec
                    rec = swapped
                    DebugLog.info("prefetch swap (${s.reason}) → ${swapped?.let { "${it.artist} – ${it.title}" } ?: "nothing left"} after ${(System.nanoTime() - t0) / 1_000_000} ms")
                    if (previewsEnabled && continuePreview && swapped != null) {
                        startPreview(swapped, toggleIfSame = false)
                    } else if (swapped == null) {
                        previewPlayer.stop(releaseSession = true)
                    }
                } else if (s.rec != null && rec?.title == p.rec.title && rec?.artist == p.rec.artist) {
                    rec = s.rec
                }
                status = if (rec == null) "No recommendation" else "OK · $activeScopeLabel (prefetched)"
                refreshCurrentTrackBuckets(rec)
                rec?.let { cur ->
                    if (cur.ytmHandoff != "watch") upgradeVideoLater(cur)
                    enrichCurrentLater(cur)
                }
                schedulePrefetch()
                maybeTriggerLowWaterRefill()
                scheduleDebouncedSync()
            } catch (e: Exception) {
                status = "rate failed: ${e.message}"
            }
        }
    }

    fun rate(rating: String, forceContinuePreview: Boolean = false) = viewModelScope.launch {
        if (busy) return@launch
        val r = rec ?: return@launch
        val t0 = System.nanoTime()
        val continuePreview = forceContinuePreview || previewPlayer.isActivelyPlaying() || autoPlayPreview
        settleJob?.join()
        if (busy || rec?.let { normalizeKey(it.artist, it.title) } != normalizeKey(r.artist, r.title)) return@launch
        val p = prefetched
        // The current skip can change the eligibility of another track by the same artist.
        val sameArtistSkip = rating == "skip" && p != null && Affinity.artistKey(p.rec.artist) == Affinity.artistKey(r.artist)
        if (p != null && !useRemote && !sameArtistSkip) {
            rateWithPrefetch(r, rating, p, t0, continuePreview)
            return@launch
        }
        previewPlayer.stop(releaseSession = !continuePreview)
        busy = true
        try {
            val (depth, artistSkipped) = withContext(Dispatchers.IO) {
                if (!useRemote) {
                    val e = localEngine()
                    e.rateInActiveScope(r, rating) to (rating == "skip" && e.isAutoSkippedArtist(r.artist))
                } else {
                    val e = engine()
                    DebugLog.call("[${e.label}] rate($rating, ${r.artist} – ${r.title})") { e.rate(r, rating) } to false
                }
            }
            undoDepth = maxOf(0, depth)
            markDataDirtyAndSync()
            loadNext(forceContinuePreview = continuePreview).join()
            if (artistSkipped) showArtistSkipped(r.artist)
            DebugLog.info("tap→card ${(System.nanoTime() - t0) / 1_000_000} ms ($rating, no prefetch ready)")
        } catch (e: Exception) {
            status = "rate failed: ${e.message}"
            busy = false
        }
    }

    private fun showArtistSkipped(artist: String) {
        discoveryNotice = "$artist was skipped after three tracks. You can allow them again in Settings."
    }

    fun refreshAutoSkippedArtists() = viewModelScope.launch {
        if (!useRemote) autoSkippedArtists = withContext(Dispatchers.IO) { localEngine().autoSkippedArtists() }
    }

    fun allowSkippedArtist(artist: String) = viewModelScope.launch {
        if (useRemote || busy) return@launch
        autoSkippedArtists = withContext(Dispatchers.IO) {
            val engine = localEngine()
            engine.allowSkippedArtist(artist)
            engine.autoSkippedArtists()
        }
        invalidateCriteriaQueues()
        discoveryNotice = null
        markDataDirtyAndSync()
        if (rec == null) loadNext() else schedulePrefetch()
    }

    /** 1-tap Discover action: rate for Me + Friends (or Friends only) with atomic single-tap Undo & instant prefetch! */
    fun rateForFriends(rating: String, alsoPersonal: Boolean = true) = viewModelScope.launch {
        val r = rec ?: return@launch
        if (useRemote) return@launch
        val personal = if (alsoPersonal) rating else null
        val bucketRatings = mapOf(LocalEngine.FRIENDS_BUCKET_ID to rating)
        rateAndBucketAdvance(r, personal, bucketRatings)
    }

    /** Commit multi-playlist selection from the Quick-Bucket bottom sheet (either stay or rate+advance). */
    fun saveTrackBuckets(
        target: Recommendation,
        selectedBucketIds: Set<String>,
        personalRating: String?,
        advanceAfter: Boolean,
        newPlaylistName: String = "",
        newPlaylistEmoji: String = "🎵",
    ) = viewModelScope.launch {
        if (useRemote) return@launch
        val finalSelected = LinkedHashSet(selectedBucketIds)
        val trimmedNew = newPlaylistName.trim()
        if (trimmedNew.isNotEmpty()) {
            val created = withContext(Dispatchers.IO) { localEngine().createPlaylist(trimmedNew, newPlaylistEmoji) }
            finalSelected += created.id
        }
        val key = normalizeKey(target.artist, target.title)
        val existing = withContext(Dispatchers.IO) { localEngine().bucketsContainingTrack(key) }
        val bucketRating = if (personalRating == "love") "love" else "like"
        val changes = LinkedHashMap<String, String>()
        for (bid in finalSelected) {
            if (existing[bid] != bucketRating) changes[bid] = bucketRating
        }
        for (oldBid in existing.keys) {
            if (oldBid !in finalSelected) changes[oldBid] = "removed"
        }
        if (advanceAfter && (personalRating != null || changes.isNotEmpty())) {
            rateAndBucketAdvance(target, personalRating, changes)
        } else {
            withContext(Dispatchers.IO) {
                val e = localEngine()
                changes.forEach { (bid, br) -> e.setTrackBucket(target, bid, br) }
            }
            refreshCurrentTrackBuckets(rec)
            refreshBucketsAndSocial()
            markDataDirtyAndSync()
            status = if (finalSelected.isEmpty()) "Removed from playlists" else "Saved to ${finalSelected.size} playlist(s)"
        }
    }

    private suspend fun rateAndBucketAdvance(
        r: Recommendation,
        personalRating: String?,
        bucketRatings: Map<String, String>,
    ) {
        val t0 = System.nanoTime()
        val continuePreview = previewPlayer.isActivelyPlaying() || autoPlayPreview
        settleJob?.join()
        val p = prefetched
        if (p != null && !busy) {
            prefetched = null
            rec = p.rec
            whyOpen = false
            if (previewsEnabled && continuePreview) startPreview(p.rec, toggleIfSame = false)
            else previewPlayer.stop(releaseSession = false)
            val lane = dials.lane.ifBlank { "auto" }
            val genres = dials.enabledGenres
            settleJob = viewModelScope.launch {
                val (depth, s) = withContext(Dispatchers.IO) {
                    localEngine().rateAndBucketWithPrefetch(r, personalRating, bucketRatings, p, lane, genres)
                }
                undoDepth = maxOf(0, depth)
                if (!s.usedPrefetch) {
                    val swapped = s.rec
                    rec = swapped
                    if (previewsEnabled && continuePreview && swapped != null) startPreview(swapped, toggleIfSame = false)
                } else if (s.rec != null && rec?.title == p.rec.title && rec?.artist == p.rec.artist) {
                    rec = s.rec
                }
                refreshCurrentTrackBuckets(rec)
                refreshBucketsAndSocial()
                rec?.let { cur ->
                    if (cur.ytmHandoff != "watch") upgradeVideoLater(cur)
                    enrichCurrentLater(cur)
                }
                schedulePrefetch()
                scheduleDebouncedSync()
                status = "Saved (${personalRating ?: "playlist"} + ${bucketRatings.size} bucket)"
                DebugLog.info("tap→card ${(System.nanoTime() - t0) / 1_000_000} ms (rateAndBucket prefetched)")
            }
            return
        }
        previewPlayer.stop(releaseSession = !continuePreview)
        busy = true
        try {
            undoDepth = withContext(Dispatchers.IO) { localEngine().rateAndBucket(r, personalRating, bucketRatings) }
            refreshBucketsAndSocial()
            scheduleDebouncedSync()
            loadNext(forceContinuePreview = continuePreview).join()
        } finally {
            busy = false
        }
    }

    fun markAlreadyKnown(target: Recommendation, love: Boolean) = viewModelScope.launch {
        if (useRemote || busy) return@launch
        settleJob?.join()
        if (busy || rec?.let { normalizeKey(it.artist, it.title) } != normalizeKey(target.artist, target.title)) return@launch
        val continuePreview = previewPlayer.isActivelyPlaying() || autoPlayPreview
        invalidatePrefetch("already known")
        busy = true
        try {
            undoDepth = withContext(Dispatchers.IO) { localEngine().markAlreadyKnown(target, love) }
            markDataDirtyAndSync()
            loadNext(forceContinuePreview = continuePreview).join()
        } catch (e: Exception) {
            status = "Couldn't mark the track as already known: ${e.message}"
        } finally {
            busy = false
        }
    }

    fun skip() = rate("skip")

    fun rateTrackDirectly(target: Recommendation, rating: String) = viewModelScope.launch {
        if (useRemote) return@launch
        invalidatePrefetch("direct rate from list")
        withContext(Dispatchers.IO) {
            localEngine().rate(target.artist, target.title, rating, target.lane, target.cluster, target.confidence, shown = target)
            undoDepth = localEngine().undoDepth()
        }
        status = "Saved $rating for ${target.artist} – ${target.title}"
        dailyPicks = dailyPicks.filterNot { it.artist == target.artist && it.title == target.title }
        loadHistory()
        markDataDirtyAndSync()
    }

    private fun upgradeVideoLater(r: Recommendation) = viewModelScope.launch {
        val up = withContext(Dispatchers.IO) { runCatching { engine().awaitVideo(r) }.getOrNull() } ?: return@launch
        if (rec?.artist == r.artist && rec?.title == r.title) {
            rec = up
            DebugLog.info("video found in background: ${up.artist} – ${up.title} → ${up.videoId} (${up.resolveSource})")
        }
    }

    // ---- Seed Radio (Grooveshark / Private FM style — instant from pre-warmed Radio buffer!) ----

    fun startRadio(target: Recommendation) = viewModelScope.launch {
        if (useRemote) { status = "Seed Radio runs on-device only"; return@launch }
        discoveryDetour = null
        discoveryUndo.clear()
        val targetKey = normalizeKey(target.artist, target.title)
        val warmed = if (radioWarmupKey == targetKey) radioWarmupRecs else emptyList()
        invalidatePrefetch("start radio")
        val seed = withContext(Dispatchers.IO) {
            localEngine().startRadio(target.artist, target.title, target.tags, target.relatedToArtists)
        }
        radioLabel = seed.label
        dials = dials.copy(radioSeedLabel = seed.label)
        // Always start audio immediately on Radio click; if warmed, cache hit plays in < 5 ms!
        val firstWarmed = warmed.firstOrNull()
        if (firstWarmed != null && previewsEnabled) {
            startPreview(firstWarmed, toggleIfSame = false)
        }
        loadNext(forceContinuePreview = previewsEnabled).join()
        if (allowOnlineLookup && LocalEngineHolder.isOnline(getApplication())) {
            radioLoading = true
            viewModelScope.launch(Dispatchers.IO) {
                runCatching { localEngine().refillForRadio() }
                withContext(Dispatchers.Main) {
                    radioLoading = false
                    // Refresh upcoming prefetch silently without interrupting the currently playing Radio track!
                    schedulePrefetch()
                }
            }
        }
    }

    fun clearRadio() = viewModelScope.launch {
        if (useRemote) return@launch
        invalidatePrefetch("clear radio")
        withContext(Dispatchers.IO) { localEngine().clearRadio() }
        radioLabel = ""
        dials = dials.copy(radioSeedLabel = "")
        loadNext()
    }

    // ---- Daily Picks (NetEase Daily 30) & Library ----

    fun loadDailyPicks() = viewModelScope.launch {
        if (useRemote) { dailyPicks = emptyList(); return@launch }
        val scope = activeScope
        val criteria = recommendationCriteria
        dailyLoading = true
        try {
            val picks = withContext(Dispatchers.IO) { localEngine().dailyPicks() }
            if (!useRemote && activeScope == scope && recommendationCriteria == criteria) dailyPicks = picks
        } catch (e: Exception) {
            DebugLog.error("dailyPicks failed", e)
        } finally {
            dailyLoading = false
        }
    }

    fun loadHistory(filter: String? = historyFilter) = viewModelScope.launch {
        if (useRemote) { historyItems = emptyList(); return@launch }
        historyFilter = filter
        historyItems = withContext(Dispatchers.IO) {
            runCatching { localEngine().ratedHistory(filter, 200) }.getOrDefault(emptyList())
        }
    }

    // ---- Android Share-from-YTM ingest ----

    fun handleIncomingShare(text: String, subject: String) = viewModelScope.launch {
        val parsed = withContext(Dispatchers.IO) { ShareParser.parseSync(text, subject, fetchOembed = allowOnlineLookup) }
        if (parsed != null) pendingShare = parsed
        else status = "Couldn't read a song link from shared text"
    }

    fun dismissShare() { pendingShare = null }

    fun importSharedAsSeed(artist: String, title: String, videoId: String, startRadioAfter: Boolean) = viewModelScope.launch {
        pendingShare = null
        if (useRemote || artist.isBlank() || title.isBlank()) return@launch
        val saved = withContext(Dispatchers.IO) {
            localEngine().addManualSeed(artist, title, videoId, alsoLove = true)
        }
        status = "Added seed: ${saved.artist} – ${saved.title}"
        if (startRadioAfter) startRadio(saved)
        else { invalidatePrefetch("shared seed"); schedulePrefetch() }
        loadHistory()
        scheduleDebouncedSync()
    }

    fun useSharedAsVideoFix(videoIdOrUrl: String) {
        pendingShare = null
        if (videoIdOrUrl.isNotBlank()) correctVideo(videoIdOrUrl)
    }

    // ---- Settings & Dials ----

    fun setRemote(on: Boolean) {
        previewPlayer.stop(releaseSession = true)
        invalidatePrefetch("engine mode")
        useRemote = on
        discoveryDetour = null
        discoveryUndo.clear()
        mixPosition = 0
        prefs.edit().putBoolean("use_remote", on).putString("remote_url", baseUrl).apply()
        RefillWorker.schedule(getApplication(), autoRefill && !on)
        DebugLog.info("engine mode -> ${if (on) "remote $baseUrl" else "on-device"}")
        rec = null
        undoDepth = if (on) 0 else localEngine().undoDepth()
        viewModelScope.launch {
            if (!on) restoreSavedScope()
            refreshDials().join()
            loadNext()
        }
    }

    fun saveUrl() = prefs.edit().putString("remote_url", baseUrl).apply()

    fun setOnlineLookup(on: Boolean) {
        allowOnlineLookup = on
        LocalEngineHolder.allowNetworkResolve = on
        prefs.edit().putBoolean("online_video_lookup", on).apply()
    }

    fun updatePreviewsEnabled(on: Boolean) {
        previewsEnabled = on
        if (!on) previewPlayer.stop(releaseSession = true)
        prefs.edit().putBoolean("previews_enabled", on).apply()
    }

    fun updateAutoPlayPreview(on: Boolean) {
        autoPlayPreview = on
        prefs.edit().putBoolean("auto_play_preview", on).apply()
    }

    fun updateQuickRateNotif(on: Boolean) {
        quickRateNotif = on
        if (!on) HandoffNotifier.cancel(getApplication())
        prefs.edit().putBoolean("quick_rate_notif", on).apply()
    }

    fun updateAutoRefill(on: Boolean) {
        autoRefill = on
        prefs.edit().putBoolean("auto_refill", on).apply()
        RefillWorker.schedule(getApplication(), on && !useRemote)
    }

    fun setFreshMin(v: Float) {
        invalidatePrefetch("fresh min confidence")
        freshMinConfidence = (Math.round(v * 20f) / 20f).coerceIn(0f, 0.95f)
        prefs.edit().putFloat("fresh_min_confidence", freshMinConfidence).apply()
        if (!useRemote) viewModelScope.launch(Dispatchers.IO) {
            localEngine().freshMinConfidence = freshMinConfidence.toDouble()
        }
    }


    fun saveLastfmKey(v: String) {
        lastfmKey = v.trim().ifBlank { BuildConfig.LASTFM_API_KEY }
        prefs.edit().putString("lastfm_api_key", lastfmKey).apply()
        if (!useRemote) viewModelScope.launch(Dispatchers.IO) { localEngine().lastfmApiKey = lastfmKey }
    }

    fun refill() = viewModelScope.launch {
        if (useRemote) { status = "Refill runs on-device only"; return@launch }
        busy = true
        status = "Refilling from Deezer, ListenBrainz, MusicBrainz & Last.fm…"
        try {
            val (rep, enriched) = withContext(Dispatchers.IO) {
                val e = localEngine()
                val r = DebugLog.call("refill") { e.refill(maxNew = 120, enableExtendedSources = true) }
                val en = DebugLog.call("enrich") { e.enrichPoolBatch(limit = 25) }
                r to en
            }
            status = "Refill: +${rep.added()} new, $enriched enriched · ${rep.notes.joinToString(" · ")}"
            DebugLog.info("refill funnel: ${rep.funnel}")
            invalidatePrefetch("manual refill")
            refreshFunnel()
            refreshEngineInfo()
            schedulePrefetch()
        } catch (e: Exception) {
            status = "refill failed: ${e.message}"
        } finally {
            busy = false
        }
    }

    fun refreshFunnel() = viewModelScope.launch {
        funnelInfo = withContext(Dispatchers.IO) {
            runCatching {
                localEngine().funnelReport().entries.joinToString("\n") { "${it.key}: ${it.value}" }
            }.getOrElse { "funnel unavailable: ${it.message}" }
        }
    }

    // ---- Friends mode ----

    fun loadFriends() = viewModelScope.launch {
        if (useRemote) { friendsStatus = "Friends mode runs on-device only"; return@launch }
        val (q, a) = withContext(Dispatchers.IO) {
            val e = localEngine()
            e.friendsQueue(useCatalogFallback = true) to e.friendsAudition()
        }
        friendsQueue = q
        friendsAudition = a
        friendsStatus = if (q.isEmpty()) {
            "No Loved/Liked tracks reach broad appeal ≥ 0.70 yet. Love a few tracks or run Refill in Settings."
        } else "${q.size} crowd-pleasers ready"
    }

    fun groupReact(card: LocalEngine.FriendsCard, reaction: String) = viewModelScope.launch {
        invalidatePrefetch("friends mode")
        withContext(Dispatchers.IO) { localEngine().groupReact(card.rec, reaction) }
        undoDepth = localEngine().undoDepth()
        friendsStatus = "Group reaction saved (${reaction.replace('_', ' ')}) — group profile only"
        scheduleDebouncedSync()
    }

    fun friendsContextRate(card: LocalEngine.FriendsCard, rating: String) = viewModelScope.launch {
        invalidatePrefetch("friends mode")
        withContext(Dispatchers.IO) { localEngine().friendsContextRate(card.rec, rating) }
        undoDepth = localEngine().undoDepth()
        friendsStatus = "Saved $rating for friends context — personal recs unchanged"
        scheduleDebouncedSync()
    }

    fun teachPersonal(card: LocalEngine.FriendsCard, rating: String) = viewModelScope.launch {
        invalidatePrefetch("friends mode")
        withContext(Dispatchers.IO) { localEngine().teachPersonal(card.rec, rating) }
        undoDepth = localEngine().undoDepth()
        friendsStatus = "Also taught your personal recs: $rating"
        scheduleDebouncedSync()
    }

    // ---- Not now / Undo / Video fix ----

    fun notNow() = viewModelScope.launch {
        val r = rec ?: return@launch
        val continuePreview = previewPlayer.isActivelyPlaying() || autoPlayPreview
        settleJob?.join()
        val p = prefetched
        if (p != null && !useRemote && !busy && dials.lane == "auto") {
            rateWithPrefetch(r, "not_now", p, System.nanoTime(), continuePreview); return@launch
        }
        previewPlayer.stop(releaseSession = !continuePreview)
        invalidatePrefetch("not now")
        busy = true
        try {
            val depth = withContext(Dispatchers.IO) {
                val e = engine()
                DebugLog.call("[${e.label}] not_now(${r.artist} – ${r.title})") { e.notNow(r) }
            }
            undoDepth = maxOf(0, depth)
            markDataDirtyAndSync()
            if (dials.lane != "auto") {
                DebugLog.info("not_now: lane ${dials.lane} -> auto")
                dials = dials.copy(lane = "auto")
                persistDials()
            }
            loadNext(forceContinuePreview = continuePreview)
        } catch (e: Exception) {
            status = "not_now failed: ${e.message}"
            busy = false
        }
    }

    fun undo(forceContinuePreview: Boolean = false) = viewModelScope.launch {
        val continuePreview = forceContinuePreview || previewPlayer.isActivelyPlaying() || autoPlayPreview
        settleJob?.join()
        if (undoDepth <= 0) return@launch
        previewPlayer.stop(releaseSession = !continuePreview)
        invalidatePrefetch("undo")
        busy = true
        try {
            val shown = rec
            val res = withContext(Dispatchers.IO) {
                val e = engine()
                DebugLog.call("[${e.label}] undo(current=${shown?.let { "${it.artist} – ${it.title}" } ?: "-"})") { e.undo(shown) }
            }
            if (res == null) {
                undoDepth = 0
                status = "Nothing to undo"
            } else {
                shown?.let { discoveryUndo.remove(normalizeKey(it.artist, it.title)) }?.let {
                    mixPosition = it.position
                    discoveryDetour = it.detour
                }
                rec = res.first
                discoveryNotice = null
                refreshCurrentTrackBuckets(res.first)
                undoDepth = maxOf(0, res.second)
                engineReachable = true
                status = "Undone — ${res.first.artist} – ${res.first.title} is back"
                refreshBucketsAndSocial()
                markDataDirtyAndSync()
                if (previewsEnabled && continuePreview) {
                    startPreview(res.first, toggleIfSame = false)
                }
                schedulePrefetch()
            }
        } catch (e: Exception) {
            status = "undo failed: ${e.message}"
        } finally {
            busy = false
        }
    }

    fun correctVideo(input: String) = viewModelScope.launch {
        val r = rec ?: return@launch
        try {
            val vid = withContext(Dispatchers.IO) {
                val e = engine()
                DebugLog.call("[${e.label}] correct_video(${r.artist} – ${r.title}, $input)") { e.correctVideo(r, input) }
            }
            rec = r.copy(videoId = vid, ytmUrl = "https://music.youtube.com/watch?v=$vid", ytmHandoff = "watch", resolveSource = "user_correction")
            status = "Saved video fix → $vid"
            scheduleDebouncedSync()
        } catch (e: Exception) {
            status = "video fix failed: ${e.message}"
        }
    }

    fun refreshDials() = viewModelScope.launch {
        try {
            val remote = withContext(Dispatchers.IO) {
                val e = engine()
                DebugLog.call("[${e.label}] dials()") { e.dials() }
            }
            val mergedEnabled = mergeEnabledGenres(dials.enabledGenres, dials.availableGenres, remote.availableGenres, remote.enabledGenres)
            dials = remote.copy(
                enabledGenres = mergedEnabled,
                lane = dials.lane.ifBlank { remote.lane },
                discoveryBias = discoveryBias.toDouble(),
                radioSeedLabel = radioLabel,
            )
            withContext(Dispatchers.IO) { runCatching { engine().setDials(dials.lane, dials.preset, dials.enabledGenres) } }
        } catch (_: Exception) {
            if (dials.availableGenres.isEmpty()) dials = dials.copy(availableGenres = DEFAULT_CHIPS)
        }
    }

    fun applyLane(lane: String) = viewModelScope.launch {
        invalidatePrefetch("lane → $lane")
        dials = dials.copy(lane = lane)
        persistDials()
        try {
            withContext(Dispatchers.IO) { engine().setDials(lane, dials.preset, dials.enabledGenres) }
            loadNext()
        } catch (e: Exception) {
            status = "dials: ${e.message}"
        }
    }

    fun toggleGenre(genre: String) = viewModelScope.launch {
        val available = (GenreTaxonomy.ALL_GENRES + dials.availableGenres).distinct()
        val on = (dials.enabledGenres ?: available).toMutableSet()
        if (!on.add(genre)) on.remove(genre)
        val next = if (available.isNotEmpty() && on.containsAll(available)) null else on.toList()
        applyEnabledGenres(next)
    }

    fun selectSingleGenreOrToggleGroup(genres: List<String>, turnOn: Boolean) = viewModelScope.launch {
        val available = (GenreTaxonomy.ALL_GENRES + dials.availableGenres).distinct()
        val on = (dials.enabledGenres ?: available).toMutableSet()
        if (turnOn) on.addAll(genres) else on.removeAll(genres.toSet())
        val next = if (available.isNotEmpty() && on.containsAll(available)) null else on.toList()
        applyEnabledGenres(next)
    }

    fun clearAllGenres() = viewModelScope.launch {
        applyEnabledGenres(emptyList())
    }

    private suspend fun applyEnabledGenres(next: List<String>?) {
        dials = dials.copy(enabledGenres = next)
        invalidatePrefetch("genre chips")
        persistDials()
        try {
            withContext(Dispatchers.IO) { engine().setDials(dials.lane, dials.preset, next) }
            loadNext().join()
            // On-demand refill when the user picks niche genres with few local matches!
            if (!useRemote && !next.isNullOrEmpty() && allowOnlineLookup && LocalEngineHolder.isOnline(getApplication())) {
                val sparse = next.filter { (genreCounts[it] ?: 0) < 12 }
                if (sparse.isNotEmpty() && !genreRefilling) {
                    genreRefilling = true
                    viewModelScope.launch(Dispatchers.IO) {
                        try {
                            val rep = localEngine().refillForGenres(sparse, maxNew = 36)
                            val updatedCounts = localEngine().genreMatchCounts()
                            withContext(Dispatchers.Main) {
                                genreCounts = updatedCounts
                                if (rep.added() > 0 && rec == null) loadNext()
                                else if (rep.added() > 0) schedulePrefetch()
                            }
                        } finally {
                            withContext(Dispatchers.Main) { genreRefilling = false }
                        }
                    }
                }
            }
        } catch (e: Exception) {
            status = "genres: ${e.message}"
        }
    }

    fun refreshGenreCounts() = viewModelScope.launch {
        if (useRemote) return@launch
        genreCounts = withContext(Dispatchers.IO) { runCatching { localEngine().genreMatchCounts() }.getOrDefault(emptyMap()) }
    }

    // ---- Taste Buckets (Custom Vibe Playlists, Friends & Social Scopes) ----

    fun refreshBucketsAndSocial() = viewModelScope.launch {
        if (useRemote) return@launch
        val (bList, peers, peerMap) = withContext(Dispatchers.IO) {
            val e = localEngine()
            val bs = e.listBuckets(includeSocial = false)
            val ps = e.socialPeers()
            val pm = ps.associate { it.peerId to e.socialPeerBuckets(it.peerId) }
            Triple(bs, ps, pm)
        }
        buckets = bList
        socialPeers = peers
        socialPeerBuckets = peerMap
        refreshCurrentTrackBuckets(rec)
    }

    private suspend fun restoreSavedScope() {
        if (useRemote) return
        val savedKey = prefs.getString("active_scope_key", "global") ?: "global"
        val savedLabel = prefs.getString("active_scope_label", "Global") ?: "Global"
        val (scope, criteria) = withContext(Dispatchers.IO) {
            val engine = localEngine()
            val resolved = engine.resolveFeedScope(savedKey)
            engine.activeScope = resolved
            resolved to engine.recommendationCriteria()
        }
        if (useRemote) return
        activeScope = scope
        activeScopeLabel = if (scope is LocalEngine.FeedScope.Global) "Global" else savedLabel
        recommendationCriteria = criteria
    }

    private fun invalidateCriteriaQueues() {
        invalidatePrefetch("recommendation criteria")
        randomTopUpJob?.cancel()
        randomTopUpJob = null
        synchronized(randomQueueLock) {
            randomQueue.clear()
            randomQueueReadyCount = 0
        }
        radioWarmupJob?.cancel()
        radioWarmupKey = ""
        radioWarmupRecs = emptyList()
        radioWarmedForCurrent = false
        releaseRelaxation = null
    }

    suspend fun previewCriteria(scope: LocalEngine.FeedScope, draft: RecommendationCriteria): CriteriaPreview =
        withContext(Dispatchers.IO) { localEngine().previewRecommendationCriteria(scope, draft) }

    suspend fun previewReleaseRelaxation(scope: LocalEngine.FeedScope, criteria: RecommendationCriteria): ReleaseRelaxation? {
        if (criteria.releaseStrength != CriterionStrength.MUST_MATCH) return null
        for (window in criteria.releaseWindow.widerWindows()) {
            val draft = criteria.copy(releaseWindow = window)
            val count = previewCriteria(scope, draft).count
            if (count > 0) return ReleaseRelaxation(draft, count)
        }
        return null
    }

    private suspend fun findReleaseRelaxation() {
        val criteria = recommendationCriteria ?: return
        val scope = activeScope
        val suggestion = previewReleaseRelaxation(scope, criteria)
        if (rec == null && scope == activeScope && recommendationCriteria == criteria) {
            releaseRelaxation = suggestion
        }
    }

    fun applyRecommendationCriteria(
        scope: LocalEngine.FeedScope,
        draft: RecommendationCriteria,
        mix: DiscoveryMix = discoveryMix,
        onApplied: () -> Unit = {},
    ) = viewModelScope.launch {
        if (useRemote || busy || scope != activeScope) return@launch
        settleJob?.join()
        if (useRemote || busy || scope != activeScope) return@launch
        busy = true
        try {
            val saved = withContext(Dispatchers.IO) { localEngine().saveRecommendationCriteria(scope, draft) }
            if (!saved) return@launch
            recommendationCriteria = draft
            if (discoveryMix != mix) {
                discoveryMix = mix
                mixPosition = 0
            }
            discoveryUndo.clear()
            invalidateCriteriaQueues()
            dailyPicks = emptyList()
            onApplied()
            loadNext().join()
        } catch (e: Exception) {
            discoveryNotice = "Couldn't save recommendation criteria."
            DebugLog.error("save recommendation criteria", e)
        } finally {
            busy = false
        }
    }

    fun switchScope(scope: LocalEngine.FeedScope, label: String) = viewModelScope.launch {
        if (useRemote || busy || recommendationCriteria == null) return@launch
        discoveryDetour = null
        discoveryUndo.clear()
        mixPosition = 0
        activeScope = scope
        activeScopeLabel = label
        prefs.edit()
            .putString("active_scope_key", scope.key())
            .putString("active_scope_label", label)
            .apply()
        invalidateCriteriaQueues()
        recommendationCriteria = null
        busy = true
        try {
            recommendationCriteria = withContext(Dispatchers.IO) {
                val engine = localEngine()
                engine.activeScope = scope
                engine.recommendationCriteria()
            }
            dailyPicks = emptyList()
            loadNext().join()
        } finally {
            busy = false
        }
        if (scope is LocalEngine.FeedScope.Bucket && allowOnlineLookup && LocalEngineHolder.isOnline(getApplication())) {
            viewModelScope.launch(Dispatchers.IO) {
                val rep = runCatching { localEngine().refillForBucket(scope.bucketId, maxNew = 35) }.getOrNull()
                if (rep != null && rep.added() > 0) {
                    withContext(Dispatchers.Main) { schedulePrefetch() }
                }
            }
        }
    }

    fun createPlaylist(name: String, emoji: String = "🎵", onCreated: ((String) -> Unit)? = null) = viewModelScope.launch {
        if (useRemote || name.isBlank()) return@launch
        val (created, bList) = withContext(Dispatchers.IO) {
            val e = localEngine()
            val row = e.createPlaylist(name, emoji)
            row to e.listBuckets(includeSocial = false)
        }
        buckets = bList
        refreshCurrentTrackBuckets(rec)
        markDataDirtyAndSync()
        status = "Created playlist ${created.emoji} ${created.name}"
        onCreated?.invoke(created.id)
    }

    fun renamePlaylist(bucketId: String, newName: String, emoji: String? = null) = viewModelScope.launch {
        if (useRemote) return@launch
        withContext(Dispatchers.IO) { localEngine().renamePlaylist(bucketId, newName, emoji) }
        refreshBucketsAndSocial()
        markDataDirtyAndSync()
    }

    fun deletePlaylist(bucketId: String) = viewModelScope.launch {
        if (useRemote) return@launch
        withContext(Dispatchers.IO) { localEngine().deletePlaylist(bucketId) }
        if ((activeScope as? LocalEngine.FeedScope.Bucket)?.bucketId == bucketId) {
            activeScope = LocalEngine.FeedScope.Global
            activeScopeLabel = "Global"
            invalidateCriteriaQueues()
            recommendationCriteria = withContext(Dispatchers.IO) { localEngine().recommendationCriteria() }
            prefs.edit().putString("active_scope_key", "global").putString("active_scope_label", "Global").apply()
        }
        refreshBucketsAndSocial()
        markDataDirtyAndSync()
    }

    fun loadBucketTracks(bucketId: String) = viewModelScope.launch {
        if (useRemote) { selectedBucketTracks = emptyList(); return@launch }
        selectedBucketTracks = withContext(Dispatchers.IO) {
            runCatching { localEngine().bucketTracks(bucketId) }.getOrDefault(emptyList())
        }
    }

    fun setTrackBucket(target: Recommendation, bucketId: String, rating: String) = viewModelScope.launch {
        if (useRemote) return@launch
        withContext(Dispatchers.IO) { localEngine().setTrackBucket(target, bucketId, rating) }
        refreshBucketsAndSocial()
        loadHistory()
        loadBucketTracks(bucketId)
        markDataDirtyAndSync()
    }

    /**
     * Remove a song from a playlist (purging its training effect on that playlist's algorithm)
     * and return a [PendingRemovalUndo] token so the UI can display an Undo snackbar.
     */
    fun removeTrackFromPlaylist(
        target: Recommendation,
        bucketId: String,
        bucketName: String,
        onRemoved: (PendingRemovalUndo) -> Unit,
    ) = viewModelScope.launch {
        if (useRemote) return@launch
        val prevRating = withContext(Dispatchers.IO) {
            localEngine().removeTrackFromBucket(target, bucketId)
        } ?: "like"
        invalidatePrefetch("track removed from playlist $bucketName")
        refreshBucketsAndSocial()
        loadHistory()
        loadBucketTracks(bucketId)
        if ((activeScope as? LocalEngine.FeedScope.Bucket)?.bucketId == bucketId) {
            schedulePrefetch()
        }
        markDataDirtyAndSync()
        onRemoved(PendingRemovalUndo(target, bucketId, bucketName, prevRating))
    }

    fun undoRemoveTrackFromPlaylist(undo: PendingRemovalUndo) = viewModelScope.launch {
        if (useRemote) return@launch
        withContext(Dispatchers.IO) {
            localEngine().restoreTrackToBucket(undo.track, undo.bucketId, undo.previousRating)
        }
        invalidatePrefetch("track restored to playlist ${undo.bucketName}")
        refreshBucketsAndSocial()
        loadHistory()
        loadBucketTracks(undo.bucketId)
        if ((activeScope as? LocalEngine.FeedScope.Bucket)?.bucketId == undo.bucketId) {
            schedulePrefetch()
        }
        markDataDirtyAndSync()
        status = "Restored “${undo.track.title}” to ${undo.bucketName}"
    }

    // ---- Paste YouTube URL to Seed Radio ----

    fun parseYouTubeUrlForRadio(rawUrl: String, onParsed: (ShareParser.ParsedShare?) -> Unit) = viewModelScope.launch {
        val parsed = withContext(Dispatchers.IO) {
            ShareParser.parseSync(rawUrl, fetchOembed = allowOnlineLookup)
        }
        onParsed(parsed)
    }

    fun seedRadioFromYouTubeUrl(
        artist: String,
        title: String,
        videoId: String,
        alsoLove: Boolean,
        alsoAddToActivePlaylist: Boolean,
    ) = viewModelScope.launch {
        if (useRemote || artist.isBlank() || title.isBlank()) return@launch
        busy = true
        status = "Seeding Radio: $artist – $title…"
        try {
            val enriched = withContext(Dispatchers.IO) {
                val e = localEngine()
                val saved = e.addManualSeed(artist.trim(), title.trim(), videoId.trim(), alsoLove = alsoLove)
                val en = if (allowOnlineLookup) runCatching { e.enrichRecommendation(saved) }.getOrNull() ?: saved else saved
                val scope = activeScope
                if (alsoAddToActivePlaylist && scope is LocalEngine.FeedScope.Bucket) {
                    e.setTrackBucket(en, scope.bucketId, if (alsoLove) "love" else "like")
                }
                en
            }
            refreshBucketsAndSocial()
            loadHistory()
            markDataDirtyAndSync()
            startRadio(enriched)
        } catch (e: Exception) {
            DebugLog.error("seedRadioFromYouTubeUrl failed", e)
            status = "Radio seed failed: ${e.message}"
        } finally {
            busy = false
        }
    }

    // ---- YouTube Liked Songs Importer (as "Loved" with non-song filtering) & Skip List ----

    fun refreshSkipList() = viewModelScope.launch {
        if (useRemote) return@launch
        skipList = withContext(Dispatchers.IO) {
            runCatching { localEngine().skipList() }.getOrDefault(emptyList())
        }
    }

    fun addSkipArtist(name: String) = viewModelScope.launch {
        if (useRemote || name.isBlank()) return@launch
        val updated = withContext(Dispatchers.IO) {
            val e = localEngine()
            e.addToSkipList(name)
            e.skipList()
        }
        skipList = updated
        // Re-classify any open review list immediately so the user sees the artist move to Filtered Out!
        if (ytLikedReviewItems.isNotEmpty()) {
            ytLikedReviewItems = YouTubeLikedClassifier.classifyAll(ytLikedReviewItems.map { it.video }, updated)
        }
        markDataDirtyAndSync()
    }

    fun removeSkipArtist(name: String) = viewModelScope.launch {
        if (useRemote) return@launch
        val updated = withContext(Dispatchers.IO) {
            val e = localEngine()
            e.removeFromSkipList(name)
            e.skipList()
        }
        skipList = updated
        markDataDirtyAndSync()
    }

    fun fetchYouTubeLikedForReview(onNeedConsent: (PendingIntent) -> Unit) {
        if (useRemote) { ytStatus = "Import runs with the on-device engine"; return }
        runWithYouTubeToken(onNeedConsent) { token ->
            viewModelScope.launch {
                ytLikedLoading = true
                ytLikedProgress = "Fetching liked videos from YouTube…"
                try {
                    val classified = withContext(Dispatchers.IO) {
                        val videos = YouTubeExporter.fetchAllLikedVideos(token) { count ->
                            viewModelScope.launch(Dispatchers.Main) {
                                ytLikedProgress = "Fetched $count liked videos…"
                            }
                        }
                        val skip = localEngine().skipList()
                        YouTubeLikedClassifier.classifyAll(videos, skip)
                    }
                    ytLikedReviewItems = classified
                    ytLikedReviewOpen = true
                    val acc = classified.count { it.accepted }
                    ytStatus = "Loaded ${classified.size} liked videos ($acc songs, ${classified.size - acc} filtered out)"
                } catch (e: Exception) {
                    DebugLog.error("fetchYouTubeLikedForReview failed", e)
                    ytStatus = "YouTube Liked fetch failed: ${e.message}"
                } finally {
                    ytLikedLoading = false
                    ytLikedProgress = ""
                    ytBusy = false
                }
            }
        }
    }

    fun loadYouTubeLikedFromFileUri(ctx: Context, uri: Uri) = viewModelScope.launch {
        if (useRemote) return@launch
        ytLikedLoading = true
        ytLikedProgress = "Reading liked videos file…"
        try {
            val classified = withContext(Dispatchers.IO) {
                val raw = ctx.contentResolver.openInputStream(uri)!!.use { it.readBytes() }
                val text = String(raw, Charsets.UTF_8)
                val videos = YouTubeLikedClassifier.parseExportedJson(text)
                val skip = localEngine().skipList()
                YouTubeLikedClassifier.classifyAll(videos, skip)
            }
            if (classified.isEmpty()) {
                ytStatus = "No YouTube liked videos found in that file."
            } else {
                ytLikedReviewItems = classified
                ytLikedReviewOpen = true
                val acc = classified.count { it.accepted }
                ytStatus = "Parsed ${classified.size} videos ($acc songs, ${classified.size - acc} filtered out)"
            }
        } catch (e: Exception) {
            DebugLog.error("loadYouTubeLikedFromFileUri failed", e)
            ytStatus = "File import failed: ${e.message}"
        } finally {
            ytLikedLoading = false
            ytLikedProgress = ""
        }
    }

    fun dismissYouTubeLikedReview() {
        ytLikedReviewOpen = false
    }

    fun commitYouTubeLikedImport(selectedItems: List<YouTubeLikedClassifier.ClassifiedVideo>) = viewModelScope.launch {
        if (useRemote) return@launch
        ytLikedReviewOpen = false
        if (selectedItems.isEmpty()) return@launch
        busy = true
        status = "Importing ${selectedItems.size} songs as Loved…"
        try {
            val summary = withContext(Dispatchers.IO) {
                localEngine().importLikedSongsAsLoved(selectedItems)
            }
            ytStatus = summary.toString()
            status = summary.toString()
            invalidatePrefetch("youtube liked import")
            loadHistory()
            refreshEngineInfo()
            schedulePrefetch()
            markDataDirtyAndSync()
        } catch (e: Exception) {
            DebugLog.error("commitYouTubeLikedImport failed", e)
            ytStatus = "Import failed: ${e.message}"
            status = "Import failed: ${e.message}"
        } finally {
            busy = false
        }
    }

    // ---- Social Circle (Share / Import Portable Friend Profiles) ----

    fun updateSocialDisplayName(name: String) {
        socialDisplayName = name.trim().ifEmpty { "Brian" }
        prefs.edit().putString("social_display_name", socialDisplayName).apply()
    }

    fun shareMyProfile(ctx: Context, bucketIds: List<String>? = null, includeGlobalLikes: Boolean = true) = viewModelScope.launch {
        if (useRemote) return@launch
        val json = withContext(Dispatchers.IO) {
            localEngine().exportShareableProfile(socialDisplayName, bucketIds, includeGlobalLikes)
        }
        val slug = socialDisplayName.lowercase().replace(Regex("[^a-z0-9]+"), "_").trim('_').ifEmpty { "friend" }
        shareText(ctx, "musicfinder-profile-$slug.mfprofile.json", "Music Finder profile — $socialDisplayName", json)
    }

    fun importSocialProfileUri(ctx: Context, uri: Uri) = viewModelScope.launch {
        if (useRemote) return@launch
        busy = true
        try {
            val sum = withContext(Dispatchers.IO) {
                val raw = ctx.contentResolver.openInputStream(uri)!!.use { it.readBytes() }
                val text = String(raw, Charsets.UTF_8)
                localEngine().importSocialProfile(text)
            }
            status = sum.toString()
            refreshBucketsAndSocial()
            scheduleDebouncedSync()
        } catch (e: Exception) {
            DebugLog.error("Social profile import failed", e)
            status = "Friend import failed: ${e.message}"
        } finally {
            busy = false
        }
    }

    fun deleteSocialPeer(peerId: String) = viewModelScope.launch {
        if (useRemote) return@launch
        withContext(Dispatchers.IO) { localEngine().deleteSocialPeer(peerId) }
        if ((activeScope as? LocalEngine.FeedScope.SocialFriend)?.peerId == peerId) {
            activeScope = LocalEngine.FeedScope.Global
            activeScopeLabel = "Global"
        }
        refreshBucketsAndSocial()
        scheduleDebouncedSync()
    }

    // ---- Perpetual Posterity Exports (CSV, M3U8, Full .ZIP Archive) ----

    fun shareCsv(ctx: Context, scope: String = "liked_and_loved", label: String = "Liked & Loved") = viewModelScope.launch {
        if (useRemote) return@launch
        val csv = withContext(Dispatchers.IO) { ArchiveExporter.exportCsv(localEngine().store, scope) }
        val date = LocalDate.now().toString()
        val slug = label.lowercase().replace(Regex("[^a-z0-9]+"), "_").trim('_').ifEmpty { "library" }
        shareText(ctx, "musicfinder-$slug-$date.csv", "Music Finder CSV ($label)", csv)
    }

    fun exportCsvToUri(ctx: Context, uri: Uri, scope: String = "liked_and_loved") = viewModelScope.launch {
        if (useRemote) return@launch
        try {
            withContext(Dispatchers.IO) {
                val csv = ArchiveExporter.exportCsv(localEngine().store, scope)
                ctx.contentResolver.openOutputStream(uri)!!.use { it.write(csv.toByteArray(Charsets.UTF_8)) }
            }
            status = "Saved CSV archive successfully"
        } catch (e: Exception) {
            status = "CSV save failed: ${e.message}"
        }
    }

    fun exportM3u8ToUri(ctx: Context, uri: Uri, scope: String = "liked_and_loved", title: String = "Music Finder") = viewModelScope.launch {
        if (useRemote) return@launch
        try {
            withContext(Dispatchers.IO) {
                val m3u = ArchiveExporter.exportM3u8(localEngine().store, scope, title)
                ctx.contentResolver.openOutputStream(uri)!!.use { it.write(m3u.toByteArray(Charsets.UTF_8)) }
            }
            status = "Saved M3U8 playlist successfully"
        } catch (e: Exception) {
            status = "M3U8 save failed: ${e.message}"
        }
    }

    private fun buildPosterityZipBytes(): ByteArray {
        val (s, ts) = collectSyncSettings()
        val dbFile = getApplication<Application>().getDatabasePath("musicfinder_engine.db")
        val e = localEngine()
        return ArchiveExporter.buildPosterityZip(
            store = e.store, dials = e.dials(), settings = s, settingsUpdatedAt = ts,
            now = System.currentTimeMillis() / 1000.0, sqliteDbFile = dbFile,
        )
    }

    fun exportPosterityZipToUri(ctx: Context, uri: Uri) = viewModelScope.launch {
        if (useRemote) return@launch
        busy = true
        status = "Building full Posterity archive (.zip)…"
        try {
            val sizeKb = withContext(Dispatchers.IO) {
                val bytes = buildPosterityZipBytes()
                ctx.contentResolver.openOutputStream(uri)!!.use { it.write(bytes) }
                bytes.size / 1024
            }
            status = "Saved full Posterity archive ($sizeKb KB)"
        } catch (e: Exception) {
            DebugLog.error("Posterity ZIP save failed", e)
            status = "Archive save failed: ${e.message}"
        } finally {
            busy = false
        }
    }

    fun sharePosterityZip(ctx: Context) = viewModelScope.launch {
        if (useRemote) return@launch
        busy = true
        status = "Packaging full Posterity archive (.zip)…"
        try {
            val file = withContext(Dispatchers.IO) {
                val bytes = buildPosterityZipBytes()
                val dir = File(ctx.cacheDir, "shared").apply { mkdirs() }
                File(dir, "musicfinder-archive-${LocalDate.now()}.zip").apply { writeBytes(bytes) }
            }
            val uri = FileProvider.getUriForFile(ctx, ctx.packageName + ".files", file)
            val send = Intent(Intent.ACTION_SEND).apply {
                type = "application/zip"
                putExtra(Intent.EXTRA_SUBJECT, "Music Finder Perpetual Posterity Archive")
                putExtra(Intent.EXTRA_STREAM, uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            ctx.startActivity(Intent.createChooser(send, "Share Posterity Archive").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            status = "Archive ready (${file.length() / 1024} KB)"
        } catch (e: Exception) {
            status = "Archive share failed: ${e.message}"
        } finally {
            busy = false
        }
    }

    // ---- Official YouTube Data API v3 Export ----

    fun updateYtAutoSync(on: Boolean) {
        ytAutoSync = on
        prefs.edit().putBoolean("yt_auto_sync", on).apply()
        YouTubeSyncWorker.schedule(getApplication(), on && ytConnected && !useRemote)
        if (on && ytConnected) YouTubeSyncWorker.enqueueSoon(getApplication(), delaySec = 1)
    }

    fun updateYtSyncIncludeLikes(on: Boolean) {
        ytSyncIncludeLikes = on
        prefs.edit().putBoolean("yt_sync_include_likes", on).apply()
        markDataDirtyAndSync()
    }

    fun updateYtSyncPlaylists(on: Boolean) {
        ytSyncPlaylists = on
        prefs.edit().putBoolean("yt_sync_playlists", on).apply()
        markDataDirtyAndSync()
    }

    fun refreshYtSyncStatus() {
        ytSyncLastReport = prefs.getString("yt_sync_last_report", "") ?: ""
        ytSyncLastAt = prefs.getLong("yt_sync_last_at", 0L)
    }

    /** Foreground "Sync now": asks for YouTube permission if needed, then runs a full sync pass. */
    fun syncYouTubeNow(onNeedConsent: (PendingIntent) -> Unit) {
        if (useRemote) { ytStatus = "YouTube sync runs with the on-device engine"; return }
        runWithYouTubeToken(onNeedConsent) { token ->
            viewModelScope.launch {
                ytStatus = "Syncing with YouTube…"
                try {
                    val rep = withContext(Dispatchers.IO) { YouTubeSyncRunner.runOnce(getApplication(), token) }
                    ytStatus = rep.toString()
                    if (ytAutoSync) YouTubeSyncWorker.schedule(getApplication(), true)
                    refreshBucketsAndSocial()
                    if (googleSyncEnabled) markDataDirtyAndSync()
                } catch (e: Exception) {
                    DebugLog.error("YouTube sync now failed", e)
                    ytStatus = "YouTube sync failed: ${e.message}"
                } finally {
                    refreshYtSyncStatus()
                    ytBusy = false
                }
            }
        }
    }

    private fun runWithYouTubeToken(onNeedConsent: (PendingIntent) -> Unit, action: (String) -> Unit) = viewModelScope.launch {
        ytBusy = true
        ytStatus = "Connecting to YouTube…"
        when (val res = YouTubeExporter.authorize(getApplication())) {
            is YouTubeExporter.AuthResult.Authorized -> {
                ytConnected = true
                prefs.edit().putBoolean("yt_export_connected", true).apply()
                if (ytAutoSync) YouTubeSyncWorker.schedule(getApplication(), !useRemote)
                action(res.accessToken)
            }
            is YouTubeExporter.AuthResult.NeedsResolution -> {
                pendingYtAction = action
                ytBusy = false
                ytStatus = "Waiting for YouTube permission…"
                onNeedConsent(res.pendingIntent)
            }
            is YouTubeExporter.AuthResult.Failed -> {
                ytBusy = false
                ytStatus = res.message
            }
        }
    }

    fun onYouTubeConsentResult(data: Intent?) = viewModelScope.launch {
        val action = pendingYtAction
        pendingYtAction = null
        ytBusy = true
        when (val res = YouTubeExporter.parseResolutionIntent(getApplication(), data)) {
            is YouTubeExporter.AuthResult.Authorized -> {
                ytConnected = true
                prefs.edit().putBoolean("yt_export_connected", true).apply()
                if (action != null) action(res.accessToken)
                else {
                    ytBusy = false
                    ytStatus = "YouTube Export connected"
                }
            }
            is YouTubeExporter.AuthResult.Failed -> {
                ytBusy = false
                ytStatus = res.message
            }
            is YouTubeExporter.AuthResult.NeedsResolution -> {
                ytBusy = false
                ytStatus = "Additional YouTube consent needed."
            }
        }
    }

    fun connectAndLoadYouTubePlaylists(onNeedConsent: (PendingIntent) -> Unit) {
        runWithYouTubeToken(onNeedConsent) { token ->
            viewModelScope.launch {
                try {
                    val pls = withContext(Dispatchers.IO) { YouTubeExporter.listMyPlaylists(token) }
                    ytPlaylists = pls
                    ytStatus = "Connected · ${pls.size} YouTube playlist(s) loaded"
                } catch (e: Exception) {
                    DebugLog.error("YouTube listMyPlaylists failed", e)
                    ytStatus = "YouTube error: ${e.message}"
                } finally {
                    ytBusy = false
                }
            }
        }
    }

    fun disconnectYouTube() {
        ytConnected = false
        ytAutoSync = false
        ytPlaylists = emptyList()
        ytStatus = "YouTube Export disconnected."
        prefs.edit().putBoolean("yt_export_connected", false).putBoolean("yt_auto_push_love", false)
            .putBoolean("yt_auto_sync", false).apply()
        YouTubeSyncWorker.schedule(getApplication(), false)
    }

    private fun tracksForExportSource(source: String): List<Recommendation> {
        val e = localEngine()
        return when {
            source == "loved" -> e.ratedHistory("love", 500).map { it.rec }
            source == "liked_and_loved" -> e.ratedHistory(null, 1000).filter { it.rating == "love" || it.rating == "like" }.map { it.rec }
            source == "friends" -> e.bucketTracks(LocalEngine.FRIENDS_BUCKET_ID).map { it.rec }
            source.startsWith("bucket:") -> e.bucketTracks(source.removePrefix("bucket:")).map { it.rec }
            else -> emptyList()
        }
    }

    fun pushToYouTube(
        source: String,
        pushToLiked: Boolean,
        targetPlaylistId: String?,
        newPlaylistTitle: String? = null,
        newPlaylistPrivacy: String = "private",
        linkBucketId: String? = null,
        onNeedConsent: (PendingIntent) -> Unit,
    ) {
        runWithYouTubeToken(onNeedConsent) { token ->
            viewModelScope.launch {
                ytProgressText = "Preparing tracks…"
                try {
                    val rep = withContext(Dispatchers.IO) {
                        val tracks = tracksForExportSource(source)
                        YouTubeExporter.pushBatch(
                            token = token,
                            engine = localEngine(),
                            tracks = tracks,
                            pushToLiked = pushToLiked,
                            targetPlaylistId = targetPlaylistId,
                            newPlaylistTitle = newPlaylistTitle,
                            newPlaylistPrivacy = newPlaylistPrivacy,
                            linkBucketId = linkBucketId,
                            onProgress = { done, total, label ->
                                viewModelScope.launch(Dispatchers.Main) {
                                    ytProgressText = if (total > 0) "($done/$total) $label" else label
                                }
                            },
                        )
                    }
                    ytStatus = rep.toString()
                    ytProgressText = ""
                    refreshBucketsAndSocial()
                    scheduleDebouncedSync()
                } catch (e: Exception) {
                    DebugLog.error("YouTube pushBatch failed", e)
                    ytStatus = "YouTube push failed: ${e.message}"
                    ytProgressText = ""
                } finally {
                    ytBusy = false
                }
            }
        }
    }

    /** Zero-OAuth instant fallback: opens up to 50 resolved songs as a playable YouTube temporary playlist! */
    fun openTempYouTubePlaylist(ctx: Context, source: String) = viewModelScope.launch {
        if (useRemote) return@launch
        val urls = withContext(Dispatchers.IO) {
            val vids = tracksForExportSource(source).map { it.videoId }.filter { it.length == 11 }
            YouTubeExporter.buildTempPlaylistUrls(vids)
        }
        val first = urls.firstOrNull()
        if (first == null) {
            status = "No tracks with resolved YouTube video IDs in this list yet."
            return@launch
        }
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(first)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        runCatching { ctx.startActivity(intent) }.onFailure { status = "Couldn't open YouTube: ${it.message}" }
    }

    fun resetAllGenresOn() = viewModelScope.launch {
        if (dials.enabledGenres == null) return@launch
        dials = dials.copy(enabledGenres = null)
        invalidatePrefetch("all genres on")
        persistDials()
        runCatching { withContext(Dispatchers.IO) { engine().setDials(dials.lane, dials.preset, null) } }
        loadNext()
    }

    fun importUri(ctx: Context, uri: Uri) = viewModelScope.launch {
        busy = true
        try {
            val summary = withContext(Dispatchers.IO) {
                val raw = ctx.contentResolver.openInputStream(uri)!!.use { it.readBytes() }
                val text = if (raw.size > 2 && raw[0] == 0x1f.toByte() && raw[1] == 0x8b.toByte()) {
                    java.util.zip.GZIPInputStream(raw.inputStream()).bufferedReader().readText()
                } else String(raw, Charsets.UTF_8)
                DebugLog.call("import file") { localEngine().importText(text) }
            }
            status = "Imported: $summary"
            refreshDials()
            loadNext()
        } catch (e: Exception) {
            DebugLog.error("import failed", e)
            status = "Import failed: ${e.message}"
        } finally {
            busy = false
        }
    }

    fun reimportBundled() = viewModelScope.launch {
        val ok = withContext(Dispatchers.IO) {
            val app = getApplication<Application>()
            LocalEngineHolder.firstRun(app, localEngine())
        }
        status = if (ok) "Bundled seed re-imported (ratings kept)" else "No bundled seed in this build"
        loadNext()
    }

    fun recalibrate() = viewModelScope.launch {
        val c = withContext(Dispatchers.IO) {
            DebugLog.call("recalibrate") { localEngine().recalibrate() }
        }
        status = "Calibration: ${c.kind} (n=${c.n})"
    }

    fun refreshEngineInfo() = viewModelScope.launch {
        engineInfo = withContext(Dispatchers.IO) {
            try {
                localEngine().stats().entries.joinToString("\n") { "${it.key}: ${it.value}" }
            } catch (e: Exception) {
                "on-device engine unavailable: ${e.message}"
            }
        }
    }

    fun shareText(ctx: Context, fileName: String, subject: String, text: String) {
        try {
            val dir = File(ctx.cacheDir, "shared").apply { mkdirs() }
            val f = File(dir, fileName).apply { writeText(text) }
            val uri = FileProvider.getUriForFile(ctx, ctx.packageName + ".files", f)
            val send = Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_SUBJECT, subject)
                putExtra(Intent.EXTRA_STREAM, uri)
                putExtra(Intent.EXTRA_TEXT, text.takeLast(20_000))
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            ctx.startActivity(Intent.createChooser(send, subject).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (e: Exception) {
            DebugLog.error("share failed", e)
            status = "share failed: ${e.message}"
        }
    }

    fun exportData(ctx: Context) = viewModelScope.launch {
        try {
            val json = withContext(Dispatchers.IO) {
                if (useRemote) DebugLog.call("export") { engine().exportJson() }
                else {
                    val (s, ts) = collectSyncSettings()
                    DebugLog.call("export sync snapshot") { localEngine().exportSyncSnapshot(s, ts) }
                }
            }
            shareText(ctx, "musicfinder-profile-sync.json", "Music Finder full profile backup", json)
        } catch (e: Exception) {
            status = "export failed: ${e.message}"
        }
    }
}

/** New chips appear ON. Local constraint is kept; all-on collapses to unconstrained (null). */
internal fun mergeEnabledGenres(
    localEnabled: List<String>?,
    prevAvailable: List<String>,
    remoteAvailable: List<String>,
    remoteEnabled: List<String>?,
): List<String>? {
    if (localEnabled == null && prevAvailable.isEmpty()) return remoteEnabled
    if (localEnabled == null) return null
    val prevAvail = prevAvailable.toSet()
    val newlyOn = if (prevAvail.isEmpty()) emptyList() else remoteAvailable.filter { it !in prevAvail }
    val kept = (localEnabled + newlyOn).distinct()
    return if (remoteAvailable.isNotEmpty() && kept.containsAll(remoteAvailable)) null else kept
}
