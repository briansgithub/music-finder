package com.brian.musicrec.ui

import android.content.ClipboardManager
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.PlaylistAdd
import androidx.compose.material.icons.automirrored.filled.Undo
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Casino
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentPaste
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.Groups
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Link
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Radio
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.ThumbDown
import androidx.compose.material.icons.filled.ThumbUp
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.outlined.SentimentNeutral
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import com.brian.musicrec.core.YtmHandoff
import com.brian.musicrec.core.Recommendation
import com.brian.musicrec.core.engine.DiscoveryMix
import com.brian.musicrec.core.engine.DiscoveryTrait
import com.brian.musicrec.core.engine.GenreTaxonomy
import com.brian.musicrec.core.engine.LocalEngine
import com.brian.musicrec.core.engine.normalizeKey
import com.brian.musicrec.media.PreviewPlayer
import kotlin.math.abs

@Composable
private fun rememberYtmAppIcon(ctx: Context): ImageBitmap? = remember(ctx) {
    runCatching {
        val drawable = ctx.packageManager.getApplicationIcon(YtmHandoff.YTM_PACKAGE)
        val size = 72
        val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        drawable.setBounds(0, 0, size, size)
        drawable.draw(canvas)
        bmp.asImageBitmap()
    }.getOrNull()
}

