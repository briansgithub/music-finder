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
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Undo
import androidx.compose.material.icons.filled.Casino
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.ContentPaste
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.MoreHoriz
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Radio
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.ThumbUp
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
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
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import com.brian.musicrec.core.YtmHandoff
import com.brian.musicrec.core.Recommendation
import com.brian.musicrec.core.engine.ArtistFamiliarity
import com.brian.musicrec.core.engine.DiscoveryTrait
import com.brian.musicrec.core.engine.MusicalFit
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
    var feedMenuOpen by remember { mutableStateOf(false) }
    var songMenuOpen by remember(rec?.artist, rec?.title) { mutableStateOf(false) }
    var knownTrack by remember { mutableStateOf<Recommendation?>(null) }
    var traitTrack by remember { mutableStateOf<Recommendation?>(null) }
    var bucketSheetOpen by remember { mutableStateOf(false) }
    var newPlaylistOpen by remember { mutableStateOf(false) }
    var urlRadioOpen by remember { mutableStateOf(false) }

    LaunchedEffect(filtersOpen) {
        if (filtersOpen && vm.useRemote) vm.refreshGenreCounts()
    }

    Column(
        modifier = Modifier
            .padding(contentPadding)
            .padding(horizontal = 16.dp)
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        if (!vm.useRemote) {
            Box {
                TextButton(
                    onClick = { feedMenuOpen = true },
                    enabled = !vm.busy && vm.recommendationCriteria != null,
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text("Feed · ${vm.activeScopeLabel}", modifier = Modifier.weight(1f, fill = false))
                    Spacer(Modifier.width(6.dp))
                    Icon(Icons.Default.ExpandMore, contentDescription = null, modifier = Modifier.size(18.dp))
                }
                DropdownMenu(expanded = feedMenuOpen, onDismissRequest = { feedMenuOpen = false }) {
                    fun choose(scope: LocalEngine.FeedScope, label: String) {
                        feedMenuOpen = false
                        if (scope != vm.activeScope) vm.switchScope(scope, label)
                    }
                    FeedMenuItem("Global", vm.activeScope is LocalEngine.FeedScope.Global) {
                        choose(LocalEngine.FeedScope.Global, "Global")
                    }
                    vm.buckets.forEach { summary ->
                        val bucket = summary.bucket
                        val scope = LocalEngine.FeedScope.Bucket(bucket.id)
                        FeedMenuItem(bucket.name, vm.activeScope == scope) { choose(scope, bucket.name) }
                    }
                    vm.socialPeers.forEach { peer ->
                        val scope = LocalEngine.FeedScope.SocialFriend(peer.peerId, blendWithSelf = true)
                        val label = "Blend with ${peer.displayName}"
                        FeedMenuItem(label, vm.activeScope == scope) { choose(scope, label) }
                    }
                    HorizontalDivider()
                    DropdownMenuItem(
                        text = { Text("New playlist") },
                        onClick = { feedMenuOpen = false; newPlaylistOpen = true },
                    )
                    DropdownMenuItem(
                        text = { Text("Start radio from a YouTube link") },
                        onClick = { feedMenuOpen = false; urlRadioOpen = true },
                    )
                }
            }
        }

        Surface(
            onClick = { filtersOpen = true },
            enabled = vm.useRemote || vm.recommendationCriteria != null,
            color = MaterialTheme.colorScheme.surfaceContainer,
            shape = RoundedCornerShape(16.dp),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Row(
                Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Icon(Icons.Default.Tune, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                Column(Modifier.weight(1f)) {
                    Text("Tune recommendations", style = MaterialTheme.typography.titleSmall)
                    val criteria = vm.recommendationCriteria
                    val summary = when {
                        vm.useRemote -> vm.dials.enabledGenres?.let { "${it.size} genres selected" } ?: "Any genre"
                        criteria == null -> "Loading feed settings…"
                        else -> "${criteria.genreSummary()} · ${criteria.releaseSummary()}"
                    }
                    Text(summary, style = MaterialTheme.typography.bodySmall)
                    if (!vm.useRemote && criteria != null) {
                        val listening = listOfNotNull(
                            criteria.artistSummary().takeIf { criteria.artistFamiliarity != ArtistFamiliarity.ANY },
                            criteria.fitSummary().takeIf { criteria.musicalFit != MusicalFit.ANY },
                        )
                        if (listening.isNotEmpty()) Text(listening.joinToString(" · "), style = MaterialTheme.typography.bodySmall)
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
                        Text("Radio", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.secondary)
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
                                else "Edit your criteria to widen the search.",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                FilledTonalButton(onClick = { filtersOpen = true }) { Text("Edit criteria") }
                                if (!vm.useRemote) OutlinedButton(onClick = { vm.tossRandomSong() }) { Text("Random") }
                            }
                            vm.releaseRelaxation?.let { suggestion ->
                                TextButton(onClick = { vm.applyRecommendationCriteria(vm.activeScope, suggestion.criteria) }) {
                                    val match = if (suggestion.count == 1) "1 match" else "${suggestion.count} matches"
                                    Text("${suggestion.criteria.releaseWindow.label} · $match")
                                }
                            }
                        }
                    }
                    else -> {
                        TrackHeader(rec)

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
                                                contentDescription = if (active && previewState.isPlaying) {
                                                    "Pause preview"
                                                } else "Play preview",
                                                modifier = Modifier.size(28.dp),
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
                                                    active && previewState.isLoading -> "Loading preview…"
                                                    active && previewState.error.isNotBlank() -> previewState.error
                                                    else -> "30-second preview"
                                                },
                                                style = MaterialTheme.typography.labelMedium,
                                                color = MaterialTheme.colorScheme.onSurface,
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
                                            modifier = Modifier.fillMaxWidth().semantics {
                                                contentDescription = "Preview position"
                                            },
                                        )
                                    }
                                }
                            }
                        }

                        val canRate = !vm.busy
                        FlowRow(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            RatingAction("Skip", Icons.Default.SkipNext, canRate) { vm.skip() }
                            RatingAction("Like", Icons.Default.ThumbUp, canRate) { vm.rate("like") }
                            RatingAction("Love", Icons.Default.Favorite, canRate) { vm.rate("love") }
                        }

                        FlowRow(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            OutlinedButton(
                                onClick = { vm.openInYtm(ctx, rec) },
                                modifier = Modifier.heightIn(min = 48.dp),
                            ) {
                                if (ytmIcon != null) {
                                    Image(bitmap = ytmIcon, contentDescription = null, modifier = Modifier.size(18.dp).clip(CircleShape))
                                } else {
                                    Icon(Icons.Default.PlayArrow, contentDescription = null, modifier = Modifier.size(18.dp))
                                }
                                Spacer(Modifier.width(6.dp))
                                Text(if (rec.ytmHandoff == "watch") "YouTube Music" else "Search YouTube Music")
                            }
                            if (!vm.useRemote) {
                                OutlinedButton(
                                    onClick = { vm.tossRandomSong() },
                                    enabled = !vm.wildcardLoading && canRate,
                                    modifier = Modifier.heightIn(min = 48.dp),
                                ) {
                                    if (vm.wildcardLoading) {
                                        CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                                    } else Icon(Icons.Default.Casino, contentDescription = null, modifier = Modifier.size(18.dp))
                                    Spacer(Modifier.width(6.dp))
                                    Text(if (vm.wildcardLoading) "Finding a pick…" else "Random")
                                }
                            }
                            if (vm.undoDepth > 0) {
                                TextButton(onClick = { vm.undo() }, enabled = canRate, modifier = Modifier.heightIn(min = 48.dp)) {
                                    Icon(Icons.AutoMirrored.Filled.Undo, contentDescription = null, modifier = Modifier.size(18.dp))
                                    Spacer(Modifier.width(6.dp))
                                    Text("Undo")
                                }
                            }
                            Box {
                                TextButton(
                                    onClick = { songMenuOpen = true },
                                    enabled = canRate,
                                    modifier = Modifier.heightIn(min = 48.dp).semantics { contentDescription = "More song actions" },
                                ) {
                                    Icon(Icons.Default.MoreHoriz, contentDescription = null, modifier = Modifier.size(18.dp))
                                    Spacer(Modifier.width(6.dp))
                                    Text("More")
                                }
                                val feedback = buildList<Pair<String, () -> Unit>> {
                                    if (!vm.useRemote) add("Already know this" to { knownTrack = rec })
                                    add("Not now" to { vm.notNow() })
                                    add("Meh" to { vm.rate("meh") })
                                    add("Dislike" to { vm.rate("dislike") })
                                }
                                val listening = buildList<Pair<String, () -> Unit>> {
                                    if (!vm.useRemote) {
                                        add("Start radio" to { vm.startRadio(rec) })
                                        if (rec.slot == "wildcard") {
                                            add("Give me three more like this" to { vm.startDiscoveryDetour(rec) })
                                        }
                                        if (DiscoveryTrait.entries.any { it.matches(rec.tags) }) {
                                            add("Keep a trait" to { traitTrack = rec })
                                        }
                                        add("Add to playlists" to { bucketSheetOpen = true })
                                        add("Like for me and Friends" to { vm.rateForFriends("like") })
                                        add("Love for me and Friends" to { vm.rateForFriends("love") })
                                    }
                                    add("Correct song link" to { fixOpen = true })
                                }
                                DropdownMenu(expanded = songMenuOpen, onDismissRequest = { songMenuOpen = false }) {
                                    feedback.forEach { (label, action) ->
                                        DropdownMenuItem(text = { Text(label) }, onClick = { songMenuOpen = false; action() })
                                    }
                                    HorizontalDivider()
                                    listening.forEach { (label, action) ->
                                        DropdownMenuItem(text = { Text(label) }, onClick = { songMenuOpen = false; action() })
                                    }
                                }
                            }
                        }

                        RecommendationExplanation(rec, vm.whyOpen, vm.useRemote) { vm.whyOpen = !vm.whyOpen }
                    }
                }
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
                vm.buckets.forEach { bs ->
                    val b = bs.bucket
                    val checked = b.id in selected
                    Surface(
                        color = if (checked) MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.45f) else MaterialTheme.colorScheme.surfaceContainerHigh,
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
                                .toggleable(checked, role = Role.Checkbox) { checkedNow ->
                                    selected = if (checkedNow) selected + b.id else selected - b.id
                                }
                                .padding(horizontal = 12.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Checkbox(checked = checked, onCheckedChange = null)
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

    if (filtersOpen && !vm.useRemote) {
        vm.recommendationCriteria?.let { RecommendationTuningSheet(vm, it) { filtersOpen = false } }
    }

    if (filtersOpen && vm.useRemote) {
        var genreQuery by remember { mutableStateOf("") }
        ModalBottomSheet(onDismissRequest = { filtersOpen = false }) {
            Column(
                modifier = Modifier.padding(horizontal = 20.dp).padding(bottom = 28.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text("Tune remote feed", style = MaterialTheme.typography.titleLarge)
                Text("Catalog", style = MaterialTheme.typography.titleSmall)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf("auto" to "Any", "proven" to "Proven", "fresh" to "Fresh").forEach { (lane, label) ->
                        FilterChip(selected = vm.dials.lane == lane, onClick = { vm.applyLane(lane) }, label = { Text(label) })
                    }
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
private fun TrackHeader(track: Recommendation) {
    Row(horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.CenterVertically) {
        ArtworkBox(
            artworkUrl = track.artworkUrl,
            seedKey = "${track.artist}::${track.title}",
            modifier = Modifier.size(104.dp),
            cornerRadius = 14,
        )
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(
                track.title,
                style = MaterialTheme.typography.headlineSmall.copy(fontWeight = FontWeight.Bold),
                modifier = Modifier.semantics { heading() },
            )
            Text(track.artist, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary)
            val metadata = listOfNotNull(
                track.album.takeIf { it.isNotBlank() },
                track.releaseDate.take(4).takeIf { it.length == 4 },
            ).joinToString(" · ")
            if (metadata.isNotEmpty()) {
                Text(metadata, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (track.slot in setOf("wildcard", "bridge", "trait") && track.matchLabel.isNotBlank()) {
                Text(track.matchLabel, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.secondary)
            }
        }
    }
}

@Composable
private fun FeedMenuItem(label: String, isSelected: Boolean, onClick: () -> Unit) {
    DropdownMenuItem(
        text = { Text(label) },
        onClick = onClick,
        leadingIcon = if (isSelected) ({ Icon(Icons.Default.Check, contentDescription = null) }) else null,
        modifier = Modifier.semantics { selected = isSelected },
    )
}

@Composable
private fun RatingAction(label: String, icon: ImageVector, enabled: Boolean, onClick: () -> Unit) {
    FilledTonalButton(onClick = onClick, enabled = enabled, modifier = Modifier.heightIn(min = 48.dp)) {
        Icon(icon, contentDescription = null, modifier = Modifier.size(18.dp))
        Spacer(Modifier.width(6.dp))
        Text(label)
    }
}

@Composable
private fun RecommendationExplanation(track: Recommendation, expanded: Boolean, useRemote: Boolean, onClick: () -> Unit) {
    val reason = track.why.split("; ").mapNotNull { part ->
        val detail = part.substringBefore("top factors:").substringBefore("supported by ").trim().trimEnd('.')
        when {
            detail.isEmpty() || detail == "gamble" -> null
            detail.startsWith("similar to liked artist(s): ") ->
                "Similar to music you like from ${detail.substringAfter(": ")}."
            detail == "exploratory candidate" -> "A pick to explore."
            else -> detail.replaceFirstChar { it.uppercase() } + "."
        }
    }.joinToString(" ").ifBlank {
        if (useRemote) "Picked by your remote recommendation engine." else "Picked using your listening history."
    }
    val preview = track.criteriaDetails.firstOrNull() ?: reason
    Column {
        Surface(
            onClick = onClick,
            color = MaterialTheme.colorScheme.surfaceContainerLowest,
            shape = MaterialTheme.shapes.medium,
            modifier = Modifier.fillMaxWidth().semantics { stateDescription = if (expanded) "Expanded" else "Collapsed" },
        ) {
            Row(
                Modifier.padding(12.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(Icons.Default.Info, contentDescription = null, modifier = Modifier.size(18.dp))
                Column(Modifier.weight(1f)) {
                    Text("Why this song?", style = MaterialTheme.typography.titleSmall)
                    if (!expanded) {
                        Text(preview, style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    }
                }
                Icon(if (expanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore, contentDescription = null)
            }
        }
        if (expanded) {
            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(reason, style = MaterialTheme.typography.bodySmall)
                track.criteriaDetails.forEach { detail ->
                    Text(detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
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
