package com.brian.musicrec.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.Radio
import androidx.compose.material.icons.filled.ThumbDown
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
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
    val ytmIcon = rememberYtmAppIcon(ctx)
    val previewState by vm.previewPlayer.state.collectAsState()

    LaunchedEffect(vm.activeScope, vm.recommendationCriteria) {
        if (!vm.useRemote) vm.loadDailyPicks()
    }

    Column(Modifier.padding(contentPadding).fillMaxSize()) {
        Text(
            "Curated batch tailored to ${vm.activeScopeLabel} & active filters · Tap cover to preview",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
        )

        when {
            vm.useRemote -> Box(Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
                Text("Daily Picks runs with the on-device engine.", color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            vm.dailyLoading -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                CircularProgressIndicator()
            }
            vm.dailyPicks.isEmpty() -> Box(Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
                Text(
                    "No picks available with current filters. Try widening your criteria in Discover or running Refill.",
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            else -> LazyColumn(
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                items(vm.dailyPicks, key = { "${it.artist}::${it.title}" }) { item ->
                    val key = normalizeKey(item.artist, item.title)
                    val metaText = listOfNotNull(
                        item.matchLabel.takeIf { it.isNotBlank() },
                        if (!item.isKnownArtist) "New artist" else null,
                        item.tags.take(2).joinToString(" · ").takeIf { it.isNotBlank() },
                    ).joinToString(" · ")

                    TrackListRow(
                        title = item.title,
                        artist = item.artist,
                        artworkUrl = item.artworkUrl,
                        trackKey = key,
                        previewState = previewState,
                        previewsEnabled = vm.previewsEnabled,
                        ytmIcon = ytmIcon,
                        onTogglePreview = { vm.togglePreview(item) },
                        onOpenYtm = { vm.openInYtm(ctx, item) },
                        metaContent = if (metaText.isNotBlank()) {
                            {
                                Text(
                                    metaText,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        } else null,
                        primaryAction = {
                            IconButton(onClick = { vm.rateTrackDirectly(item, "love") }) {
                                Icon(Icons.Default.Favorite, contentDescription = "Love ${item.title}", tint = Color(0xFFFF5A79))
                            }
                        },
                        menuItems = listOf(
                            TrackRowMenuItem(
                                label = "Start Seed Radio",
                                icon = Icons.Default.Radio,
                                tint = MaterialTheme.colorScheme.secondary,
                                onClick = {
                                    vm.startRadio(item)
                                    onOpenDiscover()
                                },
                            ),
                            TrackRowMenuItem(
                                label = "Dislike",
                                icon = Icons.Default.ThumbDown,
                                isDestructive = true,
                                onClick = { vm.rateTrackDirectly(item, "dislike") },
                            ),
                        ),
                    )
                }
            }
        }
    }
}
