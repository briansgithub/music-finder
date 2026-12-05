package com.brian.musicrec.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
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
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Radio
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.ThumbDown
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.brian.musicrec.core.engine.normalizeKey

/** NetEase Cloud Music–inspired Daily Picks batch view. */
@Composable
fun DailyPicksScreen(
    vm: RecViewModel,
    contentPadding: PaddingValues,
    onOpenDiscover: () -> Unit,
) {
    val ctx = LocalContext.current
    val previewState by vm.previewPlayer.state.collectAsState()

    LaunchedEffect(vm.activeScope, vm.recommendationCriteria) {
        if (!vm.useRemote) vm.loadDailyPicks()
    }

    Column(Modifier.padding(contentPadding).fillMaxSize()) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text("Daily Picks", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                Text(
                    "Curated batch tailored to ${vm.activeScopeLabel} & active filters",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            TextButton(onClick = { vm.loadDailyPicks() }, enabled = !vm.dailyLoading && !vm.useRemote) {
                Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
                Text(" Refresh")
            }
        }

        when {
            vm.useRemote -> Box(Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
                Text("Daily Picks runs with the on-device engine.", color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            vm.dailyLoading -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                CircularProgressIndicator()
            }
            vm.dailyPicks.isEmpty() -> Box(Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
                Text("No picks available with current filters. Try enabling more genres or running Refill.", color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            else -> LazyColumn(
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                items(vm.dailyPicks, key = { "${it.artist}::${it.title}" }) { item ->
                    val key = normalizeKey(item.artist, item.title)
                    val playing = previewState.playingKey == key && previewState.isPlaying
                    Card(
                        shape = RoundedCornerShape(16.dp),
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Row(
                            modifier = Modifier.padding(12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            ArtworkBox(
                                artworkUrl = item.artworkUrl,
                                seedKey = key,
                                modifier = Modifier.size(56.dp),
                                cornerRadius = 12,
                            )
                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Text(item.title, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(item.artist, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(
                                    listOfNotNull(
                                        item.matchLabel.takeIf { it.isNotBlank() },
                                        if (!item.isKnownArtist) "New artist" else null,
                                        item.tags.take(2).joinToString(" · ").takeIf { it.isNotBlank() },
                                    ).joinToString(" · "),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            if (vm.previewsEnabled) {
                                IconButton(onClick = { vm.togglePreview(item) }) {
                                    Icon(if (playing) Icons.Default.Pause else Icons.Default.PlayArrow, contentDescription = "30s preview")
                                }
                            }
                            IconButton(onClick = { vm.openInYtm(ctx, item) }) {
                                Icon(Icons.Default.PlayArrow, contentDescription = "Play in YT Music", tint = MaterialTheme.colorScheme.primary)
                            }
                            IconButton(onClick = { vm.rateTrackDirectly(item, "love") }) {
                                Icon(Icons.Default.Favorite, contentDescription = "Love", tint = Color(0xFFFF5A79))
                            }
                            IconButton(onClick = { vm.rateTrackDirectly(item, "dislike") }) {
                                Icon(Icons.Default.ThumbDown, contentDescription = "Dislike", tint = Color(0xFFEF4444))
                            }
                            IconButton(onClick = { vm.startRadio(item); onOpenDiscover() }) {
                                Icon(Icons.Default.Radio, contentDescription = "Start radio", tint = MaterialTheme.colorScheme.secondary)
                            }
                        }
                    }
                }
            }
        }
    }
}
