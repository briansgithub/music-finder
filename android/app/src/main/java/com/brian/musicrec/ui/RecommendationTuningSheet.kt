package com.brian.musicrec.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.RestartAlt
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.brian.musicrec.core.engine.ArtistFamiliarity
import com.brian.musicrec.core.engine.CriteriaPreview
import com.brian.musicrec.core.engine.CriterionStrength
import com.brian.musicrec.core.engine.DiscoveryMix
import com.brian.musicrec.core.engine.GenreTaxonomy
import com.brian.musicrec.core.engine.MusicalFit
import com.brian.musicrec.core.engine.RecommendationCriteria
import com.brian.musicrec.core.engine.ReleaseWindow
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private enum class TuningSection { GENRES, ARTIST, FIT, RELEASE, ADVANCED }

private fun String.displayName() = replaceFirstChar { it.uppercase() }

internal fun RecommendationCriteria.genreSummary(): String {
    val names = genres ?: return "Any genre"
    if (names.isEmpty()) return "No genres selected"
    val label = names.take(2).joinToString(" or ") { it.displayName() }
    val extra = if (names.size > 2) " +${names.size - 2}" else ""
    return when (genreStrength) {
        CriterionStrength.MUST_MATCH -> "$label$extra only"
        CriterionStrength.PREFER -> "Prefer ${label.replaceFirstChar { it.lowercase() }}$extra"
        CriterionStrength.STRONGLY_PREFER -> "Strongly prefer ${label.replaceFirstChar { it.lowercase() }}$extra"
    }
}

internal fun RecommendationCriteria.releaseSummary(): String =
    if (releaseWindow == ReleaseWindow.ANY) "Any time"
    else when (releaseStrength) {
        CriterionStrength.MUST_MATCH -> "${releaseWindow.label} only"
        CriterionStrength.PREFER -> "Prefer ${releaseWindow.label.lowercase()}"
        CriterionStrength.STRONGLY_PREFER -> "Strongly prefer ${releaseWindow.label.lowercase()}"
    }

internal fun RecommendationCriteria.artistSummary(): String =
    if (artistFamiliarity == ArtistFamiliarity.ANY) artistFamiliarity.label
    else artistStrength.describe(artistFamiliarity.label)

internal fun RecommendationCriteria.fitSummary(): String =
    if (musicalFit == MusicalFit.ANY) musicalFit.label else fitStrength.describe(musicalFit.label)

