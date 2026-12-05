package com.brian.musicrec.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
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
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import coil.request.ImageRequest
import com.brian.musicrec.core.YtmHandoff
import com.brian.musicrec.media.PreviewPlayer
import kotlin.math.abs

@Composable
internal fun rememberYtmAppIcon(ctx: Context): ImageBitmap? = remember(ctx) {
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

internal fun seedHue(seedKey: String): Float = (abs(seedKey.hashCode()) % 360).toFloat()

@Composable
fun ArtworkBox(
    artworkUrl: String,
    seedKey: String,
    modifier: Modifier = Modifier,
    cornerRadius: Int = 20,
) {
    val ctx = LocalContext.current
    val hue = seedHue(seedKey)
    val grad = remember(hue) {
        val c1 = Color.hsl(hue, 0.45f, 0.22f)
        val c2 = Color.hsl((hue + 48f) % 360f, 0.50f, 0.12f)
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
            val req = remember(artworkUrl) {
                ImageRequest.Builder(ctx)
                    .data(artworkUrl)
                    .crossfade(true)
                    .build()
            }
            AsyncImage(
                model = req,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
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
internal fun YtmActionIconButton(
    ytmIcon: ImageBitmap?,
    onClick: () -> Unit,
    contentDescription: String = "Open in YouTube Music",
) {
    IconButton(onClick = onClick) {
        if (ytmIcon != null) {
            Image(
                bitmap = ytmIcon,
                contentDescription = contentDescription,
                modifier = Modifier.size(22.dp).clip(CircleShape),
            )
        } else {
            Icon(
                Icons.AutoMirrored.Filled.OpenInNew,
                contentDescription = contentDescription,
                tint = MaterialTheme.colorScheme.secondary,
                modifier = Modifier.size(20.dp),
            )
        }
    }
}

data class TrackRowMenuItem(
    val label: String,
    val icon: ImageVector,
    val tint: Color? = null,
    val isDestructive: Boolean = false,
    val onClick: () -> Unit,
)

@Composable
internal fun TrackListRow(
    title: String,
    artist: String,
    artworkUrl: String,
    trackKey: String,
    previewState: PreviewPlayer.State,
    previewsEnabled: Boolean,
    ytmIcon: ImageBitmap?,
    onTogglePreview: () -> Unit,
    onOpenYtm: () -> Unit,
    modifier: Modifier = Modifier,
    metaContent: (@Composable () -> Unit)? = null,
    primaryAction: (@Composable () -> Unit)? = null,
    menuItems: List<TrackRowMenuItem> = emptyList(),
    bottomContent: (@Composable () -> Unit)? = null,
) {
    val isThisTrack = previewState.playingKey == trackKey
    val isPlaying = isThisTrack && previewState.isPlaying
    val isLoading = isThisTrack && previewState.isLoading
    var menuOpen by remember(trackKey) { mutableStateOf(false) }

    Card(
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
        modifier = modifier.fillMaxWidth(),
    ) {
        Column {
            Row(
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                // Tap artwork to toggle 30-second preview
                Box(
                    modifier = Modifier
                        .size(52.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .then(
                            if (previewsEnabled) {
                                Modifier
                                    .clickable(onClick = onTogglePreview)
                                    .semantics {
                                        role = Role.Button
                                        contentDescription = when {
                                            isLoading -> "Loading 30 second preview for $title"
                                            isPlaying -> "Pause 30 second preview for $title"
                                            else -> "Play 30 second preview for $title"
                                        }
                                    }
                            } else Modifier,
                        ),
                    contentAlignment = Alignment.Center,
                ) {
                    ArtworkBox(
                        artworkUrl = artworkUrl,
                        seedKey = trackKey,
                        modifier = Modifier.fillMaxSize(),
                        cornerRadius = 12,
                    )
                    if (previewsEnabled) {
                        when {
                            isLoading -> {
                                Box(
                                    Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.55f)),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    CircularProgressIndicator(
                                        modifier = Modifier.size(22.dp),
                                        strokeWidth = 2.dp,
                                        color = Color.White,
                                    )
                                }
                            }
                            isPlaying -> {
                                Box(
                                    Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.48f)),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Icon(
                                        Icons.Default.Pause,
                                        contentDescription = null,
                                        tint = Color.White,
                                        modifier = Modifier.size(24.dp),
                                    )
                                }
                            }
                            else -> {
                                Box(
                                    modifier = Modifier
                                        .align(Alignment.BottomEnd)
                                        .padding(4.dp)
                                        .size(20.dp)
                                        .clip(CircleShape)
                                        .background(Color.Black.copy(alpha = 0.65f)),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Icon(
                                        Icons.Default.PlayArrow,
                                        contentDescription = null,
                                        tint = Color.White,
                                        modifier = Modifier.size(14.dp),
                                    )
                                }
                            }
                        }
                    }
                }

                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        title,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        artist,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.primary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    metaContent?.invoke()
                }

                Row(verticalAlignment = Alignment.CenterVertically) {
                    primaryAction?.invoke()
                    YtmActionIconButton(ytmIcon = ytmIcon, onClick = onOpenYtm)
                    if (menuItems.isNotEmpty()) {
                        Box {
                            IconButton(onClick = { menuOpen = true }) {
                                Icon(
                                    Icons.Default.MoreVert,
                                    contentDescription = "More actions for $title",
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                                menuItems.forEach { item ->
                                    val color = when {
                                        item.isDestructive -> MaterialTheme.colorScheme.error
                                        item.tint != null -> item.tint
                                        else -> MaterialTheme.colorScheme.onSurface
                                    }
                                    DropdownMenuItem(
                                        text = { Text(item.label, color = color) },
                                        leadingIcon = {
                                            Icon(item.icon, contentDescription = null, tint = color, modifier = Modifier.size(18.dp))
                                        },
                                        onClick = {
                                            menuOpen = false
                                            item.onClick()
                                        },
                                    )
                                }
                            }
                        }
                    }
                }
            }

            if (isPlaying || isLoading) {
                if (isLoading) {
                    LinearProgressIndicator(
                        modifier = Modifier.fillMaxWidth().height(2.dp),
                        color = MaterialTheme.colorScheme.primary,
                        trackColor = Color.Transparent,
                    )
                } else {
                    LinearProgressIndicator(
                        progress = { previewState.progress.coerceIn(0f, 1f) },
                        modifier = Modifier.fillMaxWidth().height(2.dp),
                        color = MaterialTheme.colorScheme.primary,
                        trackColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                    )
                }
            }

            bottomContent?.invoke()
        }
    }
}

/** Persistent slim bar pinned above bottom navigation when a 30s preview is active off-card. */
@Composable
internal fun PreviewMiniBar(
    visible: Boolean,
    previewState: PreviewPlayer.State,
    onTogglePlayPause: () -> Unit,
    onStop: () -> Unit,
) {
    val track = previewState.activeTrack
    AnimatedVisibility(
        visible = visible && track != null,
        enter = slideInVertically { it },
        exit = slideOutVertically { it },
    ) {
        if (track != null) {
            Surface(
                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                tonalElevation = 4.dp,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(Modifier.fillMaxWidth()) {
                    if (previewState.isLoading) {
                        LinearProgressIndicator(
                            modifier = Modifier.fillMaxWidth().height(2.dp),
                            color = MaterialTheme.colorScheme.primary,
                        )
                    } else if (previewState.error.isBlank()) {
                        LinearProgressIndicator(
                            progress = { previewState.progress.coerceIn(0f, 1f) },
                            modifier = Modifier.fillMaxWidth().height(2.dp),
                            color = MaterialTheme.colorScheme.primary,
                            trackColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                        )
                    } else {
                        HorizontalDivider(color = MaterialTheme.colorScheme.error.copy(alpha = 0.5f))
                    }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        ArtworkBox(
                            artworkUrl = track.artworkUrl,
                            seedKey = track.key,
                            modifier = Modifier.size(38.dp),
                            cornerRadius = 8,
                        )
                        Column(Modifier.weight(1f)) {
                            Text(
                                track.title,
                                style = MaterialTheme.typography.labelLarge,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                when {
                                    previewState.isLoading -> "Loading 30s preview…"
                                    previewState.error.isNotBlank() -> previewState.error
                                    else -> "${track.artist} · ${PreviewPlayer.formatTimeMs(previewState.positionMs)} / ${PreviewPlayer.formatTimeMs(previewState.durationMs)}"
                                },
                                style = MaterialTheme.typography.labelSmall,
                                color = if (previewState.error.isNotBlank()) MaterialTheme.colorScheme.error
                                else MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        if (previewState.error.isBlank()) {
                            IconButton(
                                onClick = onTogglePlayPause,
                                enabled = !previewState.isLoading,
                            ) {
                                if (previewState.isLoading) {
                                    CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                                } else {
                                    Icon(
                                        if (previewState.isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow,
                                        contentDescription = if (previewState.isPlaying) "Pause preview" else "Resume preview",
                                    )
                                }
                            }
                        }
                        IconButton(onClick = onStop) {
                            Icon(
                                Icons.Default.Close,
                                contentDescription = "Stop preview",
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
        }
    }
}
