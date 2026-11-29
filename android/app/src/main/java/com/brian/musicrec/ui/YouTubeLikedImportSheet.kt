package com.brian.musicrec.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Block
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

/**
 * Interactive review sheet before importing YouTube Liked Videos as "Loved" songs.
 * Splits videos into Accepted Songs vs. Filtered Out (Harry Mack, non-song videos tagged
 * as "Music", Shorts, long mixes, non-music channels) with per-item overrides and permanent skip-list blocking.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun YouTubeLikedImportSheet(vm: RecViewModel) {
    if (!vm.ytLikedReviewOpen) return
    val items = vm.ytLikedReviewItems
    var tab by remember { mutableIntStateOf(0) } // 0 = Songs to Import, 1 = Filtered Out
    var query by remember { mutableStateOf("") }
    // Track checked video IDs (initialized to all classifier-accepted items)
    var checkedIds by remember(items) {
        mutableStateOf(items.filter { it.accepted }.map { it.video.videoId.ifEmpty { "${it.parsedArtist}::${it.parsedTitle}" } }.toSet())
    }

    fun itemId(c: com.brian.musicrec.core.engine.YouTubeLikedClassifier.ClassifiedVideo): String =
        c.video.videoId.ifEmpty { "${c.parsedArtist}::${c.parsedTitle}" }

    val accepted = remember(items) { items.filter { it.accepted } }
    val filtered = remember(items) { items.filter { !it.accepted } }
    val q = query.trim().lowercase()
    val shown = remember(tab, q, accepted, filtered) {
        val base = if (tab == 0) accepted else filtered
        if (q.isEmpty()) base else base.filter {
            q in it.parsedTitle.lowercase() ||
                q in it.parsedArtist.lowercase() ||
                q in it.video.channelTitle.lowercase() ||
                q in it.reason.lowercase()
        }
    }
    val selectedList = remember(items, checkedIds) { items.filter { itemId(it) in checkedIds } }

    ModalBottomSheet(onDismissRequest = { vm.dismissYouTubeLikedReview() }) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp)
                .padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text("Import YouTube Liked Songs", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
            Text(
                "${accepted.size} song(s) matched · ${filtered.size} non-song/skip-listed video(s) filtered out. Checked songs will be imported as Loved.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(
                    selected = tab == 0,
                    onClick = { tab = 0 },
                    label = { Text("Songs (${accepted.size})") },
                )
                FilterChip(
                    selected = tab == 1,
                    onClick = { tab = 1 },
                    label = { Text("Filtered Out (${filtered.size})") },
                )
            }

            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                placeholder = { Text("Filter by title, artist, channel, or reason…") },
                leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )

            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 160.dp, max = 340.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                items(shown, key = { "${tab}_${itemId(it)}_${it.video.title}" }) { item ->
                    val id = itemId(item)
                    val checked = id in checkedIds
                    Surface(
                        onClick = { checkedIds = if (checked) checkedIds - id else checkedIds + id },
                        color = if (checked) MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.35f)
                        else MaterialTheme.colorScheme.surfaceContainerHigh,
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Checkbox(
                                checked = checked,
                                onCheckedChange = { c -> checkedIds = if (c) checkedIds + id else checkedIds - id },
                            )
                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Text(
                                    item.parsedTitle.ifBlank { item.video.title },
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = FontWeight.Medium,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    buildString {
                                        append(item.parsedArtist.ifBlank { item.video.channelTitle })
                                        item.video.durationSec?.let { d ->
                                            append(" · ${d / 60}:${"%02d".format(d % 60)}")
                                        }
                                    },
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.primary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    item.reason,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = if (item.accepted) Color(0xFF34D399) else Color(0xFFF59E0B),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            if (tab == 0 && item.parsedArtist.isNotBlank() && item.parsedArtist != "Unknown") {
                                IconButton(
                                    onClick = {
                                        checkedIds = checkedIds - id
                                        vm.addSkipArtist(item.parsedArtist)
                                    },
                                ) {
                                    Icon(
                                        Icons.Default.Block,
                                        contentDescription = "Block ${item.parsedArtist} from imports",
                                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.size(18.dp),
                                    )
                                }
                            }
                        }
                    }
                }
            }

            HorizontalDivider()
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(
                    onClick = { vm.dismissYouTubeLikedReview() },
                    modifier = Modifier.weight(0.4f),
                ) { Text("Cancel") }
                Button(
                    onClick = { vm.commitYouTubeLikedImport(selectedList) },
                    enabled = selectedList.isNotEmpty() && !vm.busy,
                    modifier = Modifier.weight(0.6f),
                ) { Text("Import ${selectedList.size} as Loved") }
            }
        }
    }
}