private fun CriterionStrength.describe(choice: String): String = when (this) {
    CriterionStrength.MUST_MATCH -> "$choice · required"
    else -> "$label · $choice"
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
internal fun RecommendationTuningSheet(vm: RecViewModel, initial: RecommendationCriteria, onDismiss: () -> Unit) {
    val scope = vm.activeScope
    val sheetScope = rememberCoroutineScope()
    var applying by remember { mutableStateOf(false) }
    var draft by remember(scope, initial) { mutableStateOf(initial) }
    var mix by remember(scope, initial) { mutableStateOf(vm.discoveryMix) }
    var section by remember(scope) { mutableStateOf<TuningSection?>(null) }
    var query by remember(scope) { mutableStateOf("") }
    var preview by remember(scope, draft) { mutableStateOf<CriteriaPreview?>(null) }
    var showPreviewTracks by remember(scope) { mutableStateOf(false) }
    var relaxation by remember(scope, draft) { mutableStateOf<RecViewModel.ReleaseRelaxation?>(null) }

    val defaultCriteria = remember { RecommendationCriteria() }
    val isNonDefault = draft != defaultCriteria || mix != DiscoveryMix.OFF

    LaunchedEffect(scope) {
        vm.refreshGenreCounts()
    }
    LaunchedEffect(scope, draft) {
        delay(200)
        val result = vm.previewCriteria(scope, draft)
        preview = result
        relaxation = if (result.count == 0) vm.previewReleaseRelaxation(scope, draft) else null
    }

    ModalBottomSheet(
        onDismissRequest = { if (!applying) onDismiss() },
        sheetState = rememberModalBottomSheetState(
            skipPartiallyExpanded = true,
            confirmValueChange = { it != SheetValue.Hidden || !applying },
        ),
    ) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    "Tune ${vm.activeScopeLabel}",
                    style = MaterialTheme.typography.titleLarge,
                    modifier = Modifier.weight(1f).semantics { heading() },
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (isNonDefault) {
                    TextButton(
                        onClick = {
                            draft = defaultCriteria
                            mix = DiscoveryMix.OFF
                        },
                        enabled = !applying,
                    ) {
                        Icon(Icons.Default.RestartAlt, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Reset")
                    }
                }
            }

            Column(
                Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()).padding(vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                TuningRow(
                    title = "Genres",
                    value = draft.genreSummary(),
                    expanded = section == TuningSection.GENRES,
                    isActive = draft.genres != null,
                ) {
                    section = if (section == TuningSection.GENRES) null else TuningSection.GENRES
                }
                if (section == TuningSection.GENRES) {
                    OutlinedTextField(
                        value = query,
                        onValueChange = { query = it },
                        label = { Text("Search genres and moods") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    val selected = draft.genres.orEmpty()
                    fun toggle(genre: String) {
                        val next = if (genre in selected) selected - genre else selected + genre
                        draft = draft.copy(genres = next.takeUnless { it.isEmpty() })
                    }
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        FilterChip(
                            selected = draft.genres == null,
                            onClick = { draft = draft.copy(genres = null) },
                            label = { Text("Any genre") },
                        )
                        selected.forEach { genre ->
                            val cnt = vm.genreCounts[genre]
                            val labelText = if (cnt != null && cnt > 0) "${genre.displayName()} ($cnt)" else genre.displayName()
                            FilterChip(selected = true, onClick = { toggle(genre) }, label = { Text(labelText) })
                        }
                    }
                    if (selected.isNotEmpty()) {
                        StrengthChips(draft.genreStrength) { draft = draft.copy(genreStrength = it) }
                        Text("Must match accepts any of the genres you select.", style = MaterialTheme.typography.bodySmall)
                    }
                    val extraGenres = vm.dials.availableGenres - GenreTaxonomy.ALL_GENRES.toSet()
                    val groups = if (extraGenres.isEmpty()) GenreTaxonomy.GROUPS
                    else GenreTaxonomy.GROUPS + GenreTaxonomy.Group("More genres", extraGenres)
                    val matchingGroups = groups.mapNotNull { group ->
                        val options = group.genres.filter {
                            it !in selected && (GenreTaxonomy.expandedMatchSet(listOf(it)).any { term -> term.contains(query.trim(), ignoreCase = true) } ||
                                group.name.contains(query.trim(), ignoreCase = true))
                        }
                        options.takeIf { it.isNotEmpty() }?.let { group.name to it }
                    }
                    if (matchingGroups.isEmpty() && query.isNotBlank()) {
                        Text("No genres or moods match that search.", style = MaterialTheme.typography.bodySmall)
                    }
                    matchingGroups.forEach { (group, options) ->
                        Text(group, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.secondary)
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            options.forEach { genre ->
                                val cnt = vm.genreCounts[genre]
                                val labelText = if (cnt != null && cnt > 0) "${genre.displayName()} ($cnt)" else genre.displayName()
                                FilterChip(selected = false, onClick = { toggle(genre) }, label = { Text(labelText) })
                            }
                        }
                    }
                }

                TuningRow(
                    title = "Artist familiarity",
                    value = draft.artistSummary(),
                    expanded = section == TuningSection.ARTIST,
                    isActive = draft.artistFamiliarity != ArtistFamiliarity.ANY,
                ) {
                    section = if (section == TuningSection.ARTIST) null else TuningSection.ARTIST
                }
                if (section == TuningSection.ARTIST) {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        ArtistFamiliarity.entries.forEach { option ->
                            FilterChip(
                                selected = draft.artistFamiliarity == option,
                                onClick = { draft = draft.copy(artistFamiliarity = option) },
                                label = { Text(option.label) },
                            )
                        }
                    }
                    if (draft.artistFamiliarity != ArtistFamiliarity.ANY) {
                        StrengthChips(draft.artistStrength) { draft = draft.copy(artistStrength = it) }
                    }
                    Text(
                        "Saving or rating a track marks its artist as explored. Skipping three different tracks hides that artist.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }

                TuningRow(
                    title = "Musical fit",
                    value = draft.fitSummary(),
                    expanded = section == TuningSection.FIT,
                    isActive = draft.musicalFit != MusicalFit.ANY,
                ) {
                    section = if (section == TuningSection.FIT) null else TuningSection.FIT
                }
                if (section == TuningSection.FIT) {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        MusicalFit.entries.forEach { option ->
                            FilterChip(
                                selected = draft.musicalFit == option,
                                onClick = { draft = draft.copy(musicalFit = option) },
                                label = { Text(option.label) },
                            )
                        }
                    }
                    if (draft.musicalFit != MusicalFit.ANY) {
                        StrengthChips(draft.fitStrength) { draft = draft.copy(fitStrength = it) }
                        val detail = when (draft.musicalFit) {
                            MusicalFit.CLOSE -> "Favor the moods and genres you like. A familiar mood carries a little more weight."
                            MusicalFit.BRIDGE -> "Keep a familiar mood or genre and change the other."
                            MusicalFit.DIFFERENT -> "Find a different mood and genre when both have enough information."
                            MusicalFit.ANY -> ""
                        }
                        Text(detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }

                TuningRow(
                    title = "Release date",
                    value = draft.releaseSummary(),
                    expanded = section == TuningSection.RELEASE,
                    isActive = draft.releaseWindow != ReleaseWindow.ANY,
                ) {
                    section = if (section == TuningSection.RELEASE) null else TuningSection.RELEASE
                }
                if (section == TuningSection.RELEASE) {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        ReleaseWindow.entries.forEach { window ->
                            FilterChip(
                                selected = draft.releaseWindow == window,
                                onClick = { draft = draft.copy(releaseWindow = window) },
                                label = { Text(window.label) },
                            )
                        }
                    }
                    if (draft.releaseWindow != ReleaseWindow.ANY) {
                        StrengthChips(draft.releaseStrength) { draft = draft.copy(releaseStrength = it) }
                        val example = if (draft.releaseStrength == CriterionStrength.MUST_MATCH) {
                            "Every pick needs a known release date in this window."
                        } else {
                            "Older tracks can still play. Releases in this window move up."
                        }
                        Text(example, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }

                TuningRow(
                    title = "Advanced",
                    value = listOfNotNull(
                        if (draft.provenOnly) "Proven catalog only" else null,
                        if (mix != DiscoveryMix.OFF) "Mix: ${mix.label}" else null,
                    ).joinToString(" · ").ifEmpty { "Catalog and mix frequency" },
                    expanded = section == TuningSection.ADVANCED,
                    isActive = draft.provenOnly || mix != DiscoveryMix.OFF,
                ) {
                    section = if (section == TuningSection.ADVANCED) null else TuningSection.ADVANCED
                }
                if (section == TuningSection.ADVANCED) {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        FilterChip(
                            selected = !draft.provenOnly,
                            onClick = { draft = draft.copy(provenOnly = false) },
                            label = { Text("Any catalog") },
                        )
                        FilterChip(
                            selected = draft.provenOnly,
                            onClick = { draft = draft.copy(provenOnly = true) },
                            label = { Text("Proven catalog only") },
                        )
                    }
                    Text("Mix frequency for this session", style = MaterialTheme.typography.titleSmall)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        DiscoveryMix.entries.forEach { option ->
                            FilterChip(selected = mix == option, onClick = { mix = option }, label = { Text(option.label) })
                        }
                    }
                }
            }

            // Sticky live preview status & optional sample tracks above actions
            HorizontalDivider()
            Column(
                modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                val sample = preview
                when {
                    sample == null -> Text(
                        "Checking available tracks…",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    sample.count == 0 -> {
                        Text(
                            "No matching tracks in the local catalog.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                        )
                        if (draft.musicalFit != MusicalFit.ANY && draft.fitStrength == CriterionStrength.MUST_MATCH) {
                            Text(
                                "Try Prefer for musical fit, or save more songs with mood and genre tags.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        relaxation?.let { suggestion ->
                            TextButton(
                                onClick = { draft = suggestion.criteria },
                                contentPadding = PaddingValues(horizontal = 4.dp, vertical = 0.dp),
                            ) {
                                Text("Try ${suggestion.criteria.releaseWindow.label} · ${matchCount(suggestion.count)}")
                            }
                        }
                    }
                    else -> {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            val available = if (sample.count == 1) "1 available track" else "${sample.count} available tracks"
                            Text(
                                available,
                                style = MaterialTheme.typography.labelLarge,
                                color = MaterialTheme.colorScheme.secondary,
                            )
                            if (sample.tracks.isNotEmpty()) {
                                TextButton(
                                    onClick = { showPreviewTracks = !showPreviewTracks },
                                    contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp),
                                ) {
                                    Text(if (showPreviewTracks) "Hide preview" else "Preview picks")
                                }
                            }
                        }
                        if (showPreviewTracks) {
                            Column(
                                modifier = Modifier.fillMaxWidth().padding(bottom = 4.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                sample.tracks.take(3).forEach { track ->
                                    Text(
                                        "${track.title} · ${track.artist}",
                                        style = MaterialTheme.typography.bodySmall,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                        }
                    }
                }
            }

            Row(
                Modifier.fillMaxWidth().padding(vertical = 8.dp),
                horizontalArrangement = Arrangement.End,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TextButton(
                    onClick = onDismiss,
                    enabled = !applying,
                    modifier = Modifier.heightIn(min = 48.dp),
                ) { Text("Cancel") }
                Spacer(Modifier.width(8.dp))
                Button(
                    onClick = {
                        applying = true
                        sheetScope.launch {
                            try {
                                vm.applyRecommendationCriteria(scope, draft, mix, onDismiss).join()
                            } finally {
                                applying = false
                            }
                        }
                    },
                    enabled = !applying && !vm.busy && (draft != initial || mix != vm.discoveryMix),
                    modifier = Modifier.heightIn(min = 48.dp),
                ) { Text("Apply to next song") }
            }
        }
    }
}

private fun matchCount(count: Int) = if (count == 1) "1 match" else "$count matches"

@Composable
private fun TuningRow(
    title: String,
    value: String,
    expanded: Boolean,
    isActive: Boolean = false,
    onClick: () -> Unit,
) {
    Surface(
        onClick = onClick,
        shape = MaterialTheme.shapes.medium,
        color = if (isActive) MaterialTheme.colorScheme.surfaceContainerHigh else MaterialTheme.colorScheme.surfaceContainer,
        modifier = Modifier.semantics { stateDescription = if (expanded) "Expanded" else "Collapsed" },
    ) {
        Row(
            Modifier.fillMaxWidth().padding(12.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    if (isActive) {
                        Box(
                            Modifier
                                .size(7.dp)
                                .clip(CircleShape)
                                .background(MaterialTheme.colorScheme.primary),
                        )
                    }
                    Text(title, style = MaterialTheme.typography.titleSmall, fontWeight = if (isActive) FontWeight.SemiBold else FontWeight.Medium)
                }
                Text(
                    value,
                    style = MaterialTheme.typography.bodyMedium,
                    color = if (isActive) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Icon(if (expanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore, contentDescription = null)
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun StrengthChips(strength: CriterionStrength, onChoose: (CriterionStrength) -> Unit) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        CriterionStrength.entries.forEach { option ->
            FilterChip(selected = option == strength, onClick = { onChoose(option) }, label = { Text(option.label) })
        }
    }
}
