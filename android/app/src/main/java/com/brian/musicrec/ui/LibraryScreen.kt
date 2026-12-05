package com.brian.musicrec.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Explore
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.Radio
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.brian.musicrec.core.Recommendation
import com.brian.musicrec.core.engine.DiscoveryTrait
import com.brian.musicrec.core.engine.LocalEngine
import com.brian.musicrec.core.engine.normalizeKey

/** Library, Playlists, Posterity Export & Official YouTube Import/Push Hub. */
@OptIn(ExperimentalLayoutApi::class, ExperimentalMaterial3Api::class)
@Composable
fun LibraryScreen(
    vm: RecViewModel,
    contentPadding: PaddingValues,
    onOpenDiscover: () -> Unit,
    onTrackRemoved: (RecViewModel.PendingRemovalUndo) -> Unit = {},
    externalYtPushOpen: Boolean = false,
    onExternalYtPushConsumed: () -> Unit = {},
    externalNewPlaylistOpen: Boolean = false,
    onExternalNewPlaylistConsumed: () -> Unit = {},
) {
    val ctx = LocalContext.current
    val ytmIcon = rememberYtmAppIcon(ctx)
    val previewState by vm.previewPlayer.state.collectAsState()
    var section by remember { mutableIntStateOf(0) } // 0 = History, 1 = Playlists
    var historyQuery by remember { mutableStateOf("") }
    var expandedBucketId by remember { mutableStateOf<String?>(null) }
    var showAllBucketTracks by remember(expandedBucketId) { mutableStateOf(false) }
    var ytSheetOpen by remember { mutableStateOf(false) }
    var ytSheetSource by remember { mutableStateOf("loved") }
    var ytSheetLinkBucketId by remember { mutableStateOf<String?>(null) }
    var traitTrack by remember { mutableStateOf<Recommendation?>(null) }
    var ytSheetDefaultName by remember { mutableStateOf("Music Finder — Loved") }
    var newPlaylistDialog by remember { mutableStateOf(false) }
    var pendingRemoveTrack by remember { mutableStateOf<Triple<Recommendation, String, String>?>(null) }
    var pendingDeletePlaylist by remember { mutableStateOf<Pair<String, String>?>(null) }

    val ytConsent = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { res ->
        vm.onYouTubeConsentResult(res.data)
    }

    LaunchedEffect(Unit) {
        vm.loadHistory()
        vm.refreshBucketsAndSocial()
    }
    LaunchedEffect(externalYtPushOpen) {
        if (externalYtPushOpen) {
            ytSheetSource = "loved"
            ytSheetLinkBucketId = null
            ytSheetDefaultName = "Music Finder — Loved"
            ytSheetOpen = true
            if (vm.ytConnected && vm.ytPlaylists.isEmpty()) {
                vm.connectAndLoadYouTubePlaylists { pi -> ytConsent.launch(IntentSenderRequest.Builder(pi).build()) }
            }
            onExternalYtPushConsumed()
        }
    }
    LaunchedEffect(externalNewPlaylistOpen) {
        if (externalNewPlaylistOpen) {
            newPlaylistDialog = true
            onExternalNewPlaylistConsumed()
        }
    }

    val filteredHistory = remember(vm.historyItems, historyQuery) {
        val q = historyQuery.trim().lowercase()
        if (q.isEmpty()) vm.historyItems
        else vm.historyItems.filter { item ->
            q in item.rec.title.lowercase() ||
                q in item.rec.artist.lowercase() ||
                item.playlists.any { q in it.lowercase() }
        }
    }

    Column(Modifier.padding(contentPadding).fillMaxSize()) {
        Column(Modifier.padding(horizontal = 16.dp, vertical = 6.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (vm.ytLikedProgress.isNotBlank()) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    CircularProgressIndicator(Modifier.size(14.dp), strokeWidth = 2.dp)
                    Text(vm.ytLikedProgress, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.secondary)
                }
            }

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                FilterChip(selected = section == 0, onClick = { section = 0 }, label = { Text("History") })
                FilterChip(selected = section == 1, onClick = { section = 1 }, label = { Text("Playlists (${vm.buckets.size})") })
                if (section == 1 && !vm.useRemote) {
                    Spacer(Modifier.weight(1f))
                    OutlinedButton(
                        onClick = { newPlaylistDialog = true },
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 0.dp),
                    ) {
                        Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                        Text(" New")
                    }
                }
            }

            if (section == 0 && !vm.useRemote) {
                OutlinedTextField(
                    value = historyQuery,
                    onValueChange = { historyQuery = it },
                    placeholder = { Text("Search title, artist, or playlist…") },
                    leadingIcon = { Icon(Icons.Default.Search, contentDescription = null, modifier = Modifier.size(18.dp)) },
                    trailingIcon = if (historyQuery.isNotEmpty()) {
                        {
                            IconButton(onClick = { historyQuery = "" }) {
                                Icon(Icons.Default.Close, contentDescription = "Clear search", modifier = Modifier.size(18.dp))
                            }
                        }
                    } else null,
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf(
                        null to "All",
                        "love" to "Loved",
                        "surprise_favorites" to "Surprise favorites",
                        "like" to "Liked",
                        "friends" to "Friends",
                        "meh" to "Meh",
                        "dislike" to "Disliked",
                    ).forEach { (code, label) ->
                        FilterChip(
                            selected = vm.historyFilter == code,
                            onClick = { vm.loadHistory(code) },
                            label = { Text(label) },
                        )
                    }
                }
            }

            if (vm.ytStatus.isNotBlank()) {
                Text(vm.ytStatus, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.secondary)
            }
        }

        if (vm.useRemote) {
            Box(Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
                Text("Library runs with the on-device engine.", color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        } else if (section == 1) {
            // Playlists & Vibe Buckets Manager
            LazyColumn(
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                items(vm.buckets, key = { it.bucket.id }) { bs ->
                    val b = bs.bucket
                    val expanded = expandedBucketId == b.id
                    Card(
                        shape = RoundedCornerShape(16.dp),
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Column(Modifier.weight(1f)) {
                                    Text("${b.emoji.ifBlank { "🎵" }} ${b.name}", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                                    Text(
                                        "${bs.trackCount} track(s) · ${bs.loveCount} Loved" +
                                            if (b.ytPlaylistId.isNotBlank()) " · Linked to YouTube" else "",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                                if (b.id != LocalEngine.FRIENDS_BUCKET_ID) {
                                    IconButton(onClick = { pendingDeletePlaylist = b.id to b.name }) {
                                        Icon(Icons.Default.Delete, contentDescription = "Delete playlist")
                                    }
                                }
                            }
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Button(onClick = {
                                    vm.switchScope(LocalEngine.FeedScope.Bucket(b.id), b.name)
                                    onOpenDiscover()
                                }) {
                                    Icon(Icons.Default.Explore, contentDescription = null, modifier = Modifier.size(16.dp))
                                    Text(" Discover")
                                }
                                FilledTonalButton(onClick = {
                                    ytSheetSource = "bucket:${b.id}"
                                    ytSheetLinkBucketId = b.id
                                    ytSheetDefaultName = "Music Finder — ${b.name}"
                                    ytSheetOpen = true
                                    if (vm.ytConnected && vm.ytPlaylists.isEmpty()) {
                                        vm.connectAndLoadYouTubePlaylists { pi -> ytConsent.launch(IntentSenderRequest.Builder(pi).build()) }
                                    }
                                }) { Text("Push YT") }
                                OutlinedButton(onClick = {
                                    if (expanded) expandedBucketId = null
                                    else {
                                        expandedBucketId = b.id
                                        vm.loadBucketTracks(b.id)
                                    }
                                }) { Text(if (expanded) "Hide tracks" else "Tracks") }
                                TextButton(onClick = { vm.shareCsv(ctx, "bucket:${b.id}", b.name) }) { Text("CSV") }
                                TextButton(onClick = { vm.shareMyProfile(ctx, bucketIds = listOf(b.id), includeGlobalLikes = false) }) {
                                    Icon(Icons.Default.Share, contentDescription = null, modifier = Modifier.size(15.dp))
                                    Text(" Share")
                                }
                            }
                            if (expanded) {
                                HorizontalDivider()
                                if (vm.selectedBucketTracks.isEmpty()) {
                                    Text(
                                        "No tracks in this playlist yet. Open More → Add to playlists on any song in Discover.",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                } else {
                                    val shownTracks = if (showAllBucketTracks) vm.selectedBucketTracks else vm.selectedBucketTracks.take(40)
                                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                        shownTracks.forEach { bt ->
                                            val r = bt.rec
                                            val key = normalizeKey(r.artist, r.title)
                                            TrackListRow(
                                                title = r.title,
                                                artist = "${r.artist} · ${bt.rating}",
                                                artworkUrl = r.artworkUrl,
                                                trackKey = key,
                                                previewState = previewState,
                                                previewsEnabled = vm.previewsEnabled,
                                                ytmIcon = ytmIcon,
                                                onTogglePreview = { vm.togglePreview(r) },
                                                onOpenYtm = { vm.openInYtm(ctx, r) },
                                                menuItems = listOf(
                                                    TrackRowMenuItem(
                                                        label = "Start Seed Radio",
                                                        icon = Icons.Default.Radio,
                                                        tint = MaterialTheme.colorScheme.secondary,
                                                        onClick = {
                                                            vm.startRadio(r)
                                                            onOpenDiscover()
                                                        },
                                                    ),
                                                    TrackRowMenuItem(
                                                        label = "Remove from ${b.name}",
                                                        icon = Icons.Default.Delete,
                                                        isDestructive = true,
                                                        onClick = { pendingRemoveTrack = Triple(r, b.id, b.name) },
                                                    ),
                                                ),
                                            )
                                        }
                                        if (!showAllBucketTracks && vm.selectedBucketTracks.size > 40) {
                                            OutlinedButton(
                                                onClick = { showAllBucketTracks = true },
                                                modifier = Modifier.fillMaxWidth(),
                                            ) {
                                                Text("Show all ${vm.selectedBucketTracks.size} tracks")
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        } else if (filteredHistory.isEmpty()) {
            Box(Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
                Text(
                    if (historyQuery.isNotBlank()) "No rated tracks match “$historyQuery”."
                    else "No rated tracks here yet. Rate songs in Discover or Share a track from YouTube Music.",
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        } else {
            LazyColumn(
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                items(filteredHistory, key = { "${it.rec.artist}::${it.rec.title}" }) { item ->
                    val r = item.rec
                    val key = normalizeKey(r.artist, r.title)
                    val badgeColor = when (item.rating) {
                        "love" -> Color(0xFFFF5A79)
                        "like" -> Color(0xFF34D399)
                        "meh" -> Color(0xFFF59E0B)
                        "dislike" -> Color(0xFFEF4444)
                        else -> Color(0xFF64748B)
                    }
                    val menuItems = buildList {
                        add(
                            TrackRowMenuItem(
                                label = "Start Seed Radio",
                                icon = Icons.Default.Radio,
                                tint = MaterialTheme.colorScheme.secondary,
                                onClick = {
                                    vm.startRadio(r)
                                    onOpenDiscover()
                                },
                            ),
                        )
                        if (item.rating == "love" && DiscoveryTrait.entries.any { it.matches(r.tags) }) {
                            add(
                                TrackRowMenuItem(
                                    label = "Keep a trait (change genre)",
                                    icon = Icons.Default.AutoAwesome,
                                    tint = MaterialTheme.colorScheme.primary,
                                    onClick = { traitTrack = r },
                                ),
                            )
                        }
                    }
                    TrackListRow(
                        title = r.title,
                        artist = r.artist,
                        artworkUrl = r.artworkUrl,
                        trackKey = key,
                        previewState = previewState,
                        previewsEnabled = vm.previewsEnabled,
                        ytmIcon = ytmIcon,
                        onTogglePreview = { vm.togglePreview(r) },
                        onOpenYtm = { vm.openInYtm(ctx, r) },
                        metaContent = {
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                                verticalArrangement = Arrangement.spacedBy(2.dp),
                                modifier = Modifier.padding(top = 2.dp),
                            ) {
                                BadgePill(item.rating.replaceFirstChar { it.uppercase() }, badgeColor.copy(alpha = 0.2f), badgeColor)
                                item.playlists.take(2).forEach { pl ->
                                    BadgePill(pl, MaterialTheme.colorScheme.secondaryContainer, MaterialTheme.colorScheme.onSecondaryContainer)
                                }
                            }
                        },
                        primaryAction = if (item.rating != "love") {
                            {
                                IconButton(onClick = { vm.rateTrackDirectly(r, "love") }) {
                                    Icon(Icons.Default.Favorite, contentDescription = "Upgrade to Love", tint = Color(0xFFFF5A79))
                                }
                            }
                        } else null,
                        menuItems = menuItems,
                    )
                }
            }
        }
    }

    traitTrack?.let { track ->
        DiscoveryTraitDialog(track, onDismiss = { traitTrack = null }) { trait ->
            traitTrack = null
            vm.startDiscoveryDetour(track, trait)
            onOpenDiscover()
        }
    }

    // Official YouTube / YouTube Music Push Bottom Sheet
    if (ytSheetOpen) {
        val linkedYtId = ytSheetLinkBucketId?.let { bid -> vm.buckets.firstOrNull { it.bucket.id == bid }?.bucket?.ytPlaylistId }.orEmpty()
        var source by remember(ytSheetSource) { mutableStateOf(ytSheetSource) }
        var pushLiked by remember(ytSheetSource) { mutableStateOf(ytSheetSource == "loved" || ytSheetSource == "liked_and_loved") }
        var pushPlaylist by remember(ytSheetSource) { mutableStateOf(true) }
        var selectedPlaylistId by remember(linkedYtId) { mutableStateOf(linkedYtId.ifBlank { "__NEW__" }) }
        var newPlTitle by remember(ytSheetDefaultName) { mutableStateOf(ytSheetDefaultName) }
        var privacy by remember { mutableStateOf("private") }

        ModalBottomSheet(onDismissRequest = { ytSheetOpen = false }) {
            Column(
                modifier = Modifier.padding(horizontal = 20.dp).padding(bottom = 28.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text("Push to YouTube / YT Music", style = MaterialTheme.typography.titleLarge)
                Text(
                    "Uses the official YouTube Data API v3 with automatic deduplication so songs are never double-added across devices.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )

                Text("Source tracks", style = MaterialTheme.typography.titleSmall)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    FilterChip(selected = source == "loved", onClick = { source = "loved"; newPlTitle = "Music Finder — Loved" }, label = { Text("Loved") })
                    FilterChip(selected = source == "liked_and_loved", onClick = { source = "liked_and_loved"; newPlTitle = "Music Finder — Liked" }, label = { Text("Loved + Liked") })
                    vm.buckets.forEach { bs ->
                        val b = bs.bucket
                        val code = "bucket:${b.id}"
                        FilterChip(
                            selected = source == code,
                            onClick = {
                                source = code
                                ytSheetLinkBucketId = b.id
                                newPlTitle = "Music Finder — ${b.name}"
                                if (b.ytPlaylistId.isNotBlank()) selectedPlaylistId = b.ytPlaylistId
                            },
                            label = { Text("${b.emoji} ${b.name} (${bs.trackCount})") },
                        )
                    }
                }

                HorizontalDivider()
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .toggleable(pushLiked, role = Role.Checkbox) { pushLiked = it }
                        .padding(horizontal = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Checkbox(checked = pushLiked, onCheckedChange = null)
                    Spacer(Modifier.width(8.dp))
                    Text("Also Like on YouTube / YT Music (Liked Music)", style = MaterialTheme.typography.bodyMedium)
                }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .toggleable(pushPlaylist, role = Role.Checkbox) { pushPlaylist = it }
                        .padding(horizontal = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Checkbox(checked = pushPlaylist, onCheckedChange = null)
                    Spacer(Modifier.width(8.dp))
                    Text("Sync to a YouTube Playlist", style = MaterialTheme.typography.bodyMedium)
                }

                if (pushPlaylist) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("Target playlist", style = MaterialTheme.typography.labelLarge, modifier = Modifier.weight(1f))
                        TextButton(onClick = {
                            vm.connectAndLoadYouTubePlaylists { pi -> ytConsent.launch(IntentSenderRequest.Builder(pi).build()) }
                        }) { Text("Load my playlists") }
                    }
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        FilterChip(selected = selectedPlaylistId == "__NEW__", onClick = { selectedPlaylistId = "__NEW__" }, label = { Text("+ Create new YouTube playlist") })
                        vm.ytPlaylists.take(15).forEach { pl ->
                            FilterChip(
                                selected = selectedPlaylistId == pl.id,
                                onClick = { selectedPlaylistId = pl.id },
                                label = { Text("${pl.title} (${pl.itemCount})") },
                            )
                        }
                    }
                    if (selectedPlaylistId == "__NEW__") {
                        OutlinedTextField(
                            value = newPlTitle,
                            onValueChange = { newPlTitle = it },
                            label = { Text("New YouTube playlist title") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            FilterChip(selected = privacy == "private", onClick = { privacy = "private" }, label = { Text("Private") })
                            FilterChip(selected = privacy == "unlisted", onClick = { privacy = "unlisted" }, label = { Text("Unlisted (shareable)") })
                        }
                    }
                }

                if (vm.ytProgressText.isNotBlank()) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                        Text(vm.ytProgressText, style = MaterialTheme.typography.bodySmall)
                    }
                }
                if (vm.ytStatus.isNotBlank()) {
                    Text(vm.ytStatus, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.secondary)
                }

                Button(
                    onClick = {
                        vm.pushToYouTube(
                            source = source,
                            pushToLiked = pushLiked,
                            targetPlaylistId = if (pushPlaylist) selectedPlaylistId else null,
                            newPlaylistTitle = if (pushPlaylist && selectedPlaylistId == "__NEW__") newPlTitle else null,
                            newPlaylistPrivacy = privacy,
                            linkBucketId = ytSheetLinkBucketId,
                        ) { pi -> ytConsent.launch(IntentSenderRequest.Builder(pi).build()) }
                    },
                    enabled = !vm.ytBusy && (pushLiked || pushPlaylist),
                    modifier = Modifier.fillMaxWidth(),
                ) { Text(if (vm.ytBusy) "Pushing to YouTube…" else "Push to YouTube Now") }

                OutlinedButton(
                    onClick = { vm.openTempYouTubePlaylist(ctx, source) },
                    modifier = Modifier.fillMaxWidth(),
                ) { Text("Quick fallback: Open as Temporary YT Queue (No login)") }
            }
        }
    }

    if (newPlaylistDialog) {
        var name by remember { mutableStateOf("") }
        var emoji by remember { mutableStateOf("🎵") }
        AlertDialog(
            onDismissRequest = { newPlaylistDialog = false },
            title = { Text("New Playlist") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        "Each playlist trains its own dedicated recommendation algorithm.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    OutlinedTextField(value = name, onValueChange = { name = it }, singleLine = true, label = { Text("Playlist name") })
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        listOf("🎵", "🌙", "⚡", "🎧", "🔥", "🚗", "🌿", "🎉").forEach { e ->
                            FilterChip(selected = emoji == e, onClick = { emoji = e }, label = { Text(e) })
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(
                    onClick = { vm.createPlaylist(name, emoji); newPlaylistDialog = false },
                    enabled = name.isNotBlank(),
                ) { Text("Create") }
            },
            dismissButton = { TextButton(onClick = { newPlaylistDialog = false }) { Text("Cancel") } },
        )
    }

    pendingRemoveTrack?.let { (track, bucketId, bucketName) ->
        AlertDialog(
            onDismissRequest = { pendingRemoveTrack = null },
            title = { Text("Remove from $bucketName?") },
            text = {
                Text("Remove “${track.title}” by ${track.artist} from $bucketName? This also removes its influence on this playlist's recommendation algorithm.")
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        pendingRemoveTrack = null
                        vm.removeTrackFromPlaylist(track, bucketId, bucketName, onTrackRemoved)
                    },
                ) { Text("Remove", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = {
                TextButton(onClick = { pendingRemoveTrack = null }) { Text("Cancel") }
            },
        )
    }

    pendingDeletePlaylist?.let { (bucketId, bucketName) ->
        AlertDialog(
            onDismissRequest = { pendingDeletePlaylist = null },
            title = { Text("Delete playlist?") },
            text = { Text("Delete “$bucketName”? Your Global ratings stay intact.") },
            confirmButton = {
                TextButton(
                    onClick = {
                        pendingDeletePlaylist = null
                        vm.deletePlaylist(bucketId)
                    },
                ) { Text("Delete", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = {
                TextButton(onClick = { pendingDeletePlaylist = null }) { Text("Cancel") }
            },
        )
    }
}