@Composable
fun ArtworkBox(
    artworkUrl: String,
    seedKey: String,
    modifier: Modifier = Modifier,
    cornerRadius: Int = 20,
) {
    val hue = abs(seedKey.hashCode()) % 360
    val grad = remember(hue) {
        val c1 = Color.hsl(hue.toFloat(), 0.45f, 0.22f)
        val c2 = Color.hsl(((hue + 48) % 360).toFloat(), 0.50f, 0.12f)
        Brush.linearGradient(listOf(c1, c2))
    }
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(cornerRadius.dp))
            .background(grad),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            Icons.Default.MusicNote,
            contentDescription = null,
            tint = Color.White.copy(alpha = 0.25f),
            modifier = Modifier.fillMaxSize(0.38f),
        )
        if (artworkUrl.isNotBlank()) {
            AsyncImage(
                model = artworkUrl,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun DiscoverScreen(vm: RecViewModel, contentPadding: PaddingValues) {
    val ctx = LocalContext.current
    val rec = vm.rec
    val previewState by vm.previewPlayer.state.collectAsState()
    val ytmIcon = rememberYtmAppIcon(ctx)
    var fixOpen by remember { mutableStateOf(false) }
    var filtersOpen by remember { mutableStateOf(false) }
    var knownTrack by remember { mutableStateOf<Recommendation?>(null) }
    var traitTrack by remember { mutableStateOf<Recommendation?>(null) }
    var bucketSheetOpen by remember { mutableStateOf(false) }
    var newPlaylistOpen by remember { mutableStateOf(false) }
    var urlRadioOpen by remember { mutableStateOf(false) }

    LaunchedEffect(filtersOpen) {
        if (filtersOpen) vm.refreshGenreCounts()
    }

    Column(
        modifier = Modifier
            .padding(contentPadding)
            .padding(horizontal = 16.dp)
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        // Active Recommendation Algorithm / Feed Scope Switcher (Global · Friends · Vibe Playlists · Social Friends)
        if (!vm.useRemote) {
            LazyRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth(),
            ) {
                item(key = "scope_global") {
                    FilterChip(
                        selected = vm.activeScope is LocalEngine.FeedScope.Global,
                        onClick = { vm.switchScope(LocalEngine.FeedScope.Global, "Global") },
                        label = { Text("🌐 Global") },
                    )
                }
                items(vm.buckets, key = { "scope_${it.bucket.id}" }) { bs ->
                    val b = bs.bucket
                    val selected = (vm.activeScope as? LocalEngine.FeedScope.Bucket)?.bucketId == b.id
                    val countTag = if (bs.trackCount > 0) " (${bs.trackCount})" else ""
                    FilterChip(
                        selected = selected,
                        onClick = { vm.switchScope(LocalEngine.FeedScope.Bucket(b.id), b.name) },
                        label = { Text("${b.emoji.ifBlank { "🎵" }} ${b.name}$countTag") },
                    )
                }
                items(vm.socialPeers, key = { "peer_blend_${it.peerId}" }) { peer ->
                    val isBlend = (vm.activeScope as? LocalEngine.FeedScope.SocialFriend)?.let {
                        it.peerId == peer.peerId && it.blendWithSelf
                    } == true
                    FilterChip(
                        selected = isBlend,
                        onClick = { vm.switchScope(LocalEngine.FeedScope.SocialFriend(peer.peerId, blendWithSelf = true), "Blend: ${peer.displayName}") },
                        label = { Text("✨ Blend: ${peer.displayName}") },
                    )
                }
                item(key = "scope_new") {
                    OutlinedButton(
                        onClick = { newPlaylistOpen = true },
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 0.dp),
                        modifier = Modifier.height(32.dp),
                        shape = RoundedCornerShape(10.dp),
                    ) {
                        Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(3.dp))
                        Text("Playlist", style = MaterialTheme.typography.labelMedium)
                    }
                }
                item(key = "scope_yt_url_radio") {
                    OutlinedButton(
                        onClick = { urlRadioOpen = true },
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 0.dp),
                        modifier = Modifier.height(32.dp),
                        shape = RoundedCornerShape(10.dp),
                    ) {
                        Icon(Icons.Default.Link, contentDescription = null, modifier = Modifier.size(15.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("YT Radio", style = MaterialTheme.typography.labelMedium)
                    }
                }
            }
        }

        // Active Seed Radio banner
        val detour = vm.discoveryDetour
        if (detour != null) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(detour.trait?.let { "Keep the ${it.label.lowercase()}" } ?: "Radio detour")
                    Text("${detour.anchor.title} · ${3 - detour.remaining} of 3", style = MaterialTheme.typography.bodySmall)
                }
                TextButton(onClick = { vm.endDiscoveryDetour() }, enabled = !vm.busy) { Text("Return to feed") }
            }
        } else if (vm.radioLabel.isNotEmpty()) {
            Surface(
                color = MaterialTheme.colorScheme.secondaryContainer,
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Icon(Icons.Default.Radio, contentDescription = null, tint = MaterialTheme.colorScheme.secondary)
                    Column(Modifier.weight(1f)) {
                        Text("Seed Radio · streaming tracks like this song", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.secondary)
                        Text(vm.radioLabel, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    if (vm.radioLoading) CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                    IconButton(onClick = { vm.clearRadio() }) {
                        Icon(Icons.Default.Close, contentDescription = "Exit radio")
                    }
                }
            }
        }

        vm.discoveryNotice?.let {
            Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.secondary)
        }

        // Main recommendation card
        Card(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(24.dp),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
        ) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                when {
                    vm.busy && rec == null -> {
                        Box(Modifier.fillMaxWidth().height(260.dp), contentAlignment = Alignment.Center) {
                            Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                                CircularProgressIndicator()
                                Text("Finding your next track…", style = MaterialTheme.typography.bodyMedium)
                            }
                        }
                    }
                    rec == null -> {
                        Column(Modifier.padding(vertical = 24.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            Text("No matching tracks left", style = MaterialTheme.typography.titleMedium)
                            Text(
                                vm.freshExhausted ?: if (vm.genreRefilling) "Fetching fresh tracks for your selected genres…"
                                else "Try enabling more genres, tapping Random, or running Refill in Settings.",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                if (vm.freshExhausted != null && !vm.freshExpand90) {
                                    Button(onClick = { vm.expandFreshAndRetry() }) { Text("Widen to 90 days") }
                                }
                                FilledTonalButton(onClick = { vm.resetAllGenresOn(); vm.applyLane("auto") }) { Text("Reset filters") }
                                OutlinedButton(onClick = { vm.tossRandomSong() }) { Text("Random") }
                            }
                        }
                    }
                    else -> {
                        // Hero album art + overlay badges
                        Box(Modifier.fillMaxWidth().aspectRatio(1.48f)) {
                            ArtworkBox(
                                artworkUrl = rec.artworkUrl,
                                seedKey = "${rec.artist}::${rec.title}",
                                modifier = Modifier.fillMaxSize(),
                                cornerRadius = 18,
                            )
                            Row(
                                modifier = Modifier.align(Alignment.TopStart).padding(10.dp),
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                BadgePill(
                                    rec.laneLabel.ifEmpty { rec.lane },
                                    if (rec.slot == "wildcard") Color(0xCC9333EA) else Color(0xCC0E1015),
                                    Color.White,
                                )
                                if (!rec.isKnownArtist && rec.slot != "wildcard") {
                                    BadgePill("New artist", Color(0xCC0EA5E9), Color.White)
                                }
                            }
                            val label = rec.matchLabel.ifEmpty { "conf ${"%.2f".format(rec.confidence)}" }
                            BadgePill(
                                label,
                                when (rec.slot) {
                                    "exploration" -> Color(0xCC8B5CF6)
                                    "wildcard" -> Color(0xCC9333EA)
                                    else -> Color(0xCC0E1015)
                                },
                                Color.White,
                                modifier = Modifier.align(Alignment.TopEnd).padding(10.dp),
                            )
                            BadgePill(
                                if (rec.ytmHandoff == "watch") "Exact YTM" else "YTM search",
                                if (rec.ytmHandoff == "watch") Color(0xCC10B981) else Color(0xCC475569),
                                Color.White,
                                modifier = Modifier.align(Alignment.BottomEnd).padding(10.dp),
                            )
                        }

                        // Track identity
                        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(
                                rec.title,
                                style = MaterialTheme.typography.headlineSmall.copy(fontWeight = FontWeight.Bold),
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                rec.artist,
                                style = MaterialTheme.typography.titleMedium,
                                color = MaterialTheme.colorScheme.primary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            val sub = listOfNotNull(
                                rec.album.takeIf { it.isNotBlank() },
                                rec.releaseDate.take(4).takeIf { it.length == 4 },
                            ).joinToString(" · ")
                            if (sub.isNotEmpty()) {
                                Text(sub, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }

                        if (rec.tags.isNotEmpty()) {
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                rec.tags.take(6).forEach { tag ->
                                    Surface(
                                        color = MaterialTheme.colorScheme.surfaceContainerHighest,
                                        shape = RoundedCornerShape(8.dp),
                                    ) {
                                        Text(
                                            tag,
                                            style = MaterialTheme.typography.labelSmall,
                                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                }
                            }
                        }

                        // PRIMARY HERO CONTROL: prominent 30-second preview Play/Pause + interactive scrub slider
                        if (vm.previewsEnabled) {
                            val key = normalizeKey(rec.artist, rec.title)
                            val active = previewState.playingKey == key
                            var isDragging by remember(key) { mutableStateOf(false) }
                            var dragFraction by remember(key) { mutableFloatStateOf(0f) }
                            val displayFraction = if (isDragging) dragFraction else if (active) previewState.progress else 0f
                            val durMs = if (active) previewState.durationMs else 30_000
                            val shownPosMs = PreviewPlayer.clampSeekMs(displayFraction, durMs)

                            Surface(
                                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                                shape = RoundedCornerShape(18.dp),
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                                ) {
                                    FilledIconButton(
                                        onClick = { vm.togglePreview(rec) },
                                        colors = IconButtonDefaults.filledIconButtonColors(
                                            containerColor = MaterialTheme.colorScheme.primary,
                                            contentColor = MaterialTheme.colorScheme.onPrimary,
                                        ),
                                        modifier = Modifier.size(54.dp),
                                    ) {
                                        if (active && previewState.isLoading) {
                                            CircularProgressIndicator(
                                                Modifier.size(24.dp),
                                                strokeWidth = 2.5.dp,
                                                color = MaterialTheme.colorScheme.onPrimary,
                                            )
                                        } else {
                                            Icon(
                                                if (active && previewState.isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow,
                                                contentDescription = "30s preview",
                                                modifier = Modifier.size(30.dp),
                                            )
                                        }
                                    }
                                    Column(Modifier.weight(1f)) {
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.SpaceBetween,
                                            verticalAlignment = Alignment.CenterVertically,
                                        ) {
                                            Text(
                                                when {
                                                    active && previewState.isPlaying -> "30s Preview · scrub or BT skip"
                                                    active && previewState.isLoading -> "Loading 30s preview…"
                                                    previewState.error.isNotBlank() -> previewState.error
                                                    key in previewState.preloadedKeys -> "30s Preview · instant"
                                                    else -> "Tap to play 30s preview"
                                                },
                                                style = MaterialTheme.typography.labelMedium,
                                                color = MaterialTheme.colorScheme.onSurface,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                                modifier = Modifier.weight(1f),
                                            )
                                            Spacer(Modifier.width(6.dp))
                                            Text(
                                                "${PreviewPlayer.formatTimeMs(shownPosMs)} / ${PreviewPlayer.formatTimeMs(durMs)}",
                                                style = MaterialTheme.typography.labelSmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            )
                                        }
                                        Slider(
                                            value = displayFraction.coerceIn(0f, 1f),
                                            onValueChange = { frac ->
                                                isDragging = true
                                                dragFraction = frac
                                            },
                                            onValueChangeFinished = {
                                                if (active) vm.seekPreview(dragFraction)
                                                else vm.togglePreview(rec)
                                                isDragging = false
                                            },
                                            enabled = active || rec.previewUrl.isNotBlank() || key in previewState.preloadedKeys,
                                            modifier = Modifier.fillMaxWidth().height(32.dp),
                                        )
                                    }
                                }
                            }
                        }

                        // COMPACT SECONDARY ACTION ROW: [YT Music Icon] · [Radio (preloaded)] · [Random (preloaded)]
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            FilledTonalButton(
                                onClick = { vm.openInYtm(ctx, rec) },
                                modifier = Modifier.weight(1f).height(40.dp),
                                shape = RoundedCornerShape(12.dp),
                                contentPadding = PaddingValues(horizontal = 10.dp),
                            ) {
                                if (ytmIcon != null) {
                                    Image(
                                        bitmap = ytmIcon,
                                        contentDescription = "YouTube Music",
                                        modifier = Modifier.size(20.dp).clip(CircleShape),
                                    )
                                } else {
                                    Box(
                                        modifier = Modifier.size(20.dp).clip(CircleShape).background(Color(0xFFFF0000)),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        Icon(Icons.Default.PlayArrow, contentDescription = null, tint = Color.White, modifier = Modifier.size(14.dp))
                                    }
                                }
                                Spacer(Modifier.width(6.dp))
                                Text("YT Music", maxLines = 1, style = MaterialTheme.typography.labelLarge)
                            }
                            if (!vm.useRemote) {
                                OutlinedButton(
                                    onClick = { vm.startRadio(rec) },
                                    modifier = Modifier.weight(0.95f).height(40.dp),
                                    shape = RoundedCornerShape(12.dp),
                                    contentPadding = PaddingValues(horizontal = 8.dp),
                                ) {
                                    Icon(
                                        Icons.Default.Radio,
                                        contentDescription = null,
                                        tint = if (vm.radioWarmedForCurrent) MaterialTheme.colorScheme.secondary else MaterialTheme.colorScheme.onSurface,
                                        modifier = Modifier.size(16.dp),
                                    )
                                    Spacer(Modifier.width(4.dp))
                                    Text("Radio", maxLines = 1, style = MaterialTheme.typography.labelLarge)
                                }
                                OutlinedButton(
                                    onClick = { vm.tossRandomSong() },
                                    enabled = !vm.wildcardLoading && !vm.busy,
                                    modifier = Modifier.weight(1.05f).height(40.dp),
                                    shape = RoundedCornerShape(12.dp),
                                    contentPadding = PaddingValues(horizontal = 8.dp),
                                ) {
                                    if (vm.wildcardLoading) {
                                        CircularProgressIndicator(Modifier.size(14.dp), strokeWidth = 2.dp)
                                    } else {
                                        Icon(
                                            Icons.Default.Casino,
                                            contentDescription = null,
                                            tint = if (vm.randomQueueReadyCount > 0) MaterialTheme.colorScheme.secondary else MaterialTheme.colorScheme.onSurface,
                                            modifier = Modifier.size(16.dp),
                                        )
                                    }
                                    Spacer(Modifier.width(4.dp))
                                    Text(
                                        if (vm.randomQueueReadyCount > 0) "Random" else "Random…",
                                        maxLines = 1,
                                        style = MaterialTheme.typography.labelLarge,
                                    )
                                }
                            }
                        }

                        // Primary 5-button rating dock (Just Me in Global; Scope-aware in a Playlist feed)
                        val canRate = !vm.busy
                        if (vm.activeScope is LocalEngine.FeedScope.Bucket) {
                            Text(
                                "Playlist mode: ${vm.activeScopeLabel} · biased to this playlist's songs (Like/Love also teaches Global; Meh/Dislike stays in this playlist)",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.secondary,
                            )
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(top = 2.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            RatingAction("Dislike", Icons.Default.ThumbDown, Color(0xFFEF4444), canRate) { vm.rate("dislike") }
                            RatingAction("Meh", Icons.Outlined.SentimentNeutral, Color(0xFFF59E0B), canRate) { vm.rate("meh") }
                            RatingAction("Skip", Icons.Default.SkipNext, MaterialTheme.colorScheme.onSurfaceVariant, canRate) { vm.skip() }
                            RatingAction("Like", Icons.Default.ThumbUp, Color(0xFF34D399), canRate) { vm.rate("like") }
                            RatingAction("Love", Icons.Default.Favorite, Color(0xFFFF5A79), canRate) { vm.rate("love") }
                        }

                        // Quick 1-Tap Me+Friends & Multi-Playlist Bucketing Strip
                        if (!vm.useRemote) {
                            val inBucketsCount = vm.currentTrackBuckets.size
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                FilledTonalButton(
                                    onClick = { vm.rateForFriends("like", alsoPersonal = true) },
                                    enabled = canRate,
                                    modifier = Modifier.weight(1f).height(36.dp),
                                    shape = RoundedCornerShape(10.dp),
                                    contentPadding = PaddingValues(horizontal = 6.dp),
                                ) {
                                    Icon(Icons.Default.Groups, contentDescription = null, modifier = Modifier.size(15.dp), tint = Color(0xFF34D399))
                                    Spacer(Modifier.width(4.dp))
                                    Text("Like+Fr", maxLines = 1, style = MaterialTheme.typography.labelMedium)
                                }
                                FilledTonalButton(
                                    onClick = { vm.rateForFriends("love", alsoPersonal = true) },
                                    enabled = canRate,
                                    modifier = Modifier.weight(1f).height(36.dp),
                                    shape = RoundedCornerShape(10.dp),
                                    contentPadding = PaddingValues(horizontal = 6.dp),
                                ) {
                                    Icon(Icons.Default.Groups, contentDescription = null, modifier = Modifier.size(15.dp), tint = Color(0xFFFF5A79))
                                    Spacer(Modifier.width(4.dp))
                                    Text("Love+Fr", maxLines = 1, style = MaterialTheme.typography.labelMedium)
                                }
                                OutlinedButton(
                                    onClick = { bucketSheetOpen = true },
                                    enabled = canRate,
                                    modifier = Modifier.weight(1.05f).height(36.dp),
                                    shape = RoundedCornerShape(10.dp),
                                    contentPadding = PaddingValues(horizontal = 6.dp),
                                ) {
                                    Icon(Icons.AutoMirrored.Filled.PlaylistAdd, contentDescription = null, modifier = Modifier.size(16.dp))
                                    Spacer(Modifier.width(3.dp))
                                    Text(
                                        if (inBucketsCount > 0) "Lists ($inBucketsCount)" else "+ Playlist",
                                        maxLines = 1,
                                        style = MaterialTheme.typography.labelMedium,
                                    )
                                }
                            }
                        }

                        if (!vm.useRemote && (rec.slot == "wildcard" || DiscoveryTrait.entries.any { it.matches(rec.tags) })) {
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                if (rec.slot == "wildcard") {
                                    TextButton(onClick = { vm.startDiscoveryDetour(rec) }, enabled = canRate) {
                                        Text("Give me three more like this")
                                    }
                                }
                                if (DiscoveryTrait.entries.any { it.matches(rec.tags) }) {
                                    TextButton(onClick = { traitTrack = rec }, enabled = canRate) { Text("Keep a trait") }
                                }
                            }
                        }
                        if (rec.slot in setOf("wildcard", "bridge", "trait") && !vm.whyOpen) {
                            Text(rec.why, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }

                        // Secondary controls
                        FlowRow(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            TextButton(onClick = { vm.notNow() }, enabled = canRate) {
                                Icon(Icons.Default.Schedule, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("Not now")
                            }
                            TextButton(onClick = { vm.whyOpen = !vm.whyOpen }) {
                                Icon(Icons.Default.Info, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(4.dp))
                                Text(if (vm.whyOpen) "Hide why" else "Why this")
                            }
                            if (!vm.useRemote) {
                                TextButton(onClick = { knownTrack = rec }, enabled = canRate) { Text("Already know this") }
                            }
                            TextButton(onClick = { fixOpen = true }) { Text("Wrong song?") }
                            if (vm.undoDepth > 0) {
                                TextButton(onClick = { vm.undo() }, enabled = canRate) {
                                    Icon(Icons.AutoMirrored.Filled.Undo, contentDescription = null, modifier = Modifier.size(16.dp))
                                    Spacer(Modifier.width(4.dp))
                                    Text("Undo (${vm.undoDepth})")
                                }
                            }
                        }

                        if (vm.whyOpen) {
                            Surface(
                                color = MaterialTheme.colorScheme.surfaceContainerLowest,
                                shape = RoundedCornerShape(12.dp),
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                    Text(rec.why.ifEmpty { "Matched by your local taste model." }, style = MaterialTheme.typography.bodySmall)
                                    Text(
                                        "scope ${vm.activeScopeLabel} · affinity ${"%.3f".format(rec.affinity)} · selection ${"%.3f".format(rec.selection)} · p(like) ${"%.2f".format(rec.confidence)}" +
                                            if (rec.slot.isNotEmpty()) " · ${rec.slot}" else "",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }

        // Compact Filters & Tuning trigger bar
        Surface(
            onClick = { filtersOpen = true },
            color = MaterialTheme.colorScheme.surfaceContainer,
            shape = RoundedCornerShape(16.dp),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Icon(Icons.Default.Tune, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                Column(Modifier.weight(1f)) {
                    val genreSummary = vm.dials.enabledGenres?.let {
                        if (it.isEmpty()) "No genres enabled" else "${it.size} genres on"
                    } ?: "All ${GenreTaxonomy.ALL_GENRES.size} genres"
                    val discLabel = when {
                        vm.discoveryBias >= 0.7f -> "Deep discovery"
                        vm.discoveryBias <= 0.3f -> "Familiar"
                        else -> "Balanced"
                    }
                    Text("Tune feed · ${vm.dials.lane} · $genreSummary · $discLabel", style = MaterialTheme.typography.bodyMedium)
                    if (!vm.useRemote && vm.discoveryMix != DiscoveryMix.OFF) {
                        Text("Session mix · next pick ${vm.mixPosition + 1} of 10", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                if (vm.genreRefilling) CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
            }
        }

        Spacer(Modifier.height(8.dp))
    }

    knownTrack?.let { track ->
        AlertDialog(
            onDismissRequest = { knownTrack = null },
            title = { Text("Already know this?") },
            text = { Text("Hide ${track.title} from discovery. You can also save it as a Love.") },
            confirmButton = {
                TextButton(onClick = { knownTrack = null; vm.markAlreadyKnown(track, love = false) }) { Text("Already know it") }
            },
            dismissButton = {
                TextButton(onClick = { knownTrack = null; vm.markAlreadyKnown(track, love = true) }) { Text("Know it and love it") }
            },
        )
    }
    traitTrack?.let { track ->
        DiscoveryTraitDialog(track, onDismiss = { traitTrack = null }) { trait ->
            traitTrack = null
            vm.startDiscoveryDetour(track, trait)
        }
    }

    // Quick-Bucket Bottom Sheet (+ Playlist — audio keeps playing while you bucket!)
    if (bucketSheetOpen && rec != null) {
        var selected by remember(rec) { mutableStateOf(vm.currentTrackBuckets.keys.toSet()) }
        var newName by remember { mutableStateOf("") }
        ModalBottomSheet(onDismissRequest = { bucketSheetOpen = false }) {
            Column(
                modifier = Modifier.padding(horizontal = 20.dp).padding(bottom = 28.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text("Add to Playlists", style = MaterialTheme.typography.titleLarge)
                Text("${rec.title} — ${rec.artist}", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.primary)
                Text(
                    "Each playlist trains its own dedicated recommendation algorithm. Preview keeps playing while you pick.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )

                vm.buckets.forEach { bs ->
                    val b = bs.bucket
                    val checked = b.id in selected
                    Surface(
                        onClick = { selected = if (checked) selected - b.id else selected + b.id },
                        color = if (checked) MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.45f) else MaterialTheme.colorScheme.surfaceContainerHigh,
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Checkbox(checked = checked, onCheckedChange = { c -> selected = if (c) selected + b.id else selected - b.id })
                            Text("${b.emoji.ifBlank { "🎵" }} ${b.name}", style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
                            Text("${bs.trackCount} tracks", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }

                // Inline quick-create new playlist (also auto-created if user taps Save directly!)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    OutlinedTextField(
                        value = newName,
                        onValueChange = { newName = it },
                        label = { Text("New playlist (e.g. Workout, Night Drive)") },
                        singleLine = true,
                        modifier = Modifier.weight(1f),
                    )
                    FilledTonalButton(
                        onClick = {
                            val name = newName.trim()
                            if (name.isNotEmpty()) {
                                vm.createPlaylist(name) { createdId -> selected = selected + createdId }
                                newName = ""
                            }
                        },
                        enabled = newName.isNotBlank(),
                    ) { Text("Create") }
                }

                HorizontalDivider()
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    Button(
                        onClick = {
                            vm.saveTrackBuckets(rec, selected, personalRating = "love", advanceAfter = true, newPlaylistName = newName)
                            bucketSheetOpen = false
                        },
                        modifier = Modifier.weight(1f),
                    ) { Text("Save + Love") }
                    FilledTonalButton(
                        onClick = {
                            vm.saveTrackBuckets(rec, selected, personalRating = "like", advanceAfter = true, newPlaylistName = newName)
                            bucketSheetOpen = false
                        },
                        modifier = Modifier.weight(1f),
                    ) { Text("Save + Like") }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    OutlinedButton(
                        onClick = {
                            vm.saveTrackBuckets(rec, selected, personalRating = null, advanceAfter = true, newPlaylistName = newName)
                            bucketSheetOpen = false
                        },
                        enabled = selected.isNotEmpty() || newName.isNotBlank(),
                        modifier = Modifier.weight(1f),
                    ) { Text("Playlist(s) only") }
                    TextButton(
                        onClick = {
                            vm.saveTrackBuckets(rec, selected, personalRating = null, advanceAfter = false, newPlaylistName = newName)
                            bucketSheetOpen = false
                        },
                        modifier = Modifier.weight(1f),
                    ) { Text("Save & stay") }
                }
            }
        }
    }

    // Categorized 68+ Genre & Mood Feed Tuning Sheet
    if (filtersOpen) {
        var genreQuery by remember { mutableStateOf("") }
        ModalBottomSheet(onDismissRequest = { filtersOpen = false }) {
            Column(
                modifier = Modifier.padding(horizontal = 20.dp).padding(bottom = 28.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text("Tune your feed", style = MaterialTheme.typography.titleLarge)
                if (!vm.useRemote) {
                    Text("Mix for every ten songs in this session", style = MaterialTheme.typography.titleSmall)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        DiscoveryMix.entries.forEach { mix ->
                            FilterChip(
                                selected = vm.discoveryMix == mix,
                                onClick = { vm.chooseDiscoveryMix(mix) },
                                enabled = !vm.busy,
                                label = { Text(mix.label) },
                            )
                        }
                    }
                    Text("Bridge picks share a tag with music you like. Random explores unfamiliar styles.", style = MaterialTheme.typography.bodySmall)
                }

                Text("Lane", style = MaterialTheme.typography.titleSmall)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf("auto", "proven", "fresh").forEach { lane ->
                        FilterChip(
                            selected = vm.dials.lane == lane,
                            onClick = { vm.applyLane(lane) },
                            label = { Text(lane.replaceFirstChar { it.uppercase() }) },
                        )
                    }
                }

                if (!vm.useRemote) {
                    val discText = when {
                        vm.discoveryBias >= 0.7f -> "Deep discovery (new artists prioritized)"
                        vm.discoveryBias <= 0.3f -> "Familiar (known artists favored)"
                        else -> "Balanced (mix of new + familiar)"
                    }
                    Text("Discovery depth: $discText", style = MaterialTheme.typography.titleSmall)
                    Slider(
                        value = vm.discoveryBias,
                        onValueChange = { vm.updateDiscoveryBias(it) },
                        valueRange = 0f..1f,
                        steps = 9,
                    )
                }

                HorizontalDivider()
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text("Genres & Moods (${GenreTaxonomy.ALL_GENRES.size})", style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
                    TextButton(onClick = { vm.resetAllGenresOn() }) { Text("All on") }
                    TextButton(onClick = { vm.clearAllGenres() }) { Text("Clear") }
                }
                OutlinedTextField(
                    value = genreQuery,
                    onValueChange = { genreQuery = it },
                    placeholder = { Text("Search genres & moods (e.g. synthwave, bossa, metal)…") },
                    leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Text(
                    "Parent genres automatically include subgenres (e.g. rock → post-rock). Sparse genres auto-fetch fresh tracks online.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )

                val q = genreQuery.trim().lowercase()
                GenreTaxonomy.GROUPS.forEach { group ->
                    val matching = if (q.isEmpty()) group.genres else group.genres.filter { q in it.lowercase() || q in group.name.lowercase() }
                    if (matching.isNotEmpty()) {
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Text(group.name, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.secondary, modifier = Modifier.weight(1f))
                            TextButton(
                                onClick = { vm.selectSingleGenreOrToggleGroup(matching, turnOn = true) },
                                contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp),
                            ) { Text("All", style = MaterialTheme.typography.labelSmall) }
                            TextButton(
                                onClick = { vm.selectSingleGenreOrToggleGroup(matching, turnOn = false) },
                                contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp),
                            ) { Text("None", style = MaterialTheme.typography.labelSmall) }
                        }
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            matching.forEach { genre ->
                                val cnt = vm.genreCounts[genre]
                                val labelText = if (cnt != null && cnt > 0) "$genre ($cnt)" else genre
                                FilterChip(
                                    selected = vm.dials.chipOn(genre),
                                    onClick = { vm.toggleGenre(genre) },
                                    label = { Text(labelText, style = MaterialTheme.typography.labelMedium) },
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    // Create new playlist dialog (from top switcher bar)
    if (newPlaylistOpen) {
        var name by remember { mutableStateOf("") }
        var emoji by remember { mutableStateOf("🎵") }
        AlertDialog(
            onDismissRequest = { newPlaylistOpen = false },
            title = { Text("New Playlist") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Each playlist builds its own dedicated recommendation algorithm based on the songs you add to it.")
                    OutlinedTextField(value = name, onValueChange = { name = it }, singleLine = true, label = { Text("Playlist name (e.g. Late Night Drive)") })
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        listOf("🎵", "🌙", "⚡", "🎧", "🔥", "🚗", "🌿", "🎉").forEach { e ->
                            FilterChip(selected = emoji == e, onClick = { emoji = e }, label = { Text(e) })
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        vm.createPlaylist(name, emoji) { id ->
                            vm.switchScope(LocalEngine.FeedScope.Bucket(id), name.trim())
                        }
                        newPlaylistOpen = false
                    },
                    enabled = name.isNotBlank(),
                ) { Text("Create & Open") }
            },
            dismissButton = { TextButton(onClick = { newPlaylistOpen = false }) { Text("Cancel") } },
        )
    }

    // Paste YouTube / YouTube Music URL to Seed Radio dialog
    if (urlRadioOpen) {
        var urlInput by remember { mutableStateOf("") }
        var artist by remember { mutableStateOf("") }
        var title by remember { mutableStateOf("") }
        var videoId by remember { mutableStateOf("") }
        var parsing by remember { mutableStateOf(false) }
        var parseError by remember { mutableStateOf("") }
        var alsoLove by remember { mutableStateOf(true) }
        val inPlaylist = vm.activeScope is LocalEngine.FeedScope.Bucket
        var alsoAddToPlaylist by remember(inPlaylist) { mutableStateOf(inPlaylist) }

        fun lookupUrl(raw: String) {
            if (raw.isBlank()) return
            parsing = true
            parseError = ""
            vm.parseYouTubeUrlForRadio(raw) { parsed ->
                parsing = false
                if (parsed == null) {
                    parseError = "Couldn't read a YouTube video from that link."
                } else {
                    videoId = parsed.videoId
                    if (parsed.artist.isNotBlank()) artist = parsed.artist
                    if (parsed.title.isNotBlank()) title = parsed.title
                }
            }
        }

        AlertDialog(
            onDismissRequest = { urlRadioOpen = false },
            title = { Text("Seed Radio from YouTube URL") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        "Paste any YouTube or YouTube Music song link to launch Seed Radio based on that song.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                        OutlinedTextField(
                            value = urlInput,
                            onValueChange = { urlInput = it },
                            label = { Text("YouTube / YT Music URL") },
                            singleLine = true,
                            modifier = Modifier.weight(1f),
                        )
                        FilledTonalIconButton(
                            onClick = {
                                val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                                val clip = cm?.primaryClip?.takeIf { it.itemCount > 0 }
                                    ?.getItemAt(0)?.coerceToText(ctx)?.toString()?.trim().orEmpty()
                                if (clip.isNotBlank()) {
                                    urlInput = clip
                                    lookupUrl(clip)
                                } else {
                                    parseError = "Clipboard is empty."
                                }
                            },
                        ) {
                            Icon(Icons.Default.ContentPaste, contentDescription = "Paste URL")
                        }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        OutlinedButton(
                            onClick = { lookupUrl(urlInput) },
                            enabled = urlInput.isNotBlank() && !parsing,
                        ) { Text(if (parsing) "Looking up…" else "Lookup Song") }
                        if (parsing) CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                        if (videoId.length == 11) {
                            Text("ID: $videoId", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.secondary)
                        }
                    }
                    if (parseError.isNotBlank()) {
                        Text(parseError, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                    }
                    OutlinedTextField(value = artist, onValueChange = { artist = it }, label = { Text("Artist") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    OutlinedTextField(value = title, onValueChange = { title = it }, label = { Text("Song title") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(checked = alsoLove, onCheckedChange = { alsoLove = it })
                        Text("Count as Loved song", style = MaterialTheme.typography.bodySmall)
                    }
                    if (inPlaylist) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(checked = alsoAddToPlaylist, onCheckedChange = { alsoAddToPlaylist = it })
                            Text("Also add to ${vm.activeScopeLabel}", style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        vm.seedRadioFromYouTubeUrl(artist, title, videoId, alsoLove, alsoAddToPlaylist)
                        urlRadioOpen = false
                    },
                    enabled = artist.isNotBlank() && title.isNotBlank() && !parsing,
                ) { Text("Start Radio") }
            },
            dismissButton = { TextButton(onClick = { urlRadioOpen = false }) { Text("Cancel") } },
        )
    }

    if (fixOpen && rec != null) {
        var input by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { fixOpen = false },
            title = { Text("Wrong song?") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Paste the correct YouTube / YouTube Music link (or 11-char video ID) for “${rec.title}”. Tip: you can also Share a song from YouTube Music straight to Music Finder.")
                    OutlinedTextField(value = input, onValueChange = { input = it }, singleLine = true, label = { Text("Link or video ID") })
                }
            },
            confirmButton = { TextButton(onClick = { vm.correctVideo(input); fixOpen = false }, enabled = input.isNotBlank()) { Text("Save") } },
            dismissButton = { TextButton(onClick = { fixOpen = false }) { Text("Cancel") } },
        )
    }
}

@Composable
private fun RatingAction(
    label: String,
    icon: ImageVector,
    tint: Color,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(4.dp)) {
        FilledTonalIconButton(
            onClick = onClick,
            enabled = enabled,
            colors = IconButtonDefaults.filledTonalIconButtonColors(
                containerColor = tint.copy(alpha = 0.16f),
                contentColor = tint,
            ),
            modifier = Modifier.size(48.dp),
        ) {
            Icon(icon, contentDescription = label)
        }
        Text(label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
fun BadgePill(text: String, bg: Color, fg: Color, modifier: Modifier = Modifier) {
    Surface(color = bg, shape = RoundedCornerShape(999.dp), modifier = modifier) {
        Text(
            text = text,
            color = fg,
            style = MaterialTheme.typography.labelSmall,
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
        )
    }
}

@Composable
internal fun DiscoveryTraitDialog(
    track: Recommendation,
    onDismiss: () -> Unit,
    onChoose: (DiscoveryTrait) -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("What do you want to keep?") },
        text = {
            Column {
                Text("Find tracks in a different genre that share a trait with ${track.title}.")
                DiscoveryTrait.entries.filter { it.matches(track.tags) }.forEach { trait ->
                    TextButton(onClick = { onChoose(trait) }) { Text(trait.label) }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}
