package com.brian.musicrec.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Explore
import androidx.compose.material.icons.filled.PersonAdd
import androidx.compose.material.icons.filled.Radio
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.brian.musicrec.core.engine.LocalEngine
import com.brian.musicrec.core.engine.normalizeKey

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun FriendsScreen(
    vm: RecViewModel,
    contentPadding: PaddingValues,
    onOpenDiscover: () -> Unit = {},
) {
    val ctx = LocalContext.current
    val ytmIcon = rememberYtmAppIcon(ctx)
    val previewState by vm.previewPlayer.state.collectAsState()
    var tab by remember { mutableIntStateOf(0) }
    var expandedPeerBucketId by remember { mutableStateOf<String?>(null) }
    var expandedRateCardKey by remember { mutableStateOf<String?>(null) }
    var pendingDeletePeer by remember { mutableStateOf<Pair<String, String>?>(null) }

    val importFriendLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) vm.importSocialProfileUri(ctx, uri)
    }
    val ytConsent = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { res ->
        vm.onYouTubeConsentResult(res.data)
    }

    LaunchedEffect(Unit) {
        vm.loadFriends()
        vm.refreshBucketsAndSocial()
    }

    LazyColumn(
        modifier = Modifier.padding(contentPadding).fillMaxSize(),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        item(key = "friends_header") {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    "Explicit Friends Loves/Likes appear first, followed by broad-appeal favorites. Share or import friend profiles for Blend feeds.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    FilterChip(selected = tab == 0, onClick = { tab = 0 }, label = { Text("Play for friends") })
                    FilterChip(selected = tab == 1, onClick = { tab = 1 }, label = { Text("Audition") })
                    FilterChip(selected = tab == 2, onClick = { tab = 2 }, label = { Text("Social Circle (${vm.socialPeers.size})") })
                }

                if (tab == 0) {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilledTonalButton(onClick = {
                            vm.switchScope(LocalEngine.FeedScope.Bucket(LocalEngine.FRIENDS_BUCKET_ID), "Friends")
                            onOpenDiscover()
                        }) {
                            Icon(Icons.Default.Explore, contentDescription = null, modifier = Modifier.size(16.dp))
                            Text(" Discover Friends")
                        }
                        OutlinedButton(
                            onClick = {
                                val existingYt = vm.buckets.firstOrNull { it.bucket.id == LocalEngine.FRIENDS_BUCKET_ID }?.bucket?.ytPlaylistId
                                vm.pushToYouTube(
                                    source = "friends",
                                    pushToLiked = false,
                                    targetPlaylistId = existingYt?.ifBlank { "__NEW__" } ?: "__NEW__",
                                    newPlaylistTitle = "Music Finder — Friends",
                                    newPlaylistPrivacy = "unlisted",
                                    linkBucketId = LocalEngine.FRIENDS_BUCKET_ID,
                                ) { pi -> ytConsent.launch(IntentSenderRequest.Builder(pi).build()) }
                            },
                            enabled = !vm.ytBusy,
                        ) { Text(if (vm.ytBusy) "Pushing…" else "Push Friends to YT") }
                    }
                    if (vm.ytStatus.isNotBlank()) {
                        Text(vm.ytStatus, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.secondary)
                    }
                }
            }
        }

        if (tab == 2) {
            item(key = "social_share_card") {
                Card(
                    Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(16.dp),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
                ) {
                    Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("Share & Import Profiles", style = MaterialTheme.typography.titleMedium)
                        Text(
                            "Exports only your positive Likes/Loves & playlists (never dislikes or private keys). Import a friend's .mfprofile.json to listen to their likes or run a Friend / Blend algorithm.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        OutlinedTextField(
                            value = vm.socialDisplayName,
                            onValueChange = { vm.updateSocialDisplayName(it) },
                            label = { Text("Your display name") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(onClick = { vm.shareMyProfile(ctx) }, modifier = Modifier.weight(1f)) {
                                Icon(Icons.Default.Share, contentDescription = null, modifier = Modifier.size(16.dp))
                                Text(" Share Mine")
                            }
                            FilledTonalButton(
                                onClick = { importFriendLauncher.launch(arrayOf("*/*")) },
                                modifier = Modifier.weight(1f),
                            ) {
                                Icon(Icons.Default.PersonAdd, contentDescription = null, modifier = Modifier.size(16.dp))
                                Text(" Add Friend")
                            }
                        }
                        if (vm.status.isNotBlank()) {
                            Text(vm.status, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.secondary)
                        }
                    }
                }
            }

            if (vm.socialPeers.isEmpty()) {
                item(key = "social_empty") {
                    Text(
                        "No friends added yet. Tap Share Mine to send your taste profile to a friend, or Add Friend to import theirs.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            } else {
                items(vm.socialPeers, key = { "peer_${it.peerId}" }) { peer ->
                    val peerBuckets = vm.socialPeerBuckets[peer.peerId].orEmpty()
                    val totalTracks = peerBuckets.sumOf { it.trackCount }
                    Card(
                        Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(16.dp),
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
                    ) {
                        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Column(Modifier.weight(1f)) {
                                    Text("🤝 ${peer.displayName}", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                                    Text(
                                        "${peerBuckets.size} playlist(s) · $totalTracks tracks",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                                IconButton(onClick = { pendingDeletePeer = peer.peerId to peer.displayName }) {
                                    Icon(Icons.Default.Delete, contentDescription = "Remove ${peer.displayName}")
                                }
                            }
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Button(onClick = {
                                    vm.switchScope(LocalEngine.FeedScope.SocialFriend(peer.peerId, blendWithSelf = true), "Blend: ${peer.displayName}")
                                    onOpenDiscover()
                                }) { Text("✨ Blend: Me + ${peer.displayName}") }
                                FilledTonalButton(onClick = {
                                    vm.switchScope(LocalEngine.FeedScope.SocialFriend(peer.peerId, blendWithSelf = false), "${peer.displayName}'s Taste")
                                    onOpenDiscover()
                                }) { Text("${peer.displayName}'s Taste") }
                            }
                            if (peerBuckets.isNotEmpty()) {
                                HorizontalDivider()
                                peerBuckets.forEach { pb ->
                                    val expanded = expandedPeerBucketId == pb.bucket.id
                                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                        Text("${pb.bucket.emoji} ${pb.bucket.name} (${pb.trackCount})", style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                                        TextButton(onClick = {
                                            if (expanded) expandedPeerBucketId = null
                                            else {
                                                expandedPeerBucketId = pb.bucket.id
                                                vm.loadBucketTracks(pb.bucket.id)
                                            }
                                        }) { Text(if (expanded) "Hide" else "Listen") }
                                    }
                                    if (expanded) {
                                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                            vm.selectedBucketTracks.take(25).forEach { bt ->
                                                val k = normalizeKey(bt.rec.artist, bt.rec.title)
                                                TrackListRow(
                                                    title = bt.rec.title,
                                                    artist = bt.rec.artist,
                                                    artworkUrl = bt.rec.artworkUrl,
                                                    trackKey = k,
                                                    previewState = previewState,
                                                    previewsEnabled = vm.previewsEnabled,
                                                    ytmIcon = ytmIcon,
                                                    onTogglePreview = { vm.togglePreview(bt.rec) },
                                                    onOpenYtm = { vm.openInYtm(ctx, bt.rec) },
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        } else {
            item(key = "friends_status") {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    if (vm.friendsStatus.isNotBlank()) {
                        Text(vm.friendsStatus, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    if (tab == 1) {
                        Text(
                            "Unrated candidates ranked by broad appeal and group reactions.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
            val cards = if (tab == 0) vm.friendsQueue else vm.friendsAudition
            items(cards, key = { "card_${tab}_${it.rec.artist}::${it.rec.title}" }) { card ->
                val key = normalizeKey(card.rec.artist, card.rec.title)
                val rateExpanded = expandedRateCardKey == key
                TrackListRow(
                    title = card.rec.title,
                    artist = card.rec.artist,
                    artworkUrl = card.rec.artworkUrl,
                    trackKey = key,
                    previewState = previewState,
                    previewsEnabled = vm.previewsEnabled,
                    ytmIcon = ytmIcon,
                    onTogglePreview = { vm.togglePreview(card.rec) },
                    onOpenYtm = { vm.openInYtm(ctx, card.rec) },
                    metaContent = {
                        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            if (card.rec.matchLabel.startsWith("Friends")) {
                                BadgePill(card.rec.matchLabel, Color(0x3334D399), Color(0xFF34D399))
                            }
                            if (card.rec.why.isNotBlank()) {
                                Text(
                                    card.rec.why,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    },
                    menuItems = listOf(
                        TrackRowMenuItem(
                            label = "Start Seed Radio",
                            icon = Icons.Default.Radio,
                            tint = MaterialTheme.colorScheme.secondary,
                            onClick = {
                                vm.startRadio(card.rec)
                                onOpenDiscover()
                            },
                        ),
                    ),
                    bottomContent = {
                        Column(
                            modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp),
                            verticalArrangement = Arrangement.spacedBy(2.dp),
                        ) {
                            HorizontalDivider()
                            FlowRow(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                                verticalArrangement = Arrangement.Center,
                            ) {
                                TextButton(
                                    onClick = { vm.groupReact(card, "liked") },
                                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                                ) { Text("Group: Liked") }
                                TextButton(
                                    onClick = { vm.groupReact(card, "mixed") },
                                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                                ) { Text("Mixed") }
                                TextButton(
                                    onClick = { vm.groupReact(card, "didnt_work") },
                                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                                ) { Text("Didn't work") }
                                TextButton(
                                    onClick = { expandedRateCardKey = if (rateExpanded) null else key },
                                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                                ) {
                                    Text("Rate")
                                    Icon(
                                        if (rateExpanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                                        contentDescription = null,
                                        modifier = Modifier.size(16.dp),
                                    )
                                }
                            }
                            if (rateExpanded) {
                                FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                    listOf("love", "like", "meh", "dislike").forEach { r ->
                                        TextButton(
                                            onClick = { vm.friendsContextRate(card, r) },
                                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                                        ) { Text(r.replaceFirstChar { it.uppercase() }) }
                                    }
                                    TextButton(
                                        onClick = { vm.teachPersonal(card, "like") },
                                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                                    ) { Text("Also teach my recs") }
                                }
                            }
                        }
                    },
                )
            }
        }
    }

    pendingDeletePeer?.let { (peerId, displayName) ->
        AlertDialog(
            onDismissRequest = { pendingDeletePeer = null },
            title = { Text("Remove friend?") },
            text = { Text("Remove $displayName and their imported playlists from your Social Circle? You can re-import their file anytime.") },
            confirmButton = {
                TextButton(
                    onClick = {
                        pendingDeletePeer = null
                        vm.deleteSocialPeer(peerId)
                    },
                ) { Text("Remove", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = {
                TextButton(onClick = { pendingDeletePeer = null }) { Text("Cancel") }
            },
        )
    }
}
