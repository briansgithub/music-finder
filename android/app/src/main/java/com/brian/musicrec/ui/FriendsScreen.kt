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
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Explore
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PersonAdd
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Share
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
    val previewState by vm.previewPlayer.state.collectAsState()
    var tab by remember { mutableIntStateOf(0) }
    var expandedPeerBucketId by remember { mutableStateOf<String?>(null) }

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

    Column(
        Modifier.padding(contentPadding).padding(horizontal = 16.dp).verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text("Friends & Social", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
        Text(
            "Explicit Friends Loves/Likes always appear first, followed by broad-appeal favorites. Share & import friend profiles for tailored Friend or Blend feeds.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            FilterChip(selected = tab == 0, onClick = { tab = 0 }, label = { Text("Play for friends") })
            FilterChip(selected = tab == 1, onClick = { tab = 1 }, label = { Text("Audition") })
            FilterChip(selected = tab == 2, onClick = { tab = 2 }, label = { Text("Social Circle (${vm.socialPeers.size})") })
            TextButton(onClick = { vm.loadFriends(); vm.refreshBucketsAndSocial() }) { Text("Refresh") }
        }

        if (tab == 0) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilledTonalButton(onClick = {
                    vm.switchScope(LocalEngine.FeedScope.Bucket(LocalEngine.FRIENDS_BUCKET_ID), "Friends")
                    onOpenDiscover()
                }) {
                    Icon(Icons.Default.Explore, contentDescription = null, modifier = Modifier.size(16.dp))
                    Text(" Discover Friends Playlist")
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

        if (tab == 2) {
            // Social Circle (Future-proofed portable friend profile sharing & Friend / Blend feeds)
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
                            Text(" Share My Profile")
                        }
                        FilledTonalButton(
                            onClick = { importFriendLauncher.launch(arrayOf("*/*")) },
                            modifier = Modifier.weight(1f),
                        ) {
                            Icon(Icons.Default.PersonAdd, contentDescription = null, modifier = Modifier.size(16.dp))
                            Text(" Add Friend File")
                        }
                    }
                    if (vm.status.isNotBlank()) {
                        Text(vm.status, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.secondary)
                    }
                }
            }

            if (vm.socialPeers.isEmpty()) {
                Text(
                    "No friends added yet. Tap Share My Profile to send your taste profile to a friend, or Add Friend File to import theirs.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else {
                vm.socialPeers.forEach { peer ->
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
                                    Text("${peerBuckets.size} playlist(s) · $totalTracks tracks", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                                IconButton(onClick = { vm.deleteSocialPeer(peer.peerId) }) {
                                    Icon(Icons.Default.Delete, contentDescription = "Remove friend")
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
                                }) { Text("Discover (${peer.displayName}'s Taste)") }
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
                                        vm.selectedBucketTracks.take(25).forEach { bt ->
                                            val k = normalizeKey(bt.rec.artist, bt.rec.title)
                                            val playing = previewState.playingKey == k && previewState.isPlaying
                                            Row(
                                                Modifier.fillMaxWidth().padding(vertical = 3.dp),
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                            ) {
                                                Column(Modifier.weight(1f)) {
                                                    Text(bt.rec.title, style = MaterialTheme.typography.bodyMedium, maxLines = 1)
                                                    Text(bt.rec.artist, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
                                                }
                                                if (vm.previewsEnabled) {
                                                    IconButton(onClick = { vm.togglePreview(bt.rec) }) {
                                                        Icon(if (playing) Icons.Default.Pause else Icons.Default.PlayArrow, contentDescription = "Preview")
                                                    }
                                                }
                                                TextButton(onClick = { vm.openInYtm(ctx, bt.rec) }) { Text("YTM") }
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
            Text(vm.friendsStatus, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            val cards = if (tab == 0) vm.friendsQueue else vm.friendsAudition
            if (tab == 1) {
                Text("Unrated candidates ranked by broad appeal and group reactions.", style = MaterialTheme.typography.bodySmall)
            }
            cards.forEach { card ->
                val key = normalizeKey(card.rec.artist, card.rec.title)
                val playing = previewState.playingKey == key && previewState.isPlaying
                Card(
                    Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(16.dp),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
                ) {
                    Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            ArtworkBox(
                                artworkUrl = card.rec.artworkUrl,
                                seedKey = key,
                                modifier = Modifier.size(52.dp),
                                cornerRadius = 12,
                            )
                            Column(Modifier.weight(1f)) {
                                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                                    Text(card.rec.title, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f, fill = false))
                                    if (card.rec.matchLabel.startsWith("Friends")) {
                                        BadgePill(card.rec.matchLabel, Color(0x3334D399), Color(0xFF34D399))
                                    }
                                }
                                Text(card.rec.artist, color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.bodyMedium)
                                Text(card.rec.why, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            if (vm.previewsEnabled) {
                                IconButton(onClick = { vm.togglePreview(card.rec) }) {
                                    Icon(if (playing) Icons.Default.Pause else Icons.Default.PlayArrow, contentDescription = "30s preview")
                                }
                            }
                        }
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            Button(onClick = { vm.openInYtm(ctx, card.rec) }) { Text("Play") }
                            TextButton(onClick = { vm.groupReact(card, "liked") }) { Text("Group: Liked") }
                            TextButton(onClick = { vm.groupReact(card, "didnt_work") }) { Text("Didn't work") }
                            TextButton(onClick = { vm.groupReact(card, "mixed") }) { Text("Mixed") }
                        }
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text("Me here:", style = MaterialTheme.typography.bodySmall, modifier = Modifier.align(Alignment.CenterVertically))
                            listOf("love", "like", "meh", "dislike").forEach { r ->
                                TextButton(onClick = { vm.friendsContextRate(card, r) }) { Text(r.replaceFirstChar { it.uppercase() }) }
                            }
                            TextButton(onClick = { vm.teachPersonal(card, "like") }) { Text("Also teach my recs") }
                        }
                    }
                }
            }
        }
    }
}
