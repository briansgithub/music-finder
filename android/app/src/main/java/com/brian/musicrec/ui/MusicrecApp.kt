package com.brian.musicrec.ui

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.QueueMusic
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Archive
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.CloudDownload
import androidx.compose.material.icons.filled.CloudUpload
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Explore
import androidx.compose.material.icons.filled.Groups
import androidx.compose.material.icons.filled.LibraryMusic
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Radio
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.viewmodel.compose.viewModel
import com.brian.musicrec.core.engine.DiscoveryMix
import com.brian.musicrec.core.engine.LocalEngine
import com.brian.musicrec.core.engine.normalizeKey
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private enum class Tab { DISCOVER, DAILY, LIBRARY, FRIENDS }
private enum class Overlay { NONE, SETTINGS, DEBUG }

private val MusicFinderColors = darkColorScheme(
    primary = Color(0xFFFF5A79),
    onPrimary = Color.White,
    secondary = Color(0xFF38BDF8),
    onSecondary = Color(0xFF062030),
    secondaryContainer = Color(0xFF142A3A),
    onSecondaryContainer = Color(0xFFBBE7FD),
    background = Color(0xFF0E1015),
    surface = Color(0xFF0E1015),
    surfaceContainerLowest = Color(0xFF12151C),
    surfaceContainer = Color(0xFF171B24),
    surfaceContainerHigh = Color(0xFF1E2330),
    surfaceContainerHighest = Color(0xFF272D3D),
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MusicrecApp(
    vm: RecViewModel = viewModel(),
    incomingShare: Pair<String, String>? = null,
    onShareConsumed: () -> Unit = {},
) {
    val ctx = LocalContext.current
    val notifPerm = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { }
    val ytConsent = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { res ->
        vm.onYouTubeConsentResult(res.data)
    }
    val previewState by vm.previewPlayer.state.collectAsState()
    var tab by remember { mutableStateOf(Tab.DISCOVER) }
    var overlay by remember { mutableStateOf(Overlay.NONE) }

    // Discover top-bar controlled modals
    var feedMenuOpen by remember { mutableStateOf(false) }
    var discoverFiltersOpen by remember { mutableStateOf(false) }
    var discoverNewPlaylistOpen by remember { mutableStateOf(false) }
    var discoverUrlRadioOpen by remember { mutableStateOf(false) }

    // Library top-bar controlled modals
    var libraryMenuOpen by remember { mutableStateOf(false) }
    var libraryYtPushOpen by remember { mutableStateOf(false) }
    var libraryNewPlaylistOpen by remember { mutableStateOf(false) }

    val snackbarHostState = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()

    fun showRemovalUndoSnackbar(undo: RecViewModel.PendingRemovalUndo) {
        scope.launch {
            snackbarHostState.currentSnackbarData?.dismiss()
            val dismissTimer = launch {
                delay(5_500)
                snackbarHostState.currentSnackbarData?.dismiss()
            }
            val res = snackbarHostState.showSnackbar(
                message = "Removed “${undo.track.title}” from ${undo.bucketName}",
                actionLabel = "Undo",
                duration = SnackbarDuration.Indefinite,
            )
            dismissTimer.cancel()
            if (res == SnackbarResult.ActionPerformed) {
                vm.undoRemoveTrackFromPlaylist(undo)
            }
        }
    }

    LaunchedEffect(Unit) {
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(ctx, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            notifPerm.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
        vm.refreshDials()
        if (vm.rec == null) vm.loadNext()
    }
    LaunchedEffect(incomingShare) {
        if (incomingShare != null) {
            vm.handleIncomingShare(incomingShare.first, incomingShare.second)
            onShareConsumed()
        }
    }

    BackHandler(enabled = overlay != Overlay.NONE || tab != Tab.DISCOVER) {
        when {
            overlay == Overlay.DEBUG -> overlay = Overlay.SETTINGS
            overlay != Overlay.NONE -> overlay = Overlay.NONE
            else -> tab = Tab.DISCOVER
        }
    }

    val hasActiveTuning = if (vm.useRemote) {
        vm.dials.enabledGenres != null || vm.dials.lane != "auto"
    } else {
        val c = vm.recommendationCriteria
        (c != null && (c.hasRules || c.provenOnly)) || vm.discoveryMix != DiscoveryMix.OFF
    }

    val currentDiscoverKey = vm.rec?.let { normalizeKey(it.artist, it.title) }
    val showMiniBar = vm.previewsEnabled &&
        previewState.activeTrack != null &&
        !(tab == Tab.DISCOVER && currentDiscoverKey != null && currentDiscoverKey == previewState.activeTrack?.key)

    MaterialTheme(colorScheme = MusicFinderColors) {
        when (overlay) {
            Overlay.SETTINGS -> SettingsScreen(
                vm = vm,
                onBack = { overlay = Overlay.NONE },
                onOpenDebug = { overlay = Overlay.DEBUG },
            )
            Overlay.DEBUG -> DebugScreen(vm, onBack = { overlay = Overlay.SETTINGS })
            Overlay.NONE -> {
                Scaffold(
                    snackbarHost = { SnackbarHost(snackbarHostState) },
                    topBar = {
                        TopAppBar(
                            title = {
                                when (tab) {
                                    Tab.DISCOVER -> if (!vm.useRemote) {
                                        Box {
                                            TextButton(
                                                onClick = { feedMenuOpen = true },
                                                enabled = !vm.busy && vm.recommendationCriteria != null,
                                                modifier = Modifier.heightIn(min = 48.dp),
                                            ) {
                                                Text(
                                                    vm.activeScopeLabel,
                                                    style = MaterialTheme.typography.titleLarge,
                                                    color = MaterialTheme.colorScheme.onSurface,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis,
                                                    modifier = Modifier.weight(1f, fill = false),
                                                )
                                                Spacer(Modifier.width(4.dp))
                                                Icon(
                                                    Icons.Default.ExpandMore,
                                                    contentDescription = "Switch feed",
                                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                                    modifier = Modifier.size(20.dp),
                                                )
                                            }
                                            DropdownMenu(
                                                expanded = feedMenuOpen,
                                                onDismissRequest = { feedMenuOpen = false },
                                            ) {
                                                fun choose(feedScope: LocalEngine.FeedScope, label: String) {
                                                    feedMenuOpen = false
                                                    if (feedScope != vm.activeScope) vm.switchScope(feedScope, label)
                                                }
                                                TopBarFeedMenuItem("Global", vm.activeScope is LocalEngine.FeedScope.Global) {
                                                    choose(LocalEngine.FeedScope.Global, "Global")
                                                }
                                                vm.buckets.forEach { summary ->
                                                    val bucket = summary.bucket
                                                    val feedScope = LocalEngine.FeedScope.Bucket(bucket.id)
                                                    val title = "${bucket.emoji.ifBlank { "🎵" }} ${bucket.name}"
                                                    TopBarFeedMenuItem(title, vm.activeScope == feedScope) {
                                                        choose(feedScope, bucket.name)
                                                    }
                                                }
                                                vm.socialPeers.forEach { peer ->
                                                    val feedScope = LocalEngine.FeedScope.SocialFriend(peer.peerId, blendWithSelf = true)
                                                    val label = "Blend with ${peer.displayName}"
                                                    TopBarFeedMenuItem(label, vm.activeScope == feedScope) {
                                                        choose(feedScope, label)
                                                    }
                                                }
                                                HorizontalDivider()
                                                DropdownMenuItem(
                                                    text = { Text("New playlist") },
                                                    leadingIcon = { Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(18.dp)) },
                                                    onClick = { feedMenuOpen = false; discoverNewPlaylistOpen = true },
                                                )
                                                DropdownMenuItem(
                                                    text = { Text("Radio from YouTube link") },
                                                    leadingIcon = { Icon(Icons.Default.Radio, contentDescription = null, modifier = Modifier.size(18.dp)) },
                                                    onClick = { feedMenuOpen = false; discoverUrlRadioOpen = true },
                                                )
                                            }
                                        }
                                    } else {
                                        Text("Discover")
                                    }
                                    Tab.DAILY -> Text("Daily Picks")
                                    Tab.LIBRARY -> Text("Library")
                                    Tab.FRIENDS -> Text("Friends")
                                }
                            },
                            actions = {
                                when (tab) {
                                    Tab.DISCOVER -> {
                                        IconButton(
                                            onClick = { discoverFiltersOpen = true },
                                            enabled = vm.useRemote || vm.recommendationCriteria != null,
                                        ) {
                                            BadgedBox(
                                                badge = {
                                                    if (hasActiveTuning) {
                                                        Badge(containerColor = MaterialTheme.colorScheme.primary)
                                                    }
                                                },
                                            ) {
                                                Icon(
                                                    Icons.Default.Tune,
                                                    contentDescription = "Tune recommendations",
                                                    tint = if (hasActiveTuning) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                                                )
                                            }
                                        }
                                    }
                                    Tab.DAILY -> {
                                        IconButton(
                                            onClick = { vm.loadDailyPicks() },
                                            enabled = !vm.dailyLoading && !vm.useRemote,
                                        ) {
                                            Icon(Icons.Default.Refresh, contentDescription = "Refresh daily picks")
                                        }
                                    }
                                    Tab.LIBRARY -> {
                                        if (!vm.useRemote) {
                                            Box {
                                                IconButton(onClick = { libraryMenuOpen = true }) {
                                                    Icon(Icons.Default.MoreVert, contentDescription = "Library sync and export")
                                                }
                                                DropdownMenu(
                                                    expanded = libraryMenuOpen,
                                                    onDismissRequest = { libraryMenuOpen = false },
                                                ) {
                                                    DropdownMenuItem(
                                                        text = { Text("New playlist") },
                                                        leadingIcon = { Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(18.dp)) },
                                                        onClick = {
                                                            libraryMenuOpen = false
                                                            libraryNewPlaylistOpen = true
                                                        },
                                                    )
                                                    HorizontalDivider()
                                                    DropdownMenuItem(
                                                        text = { Text("Import YouTube Liked Songs") },
                                                        leadingIcon = { Icon(Icons.Default.CloudDownload, contentDescription = null, modifier = Modifier.size(18.dp)) },
                                                        enabled = !vm.ytLikedLoading && !vm.ytBusy,
                                                        onClick = {
                                                            libraryMenuOpen = false
                                                            vm.fetchYouTubeLikedForReview { pi ->
                                                                ytConsent.launch(IntentSenderRequest.Builder(pi).build())
                                                            }
                                                        },
                                                    )
                                                    DropdownMenuItem(
                                                        text = { Text("Push to YouTube Music") },
                                                        leadingIcon = { Icon(Icons.Default.CloudUpload, contentDescription = null, modifier = Modifier.size(18.dp)) },
                                                        onClick = {
                                                            libraryMenuOpen = false
                                                            libraryYtPushOpen = true
                                                        },
                                                    )
                                                    DropdownMenuItem(
                                                        text = { Text("Export Posterity Archive (.ZIP)") },
                                                        leadingIcon = { Icon(Icons.Default.Archive, contentDescription = null, modifier = Modifier.size(18.dp)) },
                                                        onClick = {
                                                            libraryMenuOpen = false
                                                            vm.sharePosterityZip(ctx)
                                                        },
                                                    )
                                                }
                                            }
                                        }
                                    }
                                    Tab.FRIENDS -> {
                                        IconButton(onClick = { vm.loadFriends(); vm.refreshBucketsAndSocial() }) {
                                            Icon(Icons.Default.Refresh, contentDescription = "Refresh friends")
                                        }
                                    }
                                }
                                IconButton(onClick = { overlay = Overlay.SETTINGS }) {
                                    Icon(Icons.Default.Settings, contentDescription = "Settings")
                                }
                            },
                        )
                    },
                    bottomBar = {
                        Column {
                            PreviewMiniBar(
                                visible = showMiniBar,
                                previewState = previewState,
                                onTogglePlayPause = { vm.previewPlayer.triggerPlayPause() },
                                onStop = { vm.stopPreview() },
                            )
                            NavigationBar {
                                NavigationBarItem(
                                    selected = tab == Tab.DISCOVER,
                                    onClick = { tab = Tab.DISCOVER },
                                    icon = { Icon(Icons.Default.Explore, contentDescription = null) },
                                    label = { Text("Discover") },
                                )
                                NavigationBarItem(
                                    selected = tab == Tab.DAILY,
                                    onClick = { tab = Tab.DAILY },
                                    icon = { Icon(Icons.AutoMirrored.Filled.QueueMusic, contentDescription = null) },
                                    label = { Text("Daily") },
                                )
                                NavigationBarItem(
                                    selected = tab == Tab.LIBRARY,
                                    onClick = { tab = Tab.LIBRARY },
                                    icon = { Icon(Icons.Default.LibraryMusic, contentDescription = null) },
                                    label = { Text("Library") },
                                )
                                NavigationBarItem(
                                    selected = tab == Tab.FRIENDS,
                                    onClick = { tab = Tab.FRIENDS },
                                    icon = { Icon(Icons.Default.Groups, contentDescription = null) },
                                    label = { Text("Friends") },
                                    enabled = !vm.useRemote,
                                )
                            }
                        }
                    },
                ) { pad ->
                    when (tab) {
                        Tab.DISCOVER -> DiscoverScreen(
                            vm = vm,
                            contentPadding = pad,
                            filtersOpen = discoverFiltersOpen,
                            onFiltersOpenChange = { discoverFiltersOpen = it },
                            newPlaylistOpen = discoverNewPlaylistOpen,
                            onNewPlaylistOpenChange = { discoverNewPlaylistOpen = it },
                            urlRadioOpen = discoverUrlRadioOpen,
                            onUrlRadioOpenChange = { discoverUrlRadioOpen = it },
                        )
                        Tab.DAILY -> DailyPicksScreen(vm, pad, onOpenDiscover = { tab = Tab.DISCOVER })
                        Tab.LIBRARY -> LibraryScreen(
                            vm = vm,
                            contentPadding = pad,
                            onOpenDiscover = { tab = Tab.DISCOVER },
                            onTrackRemoved = { undo -> showRemovalUndoSnackbar(undo) },
                            externalYtPushOpen = libraryYtPushOpen,
                            onExternalYtPushConsumed = { libraryYtPushOpen = false },
                            externalNewPlaylistOpen = libraryNewPlaylistOpen,
                            onExternalNewPlaylistConsumed = { libraryNewPlaylistOpen = false },
                        )
                        Tab.FRIENDS -> FriendsScreen(vm, pad, onOpenDiscover = { tab = Tab.DISCOVER })
                    }
                }
            }
        }

        // Share-from-YouTube-Music modal dialog
        vm.pendingShare?.let { shared ->
            var artist by remember(shared) { mutableStateOf(shared.artist) }
            var title by remember(shared) { mutableStateOf(shared.title) }
            AlertDialog(
                onDismissRequest = { vm.dismissShare() },
                title = { Text("Shared from YouTube Music") },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (shared.videoId.isNotEmpty()) {
                            Text("Video ID: ${shared.videoId}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.secondary)
                        }
                        OutlinedTextField(value = artist, onValueChange = { artist = it }, label = { Text("Artist") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                        OutlinedTextField(value = title, onValueChange = { title = it }, label = { Text("Title") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 4.dp)) {
                            Button(
                                onClick = {
                                    vm.importSharedAsSeed(artist, title, shared.videoId, startRadioAfter = true)
                                    tab = Tab.DISCOVER
                                },
                                enabled = artist.isNotBlank() && title.isNotBlank(),
                                modifier = Modifier.weight(1f),
                            ) { Text("Love & Radio") }
                            OutlinedButton(
                                onClick = { vm.importSharedAsSeed(artist, title, shared.videoId, startRadioAfter = false) },
                                enabled = artist.isNotBlank() && title.isNotBlank(),
                            ) { Text("Add Seed") }
                        }
                        if (vm.rec != null && shared.videoId.length == 11) {
                            TextButton(onClick = { vm.useSharedAsVideoFix(shared.videoId) }) {
                                Text("Use as video fix for “${vm.rec?.title}”")
                            }
                        }
                    }
                },
                confirmButton = {},
                dismissButton = { TextButton(onClick = { vm.dismissShare() }) { Text("Close") } },
            )
        }

        // YouTube Liked Songs Review & Import Bottom Sheet (works from Library or Settings)
        YouTubeLikedImportSheet(vm)
    }
}

@Composable
private fun TopBarFeedMenuItem(label: String, isSelected: Boolean, onClick: () -> Unit) {
    DropdownMenuItem(
        text = { Text(label) },
        onClick = onClick,
        leadingIcon = if (isSelected) ({ Icon(Icons.Default.Check, contentDescription = null, modifier = Modifier.size(18.dp)) }) else null,
        modifier = Modifier.semantics { selected = isSelected },
    )
}
