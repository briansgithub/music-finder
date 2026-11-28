package com.brian.musicrec.ui

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.QueueMusic
import androidx.compose.material.icons.filled.BugReport
import androidx.compose.material.icons.filled.Explore
import androidx.compose.material.icons.filled.Groups
import androidx.compose.material.icons.filled.LibraryMusic
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.viewmodel.compose.viewModel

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
    var tab by remember { mutableStateOf(Tab.DISCOVER) }
    var overlay by remember { mutableStateOf(Overlay.NONE) }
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
        if (overlay != Overlay.NONE) overlay = Overlay.NONE else tab = Tab.DISCOVER
    }

    MaterialTheme(colorScheme = MusicFinderColors) {
        when (overlay) {
            Overlay.SETTINGS -> SettingsScreen(vm, onBack = { overlay = Overlay.NONE })
            Overlay.DEBUG -> DebugScreen(vm, onBack = { overlay = Overlay.NONE })
            Overlay.NONE -> {
                Scaffold(
                    snackbarHost = { SnackbarHost(snackbarHostState) },
                    topBar = {
                        TopAppBar(
                            title = { Text("Music Finder") },
                            actions = {
                                IconButton(onClick = { overlay = Overlay.DEBUG }) {
                                    Icon(Icons.Default.BugReport, contentDescription = "Debug")
                                }
                                IconButton(onClick = { overlay = Overlay.SETTINGS }) {
                                    Icon(Icons.Default.Settings, contentDescription = "Settings")
                                }
                            },
                        )
                    },
                    bottomBar = {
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
                    },
                ) { pad ->
                    when (tab) {
                        Tab.DISCOVER -> DiscoverScreen(vm, pad)
                        Tab.DAILY -> DailyPicksScreen(vm, pad, onOpenDiscover = { tab = Tab.DISCOVER })
                        Tab.LIBRARY -> LibraryScreen(
                            vm = vm,
                            contentPadding = pad,
                            onOpenDiscover = { tab = Tab.DISCOVER },
                            onTrackRemoved = { undo -> showRemovalUndoSnackbar(undo) },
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
