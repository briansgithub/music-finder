package com.brian.musicrec.ui

import android.content.ClipboardManager
import android.content.Context
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.PlaylistAdd
import androidx.compose.material.icons.automirrored.filled.Undo
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Casino
import androidx.compose.material.icons.filled.CheckCircleOutline
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentPaste
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Explore
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.Groups
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Link
import androidx.compose.material.icons.filled.MoreHoriz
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
import androidx.compose.material3.ButtonDefaults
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
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.brian.musicrec.core.Recommendation
import com.brian.musicrec.core.engine.ArtistFamiliarity
import com.brian.musicrec.core.engine.DiscoveryMix
import com.brian.musicrec.core.engine.DiscoveryTrait
import com.brian.musicrec.core.engine.GenreTaxonomy
import com.brian.musicrec.core.engine.LocalEngine
import com.brian.musicrec.core.engine.MusicalFit
import com.brian.musicrec.core.engine.ReleaseWindow
import com.brian.musicrec.core.engine.normalizeKey
import com.brian.musicrec.media.PreviewPlayer

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun DiscoverScreen(
    vm: RecViewModel,
    contentPadding: PaddingValues,
    filtersOpen: Boolean = false,
    onFiltersOpenChange: (Boolean) -> Unit = {},
    newPlaylistOpen: Boolean = false,
    onNewPlaylistOpenChange: (Boolean) -> Unit = {},
    urlRadioOpen: Boolean = false,
    onUrlRadioOpenChange: (Boolean) -> Unit = {},
) {
    val ctx = LocalContext.current
    val haptics = LocalHapticFeedback.current
    val rec = vm.rec
    val previewState by vm.previewPlayer.state.collectAsState()
    val ytmIcon = rememberYtmAppIcon(ctx)
    var fixOpen by remember { mutableStateOf(false) }
    var songActionsOpen by remember(rec?.artist, rec?.title) { mutableStateOf(false) }
    var knownTrack by remember { mutableStateOf<Recommendation?>(null) }
    var traitTrack by remember { mutableStateOf<Recommendation?>(null) }
    var bucketSheetOpen by remember { mutableStateOf(false) }
    var transitionDir by remember { mutableIntStateOf(1) } // +1 forward, -1 undo/back

    LaunchedEffect(filtersOpen) {
        if (filtersOpen && !vm.useRemote) vm.refreshGenreCounts()
    }

    // Active criteria summary strip (only shown when non-default constraints or mix are active)
    val activeCriteriaParts = remember(vm.useRemote, vm.recommendationCriteria, vm.discoveryMix, vm.dials) {
        if (vm.useRemote) {
            buildList {
                if (vm.dials.lane != "auto") add(vm.dials.lane.replaceFirstChar { it.uppercase() })
                vm.dials.enabledGenres?.let { add("${it.size} genres") }
            }
        } else {
            val c = vm.recommendationCriteria
            if (c == null) emptyList()
            else buildList {
                if (c.genres != null) add(c.genreSummary())
                if (c.releaseWindow != ReleaseWindow.ANY) add(c.releaseSummary())
                if (c.artistFamiliarity != ArtistFamiliarity.ANY) add(c.artistSummary())
                if (c.musicalFit != MusicalFit.ANY) add(c.fitSummary())
                if (c.provenOnly) add("Proven only")
                if (vm.discoveryMix != DiscoveryMix.OFF) add("Mix: ${vm.discoveryMix.label}")
            }
        }
    }

    Column(
        modifier = Modifier
            .padding(contentPadding)
            .padding(horizontal = 16.dp)
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        if (!vm.useRemote) {
            SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                SegmentedButton(
                    selected = !vm.randomMode,
                    onClick = {
                        if (vm.randomMode) {
                            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            transitionDir = -1
                            vm.setRandomMode(false)
                        }
                    },
                    shape = SegmentedButtonDefaults.itemShape(index = 0, count = 2),
                    enabled = !vm.busy,
                    icon = { Icon(Icons.Default.Explore, contentDescription = null, modifier = Modifier.size(18.dp)) },
                    label = {
                        Text(
                            vm.activeScopeLabel,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    },
                )
                SegmentedButton(
                    selected = vm.randomMode,
                    onClick = {
                        if (!vm.randomMode) {
                            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            transitionDir = 1
                            vm.setRandomMode(true)
                        }
                    },
                    shape = SegmentedButtonDefaults.itemShape(index = 1, count = 2),
                    enabled = !vm.busy && !vm.wildcardLoading,
                    icon = {
                        if (vm.wildcardLoading) {
                            CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                        } else {
                            Icon(Icons.Default.Casino, contentDescription = null, modifier = Modifier.size(18.dp))
                        }
                    },
                    label = {
                        Text(
                            if (vm.wildcardLoading) "Finding…" else "Random",
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    },
                )
            }
        }

        if (activeCriteriaParts.isNotEmpty() && !vm.randomMode) {
            Surface(
                onClick = { onFiltersOpenChange(true) },
                color = MaterialTheme.colorScheme.surfaceContainer,
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(
                    Modifier.padding(horizontal = 12.dp, vertical = 9.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Icon(
                        Icons.Default.Tune,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(16.dp),
                    )
                    Text(
                        activeCriteriaParts.joinToString(" · "),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    Text(
                        "Edit",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
            }
        }

        // Active Discovery Detour or Seed Radio banner
        val detour = vm.discoveryDetour
        if (detour != null) {
            val completedSteps = (3 - detour.remaining).coerceIn(0, 3)
            Surface(
                color = MaterialTheme.colorScheme.primary.copy(alpha = 0.14f),
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Icon(
                        Icons.Default.AutoAwesome,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(20.dp),
                    )
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                        Text(
                            detour.trait?.let { "Keep the ${it.label.lowercase()}" } ?: "Discovery detour",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.primary,
                            fontWeight = FontWeight.SemiBold,
                        )
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Text(
                                detour.anchor.title,
                                style = MaterialTheme.typography.bodySmall,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f, fill = false),
                            )
                            Row(horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                                repeat(3) { idx ->
                                    Box(
                                        Modifier
                                            .size(6.dp)
                                            .clip(CircleShape)
                                            .background(
                                                if (idx < completedSteps) MaterialTheme.colorScheme.primary
                                                else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.35f),
                                            ),
                                    )
                                }
                            }
                        }
                    }
                    TextButton(
                        onClick = { vm.endDiscoveryDetour() },
                        enabled = !vm.busy,
                    ) { Text("Return") }
                }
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

        // Main recommendation card with subtle ambient artwork-hue tint & directional transitions
        val ambientBrush = remember(rec?.artist, rec?.title) {
            if (rec == null) {
                Brush.verticalGradient(listOf(Color.Transparent, Color.Transparent))
            } else {
                val hue = seedHue("${rec.artist}::${rec.title}")
                Brush.verticalGradient(
                    colors = listOf(
                        Color.hsl(hue, 0.42f, 0.17f).copy(alpha = 0.55f),
                        Color.Transparent,
                    ),
                    startY = 0f,
                    endY = 380f,
                )
            }
        }

        Card(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(24.dp),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
        ) {
            Box(Modifier.fillMaxWidth().background(ambientBrush)) {
                AnimatedContent(
                    targetState = rec,
                    contentKey = { it?.let { t -> "${t.artist}::${t.title}" } ?: if (vm.busy) "__loading__" else "__empty__" },
                    transitionSpec = {
                        val dir = transitionDir
                        (slideInHorizontally(animationSpec = tween(180)) { w -> dir * (w / 6) } + fadeIn(tween(180)))
                            .togetherWith(slideOutHorizontally(animationSpec = tween(140)) { w -> -dir * (w / 8) } + fadeOut(tween(140)))
                    },
                    label = "discover_card",
                ) { currentRec ->
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        when {
                            vm.busy && currentRec == null -> {
                                Box(Modifier.fillMaxWidth().height(260.dp), contentAlignment = Alignment.Center) {
                                    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                                        CircularProgressIndicator()
                                        Text("Finding your next track…", style = MaterialTheme.typography.bodyMedium)
                                    }
                                }
                            }
                            currentRec == null -> {
                                Column(Modifier.padding(vertical = 24.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                                    ) {
                                        if (vm.genreRefilling) {
                                            CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                                        }
                                        Text("No matching tracks left", style = MaterialTheme.typography.titleMedium)
                                    }
                                    Text(
                                        vm.freshExhausted ?: if (vm.genreRefilling) "Fetching fresh tracks for your selected genres…"
                                        else "Edit your criteria to widen the search.",
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        if (!vm.randomMode) {
                                            FilledTonalButton(onClick = { onFiltersOpenChange(true) }) { Text("Edit criteria") }
                                            if (!vm.useRemote) {
                                                OutlinedButton(onClick = {
                                                    transitionDir = 1
                                                    vm.setRandomMode(true)
                                                }) { Text("Switch to Random") }
                                            }
                                        } else {
                                            FilledTonalButton(onClick = {
                                                transitionDir = -1
                                                vm.setRandomMode(false)
                                            }) { Text("Back to ${vm.activeScopeLabel}") }
                                        }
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
                                TrackHeader(currentRec)

                                // PRIMARY HERO CONTROL: prominent 30-second preview Play/Pause + interactive scrub slider
                                if (vm.previewsEnabled) {
                                    val key = normalizeKey(currentRec.artist, currentRec.title)
                                    val active = previewState.playingKey == key
                                    val isErrorForThis = previewState.activeTrack?.key == key && previewState.error.isNotBlank()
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
                                                onClick = { vm.togglePreview(currentRec) },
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
                                                            isErrorForThis -> previewState.error
                                                            else -> "30-second preview"
                                                        },
                                                        style = MaterialTheme.typography.labelMedium,
                                                        color = if (isErrorForThis) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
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
                                                        else vm.togglePreview(currentRec)
                                                        isDragging = false
                                                    },
                                                    enabled = active || currentRec.previewUrl.isNotBlank() || key in previewState.preloadedKeys,
                                                    modifier = Modifier.fillMaxWidth().semantics {
                                                        contentDescription = "Preview position"
                                                    },
                                                )
                                            }
                                        }
                                    }
                                }

                                // Semantic, balanced primary rating row: Skip (neutral) · Like (tonal) · Love (hero primary)
                                val canRate = !vm.busy
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    OutlinedButton(
                                        onClick = {
                                            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                            transitionDir = 1
                                            vm.skip()
                                        },
                                        enabled = canRate,
                                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 10.dp),
                                        modifier = Modifier.weight(1f).heightIn(min = 48.dp),
                                    ) {
                                        Icon(Icons.Default.SkipNext, contentDescription = null, modifier = Modifier.size(18.dp))
                                        Spacer(Modifier.width(4.dp))
                                        Text("Skip", maxLines = 1, softWrap = false)
                                    }
                                    FilledTonalButton(
                                        onClick = {
                                            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                            transitionDir = 1
                                            vm.rate("like")
                                        },
                                        enabled = canRate,
                                        colors = ButtonDefaults.filledTonalButtonColors(
                                            containerColor = MaterialTheme.colorScheme.secondaryContainer,
                                            contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                                        ),
                                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 10.dp),
                                        modifier = Modifier.weight(1f).heightIn(min = 48.dp),
                                    ) {
                                        Icon(Icons.Default.ThumbUp, contentDescription = null, modifier = Modifier.size(18.dp))
                                        Spacer(Modifier.width(4.dp))
                                        Text("Like", maxLines = 1, softWrap = false)
                                    }
                                    Button(
                                        onClick = {
                                            haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                                            transitionDir = 1
                                            vm.rate("love")
                                        },
                                        enabled = canRate,
                                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 10.dp),
                                        modifier = Modifier.weight(1f).heightIn(min = 48.dp),
                                    ) {
                                        Icon(Icons.Default.Favorite, contentDescription = null, modifier = Modifier.size(18.dp))
                                        Spacer(Modifier.width(4.dp))
                                        Text("Love", maxLines = 1, softWrap = false)
                                    }
                                }

                                // Secondary actions row
                                FlowRow(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalArrangement = Arrangement.spacedBy(4.dp),
                                ) {
                                    OutlinedButton(
                                        onClick = { vm.openInYtm(ctx, currentRec) },
                                        modifier = Modifier.heightIn(min = 48.dp),
                                    ) {
                                        if (ytmIcon != null) {
                                            Image(bitmap = ytmIcon, contentDescription = null, modifier = Modifier.size(18.dp).clip(CircleShape))
                                        } else {
                                            Icon(Icons.Default.PlayArrow, contentDescription = null, modifier = Modifier.size(18.dp))
                                        }
                                        Spacer(Modifier.width(6.dp))
                                        Text(if (currentRec.ytmHandoff == "watch") "YouTube Music" else "Search YT Music")
                                    }
                                    if (vm.undoDepth > 0) {
                                        TextButton(
                                            onClick = {
                                                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                                transitionDir = -1
                                                vm.undo()
                                            },
                                            enabled = canRate,
                                            modifier = Modifier.heightIn(min = 48.dp),
                                        ) {
                                            Icon(Icons.AutoMirrored.Filled.Undo, contentDescription = null, modifier = Modifier.size(18.dp))
                                            Spacer(Modifier.width(6.dp))
                                            Text("Undo")
                                        }
                                    }
                                    TextButton(
                                        onClick = { songActionsOpen = true },
                                        enabled = canRate,
                                        modifier = Modifier.heightIn(min = 48.dp).semantics { contentDescription = "More song actions" },
                                    ) {
                                        Icon(Icons.Default.MoreHoriz, contentDescription = null, modifier = Modifier.size(18.dp))
                                        Spacer(Modifier.width(6.dp))
                                        Text("More")
                                    }
                                }

                                RecommendationExplanation(currentRec, vm.whyOpen, vm.useRemote) { vm.whyOpen = !vm.whyOpen }
                            }
                        }
                    }
                }
            }
        }

        Spacer(Modifier.height(8.dp))
    }

    // Thumb-friendly Song Actions Bottom Sheet (replaces 11-item text-only dropdown)
    if (songActionsOpen && rec != null) {
        ModalBottomSheet(onDismissRequest = { songActionsOpen = false }) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp)
                    .padding(bottom = 24.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(
                    rec.title,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(horizontal = 8.dp),
                )
                Text(
                    rec.artist,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.primary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                )

                Spacer(Modifier.height(4.dp))
                Text(
                    "Feedback",
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                )
                if (!vm.useRemote) {
                    SheetActionRow("Already know this", Icons.Default.CheckCircleOutline) {
                        songActionsOpen = false
                        knownTrack = rec
                    }
                }
                SheetActionRow("Not now (postpone)", Icons.Default.Schedule) {
                    songActionsOpen = false
                    transitionDir = 1
                    vm.notNow()
                }
                SheetActionRow("Meh", Icons.Outlined.SentimentNeutral, tint = Color(0xFFF59E0B)) {
                    songActionsOpen = false
                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    transitionDir = 1
                    vm.rate("meh")
                }
                SheetActionRow("Dislike", Icons.Default.ThumbDown, tint = Color(0xFFEF4444)) {
                    songActionsOpen = false
                    haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                    transitionDir = 1
                    vm.rate("dislike")
                }

                HorizontalDivider(Modifier.padding(vertical = 6.dp))
                Text(
                    "Explore & Save",
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                )
                if (!vm.useRemote) {
                    SheetActionRow("Start Seed Radio", Icons.Default.Radio, tint = MaterialTheme.colorScheme.secondary) {
                        songActionsOpen = false
                        vm.startRadio(rec)
                    }
                    if (rec.slot == "wildcard") {
                        SheetActionRow("Give me three more like this", Icons.Default.AutoAwesome, tint = MaterialTheme.colorScheme.primary) {
                            songActionsOpen = false
                            vm.startDiscoveryDetour(rec)
                        }
                    }
                    if (DiscoveryTrait.entries.any { it.matches(rec.tags) }) {
                        SheetActionRow("Keep a trait (change genre)", Icons.Default.AutoAwesome, tint = MaterialTheme.colorScheme.secondary) {
                            songActionsOpen = false
                            traitTrack = rec
                        }
                    }
                    SheetActionRow("Add to playlists", Icons.AutoMirrored.Filled.PlaylistAdd) {
                        songActionsOpen = false
                        bucketSheetOpen = true
                    }
                    SheetActionRow("Like for me & Friends", Icons.Default.Groups, tint = Color(0xFF34D399)) {
                        songActionsOpen = false
                        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        transitionDir = 1
                        vm.rateForFriends("like")
                    }
                    SheetActionRow("Love for me & Friends", Icons.Default.Favorite, tint = MaterialTheme.colorScheme.primary) {
                        songActionsOpen = false
                        haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                        transitionDir = 1
                        vm.rateForFriends("love")
                    }
                }
                SheetActionRow("Correct YouTube song link", Icons.Default.Link) {
                    songActionsOpen = false
                    fixOpen = true
                }
            }
        }
    }

    knownTrack?.let { track ->
        AlertDialog(
            onDismissRequest = { knownTrack = null },
            title = { Text("Already know this?") },
            text = { Text("Hide ${track.title} from discovery. You can also save it as a Love.") },
            confirmButton = {
                TextButton(onClick = {
                    knownTrack = null
                    transitionDir = 1
                    vm.markAlreadyKnown(track, love = false)
                }) { Text("Already know it") }
            },
            dismissButton = {
                TextButton(onClick = {
                    knownTrack = null
                    transitionDir = 1
                    vm.markAlreadyKnown(track, love = true)
                }) { Text("Know it and love it") }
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
                modifier = Modifier
                    .padding(horizontal = 20.dp)
                    .padding(bottom = 28.dp)
                    .imePadding()
                    .verticalScroll(rememberScrollState()),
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
                            Spacer(Modifier.width(8.dp))
                            Text("${b.emoji.ifBlank { "🎵" }} ${b.name}", style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
                            Text("${bs.trackCount} tracks", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }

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
                            haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                            transitionDir = 1
                            vm.saveTrackBuckets(rec, selected, personalRating = "love", advanceAfter = true, newPlaylistName = newName)
                            bucketSheetOpen = false
                        },
                        modifier = Modifier.weight(1f),
                    ) { Text("Save + Love") }
                    FilledTonalButton(
                        onClick = {
                            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            transitionDir = 1
                            vm.saveTrackBuckets(rec, selected, personalRating = "like", advanceAfter = true, newPlaylistName = newName)
                            bucketSheetOpen = false
                        },
                        modifier = Modifier.weight(1f),
                    ) { Text("Save + Like") }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    OutlinedButton(
                        onClick = {
                            transitionDir = 1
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
        vm.recommendationCriteria?.let { RecommendationTuningSheet(vm, it) { onFiltersOpenChange(false) } }
    }

    if (filtersOpen && vm.useRemote) {
        var genreQuery by remember { mutableStateOf("") }
        ModalBottomSheet(onDismissRequest = { onFiltersOpenChange(false) }) {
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
            onDismissRequest = { onNewPlaylistOpenChange(false) },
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
                        onNewPlaylistOpenChange(false)
                    },
                    enabled = name.isNotBlank(),
                ) { Text("Create & Open") }
            },
            dismissButton = { TextButton(onClick = { onNewPlaylistOpenChange(false) }) { Text("Cancel") } },
        )
    }

    // Keyboard-safe Bottom Sheet: Seed Radio from YouTube URL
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

        ModalBottomSheet(
            onDismissRequest = { onUrlRadioOpenChange(false) },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp)
                    .padding(bottom = 28.dp)
                    .imePadding()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text("Seed Radio from YouTube URL", style = MaterialTheme.typography.titleLarge)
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
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .toggleable(alsoLove, role = Role.Checkbox) { alsoLove = it }
                        .padding(horizontal = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Checkbox(checked = alsoLove, onCheckedChange = null)
                    Spacer(Modifier.width(8.dp))
                    Text("Count as Loved song", style = MaterialTheme.typography.bodyMedium)
                }
                if (inPlaylist) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .toggleable(alsoAddToPlaylist, role = Role.Checkbox) { alsoAddToPlaylist = it }
                            .padding(horizontal = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Checkbox(checked = alsoAddToPlaylist, onCheckedChange = null)
                        Spacer(Modifier.width(8.dp))
                        Text("Also add to ${vm.activeScopeLabel}", style = MaterialTheme.typography.bodyMedium)
                    }
                }
                HorizontalDivider()
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    OutlinedButton(onClick = { onUrlRadioOpenChange(false) }, modifier = Modifier.weight(1f)) { Text("Cancel") }
                    Button(
                        onClick = {
                            vm.seedRadioFromYouTubeUrl(artist, title, videoId, alsoLove, alsoAddToPlaylist)
                            onUrlRadioOpenChange(false)
                        },
                        enabled = artist.isNotBlank() && title.isNotBlank() && !parsing,
                        modifier = Modifier.weight(1f),
                    ) { Text("Start Radio") }
                }
            }
        }
    }

    // Keyboard-safe Bottom Sheet: Correct YouTube song link
    if (fixOpen && rec != null) {
        var input by remember { mutableStateOf("") }
        ModalBottomSheet(
            onDismissRequest = { fixOpen = false },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp)
                    .padding(bottom = 28.dp)
                    .imePadding()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text("Wrong song?", style = MaterialTheme.typography.titleLarge)
                Text(
                    "Paste the correct YouTube / YouTube Music link (or 11-char video ID) for “${rec.title}”. Tip: you can also Share a song from YouTube Music straight to Music Finder.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                    OutlinedTextField(
                        value = input,
                        onValueChange = { input = it },
                        singleLine = true,
                        label = { Text("Link or video ID") },
                        modifier = Modifier.weight(1f),
                    )
                    FilledTonalIconButton(
                        onClick = {
                            val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                            val clip = cm?.primaryClip?.takeIf { it.itemCount > 0 }
                                ?.getItemAt(0)?.coerceToText(ctx)?.toString()?.trim().orEmpty()
                            if (clip.isNotBlank()) input = clip
                        },
                    ) {
                        Icon(Icons.Default.ContentPaste, contentDescription = "Paste link")
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    OutlinedButton(onClick = { fixOpen = false }, modifier = Modifier.weight(1f)) { Text("Cancel") }
                    Button(
                        onClick = { vm.correctVideo(input); fixOpen = false },
                        enabled = input.isNotBlank(),
                        modifier = Modifier.weight(1f),
                    ) { Text("Save") }
                }
            }
        }
    }
}

@Composable
private fun SheetActionRow(
    label: String,
    icon: ImageVector,
    tint: Color = MaterialTheme.colorScheme.onSurface,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .clip(RoundedCornerShape(12.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.size(20.dp))
        Text(label, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurface)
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
