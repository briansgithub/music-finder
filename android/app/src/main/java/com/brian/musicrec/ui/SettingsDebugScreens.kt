package com.brian.musicrec.ui

import android.Manifest
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.BugReport
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.brian.musicrec.core.DebugLog
import java.text.SimpleDateFormat
import java.time.LocalDate
import java.util.Date
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun SettingsScreen(
    vm: RecViewModel,
    onBack: () -> Unit,
    onOpenDebug: () -> Unit = {},
) {
    val ctx = LocalContext.current
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) vm.importUri(ctx, uri)
    }
    val saveCsvLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/csv")) { uri ->
        if (uri != null) vm.exportCsvToUri(ctx, uri, "liked_and_loved")
    }
    val saveM3uLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("audio/x-mpegurl")) { uri ->
        if (uri != null) vm.exportM3u8ToUri(ctx, uri, "liked_and_loved", "Music Finder — Liked & Loved")
    }
    val saveZipLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { uri ->
        if (uri != null) vm.exportPosterityZipToUri(ctx, uri)
    }
    val notifPerm = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        vm.updateQuickRateNotif(granted)
    }
    val googleConsent = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { res ->
        vm.onGoogleConsentResult(res.data)
    }
    val ytLikedFilePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) vm.loadYouTubeLikedFromFileUri(ctx, uri)
    }
    val ytConsent = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { res ->
        vm.onYouTubeConsentResult(res.data)
    }
    LaunchedEffect(Unit) {
        vm.refreshAutoSkippedArtists()
        vm.refreshEngineInfo()
        vm.refreshSkipList()
        vm.refreshYtSyncStatus()
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Settings") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                    }
                },
            )
        },
    ) { pad ->
        Column(
            Modifier.padding(pad).padding(16.dp).verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            SettingsSectionCard("Google Profile Sync & Drive Backups") {
                Text(
                    "Real-time auto-sync (~2.5s after every rating or playlist edit, plus automatic background flush on app close & 6h safety net) via Google Drive appDataFolder.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (vm.googleSyncEnabled) {
                    val liveBadge = when {
                        vm.googleSyncBusy -> " · Syncing…"
                        vm.googleSyncDirty -> " · Pending sync"
                        else -> " · Up to date"
                    }
                    Text(
                        (if (vm.googleSyncEmail.isNotBlank()) "Connected: ${vm.googleSyncEmail}" else "Google Sync enabled") + liveBadge,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.secondary,
                    )
                    if (vm.googleSyncLastAt > 0L) {
                        val fmt = remember { SimpleDateFormat("MMM d, h:mm a", Locale.getDefault()) }
                        Text("Last synced: ${fmt.format(Date(vm.googleSyncLastAt))}", style = MaterialTheme.typography.bodySmall)
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(
                            onClick = {
                                vm.syncNowWithGoogle(silent = false) { pi ->
                                    googleConsent.launch(IntentSenderRequest.Builder(pi).build())
                                }
                            },
                            enabled = !vm.googleSyncBusy && !vm.useRemote,
                        ) { Text(if (vm.googleSyncBusy) "Syncing…" else "Sync now") }
                        OutlinedButton(onClick = { vm.disconnectGoogleSync() }, enabled = !vm.googleSyncBusy) {
                            Text("Disconnect")
                        }
                    }
                } else {
                    Button(
                        onClick = {
                            vm.connectGoogleSync { pi ->
                                googleConsent.launch(IntentSenderRequest.Builder(pi).build())
                            }
                        },
                        enabled = !vm.googleSyncBusy && !vm.useRemote,
                    ) { Text(if (vm.googleSyncBusy) "Connecting…" else "Connect Google Account") }
                }
                SettingSwitch(
                    title = "Visible My Drive/Music Finder/ backups",
                    subtitle = "Uses narrow app-files-only Drive access (drive.file) to keep live Liked_Songs.csv, Friends_Songs.csv, and monthly posterity snapshots visible in your Drive.",
                    checked = vm.visibleDriveBackupEnabled,
                    enabled = !vm.googleSyncBusy && !vm.useRemote,
                    onCheckedChange = { on ->
                        vm.toggleVisibleDriveBackup(on) { pi ->
                            googleConsent.launch(IntentSenderRequest.Builder(pi).build())
                        }
                    },
                )
                if (vm.googleSyncStatus.isNotBlank()) {
                    Text(vm.googleSyncStatus, style = MaterialTheme.typography.bodySmall)
                }
                if (vm.googleSyncNeedsCloudSetup) {
                    Text(
                        "Setup needed: register an Android OAuth 2.0 Client ID in Google Cloud Console for package ${ctx.packageName} with your keystore SHA-1 and enable the Google Drive API.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            }

            SettingsSectionCard("YouTube / YouTube Music Sync") {
                Text(
                    "Import your YouTube Liked Songs as Loved (auto-filtering skip-listed artists and non-song videos), or keep playlists in sync with YouTube Music.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Button(
                        onClick = {
                            vm.fetchYouTubeLikedForReview { pi ->
                                ytConsent.launch(IntentSenderRequest.Builder(pi).build())
                            }
                        },
                        enabled = !vm.ytLikedLoading && !vm.ytBusy && !vm.useRemote,
                    ) { Text(if (vm.ytLikedLoading) "Fetching Liked…" else "Import Liked Songs from YT") }
                    FilledTonalButton(
                        onClick = { ytLikedFilePicker.launch(arrayOf("*/*")) },
                        enabled = !vm.ytLikedLoading && !vm.useRemote,
                    ) { Text("Import Liked JSON…") }
                }
                if (vm.ytLikedProgress.isNotBlank()) {
                    Text(vm.ytLikedProgress, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.secondary)
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(
                        onClick = {
                            vm.connectAndLoadYouTubePlaylists { pi ->
                                ytConsent.launch(IntentSenderRequest.Builder(pi).build())
                            }
                        },
                        enabled = !vm.ytBusy && !vm.useRemote,
                    ) { Text(if (vm.ytBusy) "Working…" else if (vm.ytConnected) "Refresh YT Playlists" else "Connect YouTube") }
                    if (vm.ytConnected) {
                        OutlinedButton(onClick = { vm.disconnectYouTube() }, enabled = !vm.ytBusy) { Text("Disconnect") }
                    }
                }
                HorizontalDivider()
                SettingSwitch(
                    title = "Auto-sync with YouTube Music",
                    subtitle = "Keeps YouTube in step automatically: Loves" + (if (vm.ytSyncIncludeLikes) " & Likes" else "") +
                        " → Liked Music" + (if (vm.ytSyncPlaylists) ", Friends & your playlists → private YouTube playlists" else "") +
                        ". Un-rating or removing a song removes it on YouTube only if Music Finder added it.",
                    checked = vm.ytAutoSync,
                    enabled = vm.ytConnected && !vm.useRemote,
                    onCheckedChange = { vm.updateYtAutoSync(it) },
                )
                if (vm.ytAutoSync) {
                    SettingSwitch(
                        title = "Include Likes (not only Loves)",
                        subtitle = "Off: only Loves go to YouTube Liked Music.",
                        checked = vm.ytSyncIncludeLikes,
                        onCheckedChange = { vm.updateYtSyncIncludeLikes(it) },
                    )
                    SettingSwitch(
                        title = "Sync playlists",
                        subtitle = "Friends and each custom playlist get a matching private YouTube playlist.",
                        checked = vm.ytSyncPlaylists,
                        onCheckedChange = { vm.updateYtSyncPlaylists(it) },
                    )
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    FilledTonalButton(
                        onClick = { vm.syncYouTubeNow { pi -> ytConsent.launch(IntentSenderRequest.Builder(pi).build()) } },
                        enabled = !vm.ytBusy && !vm.useRemote,
                    ) { Text("Sync now") }
                    if (vm.ytSyncLastAt > 0L) {
                        Text(
                            "Last sync " + android.text.format.DateUtils.getRelativeTimeSpanString(vm.ytSyncLastAt) +
                                (if (vm.ytSyncLastReport.isNotBlank()) ": ${vm.ytSyncLastReport}" else ""),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
                HorizontalDivider()
                Text("Filtered artists / channels (excluded from YT imports & recs)", style = MaterialTheme.typography.labelLarge)
                var newSkip by remember { mutableStateOf("") }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    vm.skipList.forEach { name ->
                        FilterChip(
                            selected = true,
                            onClick = { vm.removeSkipArtist(name) },
                            label = { Text("$name ✕") },
                        )
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    OutlinedTextField(
                        value = newSkip,
                        onValueChange = { newSkip = it },
                        label = { Text("Add artist/channel to filter out") },
                        singleLine = true,
                        modifier = Modifier.weight(1f),
                        enabled = !vm.useRemote,
                    )
                    FilledTonalButton(
                        onClick = { vm.addSkipArtist(newSkip); newSkip = "" },
                        enabled = newSkip.isNotBlank() && !vm.useRemote,
                    ) { Text("Add") }
                }
                if (vm.ytStatus.isNotBlank()) {
                    Text(vm.ytStatus, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.secondary)
                }
            }

            SettingsSectionCard("Audition & Playback") {
                SettingSwitch(
                    title = "Legal 30-second previews & Bluetooth controls",
                    subtitle = "Preloads parallel queues (3 Personal + 3 Random + 2 Radio tracks) with dual standby players for instant skipping and mode toggling; maps Bluetooth Next → Skip, Previous → Undo. Never streams YouTube audio.",
                    checked = vm.previewsEnabled,
                    onCheckedChange = { vm.updatePreviewsEnabled(it) },
                )
                SettingSwitch(
                    title = "Auto-play 30s preview on new card",
                    subtitle = "Private-FM style instant audition when advancing cards.",
                    checked = vm.autoPlayPreview,
                    enabled = vm.previewsEnabled,
                    onCheckedChange = { vm.updateAutoPlayPreview(it) },
                )
                SettingSwitch(
                    title = "YTM Quick-Rate notification",
                    subtitle = "Post Love / Like / Dislike / Skip→Next controls in your notification shade when playing in YouTube Music.",
                    checked = vm.quickRateNotif,
                    enabled = !vm.useRemote,
                    onCheckedChange = { on ->
                        if (on && Build.VERSION.SDK_INT >= 33) notifPerm.launch(Manifest.permission.POST_NOTIFICATIONS)
                        else vm.updateQuickRateNotif(on)
                    },
                )
            }

            SettingsSectionCard("Discovery & Supply") {
                SettingSwitch(
                    title = "Auto-refill & tag enrichment",
                    subtitle = "Politely pull new collaborative candidates (Deezer, ListenBrainz, MusicBrainz, Last.fm) and enrich tags/artwork in the background.",
                    checked = vm.autoRefill,
                    enabled = !vm.useRemote,
                    onCheckedChange = { vm.updateAutoRefill(it) },
                )
                if (!vm.useRemote && vm.autoSkippedArtists.isNotEmpty()) {
                    HorizontalDivider()
                    Text("Artists skipped after three tracks", style = MaterialTheme.typography.titleSmall)
                    vm.autoSkippedArtists.forEach { artist ->
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Text(artist, modifier = Modifier.weight(1f))
                            TextButton(onClick = { vm.allowSkippedArtist(artist) }, enabled = !vm.busy) { Text("Allow again") }
                        }
                    }
                }
                HorizontalDivider()
                var keyInput by remember { mutableStateOf(vm.lastfmKey) }
                OutlinedTextField(
                    value = keyInput,
                    onValueChange = { keyInput = it },
                    label = { Text("Last.fm API key (optional — unlocks track.getSimilar)") },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    enabled = !vm.useRemote,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = { vm.saveLastfmKey(keyInput) }, enabled = !vm.useRemote && keyInput.trim() != vm.lastfmKey) { Text("Save key") }
                    FilledTonalButton(onClick = { vm.refill() }, enabled = !vm.useRemote && !vm.busy) { Text("Refill & enrich now") }
                }
                if (vm.lastfmKey.isBlank()) {
                    Text(
                        "No Last.fm key set: Deezer, ListenBrainz, MusicBrainz, iTunes & Odesli still run automatically.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                HorizontalDivider()
                Text(
                    "Minimum confidence for new releases: ${"%.2f".format(vm.freshMinConfidence)}",
                    style = MaterialTheme.typography.bodySmall,
                )
                Slider(
                    value = vm.freshMinConfidence,
                    onValueChange = { vm.setFreshMin(it) },
                    valueRange = 0.5f..0.9f,
                    steps = 7,
                    enabled = !vm.useRemote,
                )
            }

            SettingsSectionCard("Engine & Network") {
                SettingSwitch(
                    title = "Use remote engine (PC)",
                    subtitle = "Off = standalone on-device engine (default).",
                    checked = vm.useRemote,
                    onCheckedChange = { vm.setRemote(it) },
                )
                OutlinedTextField(
                    value = vm.baseUrl,
                    onValueChange = { vm.baseUrl = it; vm.saveUrl() },
                    label = { Text("Remote engine URL") },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    enabled = vm.useRemote,
                )
                SettingSwitch(
                    title = "Online video-ID & metadata lookup",
                    subtitle = "Uses Odesli + MusicBrainz + Deezer/iTunes through one rate-limited queue. Off = strictly offline.",
                    checked = vm.allowOnlineLookup,
                    onCheckedChange = { vm.setOnlineLookup(it) },
                )
            }

            SettingsSectionCard("Perpetual Posterity Exports & Data") {
                Text(
                    "Save open, human-readable records (CSV, M3U8) or a full Posterity .ZIP archive (all CSVs, M3U8s, lossless sync JSON, learned model weights, and raw SQLite DB).",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Button(
                        onClick = { saveZipLauncher.launch("musicfinder-archive-${LocalDate.now()}.zip") },
                        enabled = !vm.busy && !vm.useRemote,
                    ) { Text("Save Posterity .ZIP") }
                    FilledTonalButton(
                        onClick = { saveCsvLauncher.launch("musicfinder-liked-${LocalDate.now()}.csv") },
                        enabled = !vm.busy && !vm.useRemote,
                    ) { Text("Save Liked CSV") }
                    FilledTonalButton(
                        onClick = { saveM3uLauncher.launch("musicfinder-liked-${LocalDate.now()}.m3u8") },
                        enabled = !vm.busy && !vm.useRemote,
                    ) { Text("Save M3U8") }
                    OutlinedButton(onClick = { vm.sharePosterityZip(ctx) }, enabled = !vm.busy && !vm.useRemote) { Text("Share .ZIP") }
                    OutlinedButton(onClick = { vm.exportData(ctx) }) { Text("Share JSON") }
                }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    OutlinedButton(onClick = { picker.launch(arrayOf("*/*")) }, enabled = !vm.busy) { Text("Import seed / backup / friend…") }
                    OutlinedButton(onClick = { vm.reimportBundled() }, enabled = !vm.busy) { Text("Re-import bundled seed") }
                    OutlinedButton(onClick = { vm.recalibrate() }, enabled = !vm.useRemote) { Text("Recalibrate confidence") }
                }
                if (vm.status.isNotBlank()) {
                    Text(vm.status, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.secondary)
                }
            }

            SettingsSectionCard("Diagnostics & Debug") {
                SelectionContainer {
                    Text(
                        vm.engineInfo,
                        style = MaterialTheme.typography.bodySmall,
                        fontFamily = FontFamily.Monospace,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                OutlinedButton(onClick = onOpenDebug) {
                    Icon(Icons.Default.BugReport, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Open Debug Log & Candidate Funnel")
                }
            }
        }
    }
}

@Composable
private fun SettingsSectionCard(
    title: String,
    content: @Composable ColumnScope.() -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(title, style = MaterialTheme.typography.titleMedium)
        Card(
            shape = RoundedCornerShape(16.dp),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(
                Modifier.padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
                content = content,
            )
        }
    }
}

@Composable
private fun SettingSwitch(
    title: String,
    subtitle: String,
    checked: Boolean,
    enabled: Boolean = true,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.weight(1f).padding(end = 12.dp)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Switch(checked = checked, onCheckedChange = onCheckedChange, enabled = enabled)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DebugScreen(vm: RecViewModel, onBack: () -> Unit) {
    val ctx = LocalContext.current
    var tick by remember { mutableIntStateOf(0) }
    var errorsOnly by remember { mutableStateOf(false) }

    DisposableEffect(Unit) {
        DebugLog.listener = { tick++ }
        onDispose { DebugLog.listener = null }
    }
    LaunchedEffect(Unit) {
        vm.refreshEngineInfo()
        if (!vm.useRemote) vm.refreshFunnel()
    }
    val entries = remember(tick, errorsOnly) {
        DebugLog.snapshot().let { l -> if (errorsOnly) l.filter { it.kind == DebugLog.Kind.ERROR } else l }.asReversed()
    }
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Debug") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                    }
                },
            )
        },
    ) { pad ->
        Column(
            Modifier.padding(pad).padding(16.dp).verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = {
                    val header = "Music Finder debug log\nengine=${if (vm.useRemote) "remote ${vm.baseUrl}" else "on-device"}\n" +
                        "device=${android.os.Build.MODEL} sdk=${android.os.Build.VERSION.SDK_INT}\n${vm.engineInfo}\n----"
                    vm.shareText(ctx, "musicfinder-debug.log", "Music Finder debug log", DebugLog.dump(header))
                }) { Text("Share log") }
                TextButton(onClick = { errorsOnly = !errorsOnly }) { Text(if (errorsOnly) "Show all" else "Errors only") }
                TextButton(onClick = { DebugLog.clear(); tick++ }) { Text("Clear") }
            }
            SelectionContainer {
                Text(
                    "Queues: personal=${vm.personalQueueReadyCount}/3 · random=${vm.randomQueueReadyCount}/3 · mode=${if (vm.randomMode) "random" else vm.activeScopeLabel}\n${vm.engineInfo}",
                    fontFamily = FontFamily.Monospace,
                    fontSize = 11.sp,
                )
            }
            if (vm.funnelInfo.isNotEmpty()) {
                Text("Candidate funnel", style = MaterialTheme.typography.titleMedium)
                SelectionContainer { Text(vm.funnelInfo, fontFamily = FontFamily.Monospace, fontSize = 11.sp) }
            }
            Text("Recent (${entries.size})", style = MaterialTheme.typography.titleMedium)
            entries.take(300).forEach { e ->
                Text(
                    e.format(),
                    fontFamily = FontFamily.Monospace,
                    fontSize = 11.sp,
                    color = if (e.kind == DebugLog.Kind.ERROR) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onBackground,
                )
            }
        }
    }
}
